package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.RoutePlan
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure policy helpers for Google Maps-style live on-map alternative routes:
 * - Time-delta label formatting (EN & AR)
 * - Auto-adopt tracker when the driver physically turns onto a displayed alternative
 */
object AlternativeRoutePolicy {

    const val AUTO_ADOPT_SNAP_THRESHOLD_M = 28.0
    const val AUTO_ADOPT_MIN_PROGRESS_M = 45.0
    const val ACTIVE_ROUTE_CLEAR_MARGIN_M = 18.0

    fun formatDeltaLabel(
        altTravelSeconds: Int,
        activeTravelSeconds: Int,
        isArabic: Boolean
    ): String {
        val deltaMin = ((altTravelSeconds - activeTravelSeconds) / 60.0).roundToInt()
        return when {
            deltaMin == 0 -> if (isArabic) "نفس الوقت" else "Similar ETA"
            deltaMin < 0 -> {
                val save = abs(deltaMin)
                if (isArabic) "وفّر $save د" else "-$save min"
            }
            else -> {
                if (isArabic) "+$deltaMin د" else "+$deltaMin min"
            }
        }
    }

    /**
     * Tracks whether the driver has physically turned onto one of the displayed alternative routes
     * and driven along it for at least [minProgressMeters], so we can silently promote it without
     * triggering a jarring "Recalculating..." loop.
     */
    class AutoAdoptTracker(
        private val snapThresholdMeters: Double = AUTO_ADOPT_SNAP_THRESHOLD_M,
        private val minProgressMeters: Double = AUTO_ADOPT_MIN_PROGRESS_M,
        private val clearMarginMeters: Double = ACTIVE_ROUTE_CLEAR_MARGIN_M
    ) {
        private var candidateIndex: Int = -1
        private var startAlongMeters: Double = 0.0

        fun reset() {
            candidateIndex = -1
            startAlongMeters = 0.0
        }

        fun update(
            currentPos: GeoPoint,
            activeRouteDistMeters: Double,
            alternatives: List<RoutePlan>,
            activeRouteIndex: Int,
            currentBearingDeg: Float? = null,
            accuracyMeters: Float = 10f
        ): Int? {
            if (alternatives.size < 2 || !currentPos.lat.isFinite() || !currentPos.lon.isFinite()) {
                reset()
                return null
            }
            if (accuracyMeters > 35f) return null

            val activeTravelSec = alternatives.getOrNull(activeRouteIndex)?.travelTimeSeconds ?: Int.MAX_VALUE
            var bestIdx = -1
            var bestDist = Double.POSITIVE_INFINITY
            var bestAlong = 0.0

            for (i in alternatives.indices) {
                if (i == activeRouteIndex) continue
                val alt = alternatives[i]
                if (alt.points.size < 2) continue
                // Never silently adopt a dramatically slower route (> +10 min)
                if (activeTravelSec != Int.MAX_VALUE && alt.travelTimeSeconds - activeTravelSec > 600) continue
                val snap = GeoMath.snapToPolyline(currentPos, alt.points, hintSegmentIndex = 0)
                if (currentBearingDeg != null && currentBearingDeg.isFinite()) {
                    val segBrng = GeoMath.segmentBearingDegrees(alt.points, snap.segmentIndex)
                    if (segBrng != null && abs(GeoMath.shortestAngleDelta(currentBearingDeg, segBrng)) > 50f) {
                        continue
                    }
                }
                if (snap.distanceOffRouteMeters < bestDist) {
                    bestDist = snap.distanceOffRouteMeters
                    bestIdx = i
                    bestAlong = snap.distanceAlongRouteMeters
                }
            }

            val clearlyOnAlternative = bestIdx >= 0 &&
                bestDist <= snapThresholdMeters &&
                activeRouteDistMeters > (bestDist + clearMarginMeters)

            if (!clearlyOnAlternative) {
                reset()
                return null
            }

            if (candidateIndex != bestIdx) {
                candidateIndex = bestIdx
                startAlongMeters = bestAlong
                return null
            }

            val progressed = bestAlong - startAlongMeters
            if (progressed >= minProgressMeters) {
                reset()
                return bestIdx
            }
            return null
        }
    }
}
