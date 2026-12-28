package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.*

data class PolylineSnap(
    val snappedPoint: GeoPoint,
    val segmentIndex: Int,
    val distanceOffRouteMeters: Double,
    val distanceAlongRouteMeters: Double,
    val totalRouteLengthMeters: Double
) {
    val remainingDistanceMeters: Double
        get() = (totalRouteLengthMeters - distanceAlongRouteMeters).coerceAtLeast(0.0)
}

/**
 * Pure GPS fix quality filter used by NavigationService so low-accuracy or stale network
 * fixes cannot cause puck jitter when a fresh GPS fix (< 5s) is available.
 */
object GpsFilter {
    const val MAX_ACCURACY_WHEN_RECENT_GPS_M = 35f
    const val MAX_ACCURACY_FALLBACK_M = 80f
    const val MAX_ACCURACY_INITIAL_FIX_M = 120f
    const val RECENT_GPS_WINDOW_MS = 5_000L

    fun shouldAccept(
        isGpsProvider: Boolean,
        accuracyMeters: Float,
        timestampMs: Long,
        lastGpsFixMs: Long,
        hasPriorFix: Boolean = true
    ): Boolean {
        if (!accuracyMeters.isFinite() || accuracyMeters < 0f) return false
        val hasRecentGps = lastGpsFixMs > 0L && (timestampMs - lastGpsFixMs) < RECENT_GPS_WINDOW_MS
        if (!isGpsProvider && hasRecentGps) return false
        if (hasRecentGps && accuracyMeters > MAX_ACCURACY_WHEN_RECENT_GPS_M) return false
        val maxAllowed = if (hasPriorFix) MAX_ACCURACY_FALLBACK_M else MAX_ACCURACY_INITIAL_FIX_M
        if (!hasRecentGps && accuracyMeters > maxAllowed) return false
        return true
    }

    /**
     * True only when a callback is both monotonic-time fresh and passes the same quality
     * filter used before submitting it to navigation. The service watchdog uses this so
     * repeated stale or unusable callbacks cannot masquerade as a healthy GPS stream.
     */
    fun shouldAcceptServiceFix(
        fixElapsedNanos: Long,
        nowElapsedNanos: Long,
        isGpsProvider: Boolean,
        accuracyMeters: Float,
        timestampMs: Long,
        lastGpsFixMs: Long,
        hasPriorFix: Boolean = true
    ): Boolean {
        if (fixElapsedNanos > 0L) {
            val ageNanos = nowElapsedNanos - fixElapsedNanos
            if (ageNanos !in 0L..15_000_000_000L) return false
        }
        return shouldAccept(isGpsProvider, accuracyMeters, timestampMs, lastGpsFixMs, hasPriorFix)
    }
}

/**
 * Pure navigation-puck anti-jump filter that suppresses sudden sideways GPS multipath spikes
 * near overpasses and wide expressways without delaying genuine turns or sustained off-route exits:
 * 1. Suppresses sideways excursions when GPS [accuracyMeters] > 30 m while the puck is on-route.
 * 2. Suppresses single-fix lateral displacements physically inconsistent with speed/heading.
 */
object PuckAntiJumpFilter {
    const val NOISY_ACCURACY_THRESHOLD_M = 30f
    const val MAX_SPIKE_HOLD_CORRIDOR_M = 55.0
    const val LATERAL_SPIKE_MIN_DISPLACEMENT_M = 12.0
    const val LATERAL_SPIKE_MAX_HEADING_CHANGE_DEG = 28.0
    const val MAX_CONSECUTIVE_SUPPRESSED_SPIKES = 2

    data class NavFixFilterResult(
        val effectivePoint: GeoPoint,
        val isSuppressedSpike: Boolean,
        val keepSnapped: Boolean
    )

