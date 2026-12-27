package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.RoutePlan
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure rate-limiter for Home/Work live commute ETA peeks (default 10-minute cooldown)
 * to conserve TomTom API quota and battery.
 */
class CommutePeekLimiter(
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MS
) {
    private var lastFetchMillis: Long = -1L

    fun shouldFetch(nowMillis: Long): Boolean {
        if (lastFetchMillis < 0L) return true
        return (nowMillis - lastFetchMillis) >= cooldownMillis
    }

    fun markFetched(nowMillis: Long) {
        lastFetchMillis = nowMillis
    }

    fun reset() {
        lastFetchMillis = -1L
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 10L * 60L * 1000L
    }
}

/**
 * Builds clean, localized EN/AR Share ETA text with ETA clock, remaining minutes,
 * optional remaining distance & intermediate stop count, destination name, and a
 * clickable Google Maps link.
 */
object ShareEtaFormatter {
    fun format(
        isArabic: Boolean,
        destName: String,
        arrivalClock: String,
        remainingSeconds: Int,
        lat: Double,
        lon: Double,
        remainingDistanceMeters: Int? = null,
        stopCount: Int = 0
    ): String {
        val mins = (remainingSeconds / 60).coerceAtLeast(1)
        val coords = String.format(Locale.US, "%.6f,%.6f", lat, lon)
        val url = "https://maps.google.com/?q=$coords"
        val distText = remainingDistanceMeters?.takeIf { it > 0 }?.let { formatDist(it, isArabic) }
        val stopsText = if (stopCount > 0) {
            if (isArabic) {
                when (stopCount) {
                    1 -> "مع محطة توقف واحدة"
                    2 -> "مع محطتي توقف"
                    else -> "مع $stopCount محطات توقف"
                }
            } else {
                if (stopCount == 1) "with 1 stop" else "with $stopCount stops"
            }
        } else null
        return if (isArabic) {
            val detailParts = buildList {
                add("خلال $mins دقيقة")
                distText?.let { add(it) }
                stopsText?.let { add(it) }
            }.joinToString(" · ")
            "أنا في طريقي إلى $destName. الوصول المتوقع الساعة $arrivalClock ($detailParts).\n$url"
        } else {
            val detailParts = buildList {
                add("$mins min left")
                distText?.let { add(it) }
                stopsText?.let { add(it) }
            }.joinToString(" · ")
            "On my way to $destName. ETA $arrivalClock ($detailParts).\n$url"
        }
    }

    internal fun formatDist(meters: Int, isArabic: Boolean): String = if (meters >= 1000) {
        val km = String.format(Locale.US, "%.1f", meters / 1000.0)
        if (isArabic) "$km كم" else "$km km"
    } else {
        if (isArabic) "$meters م" else "$meters m"
    }
}

/**
 * Generates a clean shareable Google Maps multi-stop directions URL paired with a concise
 * Arabic/English route summary (distance, duration, and intermediate stops).
 */
object ShareRouteFormatter {
    fun formatRouteLink(
        route: RoutePlan,
        origin: GeoPoint? = null,
        isArabic: Boolean = false
    ): String {
        val destPoint = route.destination.point
        val destCoords = formatCoord(destPoint)
        val originParam = (origin ?: route.points.firstOrNull())?.let {
            "&origin=${formatCoord(it)}"
        }.orEmpty()
        val waypointsParam = if (route.waypoints.isNotEmpty()) {
            "&waypoints=" + route.waypoints.joinToString("|") { formatCoord(it.point) }
        } else ""
        val url = "https://www.google.com/maps/dir/?api=1$originParam&destination=$destCoords$waypointsParam&travelmode=driving"

        val distStr = ShareEtaFormatter.formatDist(route.lengthMeters.coerceAtLeast(0), isArabic)
        val mins = (route.travelTimeSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val durStr = if (mins >= 60) {
            val h = mins / 60
            val m = mins % 60
            if (isArabic) {
                if (m > 0) "$h س $m د" else "$h س"
            } else {
                if (m > 0) "${h}h ${m}m" else "${h}h"
            }
        } else {
            if (isArabic) "$mins دقيقة" else "$mins min"
        }
        val title = route.destination.displayTitle
        val stopsLine = if (route.waypoints.isNotEmpty()) {
            val names = route.waypoints.joinToString(" ← ") { it.displayTitle }
            val namesEn = route.waypoints.joinToString(" → ") { it.displayTitle }
            if (isArabic) "\nالمحطات: $names" else "\nStops: $namesEn"
        } else ""
        return if (isArabic) {
            "مسار إلى $title ($distStr · $durStr)$stopsLine\n$url"
        } else {
            "Route to $title ($distStr · $durStr)$stopsLine\n$url"
        }
    }

    private fun formatCoord(pt: GeoPoint): String =
        String.format(Locale.US, "%.6f,%.6f", pt.lat, pt.lon)
}
