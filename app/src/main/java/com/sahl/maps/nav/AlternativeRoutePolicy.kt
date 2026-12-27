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

    /** Alternatives strictly slower than 8 minutes (480s) are visually de-emphasized. */
    const val INFERIOR_ALT_THRESHOLD_SEC = 8 * 60
    const val COMPETITIVE_ALT_OPACITY = 1.0f
    const val COMPETITIVE_ALT_CASING_OPACITY = 1.0f
    const val COMPETITIVE_ALT_WIDTH_SCALE = 1.0f
    const val INFERIOR_ALT_OPACITY = 0.62f
    const val INFERIOR_ALT_CASING_OPACITY = 0.68f
    const val INFERIOR_ALT_WIDTH_SCALE = 0.78f
    const val INFERIOR_PILL_OPACITY = 0.82f

    enum class ForkBranchSide { LEFT, RIGHT, AHEAD }

    data class ForkGateGeometry(
        val forkPoint: GeoPoint,
        val pillAnchor: GeoPoint,
        val branchBearingDeg: Float,
        val activeBearingDeg: Float,
        val branchSide: ForkBranchSide
    )

    data class ClippedAltRoute(
        val points: List<GeoPoint>,
        val forkPoint: GeoPoint,
        val gate: ForkGateGeometry
    )

    enum class AltRouteDeltaTone { FASTER, SAME_ETA, SLOWER }

    /** Slightly thinner scale for faster green alternatives so the primary active emerald route stays unmistakable. */
    const val FASTER_ALT_WIDTH_SCALE = 0.88f

    data class AltRouteEmphasis(
        val isInferior: Boolean,
        val isFaster: Boolean,
        val lineOpacity: Float,
        val casingOpacity: Float,
        val widthScale: Float,
        val pillOpacity: Float,
        val deltaTone: AltRouteDeltaTone = if (isFaster) AltRouteDeltaTone.FASTER else AltRouteDeltaTone.SLOWER
    )

    /**
     * Classifies an alternative route relative to the active route:
     * - Faster (`deltaMin < 0`): Light Mint Green `#00E676` (`FASTER`).
     * - Same ETA (`deltaMin == 0`): Warm Orange `#FFA726` (`SAME_ETA`).
     * - Slower (`deltaMin > 0`): Clear Red `#EF5350` (`SLOWER`), de-emphasized when `> 8 min` slower.
     */
    fun classifyAltRouteEmphasis(
        altTravelSeconds: Int,
        activeTravelSeconds: Int
    ): AltRouteEmphasis {
        val deltaSec = altTravelSeconds - activeTravelSeconds
        val deltaMin = (deltaSec / 60.0).roundToInt()
        val deltaTone = when {
            deltaMin < 0 -> AltRouteDeltaTone.FASTER
            deltaMin == 0 -> AltRouteDeltaTone.SAME_ETA
            else -> AltRouteDeltaTone.SLOWER
        }
        val isFaster = deltaTone == AltRouteDeltaTone.FASTER
        val isInferior = deltaSec > INFERIOR_ALT_THRESHOLD_SEC
        return if (isInferior) {
            AltRouteEmphasis(
                isInferior = true,
                isFaster = false,
                lineOpacity = INFERIOR_ALT_OPACITY,
                casingOpacity = INFERIOR_ALT_CASING_OPACITY,
                widthScale = INFERIOR_ALT_WIDTH_SCALE,
                pillOpacity = INFERIOR_PILL_OPACITY,
                deltaTone = AltRouteDeltaTone.SLOWER
            )
        } else {
            AltRouteEmphasis(
                isInferior = false,
                isFaster = isFaster,
                lineOpacity = COMPETITIVE_ALT_OPACITY,
                casingOpacity = COMPETITIVE_ALT_CASING_OPACITY,
                widthScale = if (isFaster) FASTER_ALT_WIDTH_SCALE else COMPETITIVE_ALT_WIDTH_SCALE,
                pillOpacity = 1.0f,
                deltaTone = deltaTone
            )
        }
    }

    /**
     * Compact Fork Gate Badge delta label (`+4m`, `-2m`, `≈` in EN; `+4د`, `-2د`, `≈` in AR)
     * designed for crisp single-glance legibility on both Phone and Android Auto.
     */
    fun formatForkGateDeltaLabel(
        altTravelSeconds: Int,
        activeTravelSeconds: Int,
        isArabic: Boolean
    ): String {
        val deltaMin = ((altTravelSeconds - activeTravelSeconds) / 60.0).roundToInt()
        return when {
            deltaMin == 0 -> "≈"
            deltaMin < 0 -> {
                val save = abs(deltaMin)
                if (isArabic) "-${save}د" else "-${save}m"
            }
            else -> {
                if (isArabic) "+${deltaMin}د" else "+${deltaMin}m"
            }
        }
    }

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
    const val FORK_VISUAL_OVERLAP_M = 5.0
    const val FORK_TOUCH_TOLERANCE_M = 4.0
    const val FORK_SHARED_VERTEX_MAX_M = 25.0
    const val FORK_ANCHOR_MAX_GAP_M = 45.0
    const val FORK_MAX_BACKTRACK_M = 80.0
    const val FORK_SHARED_BACKTRACK_MAX_M = 250.0
    const val FORK_PASSED_TOLERANCE_M = 5.0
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
        maxDistanceMeters: Double,
        activeRoute: RoutePlan? = null
    ): Int {
        if (alternatives.size < 2 || !tapPoint.lat.isFinite() || !tapPoint.lon.isFinite()) return -1
        if (!maxDistanceMeters.isFinite() || maxDistanceMeters <= 0.0) return -1
        val distToActive = if (activeRoute != null && activeRoute.points.size >= 2) {
            GeoMath.distanceToPolylineMeters(tapPoint, activeRoute.points)
        } else null
        if (distToActive != null && distToActive < FORK_DIVERGENCE_THRESHOLD_M) {
            return -1
        }
        var bestIdx = -1
        var bestDist = maxDistanceMeters
        alternatives.forEachIndexed { idx, alt ->
            if (idx == selectedIndex || alt.points.size < 2) return@forEachIndexed
            val candidatePoints = if (activeRoute != null && activeRoute.points.size >= 2) {
                clipAltRouteFromFork(alt.points, activeRoute.points)?.points ?: alt.points
            } else {
                alt.points
            }
            val d = GeoMath.distanceToPolylineMeters(tapPoint, candidatePoints)
            if (distToActive != null && d + 15.0 >= distToActive) return@forEachIndexed
            if (d <= bestDist) {
                bestDist = d
                bestIdx = idx
            }
        }
        return bestIdx
    }

    /**
     * Apples-to-apples ETA delta (in seconds) between an alternative route and the active route's
     * remaining travel time. During active navigation, if the alternative does not start near
     * [snappedLocation] (~250m), estimates remaining time along [alt] from the snapped point.
     */
    fun computeAltDeltaSeconds(
        alt: RoutePlan,
        activeRemainingSeconds: Int,
        snappedLocation: GeoPoint?,
        isNavigating: Boolean
    ): Int {
        if (!isNavigating || snappedLocation == null || alt.points.size < 2 || alt.lengthMeters <= 0) {
            return alt.travelTimeSeconds - activeRemainingSeconds
        }
        val distFromStart = GeoMath.distanceMeters(snappedLocation, alt.points.first())
        val altRemainingSec = if (distFromStart <= 250.0) {
            alt.travelTimeSeconds
        } else {
            val snap = GeoMath.snapToPolyline(snappedLocation, alt.points)
            val totalLen = snap.totalRouteLengthMeters.coerceAtLeast(alt.lengthMeters.toDouble()).coerceAtLeast(1.0)
            val frac = (snap.remainingDistanceMeters / totalLen).coerceIn(0.0, 1.0)
            (alt.travelTimeSeconds * frac).roundToInt()
        }
        return altRemainingSec - activeRemainingSeconds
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
     * Computes full Fork Gate geometry for an alternative route (shared by Phone and Android Auto):
     * - `forkPoint`: the exact divergence point where [altPoints] separates from the remaining active route.
     * - `pillAnchor`: ~150m–350m past divergence along the alternative branch (or midpoint if < 300m).
     * - `branchSide`: whether the alternative branches `LEFT`, `RIGHT`, or `AHEAD` relative to the
     *   active route's travel direction at the fork, used to render a clean directional vector arrow
     *   inside the Fork Gate Badge.
     */
    fun computeForkGateGeometry(
        altPoints: List<GeoPoint>,
        activePoints: List<GeoPoint>,
        activeTraversedIndex: Int = 0,
        divergenceThresholdMeters: Double = FORK_DIVERGENCE_THRESHOLD_M,
        minOffsetPastForkMeters: Double = FORK_PILL_MIN_OFFSET_M,
        targetOffsetPastForkMeters: Double = FORK_PILL_TARGET_OFFSET_M,
        maxOffsetPastForkMeters: Double = FORK_PILL_MAX_OFFSET_M
    ): ForkGateGeometry? {
        if (altPoints.isEmpty()) return null
        if (altPoints.size == 1) {
            return ForkGateGeometry(
                forkPoint = altPoints.first(),
                pillAnchor = altPoints.first(),
                branchBearingDeg = 0f,
                activeBearingDeg = 0f,
                branchSide = ForkBranchSide.AHEAD
            )
        }

        if (activePoints.size < 2) {
            val totalLen = polylineLengthMeters(altPoints)
            val earlyOffset = minOf(FORK_EARLY_FALLBACK_OFFSET_M, totalLen * 0.25)
            val pill = walkAlongPoints(altPoints, earlyOffset, startIdx = 0)
            val brng = GeoMath.bearingDegrees(altPoints.first(), pill)
            return ForkGateGeometry(
                forkPoint = altPoints.first(),
                pillAnchor = pill,
                branchBearingDeg = brng,
                activeBearingDeg = brng,
                branchSide = ForkBranchSide.AHEAD
            )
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
            val forkPt = altPoints[altStartIdx]
            val pillPt = walkAlongPoints(altPoints, earlyOffset, startIdx = altStartIdx)
            val brng = GeoMath.bearingDegrees(forkPt, pillPt)
            return ForkGateGeometry(
                forkPoint = forkPt,
                pillAnchor = pillPt,
                branchBearingDeg = brng,
                activeBearingDeg = brng,
                branchSide = ForkBranchSide.AHEAD
            )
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

        val forkPoint = branchPoints.firstOrNull() ?: altPoints[firstDivIdx]
        val branchLenMeters = polylineLengthMeters(branchPoints)
        val pillAnchor = if (branchLenMeters <= 1e-4) {
            altPoints[firstDivIdx]
        } else {
            val anchorOffsetMeters = if (branchLenMeters < FORK_SHORT_BRANCH_THRESHOLD_M) {
                branchLenMeters * 0.5
            } else {
                val desired = targetOffsetPastForkMeters.coerceIn(minOffsetPastForkMeters, maxOffsetPastForkMeters)
                minOf(desired, (branchLenMeters - 50.0).coerceAtLeast(branchLenMeters * 0.5))
            }
            walkAlongPoints(branchPoints, anchorOffsetMeters, startIdx = 0)
        }

        val activeSnap = GeoMath.snapToPolyline(forkPoint, remainingActive, hintSegmentIndex = 0)
        val activeSegIdx = activeSnap.segmentIndex.coerceIn(0, (remainingActive.lastIndex - 1).coerceAtLeast(0))
        val activeAhead = walkAlongPoints(remainingActive, targetMeters = 80.0, startIdx = activeSegIdx)
        val activeBearing = if (GeoMath.distanceMeters(remainingActive[activeSegIdx], activeAhead) >= 4.0) {
            GeoMath.bearingDegrees(remainingActive[activeSegIdx], activeAhead)
        } else {
            GeoMath.segmentBearingDegrees(remainingActive, activeSegIdx) ?: 0f
        }
        val branchBearing = if (GeoMath.distanceMeters(forkPoint, pillAnchor) >= 4.0) {
            GeoMath.bearingDegrees(forkPoint, pillAnchor)
        } else {
            activeBearing
        }
        val signedTurnDeg = GeoMath.shortestAngleDelta(activeBearing, branchBearing)
        val side = when {
            signedTurnDeg <= -12f -> ForkBranchSide.LEFT
            signedTurnDeg >= 12f -> ForkBranchSide.RIGHT
            else -> ForkBranchSide.AHEAD
        }

        return ForkGateGeometry(
            forkPoint = forkPoint,
            pillAnchor = pillAnchor,
            branchBearingDeg = branchBearing,
            activeBearingDeg = activeBearing,
            branchSide = side
        )
    }

    private fun buildCumulativeDistances(points: List<GeoPoint>): DoubleArray {
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] + GeoMath.distanceMeters(points[i - 1], points[i])
        }
        return cum
    }

    private fun resolvePrimaryVertexIndex(snap: PolylineSnap, activeCum: DoubleArray): Int {
        if (activeCum.size < 2) return 0
        val segIdx = snap.segmentIndex.coerceIn(0, activeCum.lastIndex - 1)
        val nextIdx = (segIdx + 1).coerceAtMost(activeCum.lastIndex)
        return if (abs(snap.distanceAlongRouteMeters - activeCum[nextIdx]) <= 1.0) nextIdx else segIdx
    }

    /**
     * Slices [altPoints] so rendering starts strictly at the upcoming divergence `forkPoint`
     * using only authentic road polyline vertices from [altPoints] and NEVER draws the shared
     * trunk behind the puck or any artificial straight-line chord (`> 45 m`) across buildings.
     *
     * Returns `null` (hiding/dropping the alternative) when:
     * - The alternative's divergence fork index is at or behind the driver's current progress
     *   (`forkPrimaryIndex <= activeTraversedIndex`), OR
     * - The gap between the primary-route fork anchor and the first real vertex on [altPoints]
     *   exceeds [FORK_ANCHOR_MAX_GAP_M] (45 m) even after walking back to find a shared road vertex, OR
     * - No upcoming divergence >= [divergenceThresholdMeters] exists ahead on [activePoints].
     */
    fun clipAltRouteFromFork(
        altPoints: List<GeoPoint>,
        activePoints: List<GeoPoint>,
        activeTraversedIndex: Int = 0,
        snappedPoint: GeoPoint? = null,
        divergenceThresholdMeters: Double = FORK_DIVERGENCE_THRESHOLD_M,
        overlapMeters: Double = FORK_VISUAL_OVERLAP_M,
        minOffsetPastForkMeters: Double = FORK_PILL_MIN_OFFSET_M,
        targetOffsetPastForkMeters: Double = FORK_PILL_TARGET_OFFSET_M,
        maxOffsetPastForkMeters: Double = FORK_PILL_MAX_OFFSET_M
    ): ClippedAltRoute? {
        if (altPoints.size < 2 || activePoints.size < 2) return null

        val clampedActiveIdx = activeTraversedIndex.coerceIn(0, activePoints.lastIndex)
        val activeCum = buildCumulativeDistances(activePoints)
        val validSnap = snappedPoint?.takeIf { it.lat.isFinite() && it.lon.isFinite() }

        val userPos: GeoPoint
        val userSegIdx: Int
        val userAlongActive: Double
        val remainingActive: List<GeoPoint>
        if (validSnap != null) {
            val snapActive = GeoMath.snapToPolyline(validSnap, activePoints, hintSegmentIndex = clampedActiveIdx)
            userPos = snapActive.snappedPoint
            userSegIdx = snapActive.segmentIndex.coerceIn(0, activePoints.lastIndex - 1)
            userAlongActive = snapActive.distanceAlongRouteMeters
            remainingActive = GeoMath.remainingRoutePoints(activePoints, userPos, userSegIdx)
        } else {
            if (clampedActiveIdx >= activePoints.lastIndex) return null
            userPos = activePoints[clampedActiveIdx]
            userSegIdx = clampedActiveIdx.coerceAtMost(activePoints.lastIndex - 1)
            userAlongActive = activeCum[clampedActiveIdx]
            remainingActive = activePoints.subList(clampedActiveIdx, activePoints.size)
        }
        if (remainingActive.size < 2) return null

        val hasUserProgress = clampedActiveIdx > 0 || (validSnap != null && userAlongActive > FORK_PASSED_TOLERANCE_M)

        fun isForkAtOrBehindCar(pointOnPrimary: GeoPoint): Boolean {
            if (!hasUserProgress) return false
            val fullSnap = GeoMath.snapToPolyline(pointOnPrimary, activePoints, hintSegmentIndex = 0)
            val forkPrimaryIndex = resolvePrimaryVertexIndex(fullSnap, activeCum)
            if (clampedActiveIdx > 0 && forkPrimaryIndex <= clampedActiveIdx) {
                return true
            }
            return fullSnap.distanceAlongRouteMeters <= userAlongActive + FORK_PASSED_TOLERANCE_M
        }

        val userAltSnap = if (hasUserProgress) {
            GeoMath.snapToPolyline(userPos, altPoints, hintSegmentIndex = 0)
        } else {
            null
        }

        val startPt = userAltSnap?.snappedPoint ?: altPoints.first()
        val startSegIdx = userAltSnap?.segmentIndex?.coerceIn(0, altPoints.lastIndex - 1) ?: 0
        val scanStartIdx = if (userAltSnap != null) {
            (startSegIdx + 1).coerceAtMost(altPoints.lastIndex)
        } else {
            1
        }

        var prevPt = startPt
        var prevDist = GeoMath.distanceToPolylineMeters(startPt, remainingActive)
        var prevAltIdx = startSegIdx
        // If the driver already progressed past the fork, altPoints at userPos is already >= threshold away.
        // Drop it unless it later rejoins remainingActive and forks again ahead.
        var awaitingRejoin = hasUserProgress && prevDist >= divergenceThresholdMeters

        var forkPoint: GeoPoint? = null
        var firstDivIdx = -1
        var firstDivDist = 0.0
        var forkPrevAltIdx = prevAltIdx

        // Edge case: at route start (no progress yet), if alt[0] is already separated >= threshold
        if (!hasUserProgress && prevDist >= divergenceThresholdMeters) {
            forkPoint = altPoints.first()
            firstDivIdx = 0
            firstDivDist = prevDist
            forkPrevAltIdx = 0
        } else {
            for (i in scanStartIdx..altPoints.lastIndex) {
                val curPt = altPoints[i]
                val d = GeoMath.distanceToPolylineMeters(curPt, remainingActive)
                if (awaitingRejoin) {
                    if (d < divergenceThresholdMeters) {
                        awaitingRejoin = false
                        prevPt = curPt
                        prevDist = d
                        prevAltIdx = i
                    }
                    continue
                }
                if (d >= divergenceThresholdMeters) {
                    val denom = (d - prevDist).coerceAtLeast(1e-4)
                    val frac = ((divergenceThresholdMeters - prevDist) / denom).coerceIn(0.0, 1.0)
                    val candidateFork = GeoPoint(
                        lat = prevPt.lat + (curPt.lat - prevPt.lat) * frac,
                        lon = prevPt.lon + (curPt.lon - prevPt.lon) * frac
                    )
                    if (hasUserProgress && isForkAtOrBehindCar(candidateFork)) {
                        // Fork lies at or behind the driver's current route progress — drop unless it rejoins & forks later.
                        awaitingRejoin = true
                        continue
                    }
                    forkPoint = candidateFork
                    firstDivIdx = i
                    firstDivDist = d
                    forkPrevAltIdx = prevAltIdx
                    break
                } else {
                    prevPt = curPt
                    prevDist = d
                    prevAltIdx = i
                }
            }
        }

        val resolvedFork = forkPoint ?: return null

        // Walk backward along REAL altPoints vertices to locate the true shared road vertex
        // (<= 25m from primary route, ideally <= 4m) and verify BOTH:
        // 1. The true fork vertex is strictly ahead of the car (forkPrimaryIndex > traversedPointIndex).
        // 2. The primary-route anchor gap to altPoints[forkAltIndex] is strictly <= 45m (no laser chords).
        var forkAltIndex = if (firstDivIdx > 0) {
            forkPrevAltIdx.coerceIn(0, firstDivIdx - 1)
        } else {
            0
        }

        if (firstDivIdx > 0) {
            var bestIdx = forkAltIndex
            var bestDistFull = GeoMath.distanceToPolylineMeters(altPoints[bestIdx], activePoints)
            var walkedBack = 0.0
            var k = bestIdx - 1
            // Walk back along real altPoints vertices to find the true physical divergence point
            // on the primary route (catches gradual off-ramps that already split behind the car,
            // as well as finding a <= 25m shared road vertex when firstDivIdx - 1 was further out).
            while (k >= 0 && bestDistFull > FORK_TOUCH_TOLERANCE_M) {
                val segLen = GeoMath.distanceMeters(altPoints[k + 1], altPoints[k])
                val maxWalk = if (bestDistFull > FORK_SHARED_VERTEX_MAX_M) {
                    FORK_SHARED_BACKTRACK_MAX_M
                } else {
                    FORK_MAX_BACKTRACK_M
                }
                if (walkedBack + segLen > maxWalk) break
                walkedBack += segLen
                val dFull = GeoMath.distanceToPolylineMeters(altPoints[k], activePoints)
                if (dFull < bestDistFull) {
                    bestDistFull = dFull
                    bestIdx = k
                } else if (bestDistFull <= FORK_SHARED_VERTEX_MAX_M && dFull > bestDistFull + 2.0) {
                    break
                }
                k--
            }
            forkAltIndex = bestIdx
        }

        val firstAltVertex = altPoints[forkAltIndex]
        val fullPrimarySnap = GeoMath.snapToPolyline(firstAltVertex, activePoints, hintSegmentIndex = 0)

        // 1. Strict passed-fork drop: never render or re-anchor an already-passed alternative.
        if (hasUserProgress) {
            val forkPrimaryIndex = resolvePrimaryVertexIndex(fullPrimarySnap, activeCum)
            if ((clampedActiveIdx > 0 && forkPrimaryIndex <= clampedActiveIdx) ||
                fullPrimarySnap.distanceAlongRouteMeters <= userAlongActive + FORK_PASSED_TOLERANCE_M
            ) {
                return null
            }
        }

        val remainingPrimarySnap = GeoMath.snapToPolyline(firstAltVertex, remainingActive, hintSegmentIndex = 0)
        val primaryForkAnchor = remainingPrimarySnap.snappedPoint

        // Double-check the snapped remaining-active anchor itself is not at/behind the car.
        if (isForkAtOrBehindCar(primaryForkAnchor)) {
            return null
        }

        // 2. Strict Max-Gap Guard (<= 45 m): never draw an artificial straight chord across buildings.
        val anchorGapMeters = GeoMath.distanceMeters(primaryForkAnchor, firstAltVertex)
        if (!anchorGapMeters.isFinite() || anchorGapMeters > FORK_ANCHOR_MAX_GAP_M) {
            return null
        }

        // 3. Build clipped alt polyline strictly from primaryForkAnchor + real altPoints[forkAltIndex..lastIndex].
        val clipped = ArrayList<GeoPoint>((altPoints.size - forkAltIndex).coerceAtLeast(0) + 2)
        clipped.add(primaryForkAnchor)
        for (i in forkAltIndex..altPoints.lastIndex) {
            val pt = altPoints[i]
            val minSep = if (i == forkAltIndex) 0.5 else 0.1
            if (GeoMath.distanceMeters(clipped.last(), pt) > minSep) {
                clipped.add(pt)
            }
        }
        if (clipped.size < 2) return null

        // Measure the contiguous diverged branch starting at resolvedFork for pillAnchor & branchSide.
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

        val branchPoints = ArrayList<GeoPoint>((divEndIdx - firstDivIdx).coerceAtLeast(0) + 3)
        branchPoints.add(resolvedFork)
        for (i in firstDivIdx..divEndIdx) {
            if (GeoMath.distanceMeters(branchPoints.last(), altPoints[i]) > 0.1) {
                branchPoints.add(altPoints[i])
            }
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
        val pillAnchor = if (branchLenMeters <= 1e-4) {
            altPoints[firstDivIdx]
        } else {
            val anchorOffsetMeters = if (branchLenMeters < FORK_SHORT_BRANCH_THRESHOLD_M) {
                branchLenMeters * 0.5
            } else {
                val desired = targetOffsetPastForkMeters.coerceIn(minOffsetPastForkMeters, maxOffsetPastForkMeters)
                minOf(desired, (branchLenMeters - 50.0).coerceAtLeast(branchLenMeters * 0.5))
            }
            walkAlongPoints(branchPoints, anchorOffsetMeters, startIdx = 0)
        }

        val activeSnap = GeoMath.snapToPolyline(primaryForkAnchor, remainingActive, hintSegmentIndex = 0)
        val activeSegIdx = activeSnap.segmentIndex.coerceIn(0, (remainingActive.lastIndex - 1).coerceAtLeast(0))
        val activeAhead = walkAlongPoints(remainingActive, targetMeters = 80.0, startIdx = activeSegIdx)
        val activeBearing = if (GeoMath.distanceMeters(remainingActive[activeSegIdx], activeAhead) >= 4.0) {
            GeoMath.bearingDegrees(remainingActive[activeSegIdx], activeAhead)
        } else {
            GeoMath.segmentBearingDegrees(remainingActive, activeSegIdx) ?: 0f
        }
        val branchBearing = if (GeoMath.distanceMeters(primaryForkAnchor, pillAnchor) >= 4.0) {
            GeoMath.bearingDegrees(primaryForkAnchor, pillAnchor)
        } else {
            activeBearing
        }
        val signedTurnDeg = GeoMath.shortestAngleDelta(activeBearing, branchBearing)
        val side = when {
            signedTurnDeg <= -12f -> ForkBranchSide.LEFT
            signedTurnDeg >= 12f -> ForkBranchSide.RIGHT
            else -> ForkBranchSide.AHEAD
        }

        val gate = ForkGateGeometry(
            forkPoint = primaryForkAnchor,
            pillAnchor = pillAnchor,
            branchBearingDeg = branchBearing,
            activeBearingDeg = activeBearing,
            branchSide = side
        )
        return ClippedAltRoute(
            points = clipped,
            forkPoint = primaryForkAnchor,
            gate = gate
        )
    }

    /**
     * Computes the near-fork callout anchor for an alternative route's delta pill (shared by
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
    ): GeoPoint? = computeForkGateGeometry(
        altPoints = altPoints,
        activePoints = activePoints,
        activeTraversedIndex = activeTraversedIndex,
        divergenceThresholdMeters = divergenceThresholdMeters,
        minOffsetPastForkMeters = minOffsetPastForkMeters,
        targetOffsetPastForkMeters = targetOffsetPastForkMeters,
        maxOffsetPastForkMeters = maxOffsetPastForkMeters
    )?.pillAnchor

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
            accuracyMeters: Float = 10f,
            activeRemainingSeconds: Int? = null
        ): Int? {
            if (alternatives.size < 2 || !currentPos.lat.isFinite() || !currentPos.lon.isFinite()) {
                reset()
                return null
            }
            if (accuracyMeters > 35f) return null

            val activeTravelSec = activeRemainingSeconds
                ?: alternatives.getOrNull(activeRouteIndex)?.travelTimeSeconds
                ?: Int.MAX_VALUE
            var bestIdx = -1
            var bestDist = Double.POSITIVE_INFINITY
            var bestAlong = 0.0

            for (i in alternatives.indices) {
                if (i == activeRouteIndex) continue
                val alt = alternatives[i]
                if (alt.points.size < 2) continue
                // Never silently adopt a dramatically slower route (> +10 min)
                val deltaSec = if (activeRemainingSeconds != null) {
                    computeAltDeltaSeconds(alt, activeRemainingSeconds, currentPos, isNavigating = true)
                } else {
                    alt.travelTimeSeconds - activeTravelSec
                }
                if (activeTravelSec != Int.MAX_VALUE && deltaSec > 600) continue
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