    fun evaluateNavFix(
        rawPoint: GeoPoint,
        snap: PolylineSnap,
        segBearingDeg: Float?,
        accuracyMeters: Float,
        speedMps: Float,
        bearingDeg: Float,
        hasValidBearing: Boolean,
        prevPoint: GeoPoint?,
        prevBearingDeg: Float?,
        prevOffRouteMeters: Double,
        dtSec: Double,
        wasSnappedOnRoute: Boolean,
        consecutiveSuppressedSpikes: Int
    ): NavFixFilterResult {
        if (!wasSnappedOnRoute || consecutiveSuppressedSpikes >= MAX_CONSECUTIVE_SUPPRESSED_SPIKES) {
            return NavFixFilterResult(rawPoint, isSuppressedSpike = false, keepSnapped = false)
        }

        val offRouteM = snap.distanceOffRouteMeters
        if (!offRouteM.isFinite() || offRouteM <= 8.0 || offRouteM > MAX_SPIKE_HOLD_CORRIDOR_M) {
            return NavFixFilterResult(rawPoint, isSuppressedSpike = false, keepSnapped = false)
        }

        // Consistent monotonic divergence away from the route (e.g. taking a highway exit ramp)
        // is a real off-route departure, NOT a random single-fix GPS spike — never suppress it!
        val monotonicallyDiverging = offRouteM > 22.0 &&
            prevOffRouteMeters.isFinite() &&
            prevOffRouteMeters > 10.0 &&
            offRouteM > prevOffRouteMeters + 4.0
        if (monotonicallyDiverging) {
            return NavFixFilterResult(rawPoint, isSuppressedSpike = false, keepSnapped = false)
        }

        val alignedWithSegment = !hasValidBearing ||
            segBearingDeg == null ||
            !segBearingDeg.isFinite() ||
            abs(GeoMath.shortestAngleDelta(bearingDeg, segBearingDeg)) <= 45f

        // 1. Poor GPS accuracy (> 30m) trying to yank the puck sideways off the active route
        if (accuracyMeters.isFinite() && accuracyMeters > NOISY_ACCURACY_THRESHOLD_M && alignedWithSegment) {
            return NavFixFilterResult(
                effectivePoint = snap.snappedPoint,
                isSuppressedSpike = true,
                keepSnapped = true
            )
        }

        // 2. Physically inconsistent sudden sideways displacement while heading stays straight
        val refBearing = prevBearingDeg?.takeIf { it.isFinite() } ?: segBearingDeg?.takeIf { it.isFinite() }
        if (prevPoint != null && refBearing != null && dtSec.isFinite() && dtSec in 0.15..4.0) {
            val totalDispM = GeoMath.distanceMeters(prevPoint, rawPoint)
            if (totalDispM >= LATERAL_SPIKE_MIN_DISPLACEMENT_M) {
                val moveBearing = GeoMath.bearingDegrees(prevPoint, rawPoint)
                val angleFromRefRad = Math.toRadians(abs(GeoMath.shortestAngleDelta(refBearing, moveBearing)).toDouble())
                val lateralDispM = totalDispM * sin(angleFromRefRad)
                val headingChangeDeg = if (hasValidBearing && prevBearingDeg != null && prevBearingDeg.isFinite()) {
                    abs(GeoMath.shortestAngleDelta(prevBearingDeg, bearingDeg)).toDouble()
                } else {
                    0.0
                }
                val safeSpeedMps = if (speedMps.isFinite() && speedMps > 0f) speedMps.toDouble() else 0.0
                val steeringRad = Math.toRadians(max(20.0, headingChangeDeg + 12.0))
                val maxPlausibleLateralM = max(
                    LATERAL_SPIKE_MIN_DISPLACEMENT_M,
                    safeSpeedMps * dtSec * sin(steeringRad) + 5.0
                )
                val jumpedAwayFromRoute = offRouteM > prevOffRouteMeters + 6.0 && offRouteM > 10.0
                if (jumpedAwayFromRoute &&
                    lateralDispM > maxPlausibleLateralM &&
                    headingChangeDeg <= LATERAL_SPIKE_MAX_HEADING_CHANGE_DEG &&
                    alignedWithSegment
                ) {
                    return NavFixFilterResult(
                        effectivePoint = snap.snappedPoint,
                        isSuppressedSpike = true,
                        keepSnapped = true
                    )
                }
            }
        }

        return NavFixFilterResult(rawPoint, isSuppressedSpike = false, keepSnapped = false)
    }
}

data class PrecomputedRouteGeometry(
    val points: List<GeoPoint>,
    val cumulativeDistances: DoubleArray,
    val segmentBearings: FloatArray,
    val totalLengthMeters: Double
)

object GeoMath {

    private const val EARTH_RADIUS_M = 6_371_000.0
    const val LOCAL_WINDOW_BACK = 5
    const val LOCAL_WINDOW_FORWARD = 40
    const val LOCAL_FALLBACK_THRESHOLD_M = 45.0
    const val SNAP_MAX_DISTANCE_M = 18.0
    const val SNAP_MAX_BEARING_DIFF_DEG = 45.0
    const val SNAP_HYSTERESIS_ALIGNED_MAX_DISTANCE_M = 30.0
    const val SNAP_HYSTERESIS_ALIGNED_BEARING_DEG = 35.0

