package com.sahl.maps.ui.map

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.ManeuverZoomPolicy
import com.sahl.maps.nav.PrecomputedRouteGeometry
import com.sahl.maps.ui.MapRouteRenderer
import org.maplibre.geojson.Point

/**
 * Pure route geometry, corner smoothing, polyline slicing/projection, camera pose
 * interpolation, adaptive zoom, turn-arrow geometry, and trim-gate math extracted
 * from [MapRouteRenderer].
 */
internal object MapRouteGeometryMath {

    private const val SMOOTH_PASS1_MAX_DEV_M = 1.15
    private const val SMOOTH_PASS2_MAX_DEV_M = 0.35

    internal data class SegmentProjection(
        val segmentIndex: Int,
        val t: Double,
        val projected: GeoPoint,
        val distSqMeters: Double
    )

    internal fun projectOntoPolyline(
        points: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int
    ): SegmentProjection? {
        if (points.size < 2 || !point.lat.isFinite() || !point.lon.isFinite()) return null
        val lastSeg = points.lastIndex - 1
        val safeHint = hintSegmentIndex.coerceIn(0, lastSeg)
        val winStart = maxOf(0, safeHint - 3)
        val winEnd = minOf(lastSeg, safeHint + 10)
        val bestLocal = scanSegmentWindow(points, point, winStart, winEnd)
        if (bestLocal != null && bestLocal.distSqMeters <= 40.0 * 40.0) {
            return bestLocal
        }
        return scanSegmentWindow(points, point, 0, lastSeg) ?: bestLocal
    }

