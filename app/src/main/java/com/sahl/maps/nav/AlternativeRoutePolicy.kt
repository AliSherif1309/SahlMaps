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

    const val AUTO_ADOPT_SNAP_THRESHOLD_M = 25.0
    const val AUTO_ADOPT_MIN_PROGRESS_M = 35.0
    const val ACTIVE_ROUTE_CLEAR_MARGIN_M = 16.0

    fun formatDeltaLabel(
        altTravelSeconds: Int,
        activeTravelSeconds: Int,
        isArabic: Boolean
    ): String {
        val deltaMin = ((altTravelSeconds - activeTravelSeconds) / 60.0).roundToInt()
        return when {
            deltaMin == 0 -> if (isArabic) "نفس الوقت" else "Same"
            deltaMin < 0 -> {
                val save = abs(deltaMin)
                if (isArabic) "-$save د" else "-$save min"
            }
            else -> {
                if (isArabic) "+$deltaMin د" else "+$deltaMin min"
            }
        }
    }

    const val FORK_DIVERGENCE_THRESHOLD_M = 28.0
    const val FORK_PILL_MIN_OFFSET_M = 150.0
    const val FORK_PILL_TARGET_OFFSET_M = 240.0
    const val FORK_PILL_MAX_OFFSET_M = 350.0
    const val FORK_SHORT_BRANCH_THRESHOLD_M = 300.0
    const val FORK_EARLY_FALLBACK_OFFSET_M = 220.0
    const val TAP_TOLERANCE_DP = 28f

    /**
     * Converts a screen-space tap radius in pixels to meters at the current map zoom level,
     * clamped to sensible bounds so route tapping works both zoomed-in and zoomed-out.
     */
    fun screenMetersTolerance(
        metersPerPixel: Double,
        tolerancePx: Double,
        minMeters: Double = 60.0,
        maxMeters: Double = 5_000.0
    ): Double {
        if (!metersPerPixel.isFinite() || metersPerPixel <= 0.0 || !tolerancePx.isFinite() || tolerancePx <= 0.0) {
            return minMeters
        }
        return (metersPerPixel * tolerancePx).coerceIn(minMeters, maxMeters)
    }

    /**
     * Returns the index of the closest non-selected alternative route within [maxDistanceMeters]
     * of [tapPoint], or -1 if no alternative route was hit.
     */
    fun findTappedAlternativeIndex(
        tapPoint: GeoPoint,
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        maxDistanceMeters: Double
    ): Int {
        if (alternatives.size < 2 || !tapPoint.lat.isFinite() || !tapPoint.lon.isFinite()) return -1
        if (!maxDistanceMeters.isFinite() || maxDistanceMeters <= 0.0) return -1
        var bestIdx = -1
        var bestDist = maxDistanceMeters
        alternatives.forEachIndexed { idx, alt ->
            if (idx == selectedIndex || alt.points.size < 2) return@forEachIndexed
            val d = GeoMath.distanceToPolylineMeters(tapPoint, alt.points)
            if (d <= bestDist) {
                bestDist = d
                bestIdx = idx
            }
        }
        return bestIdx
    }

    /**
     * Finds the exact distance-weighted midpoint of the longest contiguous divergent segment
     * where [altPoints] separates from [primaryPoints] by at least [divergenceThresholdMeters].
     * Ensures ETA delta pills are never buried under the primary route.
     */
    fun findDivergentMidpointAnchor(
        altPoints: List<GeoPoint>,
        primaryPoints: List<GeoPoint>,
        divergenceThresholdMeters: Double = FORK_DIVERGENCE_THRESHOLD_M
    ): GeoPoint? {
        if (altPoints.size < 2) return altPoints.firstOrNull()
        if (primaryPoints.size < 2) return altPoints[altPoints.size / 2]

        val divergent = BooleanArray(altPoints.size)
        var maxDist = -1.0
        var maxDistIdx = altPoints.size / 2
        for (i in altPoints.indices) {
            val d = GeoMath.distanceToPolylineMeters(altPoints[i], primaryPoints)
            if (d >= divergenceThresholdMeters) {
                divergent[i] = true
            }
            if (d > maxDist) {
                maxDist = d
                maxDistIdx = i
            }
        }

        // Find the longest contiguous divergent run by arc length.
        var bestStart = -1
        var bestEnd = -1
        var bestArcLen = -1.0
        var i = 0
        while (i < altPoints.size) {
            if (!divergent[i]) {
                i++
                continue
            }
            val start = i
            var arcLen = 0.0
            while (i + 1 < altPoints.size && divergent[i + 1]) {
                arcLen += GeoMath.distanceMeters(altPoints[i], altPoints[i + 1])
                i++
            }
            val end = i
            if (arcLen > bestArcLen) {
                bestArcLen = arcLen
                bestStart = start
                bestEnd = end
            }
            i++
        }

        if (bestStart < 0) {
            return altPoints[maxDistIdx]
        }
        if (bestStart == bestEnd || bestArcLen <= 1e-4) {
            return altPoints[bestStart]
        }

        val halfLen = bestArcLen / 2.0
        var walked = 0.0
        for (k in bestStart until bestEnd) {
            val a = altPoints[k]
            val b = altPoints[k + 1]
            val segLen = GeoMath.distanceMeters(a, b)
            if (segLen <= 1e-4) continue
            if (walked + segLen >= halfLen) {
                val frac = ((halfLen - walked) / segLen).coerceIn(0.0, 1.0)
                return GeoPoint(
                    lat = a.lat + (b.lat - a.lat) * frac,
                    lon = a.lon + (b.lon - a.lon) * frac
                )
            }
            walked += segLen
        }
        return altPoints[(bestStart + bestEnd) / 2]
    }

    private fun polylineLengthMeters(points: List<GeoPoint>, startIdx: Int = 0, endIdx: Int = points.lastIndex): Double {
        if (points.size < 2 || startIdx >= endIdx) return 0.0
        var total = 0.0
        for (i in startIdx until endIdx) {
            total += GeoMath.distanceMeters(points[i], points[i + 1])
        }
        return total
    }

    private fun walkAlongPoints(points: List<GeoPoint>, targetMeters: Double, startIdx: Int = 0): GeoPoint {
        val safeStart = startIdx.coerceIn(0, points.lastIndex)
        if (points.size < 2 || safeStart >= points.lastIndex || targetMeters <= 0.0) {
            return points[safeStart]
        }
        var walked = 0.0
        for (i in safeStart until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val segLen = GeoMath.distanceMeters(a, b)
            if (segLen <= 1e-4) continue
            if (walked + segLen >= targetMeters) {
                val frac = ((targetMeters - walked) / segLen).coerceIn(0.0, 1.0)
                return GeoPoint(
                    lat = a.lat + (b.lat - a.lat) * frac,
                    lon = a.lon + (b.lon - a.lon) * frac
                )
            }
            walked += segLen
        }
        return points.last()
    }

    /**
     * Computes the near-fork callout anchor for an alternative route's `+X min` pill (shared by
     * Phone and Android Auto):
     * 1. Anchors at the user's current progress along [activePoints] (`activeTraversedIndex`),
     *    projecting onto [altPoints] so already-traversed segments behind the driver are skipped.
     * 2. Scans forward to locate the first divergence point where [altPoints] separates from the
     *    remaining active route by at least [divergenceThresholdMeters] (default 28m).
     * 3. Anchors the callout along the diverged branch ~150m–350m past divergence (or at the
     *    midpoint of the diverged branch if shorter than 300m, clamped close to the upcoming fork).
     * 4. Falls back safely to an early-route point if routes overlap or no fork is found.
     */
    fun computeAltRouteCalloutPoint(
        altPoints: List<GeoPoint>,
        activePoints: List<GeoPoint>,
        activeTraversedIndex: Int = 0,
        divergenceThresholdMeters: Double = FORK_DIVERGENCE_THRESHOLD_M,
        minOffsetPastForkMeters: Double = FORK_PILL_MIN_OFFSET_M,
        targetOffsetPastForkMeters: Double = FORK_PILL_TARGET_OFFSET_M,
        maxOffsetPastForkMeters: Double = FORK_PILL_MAX_OFFSET_M
    ): GeoPoint? {
        if (altPoints.isEmpty()) return null
        if (altPoints.size == 1) return altPoints.first()

        if (activePoints.size < 2) {
            val totalLen = polylineLengthMeters(altPoints)
            val earlyOffset = minOf(FORK_EARLY_FALLBACK_OFFSET_M, totalLen * 0.25)
            return walkAlongPoints(altPoints, earlyOffset, startIdx = 0)
        }

        val clampedActiveIdx = activeTraversedIndex.coerceIn(0, activePoints.lastIndex)
        val userPos = activePoints[clampedActiveIdx]
        val remainingActive = if (clampedActiveIdx < activePoints.lastIndex) {
            activePoints.subList(clampedActiveIdx, activePoints.size)
        } else {
            listOf(activePoints[activePoints.lastIndex - 1], activePoints.last())
        }

        // Skip any already-traversed prefix on altPoints behind the user's current progress.
        val altStartIdx = if (clampedActiveIdx > 0) {
            val snap = GeoMath.snapToPolyline(userPos, altPoints, hintSegmentIndex = 0)
            val segStart = snap.segmentIndex.coerceIn(0, altPoints.lastIndex)
            if (GeoMath.distanceMeters(altPoints[segStart], snap.snappedPoint) <= 1.0) {
                segStart
            } else {
                (segStart + 1).coerceAtMost(altPoints.lastIndex)
            }
        } else {
            0
        }

        // Scan forward from altStartIdx for the first divergence >= divergenceThresholdMeters.
        var firstDivIdx = -1
        var prevDist = 0.0
        var firstDivDist = 0.0
        for (i in altStartIdx..altPoints.lastIndex) {
            val d = GeoMath.distanceToPolylineMeters(altPoints[i], remainingActive)
            if (d >= divergenceThresholdMeters) {
                firstDivIdx = i
                firstDivDist = d
                break
            }
            prevDist = d
        }

        if (firstDivIdx < 0) {
            // Safe early-route fallback when routes overlap or no fork exists ahead.
            val remLen = polylineLengthMeters(altPoints, startIdx = altStartIdx)
            val earlyOffset = minOf(FORK_EARLY_FALLBACK_OFFSET_M, remLen * 0.25)
            return walkAlongPoints(altPoints, earlyOffset, startIdx = altStartIdx)
        }

        // Measure the contiguous diverged branch starting at firstDivIdx.
        var divEndIdx = firstDivIdx
        var divEndDist = firstDivDist
        var afterEndDist = 0.0
        while (divEndIdx + 1 <= altPoints.lastIndex) {
            val nextDist = GeoMath.distanceToPolylineMeters(altPoints[divEndIdx + 1], remainingActive)
            if (nextDist >= divergenceThresholdMeters) {
                divEndIdx++
                divEndDist = nextDist
            } else {
                afterEndDist = nextDist
                break
            }
        }

        val branchPoints = ArrayList<GeoPoint>((divEndIdx - firstDivIdx) + 3)
        if (firstDivIdx > altStartIdx) {
            val a = altPoints[firstDivIdx - 1]
            val b = altPoints[firstDivIdx]
            val denom = (firstDivDist - prevDist).coerceAtLeast(1e-4)
            val frac = ((divergenceThresholdMeters - prevDist) / denom).coerceIn(0.0, 1.0)
            branchPoints.add(
                GeoPoint(
                    lat = a.lat + (b.lat - a.lat) * frac,
                    lon = a.lon + (b.lon - a.lon) * frac
                )
            )
        }
        for (i in firstDivIdx..divEndIdx) {
            branchPoints.add(altPoints[i])
        }
        if (divEndIdx < altPoints.lastIndex) {
            val a = altPoints[divEndIdx]
            val b = altPoints[divEndIdx + 1]
            val denom = (divEndDist - afterEndDist).coerceAtLeast(1e-4)
            val frac = ((divEndDist - divergenceThresholdMeters) / denom).coerceIn(0.0, 1.0)
            branchPoints.add(
                GeoPoint(
                    lat = a.lat + (b.lat - a.lat) * frac,
                    lon = a.lon + (b.lon - a.lon) * frac
                )
            )
        }

        val branchLenMeters = polylineLengthMeters(branchPoints)
        if (branchLenMeters <= 1e-4) {
            return altPoints[firstDivIdx]
        }

        val anchorOffsetMeters = if (branchLenMeters < FORK_SHORT_BRANCH_THRESHOLD_M) {
            branchLenMeters * 0.5
        } else {
            val desired = targetOffsetPastForkMeters.coerceIn(minOffsetPastForkMeters, maxOffsetPastForkMeters)
            minOf(desired, (branchLenMeters - 50.0).coerceAtLeast(branchLenMeters * 0.5))
        }
        return walkAlongPoints(branchPoints, anchorOffsetMeters, startIdx = 0)
    }

    /**
     * Places an alternative route's time-delta pill ~150–350m past the first divergence (fork)
     * point ahead of the driver so it remains visible on screen at 3D navigation zoom.
     */
    fun findForkPillAnchor(
        altPoints: List<GeoPoint>,
        activePoints: List<GeoPoint>,
        activeTraversedIndex: Int = 0,
        minOffsetPastForkMeters: Double = FORK_PILL_MIN_OFFSET_M,
        targetOffsetPastForkMeters: Double = FORK_PILL_TARGET_OFFSET_M,
        maxOffsetPastForkMeters: Double = FORK_PILL_MAX_OFFSET_M,
        divergenceThresholdMeters: Double = FORK_DIVERGENCE_THRESHOLD_M
    ): GeoPoint? = computeAltRouteCalloutPoint(
        altPoints = altPoints,
        activePoints = activePoints,
        activeTraversedIndex = activeTraversedIndex,
        divergenceThresholdMeters = divergenceThresholdMeters,
        minOffsetPastForkMeters = minOffsetPastForkMeters,
        targetOffsetPastForkMeters = targetOffsetPastForkMeters,
        maxOffsetPastForkMeters = maxOffsetPastForkMeters
    )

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