    fun segmentBearingDegrees(polyline: List<GeoPoint>, segmentIndex: Int): Float? {
        if (polyline.size < 2) return null
        val idx = segmentIndex.coerceIn(0, polyline.lastIndex - 1)
        val a = polyline[idx]
        val b = polyline[idx + 1]
        if (distanceMeters(a, b) >= 0.5) return bearingDegrees(a, b)
        // Walk adjacent vertices up to 3 steps to avoid returning null on duplicate waypoint boundaries
        for (step in 1..3) {
            val fwd = idx + 1 + step
            if (fwd < polyline.size && distanceMeters(a, polyline[fwd]) >= 0.5) {
                return bearingDegrees(a, polyline[fwd])
            }
            val back = idx - step
            if (back >= 0 && distanceMeters(polyline[back], b) >= 0.5) {
                return bearingDegrees(polyline[back], b)
            }
        }
        return null
    }

    fun precomputeRoute(points: List<GeoPoint>): PrecomputedRouteGeometry {
        if (points.size < 2) {
            return PrecomputedRouteGeometry(points, DoubleArray(points.size), FloatArray(0), 0.0)
        }
        val segCount = points.size - 1
        val cumDist = DoubleArray(points.size)
        val segBearings = FloatArray(segCount)
        for (i in 0 until segCount) {
            val d = distanceMeters(points[i], points[i + 1])
            cumDist[i + 1] = cumDist[i] + d
            segBearings[i] = if (d >= 0.5) bearingDegrees(points[i], points[i + 1]) else Float.NaN
        }
        // Backfill degenerate zero-length segment bearings from nearest valid neighbor
        for (i in 0 until segCount) {
            if (segBearings[i].isNaN()) {
                segBearings[i] = segmentBearingDegrees(points, i) ?: Float.NaN
            }
        }
        return PrecomputedRouteGeometry(points, cumDist, segBearings, cumDist[segCount])
    }

