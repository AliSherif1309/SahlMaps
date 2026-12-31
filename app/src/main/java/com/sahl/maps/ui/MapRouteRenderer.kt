package com.sahl.maps.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.LruCache
import android.view.Choreographer
import android.view.animation.OvershootInterpolator
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.NavPuckScale
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReport
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.data.VehicleAtlasTracker
import com.sahl.maps.data.VehiclePitchBand
import com.sahl.maps.data.VehicleTurntableCatalog
import com.sahl.maps.nav.AlternativeRoutePolicy
import com.sahl.maps.nav.FreeDriveCameraPolicy
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.ManeuverZoomPolicy
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonOptions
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
    private const val IMG_PUCK_SHADOW = "sahl-puck-shadow"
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
    private const val IMG_CAM_SPEED = CameraIconRenderer.IMG_CAM_SPEED
    private const val IMG_CAM_REDLIGHT = CameraIconRenderer.IMG_CAM_REDLIGHT
    private const val IMG_CAM_AVERAGE = CameraIconRenderer.IMG_CAM_AVERAGE
    private const val IMG_CAM_SEATBELT = CameraIconRenderer.IMG_CAM_SEATBELT
    private const val IMG_CAM_SURV = CameraIconRenderer.IMG_CAM_SURV
    private const val IMG_PIN_HOME = "sahl-pin-home"
    private const val IMG_PIN_WORK = "sahl-pin-work"
    private const val IMG_PIN_CAR = "sahl-pin-car"
    private const val IMG_PIN_FAVORITE = "sahl-pin-favorite"
    private const val IMG_WAYPOINT_PREFIX = "sahl-waypoint-"
    private const val IMG_ROUTE_CHEVRON = "sahl-route-chevron-img"
    private const val IMG_TURN_ARROW_HEAD = "sahl-turn-arrow-head-img"
    private const val IMG_FORK_DOT_GOLD_DARK = "sahl-fork-dot-gold-dark"
    private const val IMG_FORK_DOT_GOLD_DAY = "sahl-fork-dot-gold-day"
    private const val IMG_FORK_DOT_FASTER_DARK = "sahl-fork-dot-faster-dark"
    private const val IMG_FORK_DOT_FASTER_DAY = "sahl-fork-dot-faster-day"
    private const val IMG_FORK_DOT_SAME_DARK = "sahl-fork-dot-same-dark"
    private const val IMG_FORK_DOT_SAME_DAY = "sahl-fork-dot-same-day"
    internal const val IMG_TRAFFIC_SIGNAL = "sahl-traffic-signal-img"
    internal const val IMG_SPEED_BUMP = "sahl-speed-bump-img"
    internal const val IMG_DEST_PIN_3D = "sahl-dest-pin-3d"

    private const val SRC_ALT_ROUTES = "sahl-alt-routes-src"
    private const val SRC_ALT_FORK_DOTS = "sahl-alt-fork-dots-src"
    private const val SRC_ROUTE_TRAVERSED = "sahl-route-traversed-src"
    private const val SRC_ROUTE_BASE = "sahl-route-base-src"
    private const val SRC_ROUTE_TRAFFIC_MOD = "sahl-route-mod-src"
    private const val SRC_ROUTE_TRAFFIC_SLOW = "sahl-route-slow-src"
    private const val SRC_ROUTE_TRAFFIC_HEAVY = "sahl-route-heavy-src"
    private const val SRC_TURN_ARROW_LINE = "sahl-turn-arrow-line-src"
    private const val SRC_TURN_ARROW_HEAD = "sahl-turn-arrow-head-src"
    private const val SRC_NEXT_TURN_ARROW_LINE = "sahl-next-turn-arrow-line-src"
    private const val SRC_NEXT_TURN_ARROW_HEAD = "sahl-next-turn-arrow-head-src"
    private const val SRC_ALT_ETA_PILLS = "sahl-alt-eta-pills-src"
    private const val SRC_INCIDENTS = "sahl-incidents-src"
    private const val SRC_REPORTS = "sahl-reports-src"
    private const val SRC_CAMERAS = "sahl-cameras-src"
    private const val SRC_TRAFFIC_SIGNALS = "sahl-traffic-signals-src"
    private const val SRC_SPEED_BUMPS = "sahl-speed-bumps-src"
    private const val SRC_SAVED_PINS = "sahl-saved-pins-src"
    private const val SRC_WAYPOINTS = "sahl-waypoints-src"
    private const val SRC_USER = "sahl-user-src"
    private const val SRC_DEST = "sahl-dest-src"
    private const val SRC_DEST_CONNECTOR = "sahl-dest-connector-src"
    private const val SRC_DROPPED_PIN = "sahl-dropped-pin-src"

    const val LYR_ALT_ROUTES_CASING = "sahl-alt-routes-casing"
    const val LYR_ALT_ROUTES = "sahl-alt-routes"
    const val LYR_ALT_FORK_DOT = "sahl-alt-fork-dot"
    private const val LYR_ROUTE_TRAVERSED = "sahl-route-traversed"
    private const val LYR_ROUTE_SHADOW = "sahl-route-shadow"
    private const val LYR_ROUTE_GLOW = "sahl-route-glow"
    internal const val LYR_ROUTE_CASING = "sahl-route-casing"
    internal const val LYR_ROUTE_CLEAR = "sahl-route-clear"
    internal const val LYR_ROUTE_MOD = "sahl-route-mod"
    internal const val LYR_ROUTE_SLOW = "sahl-route-slow"
    internal const val LYR_ROUTE_HEAVY = "sahl-route-heavy"
    internal const val LYR_ROUTE_SHEEN = "sahl-route-sheen"
    internal const val LYR_ROUTE_CHEVRONS = "sahl-route-chevrons"
    internal const val LYR_TURN_ARROW_SHADOW = "sahl-turn-arrow-shadow"
    internal const val LYR_TURN_ARROW_LINE = "sahl-turn-arrow-line"
    internal const val LYR_TURN_ARROW_HEAD = "sahl-turn-arrow-head"
    internal const val LYR_NEXT_TURN_ARROW_SHADOW = "sahl-next-turn-arrow-shadow"
    internal const val LYR_NEXT_TURN_ARROW_LINE = "sahl-next-turn-arrow-line"
    internal const val LYR_NEXT_TURN_ARROW_HEAD = "sahl-next-turn-arrow-head"
    private const val TRAFFIC_TRIM_MIN_INTERVAL_MS = 350L
    internal const val ACTIVE_ROUTE_FULL_DETAIL_METERS = 1_500.0
    internal const val ACTIVE_ROUTE_FAR_STRIDE_METERS = 120.0
    internal const val EXIT_RAMP_TURN_ARROW_POST_METERS = 34.0
    const val LYR_ALT_ETA_PILLS = "sahl-alt-eta-pills"
    const val LYR_INCIDENTS = "sahl-incidents"
    const val LYR_REPORTS = "sahl-reports"
    const val LYR_CAMERAS = "sahl-cameras"
    const val LYR_TRAFFIC_SIGNALS = "sahl-traffic-signals"
    internal const val TRAFFIC_SIGNAL_MIN_ZOOM = 15.2f
    const val LYR_SPEED_BUMPS = "sahl-speed-bumps"
    internal const val SPEED_BUMP_MIN_ZOOM = 15.0f
    private const val LYR_SAVED_PINS = "sahl-saved-pins"
    internal const val LYR_WAYPOINT_PIN = "sahl-waypoint-pin"
    internal const val LYR_DEST_CONNECTOR = "sahl-dest-connector"
    internal const val LYR_DEST_GLOW = "sahl-dest-glow"
    internal const val LYR_DEST_RING = "sahl-dest-ring"
    internal const val LYR_DEST_PIN = "sahl-dest-pin"
    internal const val DEST_CONNECTOR_MIN_DISTANCE_M = 6.0
    private const val LYR_DROPPED_RING = "sahl-dropped-ring"
    private const val LYR_DROPPED_DOT = "sahl-dropped-dot"
    internal const val LYR_USER_HALO = "sahl-user-halo"
    internal const val LYR_USER_CONE = "sahl-user-cone"
    internal const val LYR_USER_SHADOW = "sahl-user-shadow"
    internal const val LYR_USER_CHEVRON = "sahl-user-chevron"

    internal const val CAMERA_ICON_ALLOW_OVERLAP = true
    internal const val CAMERA_ICON_IGNORE_PLACEMENT = true
    internal const val ALT_PILL_ICON_ALLOW_OVERLAP = true
    internal const val ALT_PILL_ICON_IGNORE_PLACEMENT = true
    internal const val DEST_PIN_ICON_ALLOW_OVERLAP = true
    internal const val DEST_PIN_ICON_IGNORE_PLACEMENT = true
    internal val DESTINATION_PIN_LAYER_IDS: List<String> = listOf(
        LYR_DEST_GLOW,
        LYR_DEST_RING,
        LYR_DEST_PIN
    )
    internal val PUCK_LAYER_IDS: List<String> = listOf(
        LYR_USER_HALO,
        LYR_USER_CONE,
        LYR_USER_SHADOW,
        LYR_USER_CHEVRON
    )
    internal val ALT_ROUTE_LAYER_IDS: List<String> = listOf(
        LYR_ALT_ROUTES_CASING,
        LYR_ALT_ROUTES,
        LYR_ALT_FORK_DOT
    )
    internal val ROUTE_TRAFFIC_LAYER_IDS: List<String> = listOf(
        LYR_ROUTE_MOD,
        LYR_ROUTE_SLOW,
        LYR_ROUTE_HEAVY
    )
    private val ROUTE_ABOVE_TRAFFIC_ANCHOR_IDS: List<String> = listOf(
        LYR_ROUTE_SHEEN,
        LYR_ROUTE_CHEVRONS,
        LYR_NEXT_TURN_ARROW_SHADOW,
        LYR_NEXT_TURN_ARROW_LINE,
        LYR_NEXT_TURN_ARROW_HEAD,
        LYR_TURN_ARROW_SHADOW,
        LYR_TURN_ARROW_LINE,
        LYR_TURN_ARROW_HEAD,
        LYR_USER_HALO,
        LYR_USER_CONE,
        LYR_USER_SHADOW,
        LYR_USER_CHEVRON
    )
    private val TURN_AND_PUCK_LAYER_IDS: List<String> = listOf(
        LYR_NEXT_TURN_ARROW_SHADOW,
        LYR_NEXT_TURN_ARROW_LINE,
        LYR_NEXT_TURN_ARROW_HEAD,
        LYR_TURN_ARROW_SHADOW,
        LYR_TURN_ARROW_LINE,
        LYR_TURN_ARROW_HEAD,
        LYR_USER_HALO,
        LYR_USER_CONE,
        LYR_USER_SHADOW,
        LYR_USER_CHEVRON
    )
    internal val ACTIVE_ROUTE_CORE_LAYER_IDS: List<String> = listOf(
        LYR_ROUTE_CASING,
        LYR_ROUTE_CLEAR,
        LYR_ROUTE_MOD,
        LYR_ROUTE_SLOW,
        LYR_ROUTE_HEAVY,
        LYR_ROUTE_SHEEN,
        LYR_ROUTE_CHEVRONS,
        LYR_NEXT_TURN_ARROW_SHADOW,
        LYR_NEXT_TURN_ARROW_LINE,
        LYR_NEXT_TURN_ARROW_HEAD,
        LYR_TURN_ARROW_SHADOW,
        LYR_TURN_ARROW_LINE,
        LYR_TURN_ARROW_HEAD
    )

    internal data class StyleLayerDescriptor(
        val id: String,
        val isSymbol: Boolean
    )

    internal data class AltRouteLayerPlacement(
        val alreadyOptimal: Boolean,
        val belowLayerId: String?,
        val activeRouteNeedsRelift: Boolean
    )

    internal fun isBaseGeometryOrTrafficLayer(layer: StyleLayerDescriptor): Boolean =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.isBaseGeometryOrTrafficLayer(layer)

    internal fun resolveRouteStackAnchor(layers: List<StyleLayerDescriptor>): String? =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.resolveRouteStackAnchor(layers)

    internal fun resolveAltRouteLayerPlacement(layers: List<StyleLayerDescriptor>): AltRouteLayerPlacement =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.resolveAltRouteLayerPlacement(layers, ALT_ROUTE_LAYER_IDS, LYR_ROUTE_CASING)

    internal data class RouteTrafficLayerPlacement(
        val alreadyOptimal: Boolean,
        val belowLayerId: String?,
        val aboveLayerId: String?,
        val activeRouteNeedsReorder: Boolean
    )

    internal fun resolveRouteTrafficLayerPlacement(layerIds: List<String>): RouteTrafficLayerPlacement =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.resolveRouteTrafficLayerPlacement(
            layerIds, LYR_ROUTE_CLEAR, LYR_ROUTE_MOD, LYR_ROUTE_SLOW, LYR_ROUTE_HEAVY,
            TURN_AND_PUCK_LAYER_IDS, ROUTE_ABOVE_TRAFFIC_ANCHOR_IDS
        )

    internal data class CameraLayerPlacement(
        val alreadyOptimal: Boolean,
        val belowLayerId: String?
    )

    internal fun resolveCameraLayerPlacement(layerIds: List<String>): CameraLayerPlacement =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.resolveCameraLayerPlacement(layerIds, LYR_CAMERAS, PUCK_LAYER_IDS)

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val badgeCache = ConcurrentHashMap<String, Bitmap>()
    private val etaPillCache = object : LruCache<String, Bitmap>(64) {}
    internal const val PUCK_ICON_SIZE_PHONE_EXPLORE = 0.38f
    internal const val PUCK_ICON_SIZE_PHONE_NAV = 0.46f
    internal const val PUCK_ICON_SIZE_CAR_EXPLORE = 0.46f
    internal const val PUCK_ICON_SIZE_CAR_NAV = 0.54f
    internal val CAMERA_BASE_ZOOM_STOPS: List<Pair<Int, Float>> = listOf(
        9 to 0.36f,
        12 to 0.54f,
        14 to 0.70f,
        17 to 0.86f
    )
    private var currentCameraIconScale: Float = com.sahl.maps.data.MapsPrefs.DEFAULT_CAMERA_ICON_SCALE
    private var useStudioVehiclePuck: Boolean = true
    private var currentAvatarStyle: NavAvatarStyle = NavAvatarStyle.FLOATING_ARROW_3D
    private var currentAvatarColor: NavAvatarColor = NavAvatarColor.PEARL_WHITE

    internal fun cameraIconZoomStops(scale: Float): List<Pair<Int, Float>> =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.cameraIconZoomStops(CAMERA_BASE_ZOOM_STOPS, scale)

    private fun buildCameraIconSizeExpression(scale: Float): Expression {
        val stops = cameraIconZoomStops(scale)
        return zoomWidthExpr(1.2f, *stops.toTypedArray())
    }

    internal fun studioPuckIconSize(
        isCarSurface: Boolean,
        isNavigating: Boolean,
        userScale: Float
    ): Float {
        val base = when {
            isCarSurface && isNavigating -> PUCK_ICON_SIZE_CAR_NAV
            isCarSurface -> PUCK_ICON_SIZE_CAR_EXPLORE
            isNavigating -> PUCK_ICON_SIZE_PHONE_NAV
            else -> PUCK_ICON_SIZE_PHONE_EXPLORE
        }
        return base * com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(userScale)
    }

    internal data class RouteTrafficSpan(
        val startIdx: Int,
        val endIdx: Int,
        val level: CongestionLevel
    )

    internal data class TrimmedTrafficBands(
        val moderate: List<List<GeoPoint>>,
        val slow: List<List<GeoPoint>>,
        val heavy: List<List<GeoPoint>>,
        val signature: String
    )

    internal fun mapTrafficSectionsToSmoothed(
        rawSections: List<TrafficSection>,
        origToSmoothed: IntArray,
        smoothedSize: Int
    ): List<RouteTrafficSpan> =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.mapTrafficSectionsToSmoothed(rawSections, origToSmoothed, smoothedSize)

    internal fun buildTrimmedTrafficBands(
        smoothedPoints: List<GeoPoint>,
        trafficSections: List<RouteTrafficSpan>,
        splitSegmentIndex: Int,
        splitPoint: GeoPoint?
    ): TrimmedTrafficBands =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.buildTrimmedTrafficBands(
            smoothedPoints, trafficSections, splitSegmentIndex, splitPoint
        )

    private data class RouteGeometryCache(
        val key: String,
        val geomKey: String,
        val trafficKey: String,
        val rawPoints: List<GeoPoint>,
        val smoothedPoints: List<GeoPoint>,
        val smoothedMapLibrePts: List<Point>,
        val smoothedCumulativeDistances: DoubleArray,
        val origToSmoothed: IntArray,
        val trafficSections: List<RouteTrafficSpan>
    )

    private class StyleRenderState {
        var routeCache: RouteGeometryCache? = null
        var lastRouteKey: String = ""
        var lastGeomKey: String = ""
        var lastTrafficKey: String = ""
        var lastAltsSig: String = ""
        var lastAltClipBucket: Int = -1
        var lastAltClippedSig: String = ""
        var lastRouteIsNav: Boolean = false
        var lastTrimmedLat: Double = Double.NaN
        var lastTrimmedLon: Double = Double.NaN
        var lastTrimmedSegIdx: Int = -1
        var lastTrimmedAlongM: Double = -1.0
        var lastTrimTimeMs: Long = 0L
        var baseRouteStartAlongM: Double = 0.0
        var baseRouteLengthM: Double = 0.0
        var activeTrafficSpans: List<TrafficGradientSpan> = emptyList()
        var lastGradientAlongM: Double = -1.0
        var lastGradientProgressFrac: Double = 0.0
        var lastStructuralTrimAlongM: Double = -1.0
        var lastStructuralTrimTimeMs: Long = 0L
        var lastTrafficSig: String = ""
        var lastTrafficBandStructSig: String = ""
        var lastTrafficTrimUploadMs: Long = 0L
        var lastPuckConfigSig: String = ""
        var vehiclePuckStyle: com.sahl.maps.data.VehiclePuckStyle = com.sahl.maps.data.VehiclePuckStyle.PEARL_WHITE
        var puckIsCarSurface: Boolean = false
        var puckIsNavigating: Boolean = false
        var puckSizeScale: Float = 1.0f
        var droppedPinAnimator: ValueAnimator? = null
        val vehicleAtlasTracker: VehicleAtlasTracker = VehicleAtlasTracker()
        var activeTurntableStyle: com.sahl.maps.data.VehiclePuckStyle? = null
        var lastVehicle3DMode: Boolean? = null
        var lastVehicleAtlasIconId: String = ""
        var lastUserPoint: GeoPoint? = null
        var lastUserBearingDeg: Float = 0f
        var lastUserAccuracyM: Float = 15f
        var lastUserHaloPulse: Float = 1f
        var lastEmittedUserPoint: GeoPoint? = null
        var lastEmittedUserBearingDeg: Float = Float.NaN
        var lastEmittedUserAccuracyM: Float = Float.NaN
        var lastEmittedUserHaloPulse: Float = Float.NaN
        var lastEmittedUserIconId: String? = null
        var lastIncidentsSig: Int = 0
        var lastReportsSig: Int = 0
        var lastCamerasSig: Long = Long.MIN_VALUE
        var lastTrafficSignalsSig: Long = Long.MIN_VALUE
        var lastSpeedBumpsSig: Long = Long.MIN_VALUE
        var camerasVisible: Boolean = true
        var cameraIconScale: Float = currentCameraIconScale
        val registeredCameraIcons: MutableSet<String> = HashSet()
        val registeredWaypointIcons: MutableSet<String> = HashSet()
        var lastSavedPinsSig: Int = 0
        var lastWaypointsSig: Int = 0
        var lastDestPulseActive: Boolean = false
        var lastDestPulseBucket: Int = -1
        var lastRouteThemeIsDark: Boolean? = null
        var lastAltPillsSig: String = ""
        var lastAltPillsCheapSig: String = ""
        var lastTurnArrowSig: String = ""
        var lastTurnArrowGeomSig: String = ""
        var lastTurnArrowGeom: TurnArrowGeometry? = null
        var lastTurnArrowVisible: Boolean = false
        var lastTurnArrowHeadLarge: Boolean = false
        var lastTurnArrowOpacityBucket: Int = -1
        var lastTurnArrowScaleBucket: Int = -1
        var lastNextTurnArrowSig: String = ""
        var routeJob: Job? = null
        var trimJob: Job? = null
        var etaPillJob: Job? = null
    }

    private val styleStates = WeakHashMap<Style, StyleRenderState>()
    private val computeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val emptyFeatureCollection: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

    private fun stateFor(style: Style): StyleRenderState = synchronized(styleStates) {
        styleStates.getOrPut(style) { StyleRenderState() }
    }

    private fun normalizeDensity(bmp: Bitmap): Bitmap {
        runCatching { bmp.density = DisplayMetrics.DENSITY_XHIGH }
        return bmp
    }

    private fun computeCumulativeDistances(points: List<GeoPoint>): DoubleArray {
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] + GeoMath.distanceMeters(points[i - 1], points[i])
        }
        return cum
    }

    private fun buildGeomKey(validRoutePts: List<GeoPoint>): String {
        val firstPt = validRoutePts.first()
        val lastPt = validRoutePts.last()
        return "${validRoutePts.size}:${firstPt.lat}:${firstPt.lon}:${lastPt.lat}:${lastPt.lon}"
    }

    private fun buildTrafficKey(trafficSections: List<TrafficSection>): String {
        if (trafficSections.isEmpty()) return ""
        val sb = StringBuilder(trafficSections.size * 12)
        for (sec in trafficSections) {
            if (sec.level == CongestionLevel.CLEAR) continue
            sb.append(sec.level.ordinal).append(':').append(sec.startPointIndex).append('-').append(sec.endPointIndex).append(';')
        }
        return sb.toString()
    }

    private fun buildRouteKey(route: RoutePlan, validRoutePts: List<GeoPoint>): String {
        val geomKey = buildGeomKey(validRoutePts)
        val trafficKey = buildTrafficKey(route.trafficSections)
        return "$geomKey|$trafficKey"
    }

    private fun getOrBuildRouteCache(st: StyleRenderState, route: RoutePlan, validRoutePts: List<GeoPoint>): RouteGeometryCache {
        val geomKey = buildGeomKey(validRoutePts)
        val trafficKey = buildTrafficKey(route.trafficSections)
        val routeKey = "$geomKey|$trafficKey"
        val existing = st.routeCache
        if (existing != null && existing.key == routeKey) return existing
        if (existing != null && existing.geomKey == geomKey) {
            val updatedTraffic = mapTrafficSectionsToSmoothed(
                rawSections = route.trafficSections,
                origToSmoothed = existing.origToSmoothed,
                smoothedSize = existing.smoothedPoints.size
            )
            val refreshed = existing.copy(
                key = routeKey,
                trafficKey = trafficKey,
                trafficSections = updatedTraffic
            )
            st.routeCache = refreshed
            return refreshed
        }
        val smoothed = smoothRouteCorners(validRoutePts)
        val mlPts = smoothed.points.map { Point.fromLngLat(it.lon, it.lat) }
        val cumDist = computeCumulativeDistances(smoothed.points)
        val origToSmoothed = smoothed.originalToSmoothedIndex
        val traffic = mapTrafficSectionsToSmoothed(
            rawSections = route.trafficSections,
            origToSmoothed = origToSmoothed,
            smoothedSize = smoothed.points.size
        )
        val built = RouteGeometryCache(
            key = routeKey,
            geomKey = geomKey,
            trafficKey = trafficKey,
            rawPoints = validRoutePts,
            smoothedPoints = smoothed.points,
            smoothedMapLibrePts = mlPts,
            smoothedCumulativeDistances = cumDist,
            origToSmoothed = origToSmoothed,
            trafficSections = traffic
        )
        st.routeCache = built
        return built
    }

    data class TrafficGradientSpan(
        val startFrac: Double,
        val endFrac: Double,
        val level: CongestionLevel
    )

    /**
     * Converts smoothed-polyline [RouteTrafficSpan]s into normalized `[0..1]` fractions relative to
     * the currently uploaded `SRC_ROUTE_BASE` slice starting at [baseStartAlongM].
     */
    internal fun buildTrafficGradientSpans(
        cumulativeDistances: DoubleArray,
        trafficSections: List<RouteTrafficSpan>,
        baseStartAlongM: Double
    ): List<TrafficGradientSpan> =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.buildTrafficGradientSpans(
            cumulativeDistances, trafficSections, baseStartAlongM
        )

    internal const val ROUTE_BEHIND_PUCK_ANCHOR_M = 1.5

    internal data class PassedRouteGradientStops(
        val puckFrac: Double,
        val transparentEndFrac: Double,
        val solidStartFrac: Double
    )

    internal fun computePassedRouteGradientStops(
        puckAlongM: Double,
        trimmedBaseAlongM: Double,
        currentLineLengthM: Double,
        behindFeatherMeters: Double = ROUTE_BEHIND_PUCK_ANCHOR_M
    ): PassedRouteGradientStops =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.computePassedRouteGradientStops(
            puckAlongM, trimmedBaseAlongM, currentLineLengthM, behindFeatherMeters
        )

    internal fun buildRouteGradientExpression(
        progressFrac: Double,
        trafficSpans: List<TrafficGradientSpan>,
        clearColorHex: String = NIGHT_ROUTE_CLEAR_COLOR,
        isDark: Boolean = true,
        routeLengthMeters: Double = Double.NaN
    ): Expression =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.buildRouteGradientExpression(
            progressFrac, trafficSpans, clearColorHex, isDark, routeLengthMeters
        )

    internal fun buildSolidTrimGradientExpression(
        progressFrac: Double,
        colorHex: String,
        alpha: Double = 1.0,
        routeLengthMeters: Double = Double.NaN
    ): Expression =
        com.sahl.maps.ui.map.MapRouteLayerPolicy.buildSolidTrimGradientExpression(
            progressFrac, colorHex, alpha, routeLengthMeters
        )

    private fun applyRouteTrimGradients(
        style: Style,
        progressFrac: Double,
        trafficSpans: List<TrafficGradientSpan>,
        isDark: Boolean,
        includeTrafficInCore: Boolean,
        routeLengthMeters: Double = Double.NaN
    ) {
        val clearHex = if (isDark) NIGHT_ROUTE_CLEAR_COLOR else DAY_ROUTE_CLEAR_COLOR
        val casingHex = if (isDark) NIGHT_ROUTE_CASING_COLOR else DAY_ROUTE_CASING_COLOR
        val shadowHex = if (isDark) "#030C09" else "#053328"
        val glowHex = if (isDark) "#10B981" else DAY_ROUTE_CLEAR_COLOR
        val coreSpans = if (includeTrafficInCore) trafficSpans else emptyList()

        style.getLayerAs<LineLayer>(LYR_ROUTE_CLEAR)?.setProperties(
            lineGradient(buildRouteGradientExpression(progressFrac, coreSpans, clearHex, isDark, routeLengthMeters))
        )
        style.getLayerAs<LineLayer>(LYR_ROUTE_CASING)?.setProperties(
            lineGradient(buildSolidTrimGradientExpression(progressFrac, casingHex, 1.0, routeLengthMeters))
        )
        style.getLayerAs<LineLayer>(LYR_ROUTE_SHADOW)?.setProperties(
            lineGradient(buildSolidTrimGradientExpression(progressFrac, shadowHex, 1.0, routeLengthMeters))
        )
        style.getLayerAs<LineLayer>(LYR_ROUTE_GLOW)?.setProperties(
            lineGradient(buildSolidTrimGradientExpression(progressFrac, glowHex, 1.0, routeLengthMeters))
        )
        style.getLayerAs<LineLayer>(LYR_ROUTE_SHEEN)?.setProperties(
            lineGradient(buildSolidTrimGradientExpression(progressFrac, "#FFFFFF", 1.0, routeLengthMeters))
        )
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

    internal const val MAX_SMOOTH_DEVIATION_M = 1.5

    private fun projectOntoPolyline(
        points: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int
    ): com.sahl.maps.ui.map.MapRouteGeometryMath.SegmentProjection? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.projectOntoPolyline(points, point, hintSegmentIndex)

    internal fun smoothRouteCorners(points: List<GeoPoint>): SmoothedRoute =
        com.sahl.maps.ui.map.MapRouteGeometryMath.smoothRouteCorners(points)

    internal fun sliceRouteAtPoint(
        points: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int = 0
    ): FractionalRouteSlice? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.sliceRouteAtPoint(points, point, hintSegmentIndex)

    internal fun sliceTrafficSegment(
        points: List<GeoPoint>,
        secStart: Int,
        secEnd: Int,
        splitSegmentIndex: Int,
        splitPoint: GeoPoint
    ): List<GeoPoint>? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.sliceTrafficSegment(points, secStart, secEnd, splitSegmentIndex, splitPoint)

    internal fun sampleSplineTangentBearing(
        geom: com.sahl.maps.nav.PrecomputedRouteGeometry,
        distanceMeters: Double,
        lookWindowM: Double = 6.0
    ): Float? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.sampleSplineTangentBearing(geom, distanceMeters, lookWindowM)

    internal fun computePredictiveBearing(
        currentPos: GeoPoint,
        fallbackBearing: Float,
        routePoints: List<GeoPoint>,
        hintSegmentIndex: Int,
        lookAheadMeters: Double = 32.0,
        distanceToNextStepMeters: Int = Int.MAX_VALUE
    ): Float =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computePredictiveBearing(
            currentPos, fallbackBearing, routePoints, hintSegmentIndex, lookAheadMeters, distanceToNextStepMeters
        )

    internal fun smoothScalar(
        current: Double,
        target: Double,
        dtSec: Float,
        tauSec: Float
    ): Double =
        com.sahl.maps.ui.map.MapRouteGeometryMath.smoothScalar(current, target, dtSec, tauSec)

    internal fun smoothBearingCircular(
        currentDeg: Float,
        targetDeg: Float,
        dtSec: Float,
        tauSec: Float = 0.28f
    ): Float =
        com.sahl.maps.ui.map.MapRouteGeometryMath.smoothBearingCircular(currentDeg, targetDeg, dtSec, tauSec)

    internal const val PUCK_BEARING_SMOOTH_TAU_SEC = 0.14f
    internal const val VEHICLE_3D_BEARING_SMOOTH_TAU_SEC = 0.08f
    internal const val CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC = 0.38f
    internal const val CAMERA_CHASE_CURVE_BLEND_WEIGHT = 0.10f
    internal const val CURVE_LOOKAHEAD_BLEND_WEIGHT = 0.30f
    internal const val DEFAULT_SWOOP_DURATION_MS = 800L

    internal data class CameraPose(
        val target: GeoPoint,
        val bearing: Float,
        val zoom: Double,
        val pitch: Double
    )

    internal fun cubicEaseOut(t: Double): Double =
        com.sahl.maps.ui.map.MapRouteGeometryMath.cubicEaseOut(t)

    internal fun interpolateCameraSwoop(
        from: CameraPose,
        to: CameraPose,
        progress: Double
    ): CameraPose =
        com.sahl.maps.ui.map.MapRouteGeometryMath.interpolateCameraSwoop(from, to, progress)

    internal fun smoothPuckBearing(
        currentDeg: Float,
        targetDeg: Float,
        dtSec: Float,
        tauSec: Float = PUCK_BEARING_SMOOTH_TAU_SEC
    ): Float = smoothBearingCircular(currentDeg, targetDeg, dtSec, tauSec)

    internal fun blendCurveCameraBearing(
        puckBearing: Float,
        predictiveBearing: Float,
        distanceToNextStepMeters: Int,
        blendWeight: Float = CURVE_LOOKAHEAD_BLEND_WEIGHT
    ): Float =
        com.sahl.maps.ui.map.MapRouteGeometryMath.blendCurveCameraBearing(
            puckBearing, predictiveBearing, distanceToNextStepMeters, blendWeight
        )

    internal fun resolveNavigationPuckBearing(
        rawBearing: Float,
        snappedSegmentBearing: Float?,
        isActiveNav: Boolean
    ): Float =
        com.sahl.maps.ui.map.MapRouteGeometryMath.resolveNavigationPuckBearing(rawBearing, snappedSegmentBearing, isActiveNav)

    internal const val HIGHWAY_SPEED_THRESHOLD_KMH = 85f
    internal const val URBAN_SPEED_THRESHOLD_KMH = 35f
    internal const val JUNCTION_ZOOM_VISIBILITY_M = 250
    internal const val AUTO_ZOOM_DEADBAND = 0.08
    internal const val TURN_ARROW_VISIBILITY_M = 600

    internal fun navAdaptiveCamera(speedKmh: Float): Pair<Double, Double> =
        com.sahl.maps.ui.map.MapRouteGeometryMath.navAdaptiveCamera(speedKmh)

    internal fun navAdaptiveCamera(
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): Pair<Double, Double> =
        com.sahl.maps.ui.map.MapRouteGeometryMath.navAdaptiveCamera(speedKmh, distanceToNextStepMeters, upcomingManeuver)

    internal fun smoothZoomWithHysteresis(
        currentZoom: Double,
        targetZoom: Double,
        dtSec: Float,
        deadband: Double = AUTO_ZOOM_DEADBAND,
        tauSec: Double = 0.65
    ): Double =
        com.sahl.maps.ui.map.MapRouteGeometryMath.smoothZoomWithHysteresis(currentZoom, targetZoom, dtSec, deadband, tauSec)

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
    ): Pair<GeoPoint, Int>? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.advanceAlongPolyline(points, startPoint, distanceMeters, hintSegmentIndex)

    internal const val TURN_ARROW_PRE_METERS = 28.0
    internal const val TURN_ARROW_POST_METERS = 32.0
    internal const val TURN_ARROW_EXIT_TANGENT_M = 9.0

    internal fun computeEffectiveTurnArrowPreMeters(
        distanceToStepMeters: Int,
        maxPreMeters: Double = 16.0
    ): Double {
        if (distanceToStepMeters <= 6) return 0.0
        return (distanceToStepMeters - 6).toDouble().coerceIn(3.0, maxPreMeters)
    }

    internal fun computeEffectiveTurnArrowPostMeters(maxPostMeters: Double = 22.0): Double =
        maxPostMeters.coerceAtLeast(1.0)

    internal fun computeEffectiveTurnArrowPostMetersForManeuver(maneuver: ManeuverKind?): Double =
        when (maneuver) {
            ManeuverKind.EXIT_RIGHT,
            ManeuverKind.EXIT_LEFT,
            ManeuverKind.SLIGHT_RIGHT,
            ManeuverKind.SLIGHT_LEFT -> EXIT_RAMP_TURN_ARROW_POST_METERS
            else -> computeEffectiveTurnArrowPostMeters()
        }

    /**
     * Horizon-decimates the remaining active route points uploaded on every trim tick:
     * keeps 100% of vertices within [fullDetailMeters] ahead of the car and thins distant
     * segments to >= [farStrideMeters] spacing (always preserving the final destination vertex).
     */
    internal fun buildHorizonDecimatedPoints(
        remainingPoints: List<Point>,
        smoothedPoints: List<GeoPoint>,
        cumulativeDistances: DoubleArray,
        splitSegIdx: Int,
        splitAlongM: Double,
        fullDetailMeters: Double = ACTIVE_ROUTE_FULL_DETAIL_METERS,
        farStrideMeters: Double = ACTIVE_ROUTE_FAR_STRIDE_METERS
    ): List<Point> {
        if (remainingPoints.size <= 3 || smoothedPoints.size < 2 || cumulativeDistances.isEmpty()) {
            return remainingPoints
        }
        val out = ArrayList<Point>(remainingPoints.size.coerceAtMost(256))
        out.add(remainingPoints[0])
        var lastKeptFarAlong = splitAlongM + fullDetailMeters
        val lastIdx = remainingPoints.lastIndex
        for (i in 1 until lastIdx) {
            val origIdx = (splitSegIdx + i).coerceIn(0, cumulativeDistances.lastIndex)
            val alongM = cumulativeDistances[origIdx]
            val aheadM = alongM - splitAlongM
            if (aheadM <= fullDetailMeters) {
                out.add(remainingPoints[i])
            } else if ((alongM - lastKeptFarAlong) >= farStrideMeters) {
                out.add(remainingPoints[i])
                lastKeptFarAlong = alongM
            }
        }
        out.add(remainingPoints[lastIdx])
        return out
    }

    internal fun shouldDisplayTurnArrowForGeometry(
        maneuver: ManeuverKind?,
        stemPoints: List<GeoPoint>
    ): Boolean =
        com.sahl.maps.ui.map.MapRouteGeometryMath.shouldDisplayTurnArrowForGeometry(maneuver, stemPoints)

    internal fun computeExitTangentBearing(
        stem: List<GeoPoint>,
        fallbackBearing: Float,
        tangentMeters: Double = TURN_ARROW_EXIT_TANGENT_M
    ): Float =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computeExitTangentBearing(stem, fallbackBearing, tangentMeters)

    internal fun computeTurnArrowGeometry(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int,
        preMeters: Double = TURN_ARROW_PRE_METERS,
        postMeters: Double = TURN_ARROW_POST_METERS
    ): TurnArrowGeometry? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computeTurnArrowGeometry(
            routePoints, maneuverPoint, hintSegmentIndex, preMeters, postMeters
        )

    internal fun clampRouteCalloutFraction(rawFraction: Double): Double =
        com.sahl.maps.ui.map.MapRouteGeometryMath.clampRouteCalloutFraction(rawFraction)

    internal fun pickEtaPillAnchor(
        routePoints: List<GeoPoint>,
        otherRoutes: List<List<GeoPoint>>
    ): GeoPoint? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.pickEtaPillAnchor(routePoints, otherRoutes)

    internal fun computeTurnArrowPlacement(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int
    ): Pair<GeoPoint, Float>? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computeTurnArrowPlacement(routePoints, maneuverPoint, hintSegmentIndex)

    private fun turnArrowHeadBitmap(): Bitmap {
        val cached = badgeCache[IMG_TURN_ARROW_HEAD]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = com.sahl.maps.ui.map.MapRouteBitmapFactory.createTurnArrowHeadBitmap()
        badgeCache[IMG_TURN_ARROW_HEAD] = fresh
        return fresh
    }

    internal data class ForkGatePalette(
        val bgHex: String,
        val textHex: String,
        val borderHex: String,
        val arrowHex: String
    )

    internal const val FORK_GATE_DAY_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_DAY_BG
    internal const val FORK_GATE_DAY_TEXT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_DAY_TEXT
    internal const val FORK_GATE_DAY_BORDER = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_DAY_BORDER
    internal const val FORK_GATE_NIGHT_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_NIGHT_BG
    internal const val FORK_GATE_NIGHT_TEXT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_NIGHT_TEXT
    internal const val FORK_GATE_NIGHT_BORDER = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_NIGHT_BORDER
    internal const val FORK_GATE_FASTER_ACCENT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_FASTER_ACCENT
    internal const val FORK_GATE_FASTER_DAY_ACCENT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_FASTER_DAY_ACCENT
    internal const val FORK_GATE_FASTER_NIGHT_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_FASTER_NIGHT_BG
    internal const val FORK_GATE_FASTER_DAY_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_FASTER_DAY_BG
    internal const val FORK_GATE_SAME_ACCENT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_SAME_ACCENT
    internal const val FORK_GATE_SAME_DAY_ACCENT = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_SAME_DAY_ACCENT
    internal const val FORK_GATE_SAME_NIGHT_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_SAME_NIGHT_BG
    internal const val FORK_GATE_SAME_DAY_BG = com.sahl.maps.ui.map.MapRouteBitmapFactory.FORK_GATE_SAME_DAY_BG

    internal fun resolveForkGatePalette(
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): ForkGatePalette =
        com.sahl.maps.ui.map.MapRouteBitmapFactory.resolveForkGatePalette(isSelected, isDark, isFaster, deltaTone)

    private fun forkDotImageId(deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone, isDark: Boolean): String = when (deltaTone) {
        AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> if (isDark) IMG_FORK_DOT_FASTER_DARK else IMG_FORK_DOT_FASTER_DAY
        AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> if (isDark) IMG_FORK_DOT_SAME_DARK else IMG_FORK_DOT_SAME_DAY
        AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER -> if (isDark) IMG_FORK_DOT_GOLD_DARK else IMG_FORK_DOT_GOLD_DAY
    }

    private fun forkDotBitmap(deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone, isDark: Boolean): Bitmap {
        val key = forkDotImageId(deltaTone, isDark)
        val cached = badgeCache[key]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = createForkDotBitmap(isFaster = deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.FASTER, isDark = isDark, deltaTone = deltaTone)
        badgeCache[key] = fresh
        return fresh
    }

    internal fun createForkDotBitmap(
        isFaster: Boolean,
        isDark: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap =
        com.sahl.maps.ui.map.MapRouteBitmapFactory.createForkDotBitmap(isFaster, isDark, deltaTone)

    internal fun createForkGatePillBitmap(
        label: String,
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean = false,
        branchSide: AlternativeRoutePolicy.ForkBranchSide? = null,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap =
        com.sahl.maps.ui.map.MapRouteBitmapFactory.createForkGatePillBitmap(
            label, isSelected, isDark, isFaster, branchSide, deltaTone
        )

    private fun createEtaPillBitmap(
        label: String,
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean = false
    ): Bitmap = createForkGatePillBitmap(
        label = label,
        isSelected = isSelected,
        isDark = isDark,
        isFaster = isFaster,
        branchSide = null
    )

    private fun routeChevronBitmap(): Bitmap {
        val cached = badgeCache[IMG_ROUTE_CHEVRON]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = com.sahl.maps.ui.map.MapRouteBitmapFactory.createRouteChevronBitmap()
        badgeCache[IMG_ROUTE_CHEVRON] = fresh
        return fresh
    }

    private fun incidentBadgeBitmap(id: String, bgHex: String, glyph: String): Bitmap {
        val cached = badgeCache[id]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = createIncidentBadgeBitmap(bgHex, glyph)
        badgeCache[id] = fresh
        return fresh
    }

    private fun cameraBadgeBitmap(iconId: String, type: CameraType, speedLimitKmh: Int? = null): Bitmap {
        val cached = badgeCache[iconId]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = CameraIconRenderer.renderCameraIcon(type, speedLimitKmh)
        badgeCache[iconId] = fresh
        return fresh
    }

    private fun ensureCameraIconRegistered(
        style: Style,
        st: StyleRenderState,
        iconId: String,
        type: CameraType,
        speedLimitKmh: Int? = null
    ) {
        if (st.registeredCameraIcons.contains(iconId)) return
        addImageIfValid(style, iconId, cameraBadgeBitmap(iconId, type, speedLimitKmh))
        st.registeredCameraIcons.add(iconId)
    }

    private fun puckGroundingShadowBitmap(): Bitmap {
        val cached = badgeCache[IMG_PUCK_SHADOW]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = com.sahl.maps.ui.map.MapRouteBitmapFactory.createPuckGroundingShadowBitmap()
        badgeCache[IMG_PUCK_SHADOW] = fresh
        return fresh
    }

    private fun buildCameraSymbolLayer(
        visible: Boolean,
        scale: Float = currentCameraIconScale
    ): SymbolLayer {
        val collision = com.sahl.maps.ui.map.MapRouteLayerPolicy.cameraCollisionPolicy(isAlertedActive = false)
        return SymbolLayer(LYR_CAMERAS, SRC_CAMERAS).withProperties(
            iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_CAM_SPEED))),
            iconSize(buildCameraIconSizeExpression(scale)),
            iconAllowOverlap(collision.allowOverlap),
            iconIgnorePlacement(collision.ignorePlacement),
            iconPadding(collision.iconPaddingDp),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            visibility(if (visible) Property.VISIBLE else Property.NONE)
        )
    }

    /**
     * Dynamically updates the symbol scale of all speed camera icons (`sahl-cam-*` including
     * speed-limit mini-badges) on both Phone and Android Auto without reloading the style.
     */
    fun updateCameraIconScale(style: Style, scale: Float) {
        val clamped = com.sahl.maps.data.MapsPrefs.clampCameraIconScale(scale)
        currentCameraIconScale = clamped
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            st.cameraIconScale = clamped
            style.getLayer(LYR_CAMERAS)?.setProperties(
                iconSize(buildCameraIconSizeExpression(clamped))
            )
        }
    }

    /**
     * Guarantees [LYR_CAMERAS] is always present and stacked at the top of the MapLibre style
     * above all TomTom/OpenFreeMap roads, labels, 3D buildings, and traffic bands, strictly just
     * below the navigation puck. Safe to call repeatedly after every style load or switch.
     */
    fun ensureCameraLayerOnTop(style: Style) {
        runOnMainIfLoaded(style) {
            addSourceIfMissing(style, GeoJsonSource(SRC_CAMERAS))
            val st = stateFor(style)
            val layerIds = runCatching { style.layers.map { it.id } }.getOrDefault(emptyList())
            val plan = resolveCameraLayerPlacement(layerIds)
            if (plan.alreadyOptimal) return@runOnMainIfLoaded
            runCatching {
                if (style.getLayer(LYR_CAMERAS) != null) {
                    style.removeLayer(LYR_CAMERAS)
                }
                val layer = buildCameraSymbolLayer(st.camerasVisible, st.cameraIconScale)
                val below = plan.belowLayerId
                if (below != null && style.getLayer(below) != null) {
                    style.addLayerBelow(layer, below)
                } else {
                    style.addLayer(layer)
                }
            }
        }
    }

    private fun createIncidentBadgeBitmap(bgHex: String, glyph: String): Bitmap =
        com.sahl.maps.ui.map.MapRouteBitmapFactory.createIncidentBadgeBitmap(bgHex, glyph)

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
            val sd = s.toDouble()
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
            runCatching { style.addImage(id, normalizeDensity(bitmap)) }
        }
    }

    /**
     * Registers a full-resolution 256x256 studio RGBA sprite directly with MapLibre
     * without downscaling or mutating density so 4x supersampling stays razor-sharp.
     */
    private fun addRawImageIfValid(style: Style, id: String, bitmap: Bitmap) {
        if (id.isNotBlank() && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0 && style.isFullyLoaded) {
            runCatching { style.addImage(id, bitmap, false) }
        }
    }

    internal val VEHICLE_TURNTABLE_ZOOM_BASE_STOPS: List<Pair<Float, Float>> = listOf(
        10.0f to 0.46f,
        13.0f to 0.55f,
        15.0f to 0.70f,
        16.5f to 0.88f,
        17.5f to 1.06f,
        18.5f to 1.25f,
        20.0f to 1.39f
    )
    internal const val VEHICLE_CAR_SURFACE_SIZE_MULTIPLIER = 1.12f
    internal const val VEHICLE_SHADOW_SIZE_MULTIPLIER = 1.14f
    internal const val VEHICLE_TURNTABLE_HD_SCALE = 144f / VehicleTurntableCatalog.SPRITE_SIZE_PX.toFloat()

    internal fun vehicleTurntableScaleStops(
        isCarSurface: Boolean,
        userScale: Float,
        extraMultiplier: Float = 1.0f
    ): List<Pair<Float, Float>> {
        val clampedUser = com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(userScale)
        val surfaceMult = if (isCarSurface) VEHICLE_CAR_SURFACE_SIZE_MULTIPLIER else 1.0f
        val mult = clampedUser * surfaceMult * extraMultiplier * VEHICLE_TURNTABLE_HD_SCALE
        return VEHICLE_TURNTABLE_ZOOM_BASE_STOPS.map { (z, base) -> z to (base * mult) }
    }

    internal fun vehicleTurntableZoomScaleExpr(
        isCarSurface: Boolean,
        userScale: Float,
        extraMultiplier: Float = 1.0f
    ): Expression {
        val stops = vehicleTurntableScaleStops(isCarSurface, userScale, extraMultiplier)
        val exprStops = stops.map { (z, s) -> Expression.stop(z.toDouble(), s.toDouble()) }.toTypedArray()
        return Expression.interpolate(
            Expression.exponential(1.25),
            Expression.zoom(),
            *exprStops
        )
    }

    internal fun studioPuckPitchAlignment(@Suppress("UNUSED_PARAMETER") puckStyle: com.sahl.maps.data.VehiclePuckStyle): String =
        Property.ICON_PITCH_ALIGNMENT_MAP

    internal fun studioPuckPitchAlignment(
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        cameraPitchDeg: Double
    ): String = if (puckStyle.hasTurntable3D && VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)) {
        Property.ICON_PITCH_ALIGNMENT_VIEWPORT
    } else {
        Property.ICON_PITCH_ALIGNMENT_MAP
    }

    internal fun studioPuckRotationAlignment(
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        cameraPitchDeg: Double
    ): String = if (puckStyle.hasTurntable3D && VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)) {
        Property.ICON_ROTATION_ALIGNMENT_VIEWPORT
    } else {
        Property.ICON_ROTATION_ALIGNMENT_MAP
    }

    internal fun studioPuckAnchor(
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        cameraPitchDeg: Double
    ): String = if (puckStyle.hasTurntable3D && VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)) {
        Property.ICON_ANCHOR_BOTTOM
    } else {
        Property.ICON_ANCHOR_CENTER
    }

    internal fun studioPuckOffset(
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        cameraPitchDeg: Double
    ): Array<Float> = if (puckStyle.hasTurntable3D && VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)) {
        arrayOf(0f, VehicleTurntableCatalog.ICON_OFFSET_Y_3D_DP)
    } else {
        arrayOf(0f, 0f)
    }

    private fun syncVehicleTurntableAtlas(
        style: Style,
        st: StyleRenderState,
        puckStyle: com.sahl.maps.data.VehiclePuckStyle
    ): Boolean {
        var loadedBitmaps: Map<String, Bitmap> = emptyMap()
        st.vehicleAtlasTracker.syncToVehicle(
            targetStyle = puckStyle,
            loadImageIds = { target ->
                loadedBitmaps = NavAvatarRenderer.loadVehicleTurntablePack(target)
                loadedBitmaps.keys
            },
            onUpload = { ids ->
                if (loadedBitmaps.isNotEmpty() && style.isFullyLoaded) {
                    val batch = HashMap<String, Bitmap>(ids.size)
                    for (id in ids) {
                        val bmp = loadedBitmaps[id]
                        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                            batch[id] = bmp
                        }
                    }
                    if (batch.isNotEmpty()) {
                        runCatching { style.addImages(batch) }.onFailure {
                            for ((id, bmp) in batch) {
                                runCatching { style.addImage(id, bmp, false) }
                            }
                        }
                    }
                }
            },
            onRemove = { oldId ->
                if (style.isFullyLoaded) {
                    runCatching { style.removeImage(oldId) }
                }
            }
        )
        val hasActiveAtlas = puckStyle.hasTurntable3D &&
            st.vehicleAtlasTracker.activeVehicleKey == puckStyle.storageId &&
            st.vehicleAtlasTracker.registeredImageIds.isNotEmpty()
        st.activeTurntableStyle = if (hasActiveAtlas) puckStyle else null
        return hasActiveAtlas
    }

    private fun applyVehiclePitchMode(
        style: Style,
        st: StyleRenderState,
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        cameraPitchDeg: Double,
        force: Boolean = false
    ) {
        val is3D = VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)
        if (!force && st.lastVehicle3DMode == is3D) return
        st.lastVehicle3DMode = is3D
        val layer = style.getLayerAs<SymbolLayer>(LYR_USER_CHEVRON) ?: return
        if (is3D) {
            layer.setProperties(
                iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                iconRotate(0f),
                iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                iconOffset(arrayOf(0f, VehicleTurntableCatalog.ICON_OFFSET_Y_3D_DP))
            )
        } else {
            layer.setProperties(
                iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                iconAnchor(Property.ICON_ANCHOR_CENTER),
                iconOffset(arrayOf(0f, 0f))
            )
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
        puckStyle: com.sahl.maps.data.VehiclePuckStyle,
        isCarSurface: Boolean = false,
        isNavigating: Boolean = false,
        sizeScale: Float = 1.0f
    ) {
        val clampedScale = com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(sizeScale)
        useStudioVehiclePuck = true
        currentAvatarStyle = puckStyle.toNavAvatarStyle()
        currentAvatarColor = puckStyle.toNavAvatarColor()
        val resolvedSize = studioPuckIconSize(isCarSurface, isNavigating, clampedScale)
        val configSig = "${puckStyle.name}:$isCarSurface:$isNavigating:$clampedScale"
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            st.vehiclePuckStyle = puckStyle
            st.puckIsCarSurface = isCarSurface
            st.puckIsNavigating = isNavigating
            st.puckSizeScale = clampedScale
            ensureLayers(style)
            if (st.lastPuckConfigSig == configSig) return@runOnMainIfLoaded
            st.lastPuckConfigSig = configSig
            val hasTurntable = syncVehicleTurntableAtlas(style, st, puckStyle)
            style.getLayerAs<CircleLayer>(LYR_USER_HALO)?.setProperties(
                visibility(Property.NONE)
            )
            style.getLayerAs<SymbolLayer>(LYR_USER_CONE)?.setProperties(
                visibility(Property.NONE)
            )
            if (hasTurntable) {
                val defaultChaseId = VehicleTurntableCatalog.atlasImageId(puckStyle, VehiclePitchBand.CHASE_3D, 0)
                val shadowId = VehicleTurntableCatalog.shadowAtlasImageId(puckStyle)
                val initialPitch = if (isNavigating) 52.0 else 0.0
                style.getLayerAs<SymbolLayer>(LYR_USER_SHADOW)?.setProperties(
                    iconImage(Expression.coalesce(Expression.get("shadowIcon"), Expression.literal(shadowId))),
                    iconSize(
                        vehicleTurntableZoomScaleExpr(
                            isCarSurface = isCarSurface,
                            userScale = clampedScale,
                            extraMultiplier = VEHICLE_SHADOW_SIZE_MULTIPLIER
                        )
                    ),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 2f)),
                    iconOpacity(0.92f),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    visibility(Property.VISIBLE)
                )
                style.getLayerAs<SymbolLayer>(LYR_USER_CHEVRON)?.setProperties(
                    iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(defaultChaseId))),
                    iconSize(vehicleTurntableZoomScaleExpr(isCarSurface, clampedScale)),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
                applyVehiclePitchMode(style, st, puckStyle, initialPitch, force = true)
                // Immediately refresh the feature icon if we already have a user position
                st.lastUserPoint?.let { pt ->
                    val resolvedIcon = VehicleTurntableCatalog.resolveAtlasImageId(puckStyle, 0f, initialPitch)
                    st.lastVehicleAtlasIconId = resolvedIcon
                    emitUserLocationFeature(
                        style = style,
                        point = pt,
                        bearingDeg = st.lastUserBearingDeg,
                        accuracyMeters = st.lastUserAccuracyM,
                        haloPulseScale = st.lastUserHaloPulse,
                        iconId = resolvedIcon,
                        shadowIconId = shadowId
                    )
                }
            } else {
                st.lastVehicle3DMode = null
                st.lastVehicleAtlasIconId = ""
                val bmp = NavAvatarRenderer.renderVehiclePuck(puckStyle)
                addRawImageIfValid(style, IMG_PUCK_CHEVRON, bmp)
                style.getLayerAs<SymbolLayer>(LYR_USER_SHADOW)?.setProperties(
                    visibility(Property.NONE)
                )
                style.getLayerAs<SymbolLayer>(LYR_USER_CHEVRON)?.setProperties(
                    iconImage(IMG_PUCK_CHEVRON),
                    iconSize(resolvedSize),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 0f)),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(studioPuckPitchAlignment(puckStyle))
                )
            }
        }
    }

    fun updateAvatarAppearance(
        style: Style,
        avatarStyle: NavAvatarStyle,
        avatarColor: NavAvatarColor
    ) {
        useStudioVehiclePuck = false
        currentAvatarStyle = avatarStyle
        currentAvatarColor = avatarColor
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val st = stateFor(style)
            st.lastPuckConfigSig = ""
            syncVehicleTurntableAtlas(style, st, com.sahl.maps.data.VehiclePuckStyle.PEARL_WHITE)
            st.lastVehicle3DMode = null
            st.lastVehicleAtlasIconId = ""
            val bmp = NavAvatarRenderer.renderPuckBitmap(avatarStyle, avatarColor)
            addImageIfValid(style, IMG_PUCK_CHEVRON, bmp)
            style.getLayerAs<CircleLayer>(LYR_USER_HALO)?.setProperties(
                visibility(Property.VISIBLE)
            )
            // Hide MapLibre's duplicate heading cone for 3D vehicle avatars that already have headlights
            val showCone = avatarStyle == NavAvatarStyle.CLASSIC_RING || avatarStyle == NavAvatarStyle.SHARP_GOLD_ARROW
            style.getLayerAs<SymbolLayer>(LYR_USER_CONE)?.setProperties(
                visibility(if (showCone) Property.VISIBLE else Property.NONE)
            )
            style.getLayerAs<SymbolLayer>(LYR_USER_SHADOW)?.setProperties(
                visibility(Property.NONE)
            )
            style.getLayerAs<SymbolLayer>(LYR_USER_CHEVRON)?.setProperties(
                iconImage(IMG_PUCK_CHEVRON),
                iconSize(puckZoomScaleExpr()),
                iconAnchor(Property.ICON_ANCHOR_CENTER),
                iconOffset(arrayOf(0f, 0f)),
                iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP)
            )
        }
    }

    /**
     * Resolves a safe label anchor layer ID strictly ABOVE all TomTom Vector & OpenFreeMap
     * road, building (2D/3D), and traffic layers so route & alternative ribbons are never buried.
     */
    private fun resolveRouteLabelAnchor(style: Style): String? {
        val descriptors = runCatching {
            style.layers.map { StyleLayerDescriptor(id = it.id, isSymbol = it is SymbolLayer) }
        }.getOrDefault(emptyList())
        return resolveRouteStackAnchor(descriptors)
    }

    private fun scaledZoomWidthExpr(base: Float, vararg stops: Pair<Int, Float>): Expression {
        val safeBase = if (base.isFinite() && base > 0f && base != 1f) base.toDouble() else 1.5
        val scaleExpr = Expression.coalesce(Expression.get("widthScale"), Expression.literal(1.0))
        val exprStops = stops.map { (z, w) ->
            Expression.stop(z.toDouble(), Expression.product(Expression.literal(w.toDouble()), scaleExpr))
        }.toTypedArray()
        return Expression.interpolate(
            Expression.exponential(safeBase),
            Expression.zoom(),
            *exprStops
        )
    }

    private fun buildAltCasingLayer(isDark: Boolean): LineLayer =
        LineLayer(LYR_ALT_ROUTES_CASING, SRC_ALT_ROUTES).withProperties(
            lineColor(if (isDark) NIGHT_ALT_ROUTE_CASING_COLOR else DAY_ALT_ROUTE_CASING_COLOR),
            lineOpacity(Expression.coalesce(Expression.get("casingOpacity"), Expression.literal(1.0))),
            lineWidth(scaledZoomWidthExpr(1.5f, 8 to ALT_CASING_WIDTH_Z8, 13 to ALT_CASING_WIDTH_Z13, 17 to ALT_CASING_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun altRouteLineColorExpr(isDark: Boolean): Expression = Expression.match(
        Expression.coalesce(Expression.get("deltaTone"), Expression.literal("SLOWER")),
        Expression.color(Color.parseColor(if (isDark) NIGHT_ALT_ROUTE_COLOR else DAY_ALT_ROUTE_COLOR)),
        Expression.stop("FASTER", Expression.color(Color.parseColor(if (isDark) NIGHT_ALT_FASTER_COLOR else DAY_ALT_FASTER_COLOR))),
        Expression.stop("SAME_ETA", Expression.color(Color.parseColor(if (isDark) NIGHT_ALT_SAME_ETA_COLOR else DAY_ALT_SAME_ETA_COLOR)))
    )

    private fun buildAltLineLayer(isDark: Boolean): LineLayer =
        LineLayer(LYR_ALT_ROUTES, SRC_ALT_ROUTES).withProperties(
            lineColor(altRouteLineColorExpr(isDark)),
            lineOpacity(Expression.coalesce(Expression.get("opacity"), Expression.literal(1.0))),
            lineDasharray(ALT_ROUTE_DASH_ARRAY),
            lineWidth(scaledZoomWidthExpr(1.5f, 8 to ALT_LINE_WIDTH_Z8, 13 to ALT_LINE_WIDTH_Z13, 17 to ALT_LINE_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_BUTT),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun buildAltForkDotLayer(): SymbolLayer =
        SymbolLayer(LYR_ALT_FORK_DOT, SRC_ALT_FORK_DOTS).withProperties(
            iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_FORK_DOT_GOLD_DARK))),
            iconSize(zoomWidthExpr(1.2f, 9 to 0.56f, 13 to 0.72f, 17 to 0.88f)),
            iconOpacity(Expression.coalesce(Expression.get("opacity"), Expression.literal(1.0))),
            iconAllowOverlap(ALT_PILL_ICON_ALLOW_OVERLAP),
            iconIgnorePlacement(ALT_PILL_ICON_IGNORE_PLACEMENT),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT)
        )

    private fun buildAltEtaPillsLayer(): SymbolLayer =
        SymbolLayer(LYR_ALT_ETA_PILLS, SRC_ALT_ETA_PILLS).withProperties(
            iconImage(Expression.get("icon")),
            iconSize(0.86f),
            iconOpacity(Expression.coalesce(Expression.get("opacity"), Expression.literal(1.0))),
            iconAllowOverlap(ALT_PILL_ICON_ALLOW_OVERLAP),
            textAllowOverlap(true),
            iconIgnorePlacement(ALT_PILL_ICON_IGNORE_PLACEMENT),
            textIgnorePlacement(true),
            symbolAvoidEdges(true),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT)
        )

    private fun buildRouteCasingLayer(isDark: Boolean): LineLayer =
        LineLayer(LYR_ROUTE_CASING, SRC_ROUTE_BASE).withProperties(
            lineColor(if (isDark) NIGHT_ROUTE_CASING_COLOR else DAY_ROUTE_CASING_COLOR),
            lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_CASING_WIDTH_Z8, 13 to ACTIVE_ROUTE_CASING_WIDTH_Z13, 17 to ACTIVE_ROUTE_CASING_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun buildRouteClearLayer(isDark: Boolean): LineLayer =
        LineLayer(LYR_ROUTE_CLEAR, SRC_ROUTE_BASE).withProperties(
            lineColor(if (isDark) NIGHT_ROUTE_CLEAR_COLOR else DAY_ROUTE_CLEAR_COLOR),
            lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_LINE_WIDTH_Z8, 13 to ACTIVE_ROUTE_LINE_WIDTH_Z13, 17 to ACTIVE_ROUTE_LINE_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun buildRouteModLayer(isDark: Boolean): LineLayer {
        val (modColor, _, _) = routeTrafficColors(isDark)
        return LineLayer(LYR_ROUTE_MOD, SRC_ROUTE_TRAFFIC_MOD).withProperties(
            lineColor(modColor),
            lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_LINE_WIDTH_Z8, 13 to ACTIVE_ROUTE_LINE_WIDTH_Z13, 17 to ACTIVE_ROUTE_LINE_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )
    }

    private fun buildRouteSlowLayer(isDark: Boolean): LineLayer {
        val (_, slowColor, _) = routeTrafficColors(isDark)
        return LineLayer(LYR_ROUTE_SLOW, SRC_ROUTE_TRAFFIC_SLOW).withProperties(
            lineColor(slowColor),
            lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_LINE_WIDTH_Z8, 13 to ACTIVE_ROUTE_LINE_WIDTH_Z13, 17 to ACTIVE_ROUTE_LINE_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )
    }

    private fun buildRouteHeavyLayer(isDark: Boolean): LineLayer {
        val (_, _, heavyColor) = routeTrafficColors(isDark)
        return LineLayer(LYR_ROUTE_HEAVY, SRC_ROUTE_TRAFFIC_HEAVY).withProperties(
            lineColor(heavyColor),
            lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_LINE_WIDTH_Z8, 13 to ACTIVE_ROUTE_LINE_WIDTH_Z13, 17 to ACTIVE_ROUTE_LINE_WIDTH_Z17)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )
    }

    private fun buildRouteSheenLayer(isDark: Boolean): LineLayer =
        LineLayer(LYR_ROUTE_SHEEN, SRC_ROUTE_BASE).withProperties(
            lineColor("#FFFFFF"),
            lineOpacity(if (isDark) 0.10f else 0.14f),
            lineWidth(zoomWidthExpr(1.5f, 8 to 1.2f, 13 to 2.2f, 17 to 3.4f)),
            lineBlur(1.2f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun buildRouteChevronsLayer(): SymbolLayer =
        SymbolLayer(LYR_ROUTE_CHEVRONS, SRC_ROUTE_BASE).withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            symbolSpacing(72f),
            iconImage(IMG_ROUTE_CHEVRON),
            iconSize(zoomWidthExpr(1.5f, 13 to 0.28f, 15 to 0.36f, 17 to 0.44f, 19 to 0.52f)),
            iconOpacity(0.95f),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(false),
            iconIgnorePlacement(true)
        ).apply { minZoom = 13.5f }

    private fun buildTurnArrowShadowLayer(): LineLayer =
        LineLayer(LYR_TURN_ARROW_SHADOW, SRC_TURN_ARROW_LINE).withProperties(
            lineColor("#05241C"),
            lineOpacity(0f),
            lineWidth(zoomWidthExpr(1.5f, 13 to 9.8f, 16 to 14.0f, 18 to 18.2f)),
            lineBlur(0.6f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        ).apply {
            lineOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildTurnArrowLineLayer(): LineLayer =
        LineLayer(LYR_TURN_ARROW_LINE, SRC_TURN_ARROW_LINE).withProperties(
            lineColor("#FFFFFF"),
            lineOpacity(0f),
            lineWidth(zoomWidthExpr(1.5f, 13 to 5.6f, 16 to 8.4f, 18 to 11.2f)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        ).apply {
            lineOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildTurnArrowHeadLayer(): SymbolLayer =
        SymbolLayer(LYR_TURN_ARROW_HEAD, SRC_TURN_ARROW_HEAD).withProperties(
            iconImage(IMG_TURN_ARROW_HEAD),
            iconOpacity(0f),
            iconSize(Expression.coalesce(Expression.get("scale"), Expression.literal(TURN_ARROW_SCALE_MIN))),
            iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(true),
            iconIgnorePlacement(true)
        ).apply {
            iconOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildNextTurnArrowShadowLayer(): LineLayer =
        LineLayer(LYR_NEXT_TURN_ARROW_SHADOW, SRC_NEXT_TURN_ARROW_LINE).withProperties(
            lineColor("#05241C"),
            lineOpacity(0f),
            lineWidth(zoomWidthExpr(1.5f, 13 to 7.6f, 16 to 11.0f, 18 to 14.0f)),
            lineBlur(0.5f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        ).apply {
            lineOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildNextTurnArrowLineLayer(): LineLayer =
        LineLayer(LYR_NEXT_TURN_ARROW_LINE, SRC_NEXT_TURN_ARROW_LINE).withProperties(
            lineColor("#F8E3A3"),
            lineOpacity(0f),
            lineWidth(zoomWidthExpr(1.5f, 13 to 4.2f, 16 to 6.4f, 18 to 8.4f)),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        ).apply {
            lineOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildNextTurnArrowHeadLayer(): SymbolLayer =
        SymbolLayer(LYR_NEXT_TURN_ARROW_HEAD, SRC_NEXT_TURN_ARROW_HEAD).withProperties(
            iconImage(IMG_TURN_ARROW_HEAD),
            iconOpacity(0f),
            iconSize(Expression.coalesce(Expression.get("scale"), Expression.literal(0.32))),
            iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(true),
            iconIgnorePlacement(true)
        ).apply {
            iconOpacityTransition = TransitionOptions(TURN_ARROW_OPACITY_TRANSITION_MS, 0)
        }

    private fun buildFreshActiveRouteCoreLayers(isDark: Boolean): List<Layer> = listOf(
        buildRouteCasingLayer(isDark),
        buildRouteClearLayer(isDark),
        buildRouteModLayer(isDark),
        buildRouteSlowLayer(isDark),
        buildRouteHeavyLayer(isDark),
        buildRouteSheenLayer(isDark),
        buildRouteChevronsLayer(),
        buildNextTurnArrowShadowLayer(),
        buildNextTurnArrowLineLayer(),
        buildNextTurnArrowHeadLayer(),
        buildTurnArrowShadowLayer(),
        buildTurnArrowLineLayer(),
        buildTurnArrowHeadLayer()
    )

    /**
     * Guarantees active route traffic-overlay layers ([LYR_ROUTE_MOD], [LYR_ROUTE_SLOW],
     * [LYR_ROUTE_HEAVY]) are ALWAYS ordered strictly ABOVE [LYR_ROUTE_CLEAR] (emerald active
     * route line) and strictly BELOW the turn arrow & navigation puck — on both Phone and
     * Android Auto, after every style load/switch.
     */
    fun ensureRouteTrafficLayersOrdered(style: Style) {
        runOnMainIfLoaded(style) {
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_BASE, GeoJsonOptions().withLineMetrics(true)))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_MOD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_SLOW))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_HEAVY))

            val layerIds = runCatching { style.layers.map { it.id } }.getOrDefault(emptyList())
            val plan = resolveRouteTrafficLayerPlacement(layerIds)
            if (plan.alreadyOptimal) return@runOnMainIfLoaded

            val st = stateFor(style)
            val isDark = st.lastRouteThemeIsDark ?: true
            runCatching {
                if (plan.activeRouteNeedsReorder || style.getLayer(LYR_ROUTE_CLEAR) == null) {
                    val anchor = plan.belowLayerId
                        ?: listOf(LYR_INCIDENTS, LYR_REPORTS, LYR_CAMERAS, LYR_USER_HALO, LYR_USER_CHEVRON)
                            .firstOrNull { style.getLayer(it) != null }
                    for (id in ACTIVE_ROUTE_CORE_LAYER_IDS) {
                        if (style.getLayer(id) != null) style.removeLayer(id)
                    }
                    for (layer in buildFreshActiveRouteCoreLayers(isDark)) {
                        if (anchor != null && style.getLayer(anchor) != null) {
                            style.addLayerBelow(layer, anchor)
                        } else {
                            style.addLayer(layer)
                        }
                    }
                    return@runCatching
                }

                for (id in ROUTE_TRAFFIC_LAYER_IDS) {
                    if (style.getLayer(id) != null) style.removeLayer(id)
                }
                val freshTrafficLayers: List<Layer> = listOf(
                    buildRouteModLayer(isDark),
                    buildRouteSlowLayer(isDark),
                    buildRouteHeavyLayer(isDark)
                )
                val below = plan.belowLayerId?.takeIf { style.getLayer(it) != null }
                if (below != null) {
                    for (layer in freshTrafficLayers) {
                        style.addLayerBelow(layer, below)
                    }
                } else {
                    var prevId = LYR_ROUTE_CLEAR
                    for (layer in freshTrafficLayers) {
                        if (style.getLayer(prevId) != null) {
                            style.addLayerAbove(layer, prevId)
                        } else {
                            style.addLayer(layer)
                        }
                        prevId = layer.id
                    }
                }
            }
        }
    }

    /**
     * Guarantees all Sahl alternative-route layers ([LYR_ALT_ROUTES_CASING], [LYR_ALT_ROUTES],
     * [LYR_ALT_FORK_DOT], [LYR_ALT_ETA_PILLS]) sit strictly ABOVE all TomTom Vector & OpenFreeMap
     * road, building (2D/3D), and traffic layers, and immediately below [LYR_ROUTE_CASING].
     * Safe to invoke after every style load or theme switch.
     */
    fun ensureAltRouteLayersOrdered(style: Style) {
        runOnMainIfLoaded(style) {
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ROUTES))
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_FORK_DOTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ETA_PILLS))

            val descriptors = runCatching {
                style.layers.map { StyleLayerDescriptor(id = it.id, isSymbol = it is SymbolLayer) }
            }.getOrDefault(emptyList())
            val plan = resolveAltRouteLayerPlacement(descriptors)
            if (plan.alreadyOptimal) {
                ensureRouteTrafficLayersOrdered(style)
                return@runOnMainIfLoaded
            }

            val st = stateFor(style)
            val isDark = st.lastRouteThemeIsDark ?: true
            runCatching {
                // If active route core itself was buried under TomTom traffic/buildings, rebuild & lift it above them first.
                if (plan.activeRouteNeedsRelift) {
                    val liftAnchor = plan.belowLayerId
                        ?: listOf(LYR_INCIDENTS, LYR_REPORTS, LYR_CAMERAS, LYR_USER_HALO, LYR_USER_CHEVRON)
                            .firstOrNull { style.getLayer(it) != null }
                    for (id in ACTIVE_ROUTE_CORE_LAYER_IDS) {
                        if (style.getLayer(id) != null) {
                            style.removeLayer(id)
                        }
                    }
                    for (layer in buildFreshActiveRouteCoreLayers(isDark)) {
                        if (liftAnchor != null && style.getLayer(liftAnchor) != null) {
                            style.addLayerBelow(layer, liftAnchor)
                        } else {
                            style.addLayer(layer)
                        }
                    }
                }

                for (id in ALT_ROUTE_LAYER_IDS) {
                    if (style.getLayer(id) != null) {
                        style.removeLayer(id)
                    }
                }
                val freshAltLayers: List<Layer> = listOf(
                    buildAltCasingLayer(isDark),
                    buildAltLineLayer(isDark),
                    buildAltForkDotLayer()
                )
                val below = if (style.getLayer(LYR_ROUTE_CASING) != null) {
                    LYR_ROUTE_CASING
                } else {
                    plan.belowLayerId
                }
                for (layer in freshAltLayers) {
                    if (below != null && style.getLayer(below) != null) {
                        style.addLayerBelow(layer, below)
                    } else {
                        style.addLayer(layer)
                    }
                }
                // Keep LYR_ALT_ETA_PILLS ABOVE ACTIVE_ROUTE_CORE_LAYER_IDS (and below LYR_CAMERAS / PUCK_LAYER_IDS)
                if (style.getLayer(LYR_ALT_ETA_PILLS) != null) {
                    style.removeLayer(LYR_ALT_ETA_PILLS)
                }
                val pillAnchor = (listOf(LYR_CAMERAS) + PUCK_LAYER_IDS)
                    .firstOrNull { style.getLayer(it) != null }
                if (pillAnchor != null) {
                    style.addLayerBelow(buildAltEtaPillsLayer(), pillAnchor)
                } else {
                    style.addLayer(buildAltEtaPillsLayer())
                }
            }
            ensureRouteTrafficLayersOrdered(style)
        }
    }

    /**
     * Live MapLibre layer paint override pass for BOTH TomTom Driving Vector and OpenFreeMap
     * styles on BOTH Phone and Android Auto:
     * - Day Mode (`Qatar Desert`): warm low-glare desert sand (`#E9DFCB` / `#E4D7BE`), botanical
     *   sage parks/greenery (`#C3DEC0` / `#B5D6B2`), Arabian Gulf coastal blue (`#A4D2E8`), and
     *   warm sandstone buildings (`#DDD3C0`).
     * - Night Mode (`Deep Night` / `Balanced` / `High-Contrast`): applies the user's selected
     *   [com.sahl.maps.data.MapsPrefs.DarkMapContrast] preset live to background, land, parks,
     *   water, buildings, road hierarchy, and labels without restarting the app or reloading tiles.
     * - Optionally adds subtle 3D building extrusions on TomTom Vector styles.
     */
    /**
     * Toggles the TomTom raster traffic flow layer visibility in-place without reloading the style.
     * Returns `true` if `tomtom-traffic-layer` was found and updated, `false` otherwise.
     */
    fun setTrafficLayerVisible(style: Style, visible: Boolean): Boolean {
        if (!style.isFullyLoaded) return false
        val trafficLayer = style.getLayer("tomtom-traffic-layer") ?: return false
        return runCatching {
            trafficLayer.setProperties(
                visibility(if (visible) Property.VISIBLE else Property.NONE)
            )
            true
        }.getOrDefault(false)
    }

    fun applyLiveMapPalette(
        style: Style,
        isDark: Boolean,
        darkContrast: com.sahl.maps.data.MapsPrefs.DarkMapContrast = com.sahl.maps.data.MapsPrefs.DarkMapContrast.BALANCED,
        isCarSurface: Boolean = false,
        addTomTom3dBuildings: Boolean = false,
        labelLanguage: com.sahl.maps.data.MapsPrefs.LabelLanguage = com.sahl.maps.data.MapsPrefs.LabelLanguage.AUTO
    ) {
        if (!style.isFullyLoaded) return
        runOnMainIfLoaded(style) {
            com.sahl.maps.ui.map.MapRoutePaletteStyler.applyLiveMapPaletteNow(
                style = style,
                isDark = isDark,
                darkContrast = darkContrast,
                isCarSurface = isCarSurface,
                addTomTom3dBuildings = addTomTom3dBuildings,
                labelLanguage = labelLanguage,
                extrusionAnchorCandidates = listOf(
                    LYR_ROUTE_TRAVERSED,
                    LYR_ROUTE_SHADOW,
                    LYR_ALT_ROUTES_CASING,
                    LYR_ROUTE_CASING
                ),
                resolveFallbackAnchor = { resolveRouteLabelAnchor(it) },
                onAfterPalette = { s ->
                    if (s.getLayer(LYR_ROUTE_CASING) != null || s.getLayer(LYR_ALT_ROUTES) != null) {
                        ensureAltRouteLayersOrdered(s)
                        ensureRouteTrafficLayersOrdered(s)
                    }
                    if (s.getLayer(LYR_CAMERAS) != null) {
                        ensureCameraLayerOnTop(s)
                    }
                }
            )
        }
    }

    /**
     * Safe, defensive runtime style polish pass for TomTom Vector styles after `onStyleLoaded`.
     */
    fun polishTomTomVectorStyle(
        style: Style,
        isDark: Boolean,
        isCarSurface: Boolean = false,
        darkContrast: com.sahl.maps.data.MapsPrefs.DarkMapContrast = com.sahl.maps.data.MapsPrefs.DarkMapContrast.BALANCED,
        labelLanguage: com.sahl.maps.data.MapsPrefs.LabelLanguage = com.sahl.maps.data.MapsPrefs.LabelLanguage.AUTO
    ) {
        applyLiveMapPalette(
            style = style,
            isDark = isDark,
            darkContrast = darkContrast,
            isCarSurface = isCarSurface,
            addTomTom3dBuildings = true,
            labelLanguage = labelLanguage
        )
    }

    fun ensureLayers(style: Style) {
        runOnMainIfLoaded(style) {
            if (style.getSource(SRC_ROUTE_BASE) != null && style.getLayer(LYR_USER_CHEVRON) != null) {
                ensureAltRouteLayersOrdered(style)
                ensureRouteTrafficLayersOrdered(style)
                ensureCameraLayerOnTop(style)
                return@runOnMainIfLoaded
            }

            val st = stateFor(style)
            if (useStudioVehiclePuck) {
                addRawImageIfValid(
                    style,
                    IMG_PUCK_CHEVRON,
                    NavAvatarRenderer.renderVehiclePuck(st.vehiclePuckStyle)
                )
            } else {
                addImageIfValid(
                    style,
                    IMG_PUCK_CHEVRON,
                    NavAvatarRenderer.renderPuckBitmap(currentAvatarStyle, currentAvatarColor)
                )
            }
            addImageIfValid(style, IMG_PUCK_SHADOW, puckGroundingShadowBitmap())
            addImageIfValid(style, IMG_HEADING_CONE, renderHeadingConeBitmap())
            addImageIfValid(style, IMG_INC_ACCIDENT, incidentBadgeBitmap(IMG_INC_ACCIDENT, "#EF4444", "!"))
            addImageIfValid(style, IMG_INC_ROADWORK, incidentBadgeBitmap(IMG_INC_ROADWORK, "#F59E0B", "▲"))
            addImageIfValid(style, IMG_INC_CLOSURE, incidentBadgeBitmap(IMG_INC_CLOSURE, "#DC2626", "×"))
            addImageIfValid(style, IMG_INC_JAM, incidentBadgeBitmap(IMG_INC_JAM, "#D97706", "="))
            addImageIfValid(style, IMG_REP_ACCIDENT, incidentBadgeBitmap(IMG_REP_ACCIDENT, "#DC2626", "!"))
            addImageIfValid(style, IMG_REP_JAM, incidentBadgeBitmap(IMG_REP_JAM, "#F59E0B", "≡"))
            addImageIfValid(style, IMG_REP_POLICE, incidentBadgeBitmap(IMG_REP_POLICE, "#2563EB", "P"))
            addImageIfValid(style, IMG_REP_CAMERA, cameraBadgeBitmap(IMG_CAM_SPEED, CameraType.SPEED))
            addImageIfValid(style, IMG_REP_HAZARD, incidentBadgeBitmap(IMG_REP_HAZARD, "#EA580C", "▲"))
            addImageIfValid(style, IMG_REP_ROADWORK, incidentBadgeBitmap(IMG_REP_ROADWORK, "#D97706", "⚒"))
            ensureCameraIconRegistered(style, st, IMG_CAM_SPEED, CameraType.SPEED)
            ensureCameraIconRegistered(style, st, IMG_CAM_REDLIGHT, CameraType.RED_LIGHT)
            ensureCameraIconRegistered(style, st, IMG_CAM_AVERAGE, CameraType.AVERAGE_SPEED)
            ensureCameraIconRegistered(style, st, IMG_CAM_SEATBELT, CameraType.SEATBELT_PHONE)
            ensureCameraIconRegistered(style, st, IMG_CAM_SURV, CameraType.SURVEILLANCE)
            addImageIfValid(style, IMG_PIN_HOME, incidentBadgeBitmap(IMG_PIN_HOME, "#0E6B53", "H"))
            addImageIfValid(style, IMG_PIN_WORK, incidentBadgeBitmap(IMG_PIN_WORK, "#1D4ED8", "W"))
            addImageIfValid(style, IMG_PIN_CAR, incidentBadgeBitmap(IMG_PIN_CAR, "#D4A359", "P"))
            addImageIfValid(style, IMG_PIN_FAVORITE, createFavoritePinBitmap())
            addImageIfValid(style, IMG_ROUTE_CHEVRON, routeChevronBitmap())
            addImageIfValid(style, IMG_TURN_ARROW_HEAD, turnArrowHeadBitmap())
            addImageIfValid(style, IMG_FORK_DOT_GOLD_DARK, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER, isDark = true))
            addImageIfValid(style, IMG_FORK_DOT_GOLD_DAY, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER, isDark = false))
            addImageIfValid(style, IMG_FORK_DOT_FASTER_DARK, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.FASTER, isDark = true))
            addImageIfValid(style, IMG_FORK_DOT_FASTER_DAY, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.FASTER, isDark = false))
            addImageIfValid(style, IMG_FORK_DOT_SAME_DARK, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA, isDark = true))
            addImageIfValid(style, IMG_FORK_DOT_SAME_DAY, forkDotBitmap(deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA, isDark = false))
            addImageIfValid(style, IMG_TRAFFIC_SIGNAL, createTrafficSignalBitmap())
            addImageIfValid(style, IMG_SPEED_BUMP, createSpeedBumpBitmap())
            addImageIfValid(style, IMG_DEST_PIN_3D, createDestinationPinBitmap())

            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ROUTES))
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_FORK_DOTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAVERSED))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_BASE, GeoJsonOptions().withLineMetrics(true)))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_MOD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_SLOW))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_HEAVY))
            addSourceIfMissing(style, GeoJsonSource(SRC_TURN_ARROW_LINE))
            addSourceIfMissing(style, GeoJsonSource(SRC_TURN_ARROW_HEAD))
            addSourceIfMissing(style, GeoJsonSource(SRC_NEXT_TURN_ARROW_LINE))
            addSourceIfMissing(style, GeoJsonSource(SRC_NEXT_TURN_ARROW_HEAD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ETA_PILLS))
            addSourceIfMissing(style, GeoJsonSource(SRC_INCIDENTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_REPORTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_TRAFFIC_SIGNALS))
            addSourceIfMissing(style, GeoJsonSource(SRC_SPEED_BUMPS))
            addSourceIfMissing(style, GeoJsonSource(SRC_CAMERAS))
            addSourceIfMissing(style, GeoJsonSource(SRC_SAVED_PINS))
            addSourceIfMissing(style, GeoJsonSource(SRC_WAYPOINTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_DEST_CONNECTOR))
            addSourceIfMissing(style, GeoJsonSource(SRC_DEST))
            addSourceIfMissing(style, GeoJsonSource(SRC_DROPPED_PIN))
            addSourceIfMissing(style, GeoJsonSource(SRC_USER))

            // Anchor route stack strictly ABOVE all TomTom Vector & OpenFreeMap road/building/traffic layers.
            val labelAnchor = resolveRouteLabelAnchor(style)
            fun addRouteLayer(layer: Layer) {
                if (labelAnchor != null && style.getLayer(labelAnchor) != null) {
                    addLayerBelowIfMissing(style, layer, labelAnchor)
                } else {
                    addLayerIfMissing(style, layer)
                }
            }

            // Already-traversed portion whisper-faint behind the user
            addRouteLayer(
                LineLayer(LYR_ROUTE_TRAVERSED, SRC_ROUTE_TRAVERSED).withProperties(
                    lineColor("#1A3A32"),
                    lineOpacity(0.10f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4f, 13 to 7.5f, 17 to 11f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )

            // Active route ambient shadow & emerald glow beneath the alt-route and active-casing stack
            addRouteLayer(
                LineLayer(LYR_ROUTE_SHADOW, SRC_ROUTE_BASE).withProperties(
                    lineColor("#02120E"),
                    lineOpacity(0.68f),
                    lineWidth(zoomWidthExpr(1.5f, 8 to ACTIVE_ROUTE_SHADOW_WIDTH_Z8, 13 to ACTIVE_ROUTE_SHADOW_WIDTH_Z13, 17 to ACTIVE_ROUTE_SHADOW_WIDTH_Z17)),
                    lineBlur(5.2f),
                    lineTranslate(arrayOf(0f, 2.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addRouteLayer(
                LineLayer(LYR_ROUTE_GLOW, SRC_ROUTE_BASE).withProperties(
                    lineColor("#10B981"),
                    lineOpacity(if (st.lastRouteThemeIsDark ?: true) 0.18f else 0f),
                    lineWidth(zoomWidthExpr(1.5f, 8 to 11.2f, 13 to 19.8f, 17 to 29.0f)),
                    lineBlur(8.0f),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )

            // Sahl Signature Alternative Route: Gold Dashed Track + Glowing Fork Dot
            // Ordered strictly ABOVE all road/building/traffic layers and IMMEDIATELY below LYR_ROUTE_CASING
            val initialDark = st.lastRouteThemeIsDark ?: true
            addRouteLayer(buildAltCasingLayer(initialDark))
            addRouteLayer(buildAltLineLayer(initialDark))
            addRouteLayer(buildAltForkDotLayer())

            // High-contrast Active Route ribbon: wide dark casing (#071A15) -> vivid emerald core -> traffic bands strictly above
            for (layer in buildFreshActiveRouteCoreLayers(initialDark)) {
                addRouteLayer(layer)
            }

            // Alt ETA Pills sit ABOVE ACTIVE_ROUTE_CORE_LAYER_IDS (and below LYR_CAMERAS / PUCK_LAYER_IDS)
            addRouteLayer(buildAltEtaPillsLayer())

            // Short dotted gold last-meter connector when destination pin sits > 6m off the driving road
            addRouteLayer(
                LineLayer(LYR_DEST_CONNECTOR, SRC_DEST_CONNECTOR).withProperties(
                    lineColor("#E5BC54"),
                    lineOpacity(0.92f),
                    lineWidth(zoomWidthExpr(1.2f, 12 to 3.0f, 15 to 4.2f, 18 to 5.4f)),
                    lineDasharray(arrayOf(0.8f, 1.8f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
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

            // Home, Work, Parked Car & Favorite map pins
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_SAVED_PINS, SRC_SAVED_PINS).withProperties(
                    iconImage(Expression.get("icon")),
                    iconSize(zoomWidthExpr(1.2f, 10 to 0.48f, 14 to 0.64f, 17 to 0.76f)),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )

            // Numbered intermediate route waypoint pins (1..9)
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_WAYPOINT_PIN, SRC_WAYPOINTS).withProperties(
                    iconImage(Expression.get("icon")),
                    iconSize(zoomWidthExpr(1.2f, 10 to 0.52f, 14 to 0.70f, 17 to 0.84f)),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )


            // Temporary Sahl Gold dropped/POI pin
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DROPPED_RING, SRC_DROPPED_PIN).withProperties(
                    circleRadius(9.5f),
                    circleColor("#E5BC54"),
                    circleStrokeColor("#091E18"),
                    circleStrokeWidth(2.5f)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DROPPED_DOT, SRC_DROPPED_PIN).withProperties(
                    circleRadius(3.2f),
                    circleColor("#091E18")
                )
            )

            // Signalized intersections along the active route — zoom-gated (>= 15.2) so zoomed-out views stay clean.
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_TRAFFIC_SIGNALS, SRC_TRAFFIC_SIGNALS).apply {
                    minZoom = TRAFFIC_SIGNAL_MIN_ZOOM
                }.withProperties(
                    iconImage(IMG_TRAFFIC_SIGNAL),
                    iconSize(
                        Expression.interpolate(
                            Expression.linear(),
                            Expression.zoom(),
                            Expression.stop(15.2f, 0.56f),
                            Expression.stop(16.8f, 0.70f),
                            Expression.stop(18.5f, 0.84f)
                        )
                    ),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconAllowOverlap(false),
                    iconIgnorePlacement(false),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT)
                )
            )

            // Speed bumps (OSM traffic_calming + user-saved personal bumps) — visible at nav zoom >= 15.0.
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_SPEED_BUMPS, SRC_SPEED_BUMPS).apply {
                    minZoom = SPEED_BUMP_MIN_ZOOM
                }.withProperties(
                    iconImage(IMG_SPEED_BUMP),
                    iconSize(
                        Expression.interpolate(
                            Expression.linear(),
                            Expression.zoom(),
                            Expression.stop(15.0f, 0.56f),
                            Expression.stop(16.8f, 0.72f),
                            Expression.stop(18.5f, 0.86f)
                        )
                    ),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(false),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT)
                )
            )

            // Offline/bundled & personal enforcement cameras — above all base map/traffic/label/pin layers
            addLayerIfMissing(style, buildCameraSymbolLayer(st.camerasVisible))

            // Premium upright 3D destination pin + MAP-aligned ground shadow & gold anchor ring:
            // placed strictly ABOVE all basemap POI/label/signal/camera layers and immediately BELOW the user puck.
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_GLOW, SRC_DEST).withProperties(
                    circleRadius(11.5f),
                    circleColor("#040D0A"),
                    circleOpacity(0.55f),
                    circleBlur(0.65f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_RING, SRC_DEST).withProperties(
                    circleRadius(7.2f),
                    circleColor("#091E18"),
                    circleOpacity(0.78f),
                    circleStrokeColor("#E5BC54"),
                    circleStrokeWidth(2.4f),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP)
                )
            )
            addLayerIfMissing(style, buildDestinationPinLayer())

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
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
                    visibility(if (useStudioVehiclePuck) Property.NONE else Property.VISIBLE)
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
                    iconIgnorePlacement(true),
                    visibility(
                        if (!useStudioVehiclePuck && (currentAvatarStyle == NavAvatarStyle.CLASSIC_RING ||
                            currentAvatarStyle == NavAvatarStyle.SHARP_GOLD_ARROW)
                        ) Property.VISIBLE else Property.NONE
                    )
                )
            )
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_USER_SHADOW, SRC_USER).withProperties(
                    iconImage(Expression.coalesce(Expression.get("shadowIcon"), Expression.literal(IMG_PUCK_SHADOW))),
                    iconSize(
                        vehicleTurntableZoomScaleExpr(
                            isCarSurface = st.puckIsCarSurface,
                            userScale = st.puckSizeScale,
                            extraMultiplier = VEHICLE_SHADOW_SIZE_MULTIPLIER
                        )
                    ),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 2f)),
                    iconOpacity(0.92f),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    visibility(
                        if (useStudioVehiclePuck && st.vehiclePuckStyle.hasTurntable3D) {
                            Property.VISIBLE
                        } else {
                            Property.NONE
                        }
                    )
                )
            )
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_USER_CHEVRON, SRC_USER).withProperties(
                    iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_PUCK_CHEVRON))),
                    iconSize(
                        if (useStudioVehiclePuck) {
                            if (st.vehiclePuckStyle.hasTurntable3D) {
                                vehicleTurntableZoomScaleExpr(st.puckIsCarSurface, st.puckSizeScale)
                            } else {
                                Expression.literal(
                                    studioPuckIconSize(st.puckIsCarSurface, st.puckIsNavigating, st.puckSizeScale)
                                )
                            }
                        } else {
                            puckZoomScaleExpr()
                        }
                    ),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 0f)),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(
                        if (useStudioVehiclePuck) studioPuckPitchAlignment(st.vehiclePuckStyle)
                        else Property.ICON_PITCH_ALIGNMENT_MAP
                    ),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
            )
        }
    }

    private fun renderHeadingConeBitmap(): Bitmap {
        badgeCache[IMG_HEADING_CONE]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.renderHeadingConeBitmap()
        badgeCache[IMG_HEADING_CONE] = bmp
        return bmp
    }

    fun updateIncidents(style: Style, incidents: List<com.sahl.maps.data.TrafficIncident>) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val st = stateFor(style)
            val sig = incidents.hashCode()
            if (sig == st.lastIncidentsSig) return@runOnMainIfLoaded
            st.lastIncidentsSig = sig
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
            val st = stateFor(style)
            val sig = reports.hashCode()
            if (sig == st.lastReportsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastReportsSig = sig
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

    internal const val CAMERA_DECLUTTER_SPACING_METERS = 45.0

    internal fun cameraDisplayPriority(cam: CameraPin): Int = when {
        cam.type == CameraType.SPEED && cam.speedLimitKmh != null && cam.speedLimitKmh > 0 -> 0
        cam.type == CameraType.SPEED -> 1
        cam.type == CameraType.AVERAGE_SPEED -> 2
        cam.type == CameraType.RED_LIGHT -> 3
        cam.type == CameraType.SEATBELT_PHONE -> 4
        else -> 5
    }

    /**
     * Pure spatial de-cluttering for map display ONLY (never modifies CameraStore or alerts).
     * Collapses dense intersection clusters within [minSpacingMeters] down to a single
     * highest-priority camera with deterministic tie-breaking by id.
     */
    internal fun declutterCamerasForDisplay(
        cameras: List<CameraPin>,
        minSpacingMeters: Double = CAMERA_DECLUTTER_SPACING_METERS
    ): List<CameraPin> {
        if (cameras.size <= 1 || !minSpacingMeters.isFinite() || minSpacingMeters <= 0.0) {
            return cameras.filter { it.lat.isFinite() && it.lon.isFinite() }
        }
        val sorted = cameras
            .filter { it.lat.isFinite() && it.lon.isFinite() }
            .sortedWith(compareBy<CameraPin>({ cameraDisplayPriority(it) }, { it.id }))
        val kept = ArrayList<CameraPin>(sorted.size)
        for (cam in sorted) {
            val pt = cam.point
            val tooClose = kept.any { GeoMath.distanceMeters(pt, it.point) <= minSpacingMeters }
            if (!tooClose) kept.add(cam)
        }
        return kept
    }

    data class PreparedCameras(
        val signature: Long,
        val features: FeatureCollection,
        val iconSpecs: List<Triple<String, CameraType, Int?>>
    )

    fun prepareCamerasForDisplay(cameras: List<CameraPin>): PreparedCameras {
        var rolling = cameras.size.toLong() * 0x9E3779B97F4A7C15UL.toLong()
        for (c in cameras) {
            rolling = rolling * 31L + c.id.hashCode() * 17L + c.type.ordinal * 7L + c.label.hashCode()
        }
        val displayCameras = declutterCamerasForDisplay(cameras)
        val features = ArrayList<Feature>(displayCameras.size)
        val distinctIcons = LinkedHashMap<String, Triple<String, CameraType, Int?>>()
        for (cam in displayCameras) {
            if (!cam.lat.isFinite() || !cam.lon.isFinite()) continue
            val speedKmh = if (cam.type == CameraType.SPEED || cam.type == CameraType.AVERAGE_SPEED) {
                CameraIconRenderer.extractSpeedLimitKmh(cam.label, cam.lat, cam.lon)
                    ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(cam.speedLimitKmh, cam.lat, cam.lon)
            } else {
                null
            }
            val icon = CameraIconRenderer.iconIdFor(cam.type, speedKmh)
            distinctIcons.putIfAbsent(icon, Triple(icon, cam.type, speedKmh))
            features.add(
                Feature.fromGeometry(Point.fromLngLat(cam.lon, cam.lat)).apply {
                    addStringProperty("icon", icon)
                    addStringProperty("id", cam.id)
                }
            )
        }
        return PreparedCameras(
            signature = rolling,
            features = FeatureCollection.fromFeatures(features),
            iconSpecs = distinctIcons.values.toList()
        )
    }

    fun updateCamerasPrepared(style: Style, prepared: PreparedCameras) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            if (prepared.signature == st.lastCamerasSig) return@runOnMainIfLoaded
            ensureLayers(style)
            ensureCameraLayerOnTop(style)
            st.lastCamerasSig = prepared.signature
            val src = style.getSourceAs<GeoJsonSource>(SRC_CAMERAS) ?: return@runOnMainIfLoaded
            for ((iconId, type, speedKmh) in prepared.iconSpecs) {
                ensureCameraIconRegistered(style, st, iconId, type, speedKmh)
            }
            src.setGeoJson(prepared.features)
        }
    }

    fun updateCameras(style: Style, cameras: List<CameraPin>) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            var rolling = cameras.size.toLong() * 0x9E3779B97F4A7C15UL.toLong()
            for (c in cameras) {
                rolling = rolling * 31L + c.id.hashCode() * 17L + c.type.ordinal * 7L + c.label.hashCode()
            }
            if (rolling == st.lastCamerasSig) return@runOnMainIfLoaded
            ensureLayers(style)
            ensureCameraLayerOnTop(style)
            st.lastCamerasSig = rolling
            val src = style.getSourceAs<GeoJsonSource>(SRC_CAMERAS) ?: return@runOnMainIfLoaded
            val displayCameras = declutterCamerasForDisplay(cameras)
            val features = ArrayList<Feature>(displayCameras.size)
            for (cam in displayCameras) {
                if (!cam.lat.isFinite() || !cam.lon.isFinite()) continue
                val speedKmh = if (cam.type == CameraType.SPEED || cam.type == CameraType.AVERAGE_SPEED) {
                    CameraIconRenderer.extractSpeedLimitKmh(cam.label, cam.lat, cam.lon)
                        ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(cam.speedLimitKmh, cam.lat, cam.lon)
                } else {
                    null
                }
                val icon = CameraIconRenderer.iconIdFor(cam.type, speedKmh)
                ensureCameraIconRegistered(style, st, icon, cam.type, speedKmh)
                features.add(
                    Feature.fromGeometry(Point.fromLngLat(cam.lon, cam.lat)).apply {
                        addStringProperty("icon", icon)
                        addStringProperty("id", cam.id)
                    }
                )
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    /**
     * Crisp compact vector traffic-light icon (red/amber/green vertical LEDs inside a subtle
     * dark emerald rounded badge with warm-gold rim, zero emoji) for Phone & Android Auto.
     */
    internal fun createTrafficSignalBitmap(): Bitmap {
        badgeCache[IMG_TRAFFIC_SIGNAL]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.createTrafficSignalBitmap()
        badgeCache[IMG_TRAFFIC_SIGNAL] = bmp
        return bmp
    }

    /**
     * Upright 3D destination pin SymbolLayer: viewport-pitched, bottom-anchored, overlap-allowed,
     * placed strictly above all basemap POI/label layers and immediately below the user puck.
     */
    internal fun buildDestinationPinLayer(): SymbolLayer {
        return SymbolLayer(LYR_DEST_PIN, SRC_DEST).withProperties(
            iconImage(IMG_DEST_PIN_3D),
            iconSize(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(10f, 0.56f),
                    Expression.stop(14f, 0.76f),
                    Expression.stop(17f, 0.92f),
                    Expression.stop(19f, 1.0f)
                )
            ),
            iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            iconOffset(arrayOf(0f, -2f)),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            iconAllowOverlap(DEST_PIN_ICON_ALLOW_OVERLAP),
            iconIgnorePlacement(DEST_PIN_ICON_IGNORE_PLACEMENT)
        )
    }

    /**
     * High-DPI upright 3D Sahl Gold teardrop destination pin with dark emerald outline (#071A14),
     * subtle 3D specular highlight, and a crisp checkered-flag emblem (zero emoji).
     */
    internal fun createDestinationPinBitmap(): Bitmap {
        badgeCache[IMG_DEST_PIN_3D]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.createDestinationPinBitmap()
        badgeCache[IMG_DEST_PIN_3D] = bmp
        return bmp
    }

    /**
     * Returns a 2-point last-meter connector from the end of the driving route polyline to the
     * destination pin whenever the destination lies > 6m off the driving road; empty otherwise.
     */
    internal fun buildDestinationConnectorPoints(
        routePoints: List<GeoPoint>,
        destination: GeoPoint?
    ): List<GeoPoint> {
        if (destination == null || routePoints.isEmpty()) return emptyList()
        val roadEnd = routePoints.last()
        val distM = GeoMath.distanceMeters(roadEnd, destination)
        if (!distM.isFinite() || distM <= DEST_CONNECTOR_MIN_DISTANCE_M) return emptyList()
        return listOf(roadEnd, destination)
    }

    fun updateTrafficSignals(style: Style, signals: List<GeoPoint>) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            var rolling = signals.size.toLong() * 0x9E3779B97F4A7C15UL.toLong()
            for (pt in signals) {
                rolling = rolling * 31L + (pt.lat * 1e5).toLong() * 17L + (pt.lon * 1e5).toLong()
            }
            if (rolling == st.lastTrafficSignalsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastTrafficSignalsSig = rolling
            val src = style.getSourceAs<GeoJsonSource>(SRC_TRAFFIC_SIGNALS) ?: return@runOnMainIfLoaded
            val features = ArrayList<Feature>(signals.size)
            for (pt in signals) {
                if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
                features.add(Feature.fromGeometry(Point.fromLngLat(pt.lon, pt.lat)))
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    /**
     * Crisp custom vector speed-bump icon (dark charcoal rounded badge with warm amber `#FFA726`
     * rim and curved road-hump silhouette over a flat road line, zero emoji) for Phone & Android Auto.
     */
    internal fun createSpeedBumpBitmap(): Bitmap {
        badgeCache[IMG_SPEED_BUMP]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.createSpeedBumpBitmap()
        badgeCache[IMG_SPEED_BUMP] = bmp
        return bmp
    }

    fun updateSpeedBumps(style: Style, bumps: List<GeoPoint>) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            var rolling = bumps.size.toLong() * 0x9E3779B97F4A7C15UL.toLong()
            for (pt in bumps) {
                rolling = rolling * 31L + (pt.lat * 1e5).toLong() * 17L + (pt.lon * 1e5).toLong()
            }
            if (rolling == st.lastSpeedBumpsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastSpeedBumpsSig = rolling
            val src = style.getSourceAs<GeoJsonSource>(SRC_SPEED_BUMPS) ?: return@runOnMainIfLoaded
            val features = ArrayList<Feature>(bumps.size)
            for (pt in bumps) {
                if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
                features.add(Feature.fromGeometry(Point.fromLngLat(pt.lon, pt.lat)))
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    fun setOverlayVisibility(style: Style, showIncidents: Boolean, showCameras: Boolean) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            st.camerasVisible = showCameras
            val incVis = if (showIncidents) Property.VISIBLE else Property.NONE
            val camVis = if (showCameras) Property.VISIBLE else Property.NONE
            style.getLayer(LYR_INCIDENTS)?.setProperties(visibility(incVis))
            style.getLayer(LYR_CAMERAS)?.setProperties(visibility(camVis))
            if (showCameras) {
                ensureCameraLayerOnTop(style)
            }
        }
    }

    /**
     * Ensures vertex 0 of the remaining active route polyline is always anchored at the exact
     * smoothed/interpolated puck position before the next upcoming route vertex, eliminating
     * flicker or gaps right in front of the navigation arrow nose.
     */
    internal fun anchorRemainingRoutePoints(
        aheadPoints: List<GeoPoint>,
        puckAnchor: GeoPoint?
    ): List<GeoPoint> {
        if (puckAnchor == null || !puckAnchor.lat.isFinite() || !puckAnchor.lon.isFinite()) {
            return aheadPoints
        }
        if (aheadPoints.isEmpty()) return listOf(puckAnchor)
        val first = aheadPoints.first()
        if (GeoMath.distanceMeters(first, puckAnchor) <= 0.3) {
            return buildList(aheadPoints.size) {
                add(puckAnchor)
                for (i in 1 until aheadPoints.size) add(aheadPoints[i])
            }
        }
        return buildList(aheadPoints.size + 1) {
            add(puckAnchor)
            addAll(aheadPoints)
        }
    }

    private fun createFavoritePinBitmap(): Bitmap {
        badgeCache[IMG_PIN_FAVORITE]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.createFavoritePinBitmap()
        badgeCache[IMG_PIN_FAVORITE] = bmp
        return bmp
    }

    private fun createWaypointBadgeBitmap(index: Int): Bitmap {
        val clamped = index.coerceIn(1, 9)
        val key = "$IMG_WAYPOINT_PREFIX$clamped"
        badgeCache[key]?.let { if (!it.isRecycled) return it }
        val bmp = com.sahl.maps.ui.map.MapRouteBitmapFactory.createWaypointBadgeBitmap(clamped)
        badgeCache[key] = bmp
        return bmp
    }

    /**
     * Plots numbered intermediate route waypoint pins (`1`, `2`, `3`...) on both Phone and Android Auto.
     */
    fun updateWaypoints(style: Style, waypoints: List<PlaceResult>) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            val sig = if (waypoints.isEmpty()) 0 else {
                var h = waypoints.size
                for (w in waypoints) {
                    h = h * 31 + w.point.lat.hashCode() * 7 + w.point.lon.hashCode()
                }
                h
            }
            if (sig == st.lastWaypointsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastWaypointsSig = sig
            val src = style.getSourceAs<GeoJsonSource>(SRC_WAYPOINTS) ?: return@runOnMainIfLoaded
            if (waypoints.isEmpty()) {
                src.setGeoJson(emptyFeatureCollection)
                return@runOnMainIfLoaded
            }
            val features = ArrayList<Feature>(waypoints.size)
            waypoints.forEachIndexed { idx, wp ->
                if (!wp.point.lat.isFinite() || !wp.point.lon.isFinite()) return@forEachIndexed
                val num = (idx + 1).coerceIn(1, 9)
                val iconId = "$IMG_WAYPOINT_PREFIX$num"
                if (st.registeredWaypointIcons.add(iconId)) {
                    addImageIfValid(style, iconId, createWaypointBadgeBitmap(num))
                }
                features.add(
                    Feature.fromGeometry(Point.fromLngLat(wp.point.lon, wp.point.lat)).apply {
                        addStringProperty("icon", iconId)
                        addNumberProperty("index", idx + 1)
                    }
                )
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    /**
     * Lightweight, leak-free destination approach/arrival pulse ring update for final 300 m or `ARRIVED`.
     * Caller drives [phase01] in `[0f, 1f]` without creating per-frame animators inside MapRouteRenderer.
     */
    fun updateDestinationPulse(style: Style, active: Boolean, phase01: Float) {
        if (!style.isFullyLoaded) return
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            if (!active) {
                if (!st.lastDestPulseActive) return@runOnMainIfLoaded
                st.lastDestPulseActive = false
                st.lastDestPulseBucket = -1
                style.getLayerAs<CircleLayer>(LYR_DEST_GLOW)?.setProperties(
                    circleRadius(11.5f),
                    circleOpacity(0.55f)
                )
                style.getLayerAs<CircleLayer>(LYR_DEST_RING)?.setProperties(
                    circleRadius(7.2f),
                    circleStrokeWidth(2.4f)
                )
                return@runOnMainIfLoaded
            }
            val clamped = if (phase01.isFinite()) phase01.coerceIn(0f, 1f) else 0f
            val bucket = (clamped * 24f).toInt()
            if (st.lastDestPulseActive && bucket == st.lastDestPulseBucket) return@runOnMainIfLoaded
            st.lastDestPulseActive = true
            st.lastDestPulseBucket = bucket
            val wave = kotlin.math.sin(clamped * Math.PI).toFloat()
            style.getLayerAs<CircleLayer>(LYR_DEST_GLOW)?.setProperties(
                circleRadius(11.5f + wave * 12f),
                circleOpacity(0.55f - wave * 0.25f)
            )
            style.getLayerAs<CircleLayer>(LYR_DEST_RING)?.setProperties(
                circleRadius(7.2f + wave * 3.2f),
                circleStrokeWidth(2.4f + wave * 1.1f)
            )
        }
    }

    fun updateSavedPins(
        style: Style,
        home: PlaceResult?,
        work: PlaceResult?,
        parkedCar: ParkedCar?,
        favorites: List<PlaceResult> = emptyList()
    ) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            var sig = listOfNotNull(
                home?.let { "h:${it.point.lat},${it.point.lon}" },
                work?.let { "w:${it.point.lat},${it.point.lon}" },
                parkedCar?.let { "p:${it.point.lat},${it.point.lon}" }
            ).hashCode()
            if (favorites.isNotEmpty()) {
                sig = sig * 31 + favorites.size
                for (fav in favorites) {
                    sig = sig * 31 + fav.point.lat.hashCode() * 7 + fav.point.lon.hashCode()
                }
            }
            if (sig == st.lastSavedPinsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastSavedPinsSig = sig
            val src = style.getSourceAs<GeoJsonSource>(SRC_SAVED_PINS) ?: return@runOnMainIfLoaded
            val features = ArrayList<Feature>(3 + favorites.size)
            home?.let {
                if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                    features.add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                        addStringProperty("icon", IMG_PIN_HOME)
                        addStringProperty("kind", "home")
                    })
                }
            }
            work?.let {
                if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                    features.add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                        addStringProperty("icon", IMG_PIN_WORK)
                        addStringProperty("kind", "work")
                    })
                }
            }
            parkedCar?.let {
                if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                    features.add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                        addStringProperty("icon", IMG_PIN_CAR)
                        addStringProperty("kind", "parked")
                    })
                }
            }
            for (fav in favorites) {
                if (fav.point.lat.isFinite() && fav.point.lon.isFinite()) {
                    features.add(Feature.fromGeometry(Point.fromLngLat(fav.point.lon, fav.point.lat)).apply {
                        addStringProperty("icon", IMG_PIN_FAVORITE)
                        addStringProperty("kind", "favorite")
                    })
                }
            }
            src.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    private fun emitUserLocationFeature(
        style: Style,
        point: GeoPoint,
        bearingDeg: Float,
        accuracyMeters: Float,
        haloPulseScale: Float,
        iconId: String? = null,
        shadowIconId: String? = null
    ) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_USER) ?: run {
            ensureLayers(style)
            style.getSourceAs<GeoJsonSource>(SRC_USER)
        } ?: return
        val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
        val safeAcc = if (accuracyMeters.isFinite()) accuracyMeters else 15f
        val clampedAcc = safeAcc.coerceIn(6f, 45f)
        val pulse = if (haloPulseScale.isFinite()) haloPulseScale.coerceIn(0.85f, 1.15f) else 1f
        val haloRadiusDp = (14f + ((clampedAcc - 6f) / 39f) * 22f) * pulse
        val feature = Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)).apply {
            addNumberProperty("bearing", safeBearing)
            addNumberProperty("haloRadius", haloRadiusDp)
            if (!iconId.isNullOrBlank()) {
                addStringProperty("icon", iconId)
            }
            if (!shadowIconId.isNullOrBlank()) {
                addStringProperty("shadowIcon", shadowIconId)
            }
        }
        src.setGeoJson(feature)
    }

    fun updateUserLocation(
        style: Style,
        point: GeoPoint,
        bearingDeg: Float = 0f,
        accuracyMeters: Float = 15f,
        haloPulseScale: Float = 1f,
        relativeYawDeg: Float = 0f,
        cameraPitch: Double = Double.NaN
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
            st.lastUserPoint = point
            st.lastUserBearingDeg = safeBearing
            st.lastUserAccuracyM = accuracyMeters
            st.lastUserHaloPulse = haloPulseScale

        val activeTurntable = st.activeTurntableStyle
            val nextIconId: String?
            val nextShadowId: String?
            if (activeTurntable != null) {
                val effectivePitch = if (cameraPitch.isFinite()) {
                    cameraPitch
                } else if (st.puckIsNavigating) {
                    52.0
                } else {
                    0.0
                }
                applyVehiclePitchMode(style, st, activeTurntable, effectivePitch)
                val atlasIconId = VehicleTurntableCatalog.resolveAtlasImageId(
                    style = activeTurntable,
                    relativeYawDeg = relativeYawDeg,
                    cameraPitchDeg = effectivePitch
                )
                st.lastVehicleAtlasIconId = atlasIconId
                nextIconId = atlasIconId
                nextShadowId = VehicleTurntableCatalog.shadowAtlasImageId(activeTurntable)
            } else {
                nextIconId = null
                nextShadowId = null
            }

            // Skip redundant JNI GeoJSON uploads when puck position, bearing, accuracy, and icon
            // have not meaningfully changed (major GPU/CPU battery saver).
            val prevPt = st.lastEmittedUserPoint
            val unchanged = prevPt != null &&
                GeoMath.distanceMeters(prevPt, point) < 0.25 &&
                st.lastEmittedUserBearingDeg.isFinite() &&
                kotlin.math.abs(GeoMath.shortestAngleDelta(st.lastEmittedUserBearingDeg, safeBearing)) < 0.35f &&
                st.lastEmittedUserAccuracyM.isFinite() &&
                kotlin.math.abs(st.lastEmittedUserAccuracyM - accuracyMeters) < 2.0f &&
                st.lastEmittedUserHaloPulse.isFinite() &&
                kotlin.math.abs(st.lastEmittedUserHaloPulse - haloPulseScale) < 0.01f &&
                st.lastEmittedUserIconId == nextIconId
            if (unchanged) return@runOnMainIfLoaded

            st.lastEmittedUserPoint = point
            st.lastEmittedUserBearingDeg = safeBearing
            st.lastEmittedUserAccuracyM = accuracyMeters
            st.lastEmittedUserHaloPulse = haloPulseScale
            st.lastEmittedUserIconId = nextIconId

            emitUserLocationFeature(
                style = style,
                point = point,
                bearingDeg = safeBearing,
                accuracyMeters = accuracyMeters,
                haloPulseScale = haloPulseScale,
                iconId = nextIconId,
                shadowIconId = nextShadowId
            )
        }
    }

    /**
     * Lightweight camera-listener hook for manual map rotation, tilt gestures, and 2D Overview
     * transitions while stationary (when [ChoreographerNavLoop] is asleep at 0 FPS).
     * Performs zero work unless a turntable 3D vehicle is active AND the quantized frame or
     * 15° 3D/2D pitch band actually changed.
     */
    fun updateVehicleCameraPerspective(
        style: Style,
        cameraBearingDeg: Float,
        cameraPitchDeg: Double
    ) {
        if (!cameraBearingDeg.isFinite() || !cameraPitchDeg.isFinite()) return
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            val activeTurntable = st.activeTurntableStyle ?: return@runOnMainIfLoaded
            val pt = st.lastUserPoint ?: return@runOnMainIfLoaded
            val relYaw = VehicleTurntableCatalog.computeRelativeYawDeg(cameraBearingDeg, st.lastUserBearingDeg)
            val nextIconId = VehicleTurntableCatalog.resolveAtlasImageId(activeTurntable, relYaw, cameraPitchDeg)
            val nextIs3D = VehicleTurntableCatalog.is3DPerspectivePitch(cameraPitchDeg)
            if (nextIconId == st.lastVehicleAtlasIconId && st.lastVehicle3DMode == nextIs3D) {
                return@runOnMainIfLoaded
            }
            applyVehiclePitchMode(style, st, activeTurntable, cameraPitchDeg)
            st.lastVehicleAtlasIconId = nextIconId
            emitUserLocationFeature(
                style = style,
                point = pt,
                bearingDeg = st.lastUserBearingDeg,
                accuracyMeters = st.lastUserAccuracyM,
                haloPulseScale = st.lastUserHaloPulse,
                iconId = nextIconId,
                shadowIconId = VehicleTurntableCatalog.shadowAtlasImageId(activeTurntable)
            )
        }
    }

    fun updateDroppedPin(style: Style, point: GeoPoint?) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val st = stateFor(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_DROPPED_PIN) ?: return@runOnMainIfLoaded
            if (point == null) {
                st.droppedPinAnimator?.cancel()
                st.droppedPinAnimator = null
                src.setGeoJson(emptyFeatureCollection)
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
            val st = stateFor(style)
            val ringLayer = style.getLayerAs<CircleLayer>(LYR_DROPPED_RING) ?: return@runOnMainIfLoaded
            st.droppedPinAnimator?.cancel()
            st.droppedPinAnimator = ValueAnimator.ofFloat(2f, 9.5f).apply {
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

    internal const val TRIM_MIN_MOVE_M = 2.0
    internal const val TRIM_FAST_MOVE_M = 4.0
    internal const val TRIM_MIN_INTERVAL_MS = 100L
    // Battery-friendly structural GeoJSON re-tessellation throttle: avoids uploading a 3,000-point
    // LineString + 6 GPU gradient textures 10x/sec at highway speed while keeping vertex 0 cleanly
    // tucked beneath the vehicle puck.
    internal const val GEOJSON_TRIM_MIN_MOVE_M = 8.0
    internal const val GEOJSON_TRIM_FAST_MOVE_M = 30.0
    internal const val GEOJSON_TRIM_MIN_INTERVAL_MS = 750L

    internal fun shouldPerformGeoJsonRouteTrim(
        elapsedMs: Long,
        movedMeters: Double,
        isInitialTrim: Boolean = false
    ): Boolean {
        if (isInitialTrim) return true
        if (!movedMeters.isFinite() || movedMeters < GEOJSON_TRIM_MIN_MOVE_M) return false
        return movedMeters >= GEOJSON_TRIM_FAST_MOVE_M || elapsedMs >= GEOJSON_TRIM_MIN_INTERVAL_MS
    }

    // Active navigation zero-tail anchor & gate: anchor vertex 0 directly at the puck center
    // (0.0m behind) so LINE_CAP_ROUND stays hidden beneath the arrow/car body with zero tail.
    internal const val ACTIVE_ROUTE_PUCK_ANCHOR_OFFSET_M = 0.0
    internal const val ACTIVE_TRIM_MIN_MOVE_M = 1.0
    internal const val ACTIVE_TRIM_FAST_MOVE_M = 2.5
    internal const val ACTIVE_TRIM_MIN_INTERVAL_MS = 60L

    internal fun shouldTrimActiveRouteTail(
        elapsedMs: Long,
        movedMeters: Double,
        isInitialTrim: Boolean = false
    ): Boolean {
        if (isInitialTrim) return true
        if (!movedMeters.isFinite() || movedMeters < ACTIVE_TRIM_MIN_MOVE_M) return false
        return movedMeters >= ACTIVE_TRIM_FAST_MOVE_M || elapsedMs >= ACTIVE_TRIM_MIN_INTERVAL_MS
    }

    internal data class RouteTrimSlice(
        val segIdx: Int,
        val splitPoint: GeoPoint,
        val remainingPoints: List<Point>,
        val newBaseLengthMeters: Double
    )

    internal fun sliceRemainingRouteAtAlongMeters(
        smoothedPoints: List<GeoPoint>,
        smoothedMapLibrePts: List<Point>,
        cumulativeDistances: DoubleArray,
        targetAlongMeters: Double
    ): RouteTrimSlice? =
        com.sahl.maps.ui.map.MapRouteGeometryMath.sliceRemainingRouteAtAlongMeters(
            smoothedPoints, smoothedMapLibrePts, cumulativeDistances, targetAlongMeters
        )

    internal const val GRADIENT_TRIM_MIN_MOVE_M = 0.75
    // Keep structural slicing aligned with the tight active-route tail gate so MapLibre's
    // 256-texel line-gradient never bleeds green or leaves chevrons behind the car on long routes.
    internal const val STRUCTURAL_TRIM_MIN_MOVE_M = ACTIVE_TRIM_MIN_MOVE_M
    internal const val STRUCTURAL_TRIM_MIN_INTERVAL_MS = ACTIVE_TRIM_MIN_INTERVAL_MS

    /**
     * Gate for structural GeoJSON slicing of the active route.
     * Matches [shouldTrimActiveRouteTail] so every accepted trim slices `SRC_ROUTE_BASE` directly
     * with `progressFrac = 0.0` (zero 256-texel gradient bleed, zero chevron lag, and zero
     * per-frame 5-layer `lineGradient` JNI rebuilds).
     */
    internal fun shouldRunStructuralRouteTrim(
        movedSinceStructuralM: Double,
        elapsedSinceStructuralMs: Long,
        isInitialTrim: Boolean = false
    ): Boolean {
        if (isInitialTrim) return true
        if (!movedSinceStructuralM.isFinite() || movedSinceStructuralM < STRUCTURAL_TRIM_MIN_MOVE_M) return false
        return movedSinceStructuralM >= ACTIVE_TRIM_FAST_MOVE_M ||
            elapsedSinceStructuralMs >= STRUCTURAL_TRIM_MIN_INTERVAL_MS
    }
    internal const val TURN_ARROW_HIDE_HYSTERESIS_M = 20
    internal const val TURN_ARROW_LARGE_ENTER_M = 120
    internal const val TURN_ARROW_LARGE_EXIT_M = 135

    /**
     * Strict monotonic forward gate for active-route trimming.
     * Prevents the route ribbon vertex-0 from jumping backward or churning on tiny (<2m) GPS jitter.
     */
    internal fun shouldAdvanceTrim(
        elapsedMs: Long,
        nextAlongM: Double,
        lastAlongM: Double,
        nextSegIdx: Int,
        lastSegIdx: Int,
        minMoveM: Double = TRIM_MIN_MOVE_M,
        fastMoveM: Double = TRIM_FAST_MOVE_M,
        minIntervalMs: Long = TRIM_MIN_INTERVAL_MS
    ): Boolean =
        com.sahl.maps.ui.map.MapRouteGeometryMath.shouldAdvanceTrim(
            elapsedMs, nextAlongM, lastAlongM, nextSegIdx, lastSegIdx, minMoveM, fastMoveM, minIntervalMs
        )

    internal const val ROUTE_CASING_COLOR = "#071A15"
    internal const val NIGHT_ROUTE_CASING_COLOR = ROUTE_CASING_COLOR
    internal const val DAY_ROUTE_CASING_COLOR = ROUTE_CASING_COLOR
    internal const val NIGHT_ROUTE_CLEAR_COLOR = "#1FD199"
    internal const val DAY_ROUTE_CLEAR_COLOR = "#007A5E"
    // Calm cool-blue alternative route palette — unmistakably subordinate to the active Emerald
    // route and NEVER colliding with traffic Amber/Orange/Red bands.
    internal const val NIGHT_ALT_ROUTE_CASING_COLOR = "#0F1D2B"
    internal const val DAY_ALT_ROUTE_CASING_COLOR = "#2B4058"
    internal const val ALT_ROUTE_CASING_COLOR = NIGHT_ALT_ROUTE_CASING_COLOR
    internal const val NIGHT_ALT_ROUTE_COLOR = "#647C96"
    internal const val DAY_ALT_ROUTE_COLOR = "#687E96"
    internal const val NIGHT_ALT_FASTER_COLOR = "#38BDF8"
    internal const val DAY_ALT_FASTER_COLOR = "#0284C7"
    internal const val NIGHT_ALT_SAME_ETA_COLOR = "#7DA2CE"
    internal const val DAY_ALT_SAME_ETA_COLOR = "#5A82B0"

    internal fun resolveAltRouteLineColor(
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone,
        isDark: Boolean
    ): String = when (deltaTone) {
        AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> if (isDark) NIGHT_ALT_FASTER_COLOR else DAY_ALT_FASTER_COLOR
        AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> if (isDark) NIGHT_ALT_SAME_ETA_COLOR else DAY_ALT_SAME_ETA_COLOR
        AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER -> if (isDark) NIGHT_ALT_ROUTE_COLOR else DAY_ALT_ROUTE_COLOR
    }
    internal val ALT_ROUTE_DASH_ARRAY: Array<Float> = arrayOf(3.0f, 2.0f)
    internal const val ALT_ROUTE_WIDTH_RATIO = 0.70f
    internal const val ALT_CASING_WIDTH_Z8 = 5.7f
    internal const val ALT_CASING_WIDTH_Z13 = 10.1f
    internal const val ALT_CASING_WIDTH_Z17 = 15.0f
    internal const val ALT_LINE_WIDTH_Z8 = 3.6f
    internal const val ALT_LINE_WIDTH_Z13 = 7.1f
    internal const val ALT_LINE_WIDTH_Z17 = 10.9f
    internal const val ACTIVE_ROUTE_SHADOW_WIDTH_Z8 = 14.3f
    internal const val ACTIVE_ROUTE_SHADOW_WIDTH_Z13 = 23.5f
    internal const val ACTIVE_ROUTE_SHADOW_WIDTH_Z17 = 33.5f
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z8 = 10.7f
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z13 = 18.0f
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z17 = 26.2f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z8 = 6.2f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z13 = 12.0f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z17 = 18.4f
    internal const val NIGHT_ROUTE_MOD_COLOR = "#FFD43B"
    internal const val NIGHT_ROUTE_SLOW_COLOR = "#FF6D00"
    internal const val NIGHT_ROUTE_HEAVY_COLOR = "#FF2D2D"
    internal const val DAY_ROUTE_MOD_COLOR = "#F5B700"
    internal const val DAY_ROUTE_SLOW_COLOR = "#E65100"
    internal const val DAY_ROUTE_HEAVY_COLOR = "#C62828"

    internal const val TURN_ARROW_FADE_FULL_M = 480
    internal const val TURN_ARROW_SCALE_START_M = 450
    internal const val TURN_ARROW_SCALE_END_M = 80
    internal const val TURN_ARROW_SCALE_MIN = 0.50
    internal const val TURN_ARROW_SCALE_MAX = 0.64
    private const val TURN_ARROW_SHADOW_MAX_OPACITY = 0.94f
    private const val TURN_ARROW_OPACITY_TRANSITION_MS = 180L

    internal data class TurnArrowVisuals(
        val visible: Boolean,
        val opacity: Float,
        val headScale: Double
    )

    internal fun routeTrafficColors(isDark: Boolean): Triple<String, String, String> =
        if (isDark) {
            Triple(NIGHT_ROUTE_MOD_COLOR, NIGHT_ROUTE_SLOW_COLOR, NIGHT_ROUTE_HEAVY_COLOR)
        } else {
            Triple(DAY_ROUTE_MOD_COLOR, DAY_ROUTE_SLOW_COLOR, DAY_ROUTE_HEAVY_COLOR)
        }

    /**
     * Smooth distance-driven fade-in and head-scale ramp for junction turn arrows.
     * - Preserves the 350m enter / 370m exit hysteresis gate to prevent GPS boundary flicker.
     * - Smoothsteps opacity from 370m -> 240m so the arrow glides into view instead of popping.
     * - Smoothsteps arrowhead scale from 0.44 (260m+) -> 0.56 (<= 70m) without a sudden jump.
     */
    internal fun computeTurnArrowVisuals(
        distanceToStepMeters: Int,
        currentlyVisible: Boolean
    ): TurnArrowVisuals =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computeTurnArrowVisuals(distanceToStepMeters, currentlyVisible)

    internal fun computeTurnArrowVisibilityAndScale(
        distanceToStepMeters: Int,
        currentlyVisible: Boolean,
        currentlyLarge: Boolean
    ): Pair<Boolean, Boolean> =
        com.sahl.maps.ui.map.MapRouteGeometryMath.computeTurnArrowVisibilityAndScale(
            distanceToStepMeters, currentlyVisible, currentlyLarge
        )

    private fun computeAlongDistance(
        points: List<GeoPoint>,
        cumDistances: DoubleArray,
        segIdx: Int,
        splitPt: GeoPoint
    ): Double {
        if (points.size < 2 || cumDistances.size != points.size) return 0.0
        val clamped = segIdx.coerceIn(0, points.lastIndex - 1)
        return cumDistances[clamped] + GeoMath.distanceMeters(points[clamped], splitPt)
    }

    private fun buildAlternativesSig(alternatives: List<RoutePlan>, selectedIndex: Int): String =
        "$selectedIndex|${alternatives.size}|" + alternatives.joinToString(";") {
            "${it.points.size}:${it.lengthMeters}:${it.travelTimeSeconds}"
        }

    private fun buildAltRouteFeatureCollection(
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        activePoints: List<GeoPoint>,
        activeTraversedIndex: Int = 0,
        snappedPoint: GeoPoint? = null
    ): Pair<FeatureCollection, String> {
        val activeTravelSec = alternatives.getOrNull(selectedIndex)?.travelTimeSeconds
        val sigBuilder = StringBuilder()
        val altFeatures = alternatives.mapIndexedNotNull { idx, alt ->
            if (idx == selectedIndex) return@mapIndexedNotNull null
            val validAltPts = alt.points.filter { it.lat.isFinite() && it.lon.isFinite() }
            if (validAltPts.size < 2) return@mapIndexedNotNull null
            val clipped = if (activePoints.size >= 2) {
                AlternativeRoutePolicy.clipAltRouteFromFork(
                    altPoints = validAltPts,
                    activePoints = activePoints,
                    activeTraversedIndex = activeTraversedIndex,
                    snappedPoint = snappedPoint
                ) ?: return@mapIndexedNotNull null
            } else {
                null
            }
            val renderPts = clipped?.points ?: validAltPts
            if (renderPts.size < 2) return@mapIndexedNotNull null
            val emphasis = AlternativeRoutePolicy.classifyAltRouteEmphasis(
                altTravelSeconds = alt.travelTimeSeconds,
                activeTravelSeconds = activeTravelSec ?: alt.travelTimeSeconds
            )
            val firstPt = renderPts.first()
            sigBuilder.append(idx).append(':')
                .append(renderPts.size).append(':')
                .append((firstPt.lat * 1e5).toLong()).append(',')
                .append((firstPt.lon * 1e5).toLong()).append(':')
                .append(emphasis.isInferior).append(':')
                .append(emphasis.deltaTone.name).append(';')
            Feature.fromGeometry(LineString.fromLngLats(renderPts.map { Point.fromLngLat(it.lon, it.lat) })).apply {
                addNumberProperty("routeIndex", idx)
                addBooleanProperty("isInferior", emphasis.isInferior)
                addBooleanProperty("isFaster", emphasis.isFaster)
                addStringProperty("deltaTone", emphasis.deltaTone.name)
                addNumberProperty("opacity", emphasis.lineOpacity.toDouble())
                addNumberProperty("casingOpacity", emphasis.casingOpacity.toDouble())
                addNumberProperty("widthScale", emphasis.widthScale.toDouble())
            }
        }
        return FeatureCollection.fromFeatures(altFeatures) to sigBuilder.toString()
    }

    /**
     * Updates active/alternative route ribbon and traffic layer colors to maintain crisp contrast
     * against either Dark Emerald Night (`isDark = true`) or high-contrast Daylight (`isDark = false`).
     */
    fun applyRouteTheme(style: Style, isDark: Boolean) {
        if (!style.isFullyLoaded) return
        val st = stateFor(style)
        if (st.lastRouteThemeIsDark == isDark) return
        st.lastRouteThemeIsDark = isDark
        runCatching {
            val (modColor, slowColor, heavyColor) = routeTrafficColors(isDark)
            val altCasingColor = if (isDark) NIGHT_ALT_ROUTE_CASING_COLOR else DAY_ALT_ROUTE_CASING_COLOR
            style.getLayerAs<LineLayer>(LYR_ALT_ROUTES_CASING)?.setProperties(
                lineColor(altCasingColor),
                lineOpacity(Expression.coalesce(Expression.get("casingOpacity"), Expression.literal(1.0)))
            )
            style.getLayerAs<LineLayer>(LYR_ALT_ROUTES)?.setProperties(
                lineColor(altRouteLineColorExpr(isDark)),
                lineOpacity(Expression.coalesce(Expression.get("opacity"), Expression.literal(1.0))),
                lineDasharray(ALT_ROUTE_DASH_ARRAY)
            )
            if (isDark) {
                style.getLayerAs<LineLayer>(LYR_ROUTE_TRAVERSED)?.setProperties(lineColor("#1A3A32"), lineOpacity(0.10f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHADOW)?.setProperties(lineColor("#02120E"), lineOpacity(0.68f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_GLOW)?.setProperties(lineColor("#10B981"), lineOpacity(0.18f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CASING)?.setProperties(lineColor(NIGHT_ROUTE_CASING_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CLEAR)?.setProperties(lineColor(NIGHT_ROUTE_CLEAR_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_MOD)?.setProperties(lineColor(modColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SLOW)?.setProperties(lineColor(slowColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_HEAVY)?.setProperties(lineColor(heavyColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHEEN)?.setProperties(lineColor("#FFFFFF"), lineOpacity(0.10f))
            } else {
                // High-Contrast Daylight: vivid emerald core + same dark #071A15 casing so traffic bands pop unmistakably
                style.getLayerAs<LineLayer>(LYR_ROUTE_TRAVERSED)?.setProperties(lineColor("#8A9E98"), lineOpacity(0.35f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHADOW)?.setProperties(lineColor("#04261E"), lineOpacity(0.38f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_GLOW)?.setProperties(lineColor(DAY_ROUTE_CLEAR_COLOR), lineOpacity(0f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CASING)?.setProperties(lineColor(DAY_ROUTE_CASING_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CLEAR)?.setProperties(lineColor(DAY_ROUTE_CLEAR_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_MOD)?.setProperties(lineColor(modColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SLOW)?.setProperties(lineColor(slowColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_HEAVY)?.setProperties(lineColor(heavyColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHEEN)?.setProperties(lineColor("#FFFFFF"), lineOpacity(0.14f))
            }
            if (st.routeCache != null) {
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = st.lastGradientProgressFrac,
                    trafficSpans = st.activeTrafficSpans,
                    isDark = isDark,
                    includeTrafficInCore = false,
                    routeLengthMeters = st.baseRouteLengthM
                )
            }
        }
    }

    fun updateRoute(
        style: Style,
        route: RoutePlan?,
        alternatives: List<RoutePlan> = emptyList(),
        selectedIndex: Int = 0,
        traversedPointIndex: Int = 0,
        snappedPoint: GeoPoint? = null,
        isDark: Boolean = true,
        activeRemainingTimeSeconds: Int? = null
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
            st.lastRouteKey = ""
            st.lastGeomKey = ""
            st.lastTrafficKey = ""
            st.lastAltsSig = ""
            st.lastAltClipBucket = -1
            st.lastAltClippedSig = ""
            st.lastRouteIsNav = false
            st.lastTrimmedLat = Double.NaN
            st.lastTrimmedLon = Double.NaN
            st.lastTrimmedSegIdx = -1
            st.lastTrimmedAlongM = -1.0
            st.lastTrimTimeMs = 0L
            st.baseRouteStartAlongM = 0.0
            st.baseRouteLengthM = 0.0
            st.activeTrafficSpans = emptyList()
            st.lastGradientAlongM = -1.0
            st.lastGradientProgressFrac = 0.0
            st.lastStructuralTrimAlongM = -1.0
            st.lastStructuralTrimTimeMs = 0L
            st.lastTrafficSig = ""
            st.lastTrafficBandStructSig = ""
            st.lastTrafficTrimUploadMs = 0L
            st.routeCache = null
            st.lastAltPillsSig = ""
            st.lastAltPillsCheapSig = ""
            st.lastTurnArrowSig = ""
            st.lastTurnArrowGeomSig = ""
            st.lastTurnArrowGeom = null
            st.lastTurnArrowVisible = false
            st.lastTurnArrowHeadLarge = false
            st.lastTurnArrowOpacityBucket = -1
            st.lastTurnArrowScaleBucket = -1
            st.lastNextTurnArrowSig = ""
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                applyRouteTheme(style, isDark)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_FORK_DOTS)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ETA_PILLS)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_DEST_CONNECTOR)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(emptyFeatureCollection)
                updateWaypoints(style, emptyList())
                updateDestinationPulse(style, active = false, phase01 = 0f)
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_LINE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_HEAD)?.setGeoJson(emptyFeatureCollection)
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                style.getLayerAs<SymbolLayer>(LYR_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
                style.getSourceAs<GeoJsonSource>(SRC_NEXT_TURN_ARROW_LINE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_NEXT_TURN_ARROW_HEAD)?.setGeoJson(emptyFeatureCollection)
                style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                style.getLayerAs<SymbolLayer>(LYR_NEXT_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
            }
            return
        }

        val geomKey = buildGeomKey(validRoutePts)
        val trafficKey = buildTrafficKey(route.trafficSections)
        val routeKey = "$geomKey|$trafficKey"
        val altsSig = buildAlternativesSig(alternatives, selectedIndex)
        val isNav = snappedPoint != null
        val geomChanged = geomKey != st.lastGeomKey
        val trafficChanged = trafficKey != st.lastTrafficKey
        val routeChanged = routeKey != st.lastRouteKey
        val altsChanged = altsSig != st.lastAltsSig
        val modeChanged = isNav != st.lastRouteIsNav
        val themeChanged = isDark != st.lastRouteThemeIsDark
        if (themeChanged) {
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                applyRouteTheme(style, isDark)
            }
        }

        // Fast flicker-free traffic-band refresh during active navigation: when periodic live-traffic
        // polling updates trafficSections on the same active polyline, refresh ONLY the traffic overlay
        // sources anchored at the current trim point without disturbing SRC_ROUTE_BASE or trim state.
        val existingCache = st.routeCache
        if (isNav && !modeChanged && !geomChanged && trafficChanged && existingCache != null && existingCache.geomKey == geomKey) {
            st.lastRouteKey = routeKey
            st.lastTrafficKey = trafficKey
            val altClipBucketNav = traversedPointIndex / 2
            val shouldRefreshAlts = altsChanged || (alternatives.size > 1 && altClipBucketNav != st.lastAltClipBucket)
            if (shouldRefreshAlts) {
                st.lastAltsSig = altsSig
                st.lastAltClipBucket = altClipBucketNav
            }
            val currentSplitSeg = st.lastTrimmedSegIdx
            val currentSplitPt = if (st.lastTrimmedLat.isFinite() && st.lastTrimmedLon.isFinite()) {
                GeoPoint(st.lastTrimmedLat, st.lastTrimmedLon)
            } else {
                null
            }
            computeScope.launch {
                val updatedCache = getOrBuildRouteCache(st, route, validRoutePts)
                val mappedIdx = if (updatedCache.origToSmoothed.isNotEmpty()) {
                    val rawIdx = traversedPointIndex.coerceIn(0, updatedCache.origToSmoothed.lastIndex)
                    updatedCache.origToSmoothed[rawIdx].coerceIn(0, (updatedCache.smoothedPoints.lastIndex - 1).coerceAtLeast(0))
                } else {
                    traversedPointIndex.coerceIn(0, (updatedCache.smoothedPoints.lastIndex - 1).coerceAtLeast(0))
                }
                val splitSeg: Int
                val splitGeo: GeoPoint?
                if (currentSplitSeg >= 0 && currentSplitPt != null) {
                    splitSeg = currentSplitSeg.coerceIn(0, updatedCache.smoothedPoints.lastIndex)
                    splitGeo = currentSplitPt
                } else {
                    val proj = snappedPoint?.takeIf { it.lat.isFinite() && it.lon.isFinite() }?.let {
                        projectOntoPolyline(updatedCache.smoothedPoints, it, mappedIdx)
                    }
                    splitSeg = proj?.segmentIndex ?: mappedIdx
                    splitGeo = proj?.projected
                }
                val updatedSpans = buildTrafficGradientSpans(
                    cumulativeDistances = updatedCache.smoothedCumulativeDistances,
                    trafficSections = updatedCache.trafficSections,
                    baseStartAlongM = st.baseRouteStartAlongM
                )
                val updatedBands = buildTrimmedTrafficBands(
                    smoothedPoints = updatedCache.smoothedPoints,
                    trafficSections = updatedCache.trafficSections,
                    splitSegmentIndex = splitSeg,
                    splitPoint = splitGeo
                )
                val updatedBandSig = if (splitGeo != null && updatedCache.trafficSections.any { splitSeg in it.startIdx..it.endIdx }) {
                    "${updatedBands.signature}@$splitSeg:${kotlin.math.round(splitGeo.lat * 100_000.0).toLong()}:${kotlin.math.round(splitGeo.lon * 100_000.0).toLong()}"
                } else {
                    updatedBands.signature
                }
                val modCollection = FeatureCollection.fromFeatures(
                    updatedBands.moderate.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
                )
                val slowCollection = FeatureCollection.fromFeatures(
                    updatedBands.slow.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
                )
                val heavyCollection = FeatureCollection.fromFeatures(
                    updatedBands.heavy.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
                )
                val altPair = if (shouldRefreshAlts) {
                    buildAltRouteFeatureCollection(
                        alternatives = alternatives,
                        selectedIndex = selectedIndex,
                        activePoints = validRoutePts,
                        activeTraversedIndex = traversedPointIndex,
                        snappedPoint = snappedPoint
                    )
                } else null
                runOnMainIfLoaded(style) {
                    if (st.lastRouteKey != routeKey) return@runOnMainIfLoaded
                    ensureLayers(style)
                    applyRouteTheme(style, isDark)
                    ensureRouteTrafficLayersOrdered(style)
                    if (altPair != null) {
                        st.lastAltClippedSig = altPair.second
                        style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(altPair.first)
                    }
                    st.activeTrafficSpans = updatedSpans
                    // Keep LYR_ROUTE_CLEAR solid emerald and paint sharp vector traffic bands above it
                    // so MapLibre's 256-texel line-gradient never blurs emerald and red into muddy olive.
                    applyRouteTrimGradients(
                        style = style,
                        progressFrac = st.lastGradientProgressFrac,
                        trafficSpans = updatedSpans,
                        isDark = isDark,
                        includeTrafficInCore = false,
                        routeLengthMeters = st.baseRouteLengthM
                    )
                    if (updatedBandSig != st.lastTrafficSig) {
                        st.lastTrafficSig = updatedBandSig
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(modCollection)
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(slowCollection)
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(heavyCollection)
                    }
                }
            }
            return
        }

        // During active navigation, ChoreographerNavLoop.trimActiveRouteToPoint() is the single
        // owner of vertex-0 trimming. Do NOT cancel trimJob or overwrite SRC_ROUTE_BASE with raw
        // GPS fixes on every NavState emission (causes visible vertex-0 ribbon flicker ahead of puck).
        val altClipBucket = if (isNav) traversedPointIndex / 2 else 0
        if (!routeChanged && !modeChanged && isNav) {
            if (altsChanged || (alternatives.size > 1 && altClipBucket != st.lastAltClipBucket)) {
                st.lastAltsSig = altsSig
                st.lastAltClipBucket = altClipBucket
                computeScope.launch {
                    val (altCollection, clippedSig) = buildAltRouteFeatureCollection(
                        alternatives = alternatives,
                        selectedIndex = selectedIndex,
                        activePoints = validRoutePts,
                        activeTraversedIndex = traversedPointIndex,
                        snappedPoint = snappedPoint
                    )
                    if (!altsChanged && clippedSig == st.lastAltClippedSig) return@launch
                    st.lastAltClippedSig = clippedSig
                    runOnMainIfLoaded(style) {
                        ensureLayers(style)
                        applyRouteTheme(style, isDark)
                        style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(altCollection)
                    }
                }
            }
            return
        }
        if (!routeChanged && !altsChanged && !modeChanged) {
            return
        }

        st.lastRouteKey = routeKey
        st.lastGeomKey = geomKey
        st.lastTrafficKey = trafficKey
        st.lastAltsSig = altsSig
        st.lastAltClipBucket = altClipBucket
        st.lastRouteIsNav = isNav
        if (routeChanged || modeChanged) {
            st.lastTrimmedLat = Double.NaN
            st.lastTrimmedLon = Double.NaN
            st.lastTrimmedSegIdx = -1
            st.lastTrimmedAlongM = -1.0
            st.lastTrimTimeMs = 0L
            st.baseRouteStartAlongM = 0.0
            st.baseRouteLengthM = 0.0
            st.activeTrafficSpans = emptyList()
            st.lastGradientAlongM = -1.0
            st.lastGradientProgressFrac = 0.0
            st.lastStructuralTrimAlongM = -1.0
            st.lastStructuralTrimTimeMs = 0L
            st.lastTrafficSig = ""
        }

        st.routeJob?.cancel()
        st.trimJob?.cancel()
        st.routeJob = computeScope.launch {
            val cache = getOrBuildRouteCache(st, route, validRoutePts)
            val allMlPts = cache.smoothedMapLibrePts
            val mappedIdx = if (cache.origToSmoothed.isNotEmpty()) {
                val rawIdx = traversedPointIndex.coerceIn(0, cache.origToSmoothed.lastIndex)
                cache.origToSmoothed[rawIdx].coerceIn(0, (allMlPts.lastIndex - 1).coerceAtLeast(0))
            } else {
                traversedPointIndex.coerceIn(0, (allMlPts.lastIndex - 1).coerceAtLeast(0))
            }

            val (altCollection, clippedSig) = buildAltRouteFeatureCollection(
                alternatives = alternatives,
                selectedIndex = selectedIndex,
                activePoints = validRoutePts,
                activeTraversedIndex = if (isNav) traversedPointIndex else 0,
                snappedPoint = snappedPoint
            )
            st.lastAltClippedSig = clippedSig

            val proj = if (snappedPoint != null && snappedPoint.lat.isFinite() && snappedPoint.lon.isFinite()) {
                projectOntoPolyline(cache.smoothedPoints, snappedPoint, mappedIdx)
            } else {
                null
            }

            // Use the smoothed polyline projection directly as vertex 0 so route updates and
            // ChoreographerNavLoop trimming share the exact same geometry anchor.
            val aheadMlPts: List<Point> = if (proj != null) {
                GeoMath.remainingRoutePoints(cache.smoothedPoints, proj.projected, proj.segmentIndex)
                    .map { Point.fromLngLat(it.lon, it.lat) }
            } else {
                cache.smoothedPoints.subList(mappedIdx, cache.smoothedPoints.size)
                    .map { Point.fromLngLat(it.lon, it.lat) }
            }
            val aheadFeature = if (aheadMlPts.size >= 2) {
                Feature.fromGeometry(LineString.fromLngLats(aheadMlPts))
            } else null

            val splitSeg = proj?.segmentIndex ?: mappedIdx
            val splitGeo = proj?.projected
            val bands = buildTrimmedTrafficBands(
                smoothedPoints = cache.smoothedPoints,
                trafficSections = cache.trafficSections,
                splitSegmentIndex = splitSeg,
                splitPoint = splitGeo
            )
            val nextTrafficSig = bands.signature
            val modCollection = FeatureCollection.fromFeatures(
                bands.moderate.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
            )
            val slowCollection = FeatureCollection.fromFeatures(
                bands.slow.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
            )
            val heavyCollection = FeatureCollection.fromFeatures(
                bands.heavy.map { pts -> Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })) }
            )
            val destFeature = Feature.fromGeometry(Point.fromLngLat(destPt!!.lon, destPt.lat))
            val destConnectorPts = buildDestinationConnectorPoints(validRoutePts, destPt)
            val destConnectorFeature = if (destConnectorPts.size >= 2) {
                Feature.fromGeometry(LineString.fromLngLats(destConnectorPts.map { Point.fromLngLat(it.lon, it.lat) }))
            } else null
            val initialAlongM = if (proj != null) {
                computeAlongDistance(cache.smoothedPoints, cache.smoothedCumulativeDistances, proj.segmentIndex, proj.projected)
            } else {
                0.0
            }
            val totalSmoothedLen = cache.smoothedCumulativeDistances.lastOrNull() ?: 0.0
            val initialTrafficSpans = buildTrafficGradientSpans(
                cumulativeDistances = cache.smoothedCumulativeDistances,
                trafficSections = cache.trafficSections,
                baseStartAlongM = initialAlongM
            )

            runOnMainIfLoaded(style) {
                ensureLayers(style)
                applyRouteTheme(style, isDark)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(altCollection)
                // Zero stale route tail behind vehicle on both Phone and Android Auto
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED)?.setGeoJson(emptyFeatureCollection)
                val baseSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)
                if (aheadFeature != null) {
                    baseSrc?.setGeoJson(aheadFeature)
                } else {
                    baseSrc?.setGeoJson(emptyFeatureCollection)
                }
                st.baseRouteStartAlongM = initialAlongM
                st.baseRouteLengthM = (totalSmoothedLen - initialAlongM).coerceAtLeast(1.0)
                st.activeTrafficSpans = initialTrafficSpans
                st.lastGradientAlongM = initialAlongM
                st.lastGradientProgressFrac = 0.0
                st.lastStructuralTrimAlongM = initialAlongM
                st.lastStructuralTrimTimeMs = SystemClock.uptimeMillis()
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = 0.0,
                    trafficSpans = initialTrafficSpans,
                    isDark = isDark,
                    includeTrafficInCore = false,
                    routeLengthMeters = st.baseRouteLengthM
                )
                ensureRouteTrafficLayersOrdered(style)
                // Always render sharp trimmed vector traffic overlays above solid emerald LYR_ROUTE_CLEAR
                // in both preview and active navigation (zero 256-texel gradient bleed or passed tail).
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(modCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(slowCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(heavyCollection)
                val connSrc = style.getSourceAs<GeoJsonSource>(SRC_DEST_CONNECTOR)
                if (destConnectorFeature != null) {
                    connSrc?.setGeoJson(destConnectorFeature)
                } else {
                    connSrc?.setGeoJson(emptyFeatureCollection)
                }
                style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(destFeature)
                updateWaypoints(style, route.waypoints)
                if (proj != null) {
                    st.lastTrimmedLat = proj.projected.lat
                    st.lastTrimmedLon = proj.projected.lon
                    st.lastTrimmedSegIdx = proj.segmentIndex
                    st.lastTrimmedAlongM = initialAlongM
                    st.lastTrimTimeMs = SystemClock.uptimeMillis()
                }
                st.lastTrafficSig = nextTrafficSig
            }
        }
    }

    fun trimActiveRouteToPoint(
        style: Style,
        point: GeoPoint,
        hintSegmentIndex: Int = 0,
        knownAlongMeters: Double = Double.NaN
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite() || !style.isFullyLoaded) return
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            val cache = st.routeCache ?: return@runOnMainIfLoaded
            if (cache.smoothedPoints.size < 2) return@runOnMainIfLoaded
            val cum = cache.smoothedCumulativeDistances
            val totalSmoothedLen = cum.lastOrNull() ?: return@runOnMainIfLoaded

            val nowMs = SystemClock.uptimeMillis()
            val mappedHint = if (cache.origToSmoothed.isNotEmpty()) {
                val clamped = hintSegmentIndex.coerceIn(0, cache.origToSmoothed.lastIndex)
                cache.origToSmoothed[clamped]
            } else {
                hintSegmentIndex
            }
            val effectiveHint = if (st.lastTrimmedSegIdx >= 0) {
                maxOf(mappedHint, st.lastTrimmedSegIdx)
            } else {
                mappedHint
            }

            val nextAlongM: Double = if (knownAlongMeters.isFinite() && knownAlongMeters >= 0.0) {
                knownAlongMeters.coerceIn(0.0, totalSmoothedLen)
            } else {
                val proj = projectOntoPolyline(cache.smoothedPoints, point, effectiveHint) ?: return@runOnMainIfLoaded
                computeAlongDistance(cache.smoothedPoints, cum, proj.segmentIndex, proj.projected)
            }

            val anchorAlongM = (nextAlongM - ACTIVE_ROUTE_PUCK_ANCHOR_OFFSET_M).coerceAtLeast(0.0)
            if (st.lastTrimmedAlongM >= 0.0 && anchorAlongM < st.lastTrimmedAlongM) {
                return@runOnMainIfLoaded
            }
            val movedSinceTrimM = if (st.lastTrimmedAlongM >= 0.0) anchorAlongM - st.lastTrimmedAlongM else Double.MAX_VALUE
            val elapsedMs = nowMs - st.lastTrimTimeMs
            if (!shouldTrimActiveRouteTail(elapsedMs, movedSinceTrimM, isInitialTrim = st.lastTrimmedAlongM < 0.0)) {
                return@runOnMainIfLoaded
            }

            val clampedAnchor = anchorAlongM.coerceIn(0.0, (totalSmoothedLen - 0.5).coerceAtLeast(0.0))
            if (st.lastTrimmedAlongM >= 0.0 && clampedAnchor < st.lastTrimmedAlongM) {
                return@runOnMainIfLoaded
            }

            val slice = sliceRemainingRouteAtAlongMeters(
                smoothedPoints = cache.smoothedPoints,
                smoothedMapLibrePts = cache.smoothedMapLibrePts,
                cumulativeDistances = cum,
                targetAlongMeters = clampedAnchor
            ) ?: return@runOnMainIfLoaded

            // Update trim bookkeeping synchronously BEFORE returning so rapid 60 FPS VSync frames
            // can never cancel or starve trims (fixes async computeScope.launch livelock).
            val applyNow = SystemClock.uptimeMillis()
            st.lastTrimmedLat = slice.splitPoint.lat
            st.lastTrimmedLon = slice.splitPoint.lon
            st.lastTrimmedSegIdx = slice.segIdx
            st.lastTrimmedAlongM = clampedAnchor
            st.lastTrimTimeMs = applyNow
            st.lastStructuralTrimAlongM = clampedAnchor
            st.lastStructuralTrimTimeMs = applyNow
            st.baseRouteStartAlongM = clampedAnchor
            st.baseRouteLengthM = slice.newBaseLengthMeters
            st.lastGradientAlongM = nextAlongM

            val decimatedAhead = buildHorizonDecimatedPoints(
                remainingPoints = slice.remainingPoints,
                smoothedPoints = cache.smoothedPoints,
                cumulativeDistances = cum,
                splitSegIdx = slice.segIdx,
                splitAlongM = clampedAnchor
            )
            val aheadFeature = Feature.fromGeometry(LineString.fromLngLats(decimatedAhead))
            style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)?.setGeoJson(aheadFeature)

            val nextSpans = if (cache.trafficSections.isEmpty()) {
                emptyList()
            } else {
                buildTrafficGradientSpans(
                    cumulativeDistances = cum,
                    trafficSections = cache.trafficSections,
                    baseStartAlongM = clampedAnchor
                )
            }
            st.activeTrafficSpans = nextSpans

            // Only re-upload the 5 GPU lineGradient expressions when progressFrac isn't already 0.0.
            if (st.lastGradientProgressFrac != 0.0) {
                st.lastGradientProgressFrac = 0.0
                val isDark = st.lastRouteThemeIsDark ?: true
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = 0.0,
                    trafficSpans = nextSpans,
                    isDark = isDark,
                    includeTrafficInCore = false,
                    routeLengthMeters = slice.newBaseLengthMeters
                )
            }

            if (cache.trafficSections.isNotEmpty() || st.lastTrafficSig.isNotEmpty()) {
                val bands = buildTrimmedTrafficBands(
                    smoothedPoints = cache.smoothedPoints,
                    trafficSections = cache.trafficSections,
                    splitSegmentIndex = slice.segIdx,
                    splitPoint = slice.splitPoint
                )
                val nextBandSig = if (cache.trafficSections.any { slice.segIdx in it.startIdx..it.endIdx }) {
                    "${bands.signature}@${slice.segIdx}:${kotlin.math.round(slice.splitPoint.lat * 100_000.0).toLong()}:${kotlin.math.round(slice.splitPoint.lon * 100_000.0).toLong()}"
                } else {
                    bands.signature
                }
                if (nextBandSig != st.lastTrafficSig) {
                    val structChanged = bands.signature != st.lastTrafficBandStructSig
                    val throttleElapsed = (applyNow - st.lastTrafficTrimUploadMs) >= TRAFFIC_TRIM_MIN_INTERVAL_MS
                    if (structChanged || throttleElapsed) {
                        st.lastTrafficSig = nextBandSig
                        st.lastTrafficTrimUploadMs = applyNow
                        if (structChanged) {
                            st.lastTrafficBandStructSig = bands.signature
                            ensureRouteTrafficLayersOrdered(style)
                        }
                        fun toFeatureCollection(segments: List<List<GeoPoint>>): FeatureCollection {
                            if (segments.isEmpty()) return emptyFeatureCollection
                            val feats = ArrayList<Feature>(segments.size)
                            for (pts in segments) {
                                val mlPts = ArrayList<Point>(pts.size)
                                for (p in pts) {
                                    mlPts.add(Point.fromLngLat(p.lon, p.lat))
                                }
                                feats.add(Feature.fromGeometry(LineString.fromLngLats(mlPts)))
                            }
                            return FeatureCollection.fromFeatures(feats)
                        }
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(toFeatureCollection(bands.moderate))
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(toFeatureCollection(bands.slow))
                        style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(toFeatureCollection(bands.heavy))
                    }
                }
            }
        }
    }

    fun updateTurnArrow(
        style: Style,
        maneuverPoint: GeoPoint?,
        distanceToStepMeters: Int,
        hintSegmentIndex: Int = 0,
        maneuver: ManeuverKind? = null,
        nextManeuverPoint: GeoPoint? = null,
        nextManeuver: ManeuverKind? = null,
        showNextTurnArrow: Boolean = false
    ) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            if (maneuverPoint == null && st.lastTurnArrowSig == "empty" && st.lastNextTurnArrowSig == "empty") return@runOnMainIfLoaded
            ensureLayers(style)
            val cache = st.routeCache
            val smoothedPoints = cache?.smoothedPoints.orEmpty()
            val rawPreMeters = computeEffectiveTurnArrowPreMeters(distanceToStepMeters)
            val quantizedPreMeters = if (rawPreMeters <= 0.0) {
                0.0
            } else {
                (kotlin.math.round(rawPreMeters / 2.0) * 2.0).coerceIn(3.0, 16.0)
            }
            val effectivePostMeters = computeEffectiveTurnArrowPostMetersForManeuver(maneuver)
            val maneuverAllowed = maneuver == null || ManeuverZoomPolicy.isJunctionManeuver(maneuver)
            val visuals = if (maneuverPoint == null || smoothedPoints.size < 2 || !maneuverAllowed || quantizedPreMeters <= 0.0) {
                TurnArrowVisuals(visible = false, opacity = 0f, headScale = TURN_ARROW_SCALE_MIN)
            } else {
                computeTurnArrowVisuals(
                    distanceToStepMeters = distanceToStepMeters,
                    currentlyVisible = st.lastTurnArrowVisible
                )
            }
            st.lastTurnArrowVisible = visuals.visible
            st.lastTurnArrowHeadLarge = visuals.visible && visuals.headScale >= 0.50

            // Secondary split preview arrow for back-to-back exits / ramp splits
            val nextLineSrc = style.getSourceAs<GeoJsonSource>(SRC_NEXT_TURN_ARROW_LINE)
            val nextHeadSrc = style.getSourceAs<GeoJsonSource>(SRC_NEXT_TURN_ARROW_HEAD)
            if (!showNextTurnArrow || nextManeuverPoint == null || !visuals.visible || smoothedPoints.size < 2) {
                if (st.lastNextTurnArrowSig != "empty") {
                    st.lastNextTurnArrowSig = "empty"
                    style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                    style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                    style.getLayerAs<SymbolLayer>(LYR_NEXT_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
                    nextLineSrc?.setGeoJson(emptyFeatureCollection)
                    nextHeadSrc?.setGeoJson(emptyFeatureCollection)
                }
            } else if (nextLineSrc != null && nextHeadSrc != null) {
                val nextSig = "${cache?.key}:${nextManeuver?.name}:${nextManeuverPoint.lat}:${nextManeuverPoint.lon}"
                if (nextSig != st.lastNextTurnArrowSig) {
                    val origToSmoothed = cache?.origToSmoothed
                    val mappedHint = if (origToSmoothed != null && origToSmoothed.isNotEmpty()) {
                        origToSmoothed[hintSegmentIndex.coerceIn(0, origToSmoothed.lastIndex)]
                    } else hintSegmentIndex
                    val clampedHint = mappedHint.coerceIn(0, (smoothedPoints.size - 2).coerceAtLeast(0))
                    val nextGeom = computeTurnArrowGeometry(
                        routePoints = smoothedPoints,
                        maneuverPoint = nextManeuverPoint,
                        hintSegmentIndex = clampedHint,
                        preMeters = 10.0,
                        postMeters = computeEffectiveTurnArrowPostMetersForManeuver(nextManeuver)
                    )
                    if (nextGeom != null && (nextManeuver == null || shouldDisplayTurnArrowForGeometry(nextManeuver, nextGeom.stemPoints))) {
                        st.lastNextTurnArrowSig = nextSig
                        nextLineSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(nextGeom.stemPoints.map { Point.fromLngLat(it.lon, it.lat) })))
                        val nextHeadFeat = Feature.fromGeometry(Point.fromLngLat(nextGeom.tipPoint.lon, nextGeom.tipPoint.lat)).apply {
                            addNumberProperty("bearing", nextGeom.exitBearing)
                            addNumberProperty("scale", 0.32)
                        }
                        nextHeadSrc.setGeoJson(nextHeadFeat)
                        val alpha = (visuals.opacity * 0.85f).coerceIn(0f, 0.85f)
                        style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(TURN_ARROW_SHADOW_MAX_OPACITY * alpha))
                        style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_LINE)?.setProperties(lineOpacity(alpha))
                        style.getLayerAs<SymbolLayer>(LYR_NEXT_TURN_ARROW_HEAD)?.setProperties(iconOpacity(alpha))
                    } else if (st.lastNextTurnArrowSig != "empty") {
                        st.lastNextTurnArrowSig = "empty"
                        style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                        style.getLayerAs<LineLayer>(LYR_NEXT_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                        style.getLayerAs<SymbolLayer>(LYR_NEXT_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
                        nextLineSrc.setGeoJson(emptyFeatureCollection)
                        nextHeadSrc.setGeoJson(emptyFeatureCollection)
                    }
                }
            }

            val lineSrc = style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_LINE) ?: return@runOnMainIfLoaded
            val headSrc = style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_HEAD) ?: return@runOnMainIfLoaded
            if (!visuals.visible || maneuverPoint == null) {
                if (st.lastTurnArrowSig != "empty") {
                    st.lastTurnArrowSig = "empty"
                    st.lastTurnArrowGeomSig = ""
                    st.lastTurnArrowGeom = null
                    st.lastTurnArrowOpacityBucket = 0
                    st.lastTurnArrowScaleBucket = -1
                    style.getLayerAs<LineLayer>(LYR_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                    style.getLayerAs<LineLayer>(LYR_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                    style.getLayerAs<SymbolLayer>(LYR_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
                    lineSrc.setGeoJson(emptyFeatureCollection)
                    headSrc.setGeoJson(emptyFeatureCollection)
                }
                return@runOnMainIfLoaded
            }

            // Quantize smooth visual steps so MapLibre GPU transitions glide without spamming JNI
            val opacityBucket = kotlin.math.round(visuals.opacity * 50f).toInt().coerceIn(0, 50)
            val scaleBucket = kotlin.math.round(visuals.headScale * 100.0).toInt()
            val quantizedOpacity = opacityBucket / 50f
            val quantizedScale = scaleBucket / 100.0

            // Include quantized approach tail length so the tail shrinks cleanly ahead of the car.
            val geomSig = "${cache?.key}:${maneuver?.name}:${maneuverPoint.lat}:${maneuverPoint.lon}:${quantizedPreMeters.toInt()}"
            val fullSig = "$geomSig:$opacityBucket:$scaleBucket"
            if (fullSig == st.lastTurnArrowSig) return@runOnMainIfLoaded
            st.lastTurnArrowSig = fullSig

            val geomChanged = geomSig != st.lastTurnArrowGeomSig || st.lastTurnArrowGeom == null
            val geom = if (geomChanged) {
                val origToSmoothed = cache?.origToSmoothed
                val mappedHint = if (origToSmoothed != null && origToSmoothed.isNotEmpty()) {
                    origToSmoothed[hintSegmentIndex.coerceIn(0, origToSmoothed.lastIndex)]
                } else {
                    hintSegmentIndex
                }
                val clampedHint = mappedHint.coerceIn(0, (smoothedPoints.size - 2).coerceAtLeast(0))
                computeTurnArrowGeometry(
                    routePoints = smoothedPoints,
                    maneuverPoint = maneuverPoint,
                    hintSegmentIndex = clampedHint,
                    preMeters = quantizedPreMeters,
                    postMeters = effectivePostMeters
                )
            } else {
                st.lastTurnArrowGeom
            }

            if (geom == null || (maneuver != null && !shouldDisplayTurnArrowForGeometry(maneuver, geom.stemPoints))) {
                st.lastTurnArrowSig = "empty"
                st.lastTurnArrowGeomSig = ""
                st.lastTurnArrowGeom = null
                st.lastTurnArrowOpacityBucket = 0
                st.lastTurnArrowScaleBucket = -1
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                style.getLayerAs<SymbolLayer>(LYR_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
                lineSrc.setGeoJson(emptyFeatureCollection)
                headSrc.setGeoJson(emptyFeatureCollection)
                return@runOnMainIfLoaded
            }

            if (geomChanged) {
                st.lastTurnArrowGeomSig = geomSig
                st.lastTurnArrowGeom = geom
                val linePts = geom.stemPoints.map { Point.fromLngLat(it.lon, it.lat) }
                lineSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(linePts)))
            }
            if (geomChanged || scaleBucket != st.lastTurnArrowScaleBucket) {
                st.lastTurnArrowScaleBucket = scaleBucket
                val headFeat = Feature.fromGeometry(Point.fromLngLat(geom.tipPoint.lon, geom.tipPoint.lat)).apply {
                    addNumberProperty("bearing", geom.exitBearing)
                    addNumberProperty("scale", quantizedScale)
                }
                headSrc.setGeoJson(headFeat)
            }
            if (opacityBucket != st.lastTurnArrowOpacityBucket) {
                st.lastTurnArrowOpacityBucket = opacityBucket
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_SHADOW)?.setProperties(
                    lineOpacity(TURN_ARROW_SHADOW_MAX_OPACITY * quantizedOpacity)
                )
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_LINE)?.setProperties(
                    lineOpacity(quantizedOpacity)
                )
                style.getLayerAs<SymbolLayer>(LYR_TURN_ARROW_HEAD)?.setProperties(
                    iconOpacity(quantizedOpacity)
                )
            }
        }
    }

    fun updateAlternativeEtaPills(
        style: Style,
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        isDark: Boolean,
        activeTraversedIndex: Int = 0,
        isNavigating: Boolean = false,
        snappedPoint: GeoPoint? = null,
        activeRemainingTimeSeconds: Int? = null,
        formatEta: (RoutePlan, Int, Boolean) -> String
    ) {
        if (!style.isFullyLoaded) return
        val st = stateFor(style)
        if (alternatives.size <= 1) {
            if (st.lastAltPillsSig == "empty") return
            st.lastAltPillsSig = "empty"
            st.lastAltPillsCheapSig = "empty"
            st.etaPillJob?.cancel()
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ETA_PILLS)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_FORK_DOTS)?.setGeoJson(emptyFeatureCollection)
            }
            return
        }
        val forkBucket = if (isNavigating) activeTraversedIndex / 2 else 0
        val remBucket = activeRemainingTimeSeconds?.let { it / 15 } ?: -1
        val cheapBuilder = StringBuilder(64)
            .append(selectedIndex).append('|')
            .append(isDark).append('|')
            .append(isNavigating).append('|')
            .append(forkBucket).append('|')
            .append(remBucket).append('|')
            .append(alternatives.size)
        for (alt in alternatives) {
            cheapBuilder.append('|').append(alt.travelTimeSeconds).append(':').append(alt.lengthMeters)
        }
        val cheapSig = cheapBuilder.toString()
        if (cheapSig == st.lastAltPillsCheapSig) return
        st.lastAltPillsCheapSig = cheapSig

        val labels = alternatives.mapIndexed { idx, alt -> formatEta(alt, idx, idx == selectedIndex) }
        val sig = "$cheapSig|${labels.joinToString("|")}"
        if (sig == st.lastAltPillsSig) return
        st.lastAltPillsSig = sig

        val activeRoutePts = alternatives.getOrNull(selectedIndex)?.points
        val activeTravelSec = alternatives.getOrNull(selectedIndex)?.travelTimeSeconds
        st.etaPillJob?.cancel()
        st.etaPillJob = computeScope.launch {
            data class PillEntry(
                val idx: Int,
                val pillAnchor: GeoPoint,
                val forkPoint: GeoPoint?,
                val label: String,
                val branchSide: AlternativeRoutePolicy.ForkBranchSide?,
                val isFaster: Boolean,
                val deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone,
                val pillOpacity: Float,
                val dotOpacity: Float
            )
            val entries = ArrayList<PillEntry>(alternatives.size)
            alternatives.forEachIndexed { idx, alt ->
                // During active navigation, hide the redundant "Fastest" label on the active route
                // so only actionable alternative Fork Gate Badges appear on screen.
                if (isNavigating && idx == selectedIndex) return@forEachIndexed
                if (idx != selectedIndex && !activeRoutePts.isNullOrEmpty()) {
                    val clipped = AlternativeRoutePolicy.clipAltRouteFromFork(
                        altPoints = alt.points,
                        activePoints = activeRoutePts,
                        activeTraversedIndex = if (isNavigating) activeTraversedIndex else 0,
                        snappedPoint = snappedPoint
                    ) ?: return@forEachIndexed
                    val gate = clipped.gate
                    val deltaSec = if (isNavigating && activeRemainingTimeSeconds != null) {
                        AlternativeRoutePolicy.computeAltDeltaSeconds(
                            alt = alt,
                            activeRemainingSeconds = activeRemainingTimeSeconds,
                            snappedLocation = snappedPoint,
                            isNavigating = true
                        )
                    } else {
                        alt.travelTimeSeconds - (activeTravelSec ?: alt.travelTimeSeconds)
                    }
                    val effectiveAltTravel = (activeTravelSec ?: alt.travelTimeSeconds) + deltaSec
                    val emphasis = AlternativeRoutePolicy.classifyAltRouteEmphasis(
                        altTravelSeconds = effectiveAltTravel,
                        activeTravelSeconds = activeTravelSec ?: alt.travelTimeSeconds
                    )
                    val previewSafeAnchor = if (!isNavigating && alt.points.size >= 2) {
                        val minDistFromOriginM = maxOf(120.0, alt.lengthMeters * clampRouteCalloutFraction(0.0) * 0.6)
                        if (GeoMath.distanceMeters(gate.pillAnchor, alt.points.first()) < minDistFromOriginM) {
                            val otherPts = alternatives.mapIndexedNotNull { oIdx, other ->
                                if (oIdx == idx) null else other.points
                            }
                            pickEtaPillAnchor(alt.points, otherPts) ?: gate.pillAnchor
                        } else {
                            gate.pillAnchor
                        }
                    } else {
                        gate.pillAnchor
                    }
                    entries.add(
                        PillEntry(
                            idx = idx,
                            pillAnchor = previewSafeAnchor,
                            forkPoint = gate.forkPoint,
                            label = labels[idx],
                            branchSide = gate.branchSide,
                            isFaster = emphasis.isFaster,
                            deltaTone = emphasis.deltaTone,
                            pillOpacity = emphasis.pillOpacity,
                            dotOpacity = emphasis.lineOpacity
                        )
                    )
                } else {
                    val otherPts = alternatives.mapIndexedNotNull { oIdx, other ->
                        if (oIdx == idx) null else other.points
                    }
                    val anchor = pickEtaPillAnchor(alt.points, otherPts) ?: return@forEachIndexed
                    entries.add(
                        PillEntry(
                            idx = idx,
                            pillAnchor = anchor,
                            forkPoint = null,
                            label = labels[idx],
                            branchSide = null,
                            isFaster = false,
                            deltaTone = AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER,
                            pillOpacity = 1.0f,
                            dotOpacity = 1.0f
                        )
                    )
                }
            }
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                val pillSrc = style.getSourceAs<GeoJsonSource>(SRC_ALT_ETA_PILLS) ?: return@runOnMainIfLoaded
                val dotSrc = style.getSourceAs<GeoJsonSource>(SRC_ALT_FORK_DOTS)
                val pillFeatures = ArrayList<Feature>(entries.size)
                val dotFeatures = ArrayList<Feature>(entries.size)
                for (entry in entries) {
                    val isSelected = entry.idx == selectedIndex
                    val imgId = "sahl-eta-pill-${entry.idx}"
                    val sideTag = entry.branchSide?.name ?: "NONE"
                    val cacheKey = "fg:${entry.label}:$isSelected:$isDark:${entry.deltaTone.name}:$sideTag"
                    val bmp = etaPillCache.get(cacheKey)?.takeUnless { it.isRecycled }
                        ?: createForkGatePillBitmap(
                            label = entry.label,
                            isSelected = isSelected,
                            isDark = isDark,
                            isFaster = entry.isFaster,
                            branchSide = entry.branchSide,
                            deltaTone = entry.deltaTone
                        ).also { etaPillCache.put(cacheKey, it) }
                    addImageIfValid(style, imgId, bmp)
                    pillFeatures.add(
                        Feature.fromGeometry(Point.fromLngLat(entry.pillAnchor.lon, entry.pillAnchor.lat)).apply {
                            addStringProperty("icon", imgId)
                            addNumberProperty("routeIndex", entry.idx)
                            addNumberProperty("opacity", entry.pillOpacity.toDouble())
                        }
                    )
                    val forkPt = entry.forkPoint
                    if (!isSelected && forkPt != null) {
                        val dotImgId = forkDotImageId(deltaTone = entry.deltaTone, isDark = isDark)
                        addImageIfValid(style, dotImgId, forkDotBitmap(deltaTone = entry.deltaTone, isDark = isDark))
                        dotFeatures.add(
                            Feature.fromGeometry(Point.fromLngLat(forkPt.lon, forkPt.lat)).apply {
                                addStringProperty("icon", dotImgId)
                                addNumberProperty("routeIndex", entry.idx)
                                addNumberProperty("opacity", entry.dotOpacity.toDouble())
                            }
                        )
                    }
                }
                pillSrc.setGeoJson(FeatureCollection.fromFeatures(pillFeatures))
                dotSrc?.setGeoJson(FeatureCollection.fromFeatures(dotFeatures))
            }
        }
    }
}

