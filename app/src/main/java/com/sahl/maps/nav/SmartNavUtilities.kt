package com.sahl.maps.nav

import java.util.Locale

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
 * destination name, and a clickable Google Maps link.
 */
object ShareEtaFormatter {
    fun format(
        isArabic: Boolean,
        destName: String,
        arrivalClock: String,
        remainingSeconds: Int,
        lat: Double,
        lon: Double
    ): String {
        val mins = (remainingSeconds / 60).coerceAtLeast(1)
        val coords = String.format(Locale.US, "%.6f,%.6f", lat, lon)
        val url = "https://maps.google.com/?q=$coords"
        return if (isArabic) {
            "أنا في طريقي إلى $destName. الوصول المتوقع الساعة $arrivalClock (خلال $mins دقيقة).\n$url"
        } else {
            "On my way to $destName. ETA $arrivalClock ($mins min left).\n$url"
        }
    }
}