    /**
     * Samples the exact coordinate and segment index at [distanceMeters] along [geom]
     * using O(log N) binary search on [PrecomputedRouteGeometry.cumulativeDistances].
     * Clamps safely to `[0, geom.totalLengthMeters]`.
     */
    fun pointAtDistanceAlongRoute(
        geom: PrecomputedRouteGeometry,
        distanceMeters: Double
    ): Pair<GeoPoint, Int>? {
        val pts = geom.points
        if (pts.size < 2 || !distanceMeters.isFinite()) return null
        val cum = geom.cumulativeDistances
        if (cum.size != pts.size) return null
        val segCount = pts.size - 1
        val d = distanceMeters.coerceIn(0.0, geom.totalLengthMeters)
        if (d <= 0.0) return pts.first() to 0
        if (d >= geom.totalLengthMeters) return pts.last() to (segCount - 1)

        var lo = 0
        var hi = segCount - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cum[mid + 1] < d) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val segIdx = lo.coerceIn(0, segCount - 1)
        val segStart = cum[segIdx]
        val segLen = cum[segIdx + 1] - segStart
        val t = if (segLen > 1e-6) ((d - segStart) / segLen).coerceIn(0.0, 1.0) else 0.0
        val a = pts[segIdx]
        val b = pts[segIdx + 1]
        val sampled = GeoPoint(
            lat = a.lat + (b.lat - a.lat) * t,
            lon = a.lon + (b.lon - a.lon) * t
        )
        return sampled to segIdx
    }

    private const val MIN_LOCAL_FORWARD_SEGMENTS = 4

    /**
     * Distance-bounded, bearing-aware map-matching onto a precomputed route polyline.
     * Prevents U-turn, roundabout, and overpass return-leg snapping jumps by scoring
     * candidate segments with off-route distance + heading mismatch + backward penalty.
     *
     * Uses [hintAlongMeters] (when provided) and guarantees at least [MIN_LOCAL_FORWARD_SEGMENTS]
     * segments ahead of [hintSegmentIndex] are always scanned so long straight highway segments
     * (> 260m) or pre-roundabout segments (> 70m) never freeze the puck at a turn vertex.
     */
    fun snapToPolylineBearingAware(
        point: GeoPoint,
        geom: PrecomputedRouteGeometry,
        hintSegmentIndex: Int?,
        bearingDeg: Float,
        hasValidBearing: Boolean,
        maxForwardWindowMeters: Double = 260.0,
        hintAlongMeters: Double? = null,
        speedMps: Float = 0f,
        relaxForwardPenalty: Boolean = false
    ): PolylineSnap {
        val polyline = geom.points
        if (polyline.isEmpty()) return PolylineSnap(point, 0, Double.MAX_VALUE, 0.0, 0.0)
        if (polyline.size == 1) return PolylineSnap(polyline[0], 0, distanceMeters(point, polyline[0]), 0.0, 0.0)

        val segCount = polyline.size - 1
        val cumDist = geom.cumulativeDistances
        val totalLen = geom.totalLengthMeters
        val fwdWindowM = maxForwardWindowMeters.coerceIn(30.0, 400.0)

        if (hintSegmentIndex != null) {
            val clampedHint = hintSegmentIndex.coerceIn(0, segCount - 1)
            val segStartAlong = cumDist[clampedHint]
            val effectiveHintAlong = if (hintAlongMeters != null && hintAlongMeters.isFinite() && hintAlongMeters >= segStartAlong) {
                hintAlongMeters.coerceAtMost(totalLen)
            } else {
                segStartAlong
            }
            var startSeg = clampedHint
            while (startSeg > 0 && effectiveHintAlong - cumDist[startSeg] < 35.0) startSeg--
            var endSeg = clampedHint
            while (endSeg < segCount - 1 && cumDist[endSeg + 1] - effectiveHintAlong < fwdWindowM) endSeg++
            // Always scan at least MIN_LOCAL_FORWARD_SEGMENTS past clampedHint so a single long
            // segment (> fwdWindowM) never hides the upcoming turn/exit/roundabout leg.
            endSeg = maxOf(endSeg, (clampedHint + MIN_LOCAL_FORWARD_SEGMENTS).coerceAtMost(segCount - 1))

            val localSnap = scanRangeWeighted(
                point = point,
                geom = geom,
                startSeg = startSeg,
                endSeg = endSeg,
                hintAlongMeters = effectiveHintAlong,
                bearingDeg = bearingDeg,
                hasValidBearing = hasValidBearing,
                speedMps = speedMps,
                relaxForwardPenalty = relaxForwardPenalty
            )
            val localSegBrng = geom.segmentBearings.getOrNull(localSnap.segmentIndex)?.takeIf { it.isFinite() }
            val severeHeadingMismatch = hasValidBearing && bearingDeg.isFinite() && localSegBrng != null &&
                abs(shortestAngleDelta(bearingDeg, localSegBrng)) > 65f
            val clampedToWindowEnd = localSnap.segmentIndex == endSeg &&
                endSeg < segCount - 1 &&
                localSnap.distanceOffRouteMeters > 12.0
            if (!clampedToWindowEnd &&
                localSnap.distanceOffRouteMeters <= 65.0 &&
                !(localSnap.distanceOffRouteMeters > 28.0 && severeHeadingMismatch)
            ) {
                return localSnap
            }
        }
        val fallbackHintAlong = hintAlongMeters?.takeIf { it.isFinite() }
            ?: hintSegmentIndex?.let { cumDist[it.coerceIn(0, segCount - 1)] }
        return scanRangeWeighted(
            point = point,
            geom = geom,
            startSeg = 0,
            endSeg = segCount - 1,
            hintAlongMeters = fallbackHintAlong,
            bearingDeg = bearingDeg,
            hasValidBearing = hasValidBearing,
            speedMps = speedMps,
            relaxForwardPenalty = relaxForwardPenalty
        )
    }

    private fun scanRangeWeighted(
        point: GeoPoint,
        geom: PrecomputedRouteGeometry,
        startSeg: Int,
        endSeg: Int,
        hintAlongMeters: Double?,
        bearingDeg: Float,
        hasValidBearing: Boolean,
        speedMps: Float = 0f,
        relaxForwardPenalty: Boolean = false
    ): PolylineSnap {
        val polyline = geom.points
        val cumDist = geom.cumulativeDistances
        val segBearings = geom.segmentBearings
        val totalLen = geom.totalLengthMeters

        var bestCost = Double.MAX_VALUE
        var bestDist = Double.MAX_VALUE
        var bestPoint = polyline[startSeg]
        var bestSegIdx = startSeg
        var bestAlong = cumDist[startSeg]

        val cosLat = cos(Math.toRadians(point.lat))
        val px = point.lon * cosLat
        val py = point.lat
        val validBrng = hasValidBearing && bearingDeg.isFinite()
        val unpenalizedForwardM = max(
            35.0,
            if (speedMps.isFinite() && speedMps > 0f) speedMps.toDouble() * 2.5 else 0.0
        )

        for (i in startSeg..endSeg) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val segLen = cumDist[i + 1] - cumDist[i]

            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            val projLat = a.lat + t * (b.lat - a.lat)
            val projLon = a.lon + t * (b.lon - a.lon)
            // Fast equirectangular distance in meters for inner loop
            val dLatM = (projLat - point.lat) * 111_195.0
            val dLonM = (projLon - point.lon) * 111_195.0 * cosLat
            val dApprox = sqrt(dLatM * dLatM + dLonM * dLonM)

            var cost = dApprox
            if (validBrng && i < segBearings.size) {
                val sb = segBearings[i]
                if (sb.isFinite()) {
                    val diff = abs(shortestAngleDelta(bearingDeg, sb)).toDouble()
                    if (diff > 35.0) {
                        cost += (diff - 35.0) * 0.45
                    }
                    if (diff > 110.0) {
                        cost += 28.0
                    }
                }
            }
            val along = cumDist[i] + segLen * t
            if (hintAlongMeters != null) {
                if (along < hintAlongMeters - 8.0) {
                    cost += ((hintAlongMeters - along) * 0.25).coerceAtMost(35.0)
                } else if (!relaxForwardPenalty && along > hintAlongMeters + unpenalizedForwardM) {
                    // Prevent leaping across tight roundabout arcs or hairpin loops straight onto
                    // the exit leg when the exit chord lies physically close to the entry leg.
                    cost += ((along - hintAlongMeters - unpenalizedForwardM) * 0.40).coerceAtMost(55.0)
                }
            }

            if (cost < bestCost) {
                bestCost = cost
                bestDist = dApprox
                bestPoint = GeoPoint(projLat, projLon)
                bestSegIdx = i
                bestAlong = along
            }
        }

        // Refine exact Haversine distance only once for the winning segment
        val exactDist = distanceMeters(point, bestPoint)
        return PolylineSnap(
            snappedPoint = bestPoint,
            segmentIndex = bestSegIdx,
            distanceOffRouteMeters = exactDist,
            distanceAlongRouteMeters = bestAlong,
            totalRouteLengthMeters = totalLen
        )
    }

    /**
     * Returns true when [snap] is aligned with the active route segment:
     * - Standard entry threshold: within [maxDistanceMeters] (default 18 m) and bearing within
     *   [maxBearingDiffDeg] (default 45 deg).
     * - Heading-aligned hysteresis ([wasSnapped] == true): keeps the puck smoothly snapped up to
     *   [SNAP_HYSTERESIS_ALIGNED_MAX_DISTANCE_M] (30 m) lateral distance whenever travel heading
     *   aligns with the route segment within [SNAP_HYSTERESIS_ALIGNED_BEARING_DEG] (35 deg),
     *   preventing brief unsnap/resnap flickers on 5-lane expressways.
     */
    fun isSnapAligned(
        snap: PolylineSnap,
        polyline: List<GeoPoint>,
        actualBearingDeg: Float,
        hasValidBearing: Boolean,
        maxDistanceMeters: Double = SNAP_MAX_DISTANCE_M,
        maxBearingDiffDeg: Double = SNAP_MAX_BEARING_DIFF_DEG,
        wasSnapped: Boolean = false
    ): Boolean {
        val segBearing = segmentBearingDegrees(polyline, snap.segmentIndex)
        val bearingDiff = if (hasValidBearing && actualBearingDeg.isFinite() && segBearing != null) {
            abs(shortestAngleDelta(actualBearingDeg, segBearing)).toDouble()
        } else {
            null
        }
        if (bearingDiff != null && bearingDiff > maxBearingDiffDeg) return false
        val effectiveMaxDist = if (wasSnapped && bearingDiff != null && bearingDiff <= SNAP_HYSTERESIS_ALIGNED_BEARING_DEG) {
            maxOf(maxDistanceMeters, SNAP_HYSTERESIS_ALIGNED_MAX_DISTANCE_M)
        } else {
            maxDistanceMeters
        }
        return snap.distanceOffRouteMeters <= effectiveMaxDist
    }

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /**
     * Shortest signed angle delta in [-180, 180] from [fromDeg] to [toDeg] for smooth bearing interpolation.
     */
    fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
        var delta = (toDeg - fromDeg) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return delta
    }

    /**
     * Speed-adaptive navigation camera: city (~16.8 zoom / 48 deg tilt) -> highway (~15.0 zoom / 55 deg tilt).
     */
    fun speedAdaptiveCamera(speedKmh: Int): Pair<Double, Double> {
        val t = ((speedKmh - 30).toDouble() / 80.0).coerceIn(0.0, 1.0)
        val zoom = 16.8 - (1.8 * t)
        val tilt = 48.0 + (7.0 * t)
        return zoom to tilt
    }

    /**
     * Projects [point] onto [polyline].
     * When [hintSegmentIndex] is provided, searches a forward-biased local window
     * `[hint - 5, hint + 40]` first and only falls back to a full-route scan if
     * off-route distance exceeds 45m — preventing backward/return-leg jumps on U-turns
     * and cloverleaf interchanges.
     */
    fun snapToPolyline(
        point: GeoPoint,
        polyline: List<GeoPoint>,
        hintSegmentIndex: Int? = null
    ): PolylineSnap {
        if (polyline.isEmpty()) {
            return PolylineSnap(point, 0, Double.MAX_VALUE, 0.0, 0.0)
        }
        if (polyline.size == 1) {
            return PolylineSnap(polyline[0], 0, distanceMeters(point, polyline[0]), 0.0, 0.0)
        }

        val segCount = polyline.size - 1
        val cumDist = DoubleArray(polyline.size)
        for (i in 0 until segCount) {
            cumDist[i + 1] = cumDist[i] + distanceMeters(polyline[i], polyline[i + 1])
        }
        val totalLen = cumDist[segCount]

        if (hintSegmentIndex != null) {
            val clampedHint = hintSegmentIndex.coerceIn(0, segCount - 1)
            val startSeg = (clampedHint - LOCAL_WINDOW_BACK).coerceAtLeast(0)
            val endSeg = (clampedHint + LOCAL_WINDOW_FORWARD).coerceAtMost(segCount - 1)
            val localSnap = scanRange(point, polyline, cumDist, totalLen, startSeg, endSeg)
            if (localSnap.distanceOffRouteMeters <= LOCAL_FALLBACK_THRESHOLD_M) {
                return localSnap
            }
        }

        return scanRange(point, polyline, cumDist, totalLen, 0, segCount - 1)
    }

    private fun scanRange(
        point: GeoPoint,
        polyline: List<GeoPoint>,
        cumDist: DoubleArray,
        totalLen: Double,
        startSeg: Int,
        endSeg: Int
    ): PolylineSnap {
        var bestDist = Double.MAX_VALUE
        var bestPoint = polyline[startSeg]
        var bestSegIdx = startSeg
        var bestAlong = cumDist[startSeg]

        val cosLat = cos(Math.toRadians(point.lat))
        val px = point.lon * cosLat
        val py = point.lat

        for (i in startSeg..endSeg) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val segLen = cumDist[i + 1] - cumDist[i]

            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
            val d = distanceMeters(point, proj)

            if (d < bestDist) {
                bestDist = d
                bestPoint = proj
                bestSegIdx = i
                bestAlong = cumDist[i] + segLen * t
            }
        }

        return PolylineSnap(
            snappedPoint = bestPoint,
            segmentIndex = bestSegIdx,
            distanceOffRouteMeters = bestDist,
            distanceAlongRouteMeters = bestAlong,
            totalRouteLengthMeters = totalLen
        )
    }

    /**
     * Slices [polyline] strictly from the exact forward-snapped coordinate [snappedPoint]
     * on [segmentIndex] to the end of the route, eliminating any stale tail behind the vehicle.
     */
    fun remainingRoutePoints(
        polyline: List<GeoPoint>,
        snappedPoint: GeoPoint,
        segmentIndex: Int
    ): List<GeoPoint> {
        if (polyline.isEmpty()) return emptyList()
        if (polyline.size == 1) return listOf(polyline[0])
        val safeSeg = segmentIndex.coerceIn(0, polyline.lastIndex - 1)
        val nextIdx = safeSeg + 1
        val nextPt = polyline[nextIdx]
        val skipNext = distanceMeters(snappedPoint, nextPt) < 0.5 && nextIdx < polyline.lastIndex
        val startIdx = if (skipNext) nextIdx + 1 else nextIdx
        val result = ArrayList<GeoPoint>(polyline.size - startIdx + 1)
        result.add(snappedPoint)
        for (i in startIdx..polyline.lastIndex) {
            result.add(polyline[i])
        }
        return result
    }

    /**
     * Convenience overload that snaps [point] onto [polyline] (forward-biased by [hintSegmentIndex])
     * and returns the remaining polyline starting strictly at the projected coordinate.
     */
    fun remainingRoutePoints(
        polyline: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int? = null
    ): List<GeoPoint> {
        if (polyline.size < 2) return polyline
        val snap = snapToPolyline(point, polyline, hintSegmentIndex)
        return remainingRoutePoints(polyline, snap.snappedPoint, snap.segmentIndex)
    }

    /**
     * Minimum distance in meters from [point] to any segment in [polyline].
     */
    fun distanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double =
        snapToPolyline(point, polyline).distanceOffRouteMeters

    /**
     * Detects the closest traffic incident within [maxOffRouteMeters] (default 80m) of the
     * remaining route polyline and within [maxAheadMeters] (default 1500m) ahead of the user.
     */
    fun findUpcomingIncident(
        incidents: List<com.sahl.maps.data.TrafficIncident>,
        routePoints: List<GeoPoint>,
        traversedPointIndex: Int,
        maxOffRouteMeters: Double = 80.0,
        maxAheadMeters: Double = 1500.0
    ): com.sahl.maps.data.TrafficIncident? {
        if (incidents.isEmpty() || routePoints.size < 2) return null
        val startIdx = traversedPointIndex.coerceIn(0, routePoints.lastIndex - 1)
        val remaining = routePoints.subList(startIdx, routePoints.size)
        var best: com.sahl.maps.data.TrafficIncident? = null
        var bestAhead = Double.MAX_VALUE
        for (inc in incidents) {
            val snap = snapToPolyline(inc.point, remaining)
            if (snap.distanceOffRouteMeters <= maxOffRouteMeters &&
                snap.distanceAlongRouteMeters in 1.0..maxAheadMeters &&
                snap.distanceAlongRouteMeters < bestAhead
            ) {
                bestAhead = snap.distanceAlongRouteMeters
                best = inc
            }
        }
        return best
    }

    /**
     * Projects [origin] forward by [distanceMeters] along [bearingDeg] (spherical Earth),
     * used for 3D navigation camera look-ahead so the car sits in the lower third of the viewport.
     */
    fun projectPoint(origin: GeoPoint, bearingDeg: Double, distanceMeters: Double): GeoPoint {
        if (!origin.lat.isFinite() || !origin.lon.isFinite() ||
            !bearingDeg.isFinite() || !distanceMeters.isFinite() || distanceMeters <= 0.0
        ) return origin
        val angDist = distanceMeters / EARTH_RADIUS_M
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.lat)
        val lon1 = Math.toRadians(origin.lon)

        val sinLat2 = (sin(lat1) * cos(angDist) + cos(lat1) * sin(angDist) * cos(brng)).coerceIn(-1.0, 1.0)
        val lat2 = asin(sinLat2)
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angDist) * cos(lat1),
            cos(angDist) - sin(lat1) * sin(lat2)
        )
        return GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    /**
     * Finds the nearest active Waze-style [RoadReport] within [corridorMeters] of the remaining route
     * and within [lookaheadMeters] ahead of the driver, returning the report and distance in meters.
     */
    fun findUpcomingReport(
        reports: List<com.sahl.maps.data.RoadReport>,
        routePoints: List<GeoPoint>,
        traversedPointIndex: Int,
        lookaheadMeters: Double = 850.0,
        corridorMeters: Double = 90.0
    ): Pair<com.sahl.maps.data.RoadReport, Int>? {
        if (reports.isEmpty() || routePoints.size < 2) return null
        val startIdx = traversedPointIndex.coerceIn(0, routePoints.lastIndex - 1)
        val remaining = routePoints.subList(startIdx, routePoints.size)
        var best: com.sahl.maps.data.RoadReport? = null
        var bestAhead = Double.MAX_VALUE
        for (rep in reports) {
            val snap = snapToPolyline(rep.point, remaining)
            if (snap.distanceOffRouteMeters <= corridorMeters &&
                snap.distanceAlongRouteMeters in 1.0..lookaheadMeters &&
                snap.distanceAlongRouteMeters < bestAhead
            ) {
                bestAhead = snap.distanceAlongRouteMeters
                best = rep
            }
        }
        return best?.let { it to bestAhead.roundToInt() }
    }
}

