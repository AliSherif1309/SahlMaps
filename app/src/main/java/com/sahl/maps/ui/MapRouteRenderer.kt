package com.sahl.maps.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.animation.OvershootInterpolator
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.NavPuckScale
import com.sahl.maps.data.RoadReport
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.nav.GeoMath
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.Source
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared MapLibre overlay renderer for both Phone and Android Auto:
 * - Inactive alternative routes in muted emerald/slate
 * - Dimmed already-traversed route polyline behind the user
 * - Warm Gold route casing (#D4A359) + live traffic segments ahead
 * - Directional Emerald & Gold chevron puck + subtle accuracy halo
 * - Destination pin & long-press dropped pin
 */
object MapRouteRenderer {

    private const val IMG_PUCK_CHEVRON = "sahl-puck-chevron"
    private const val IMG_HEADING_CONE = "sahl-heading-cone"
    private const val IMG_INC_ACCIDENT = "sahl-inc-accident"
    private const val IMG_INC_ROADWORK = "sahl-inc-roadwork"
    private const val IMG_INC_CLOSURE = "sahl-inc-closure"
    private const val IMG_INC_JAM = "sahl-inc-jam"
    private const val IMG_REP_ACCIDENT = "sahl-rep-accident"
    private const val IMG_REP_JAM = "sahl-rep-jam"
    private const val IMG_REP_POLICE = "sahl-rep-police"
    private const val IMG_REP_CAMERA = "sahl-rep-camera"
    private const val IMG_REP_HAZARD = "sahl-rep-hazard"
    private const val IMG_REP_ROADWORK = "sahl-rep-roadwork"
    private const val IMG_ROUTE_CHEVRON = "sahl-route-chevron-img"
    private const val IMG_TURN_ARROW_HEAD = "sahl-turn-arrow-head-img"

    private const val SRC_ALT_ROUTES = "sahl-alt-routes-src"
    private const val SRC_ROUTE_TRAVERSED = "sahl-route-traversed-src"
    private const val SRC_ROUTE_BASE = "sahl-route-base-src"
    private const val SRC_ROUTE_TRAFFIC_MOD = "sahl-route-mod-src"
    private const val SRC_ROUTE_TRAFFIC_SLOW = "sahl-route-slow-src"
    private const val SRC_ROUTE_TRAFFIC_HEAVY = "sahl-route-heavy-src"
    private const val SRC_TURN_ARROW_LINE = "sahl-turn-arrow-line-src"
    private const val SRC_TURN_ARROW_HEAD = "sahl-turn-arrow-head-src"
    private const val SRC_ALT_ETA_PILLS = "sahl-alt-eta-pills-src"
    private const val SRC_INCIDENTS = "sahl-incidents-src"
    private const val SRC_REPORTS = "sahl-reports-src"
    private const val SRC_USER = "sahl-user-src"
    private const val SRC_DEST = "sahl-dest-src"
    private const val SRC_DROPPED_PIN = "sahl-dropped-pin-src"

    private const val LYR_ALT_ROUTES = "sahl-alt-routes"
    private const val LYR_ROUTE_TRAVERSED = "sahl-route-traversed"
    private const val LYR_ROUTE_SHADOW = "sahl-route-shadow"
    private const val LYR_ROUTE_CASING = "sahl-route-casing"
    private const val LYR_ROUTE_CLEAR = "sahl-route-clear"
    private const val LYR_ROUTE_MOD = "sahl-route-mod"
    private const val LYR_ROUTE_SLOW = "sahl-route-slow"
    private const val LYR_ROUTE_HEAVY = "sahl-route-heavy"
    private const val LYR_ROUTE_SHEEN = "sahl-route-sheen"
    private const val LYR_ROUTE_CHEVRONS = "sahl-route-chevrons"
    private const val LYR_TURN_ARROW_SHADOW = "sahl-turn-arrow-shadow"
    private const val LYR_TURN_ARROW_LINE = "sahl-turn-arrow-line"
    private const val LYR_TURN_ARROW_HEAD = "sahl-turn-arrow-head"
    const val LYR_ALT_ETA_PILLS = "sahl-alt-eta-pills"
    private const val LYR_INCIDENTS = "sahl-incidents"
    private const val LYR_REPORTS = "sahl-reports"
    private const val LYR_DEST_GLOW = "sahl-dest-glow"
    private const val LYR_DEST_RING = "sahl-dest-ring"
    private const val LYR_DEST_DOT = "sahl-dest-dot"
    private const val LYR_DROPPED_RING = "sahl-dropped-ring"
    private const val LYR_DROPPED_DOT = "sahl-dropped-dot"
    private const val LYR_USER_HALO = "sahl-user-halo"
    private const val LYR_USER_CONE = "sahl-user-cone"
    private const val LYR_USER_CHEVRON = "sahl-user-chevron"

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val badgeCache = ConcurrentHashMap<String, Bitmap>()
    private var currentAvatarStyle: NavAvatarStyle = NavAvatarStyle.FLOATING_ARROW_3D
    private var currentAvatarColor: NavAvatarColor = NavAvatarColor.PEARL_WHITE
    private var droppedPinAnimator: ValueAnimator? = null

    private data class CachedTrafficSection(
        val startIdx: Int,
        val endIdx: Int,
        val level: CongestionLevel
    )

    private data class RouteGeometryCache(
        val key: String,
        val smoothedPoints: List<GeoPoint>,
        val smoothedMapLibrePts: List<Point>,
        val origToSmoothed: IntArray,
        val trafficSections: List<CachedTrafficSection>
    )

    private class StyleRenderState {
        var lastTrimmedLat: Double = Double.NaN
        var lastTrimmedLon: Double = Double.NaN
        var lastTrimTimeMs: Long = 0L
        var routeJob: Job? = null
        var trimJob: Job? = null
    }

    @Volatile
    private var routeCache: RouteGeometryCache? = null
    private val styleStates = WeakHashMap<Style, StyleRenderState>()
    private val computeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val emptyFeatureCollection: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

    private fun stateFor(style: Style): StyleRenderState = synchronized(styleStates) {
        styleStates.getOrPut(style) { StyleRenderState() }
    }

    private fun getOrBuildRouteCache(route: RoutePlan, validRoutePts: List<GeoPoint>): RouteGeometryCache {
        val firstPt = validRoutePts.first()
        val lastPt = validRoutePts.last()
        val routeKey = "${validRoutePts.size}:${firstPt.lat}:${firstPt.lon}:${lastPt.lat}:${lastPt.lon}:${route.trafficSections.size}"
        val existing = routeCache
        if (existing != null && existing.key == routeKey) return existing
        val smoothed = smoothRouteCorners(validRoutePts)
        val mlPts = smoothed.points.map { Point.fromLngLat(it.lon, it.lat) }
        val origToSmoothed = smoothed.originalToSmoothedIndex
        val maxSmoothIdx = smoothed.points.lastIndex
        val traffic = route.trafficSections.mapNotNull { sec ->
            if (sec.level == CongestionLevel.CLEAR) return@mapNotNull null
            val sRaw = sec.startPointIndex.coerceIn(0, origToSmoothed.lastIndex)
            val eRaw = sec.endPointIndex.coerceIn(sRaw, origToSmoothed.lastIndex)
            val sSmooth = origToSmoothed[sRaw].coerceIn(0, maxSmoothIdx)
            val eSmooth = origToSmoothed[eRaw].coerceIn(sSmooth, maxSmoothIdx)
            if (eSmooth - sSmooth < 1) null else CachedTrafficSection(sSmooth, eSmooth, sec.level)
        }
        val built = RouteGeometryCache(routeKey, smoothed.points, mlPts, origToSmoothed, traffic)
        routeCache = built
        return built
    }

    internal data class SmoothedRoute(
        val points: List<GeoPoint>,
        val originalToSmoothedIndex: IntArray
    )

    internal data class FractionalRouteSlice(
        val segmentIndex: Int,
        val splitPoint: GeoPoint,
        val traversed: List<GeoPoint>,
        val ahead: List<GeoPoint>
    )

    private data class SegmentProjection(
        val segmentIndex: Int,
        val t: Double,
        val projected: GeoPoint,
        val distSqMeters: Double
    )

    private fun projectOntoPolyline(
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

    internal fun smoothRouteCorners(points: List<GeoPoint>): SmoothedRoute {
        if (points.size < 3) {
            return SmoothedRoute(points, IntArray(points.size) { it })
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
            if (d1 >= 6.0 && d2 >= 6.0 && turnAbs in 15f..150f) {
                val cutM = minOf(4.5, d1 * 0.20, d2 * 0.20)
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
        return SmoothedRoute(out, mapping)
    }

    internal fun sliceRouteAtPoint(
        points: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int = 0
    ): FractionalRouteSlice? {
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

        return FractionalRouteSlice(
            segmentIndex = segIdx,
            splitPoint = splitPt,
            traversed = traversed,
            ahead = ahead
        )
    }

    internal fun sliceTrafficSegment(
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

    internal fun computePredictiveBearing(
        currentPos: GeoPoint,
        fallbackBearing: Float,
        routePoints: List<GeoPoint>,
        hintSegmentIndex: Int,
        lookAheadMeters: Double = 32.0
    ): Float {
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
        return if (walked >= 6.0) {
            GeoMath.bearingDegrees(proj.projected, aheadPos)
        } else {
            fallbackBearing
        }
    }

    internal fun smoothScalar(
        current: Double,
        target: Double,
        dtSec: Float,
        tauSec: Float
    ): Double {
        if (!current.isFinite() || !target.isFinite()) return target
        val alpha = 1.0 - kotlin.math.exp((-dtSec.coerceAtLeast(0.001f) / tauSec.coerceAtLeast(0.01f)).toDouble())
        return current + (target - current) * alpha
    }

    internal fun smoothBearingCircular(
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

    internal fun navAdaptiveCamera(speedKmh: Float): Pair<Double, Double> {
        val safeSpeed = if (speedKmh.isFinite()) speedKmh else 0f
        val ratio = safeSpeed.coerceIn(0f, 120f) / 120.0
        val zoom = 17.6 - ratio * 1.8
        val pitch = 52.0 + ratio * 8.0
        return zoom to pitch
    }

    internal const val TURN_ARROW_VISIBILITY_M = 350

    internal fun navAdaptiveCamera(
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): Pair<Double, Double> {
        val (baseZoom, basePitch) = navAdaptiveCamera(speedKmh)
        val isTurn = upcomingManeuver != null &&
            upcomingManeuver != ManeuverKind.STRAIGHT &&
            upcomingManeuver != ManeuverKind.DEPART
        if (!isTurn || distanceToNextStepMeters !in 1..TURN_ARROW_VISIBILITY_M) {
            return baseZoom to basePitch
        }
        val t = (1.0 - distanceToNextStepMeters / TURN_ARROW_VISIBILITY_M.toDouble()).coerceIn(0.0, 1.0)
        val focus = t * t * (3.0 - 2.0 * t)
        val zoom = (baseZoom + 1.05 * focus).coerceAtMost(18.4)
        val pitch = (basePitch - 7.5 * focus).coerceAtLeast(42.0)
        return zoom to pitch
    }

    internal data class TurnArrowGeometry(
        val stemPoints: List<GeoPoint>,
        val tipPoint: GeoPoint,
        val exitBearing: Float
    )

    internal fun advanceAlongPolyline(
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

    internal fun computeTurnArrowGeometry(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int,
        preMeters: Double = 22.0,
        postMeters: Double = 20.0
    ): TurnArrowGeometry? {
        if (routePoints.size < 2 || !maneuverPoint.lat.isFinite() || !maneuverPoint.lon.isFinite()) return null
        val proj = projectOntoPolyline(routePoints, maneuverPoint, hintSegmentIndex) ?: return null
        val anchor = proj.projected
        val segIdx = proj.segmentIndex

        // Walk backward along the polyline for the approach stem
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

        // Walk forward along the polyline for the exit stem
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
        stem.addAll(backward)
        stem.add(anchor)
        stem.addAll(forward)
        if (stem.size < 2) return null

        val tip = stem.last()
        val prevToTip = stem[stem.lastIndex - 1]
        val exitBearing = if (GeoMath.distanceMeters(prevToTip, tip) >= 0.5) {
            GeoMath.bearingDegrees(prevToTip, tip)
        } else {
            GeoMath.bearingDegrees(routePoints[segIdx], routePoints[segIdx + 1])
        }
        return TurnArrowGeometry(stem, tip, exitBearing)
    }

    internal fun pickEtaPillAnchor(
        routePoints: List<GeoPoint>,
        otherRoutes: List<List<GeoPoint>>
    ): GeoPoint? {
        if (routePoints.size < 2) return routePoints.firstOrNull()
        val startIdx = (routePoints.size * 0.25).toInt().coerceIn(0, routePoints.lastIndex)
        val endIdx = (routePoints.size * 0.75).toInt().coerceIn(startIdx, routePoints.lastIndex)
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

    internal fun computeTurnArrowPlacement(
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

    private fun turnArrowHeadBitmap(): Bitmap {
        val cached = badgeCache[IMG_TURN_ARROW_HEAD]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = createTurnArrowHeadBitmap()
        badgeCache[IMG_TURN_ARROW_HEAD] = fresh
        return fresh
    }

    private fun createTurnArrowHeadBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val head = Path().apply {
            moveTo(48f, 12f)
            lineTo(84f, 74f)
            lineTo(48f, 60f)
            lineTo(12f, 74f)
            close()
        }
        // Soft drop shadow
        val shadow = Path(head).apply { offset(0f, 4f) }
        canvas.drawPath(shadow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000
            style = Paint.Style.FILL
        })
        // Deep velvet-emerald dark outline for sharp contrast over route vertex
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#071813")
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeJoin = Paint.Join.ROUND
        })
        // Glowing gold fill (#E5BC54)
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5BC54")
            style = Paint.Style.FILL
        })
        return bmp
    }

    private fun createEtaPillBitmap(label: String, isSelected: Boolean, isDark: Boolean): Bitmap {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = when {
                isSelected -> Color.parseColor("#F8F5EE")
                isDark -> Color.parseColor("#E8EEF5")
                else -> Color.parseColor("#182622")
            }
        }
        val textWidth = textPaint.measureText(label)
        val hPad = 26f
        val vPad = 14f
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val w = (textWidth + hPad * 2f).toInt().coerceAtLeast(88)
        val h = (textHeight + vPad * 2f + 8f).toInt().coerceAtLeast(56)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(4f, 2f, w - 4f, h - 6f)
        val radius = rect.height() / 2f

        // Subtle shadow
        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 3f, rect.right, rect.bottom + 3f),
            radius,
            radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x4D000000
                style = Paint.Style.FILL
            }
        )
        // Pill fill
        val bgColor = when {
            isSelected -> Color.parseColor("#0E4D3B")
            isDark -> 0xEA16202B.toInt()
            else -> 0xF2FAF8F2.toInt()
        }
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        })
        // Pill border
        val strokeColor = when {
            isSelected -> Color.parseColor("#D4A359")
            isDark -> 0x55FFFFFF
            else -> 0x330E4D3B
        }
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = if (isSelected) 3.5f else 2.2f
        })
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, rect.centerX() - textWidth / 2f, baseline, textPaint)
        return bmp
    }

    private fun routeChevronBitmap(): Bitmap {
        val cached = badgeCache[IMG_ROUTE_CHEVRON]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = createRouteChevronBitmap()
        badgeCache[IMG_ROUTE_CHEVRON] = fresh
        return fresh
    }

    private fun createRouteChevronBitmap(): Bitmap {
        val size = 48
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // Right-pointing (+X) chevron so MapLibre SYMBOL_PLACEMENT_LINE aligns it forward along the route
        val chevron = Path().apply {
            moveTo(15f, 11f)
            lineTo(33f, 24f)
            lineTo(15f, 37f)
        }
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB8D8FFF2.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        })
        return bmp
    }

    private fun incidentBadgeBitmap(id: String, bgHex: String, glyph: String): Bitmap {
        val cached = badgeCache[id]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = createIncidentBadgeBitmap(bgHex, glyph)
        badgeCache[id] = fresh
        return fresh
    }

    private fun createIncidentBadgeBitmap(bgHex: String, glyph: String): Bitmap {
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x44000000
            style = Paint.Style.FILL
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(bgHex)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8F6F0")
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 31f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawCircle(cx, cy + 2f, 26f, shadowPaint)
        canvas.drawCircle(cx, cy, 25f, bgPaint)
        canvas.drawCircle(cx, cy, 25f, borderPaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(glyph, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        return bmp
    }

    internal fun zoomWidthExpr(base: Float, vararg stops: Pair<Int, Float>): Expression {
        val safeBase = if (base.isFinite() && base > 0f && base != 1f) base.toDouble() else 1.4
        val validStops = ArrayList<Pair<Double, Double>>(stops.size)
        var prevZoom = Double.NEGATIVE_INFINITY
        for ((z, w) in stops) {
            val zd = z.toDouble()
            val wd = w.toDouble()
            if (zd.isFinite() && wd.isFinite() && wd >= 0.0 && zd > prevZoom) {
                validStops.add(zd to wd)
                prevZoom = zd
            }
        }
        val finalStops = if (validStops.size >= 2) {
            validStops
        } else {
            listOf(8.0 to 4.5, 17.0 to 11.5)
        }
        val exprStops = finalStops.map { (z, w) -> Expression.stop(z, w) }.toTypedArray()
        return Expression.interpolate(
            Expression.exponential(safeBase),
            Expression.zoom(),
            *exprStops
        )
    }

    internal fun puckZoomScaleExpr(): Expression {
        val base = NavPuckScale.EXPONENTIAL_BASE
        val safeBase = if (base.isFinite() && base > 0f && base != 1f) base.toDouble() else 1.4
        val validStops = ArrayList<Pair<Double, Double>>(NavPuckScale.STOPS.size)
        var prevZoom = Double.NEGATIVE_INFINITY
        for ((z, s) in NavPuckScale.STOPS) {
            val zd = z.toDouble()
            val sd = s.toDouble() * 1.32
            if (zd.isFinite() && sd.isFinite() && sd > 0.0 && zd > prevZoom) {
                validStops.add(zd to sd)
                prevZoom = zd
            }
        }
        val finalStops = if (validStops.size >= 2) {
            validStops
        } else {
            listOf(10.0 to 0.28, 18.5 to 1.0)
        }
        val exprStops = finalStops.map { (z, s) -> Expression.stop(z, s) }.toTypedArray()
        return Expression.interpolate(
            Expression.exponential(safeBase),
            Expression.zoom(),
            *exprStops
        )
    }

    private fun runOnMainIfLoaded(style: Style, block: () -> Unit) {
        if (!style.isFullyLoaded) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                if (style.isFullyLoaded) {
                    runCatching { block() }
                }
            }
            return
        }
        runCatching { block() }
    }

    private fun addImageIfValid(style: Style, id: String, bitmap: Bitmap) {
        if (id.isNotBlank() && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0 && style.isFullyLoaded) {
            runCatching { style.addImage(id, bitmap) }
        }
    }

    private fun addSourceIfMissing(style: Style, source: Source) {
        if (!style.isFullyLoaded) return
        runCatching {
            if (style.getSource(source.id) == null) {
                style.addSource(source)
            }
        }
    }

    private fun addLayerIfMissing(style: Style, layer: Layer) {
        if (!style.isFullyLoaded) return
        runCatching {
            if (style.getLayer(layer.id) == null) {
                style.addLayer(layer)
            }
        }
    }

    private fun addLayerBelowIfMissing(style: Style, layer: Layer, belowLayerId: String) {
        if (!style.isFullyLoaded) return
        runCatching {
            if (style.getLayer(layer.id) == null) {
                if (style.getLayer(belowLayerId) != null) {
                    style.addLayerBelow(layer, belowLayerId)
                } else {
                    style.addLayer(layer)
                }
            }
        }
    }

    fun updateVehiclePuck(
        style: Style,
        puckStyle: com.sahl.maps.data.VehiclePuckStyle
    ) {
        currentAvatarStyle = puckStyle.toNavAvatarStyle()
        currentAvatarColor = puckStyle.toNavAvatarColor()
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val bmp = NavAvatarRenderer.renderVehiclePuck(puckStyle)
            addImageIfValid(style, IMG_PUCK_CHEVRON, bmp)
        }
    }

    fun updateAvatarAppearance(
        style: Style,
        avatarStyle: NavAvatarStyle,
        avatarColor: NavAvatarColor
    ) {
        currentAvatarStyle = avatarStyle
        currentAvatarColor = avatarColor
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val bmp = NavAvatarRenderer.renderPuckBitmap(avatarStyle, avatarColor)
            addImageIfValid(style, IMG_PUCK_CHEVRON, bmp)
        }
    }

    fun ensureLayers(style: Style) {
        runOnMainIfLoaded(style) {
            if (style.getSource(SRC_ROUTE_BASE) != null && style.getLayer(LYR_USER_CHEVRON) != null) return@runOnMainIfLoaded

            addImageIfValid(
                style,
                IMG_PUCK_CHEVRON,
                NavAvatarRenderer.renderPuckBitmap(currentAvatarStyle, currentAvatarColor)
            )
            addImageIfValid(style, IMG_HEADING_CONE, renderHeadingConeBitmap())
            addImageIfValid(style, IMG_INC_ACCIDENT, incidentBadgeBitmap(IMG_INC_ACCIDENT, "#EF4444", "!"))
            addImageIfValid(style, IMG_INC_ROADWORK, incidentBadgeBitmap(IMG_INC_ROADWORK, "#F59E0B", "▲"))
            addImageIfValid(style, IMG_INC_CLOSURE, incidentBadgeBitmap(IMG_INC_CLOSURE, "#DC2626", "×"))
            addImageIfValid(style, IMG_INC_JAM, incidentBadgeBitmap(IMG_INC_JAM, "#D97706", "="))
            addImageIfValid(style, IMG_REP_ACCIDENT, incidentBadgeBitmap(IMG_REP_ACCIDENT, "#DC2626", "!"))
            addImageIfValid(style, IMG_REP_JAM, incidentBadgeBitmap(IMG_REP_JAM, "#F59E0B", "≡"))
            addImageIfValid(style, IMG_REP_POLICE, incidentBadgeBitmap(IMG_REP_POLICE, "#2563EB", "P"))
            addImageIfValid(style, IMG_REP_CAMERA, incidentBadgeBitmap(IMG_REP_CAMERA, "#DB2777", "◉"))
            addImageIfValid(style, IMG_REP_HAZARD, incidentBadgeBitmap(IMG_REP_HAZARD, "#EA580C", "▲"))
            addImageIfValid(style, IMG_REP_ROADWORK, incidentBadgeBitmap(IMG_REP_ROADWORK, "#D97706", "⚒"))
            addImageIfValid(style, IMG_ROUTE_CHEVRON, routeChevronBitmap())
            addImageIfValid(style, IMG_TURN_ARROW_HEAD, turnArrowHeadBitmap())

            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ROUTES))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAVERSED))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_BASE))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_MOD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_SLOW))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_HEAVY))
            addSourceIfMissing(style, GeoJsonSource(SRC_TURN_ARROW_LINE))
            addSourceIfMissing(style, GeoJsonSource(SRC_TURN_ARROW_HEAD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ETA_PILLS))
            addSourceIfMissing(style, GeoJsonSource(SRC_INCIDENTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_REPORTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_DEST))
            addSourceIfMissing(style, GeoJsonSource(SRC_DROPPED_PIN))
            addSourceIfMissing(style, GeoJsonSource(SRC_USER))

            val labelAnchor = "road-labels"

            // Inactive alternative routes (muted emerald/slate) — layered cleanly under road labels
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ALT_ROUTES, SRC_ALT_ROUTES).withProperties(
                    lineColor("#4D6E64"),
                    lineOpacity(0.68f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8f, 17 to 11.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )

            // Already-traversed portion whisper-faint behind the user
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_TRAVERSED, SRC_ROUTE_TRAVERSED).withProperties(
                    lineColor("#3B4D63"),
                    lineOpacity(0.10f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4f, 13 to 7.5f, 17 to 11f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )

            // Luxury Velvet-Emerald glowing route ribbon: dark outer casing -> soft neon glow -> vivid emerald core
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_SHADOW, SRC_ROUTE_BASE).withProperties(
                    lineColor("#030C09"),
                    lineOpacity(0.55f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 10.5f, 13 to 18.0f, 17 to 26.5f)),
                    lineBlur(5.0f),
                    lineTranslate(arrayOf(0f, 2.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer("sahl-route-glow", SRC_ROUTE_BASE).withProperties(
                    lineColor("#10B981"),
                    lineOpacity(0.34f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 9.0f, 13 to 16.0f, 17 to 24.0f)),
                    lineBlur(8.0f),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_CASING, SRC_ROUTE_BASE).withProperties(
                    lineColor("#043D2E"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 7.2f, 13 to 13.0f, 17 to 19.6f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_CLEAR, SRC_ROUTE_BASE).withProperties(
                    lineColor("#10B981"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 5.0f, 13 to 9.8f, 17 to 15.0f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_SLOW, SRC_ROUTE_TRAFFIC_SLOW).withProperties(
                    lineColor("#F97316"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 5.0f, 13 to 9.8f, 17 to 15.0f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_MOD, SRC_ROUTE_TRAFFIC_MOD).withProperties(
                    lineColor("#F59E0B"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 5.0f, 13 to 9.8f, 17 to 15.0f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_HEAVY, SRC_ROUTE_TRAFFIC_HEAVY).withProperties(
                    lineColor("#EF4444"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 5.0f, 13 to 9.8f, 17 to 15.0f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            // Soft specular highlight along the ribbon centre-line so the route reads as a glossy tube
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_ROUTE_SHEEN, SRC_ROUTE_BASE).withProperties(
                    lineColor("#FFFFFF"),
                    lineOpacity(0.32f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 1.6f, 13 to 3.2f, 17 to 5.0f)),
                    lineBlur(1.2f),
                    lineTranslate(arrayOf(0f, -1.6f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                SymbolLayer(LYR_ROUTE_CHEVRONS, SRC_ROUTE_BASE).withProperties(
                    symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                    symbolSpacing(135f),
                    iconImage(IMG_ROUTE_CHEVRON),
                    iconSize(zoomWidthExpr(1.4f, 14 to 0.30f, 16 to 0.38f, 18 to 0.46f)),
                    iconOpacity(0.55f),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(false),
                    iconIgnorePlacement(false)
                ).apply { minZoom = 14.5f },
                labelAnchor
            )

            // On-map 3D turn arrow painted directly over the route at upcoming intersections
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_TURN_ARROW_SHADOW, SRC_TURN_ARROW_LINE).withProperties(
                    lineColor("#0A1016"),
                    lineOpacity(0.50f),
                    lineWidth(zoomWidthExpr(1.4f, 13 to 8.5f, 16 to 12.5f, 18 to 17.0f)),
                    lineBlur(2.5f),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                LineLayer(LYR_TURN_ARROW_LINE, SRC_TURN_ARROW_LINE).withProperties(
                    lineColor("#FFFFFF"),
                    lineWidth(zoomWidthExpr(1.4f, 13 to 5.0f, 16 to 7.8f, 18 to 11.2f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                ),
                labelAnchor
            )
            addLayerBelowIfMissing(
                style,
                SymbolLayer(LYR_TURN_ARROW_HEAD, SRC_TURN_ARROW_HEAD).withProperties(
                    iconImage(IMG_TURN_ARROW_HEAD),
                    iconSize(Expression.coalesce(Expression.get("scale"), Expression.literal(0.45))),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                ),
                labelAnchor
            )

            // Floating alternative-route ETA pills (tappable on map)
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_ALT_ETA_PILLS, SRC_ALT_ETA_PILLS).withProperties(
                    iconImage(Expression.get("icon")),
                    iconSize(0.75f),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )

            // Live TomTom Traffic Incidents markers
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_INCIDENTS, SRC_INCIDENTS).withProperties(
                    iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_INC_JAM))),
                    iconSize(0.62f),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )

            // Waze-style crowd-sourced Road Reports
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_REPORTS, SRC_REPORTS).withProperties(
                    iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_REP_HAZARD))),
                    iconSize(0.70f),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )

            // Destination gold pin + soft pulse halo
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_GLOW, SRC_DEST).withProperties(
                    circleRadius(18f),
                    circleColor("#D4A359"),
                    circleOpacity(0.30f),
                    circleBlur(0.8f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_RING, SRC_DEST).withProperties(
                    circleRadius(10f),
                    circleColor("#D4A359"),
                    circleStrokeColor("#0E4D3B"),
                    circleStrokeWidth(2.5f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_DOT, SRC_DEST).withProperties(
                    circleRadius(3.5f),
                    circleColor("#0E4D3B")
                )
            )

            // Long-press dropped pin
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DROPPED_RING, SRC_DROPPED_PIN).withProperties(
                    circleRadius(9.5f),
                    circleColor("#0D9488"),
                    circleStrokeColor("#D4A359"),
                    circleStrokeWidth(2.5f)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DROPPED_DOT, SRC_DROPPED_PIN).withProperties(
                    circleRadius(3f),
                    circleColor("#EDEBE4")
                )
            )

            // User location subtle accuracy halo + directional heading cone + emerald/gold chevron
            addLayerIfMissing(
                style,
                CircleLayer(LYR_USER_HALO, SRC_USER).withProperties(
                    circleRadius(Expression.coalesce(Expression.get("haloRadius"), Expression.literal(18.0))),
                    circleColor("#2B8A65"),
                    circleOpacity(0.15f),
                    circleStrokeColor("#D8B46A"),
                    circleStrokeWidth(1.3f),
                    circleStrokeOpacity(0.38f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_USER_CONE, SRC_USER).withProperties(
                    iconImage(IMG_HEADING_CONE),
                    iconSize(puckZoomScaleExpr()),
                    iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_USER_CHEVRON, SRC_USER).withProperties(
                    iconImage(IMG_PUCK_CHEVRON),
                    iconSize(puckZoomScaleExpr()),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )
        }
    }

    private fun renderHeadingConeBitmap(): Bitmap {
        badgeCache[IMG_HEADING_CONE]?.let { if (!it.isRecycled) return it }
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val path = Path().apply {
            moveTo(64f, 124f)
            lineTo(18f, 10f)
            lineTo(110f, 10f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                64f, 124f, 64f, 10f,
                intArrayOf(0x662B8A65, 0x222B8A65, 0x002B8A65),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(path, paint)
        badgeCache[IMG_HEADING_CONE] = bmp
        return bmp
    }

    fun updateIncidents(style: Style, incidents: List<com.sahl.maps.data.TrafficIncident>) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_INCIDENTS) ?: return@runOnMainIfLoaded
            val features = incidents.mapNotNull { inc ->
                if (!inc.point.lat.isFinite() || !inc.point.lon.isFinite()) return@mapNotNull null
                val icon = when (inc.kind) {
                    com.sahl.maps.data.IncidentKind.ACCIDENT -> IMG_INC_ACCIDENT
                    com.sahl.maps.data.IncidentKind.ROADWORK -> IMG_INC_ROADWORK
                    com.sahl.maps.data.IncidentKind.CLOSURE -> IMG_INC_CLOSURE
                    else -> IMG_INC_JAM
                }
                Feature.fromGeometry(Point.fromLngLat(inc.point.lon, inc.point.lat)).apply {
                    addStringProperty("icon", icon)
                    addStringProperty("id", inc.id)
                }
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    fun updateRoadReports(style: Style, reports: List<RoadReport>) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_REPORTS) ?: return@runOnMainIfLoaded
            val features = reports.mapNotNull { rep ->
                if (!rep.point.lat.isFinite() || !rep.point.lon.isFinite()) return@mapNotNull null
                val icon = when (rep.kind) {
                    HazardKind.ACCIDENT -> IMG_REP_ACCIDENT
                    HazardKind.TRAFFIC_JAM -> IMG_REP_JAM
                    HazardKind.POLICE -> IMG_REP_POLICE
                    HazardKind.SPEED_CAMERA -> IMG_REP_CAMERA
                    HazardKind.HAZARD -> IMG_REP_HAZARD
                    HazardKind.ROADWORK -> IMG_REP_ROADWORK
                }
                Feature.fromGeometry(Point.fromLngLat(rep.point.lon, rep.point.lat)).apply {
                    addStringProperty("icon", icon)
                    addStringProperty("id", rep.id)
                }
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    fun updateUserLocation(
        style: Style,
        point: GeoPoint,
        bearingDeg: Float = 0f,
        accuracyMeters: Float = 15f,
        haloPulseScale: Float = 1f
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_USER) ?: return@runOnMainIfLoaded
            val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
            val safeAcc = if (accuracyMeters.isFinite()) accuracyMeters else 15f
            val clampedAcc = safeAcc.coerceIn(6f, 45f)
            val pulse = if (haloPulseScale.isFinite()) haloPulseScale.coerceIn(0.85f, 1.15f) else 1f
            val haloRadiusDp = (14f + ((clampedAcc - 6f) / 39f) * 22f) * pulse
            val feature = Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)).apply {
                addNumberProperty("bearing", safeBearing)
                addNumberProperty("haloRadius", haloRadiusDp)
            }
            src.setGeoJson(feature)
        }
    }

    fun updateDroppedPin(style: Style, point: GeoPoint?) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_DROPPED_PIN) ?: return@runOnMainIfLoaded
            if (point == null) {
                droppedPinAnimator?.cancel()
                src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            } else {
                if (!point.lat.isFinite() || !point.lon.isFinite()) return@runOnMainIfLoaded
                src.setGeoJson(Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)))
            }
        }
    }

    fun animateDroppedPin(style: Style, point: GeoPoint) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        runOnMainIfLoaded(style) {
            updateDroppedPin(style, point)
            val ringLayer = style.getLayerAs<CircleLayer>(LYR_DROPPED_RING) ?: return@runOnMainIfLoaded
            droppedPinAnimator?.cancel()
            droppedPinAnimator = ValueAnimator.ofFloat(2f, 9.5f).apply {
                duration = 260L
                interpolator = OvershootInterpolator(1.8f)
                addUpdateListener { va ->
                    if (!style.isFullyLoaded) {
                        va.cancel()
                        return@addUpdateListener
                    }
                    val r = va.animatedValue as Float
                    runCatching { ringLayer.setProperties(circleRadius(r)) }
                }
                start()
            }
        }
    }

    fun updateRoute(
        style: Style,
        route: RoutePlan?,
        alternatives: List<RoutePlan> = emptyList(),
        selectedIndex: Int = 0,
        traversedPointIndex: Int = 0,
        snappedPoint: GeoPoint? = null
    ) {
        if (!style.isFullyLoaded) return
        val st = stateFor(style)
        val validRoutePts = route?.points
            ?.filter { it.lat.isFinite() && it.lon.isFinite() }
            .orEmpty()
        val destPt = route?.destination?.point
        val hasValidDest = destPt != null && destPt.lat.isFinite() && destPt.lon.isFinite()

        if (route == null || validRoutePts.size < 2 || !hasValidDest) {
            st.routeJob?.cancel()
            st.trimJob?.cancel()
            st.lastTrimmedLat = Double.NaN
            st.lastTrimmedLon = Double.NaN
            st.lastTrimTimeMs = 0L
            routeCache = null
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_LINE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_HEAD)?.setGeoJson(emptyFeatureCollection)
            }
            return
        }

        st.routeJob?.cancel()
        st.routeJob = computeScope.launch {
            val cache = getOrBuildRouteCache(route, validRoutePts)
            val allMlPts = cache.smoothedMapLibrePts
            val mappedIdx = if (cache.origToSmoothed.isNotEmpty()) {
                val rawIdx = traversedPointIndex.coerceIn(0, cache.origToSmoothed.lastIndex)
                cache.origToSmoothed[rawIdx].coerceIn(0, (allMlPts.lastIndex - 1).coerceAtLeast(0))
            } else {
                traversedPointIndex.coerceIn(0, (allMlPts.lastIndex - 1).coerceAtLeast(0))
            }

            val altFeatures = alternatives.mapIndexedNotNull { idx, alt ->
                if (idx == selectedIndex) return@mapIndexedNotNull null
                val validAltPts = alt.points.filter { it.lat.isFinite() && it.lon.isFinite() }
                if (validAltPts.size < 2) return@mapIndexedNotNull null
                Feature.fromGeometry(LineString.fromLngLats(validAltPts.map { Point.fromLngLat(it.lon, it.lat) }))
            }

            val proj = if (snappedPoint != null && snappedPoint.lat.isFinite() && snappedPoint.lon.isFinite()) {
                projectOntoPolyline(cache.smoothedPoints, snappedPoint, mappedIdx)
            } else {
                null
            }

            val aheadMlPts: List<Point> = if (proj != null) {
                GeoMath.remainingRoutePoints(cache.smoothedPoints, proj.projected, proj.segmentIndex)
                    .map { Point.fromLngLat(it.lon, it.lat) }
            } else {
                allMlPts.subList(mappedIdx, allMlPts.size)
            }
            val aheadFeature = if (aheadMlPts.size >= 2) {
                Feature.fromGeometry(LineString.fromLngLats(aheadMlPts))
            } else null

            val modFeatures = ArrayList<Feature>(cache.trafficSections.size)
            val slowFeatures = ArrayList<Feature>(cache.trafficSections.size)
            val heavyFeatures = ArrayList<Feature>(cache.trafficSections.size)
            val splitSeg = proj?.segmentIndex ?: mappedIdx
            val splitGeo = proj?.projected
            for (sec in cache.trafficSections) {
                val segGeo = if (splitGeo != null) {
                    sliceTrafficSegment(cache.smoothedPoints, sec.startIdx, sec.endIdx, splitSeg, splitGeo)
                } else {
                    val start = sec.startIdx.coerceIn(mappedIdx, cache.smoothedPoints.lastIndex)
                    val end = sec.endIdx.coerceIn(start, cache.smoothedPoints.lastIndex)
                    if (end - start >= 1) cache.smoothedPoints.subList(start, end + 1) else null
                }
                if (segGeo != null && segGeo.size >= 2) {
                    val feat = Feature.fromGeometry(LineString.fromLngLats(segGeo.map { Point.fromLngLat(it.lon, it.lat) }))
                    when (sec.level) {
                        CongestionLevel.MODERATE -> modFeatures.add(feat)
                        CongestionLevel.SLOW -> slowFeatures.add(feat)
                        CongestionLevel.HEAVY -> heavyFeatures.add(feat)
                        CongestionLevel.CLEAR -> Unit
                    }
                }
            }

            val altCollection = FeatureCollection.fromFeatures(altFeatures)
            val modCollection = FeatureCollection.fromFeatures(modFeatures)
            val slowCollection = FeatureCollection.fromFeatures(slowFeatures)
            val heavyCollection = FeatureCollection.fromFeatures(heavyFeatures)
            val destFeature = Feature.fromGeometry(Point.fromLngLat(destPt!!.lon, destPt.lat))

            runOnMainIfLoaded(style) {
                ensureLayers(style)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(altCollection)
                // Zero stale route tail behind vehicle on both Phone and Android Auto
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED)?.setGeoJson(emptyFeatureCollection)
                val baseSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)
                if (aheadFeature != null) {
                    baseSrc?.setGeoJson(aheadFeature)
                } else {
                    baseSrc?.setGeoJson(emptyFeatureCollection)
                }
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(modCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(slowCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(heavyCollection)
                style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(destFeature)
            }
        }
    }

    fun trimActiveRouteToPoint(
        style: Style,
        point: GeoPoint,
        hintSegmentIndex: Int = 0
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite() || !style.isFullyLoaded) return
        val cache = routeCache ?: return
        if (cache.smoothedPoints.size < 2) return

        val st = stateFor(style)
        val nowMs = android.os.SystemClock.uptimeMillis()
        if (st.lastTrimmedLat.isFinite() && st.lastTrimmedLon.isFinite()) {
            val movedM = GeoMath.distanceMeters(GeoPoint(st.lastTrimmedLat, st.lastTrimmedLon), point)
            if (movedM < 0.75 || (movedM < 1.5 && (nowMs - st.lastTrimTimeMs) < 55L)) return
        }
        st.lastTrimmedLat = point.lat
        st.lastTrimmedLon = point.lon
        st.lastTrimTimeMs = nowMs

        st.trimJob?.cancel()
        st.trimJob = computeScope.launch {
            val mappedHint = if (cache.origToSmoothed.isNotEmpty()) {
                val clamped = hintSegmentIndex.coerceIn(0, cache.origToSmoothed.lastIndex)
                cache.origToSmoothed[clamped]
            } else {
                hintSegmentIndex
            }

            val proj = projectOntoPolyline(cache.smoothedPoints, point, mappedHint) ?: return@launch
            val segIdx = proj.segmentIndex
            val splitGeo = proj.projected
            val remaining = GeoMath.remainingRoutePoints(cache.smoothedPoints, splitGeo, segIdx)
            if (remaining.size < 2) return@launch
            val aheadFeature = Feature.fromGeometry(
                LineString.fromLngLats(remaining.map { Point.fromLngLat(it.lon, it.lat) })
            )

            val modCollection: FeatureCollection?
            val slowCollection: FeatureCollection?
            val heavyCollection: FeatureCollection?
            if (cache.trafficSections.isNotEmpty()) {
                val modFeatures = ArrayList<Feature>(cache.trafficSections.size)
                val slowFeatures = ArrayList<Feature>(cache.trafficSections.size)
                val heavyFeatures = ArrayList<Feature>(cache.trafficSections.size)
                for (sec in cache.trafficSections) {
                    val segGeo = sliceTrafficSegment(cache.smoothedPoints, sec.startIdx, sec.endIdx, segIdx, splitGeo)
                    if (segGeo != null && segGeo.size >= 2) {
                        val feat = Feature.fromGeometry(LineString.fromLngLats(segGeo.map { Point.fromLngLat(it.lon, it.lat) }))
                        when (sec.level) {
                            CongestionLevel.MODERATE -> modFeatures.add(feat)
                            CongestionLevel.SLOW -> slowFeatures.add(feat)
                            CongestionLevel.HEAVY -> heavyFeatures.add(feat)
                            CongestionLevel.CLEAR -> Unit
                        }
                    }
                }
                modCollection = FeatureCollection.fromFeatures(modFeatures)
                slowCollection = FeatureCollection.fromFeatures(slowFeatures)
                heavyCollection = FeatureCollection.fromFeatures(heavyFeatures)
            } else {
                modCollection = null
                slowCollection = null
                heavyCollection = null
            }

            runOnMainIfLoaded(style) {
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)?.setGeoJson(aheadFeature)
                if (modCollection != null && slowCollection != null && heavyCollection != null) {
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(modCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(slowCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(heavyCollection)
                }
            }
        }
    }

    fun updateTurnArrow(
        style: Style,
        maneuverPoint: GeoPoint?,
        distanceToStepMeters: Int,
        hintSegmentIndex: Int = 0
    ) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val lineSrc = style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_LINE) ?: return@runOnMainIfLoaded
            val headSrc = style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_HEAD) ?: return@runOnMainIfLoaded
            val cache = routeCache
            val smoothed = cache?.smoothedPoints.orEmpty()
            if (maneuverPoint == null || distanceToStepMeters !in 1..TURN_ARROW_VISIBILITY_M || smoothed.size < 2) {
                lineSrc.setGeoJson(emptyFeatureCollection)
                headSrc.setGeoJson(emptyFeatureCollection)
                return@runOnMainIfLoaded
            }
            val mappedHint = if (cache != null && cache.origToSmoothed.isNotEmpty()) {
                cache.origToSmoothed[hintSegmentIndex.coerceIn(0, cache.origToSmoothed.lastIndex)]
            } else hintSegmentIndex
            val geom = computeTurnArrowGeometry(smoothed, maneuverPoint, mappedHint)
            if (geom == null) {
                lineSrc.setGeoJson(emptyFeatureCollection)
                headSrc.setGeoJson(emptyFeatureCollection)
                return@runOnMainIfLoaded
            }
            val linePts = geom.stemPoints.map { Point.fromLngLat(it.lon, it.lat) }
            lineSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(linePts)))
            val headScale = if (distanceToStepMeters <= 120) 0.56 else 0.44
            val headFeat = Feature.fromGeometry(Point.fromLngLat(geom.tipPoint.lon, geom.tipPoint.lat)).apply {
                addNumberProperty("bearing", geom.exitBearing)
                addNumberProperty("scale", headScale)
            }
            headSrc.setGeoJson(headFeat)
        }
    }

    fun updateAlternativeEtaPills(
        style: Style,
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        isDark: Boolean,
        formatEta: (RoutePlan, Int, Boolean) -> String
    ) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_ALT_ETA_PILLS) ?: return@runOnMainIfLoaded
            if (alternatives.size <= 1) {
                src.setGeoJson(emptyFeatureCollection)
                return@runOnMainIfLoaded
            }
            val features = ArrayList<Feature>(alternatives.size)
            alternatives.forEachIndexed { idx, alt ->
                val isSelected = idx == selectedIndex
                val otherPts = alternatives.mapIndexedNotNull { oIdx, other ->
                    if (oIdx == idx) null else other.points
                }
                val anchor = pickEtaPillAnchor(alt.points, otherPts) ?: return@forEachIndexed
                val label = formatEta(alt, idx, isSelected)
                val imgId = "sahl-eta-pill-$idx"
                val cacheKey = "eta:$label:$isSelected:$isDark"
                val bmp = badgeCache[cacheKey]?.takeUnless { it.isRecycled }
                    ?: createEtaPillBitmap(label, isSelected, isDark).also { badgeCache[cacheKey] = it }
                addImageIfValid(style, imgId, bmp)
                features.add(
                    Feature.fromGeometry(Point.fromLngLat(anchor.lon, anchor.lat)).apply {
                        addStringProperty("icon", imgId)
                        addNumberProperty("routeIndex", idx)
                    }
                )
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }
}