    private fun scanSegmentWindow(
        points: List<GeoPoint>,
        point: GeoPoint,
        fromSeg: Int,
        toSeg: Int
    ): SegmentProjection? {
        val cosLat = kotlin.math.cos(Math.toRadians(point.lat)).coerceAtLeast(0.1)
        val mPerDegLat = 111_320.0
        val mPerDegLon = 111_320.0 * cosLat
        var best: SegmentProjection? = null
        var bestDistSq = Double.POSITIVE_INFINITY
        for (i in fromSeg..toSeg) {
            val a = points[i]
            val b = points[i + 1]
            val ax = (a.lon - point.lon) * mPerDegLon
            val ay = (a.lat - point.lat) * mPerDegLat
            val bx = (b.lon - point.lon) * mPerDegLon
            val by = (b.lat - point.lat) * mPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 1e-9) {
                ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val px = ax + dx * t
            val py = ay + dy * t
            val dSq = px * px + py * py
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                val proj = GeoPoint(
                    lat = a.lat + (b.lat - a.lat) * t,
                    lon = a.lon + (b.lon - a.lon) * t
                )
                best = SegmentProjection(i, t, proj, dSq)
            }
        }
        return best
    }

    private fun runClampedCornerRoundPass(
        points: List<GeoPoint>,
        maxDeviationM: Double
    ): MapRouteRenderer.SmoothedRoute {
        if (points.size < 3) {
            return MapRouteRenderer.SmoothedRoute(points, IntArray(points.size) { it })
        }
        val out = ArrayList<GeoPoint>(points.size * 2)
        val mapping = IntArray(points.size)
        out.add(points[0])
        mapping[0] = 0
        for (i in 1 until points.lastIndex) {
            val prev = points[i - 1]
            val cur = points[i]
            val next = points[i + 1]
            val d1 = GeoMath.distanceMeters(prev, cur)
            val d2 = GeoMath.distanceMeters(cur, next)
            val b1 = GeoMath.bearingDegrees(prev, cur)
            val b2 = GeoMath.bearingDegrees(cur, next)
            val turnAbs = kotlin.math.abs(GeoMath.shortestAngleDelta(b1, b2))
            if (d1 >= 4.0 && d2 >= 4.0 && turnAbs in 10f..160f) {
                val isTightCurve = minOf(d1, d2) < 12.0 && turnAbs > 22f
                val isSharpTurnOrRamp = turnAbs >= 45f
                val effectiveMaxDev = when {
                    isTightCurve -> minOf(maxDeviationM, 0.45)
                    isSharpTurnOrRamp -> minOf(maxDeviationM, 0.65)
                    else -> maxDeviationM
                }
                val maxCutCap = if (isSharpTurnOrRamp) 2.5 else 4.5
                val sinHalf = kotlin.math.sin(Math.toRadians(turnAbs / 2.0)).coerceAtLeast(0.05)
                val maxCutForDev = effectiveMaxDev / sinHalf
                val cutM = minOf(maxCutCap, maxCutForDev, d1 * 0.25, d2 * 0.25)
                val t1 = cutM / d1
                val t2 = cutM / d2
                val pIn = GeoPoint(
                    lat = prev.lat + (cur.lat - prev.lat) * (1.0 - t1),
                    lon = prev.lon + (cur.lon - prev.lon) * (1.0 - t1)
                )
                val pOut = GeoPoint(
                    lat = cur.lat + (next.lat - cur.lat) * t2,
                    lon = cur.lon + (next.lon - cur.lon) * t2
                )
                mapping[i] = out.size
                out.add(pIn)
                out.add(pOut)
            } else {
                mapping[i] = out.size
                out.add(cur)
            }
        }
        mapping[points.lastIndex] = out.size
        out.add(points.last())
        return MapRouteRenderer.SmoothedRoute(out, mapping)
    }

    fun smoothRouteCorners(points: List<GeoPoint>): MapRouteRenderer.SmoothedRoute {
        if (points.size < 3) {
            return MapRouteRenderer.SmoothedRoute(points, IntArray(points.size) { it })
        }
        val pass1 = runClampedCornerRoundPass(points, SMOOTH_PASS1_MAX_DEV_M)
        val pass2 = runClampedCornerRoundPass(pass1.points, SMOOTH_PASS2_MAX_DEV_M)
        val combinedMapping = IntArray(points.size) { i ->
            pass2.originalToSmoothedIndex[pass1.originalToSmoothedIndex[i]]
        }
        val guarded = ArrayList<GeoPoint>(pass2.points.size)
        var hintSeg = 0
        for (i in pass2.points.indices) {
            val pt = pass2.points[i]
            if (i == 0 || i == pass2.points.lastIndex) {
                guarded.add(pt)
                continue
            }
            val proj = projectOntoPolyline(points, pt, hintSeg)
            if (proj != null) {
                hintSeg = proj.segmentIndex
                val distM = kotlin.math.sqrt(proj.distSqMeters)
                if (distM > MapRouteRenderer.MAX_SMOOTH_DEVIATION_M && distM > 0.001) {
                    val ratio = MapRouteRenderer.MAX_SMOOTH_DEVIATION_M / distM
                    guarded.add(
                        GeoPoint(
                            lat = proj.projected.lat + (pt.lat - proj.projected.lat) * ratio,
                            lon = proj.projected.lon + (pt.lon - proj.projected.lon) * ratio
                        )
                    )
                } else {
                    guarded.add(pt)
                }
            } else {
                guarded.add(pt)
            }
        }
        return MapRouteRenderer.SmoothedRoute(guarded, combinedMapping)
    }

    fun sliceRouteAtPoint(
        points: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int = 0
    ): MapRouteRenderer.FractionalRouteSlice? {
        val proj = projectOntoPolyline(points, point, hintSegmentIndex) ?: return null
        val segIdx = proj.segmentIndex
        val splitPt = proj.projected

        val traversed = ArrayList<GeoPoint>(segIdx + 2)
        for (i in 0..segIdx) {
            traversed.add(points[i])
        }
        if (proj.t >= 1e-4) {
            traversed.add(splitPt)
        }

        val ahead = ArrayList<GeoPoint>(points.size - segIdx + 1)
        val skipNext = proj.t > 1.0 - 1e-4 && segIdx + 1 < points.lastIndex
        ahead.add(splitPt)
        val startNext = if (skipNext) segIdx + 2 else segIdx + 1
        for (i in startNext..points.lastIndex) {
            ahead.add(points[i])
        }

        return MapRouteRenderer.FractionalRouteSlice(
            segmentIndex = segIdx,
            splitPoint = splitPt,
            traversed = traversed,
            ahead = ahead
        )
    }

    fun sliceTrafficSegment(
        points: List<GeoPoint>,
        secStart: Int,
        secEnd: Int,
        splitSegmentIndex: Int,
        splitPoint: GeoPoint
    ): List<GeoPoint>? {
        if (points.size < 2) return null
        val s = secStart.coerceIn(0, points.lastIndex)
        val e = secEnd.coerceIn(s, points.lastIndex)
        if (e <= splitSegmentIndex || e - s < 1) return null
        return if (s <= splitSegmentIndex) {
            val res = ArrayList<GeoPoint>(e - splitSegmentIndex + 1)
            res.add(splitPoint)
            for (i in (splitSegmentIndex + 1)..e) {
                res.add(points[i])
            }
            if (res.size >= 2) res else null
        } else {
            points.subList(s, e + 1)
        }
    }

    fun sampleSplineTangentBearing(
        geom: PrecomputedRouteGeometry,
        distanceMeters: Double,
        lookWindowM: Double = 6.0
    ): Float? {
        if (geom.points.size < 2 || geom.totalLengthMeters < 0.5 || !distanceMeters.isFinite()) return null
        val d = distanceMeters.coerceIn(0.0, geom.totalLengthMeters)
        val half = (lookWindowM * 0.5).coerceAtLeast(1.0)
        val dBack = (d - half).coerceAtLeast(0.0)
        val dFwd = (d + half).coerceAtMost(geom.totalLengthMeters)
        val pBack = GeoMath.pointAtDistanceAlongRoute(geom, dBack)?.first ?: return null
        val pFwd = GeoMath.pointAtDistanceAlongRoute(geom, dFwd)?.first ?: return null
        if (GeoMath.distanceMeters(pBack, pFwd) < 0.25) {
            val seg = GeoMath.pointAtDistanceAlongRoute(geom, d)?.second ?: 0
            return geom.segmentBearings.getOrNull(seg)?.takeIf { it.isFinite() }
        }
        return GeoMath.bearingDegrees(pBack, pFwd)
    }

    fun computePredictiveBearing(
        currentPos: GeoPoint,
        fallbackBearing: Float,
        routePoints: List<GeoPoint>,
        hintSegmentIndex: Int,
        lookAheadMeters: Double = 32.0,
        distanceToNextStepMeters: Int = Int.MAX_VALUE
    ): Float {
        if (distanceToNextStepMeters in 1..80) return fallbackBearing
        if (routePoints.size < 2) return fallbackBearing
        val proj = projectOntoPolyline(routePoints, currentPos, hintSegmentIndex) ?: return fallbackBearing
        val targetDist = lookAheadMeters.coerceIn(8.0, 40.0)
        var walked = 0.0
        var prev = proj.projected
        var idx = proj.segmentIndex + 1
        var aheadPos = routePoints.last()
        while (idx <= routePoints.lastIndex) {
            val next = routePoints[idx]
            val segLen = GeoMath.distanceMeters(prev, next)
            if (walked + segLen >= targetDist && segLen > 1e-4) {
                val rem = (targetDist - walked) / segLen
                aheadPos = GeoPoint(
                    lat = prev.lat + (next.lat - prev.lat) * rem,
                    lon = prev.lon + (next.lon - prev.lon) * rem
                )
                walked = targetDist
                break
            }
            walked += segLen
            prev = next
            aheadPos = next
            idx++
        }
        return if (walked >= 6.0) GeoMath.bearingDegrees(proj.projected, aheadPos) else fallbackBearing
    }

    /**
     * Walks backward or forward from [proj] along [routePoints] by [distanceMeters] and returns
     * the interpolated point and actual walked distance.
     */
    private fun walkPolylineFromProjection(
        routePoints: List<GeoPoint>,
        proj: SegmentProjection,
        distanceMeters: Double,
        forward: Boolean
    ): Pair<GeoPoint, Double> {
        var walked = 0.0
        var prev = proj.projected
        var idx = if (forward) proj.segmentIndex + 1 else proj.segmentIndex
        while (idx in routePoints.indices) {
            val next = routePoints[idx]
            val segLen = GeoMath.distanceMeters(prev, next)
            if (walked + segLen >= distanceMeters && segLen > 1e-4) {
                val rem = (distanceMeters - walked) / segLen
                return GeoPoint(
                    lat = prev.lat + (next.lat - prev.lat) * rem,
                    lon = prev.lon + (next.lon - prev.lon) * rem
                ) to distanceMeters
            }
            walked += segLen
            prev = next
            idx = if (forward) idx + 1 else idx - 1
        }
        return prev to walked
    }

    /**
     * Damps transient camera whiplash inside small roundabouts (~15–35 m diameter) where the
     * instantaneous spline tangent swings ~35° sideways while the 50–65 m lookahead chord
     * continues straight along the approach road. Genuine 90° turns (where the approach and
     * 55 m lookahead chord diverge sharply) rotate crisply with zero damping.
     */
    fun computeStabilizedCameraBearing(
        currentPos: GeoPoint,
        puckBearing: Float,
        routePoints: List<GeoPoint>?,
        hintSegmentIndex: Int,
        lookAheadChordMeters: Double = 58.0,
        lookBackChordMeters: Double = 25.0
    ): Float {
        if (!puckBearing.isFinite()) return 0f
        val normPuck = ((puckBearing % 360f) + 360f) % 360f
        if (routePoints == null || routePoints.size < 2) return normPuck
        val proj = projectOntoPolyline(routePoints, currentPos, hintSegmentIndex) ?: return normPuck

        val (aheadPt, aheadWalked) = walkPolylineFromProjection(routePoints, proj, lookAheadChordMeters.coerceIn(45.0, 75.0), forward = true)
        if (aheadWalked < 30.0) return normPuck

        val (backPt, backWalked) = walkPolylineFromProjection(routePoints, proj, lookBackChordMeters.coerceIn(15.0, 40.0), forward = false)
        val chordAhead = GeoMath.bearingDegrees(proj.projected, aheadPt)
        if (!chordAhead.isFinite()) return normPuck

        // Use the through-chord (backPt -> aheadPt) vs forward chord (proj -> aheadPt) to tell
        // a straight-through small roundabout apart from a genuine 90° turn:
        // - Small roundabout straight-through: puck swings ±35° sideways on the inner arc, while
        //   the through-chord and forward chord stay aligned within <= 20°.
        // - Genuine 90° corner: through-chord and forward chord diverge sharply (> 20°), so we
        //   never damp the camera rotation.
        val deflectionFromChord = kotlin.math.abs(GeoMath.shortestAngleDelta(normPuck, chordAhead))
        if (deflectionFromChord < 14f) return normPuck

        val throughAlignmentDeg = if (backWalked >= 10.0) {
            val throughChord = GeoMath.bearingDegrees(backPt, aheadPt)
            if (throughChord.isFinite()) kotlin.math.abs(GeoMath.shortestAngleDelta(throughChord, chordAhead)) else 90f
        } else {
            // Near route start with no lookback: only treat as transient roundabout swing if modest.
            if (deflectionFromChord <= 48f) 0f else 90f
        }

        if (throughAlignmentDeg > 20f) return normPuck

        // Smooth ramp: 14° -> weight 0.65, >= 28° -> weight 0.85 toward the stable exit chord.
        val t = ((deflectionFromChord - 14f) / 14f).coerceIn(0f, 1f)
        val chordWeight = 0.65f + t * 0.20f
        val delta = GeoMath.shortestAngleDelta(normPuck, chordAhead)
        return ((normPuck + delta * chordWeight) % 360f + 360f) % 360f
    }

    fun smoothScalar(current: Double, target: Double, dtSec: Float, tauSec: Float): Double {
        if (!current.isFinite() || !target.isFinite()) return target
        val alpha = 1.0 - kotlin.math.exp((-dtSec.coerceAtLeast(0.001f) / tauSec.coerceAtLeast(0.01f)).toDouble())
        return current + (target - current) * alpha
    }

    fun smoothBearingCircular(
        currentDeg: Float,
        targetDeg: Float,
        dtSec: Float,
        tauSec: Float = 0.28f
    ): Float {
        if (!currentDeg.isFinite()) return if (targetDeg.isFinite()) ((targetDeg % 360f) + 360f) % 360f else 0f
        if (!targetDeg.isFinite()) return ((currentDeg % 360f) + 360f) % 360f
        val safeDt = dtSec.coerceIn(0.001f, 0.1f).toDouble()
        val safeTau = tauSec.coerceAtLeast(0.01f).toDouble()
        val alpha = (1.0 - kotlin.math.exp(-safeDt / safeTau)).toFloat()
        val delta = GeoMath.shortestAngleDelta(currentDeg, targetDeg)
        return ((currentDeg + delta * alpha) % 360f + 360f) % 360f
    }

    fun cubicEaseOut(t: Double): Double {
        if (!t.isFinite()) return 1.0
        val u = t.coerceIn(0.0, 1.0)
        val inv = 1.0 - u
        return 1.0 - inv * inv * inv
    }

    fun interpolateCameraSwoop(
        from: MapRouteRenderer.CameraPose,
        to: MapRouteRenderer.CameraPose,
        progress: Double
    ): MapRouteRenderer.CameraPose {
        if (!from.target.lat.isFinite() || !from.target.lon.isFinite() ||
            !from.bearing.isFinite() || !from.zoom.isFinite() || !from.pitch.isFinite()
        ) {
            return to
        }
        val e = cubicEaseOut(progress)
        val lat = from.target.lat + (to.target.lat - from.target.lat) * e
        val lon = from.target.lon + (to.target.lon - from.target.lon) * e
        val bDelta = GeoMath.shortestAngleDelta(from.bearing, to.bearing)
        val bearing = ((from.bearing + bDelta * e.toFloat()) % 360f + 360f) % 360f
        val zoom = from.zoom + (to.zoom - from.zoom) * e
        val pitch = from.pitch + (to.pitch - from.pitch) * e
        return MapRouteRenderer.CameraPose(GeoPoint(lat, lon), bearing, zoom, pitch)
    }

    fun blendCurveCameraBearing(
        puckBearing: Float,
        predictiveBearing: Float,
        distanceToNextStepMeters: Int,
        blendWeight: Float = MapRouteRenderer.CURVE_LOOKAHEAD_BLEND_WEIGHT
    ): Float {
        if (!puckBearing.isFinite()) {
            return if (predictiveBearing.isFinite()) ((predictiveBearing % 360f) + 360f) % 360f else 0f
        }
        val normPuck = ((puckBearing % 360f) + 360f) % 360f
        if (!predictiveBearing.isFinite() || distanceToNextStepMeters in 1..80) {
            return normPuck
        }
        val delta = GeoMath.shortestAngleDelta(normPuck, predictiveBearing).coerceIn(-25f, 25f)
        val w = blendWeight.coerceIn(0f, 1f)
        return ((normPuck + delta * w) % 360f + 360f) % 360f
    }

    fun resolveNavigationPuckBearing(
        rawBearing: Float,
        snappedSegmentBearing: Float?,
        isActiveNav: Boolean
    ): Float {
        if (isActiveNav && snappedSegmentBearing != null && snappedSegmentBearing.isFinite()) {
            return ((snappedSegmentBearing % 360f) + 360f) % 360f
        }
        return if (rawBearing.isFinite()) ((rawBearing % 360f) + 360f) % 360f else 0f
    }

    fun navAdaptiveCamera(speedKmh: Float): Pair<Double, Double> {
        val s = (speedKmh.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 140f).toDouble()
        val zoom: Double
        val pitch: Double
        when {
            s < MapRouteRenderer.URBAN_SPEED_THRESHOLD_KMH -> {
                val t = s / MapRouteRenderer.URBAN_SPEED_THRESHOLD_KMH.toDouble()
                zoom = 17.6 - 0.5 * t
                pitch = 52.0 + 1.5 * t
            }
            s < MapRouteRenderer.HIGHWAY_SPEED_THRESHOLD_KMH -> {
                val t = (s - MapRouteRenderer.URBAN_SPEED_THRESHOLD_KMH) /
                    (MapRouteRenderer.HIGHWAY_SPEED_THRESHOLD_KMH - MapRouteRenderer.URBAN_SPEED_THRESHOLD_KMH).toDouble()
                zoom = 17.1 - 0.9 * t
                pitch = 53.5 + 3.7 * t
            }
            else -> {
                val t = ((s - MapRouteRenderer.HIGHWAY_SPEED_THRESHOLD_KMH) / 45.0).coerceIn(0.0, 1.0)
                zoom = 16.2 - 0.6 * t
                pitch = 57.2 + 2.8 * t
            }
        }
        return zoom to pitch
    }

    fun navAdaptiveCamera(
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): Pair<Double, Double> {
        val (baseZoom, basePitch) = navAdaptiveCamera(speedKmh)
        val isTurn = ManeuverZoomPolicy.isJunctionManeuver(upcomingManeuver)
        if (!isTurn || distanceToNextStepMeters !in 0..ManeuverZoomPolicy.APPROACH_BIRDSEYE_START_M) {
            return baseZoom to basePitch
        }
        val birdsEye = ManeuverZoomPolicy.birdseyeFocus(distanceToNextStepMeters)
        val isRoundabout = upcomingManeuver == ManeuverKind.ROUNDABOUT
        val zoomIn = if (isRoundabout) {
            ManeuverZoomPolicy.ROUNDABOUT_NEAR_ZOOM_IN
        } else {
            ManeuverZoomPolicy.NEAR_ZOOM_IN
        }
        val targetZoom = (baseZoom + zoomIn).coerceIn(
            ManeuverZoomPolicy.APPROACH_BIRDSEYE_MIN_ZOOM,
            ManeuverZoomPolicy.APPROACH_BIRDSEYE_MAX_ZOOM
        )
        val targetPitch = if (isRoundabout) {
            ManeuverZoomPolicy.ROUNDABOUT_NEAR_TARGET_PITCH
        } else {
            ManeuverZoomPolicy.NEAR_TARGET_PITCH
        }
        val zoom = (baseZoom + (targetZoom - baseZoom) * birdsEye).coerceIn(
            ManeuverZoomPolicy.MIN_ZOOM,
            ManeuverZoomPolicy.MAX_ZOOM
        )
        val pitch = if (basePitch > targetPitch) {
            basePitch + (targetPitch - basePitch) * birdsEye
        } else {
            basePitch
        }
        return zoom to pitch
    }

    fun smoothZoomWithHysteresis(
        currentZoom: Double,
        targetZoom: Double,
        dtSec: Float,
        deadband: Double = MapRouteRenderer.AUTO_ZOOM_DEADBAND,
        tauSec: Double = 0.65
    ): Double {
        if (!targetZoom.isFinite()) return currentZoom
        if (!currentZoom.isFinite()) return targetZoom
        val delta = targetZoom - currentZoom
        if (kotlin.math.abs(delta) <= deadband) return currentZoom
        val safeDt = dtSec.takeIf { it.isFinite() && it > 0f }?.toDouble() ?: (1.0 / 30.0)
        val safeTau = tauSec.coerceAtLeast(0.05)
        val alpha = 1.0 - kotlin.math.exp(-safeDt / safeTau)
        return currentZoom + delta * alpha
    }

    fun advanceAlongPolyline(
        points: List<GeoPoint>,
        startPoint: GeoPoint,
        distanceMeters: Double,
        hintSegmentIndex: Int = 0
    ): Pair<GeoPoint, Int>? {
        if (points.size < 2 || !startPoint.lat.isFinite() || !startPoint.lon.isFinite()) return null
        val proj = projectOntoPolyline(points, startPoint, hintSegmentIndex) ?: return null
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) {
            return proj.projected to proj.segmentIndex
        }
        var walked = 0.0
        var prev = proj.projected
        var idx = proj.segmentIndex + 1
        while (idx <= points.lastIndex) {
            val next = points[idx]
            val segLen = GeoMath.distanceMeters(prev, next)
            if (walked + segLen >= distanceMeters && segLen > 1e-4) {
                val frac = (distanceMeters - walked) / segLen
                val pt = GeoPoint(
                    lat = prev.lat + (next.lat - prev.lat) * frac,
                    lon = prev.lon + (next.lon - prev.lon) * frac
                )
                return pt to (idx - 1)
            }
            walked += segLen
            prev = next
            idx++
        }
        return points.last() to (points.lastIndex - 1)
    }

    fun shouldDisplayTurnArrowForGeometry(
        maneuver: ManeuverKind?,
        stemPoints: List<GeoPoint>
    ): Boolean {
        if (!ManeuverZoomPolicy.isJunctionManeuver(maneuver)) return false
        if (maneuver == ManeuverKind.SLIGHT_LEFT || maneuver == ManeuverKind.SLIGHT_RIGHT) {
            if (stemPoints.size < 3) return false
            val mid = stemPoints.size / 2
            val inBearing = GeoMath.bearingDegrees(stemPoints.first(), stemPoints[mid])
            val outBearing = GeoMath.bearingDegrees(stemPoints[mid], stemPoints.last())
            if (kotlin.math.abs(GeoMath.shortestAngleDelta(inBearing, outBearing)) < 18f) {
                return false
            }
        }
        return true
    }

    fun computeExitTangentBearing(
        stem: List<GeoPoint>,
        fallbackBearing: Float,
        tangentMeters: Double = MapRouteRenderer.TURN_ARROW_EXIT_TANGENT_M
    ): Float {
        if (stem.size < 2) return fallbackBearing
        val tip = stem.last()
        var walked = 0.0
        var curr = tip
        var tailPoint = stem[stem.lastIndex - 1]
        for (i in (stem.lastIndex - 1) downTo 0) {
            val prev = stem[i]
            val segLen = GeoMath.distanceMeters(curr, prev)
            if (walked + segLen >= tangentMeters && segLen > 1e-4) {
                val frac = (tangentMeters - walked) / segLen
                tailPoint = GeoPoint(
                    lat = curr.lat + (prev.lat - curr.lat) * frac,
                    lon = curr.lon + (prev.lon - curr.lon) * frac
                )
                walked = tangentMeters
                break
            }
            walked += segLen
            curr = prev
            tailPoint = prev
        }
        return if (walked >= 0.1) GeoMath.bearingDegrees(tailPoint, tip) else fallbackBearing
    }

    fun computeTurnArrowGeometry(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int,
        preMeters: Double = MapRouteRenderer.TURN_ARROW_PRE_METERS,
        postMeters: Double = MapRouteRenderer.TURN_ARROW_POST_METERS
    ): MapRouteRenderer.TurnArrowGeometry? {
        if (routePoints.size < 2 || !maneuverPoint.lat.isFinite() || !maneuverPoint.lon.isFinite()) return null
        val proj = projectOntoPolyline(routePoints, maneuverPoint, hintSegmentIndex) ?: return null
        val anchor = proj.projected
        val segIdx = proj.segmentIndex

        val backward = ArrayList<GeoPoint>(6)
        var backWalked = 0.0
        var bCurr = anchor
        var bIdx = segIdx
        while (bIdx >= 0 && backWalked < preMeters) {
            val prevPt = routePoints[bIdx]
            val segLen = GeoMath.distanceMeters(bCurr, prevPt)
            if (backWalked + segLen >= preMeters && segLen > 1e-4) {
                val frac = (preMeters - backWalked) / segLen
                backward.add(
                    GeoPoint(
                        lat = bCurr.lat + (prevPt.lat - bCurr.lat) * frac,
                        lon = bCurr.lon + (prevPt.lon - bCurr.lon) * frac
                    )
                )
                backWalked = preMeters
                break
            }
            backward.add(prevPt)
            backWalked += segLen
            bCurr = prevPt
            bIdx--
        }
        backward.reverse()

        val forward = ArrayList<GeoPoint>(6)
        var fwdWalked = 0.0
        var fCurr = anchor
        var fIdx = segIdx + 1
        while (fIdx <= routePoints.lastIndex && fwdWalked < postMeters) {
            val nextPt = routePoints[fIdx]
            val segLen = GeoMath.distanceMeters(fCurr, nextPt)
            if (fwdWalked + segLen >= postMeters && segLen > 1e-4) {
                val frac = (postMeters - fwdWalked) / segLen
                forward.add(
                    GeoPoint(
                        lat = fCurr.lat + (nextPt.lat - fCurr.lat) * frac,
                        lon = fCurr.lon + (nextPt.lon - fCurr.lon) * frac
                    )
                )
                fwdWalked = postMeters
                break
            }
            forward.add(nextPt)
            fwdWalked += segLen
            fCurr = nextPt
            fIdx++
        }

        val stem = ArrayList<GeoPoint>(backward.size + 1 + forward.size)
        fun appendUnique(pt: GeoPoint) {
            val last = stem.lastOrNull()
            if (last == null || GeoMath.distanceMeters(last, pt) >= 0.1) {
                stem.add(pt)
            }
        }
        backward.forEach(::appendUnique)
        appendUnique(anchor)
        forward.forEach(::appendUnique)
        if (stem.size < 2) return null

        val tip = stem.last()
        val fallbackBearing = GeoMath.bearingDegrees(routePoints[segIdx], routePoints[segIdx + 1])
        val exitBearing = computeExitTangentBearing(stem, fallbackBearing, MapRouteRenderer.TURN_ARROW_EXIT_TANGENT_M)
        return MapRouteRenderer.TurnArrowGeometry(stem, tip, exitBearing)
    }

    internal const val ROUTE_CALLOUT_MIN_FRACTION = 0.22
    internal const val ROUTE_CALLOUT_MAX_FRACTION = 0.78

    /**
     * Clamps route preview callout anchor fractions away from the origin vehicle puck
     * and the destination pin so pills never sit on top of either endpoint.
     */
    fun clampRouteCalloutFraction(rawFraction: Double): Double {
        if (!rawFraction.isFinite()) return 0.5
        return rawFraction.coerceIn(ROUTE_CALLOUT_MIN_FRACTION, ROUTE_CALLOUT_MAX_FRACTION)
    }

    fun pickEtaPillAnchor(
        routePoints: List<GeoPoint>,
        otherRoutes: List<List<GeoPoint>>
    ): GeoPoint? {
        if (routePoints.size < 2) return routePoints.firstOrNull()
        val startFrac = clampRouteCalloutFraction(0.25)
        val endFrac = clampRouteCalloutFraction(0.75)
        val startIdx = (routePoints.lastIndex * startFrac).toInt().coerceIn(0, routePoints.lastIndex)
        val endIdx = (routePoints.lastIndex * endFrac).toInt().coerceIn(startIdx, routePoints.lastIndex)
        if (otherRoutes.isEmpty()) {
            return routePoints[(startIdx + endIdx) / 2]
        }
        val step = ((endIdx - startIdx) / 10).coerceAtLeast(1)
        var bestPt = routePoints[(startIdx + endIdx) / 2]
        var bestMinDist = -1.0
        var i = startIdx
        while (i <= endIdx) {
            val cand = routePoints[i]
            var minDist = Double.POSITIVE_INFINITY
            for (other in otherRoutes) {
                if (other.size < 2) continue
                val d = GeoMath.distanceToPolylineMeters(cand, other)
                if (d < minDist) minDist = d
            }
            if (minDist > bestMinDist) {
                bestMinDist = minDist
                bestPt = cand
            }
            i += step
        }
        return bestPt
    }

    fun computeTurnArrowPlacement(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int
    ): Pair<GeoPoint, Float>? {
        if (routePoints.size < 2 || !maneuverPoint.lat.isFinite() || !maneuverPoint.lon.isFinite()) return null
        val proj = projectOntoPolyline(routePoints, maneuverPoint, hintSegmentIndex) ?: return null
        var walked = 0.0
        var prev = proj.projected
        var idx = proj.segmentIndex + 1
        var ahead = routePoints.last()
        while (idx <= routePoints.lastIndex) {
            val next = routePoints[idx]
            val segLen = GeoMath.distanceMeters(prev, next)
            if (walked + segLen >= 14.0 && segLen > 1e-4) {
                val frac = (14.0 - walked) / segLen
                ahead = GeoPoint(
                    lat = prev.lat + (next.lat - prev.lat) * frac,
                    lon = prev.lon + (next.lon - prev.lon) * frac
                )
                walked = 14.0
                break
            }
            walked += segLen
            prev = next
            ahead = next
            idx++
        }
        val bearing = if (walked >= 2.0) {
            GeoMath.bearingDegrees(proj.projected, ahead)
        } else {
            val i0 = proj.segmentIndex
            GeoMath.bearingDegrees(routePoints[i0], routePoints[i0 + 1])
        }
        return proj.projected to bearing
    }

    fun sliceRemainingRouteAtAlongMeters(
        smoothedPoints: List<GeoPoint>,
        smoothedMapLibrePts: List<Point>,
        cumulativeDistances: DoubleArray,
        targetAlongMeters: Double
    ): MapRouteRenderer.RouteTrimSlice? {
        if (smoothedPoints.size < 2 || smoothedMapLibrePts.size < smoothedPoints.size || cumulativeDistances.size < 2) {
            return null
        }
        val totalSmoothedLen = cumulativeDistances.lastOrNull() ?: return null
        if (!totalSmoothedLen.isFinite() || totalSmoothedLen <= 0.0) return null
        val safeTarget = if (targetAlongMeters.isFinite()) targetAlongMeters else 0.0
        val clampedAnchor = safeTarget.coerceIn(0.0, (totalSmoothedLen - 0.5).coerceAtLeast(0.0))

        var lo = 0
        var hi = (cumulativeDistances.size - 2).coerceAtLeast(0)
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (cumulativeDistances[mid] <= clampedAnchor) lo = mid else hi = mid - 1
        }
        val segIdx = lo
        val segStartD = cumulativeDistances[segIdx]
        val segEndD = cumulativeDistances.getOrElse(segIdx + 1) { segStartD }
        val segLen = (segEndD - segStartD).coerceAtLeast(1e-6)
        val segT = ((clampedAnchor - segStartD) / segLen).coerceIn(0.0, 1.0)
        val a = smoothedPoints[segIdx]
        val b = smoothedPoints[(segIdx + 1).coerceAtMost(smoothedPoints.lastIndex)]
        val splitGeo = GeoPoint(
            lat = a.lat + (b.lat - a.lat) * segT,
            lon = a.lon + (b.lon - a.lon) * segT
        )

        val startIdx = if (segT > 1.0 - 1e-4 && segIdx + 1 < smoothedMapLibrePts.lastIndex) segIdx + 2 else segIdx + 1
        if (startIdx > smoothedMapLibrePts.lastIndex) return null
        val remainingMl = ArrayList<Point>(smoothedMapLibrePts.size - startIdx + 1)
        remainingMl.add(Point.fromLngLat(splitGeo.lon, splitGeo.lat))
        remainingMl.addAll(smoothedMapLibrePts.subList(startIdx, smoothedMapLibrePts.size))
        if (remainingMl.size < 2) return null

        val newBaseLen = (totalSmoothedLen - clampedAnchor).coerceAtLeast(1.0)
        return MapRouteRenderer.RouteTrimSlice(
            segIdx = segIdx,
            splitPoint = splitGeo,
            remainingPoints = remainingMl,
            newBaseLengthMeters = newBaseLen
        )
    }

    fun shouldAdvanceTrim(
        elapsedMs: Long,
        nextAlongM: Double,
        lastAlongM: Double,
        nextSegIdx: Int,
        lastSegIdx: Int,
        minMoveM: Double,
        fastMoveM: Double,
        minIntervalMs: Long
    ): Boolean {
        if (!nextAlongM.isFinite() || nextSegIdx < 0) return false
        if (lastAlongM < 0.0 || lastSegIdx < 0) return true
        if (nextSegIdx < lastSegIdx || nextAlongM < lastAlongM) return false
        val forwardM = nextAlongM - lastAlongM
        if (forwardM < minMoveM) return false
        return forwardM >= fastMoveM || elapsedMs >= minIntervalMs
    }

    fun computeTurnArrowVisuals(
        distanceToStepMeters: Int,
        currentlyVisible: Boolean
    ): MapRouteRenderer.TurnArrowVisuals {
        if (distanceToStepMeters <= 0) {
            return MapRouteRenderer.TurnArrowVisuals(
                visible = false,
                opacity = 0f,
                headScale = MapRouteRenderer.TURN_ARROW_SCALE_MIN
            )
        }
        val maxVisM = MapRouteRenderer.TURN_ARROW_VISIBILITY_M + MapRouteRenderer.TURN_ARROW_HIDE_HYSTERESIS_M
        val visible = if (currentlyVisible) {
            distanceToStepMeters <= maxVisM
        } else {
            distanceToStepMeters <= MapRouteRenderer.TURN_ARROW_VISIBILITY_M
        }
        if (!visible) {
            return MapRouteRenderer.TurnArrowVisuals(
                visible = false,
                opacity = 0f,
                headScale = MapRouteRenderer.TURN_ARROW_SCALE_MIN
            )
        }
        val fadeSpan = (maxVisM - MapRouteRenderer.TURN_ARROW_FADE_FULL_M).toDouble().coerceAtLeast(1.0)
        val fadeT = ((maxVisM - distanceToStepMeters) / fadeSpan).coerceIn(0.0, 1.0)
        val smoothFade = fadeT * fadeT * (3.0 - 2.0 * fadeT)
        val opacity = (0.08 + 0.92 * smoothFade).toFloat().coerceIn(0f, 1f)

        val scaleSpan = (MapRouteRenderer.TURN_ARROW_SCALE_START_M - MapRouteRenderer.TURN_ARROW_SCALE_END_M)
            .toDouble()
            .coerceAtLeast(1.0)
        val scaleT = ((MapRouteRenderer.TURN_ARROW_SCALE_START_M - distanceToStepMeters) / scaleSpan).coerceIn(0.0, 1.0)
        val smoothScale = scaleT * scaleT * (3.0 - 2.0 * scaleT)
        val headScale = MapRouteRenderer.TURN_ARROW_SCALE_MIN +
            (MapRouteRenderer.TURN_ARROW_SCALE_MAX - MapRouteRenderer.TURN_ARROW_SCALE_MIN) * smoothScale
        return MapRouteRenderer.TurnArrowVisuals(visible = true, opacity = opacity, headScale = headScale)
    }

    fun computeTurnArrowVisibilityAndScale(
        distanceToStepMeters: Int,
        currentlyVisible: Boolean,
        currentlyLarge: Boolean
    ): Pair<Boolean, Boolean> {
        if (distanceToStepMeters <= 0) return false to false
        val visible = if (currentlyVisible) {
            distanceToStepMeters <= MapRouteRenderer.TURN_ARROW_VISIBILITY_M + MapRouteRenderer.TURN_ARROW_HIDE_HYSTERESIS_M
        } else {
            distanceToStepMeters <= MapRouteRenderer.TURN_ARROW_VISIBILITY_M
        }
        if (!visible) return false to false
        val large = if (currentlyLarge) {
            distanceToStepMeters <= MapRouteRenderer.TURN_ARROW_LARGE_EXIT_M
        } else {
            distanceToStepMeters <= MapRouteRenderer.TURN_ARROW_LARGE_ENTER_M
        }
        return true to large
    }
}