/**
 * Lightweight astronomical prayer-time estimator (Umm al-Qura / Qatar angle convention)
 * so Sahl Maps can show "Arrives 18 min before Maghrib" offline without extra permissions.
 */
object PrayerEtaHelper {

    enum class Prayer { FAJR, DHUHR, ASR, MAGHRIB, ISHA }

    data class PrayerArrivalHint(
        val prayer: Prayer,
        val minutesBeforePrayer: Int
    )

    data class PrayerUrgency(
        val prayer: Prayer,
        val minutesUntilPrayer: Int,
        val arrivesAfterAdhan: Boolean
    )

    const val MOSQUE_PROMPT_WINDOW_MIN = 20

    private fun computeScheduleHours(
        location: GeoPoint,
        millis: Long,
        timeZone: TimeZone
    ): List<Pair<Prayer, Double>> {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val tzHours = timeZone.getOffset(millis) / 3_600_000.0

        val b = Math.toRadians((360.0 / 365.0) * (dayOfYear - 81))
        val eotMinutes = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val decl = Math.toRadians(23.44 * sin(Math.toRadians((360.0 / 365.0) * (284 + dayOfYear))))
        val latRad = Math.toRadians(location.lat)

        val solarNoon = 12.0 + tzHours - (location.lon / 15.0) - (eotMinutes / 60.0)

        fun hourAngle(altitudeDeg: Double): Double? {
            val cosH = (sin(Math.toRadians(altitudeDeg)) - sin(latRad) * sin(decl)) /
                (cos(latRad) * cos(decl))
            if (!cosH.isFinite() || cosH < -1.0 || cosH > 1.0) return null
            return Math.toDegrees(acos(cosH)) / 15.0
        }

        val fajrH = hourAngle(-18.5)?.let { solarNoon - it }
        val dhuhrH = solarNoon + 2.0 / 60.0
        val asrAlt = Math.toDegrees(atan(1.0 / (1.0 + tan(abs(latRad - decl)))))
        val asrH = hourAngle(asrAlt)?.let { solarNoon + it }
        val maghribH = hourAngle(-0.833)?.let { solarNoon + it }
        val ishaH = maghribH?.plus(1.5) // Umm al-Qura 90 min after Maghrib

        return listOfNotNull(
            fajrH?.let { Prayer.FAJR to it },
            Prayer.DHUHR to dhuhrH,
            asrH?.let { Prayer.ASR to it },
            maghribH?.let { Prayer.MAGHRIB to it },
            ishaH?.let { Prayer.ISHA to it }
        ).filter { (_, h) -> h.isFinite() }
    }

