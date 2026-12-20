package com.sahl.maps.nav

import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.RoutePlan
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure, zero-network detector for upcoming traffic jams along the active route's
 * existing TomTom traffic sections. Used identically on Phone and Android Auto.
 */
object TrafficAheadPolicy {

    const val DEFAULT_MAX_LOOKAHEAD_M = 3_000.0
    const val DEFAULT_MIN_DELAY_SEC = 120
    const val SEVERE_DELAY_THRESHOLD_SEC = 300

    data class JamAheadAlert(
        val distanceMeters: Int,
        val delaySeconds: Int,
        val severity: CongestionLevel,
        val startPointIndex: Int
    ) {
        val isSevere: Boolean
            get() = severity == CongestionLevel.HEAVY && delaySeconds >= SEVERE_DELAY_THRESHOLD_SEC
    }

    /**
     * Scans [route.trafficSections] strictly ahead of [traversedPointIndex] within
     * [maxLookaheadMeters]. Returns the nearest qualifying moderate/heavy jam or null.
     */
    fun findJamAhead(
        route: RoutePlan?,
        traversedPointIndex: Int,
        maxLookaheadMeters: Double = DEFAULT_MAX_LOOKAHEAD_M,
        minDelaySeconds: Int = DEFAULT_MIN_DELAY_SEC
    ): JamAheadAlert? {
        val r = route ?: return null
        val pts = r.points
        val sections = r.trafficSections
        if (pts.size < 2 || sections.isEmpty()) return null

        val lastIdx = pts.lastIndex
        val curIdx = traversedPointIndex.coerceIn(0, lastIdx)
        if (curIdx >= lastIdx) return null

        val cumDist = DoubleArray(pts.size)
        for (i in curIdx until lastIdx) {
            val a = pts[i]
            val b = pts[i + 1]
            val seg = if (a.lat.isFinite() && a.lon.isFinite() && b.lat.isFinite() && b.lon.isFinite()) {
                GeoMath.distanceMeters(a, b)
            } else {
                0.0
            }
            cumDist[i + 1] = cumDist[i] + seg
        }

        var nearest: JamAheadAlert? = null
        for (sec in sections) {
            if (sec.level == CongestionLevel.CLEAR) continue
            if (sec.startPointIndex < 0 || sec.endPointIndex <= sec.startPointIndex) continue
            val sIdx = sec.startPointIndex.coerceIn(0, lastIdx)
            val eIdx = sec.endPointIndex.coerceIn(0, lastIdx)
            if (eIdx <= curIdx) continue

            val safeDelay = sec.delaySeconds.coerceAtLeast(0)
            val qualifies = safeDelay >= minDelaySeconds || sec.level == CongestionLevel.HEAVY
            if (!qualifies) continue

            val distM = if (sIdx <= curIdx) 0.0 else cumDist[sIdx]
            if (distM > maxLookaheadMeters) continue

            val candidate = JamAheadAlert(
                distanceMeters = distM.roundToInt().coerceAtLeast(0),
                delaySeconds = safeDelay,
                severity = sec.level,
                startPointIndex = sIdx
            )
            if (nearest == null || candidate.distanceMeters < nearest.distanceMeters) {
                nearest = candidate
            }
        }
        return nearest
    }

    fun bucketJamDistance(distanceMeters: Int): Int {
        val d = distanceMeters.coerceAtLeast(0)
        return ((d + 100) / 200) * 200
    }

    fun formatDistanceShort(distanceMeters: Int, isArabic: Boolean): String {
        val d = distanceMeters.coerceAtLeast(0)
        return if (d >= 1000) {
            val km = d / 1000.0
            val num = String.format(Locale.US, "%.1f", km).removeSuffix(".0")
            if (isArabic) "$num كم" else "$num km"
        } else {
            val rounded = ((d + 25) / 50) * 50
            val show = rounded.coerceAtLeast(50)
            if (isArabic) "$show م" else "$show m"
        }
    }

    fun formatJamAheadMessage(
        distanceMeters: Int,
        delaySeconds: Int,
        isArabic: Boolean
    ): String {
        val distStr = formatDistanceShort(distanceMeters, isArabic)
        val delayMin = (delaySeconds / 60.0).roundToInt().coerceAtLeast(1)
        return if (isArabic) {
            "زحمة بعد $distStr · +$delayMin د"
        } else {
            "Jam in $distStr · +$delayMin min"
        }
    }
}