/**
 * 60fps continuous ValueAnimator using LinearInterpolator with adaptive duration matching
 * the last GPS fix interval (clamped 700..1200ms) so motion never stutters between fixes.
 */
class SmoothPuckAnimator(
    private val onFrame: (GeoPoint, Float, Float) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var animator: ValueAnimator? = null
    private var currentPoint: GeoPoint? = null
    private var currentBearing: Float = 0f
    private var currentAccuracy: Float = 15f
    private var lastFixTimeMs: Long = 0L

    fun animateTo(target: GeoPoint, targetBearing: Float, targetAccuracy: Float = 15f) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { animateTo(target, targetBearing, targetAccuracy) }
            return
        }
        if (!target.lat.isFinite() || !target.lon.isFinite()) return
        val safeTargetBearing = if (targetBearing.isFinite()) targetBearing else currentBearing
        val safeTargetAcc = if (targetAccuracy.isFinite()) targetAccuracy else currentAccuracy

        val now = System.currentTimeMillis()
        val startPt = currentPoint
        if (startPt == null) {
            currentPoint = target
            currentBearing = safeTargetBearing
            currentAccuracy = safeTargetAcc
            lastFixTimeMs = now
            onFrame(target, safeTargetBearing, safeTargetAcc)
            return
        }

        val bearingDelta = GeoMath.shortestAngleDelta(currentBearing, safeTargetBearing)
        val unchangedPos = kotlin.math.abs(target.lat - startPt.lat) < 1e-7 &&
            kotlin.math.abs(target.lon - startPt.lon) < 1e-7
        val unchangedBearing = kotlin.math.abs(bearingDelta) < 0.5f
        val unchangedAcc = kotlin.math.abs(safeTargetAcc - currentAccuracy) < 1f
        if (unchangedPos && unchangedBearing && unchangedAcc) {
            return
        }

        val adaptiveDurationMs = if (lastFixTimeMs > 0L) {
            (now - lastFixTimeMs).coerceIn(700L, 1200L)
        } else 950L
        lastFixTimeMs = now

        val startBearing = currentBearing
        val startAcc = currentAccuracy

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = adaptiveDurationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                val pt = GeoPoint(
                    lat = startPt.lat + (target.lat - startPt.lat) * f,
                    lon = startPt.lon + (target.lon - startPt.lon) * f
                )
                val b = ((startBearing + bearingDelta * f) + 360f) % 360f
                val acc = startAcc + (safeTargetAcc - startAcc) * f
                currentPoint = pt
                currentBearing = b
                currentAccuracy = acc
                onFrame(pt, b, acc)
            }
            start()
        }
    }

    fun updateBearingImmediate(bearing: Float) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateBearingImmediate(bearing) }
            return
        }
        if (!bearing.isFinite()) return
        val pt = currentPoint ?: return
        if (animator?.isRunning == true) return
        val delta = GeoMath.shortestAngleDelta(currentBearing, bearing)
        if (kotlin.math.abs(delta) < 0.5f) return
        currentBearing = ((bearing % 360f) + 360f) % 360f
        onFrame(pt, currentBearing, currentAccuracy)
    }

    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancel() }
            return
        }
        animator?.cancel()
        animator = null
    }
}