    fun computeHint(
        location: GeoPoint,
        etaMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): PrayerArrivalHint? {
        if (!location.lat.isFinite() || !location.lon.isFinite()) return null
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = etaMillis }
        val arrivalHour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
        val schedule = computeScheduleHours(location, etaMillis, timeZone)

        val upcoming = schedule
            .map { (p, h) -> p to ((h - arrivalHour) * 60.0).roundToInt() }
            .firstOrNull { (_, diffMin) -> diffMin in 5..60 }
            ?: return null

        return PrayerArrivalHint(upcoming.first, upcoming.second)
    }

    /**
     * Triggers the one-tap "Mosque on route" prompt during active navigation when:
     * - the next prayer is within [MOSQUE_PROMPT_WINDOW_MIN] (20 min) of [nowMillis], OR
     * - arrival ETA ([nowMillis] + [remainingSeconds]) is after the next prayer adhan.
     */
    fun computeMosquePrompt(
        location: GeoPoint,
        nowMillis: Long,
        remainingSeconds: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): PrayerUrgency? {
        if (!location.lat.isFinite() || !location.lon.isFinite()) return null
        val safeRemSec = remainingSeconds.coerceAtLeast(0)
        val calNow = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val nowHour = calNow.get(Calendar.HOUR_OF_DAY) +
            calNow.get(Calendar.MINUTE) / 60.0 +
            calNow.get(Calendar.SECOND) / 3600.0
        val arrivalHour = nowHour + safeRemSec / 3600.0

        val schedule = computeScheduleHours(location, nowMillis, timeZone)
        val next = schedule.firstOrNull { (_, h) -> h >= nowHour } ?: return null
        val minUntil = ((next.second - nowHour) * 60.0).roundToInt().coerceAtLeast(0)
        val arrivesAfter = arrivalHour >= next.second

        return if (minUntil <= MOSQUE_PROMPT_WINDOW_MIN || arrivesAfter) {
            PrayerUrgency(
                prayer = next.first,
                minutesUntilPrayer = minUntil,
                arrivesAfterAdhan = arrivesAfter
            )
        } else {
            null
        }
    }
}