/**
 * Unified 60fps Choreographer loop driving puck interpolation, fractional route trimming,
 * and predictive look-ahead camera movement from a single frame callback.
 */
class ChoreographerNavLoop(
    private val onFrame: (FrameState) -> Unit
) : Choreographer.FrameCallback {

    data class FrameState(
        val puckPoint: GeoPoint,
        val puckBearing: Float,
        val puckAccuracy: Float,
        val cameraTarget: GeoPoint,
        val cameraBearing: Float,
        val cameraZoom: Double,
        val cameraPitch: Double,
        val isActiveNav: Boolean,
        val hintSegmentIndex: Int,
        val haloPulseScale: Float = 1f
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastFrameNanos = 0L

    private var startPoint: GeoPoint? = null
    private var targetPoint: GeoPoint? = null
    private var startBearing = 0f
    private var targetBearing = 0f
    private var bearingDelta = 0f
    private var startAccuracy = 15f
    private var targetAccuracy = 15f

    private var currentPuckPoint: GeoPoint? = null
    private var currentPuckBearing = 0f
    private var currentPuckAccuracy = 15f

    private var fixStartMs = 0L
    private var lastFixArrivalMs = 0L
    private var interpDurationMs = 900L

    private var speedKmh = 0f
    private var routePoints: List<GeoPoint> = emptyList()
    private var hintSegmentIndex = 0
    private var isActiveNav = false
    private var distanceToNextStepMeters = Int.MAX_VALUE
    private var upcomingManeuver: ManeuverKind? = null

    private var cameraInitialized = false
    private var cameraBearing = 0f
    private var cameraZoom = 17.6
    private var cameraPitch = 52.0
    private var cameraTargetLat = Double.NaN
    private var cameraTargetLon = Double.NaN
    private var smoothedLookAheadM = 0.0

    fun onLocationFix(
        target: GeoPoint,
        targetBearing: Float,
        targetAccuracy: Float = 15f,
        speedKmh: Float = 0f,
        routePoints: List<GeoPoint>? = null,
        hintSegmentIndex: Int = 0,
        isActiveNav: Boolean = false,
        distanceToNextStepMeters: Int = Int.MAX_VALUE,
        upcomingManeuver: ManeuverKind? = null
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                onLocationFix(
                    target,
                    targetBearing,
                    targetAccuracy,
                    speedKmh,
                    routePoints,
                    hintSegmentIndex,
                    isActiveNav,
                    distanceToNextStepMeters,
                    upcomingManeuver
                )
            }
            return
        }
        if (!target.lat.isFinite() || !target.lon.isFinite()) return

        val safeBearing = if (targetBearing.isFinite()) ((targetBearing % 360f) + 360f) % 360f else currentPuckBearing
        val safeAcc = if (targetAccuracy.isFinite()) targetAccuracy else currentPuckAccuracy
        val safeSpeed = if (speedKmh.isFinite()) speedKmh.coerceAtLeast(0f) else 0f

        this.speedKmh = safeSpeed
        this.routePoints = routePoints.orEmpty()
        this.hintSegmentIndex = hintSegmentIndex
        this.isActiveNav = isActiveNav
        this.distanceToNextStepMeters = distanceToNextStepMeters
        this.upcomingManeuver = upcomingManeuver

        val now = System.currentTimeMillis()
        val prev = currentPuckPoint
        if (prev == null) {
            currentPuckPoint = target
            currentPuckBearing = safeBearing
            currentPuckAccuracy = safeAcc
            startPoint = target
            targetPoint = target
            startBearing = safeBearing
            this.targetBearing = safeBearing
            bearingDelta = 0f
            startAccuracy = safeAcc
            this.targetAccuracy = safeAcc
            lastFixArrivalMs = now
            fixStartMs = now

            val (z, p) = MapRouteRenderer.navAdaptiveCamera(safeSpeed)
            cameraBearing = safeBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true

            val lookAheadM = if (isActiveNav) (18.0 + safeSpeed * 0.35).coerceIn(18.0, 56.0) else 0.0
            smoothedLookAheadM = lookAheadM
            val camTarget = if (lookAheadM > 0.0) {
                GeoMath.projectPoint(target, safeBearing.toDouble(), lookAheadM)
            } else target
            cameraTargetLat = camTarget.lat
            cameraTargetLon = camTarget.lon
            onFrame(
                FrameState(
                    puckPoint = target,
                    puckBearing = safeBearing,
                    puckAccuracy = safeAcc,
                    cameraTarget = camTarget,
                    cameraBearing = cameraBearing,
                    cameraZoom = cameraZoom,
                    cameraPitch = cameraPitch,
                    isActiveNav = isActiveNav,
                    hintSegmentIndex = hintSegmentIndex
                )
            )
            if (isActiveNav) startLoopIfNeeded()
            return
        }

        val adaptiveDuration = if (lastFixArrivalMs > 0L) {
            (now - lastFixArrivalMs).coerceIn(320L, 1100L)
        } else 900L
        lastFixArrivalMs = now

        startPoint = prev
        targetPoint = target
        startBearing = currentPuckBearing
        this.targetBearing = safeBearing
        bearingDelta = GeoMath.shortestAngleDelta(currentPuckBearing, safeBearing)
        startAccuracy = currentPuckAccuracy
        this.targetAccuracy = safeAcc
        fixStartMs = now
        interpDurationMs = adaptiveDuration

        if (!cameraInitialized) {
            val (z, p) = MapRouteRenderer.navAdaptiveCamera(safeSpeed)
            cameraBearing = safeBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true
        }
        startLoopIfNeeded()
    }

    fun updateBearingImmediate(bearing: Float) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateBearingImmediate(bearing) }
            return
        }
        if (!bearing.isFinite()) return
        val pt = currentPuckPoint ?: return
        if (running) return
        val norm = ((bearing % 360f) + 360f) % 360f
        if (kotlin.math.abs(GeoMath.shortestAngleDelta(currentPuckBearing, norm)) < 0.5f) return
        currentPuckBearing = norm
        targetBearing = norm
        startBearing = norm
        bearingDelta = 0f
        onFrame(
            FrameState(
                puckPoint = pt,
                puckBearing = norm,
                puckAccuracy = currentPuckAccuracy,
                cameraTarget = pt,
                cameraBearing = cameraBearing,
                cameraZoom = cameraZoom,
                cameraPitch = cameraPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex
            )
        )
    }

    fun snapCameraTo(point: GeoPoint, bearing: Float, zoom: Double, pitch: Double) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { snapCameraTo(point, bearing, zoom, pitch) }
            return
        }
        if (bearing.isFinite()) cameraBearing = ((bearing % 360f) + 360f) % 360f
        if (zoom.isFinite()) cameraZoom = zoom
        if (pitch.isFinite()) cameraPitch = pitch
        cameraInitialized = true
        val puckPt = currentPuckPoint ?: point
        val lookAheadM = if (isActiveNav) (18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0) else 0.0
        smoothedLookAheadM = lookAheadM
        val camTarget = if (lookAheadM > 0.0) {
            GeoMath.projectPoint(puckPt, cameraBearing.toDouble(), lookAheadM)
        } else puckPt
        cameraTargetLat = camTarget.lat
        cameraTargetLon = camTarget.lon
        onFrame(
            FrameState(
                puckPoint = puckPt,
                puckBearing = currentPuckBearing,
                puckAccuracy = currentPuckAccuracy,
                cameraTarget = camTarget,
                cameraBearing = cameraBearing,
                cameraZoom = cameraZoom,
                cameraPitch = cameraPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex
            )
        )
    }

    private fun startLoopIfNeeded() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return

        val dtSec = if (lastFrameNanos > 0L) {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        } else {
            1f / 60f
        }
        lastFrameNanos = frameTimeNanos

        val sp = startPoint
        val tp = targetPoint
        if (sp == null || tp == null) {
            running = false
            return
        }

        val elapsedMs = (System.currentTimeMillis() - fixStartMs).coerceAtLeast(0L)
        val frac = (elapsedMs.toFloat() / interpDurationMs.toFloat()).coerceIn(0f, 1f)

        var puckPt: GeoPoint
        if (isActiveNav && routePoints.size >= 2) {
            val totalStepDist = GeoMath.distanceMeters(sp, tp)
            val interpArc = if (totalStepDist in 0.5..160.0) {
                MapRouteRenderer.advanceAlongPolyline(routePoints, sp, totalStepDist * frac, hintSegmentIndex)
            } else null
            puckPt = interpArc?.first ?: GeoPoint(
                lat = sp.lat + (tp.lat - sp.lat) * frac,
                lon = sp.lon + (tp.lon - sp.lon) * frac
            )
            if (elapsedMs > interpDurationMs && speedKmh >= 5f) {
                val extraSec = ((elapsedMs - interpDurationMs).coerceAtMost(900L)) / 1000.0
                // Smooth exponential velocity decay so 1Hz GPS gaps glide continuously without abrupt stops
                val dampedExtraSec = 0.9 * (1.0 - kotlin.math.exp(-extraSec / 0.55)) * 0.55
                val extDist = (speedKmh / 3.6) * dampedExtraSec
                if (extDist > 0.05) {
                    puckPt = MapRouteRenderer.advanceAlongPolyline(routePoints, puckPt, extDist, hintSegmentIndex)?.first
                        ?: GeoMath.projectPoint(puckPt, targetBearing.toDouble(), extDist)
                }
            }
        } else {
            puckPt = GeoPoint(
                lat = sp.lat + (tp.lat - sp.lat) * frac,
                lon = sp.lon + (tp.lon - sp.lon) * frac
            )
            if (isActiveNav && elapsedMs > interpDurationMs && speedKmh >= 5f) {
                val extraSec = ((elapsedMs - interpDurationMs).coerceAtMost(500L)) / 1000.0
                val dampedExtraSec = extraSec * (1.0 - 0.35 * (extraSec / 0.5))
                val extDist = (speedKmh / 3.6) * dampedExtraSec
                if (extDist > 0.0) {
                    puckPt = GeoMath.projectPoint(puckPt, targetBearing.toDouble(), extDist)
                }
            }
        }
        var snappedToRoute = false
        if (isActiveNav && routePoints.size >= 2) {
            val snap = GeoMath.snapToPolyline(puckPt, routePoints, hintSegmentIndex)
            if (snap.distanceOffRouteMeters <= 35.0) {
                puckPt = snap.snappedPoint
                snappedToRoute = true
            }
        }
        val rawPuckB = ((startBearing + bearingDelta * frac) % 360f + 360f) % 360f
        val puckB = if (snappedToRoute) {
            val tangent = MapRouteRenderer.computePredictiveBearing(
                currentPos = puckPt,
                fallbackBearing = rawPuckB,
                routePoints = routePoints,
                hintSegmentIndex = hintSegmentIndex,
                lookAheadMeters = 8.0
            )
            MapRouteRenderer.smoothBearingCircular(currentPuckBearing, tangent, dtSec, tauSec = 0.12f)
        } else {
            rawPuckB
        }
        val puckAcc = startAccuracy + (targetAccuracy - startAccuracy) * frac

        currentPuckPoint = puckPt
        currentPuckBearing = puckB
        currentPuckAccuracy = puckAcc

        val camTarget = if (isActiveNav) {
            val predLookAhead = (11.0 + speedKmh * 0.10).coerceIn(11.0, 22.0)
            val predBearing = MapRouteRenderer.computePredictiveBearing(
                currentPos = puckPt,
                fallbackBearing = puckB,
                routePoints = routePoints,
                hintSegmentIndex = hintSegmentIndex,
                lookAheadMeters = predLookAhead
            )
            cameraBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = cameraBearing,
                targetDeg = predBearing,
                dtSec = dtSec,
                tauSec = 0.22f
            )
            val (targetZ, targetP) = MapRouteRenderer.navAdaptiveCamera(
                speedKmh = speedKmh,
                distanceToNextStepMeters = distanceToNextStepMeters,
                upcomingManeuver = upcomingManeuver
            )
            val camAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / 0.55)
            cameraZoom += (targetZ - cameraZoom) * camAlpha
            cameraPitch += (targetP - cameraPitch) * camAlpha

            val isTurnApproach = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART &&
                distanceToNextStepMeters in 1..260
            val turnTighten = if (isTurnApproach) {
                (1.0 - distanceToNextStepMeters / 260.0).coerceIn(0.0, 1.0) * 0.35
            } else 0.0
            val targetLookAheadM = ((18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0)) * (1.0 - turnTighten)
            smoothedLookAheadM = if (smoothedLookAheadM > 0.0) {
                MapRouteRenderer.smoothScalar(smoothedLookAheadM, targetLookAheadM, dtSec, tauSec = 0.45f)
            } else targetLookAheadM
            val desiredCamTarget = GeoMath.projectPoint(puckPt, cameraBearing.toDouble(), smoothedLookAheadM)
            val shouldSnapCam = !cameraTargetLat.isFinite() || !cameraTargetLon.isFinite() ||
                GeoMath.distanceMeters(GeoPoint(cameraTargetLat, cameraTargetLon), desiredCamTarget) > 120.0
            if (shouldSnapCam) {
                cameraTargetLat = desiredCamTarget.lat
                cameraTargetLon = desiredCamTarget.lon
            } else {
                cameraTargetLat = MapRouteRenderer.smoothScalar(cameraTargetLat, desiredCamTarget.lat, dtSec, tauSec = 0.14f)
                cameraTargetLon = MapRouteRenderer.smoothScalar(cameraTargetLon, desiredCamTarget.lon, dtSec, tauSec = 0.14f)
            }
            GeoPoint(cameraTargetLat, cameraTargetLon)
        } else {
            puckPt
        }

        val pulseScale = 1f + 0.06f * kotlin.math.sin((frameTimeNanos / 1_000_000_000.0) * 2.4).toFloat()

        onFrame(
            FrameState(
                puckPoint = puckPt,
                puckBearing = puckB,
                puckAccuracy = puckAcc,
                cameraTarget = camTarget,
                cameraBearing = cameraBearing,
                cameraZoom = cameraZoom,
                cameraPitch = cameraPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex,
                haloPulseScale = pulseScale
            )
        )

        if (isActiveNav || frac < 1f) {
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            running = false
        }
    }

    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancel() }
            return
        }
        running = false
        lastFrameNanos = 0L
        cameraTargetLat = Double.NaN
        cameraTargetLon = Double.NaN
        smoothedLookAheadM = 0.0
        Choreographer.getInstance().removeFrameCallback(this)
    }
}
