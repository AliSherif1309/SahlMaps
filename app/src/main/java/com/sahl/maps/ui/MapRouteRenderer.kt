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
    private const val SRC_ALT_ETA_PILLS = "sahl-alt-eta-pills-src"
    private const val SRC_INCIDENTS = "sahl-incidents-src"
    private const val SRC_REPORTS = "sahl-reports-src"
    private const val SRC_CAMERAS = "sahl-cameras-src"
    private const val SRC_TRAFFIC_SIGNALS = "sahl-traffic-signals-src"
    private const val SRC_SPEED_BUMPS = "sahl-speed-bumps-src"
    private const val SRC_SAVED_PINS = "sahl-saved-pins-src"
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
    const val LYR_ALT_ETA_PILLS = "sahl-alt-eta-pills"
    const val LYR_INCIDENTS = "sahl-incidents"
    const val LYR_REPORTS = "sahl-reports"
    const val LYR_CAMERAS = "sahl-cameras"
    const val LYR_TRAFFIC_SIGNALS = "sahl-traffic-signals"
    internal const val TRAFFIC_SIGNAL_MIN_ZOOM = 15.2f
    const val LYR_SPEED_BUMPS = "sahl-speed-bumps"
    internal const val SPEED_BUMP_MIN_ZOOM = 15.0f
    private const val LYR_SAVED_PINS = "sahl-saved-pins"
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
        LYR_ALT_FORK_DOT,
        LYR_ALT_ETA_PILLS
    )
    internal val ROUTE_TRAFFIC_LAYER_IDS: List<String> = listOf(
        LYR_ROUTE_MOD,
        LYR_ROUTE_SLOW,
        LYR_ROUTE_HEAVY
    )
    private val ROUTE_ABOVE_TRAFFIC_ANCHOR_IDS: List<String> = listOf(
        LYR_ROUTE_SHEEN,
        LYR_ROUTE_CHEVRONS,
        LYR_TURN_ARROW_SHADOW,
        LYR_TURN_ARROW_LINE,
        LYR_TURN_ARROW_HEAD,
        LYR_USER_HALO,
        LYR_USER_CONE,
        LYR_USER_SHADOW,
        LYR_USER_CHEVRON
    )
    private val TURN_AND_PUCK_LAYER_IDS: List<String> = listOf(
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

    internal fun isBaseGeometryOrTrafficLayer(layer: StyleLayerDescriptor): Boolean {
        val id = layer.id.lowercase(java.util.Locale.ROOT)
        if (id == SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID) return true
        if (id.startsWith("sahl-")) return false
        if (!layer.isSymbol) return true
        val looksLikeLabel = id.contains("label") ||
            id.contains("shield") ||
            id.contains("poi") ||
            id.contains("place") ||
            id.contains("name") ||
            id.contains("text")
        if (looksLikeLabel) return false
        return id.contains("oneway") ||
            id.contains("arrow") ||
            id.contains("traffic") ||
            id.contains("flow") ||
            id.contains("road") ||
            id.contains("building") ||
            id.contains("bridge") ||
            id.contains("tunnel")
    }

    /**
     * Resolves the first top-of-stack non-Sahl label layer strictly ABOVE all TomTom Vector &
     * OpenFreeMap road, building (2D/3D), and traffic layers. Returns `null` if no base label
     * layer exists above the last road/building/traffic layer (e.g. TomTom traffic sits at top).
     */
    internal fun resolveRouteStackAnchor(layers: List<StyleLayerDescriptor>): String? {
        val lastBaseGeomIdx = layers.indexOfLast { isBaseGeometryOrTrafficLayer(it) }
        val candidatesAfter = layers
            .drop(lastBaseGeomIdx + 1)
            .filter { layer ->
                layer.isSymbol &&
                    !layer.id.startsWith("sahl-") &&
                    !isBaseGeometryOrTrafficLayer(layer)
            }
        if (candidatesAfter.isEmpty()) return null
        val preferred = listOf("poi-landmarks", "highway-shields", "road-labels")
        for (pref in preferred) {
            if (candidatesAfter.any { it.id == pref }) return pref
        }
        return candidatesAfter.first().id
    }

    /**
     * Pure z-order planner ensuring the Sahl alternative-route group
     * ([LYR_ALT_ROUTES_CASING], [LYR_ALT_ROUTES], [LYR_ALT_FORK_DOT], [LYR_ALT_ETA_PILLS])
     * is ALWAYS ordered strictly ABOVE all TomTom Vector & OpenFreeMap road/building/traffic
     * layers and IMMEDIATELY below [LYR_ROUTE_CASING].
     */
    internal fun resolveAltRouteLayerPlacement(layers: List<StyleLayerDescriptor>): AltRouteLayerPlacement {
        val lastBaseGeomIdx = layers.indexOfLast { isBaseGeometryOrTrafficLayer(it) }
        val activeCasingIdx = layers.indexOfFirst { it.id == LYR_ROUTE_CASING }
        val activeBuried = activeCasingIdx in 0..lastBaseGeomIdx
        val altIndices = ALT_ROUTE_LAYER_IDS.map { targetId -> layers.indexOfFirst { it.id == targetId } }
        val allPresent = altIndices.all { it >= 0 }
        val consecutiveOrder = allPresent &&
            (0 until altIndices.lastIndex).all { i -> altIndices[i] + 1 == altIndices[i + 1] }
        val aboveAllBaseGeom = allPresent && altIndices.first() > lastBaseGeomIdx

        val anchor = resolveRouteStackAnchor(layers)
        if (activeBuried) {
            return AltRouteLayerPlacement(
                alreadyOptimal = false,
                belowLayerId = anchor,
                activeRouteNeedsRelift = true
            )
        }
        val immediatelyBelowActiveCasing = if (activeCasingIdx >= 0) {
            allPresent && altIndices.last() + 1 == activeCasingIdx
        } else {
            true
        }
        val optimal = consecutiveOrder && aboveAllBaseGeom && immediatelyBelowActiveCasing
        val targetBelow = if (activeCasingIdx >= 0) LYR_ROUTE_CASING else anchor
        return AltRouteLayerPlacement(
            alreadyOptimal = optimal,
            belowLayerId = targetBelow,
            activeRouteNeedsRelift = false
        )
    }

    internal data class RouteTrafficLayerPlacement(
        val alreadyOptimal: Boolean,
        val belowLayerId: String?,
        val aboveLayerId: String?,
        val activeRouteNeedsReorder: Boolean
    )

    /**
     * Pure z-order planner ensuring active route traffic bands ([LYR_ROUTE_MOD],
     * [LYR_ROUTE_SLOW], [LYR_ROUTE_HEAVY]) are ALWAYS ordered strictly ABOVE
     * [LYR_ROUTE_CLEAR] (emerald active route line) in ascending severity order
     * (`MOD < SLOW < HEAVY`) and strictly BELOW turn arrows & the navigation puck.
     */
    internal fun resolveRouteTrafficLayerPlacement(layerIds: List<String>): RouteTrafficLayerPlacement {
        val clearIdx = layerIds.indexOf(LYR_ROUTE_CLEAR)
        val modIdx = layerIds.indexOf(LYR_ROUTE_MOD)
        val slowIdx = layerIds.indexOf(LYR_ROUTE_SLOW)
        val heavyIdx = layerIds.indexOf(LYR_ROUTE_HEAVY)
        val firstTurnOrPuckIdx = TURN_AND_PUCK_LAYER_IDS
            .map { layerIds.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull() ?: Int.MAX_VALUE
        val firstTurnOrPuckId = if (firstTurnOrPuckIdx < layerIds.size) layerIds[firstTurnOrPuckIdx] else null

        if (clearIdx >= 0 && clearIdx > firstTurnOrPuckIdx) {
            return RouteTrafficLayerPlacement(
                alreadyOptimal = false,
                belowLayerId = firstTurnOrPuckId,
                aboveLayerId = null,
                activeRouteNeedsReorder = true
            )
        }

        val allPresent = modIdx >= 0 && slowIdx >= 0 && heavyIdx >= 0
        val strictlyAboveClear = clearIdx >= 0 && modIdx > clearIdx
        val ascendingSeverity = allPresent && modIdx < slowIdx && slowIdx < heavyIdx
        val strictlyBelowTurnAndPuck = allPresent && heavyIdx < firstTurnOrPuckIdx

        val anchorAboveClear = if (clearIdx >= 0) {
            ROUTE_ABOVE_TRAFFIC_ANCHOR_IDS
                .map { id -> id to layerIds.indexOf(id) }
                .filter { (_, idx) -> idx > clearIdx }
                .minByOrNull { (_, idx) -> idx }
                ?.first
        } else {
            firstTurnOrPuckId
        }
        val anchorIdx = anchorAboveClear?.let { layerIds.indexOf(it) } ?: Int.MAX_VALUE
        val belowAnchor = allPresent && heavyIdx < anchorIdx

        val optimal = allPresent && strictlyAboveClear && ascendingSeverity && strictlyBelowTurnAndPuck && belowAnchor
        return RouteTrafficLayerPlacement(
            alreadyOptimal = optimal,
            belowLayerId = anchorAboveClear,
            aboveLayerId = if (clearIdx >= 0) LYR_ROUTE_CLEAR else null,
            activeRouteNeedsReorder = false
        )
    }

    internal data class CameraLayerPlacement(
        val alreadyOptimal: Boolean,
        val belowLayerId: String?
    )

    /**
     * Pure z-order planner ensuring [LYR_CAMERAS] always sits above all base map, road, label,
     * 3D building, traffic, route, incident, report, and pin layers — strictly just below the
     * navigation puck layers ([PUCK_LAYER_IDS]) or at the very top if no puck layer exists yet.
     */
    internal fun resolveCameraLayerPlacement(layerIds: List<String>): CameraLayerPlacement {
        val puckAnchor = layerIds.firstOrNull { it in PUCK_LAYER_IDS }
        val camIdx = layerIds.indexOf(LYR_CAMERAS)
        if (camIdx < 0) {
            return CameraLayerPlacement(alreadyOptimal = false, belowLayerId = puckAnchor)
        }
        if (puckAnchor == null) {
            return CameraLayerPlacement(alreadyOptimal = (camIdx == layerIds.lastIndex), belowLayerId = null)
        }
        val puckIdx = layerIds.indexOf(puckAnchor)
        val hasNonPuckAbove = ((camIdx + 1) until layerIds.size).any { idx ->
            layerIds[idx] !in PUCK_LAYER_IDS
        }
        val optimal = !hasNonPuckAbove && camIdx < puckIdx
        return CameraLayerPlacement(alreadyOptimal = optimal, belowLayerId = puckAnchor)
    }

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
    private var currentVehiclePuckStyle: com.sahl.maps.data.VehiclePuckStyle = com.sahl.maps.data.VehiclePuckStyle.PEARL_WHITE
    private var currentPuckIsCarSurface: Boolean = false
    private var currentPuckIsNavigating: Boolean = false
    private var currentPuckSizeScale: Float = 1.0f
    private var currentCameraIconScale: Float = com.sahl.maps.data.MapsPrefs.DEFAULT_CAMERA_ICON_SCALE
    private var useStudioVehiclePuck: Boolean = true
    private var currentAvatarStyle: NavAvatarStyle = NavAvatarStyle.FLOATING_ARROW_3D
    private var currentAvatarColor: NavAvatarColor = NavAvatarColor.PEARL_WHITE
    private var droppedPinAnimator: ValueAnimator? = null

    internal fun cameraIconZoomStops(scale: Float): List<Pair<Int, Float>> {
        val clamped = com.sahl.maps.data.MapsPrefs.clampCameraIconScale(scale)
        return CAMERA_BASE_ZOOM_STOPS.map { (zoom, baseSize) ->
            zoom to (baseSize * clamped)
        }
    }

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
    ): List<RouteTrafficSpan> {
        if (rawSections.isEmpty() || origToSmoothed.isEmpty() || smoothedSize < 2) return emptyList()
        val maxOrigIdx = origToSmoothed.lastIndex
        val maxSmoothIdx = smoothedSize - 1
        return rawSections.mapNotNull { sec ->
            if (sec.level == CongestionLevel.CLEAR) return@mapNotNull null
            val sRaw = sec.startPointIndex.coerceIn(0, maxOrigIdx)
            val eRaw = sec.endPointIndex.coerceIn(sRaw, maxOrigIdx)
            val sSmooth = origToSmoothed[sRaw].coerceIn(0, maxSmoothIdx)
            val eSmooth = origToSmoothed[eRaw].coerceIn(sSmooth, maxSmoothIdx)
            if (eSmooth - sSmooth < 1) null else RouteTrafficSpan(sSmooth, eSmooth, sec.level)
        }
    }

    internal fun buildTrimmedTrafficBands(
        smoothedPoints: List<GeoPoint>,
        trafficSections: List<RouteTrafficSpan>,
        splitSegmentIndex: Int,
        splitPoint: GeoPoint?
    ): TrimmedTrafficBands {
        if (smoothedPoints.size < 2 || trafficSections.isEmpty()) {
            return TrimmedTrafficBands(emptyList(), emptyList(), emptyList(), "")
        }
        val maxIdx = smoothedPoints.lastIndex
        val clampedSplit = splitSegmentIndex.coerceIn(0, maxIdx)
        val modList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val slowList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val heavyList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val sigBuilder = StringBuilder()

        for (sec in trafficSections) {
            val segGeo = if (splitPoint != null) {
                sliceTrafficSegment(smoothedPoints, sec.startIdx, sec.endIdx, clampedSplit, splitPoint)
            } else {
                val start = sec.startIdx.coerceIn(clampedSplit, maxIdx)
                val end = sec.endIdx.coerceIn(start, maxIdx)
                if (end - start >= 1) smoothedPoints.subList(start, end + 1) else null
            }
            if (segGeo != null && segGeo.size >= 2) {
                val activeStart = if (sec.startIdx <= clampedSplit) clampedSplit else sec.startIdx
                sigBuilder.append(sec.level.ordinal).append(':').append(activeStart).append('-').append(sec.endIdx).append(';')
                when (sec.level) {
                    CongestionLevel.MODERATE -> modList.add(segGeo)
                    CongestionLevel.SLOW -> slowList.add(segGeo)
                    CongestionLevel.HEAVY -> heavyList.add(segGeo)
                    CongestionLevel.CLEAR -> Unit
                }
            }
        }
        return TrimmedTrafficBands(
            moderate = modList,
            slow = slowList,
            heavy = heavyList,
            signature = sigBuilder.toString()
        )
    }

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
        var lastStructuralTrimTimeMs: Long = 0L
        var lastTrafficSig: String = ""
        var lastPuckConfigSig: String = ""
        val vehicleAtlasTracker: VehicleAtlasTracker = VehicleAtlasTracker()
        var activeTurntableStyle: com.sahl.maps.data.VehiclePuckStyle? = null
        var lastVehicle3DMode: Boolean? = null
        var lastVehicleAtlasIconId: String = ""
        var lastUserPoint: GeoPoint? = null
        var lastUserBearingDeg: Float = 0f
        var lastUserAccuracyM: Float = 15f
        var lastUserHaloPulse: Float = 1f
        var lastIncidentsSig: Int = 0
        var lastReportsSig: Int = 0
        var lastCamerasSig: Long = Long.MIN_VALUE
        var lastTrafficSignalsSig: Long = Long.MIN_VALUE
        var lastSpeedBumpsSig: Long = Long.MIN_VALUE
        var camerasVisible: Boolean = true
        var cameraIconScale: Float = currentCameraIconScale
        val registeredCameraIcons: MutableSet<String> = HashSet()
        var lastSavedPinsSig: Int = 0
        var lastRouteThemeIsDark: Boolean? = null
        var lastAltPillsSig: String = ""
        var lastTurnArrowSig: String = ""
        var lastTurnArrowGeomSig: String = ""
        var lastTurnArrowGeom: TurnArrowGeometry? = null
        var lastTurnArrowVisible: Boolean = false
        var lastTurnArrowHeadLarge: Boolean = false
        var lastTurnArrowOpacityBucket: Int = -1
        var lastTurnArrowScaleBucket: Int = -1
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
    ): List<TrafficGradientSpan> {
        if (cumulativeDistances.size < 2 || trafficSections.isEmpty()) return emptyList()
        val totalLen = cumulativeDistances.last()
        val remainingLen = (totalLen - baseStartAlongM).coerceAtLeast(1.0)
        val maxIdx = cumulativeDistances.lastIndex
        val out = ArrayList<TrafficGradientSpan>(trafficSections.size)
        for (sec in trafficSections) {
            if (sec.level == CongestionLevel.CLEAR) continue
            val sDist = cumulativeDistances[sec.startIdx.coerceIn(0, maxIdx)]
            val eDist = cumulativeDistances[sec.endIdx.coerceIn(0, maxIdx)]
            if (eDist <= baseStartAlongM) continue
            val sFrac = ((sDist - baseStartAlongM) / remainingLen).coerceIn(0.0, 1.0)
            val eFrac = ((eDist - baseStartAlongM) / remainingLen).coerceIn(sFrac, 1.0)
            if (eFrac - sFrac >= 0.0002) {
                out.add(TrafficGradientSpan(sFrac, eFrac, sec.level))
            }
        }
        return out
    }

    internal const val ROUTE_BEHIND_PUCK_ANCHOR_M = 1.5

    internal data class PassedRouteGradientStops(
        val puckFrac: Double,
        val transparentEndFrac: Double,
        val solidStartFrac: Double
    )

    /**
     * Computes `line-progress` transition stops strictly relative to the currently uploaded
     * `LineString` length ([currentLineLengthM]), guaranteeing the transparent->solid transition
     * ALWAYS finishes AT OR BEHIND [puckFrac] (`transparentEndFrac < solidStartFrac <= puckFrac`)
     * so the route never erases ahead of the puck on long 20+ km routes.
     */
    internal fun computePassedRouteGradientStops(
        puckAlongM: Double,
        trimmedBaseAlongM: Double,
        currentLineLengthM: Double,
        behindFeatherMeters: Double = ROUTE_BEHIND_PUCK_ANCHOR_M
    ): PassedRouteGradientStops {
        val safeLen = currentLineLengthM.coerceAtLeast(1.0)
        val puckFrac = ((puckAlongM - trimmedBaseAlongM) / safeLen).coerceIn(0.0, 0.9998)
        val featherFrac = (behindFeatherMeters.coerceAtLeast(0.0) / safeLen).coerceIn(1e-6, 0.0005)
        if (puckFrac <= featherFrac) {
            return PassedRouteGradientStops(
                puckFrac = puckFrac,
                transparentEndFrac = 0.0,
                solidStartFrac = 0.0
            )
        }
        return PassedRouteGradientStops(
            puckFrac = puckFrac,
            transparentEndFrac = (puckFrac - featherFrac).coerceAtLeast(0.0),
            solidStartFrac = puckFrac
        )
    }

    /**
     * Builds a MapLibre `line-gradient` expression with strictly ascending stops in 0.0..1.0
     * rendering traversed route 0..progressFrac transparent (strictly ending AT OR BEHIND
     * [progressFrac] using [routeLengthMeters] when provided) and remaining route colored
     * by 4-band traffic severity (preserving clear emerald + moderate/slow/heavy traffic bands).
     */
    internal fun buildRouteGradientExpression(
        progressFrac: Double,
        trafficSpans: List<TrafficGradientSpan>,
        clearColorHex: String = NIGHT_ROUTE_CLEAR_COLOR,
        isDark: Boolean = true,
        routeLengthMeters: Double = Double.NaN
    ): Expression {
        val p = progressFrac.coerceIn(0.0, 0.9998)
        val featherFrac = if (routeLengthMeters.isFinite() && routeLengthMeters > 1.0) {
            (ROUTE_BEHIND_PUCK_ANCHOR_M / routeLengthMeters).coerceIn(1e-6, 0.0005)
        } else {
            0.00005
        }
        val (modHex, slowHex, heavyHex) = routeTrafficColors(isDark)
        val stops = ArrayList<Pair<Double, Expression>>()
        val transparent = Expression.rgba(0, 0, 0, 0.0)
        fun colorExpr(hex: String): Expression {
            val c = Color.parseColor(hex)
            return Expression.rgba(Color.red(c), Color.green(c), Color.blue(c), 1.0)
        }
        fun colorForLevel(level: CongestionLevel): Expression = when (level) {
            CongestionLevel.MODERATE -> colorExpr(modHex)
            CongestionLevel.SLOW -> colorExpr(slowHex)
            CongestionLevel.HEAVY -> colorExpr(heavyHex)
            CongestionLevel.CLEAR -> colorExpr(clearColorHex)
        }
        fun addStop(pos: Double, expr: Expression) {
            val clamped = pos.coerceIn(0.0, 1.0)
            val last = stops.lastOrNull()?.first ?: -1.0
            val safe = if (clamped <= last) (last + 0.000001).coerceAtMost(1.0) else clamped
            if (safe > last) stops.add(safe to expr)
        }

        val clearExpr = colorExpr(clearColorHex)
        val sortedSpans = trafficSpans
            .filter { it.level != CongestionLevel.CLEAR && it.endFrac > p + 0.0001 }
            .sortedBy { it.startFrac }

        // If the current progress sits directly inside a traffic span, transition straight from
        // transparent to that traffic band color with zero emerald flash at the vehicle bumper.
        val activeAtP = sortedSpans.firstOrNull { it.startFrac <= p + 0.0001 && it.endFrac > p + 0.0001 }
        val startExpr = activeAtP?.let { colorForLevel(it.level) } ?: clearExpr

        val hasTransparentPrefix = p > maxOf(0.0001, featherFrac)
        if (hasTransparentPrefix) {
            addStop(0.0, transparent)
            addStop((p - featherFrac).coerceAtLeast(0.000001), transparent)
            addStop(p, startExpr)
        } else {
            addStop(0.0, startExpr)
        }

        var cursor = if (hasTransparentPrefix) p else 0.0
        for (span in sortedSpans) {
            val s = maxOf(span.startFrac, cursor)
            val e = span.endFrac.coerceIn(s, 1.0)
            if (e - s < 0.0002) continue
            val cExpr = colorForLevel(span.level)
            if (s > cursor + 0.00015) {
                addStop((s - 0.00005).coerceAtLeast(cursor + 0.00001), clearExpr)
            }
            addStop(s, cExpr)
            addStop(e, cExpr)
            cursor = e
            if (e < 0.9997) {
                addStop((e + 0.0001).coerceAtMost(1.0), clearExpr)
            }
        }
        if (stops.size < 2 || stops.last().first < 1.0) {
            addStop(1.0, clearExpr)
        }
        val exprStops = stops.map { (pos, col) -> Expression.stop(pos, col) }.toTypedArray()
        return Expression.interpolate(Expression.linear(), Expression.lineProgress(), *exprStops)
    }

    /**
     * Builds a single-color GPU trim `line-gradient` expression (0..progressFrac transparent,
     * progressFrac..1.0 solid [colorHex] at [alpha]) for route casing, shadow, glow, and sheen.
     */
    internal fun buildSolidTrimGradientExpression(
        progressFrac: Double,
        colorHex: String,
        alpha: Double = 1.0,
        routeLengthMeters: Double = Double.NaN
    ): Expression {
        val p = progressFrac.coerceIn(0.0, 0.9998)
        val featherFrac = if (routeLengthMeters.isFinite() && routeLengthMeters > 1.0) {
            (ROUTE_BEHIND_PUCK_ANCHOR_M / routeLengthMeters).coerceIn(1e-6, 0.0005)
        } else {
            0.00005
        }
        val c = Color.parseColor(colorHex)
        val solid = Expression.rgba(Color.red(c), Color.green(c), Color.blue(c), alpha.coerceIn(0.0, 1.0))
        val transparent = Expression.rgba(0, 0, 0, 0.0)
        return if (p > maxOf(0.0001, featherFrac)) {
            val pre = (p - featherFrac).coerceAtLeast(0.000001)
            Expression.interpolate(
                Expression.linear(),
                Expression.lineProgress(),
                Expression.stop(0.0, transparent),
                Expression.stop(pre, transparent),
                Expression.stop(p, solid),
                Expression.stop(1.0, solid)
            )
        } else {
            Expression.interpolate(
                Expression.linear(),
                Expression.lineProgress(),
                Expression.stop(0.0, solid),
                Expression.stop(1.0, solid)
            )
        }
    }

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

    internal const val MAX_SMOOTH_DEVIATION_M = 1.5
    private const val SMOOTH_PASS1_MAX_DEV_M = 1.15
    private const val SMOOTH_PASS2_MAX_DEV_M = 0.35

    private fun runClampedCornerRoundPass(
        points: List<GeoPoint>,
        maxDeviationM: Double
    ): SmoothedRoute {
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
            if (d1 >= 4.0 && d2 >= 4.0 && turnAbs in 10f..160f) {
                // Preserve tight roundabout radii AND sharp turns/ramps/slip roads without cutting off-road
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
        return SmoothedRoute(out, mapping)
    }

    /**
     * Display-only 2-pass clamped corner-rounding (Chaikin-style bevel smoothing) applied to sharp
     * interior vertices so the rendered route ribbon glides cleanly around curves and exits
     * while strictly guaranteeing every smoothed vertex stays within [MAX_SMOOTH_DEVIATION_M] (1.5m)
     * of the raw route polyline.
     */
    internal fun smoothRouteCorners(points: List<GeoPoint>): SmoothedRoute {
        if (points.size < 3) {
            return SmoothedRoute(points, IntArray(points.size) { it })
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
                if (distM > MAX_SMOOTH_DEVIATION_M && distM > 0.001) {
                    val ratio = MAX_SMOOTH_DEVIATION_M / distM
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
        return SmoothedRoute(guarded, combinedMapping)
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

    /**
     * Samples a continuous C1-smooth tangent bearing along [geom] at [distanceMeters] by taking
     * a sliding symmetric chord (`±lookWindowM/2`) on the 2-pass Chaikin-smoothed polyline.
     * Eliminates discrete `segmentBearings[segIdx]` heading kicks at polyline vertices.
     */
    internal fun sampleSplineTangentBearing(
        geom: com.sahl.maps.nav.PrecomputedRouteGeometry,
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

    internal fun computePredictiveBearing(
        currentPos: GeoPoint,
        fallbackBearing: Float,
        routePoints: List<GeoPoint>,
        hintSegmentIndex: Int,
        lookAheadMeters: Double = 32.0,
        distanceToNextStepMeters: Int = Int.MAX_VALUE
    ): Float {
        // Never pre-rotate toward an upcoming turn segment within 80m of a maneuver.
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

    internal fun cubicEaseOut(t: Double): Double {
        if (!t.isFinite()) return 1.0
        val u = t.coerceIn(0.0, 1.0)
        val inv = 1.0 - u
        return 1.0 - inv * inv * inv
    }

    internal fun interpolateCameraSwoop(
        from: CameraPose,
        to: CameraPose,
        progress: Double
    ): CameraPose {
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
        return CameraPose(
            target = GeoPoint(lat, lon),
            bearing = bearing,
            zoom = zoom,
            pitch = pitch
        )
    }

    /**
     * Fast circular damping for the navigation puck heading so vertex crossings on curves
     * and roundabouts glide cleanly instead of snapping discontinuously in one frame.
     */
    internal fun smoothPuckBearing(
        currentDeg: Float,
        targetDeg: Float,
        dtSec: Float,
        tauSec: Float = PUCK_BEARING_SMOOTH_TAU_SEC
    ): Float = smoothBearingCircular(currentDeg, targetDeg, dtSec, tauSec)

    /**
     * Blends the active puck bearing with a clamped fraction of the predictive ahead tangent
     * so the 3D camera sweeps smoothly into highway curves while respecting the 80m turn hold.
     */
    internal fun blendCurveCameraBearing(
        puckBearing: Float,
        predictiveBearing: Float,
        distanceToNextStepMeters: Int,
        blendWeight: Float = CURVE_LOOKAHEAD_BLEND_WEIGHT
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

    /**
     * Returns the heading for the navigation car puck. When actively navigating and snapped
     * onto the route polyline, locks the puck heading tightly to the active route segment
     * bearing so it never drifts or tilts relative to the route line.
     */
    internal fun resolveNavigationPuckBearing(
        rawBearing: Float,
        snappedSegmentBearing: Float?,
        isActiveNav: Boolean
    ): Float {
        if (isActiveNav && snappedSegmentBearing != null && snappedSegmentBearing.isFinite()) {
            return ((snappedSegmentBearing % 360f) + 360f) % 360f
        }
        return if (rawBearing.isFinite()) ((rawBearing % 360f) + 360f) % 360f else 0f
    }

    internal const val HIGHWAY_SPEED_THRESHOLD_KMH = 85f
    internal const val URBAN_SPEED_THRESHOLD_KMH = 35f
    internal const val JUNCTION_ZOOM_VISIBILITY_M = 250
    internal const val AUTO_ZOOM_DEADBAND = 0.08
    internal const val TURN_ARROW_VISIBILITY_M = 600

    internal fun navAdaptiveCamera(speedKmh: Float): Pair<Double, Double> {
        val s = (speedKmh.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 140f).toDouble()
        val zoom: Double
        val pitch: Double
        when {
            s < URBAN_SPEED_THRESHOLD_KMH -> {
                val t = s / URBAN_SPEED_THRESHOLD_KMH.toDouble()
                zoom = 17.6 - 0.5 * t
                pitch = 52.0 + 1.5 * t
            }
            s < HIGHWAY_SPEED_THRESHOLD_KMH -> {
                val t = (s - URBAN_SPEED_THRESHOLD_KMH) / (HIGHWAY_SPEED_THRESHOLD_KMH - URBAN_SPEED_THRESHOLD_KMH).toDouble()
                zoom = 17.1 - 0.9 * t
                pitch = 53.5 + 3.7 * t
            }
            else -> {
                val t = ((s - HIGHWAY_SPEED_THRESHOLD_KMH) / 45.0).coerceIn(0.0, 1.0)
                zoom = 16.2 - 0.6 * t
                pitch = 57.2 + 2.8 * t
            }
        }
        return zoom to pitch
    }

    internal fun navAdaptiveCamera(
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): Pair<Double, Double> {
        val (baseZoom, basePitch) = navAdaptiveCamera(speedKmh)
        val isTurn = com.sahl.maps.nav.ManeuverZoomPolicy.isJunctionManeuver(upcomingManeuver)
        if (!isTurn || distanceToNextStepMeters !in 0..com.sahl.maps.nav.ManeuverZoomPolicy.APPROACH_BIRDSEYE_START_M) {
            return baseZoom to basePitch
        }
        val birdsEye = com.sahl.maps.nav.ManeuverZoomPolicy.birdseyeFocus(distanceToNextStepMeters)
        val isRoundabout = upcomingManeuver == ManeuverKind.ROUNDABOUT
        val zoomIn = if (isRoundabout) {
            com.sahl.maps.nav.ManeuverZoomPolicy.ROUNDABOUT_NEAR_ZOOM_IN
        } else {
            com.sahl.maps.nav.ManeuverZoomPolicy.NEAR_ZOOM_IN
        }
        val targetZoom = (baseZoom + zoomIn).coerceIn(
            com.sahl.maps.nav.ManeuverZoomPolicy.APPROACH_BIRDSEYE_MIN_ZOOM,
            com.sahl.maps.nav.ManeuverZoomPolicy.APPROACH_BIRDSEYE_MAX_ZOOM
        )
        val targetPitch = if (isRoundabout) {
            com.sahl.maps.nav.ManeuverZoomPolicy.ROUNDABOUT_NEAR_TARGET_PITCH
        } else {
            com.sahl.maps.nav.ManeuverZoomPolicy.NEAR_TARGET_PITCH
        }
        val zoom = (baseZoom + (targetZoom - baseZoom) * birdsEye).coerceIn(
            com.sahl.maps.nav.ManeuverZoomPolicy.MIN_ZOOM,
            com.sahl.maps.nav.ManeuverZoomPolicy.MAX_ZOOM
        )
        val pitch = if (basePitch > targetPitch) {
            basePitch + (targetPitch - basePitch) * birdsEye
        } else {
            basePitch
        }
        return zoom to pitch
    }

    /**
     * Smoothly damps auto-zoom toward [targetZoom] while ignoring tiny fluctuations inside
     * [deadband] so camera zoom never hunts or jitters at speed/distance thresholds.
     */
    internal fun smoothZoomWithHysteresis(
        currentZoom: Double,
        targetZoom: Double,
        dtSec: Float,
        deadband: Double = AUTO_ZOOM_DEADBAND,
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

    internal const val TURN_ARROW_PRE_METERS = 28.0
    internal const val TURN_ARROW_POST_METERS = 32.0
    internal const val TURN_ARROW_EXIT_TANGENT_M = 9.0

    /**
     * Computes the exit tangent bearing over the final [tangentMeters] (default 9m, inside the
     * 8–10m sweet spot) of a turn-arrow stem so the arrowhead matches the exact exit trajectory
     * even when the final rounded polyline segment is very short.
     */
    internal fun computeExitTangentBearing(
        stem: List<GeoPoint>,
        fallbackBearing: Float,
        tangentMeters: Double = TURN_ARROW_EXIT_TANGENT_M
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
        return if (walked >= 0.1) {
            GeoMath.bearingDegrees(tailPoint, tip)
        } else {
            fallbackBearing
        }
    }

    internal fun computeTurnArrowGeometry(
        routePoints: List<GeoPoint>,
        maneuverPoint: GeoPoint,
        hintSegmentIndex: Int,
        preMeters: Double = TURN_ARROW_PRE_METERS,
        postMeters: Double = TURN_ARROW_POST_METERS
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
        val exitBearing = computeExitTangentBearing(stem, fallbackBearing, TURN_ARROW_EXIT_TANGENT_M)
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
            moveTo(48f, 10f)
            lineTo(84f, 76f)
            lineTo(48f, 61f)
            lineTo(12f, 76f)
            close()
        }
        // Subtle drop shadow for crisp lift above the route ribbon
        val shadow = Path(head).apply { offset(0f, 3.5f) }
        canvas.drawPath(shadow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        // Dark emerald-black outer casing matching the turn-arrow shaft casing seamlessly
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#05241C")
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
        // Sharp pure-white inner arrowhead matching the white turn-arrow stem
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFFF")
            style = Paint.Style.FILL
        })
        return bmp
    }

    internal data class ForkGatePalette(
        val bgHex: String,
        val textHex: String,
        val borderHex: String,
        val arrowHex: String
    )

    internal const val FORK_GATE_DAY_BG = "#FFF0F0"
    internal const val FORK_GATE_DAY_TEXT = "#4E0B0B"
    internal const val FORK_GATE_DAY_BORDER = "#EF5350"
    internal const val FORK_GATE_NIGHT_BG = "#2B1010"
    internal const val FORK_GATE_NIGHT_TEXT = "#FFEBEE"
    internal const val FORK_GATE_NIGHT_BORDER = "#EF5350"
    internal const val FORK_GATE_FASTER_ACCENT = "#00E676"
    internal const val FORK_GATE_FASTER_DAY_ACCENT = "#00E676"
    internal const val FORK_GATE_FASTER_NIGHT_BG = "#082618"
    internal const val FORK_GATE_FASTER_DAY_BG = "#E8FFF3"
    internal const val FORK_GATE_SAME_ACCENT = "#FFA726"
    internal const val FORK_GATE_SAME_DAY_ACCENT = "#FFA726"
    internal const val FORK_GATE_SAME_NIGHT_BG = "#2A1B08"
    internal const val FORK_GATE_SAME_DAY_BG = "#FFF5E6"

    internal fun resolveForkGatePalette(
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): ForkGatePalette = when {
        isSelected -> ForkGatePalette(
            bgHex = "#0E2A22",
            textHex = "#F8F5EE",
            borderHex = NIGHT_ROUTE_CLEAR_COLOR,
            arrowHex = NIGHT_ROUTE_CLEAR_COLOR
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.FASTER && isDark -> ForkGatePalette(
            bgHex = FORK_GATE_FASTER_NIGHT_BG,
            textHex = "#E8FFF6",
            borderHex = FORK_GATE_FASTER_ACCENT,
            arrowHex = FORK_GATE_FASTER_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> ForkGatePalette(
            bgHex = FORK_GATE_FASTER_DAY_BG,
            textHex = "#083326",
            borderHex = FORK_GATE_FASTER_DAY_ACCENT,
            arrowHex = FORK_GATE_FASTER_DAY_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA && isDark -> ForkGatePalette(
            bgHex = FORK_GATE_SAME_NIGHT_BG,
            textHex = "#FFF4E2",
            borderHex = FORK_GATE_SAME_ACCENT,
            arrowHex = FORK_GATE_SAME_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> ForkGatePalette(
            bgHex = FORK_GATE_SAME_DAY_BG,
            textHex = "#4A2600",
            borderHex = FORK_GATE_SAME_DAY_ACCENT,
            arrowHex = FORK_GATE_SAME_DAY_ACCENT
        )
        isDark -> ForkGatePalette(
            bgHex = FORK_GATE_NIGHT_BG,
            textHex = FORK_GATE_NIGHT_TEXT,
            borderHex = FORK_GATE_NIGHT_BORDER,
            arrowHex = FORK_GATE_NIGHT_BORDER
        )
        else -> ForkGatePalette(
            bgHex = FORK_GATE_DAY_BG,
            textHex = FORK_GATE_DAY_TEXT,
            borderHex = FORK_GATE_DAY_BORDER,
            arrowHex = FORK_GATE_DAY_BORDER
        )
    }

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

    /**
     * Renders a crisp glowing divergence-node dot via Android Canvas (zero emojis):
     * soft Emerald for faster alternatives, Sky Blue for same-ETA alternatives, warm Gold/Amber for slower alternatives.
     */
    internal fun createForkDotBitmap(
        isFaster: Boolean,
        isDark: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap {
        val size = 56
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f

        val coreHex = resolveAltRouteLineColor(deltaTone, isDark)
        val glowRgb = Color.parseColor(coreHex) and 0x00FFFFFF
        val casingHex = when (deltaTone) {
            AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> "#06291A"
            AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> "#3A2006"
            AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER -> if (isDark) NIGHT_ALT_ROUTE_CASING_COLOR else DAY_ALT_ROUTE_CASING_COLOR
        }

        // Outer soft radial glow
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx,
                cy,
                25f,
                intArrayOf((0xB8 shl 24) or glowRgb, (0x44 shl 24) or glowRgb, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, 25f, glowPaint)

        // Dark bronze-espresso (or deep emerald) crisp border ring
        canvas.drawCircle(cx, cy, 12.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(casingHex)
            style = Paint.Style.FILL
        })

        // Bright glowing gold / emerald core
        canvas.drawCircle(cx, cy, 8.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(coreHex)
            style = Paint.Style.FILL
        })

        // Tiny ivory center specular glint
        canvas.drawCircle(cx - 2.0f, cy - 2.0f, 2.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFDF7")
            alpha = 215
            style = Paint.Style.FILL
        })
        return bmp
    }

    /**
     * Renders Sahl's sharp Fork Gate Badge pill via pure Android Canvas & vector Path (zero emojis),
     * including a small crisp directional arrow pointing into the alternative branch.
     */
    internal fun createForkGatePillBitmap(
        label: String,
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean = false,
        branchSide: AlternativeRoutePolicy.ForkBranchSide? = null,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone = if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap {
        val palette = resolveForkGatePalette(isSelected = isSelected, isDark = isDark, isFaster = isFaster, deltaTone = deltaTone)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 34f
            typeface = runCatching { com.aly.typography.ArabicFonts.boldTypeface() }
                .getOrDefault(Typeface.create(Typeface.DEFAULT, Typeface.BOLD))
            color = Color.parseColor(palette.textHex)
        }
        val textWidth = textPaint.measureText(label)
        val showArrow = !isSelected && branchSide != null
        val arrowBoxW = if (showArrow) 24f else 0f
        val arrowGap = if (showArrow) 8f else 0f
        val hPad = 20f
        val vPad = 13f
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val contentW = textWidth + arrowBoxW + arrowGap
        val w = (contentW + hPad * 2f + 10f).toInt().coerceAtLeast(86)
        val h = (textHeight + vPad * 2f + 10f).toInt().coerceAtLeast(58)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(5f, 3f, w - 5f, h - 7f)
        val radius = 15f

        // Crisp elevation shadow above map geometry
        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 3f, rect.right, rect.bottom + 3f),
            radius,
            radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x62000000
                style = Paint.Style.FILL
            }
        )
        // High-contrast sharp pill fill
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(palette.bgHex)
            style = Paint.Style.FILL
        })
        // Sharp high-contrast border
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(palette.borderHex)
            style = Paint.Style.STROKE
            strokeWidth = 4.4f
        })

        val contentStartX = rect.centerX() - contentW / 2f
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        val arrowOnRight = showArrow && branchSide == AlternativeRoutePolicy.ForkBranchSide.RIGHT
        val textX = if (showArrow && !arrowOnRight) contentStartX + arrowBoxW + arrowGap else contentStartX
        canvas.drawText(label, textX, baseline, textPaint)

        if (showArrow && branchSide != null) {
            val arrowCenterX = if (arrowOnRight) {
                textX + textWidth + arrowGap + arrowBoxW / 2f
            } else {
                contentStartX + arrowBoxW / 2f
            }
            drawForkGateArrow(
                canvas = canvas,
                cx = arrowCenterX,
                cy = rect.centerY(),
                side = branchSide,
                colorInt = Color.parseColor(palette.arrowHex)
            )
        }
        return bmp
    }

    private fun drawForkGateArrow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: AlternativeRoutePolicy.ForkBranchSide,
        colorInt: Int
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.FILL
        }
        val shaft = Path()
        val head = Path()
        when (side) {
            AlternativeRoutePolicy.ForkBranchSide.RIGHT -> {
                shaft.moveTo(cx - 7.5f, cy + 7.5f)
                shaft.lineTo(cx + 5.0f, cy - 5.0f)
                head.moveTo(cx + 9.0f, cy - 9.0f)
                head.lineTo(cx - 1.5f, cy - 7.5f)
                head.lineTo(cx + 7.5f, cy + 1.5f)
                head.close()
            }
            AlternativeRoutePolicy.ForkBranchSide.LEFT -> {
                shaft.moveTo(cx + 7.5f, cy + 7.5f)
                shaft.lineTo(cx - 5.0f, cy - 5.0f)
                head.moveTo(cx - 9.0f, cy - 9.0f)
                head.lineTo(cx + 1.5f, cy - 7.5f)
                head.lineTo(cx - 7.5f, cy + 1.5f)
                head.close()
            }
            AlternativeRoutePolicy.ForkBranchSide.AHEAD -> {
                shaft.moveTo(cx, cy + 8.5f)
                shaft.lineTo(cx, cy - 3.5f)
                head.moveTo(cx, cy - 10.0f)
                head.lineTo(cx - 7.0f, cy - 1.0f)
                head.lineTo(cx + 7.0f, cy - 1.0f)
                head.close()
            }
        }
        canvas.drawPath(shaft, strokePaint)
        canvas.drawPath(head, fillPaint)
    }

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
        val fresh = createRouteChevronBitmap()
        badgeCache[IMG_ROUTE_CHEVRON] = fresh
        return fresh
    }

    private fun createRouteChevronBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // Right-pointing (+X) chevron so MapLibre SYMBOL_PLACEMENT_LINE aligns it forward along the route
        val chevron = Path().apply {
            moveTo(20f, 15f)
            lineTo(44f, 32f)
            lineTo(20f, 49f)
        }
        // Subtle dark emerald backing stroke so chevrons stay legible on both emerald and amber/red traffic segments
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x4D05241C
            style = Paint.Style.STROKE
            strokeWidth = 8.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        })
        // Crisp anti-aliased light-mint/white chevron
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6E8FFF6.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 5.2f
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

    private fun buildCameraSymbolLayer(
        visible: Boolean,
        scale: Float = currentCameraIconScale
    ): SymbolLayer =
        SymbolLayer(LYR_CAMERAS, SRC_CAMERAS).withProperties(
            iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(IMG_CAM_SPEED))),
            iconSize(buildCameraIconSizeExpression(scale)),
            iconAllowOverlap(CAMERA_ICON_ALLOW_OVERLAP),
            iconIgnorePlacement(CAMERA_ICON_IGNORE_PLACEMENT),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            visibility(if (visible) Property.VISIBLE else Property.NONE)
        )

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
    internal const val VEHICLE_SHADOW_SIZE_MULTIPLIER = 1.04f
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
        currentVehiclePuckStyle = puckStyle
        currentPuckIsCarSurface = isCarSurface
        currentPuckIsNavigating = isNavigating
        currentPuckSizeScale = com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(sizeScale)
        useStudioVehiclePuck = true
        currentAvatarStyle = puckStyle.toNavAvatarStyle()
        currentAvatarColor = puckStyle.toNavAvatarColor()
        val resolvedSize = studioPuckIconSize(isCarSurface, isNavigating, currentPuckSizeScale)
        val configSig = "${puckStyle.name}:$isCarSurface:$isNavigating:$currentPuckSizeScale"
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val st = stateFor(style)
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
                            userScale = currentPuckSizeScale,
                            extraMultiplier = VEHICLE_SHADOW_SIZE_MULTIPLIER
                        )
                    ),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 0f)),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    visibility(Property.VISIBLE)
                )
                style.getLayerAs<SymbolLayer>(LYR_USER_CHEVRON)?.setProperties(
                    iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(defaultChaseId))),
                    iconSize(vehicleTurntableZoomScaleExpr(isCarSurface, currentPuckSizeScale)),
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
            lineOpacity(if (isDark) 0.28f else 0.42f),
            lineWidth(zoomWidthExpr(1.5f, 8 to 1.6f, 13 to 3.2f, 17 to 5.2f)),
            lineBlur(1.2f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND)
        )

    private fun buildRouteChevronsLayer(): SymbolLayer =
        SymbolLayer(LYR_ROUTE_CHEVRONS, SRC_ROUTE_BASE).withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            symbolSpacing(80f),
            iconImage(IMG_ROUTE_CHEVRON),
            iconSize(zoomWidthExpr(1.5f, 13 to 0.26f, 15 to 0.34f, 17 to 0.42f, 19 to 0.50f)),
            iconOpacity(0.72f),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            iconAllowOverlap(false),
            iconIgnorePlacement(true)
        ).apply { minZoom = 13.5f }

    private fun buildTurnArrowShadowLayer(): LineLayer =
        LineLayer(LYR_TURN_ARROW_SHADOW, SRC_TURN_ARROW_LINE).withProperties(
            lineColor("#05241C"),
            lineOpacity(0f),
            lineWidth(zoomWidthExpr(1.5f, 13 to 12.0f, 16 to 17.5f, 18 to 23.0f)),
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
            lineWidth(zoomWidthExpr(1.5f, 13 to 6.8f, 16 to 10.2f, 18 to 14.2f)),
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

    private fun buildFreshActiveRouteCoreLayers(isDark: Boolean): List<Layer> = listOf(
        buildRouteCasingLayer(isDark),
        buildRouteClearLayer(isDark),
        buildRouteModLayer(isDark),
        buildRouteSlowLayer(isDark),
        buildRouteHeavyLayer(isDark),
        buildRouteSheenLayer(isDark),
        buildRouteChevronsLayer(),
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
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_BASE))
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
                    buildAltForkDotLayer(),
                    buildAltEtaPillsLayer()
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
    fun applyLiveMapPalette(
        style: Style,
        isDark: Boolean,
        darkContrast: com.sahl.maps.data.MapsPrefs.DarkMapContrast = com.sahl.maps.data.MapsPrefs.DarkMapContrast.BALANCED,
        isCarSurface: Boolean = false,
        addTomTom3dBuildings: Boolean = false
    ) {
        if (!style.isFullyLoaded) return
        val palette = SahlMapStyles.paletteFor(isDark, darkContrast)
        runOnMainIfLoaded(style) {
            val layersSnapshot = runCatching { style.layers.toList() }.getOrElse { return@runOnMainIfLoaded }
            var hasExisting3dBuildings = false
            var buildingSourceId: String? = null
            var buildingSourceLayer: String? = null

            for (layer in layersSnapshot) {
                runCatching {
                    when (layer) {
                        is BackgroundLayer -> {
                            val role = SahlMapStyles.classifyTomTomLayer(layer.id, "background")
                            if (role == SahlMapStyles.TomTomLayerRole.BACKGROUND) {
                                layer.setProperties(backgroundColor(palette.background))
                            }
                        }
                        is SymbolLayer -> {
                            val hasText = runCatching {
                                val tf = layer.textField
                                tf.isValue || tf.isExpression
                            }.getOrDefault(false)
                            val role = SahlMapStyles.classifyTomTomLayer(
                                layerId = layer.id,
                                layerType = "symbol",
                                sourceLayer = runCatching { layer.sourceLayer }.getOrNull(),
                                hasTextField = hasText
                            )
                            if (isDark && role == SahlMapStyles.TomTomLayerRole.TEXT_SYMBOL) {
                                val isPlaceOrLandmark = layer.id == "place-labels" || layer.id == "poi-landmarks"
                                val haloW = if (isCarSurface) maxOf(palette.textHaloWidth, 2.0f) else palette.textHaloWidth
                                layer.setProperties(
                                    textColor(if (isPlaceOrLandmark) palette.placeColor else palette.textColor),
                                    textHaloColor(palette.textHaloColor),
                                    textHaloWidth(haloW),
                                    textHaloBlur(0.4f)
                                )
                            }
                        }
                        is FillExtrusionLayer -> {
                            val role = SahlMapStyles.classifyTomTomLayer(
                                layerId = layer.id,
                                layerType = "fill-extrusion",
                                sourceLayer = runCatching { layer.sourceLayer }.getOrNull()
                            )
                            if (role == SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT) {
                                hasExisting3dBuildings = true
                                layer.setProperties(
                                    fillExtrusionColor(palette.buildingMid),
                                    fillExtrusionOpacity(if (isDark) 0.50f else 0.45f),
                                    fillExtrusionVerticalGradient(true)
                                )
                            }
                        }
                        is FillLayer -> {
                            val srcLayer = runCatching { layer.sourceLayer }.getOrNull()
                            val role = SahlMapStyles.classifyTomTomLayer(
                                layerId = layer.id,
                                layerType = "fill",
                                sourceLayer = srcLayer
                            )
                            when (role) {
                                SahlMapStyles.TomTomLayerRole.WATER_FILL ->
                                    layer.setProperties(fillColor(palette.water))
                                SahlMapStyles.TomTomLayerRole.PARK_FILL ->
                                    layer.setProperties(fillColor(palette.park))
                                SahlMapStyles.TomTomLayerRole.PARK_DEEP_FILL ->
                                    layer.setProperties(fillColor(palette.parkDeep))
                                SahlMapStyles.TomTomLayerRole.SAND_FILL ->
                                    layer.setProperties(fillColor(palette.landSand))
                                SahlMapStyles.TomTomLayerRole.LAND_FILL -> {
                                    val landColor = when (layer.id) {
                                        "landuse-commercial" -> palette.landSand
                                        "landuse-civic", "aeroway-area" -> palette.landCivic
                                        else -> palette.land
                                    }
                                    layer.setProperties(fillColor(landColor))
                                }
                                SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT -> {
                                    if (buildingSourceId == null && !srcLayer.isNullOrBlank()) {
                                        val srcId = runCatching { layer.sourceId }.getOrNull()
                                        if (!srcId.isNullOrBlank()) {
                                            buildingSourceId = srcId
                                            buildingSourceLayer = srcLayer
                                        }
                                    }
                                    layer.setProperties(fillColor(palette.building))
                                }
                                else -> Unit
                            }
                        }
                        is LineLayer -> {
                            val srcLayer = runCatching { layer.sourceLayer }.getOrNull()
                            val role = SahlMapStyles.classifyTomTomLayer(
                                layerId = layer.id,
                                layerType = "line",
                                sourceLayer = srcLayer
                            )
                            val lowerId = layer.id.lowercase(java.util.Locale.ROOT)
                            when (role) {
                                SahlMapStyles.TomTomLayerRole.ROAD_MOTORWAY_LINE ->
                                    layer.setProperties(lineColor(palette.roadMotorway))
                                SahlMapStyles.TomTomLayerRole.ROAD_MAJOR_LINE -> {
                                    val isSecondary = lowerId.contains("secondary")
                                    layer.setProperties(lineColor(if (isSecondary) palette.roadSecondary else palette.roadPrimary))
                                }
                                SahlMapStyles.TomTomLayerRole.ROAD_MINOR_LINE -> {
                                    val isService = lowerId.contains("service")
                                    layer.setProperties(lineColor(if (isService) palette.roadService else palette.roadMinor))
                                }
                                SahlMapStyles.TomTomLayerRole.ROAD_CASING_LINE -> {
                                    val isMotorwayCasing = lowerId.contains("motorway") || lowerId.contains("highway") || lowerId.contains("trunk")
                                    layer.setProperties(lineColor(if (isMotorwayCasing) palette.roadMotorwayCasing else palette.roadCasing))
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }

            // Enable subtle 3D building extrusions if the TomTom vector style includes a building footprint layer
            if (addTomTom3dBuildings &&
                !hasExisting3dBuildings &&
                !buildingSourceId.isNullOrBlank() &&
                !buildingSourceLayer.isNullOrBlank() &&
                style.getLayer(SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID) == null
            ) {
                runCatching {
                    val extrusion = FillExtrusionLayer(
                        SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID,
                        buildingSourceId!!
                    ).apply {
                        sourceLayer = buildingSourceLayer!!
                        minZoom = 14f
                        setProperties(
                            fillExtrusionColor(palette.buildingMid),
                            fillExtrusionHeight(
                                Expression.min(
                                    Expression.literal(125.0),
                                    Expression.product(
                                        Expression.literal(0.65),
                                        Expression.coalesce(
                                            Expression.get("height"),
                                            Expression.get("render_height"),
                                            Expression.literal(12.0)
                                        )
                                    )
                                )
                            ),
                            fillExtrusionBase(
                                Expression.coalesce(
                                    Expression.get("min_height"),
                                    Expression.get("render_min_height"),
                                    Expression.literal(0.0)
                                )
                            ),
                            fillExtrusionOpacity(
                                Expression.interpolate(
                                    Expression.linear(),
                                    Expression.zoom(),
                                    Expression.stop(14.0, 0.0),
                                    Expression.stop(15.2, if (isDark) 0.48 else 0.44),
                                    Expression.stop(18.5, if (isDark) 0.32 else 0.28)
                                )
                            ),
                            fillExtrusionVerticalGradient(true)
                        )
                    }
                    val anchor = listOf(
                        LYR_ROUTE_TRAVERSED,
                        LYR_ROUTE_SHADOW,
                        LYR_ALT_ROUTES_CASING,
                        LYR_ROUTE_CASING
                    ).firstOrNull { style.getLayer(it) != null } ?: resolveRouteLabelAnchor(style)
                    if (anchor != null && style.getLayer(anchor) != null) {
                        style.addLayerBelow(extrusion, anchor)
                    } else {
                        style.addLayer(extrusion)
                    }
                }
            }
            if (style.getLayer(LYR_ROUTE_CASING) != null || style.getLayer(LYR_ALT_ROUTES) != null) {
                ensureAltRouteLayersOrdered(style)
                ensureRouteTrafficLayersOrdered(style)
            }
            if (style.getLayer(LYR_CAMERAS) != null) {
                ensureCameraLayerOnTop(style)
            }
        }
    }

    /**
     * Safe, defensive runtime style polish pass for TomTom Vector styles after `onStyleLoaded`.
     */
    fun polishTomTomVectorStyle(
        style: Style,
        isDark: Boolean,
        isCarSurface: Boolean = false,
        darkContrast: com.sahl.maps.data.MapsPrefs.DarkMapContrast = com.sahl.maps.data.MapsPrefs.DarkMapContrast.BALANCED
    ) {
        applyLiveMapPalette(
            style = style,
            isDark = isDark,
            darkContrast = darkContrast,
            isCarSurface = isCarSurface,
            addTomTom3dBuildings = true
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

            if (useStudioVehiclePuck) {
                addRawImageIfValid(
                    style,
                    IMG_PUCK_CHEVRON,
                    NavAvatarRenderer.renderVehiclePuck(currentVehiclePuckStyle)
                )
            } else {
                addImageIfValid(
                    style,
                    IMG_PUCK_CHEVRON,
                    NavAvatarRenderer.renderPuckBitmap(currentAvatarStyle, currentAvatarColor)
                )
            }
            val st = stateFor(style)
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
            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ETA_PILLS))
            addSourceIfMissing(style, GeoJsonSource(SRC_INCIDENTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_REPORTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_TRAFFIC_SIGNALS))
            addSourceIfMissing(style, GeoJsonSource(SRC_SPEED_BUMPS))
            addSourceIfMissing(style, GeoJsonSource(SRC_CAMERAS))
            addSourceIfMissing(style, GeoJsonSource(SRC_SAVED_PINS))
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
                    lineColor("#030C09"),
                    lineOpacity(0.58f),
                    lineWidth(zoomWidthExpr(1.5f, 8 to 12.8f, 13 to 22.0f, 17 to 32.0f)),
                    lineBlur(5.0f),
                    lineTranslate(arrayOf(0f, 2.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addRouteLayer(
                LineLayer(LYR_ROUTE_GLOW, SRC_ROUTE_BASE).withProperties(
                    lineColor("#10B981"),
                    lineOpacity(0.32f),
                    lineWidth(zoomWidthExpr(1.5f, 8 to 11.2f, 13 to 19.8f, 17 to 29.0f)),
                    lineBlur(8.0f),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )

            // Sahl Signature Alternative Route: Gold Dashed Track + Glowing Fork Dot + Fork Gate Badge
            // Ordered strictly ABOVE all road/building/traffic layers and IMMEDIATELY below LYR_ROUTE_CASING
            val initialDark = st.lastRouteThemeIsDark ?: true
            addRouteLayer(buildAltCasingLayer(initialDark))
            addRouteLayer(buildAltLineLayer(initialDark))
            addRouteLayer(buildAltForkDotLayer())
            addRouteLayer(buildAltEtaPillsLayer())

            // High-contrast Active Route ribbon: wide dark casing (#071A15) -> vivid emerald core -> traffic bands strictly above
            for (layer in buildFreshActiveRouteCoreLayers(initialDark)) {
                addRouteLayer(layer)
            }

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

            // Home, Work & Parked Car map pins
            addLayerIfMissing(
                style,
                SymbolLayer(LYR_SAVED_PINS, SRC_SAVED_PINS).withProperties(
                    iconImage(Expression.get("icon")),
                    iconSize(zoomWidthExpr(1.2f, 10 to 0.48f, 14 to 0.64f, 17 to 0.76f)),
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
                            isCarSurface = currentPuckIsCarSurface,
                            userScale = currentPuckSizeScale,
                            extraMultiplier = VEHICLE_SHADOW_SIZE_MULTIPLIER
                        )
                    ),
                    iconRotate(Expression.coalesce(Expression.get("bearing"), Expression.literal(0.0))),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconOffset(arrayOf(0f, 0f)),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    visibility(
                        if (useStudioVehiclePuck && currentVehiclePuckStyle.hasTurntable3D) {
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
                            if (currentVehiclePuckStyle.hasTurntable3D) {
                                vehicleTurntableZoomScaleExpr(currentPuckIsCarSurface, currentPuckSizeScale)
                            } else {
                                Expression.literal(
                                    studioPuckIconSize(currentPuckIsCarSurface, currentPuckIsNavigating, currentPuckSizeScale)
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
                        if (useStudioVehiclePuck) studioPuckPitchAlignment(currentVehiclePuckStyle)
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
            val features = ArrayList<Feature>(cameras.size)
            for (cam in cameras) {
                if (!cam.lat.isFinite() || !cam.lon.isFinite()) continue
                val speedKmh = if (cam.type == CameraType.SPEED || cam.type == CameraType.AVERAGE_SPEED) {
                    CameraIconRenderer.extractSpeedLimitKmh(cam.label, cam.lat, cam.lon)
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
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val badgeRect = RectF(10f, 6f, size - 10f, size - 6f)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(10f, 8f, size - 10f, size - 4f), 14f, 14f, shadowPaint)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF20A221B.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(badgeRect, 14f, 14f, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCE5BC54.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawRoundRect(badgeRect, 14f, 14f, borderPaint)

        val housingRect = RectF(cx - 10f, 13f, cx + 10f, size - 13f)
        val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF040E0B.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(housingRect, 7f, 7f, housingPaint)

        val ledRadius = 4.6f
        val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        ledPaint.color = 0xFFEF4444.toInt()
        canvas.drawCircle(cx, cy - 11.5f, ledRadius, ledPaint)
        ledPaint.color = 0xFFF59E0B.toInt()
        canvas.drawCircle(cx, cy, ledRadius, ledPaint)
        ledPaint.color = 0xFF22C55E.toInt()
        canvas.drawCircle(cx, cy + 11.5f, ledRadius, ledPaint)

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
        val w = 128
        val h = 160
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val headCy = 52f
        val headR = 42f
        val tipY = h - 6f

        // Teardrop silhouette path anchored at (cx, tipY)
        val pinPath = Path().apply {
            moveTo(cx, tipY)
            cubicTo(cx - 8f, tipY - 26f, cx - headR - 3f, headCy + 26f, cx - headR, headCy)
            arcTo(RectF(cx - headR, headCy - headR, cx + headR, headCy + headR), 180f, 180f, false)
            cubicTo(cx + headR + 3f, headCy + 26f, cx + 8f, tipY - 26f, cx, tipY)
            close()
        }

        // 3D Sahl Gold body gradient
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx - headR, headCy - headR, cx + headR, tipY,
                intArrayOf(0xFFF7DF94.toInt(), 0xFFE5BC54.toInt(), 0xFFB7892E.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(pinPath, bodyPaint)

        // Subtle 3D top-left specular highlight crescent
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            color = 0x80FFF9E6.toInt()
        }
        val hiRect = RectF(cx - headR + 8f, headCy - headR + 8f, cx + headR - 8f, headCy + headR - 8f)
        canvas.drawArc(hiRect, 200f, 75f, false, highlightPaint)

        // Crisp dark emerald outer outline (#071A14)
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeJoin = Paint.Join.ROUND
            color = 0xFF071A14.toInt()
        }
        canvas.drawPath(pinPath, outlinePaint)

        // Inner dark emerald medallion
        val innerR = 26f
        val medallionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF071A14.toInt()
        }
        canvas.drawCircle(cx, headCy, innerR, medallionPaint)

        val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = 0xCCF5DC92.toInt()
        }
        canvas.drawCircle(cx, headCy, innerR - 1.5f, innerRimPaint)

        // Clean checkered-flag destination emblem inside medallion (zero emoji)
        val poleX = cx - 10f
        val poleTop = headCy - 13f
        val poleBottom = headCy + 14f
        val polePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            strokeCap = Paint.Cap.ROUND
            color = 0xFFE5BC54.toInt()
        }
        canvas.drawLine(poleX, poleTop, poleX, poleBottom, polePaint)

        val flagLeft = poleX + 2.5f
        val flagTop = poleTop + 1f
        val cellW = 7f
        val cellH = 6.5f
        val lightCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8F7F2.toInt(); style = Paint.Style.FILL }
        val darkCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF143C31.toInt(); style = Paint.Style.FILL }
        for (row in 0 until 2) {
            for (col in 0 until 3) {
                val l = flagLeft + col * cellW
                val t = flagTop + row * cellH
                val paint = if ((row + col) % 2 == 0) lightCellPaint else darkCellPaint
                canvas.drawRect(l, t, l + cellW, t + cellH, paint)
            }
        }
        val flagBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0xFFE5BC54.toInt()
        }
        canvas.drawRect(flagLeft, flagTop, flagLeft + 3 * cellW, flagTop + 2 * cellH, flagBorderPaint)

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
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val badgeRect = RectF(6f, 6f, size - 6f, size - 6f)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(6f, 8f, size - 6f, size - 4f), 16f, 16f, shadowPaint)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2261909.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(badgeRect, 16f, 16f, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFA726.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
        }
        canvas.drawRoundRect(badgeRect, 16f, 16f, borderPaint)

        // Flat road baseline
        val roadY = cy + 10f
        val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFD54F.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.6f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(14f, roadY, size - 14f, roadY, roadPaint)

        // Smooth curved speed-bump hump above the road baseline
        val humpPath = Path().apply {
            moveTo(15f, roadY - 2f)
            cubicTo(22f, roadY - 2f, 24f, cy - 12f, cx, cy - 12f)
            cubicTo(size - 24f, cy - 12f, size - 22f, roadY - 2f, size - 15f, roadY - 2f)
            close()
        }
        val humpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFA726.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawPath(humpPath, humpPaint)

        // Subtle inner highlight crest
        val highlightPath = Path().apply {
            moveTo(22f, cy - 2f)
            quadTo(cx, cy - 10f, size - 22f, cy - 2f)
        }
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFF8E1.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(highlightPath, highlightPaint)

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

    fun updateSavedPins(style: Style, home: PlaceResult?, work: PlaceResult?, parkedCar: ParkedCar?) {
        runOnMainIfLoaded(style) {
            val st = stateFor(style)
            val sig = listOfNotNull(
                home?.let { "h:${it.point.lat},${it.point.lon}" },
                work?.let { "w:${it.point.lat},${it.point.lon}" },
                parkedCar?.let { "p:${it.point.lat},${it.point.lon}" }
            ).hashCode()
            if (sig == st.lastSavedPinsSig) return@runOnMainIfLoaded
            ensureLayers(style)
            st.lastSavedPinsSig = sig
            val src = style.getSourceAs<GeoJsonSource>(SRC_SAVED_PINS) ?: return@runOnMainIfLoaded
            val features = buildList {
                home?.let {
                    if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                        add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                            addStringProperty("icon", IMG_PIN_HOME)
                            addStringProperty("kind", "home")
                        })
                    }
                }
                work?.let {
                    if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                        add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                            addStringProperty("icon", IMG_PIN_WORK)
                            addStringProperty("kind", "work")
                        })
                    }
                }
                parkedCar?.let {
                    if (it.point.lat.isFinite() && it.point.lon.isFinite()) {
                        add(Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                            addStringProperty("icon", IMG_PIN_CAR)
                            addStringProperty("kind", "parked")
                        })
                    }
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
            if (activeTurntable != null) {
                val effectivePitch = if (cameraPitch.isFinite()) {
                    cameraPitch
                } else if (currentPuckIsNavigating) {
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
                emitUserLocationFeature(
                    style = style,
                    point = point,
                    bearingDeg = safeBearing,
                    accuracyMeters = accuracyMeters,
                    haloPulseScale = haloPulseScale,
                    iconId = atlasIconId,
                    shadowIconId = VehicleTurntableCatalog.shadowAtlasImageId(activeTurntable)
                )
            } else {
                emitUserLocationFeature(
                    style = style,
                    point = point,
                    bearingDeg = safeBearing,
                    accuracyMeters = accuracyMeters,
                    haloPulseScale = haloPulseScale
                )
            }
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
            val src = style.getSourceAs<GeoJsonSource>(SRC_DROPPED_PIN) ?: return@runOnMainIfLoaded
            if (point == null) {
                droppedPinAnimator?.cancel()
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

    internal const val TRIM_MIN_MOVE_M = 2.0
    internal const val TRIM_FAST_MOVE_M = 4.0
    internal const val TRIM_MIN_INTERVAL_MS = 100L
    internal const val GRADIENT_TRIM_MIN_MOVE_M = 0.75
    internal const val STRUCTURAL_TRIM_MIN_MOVE_M = 50.0
    internal const val STRUCTURAL_TRIM_MIN_INTERVAL_MS = 2_000L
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
    ): Boolean {
        if (!nextAlongM.isFinite() || nextSegIdx < 0) return false
        if (lastAlongM < 0.0 || lastSegIdx < 0) return true
        if (nextSegIdx < lastSegIdx || nextAlongM < lastAlongM) return false
        val forwardM = nextAlongM - lastAlongM
        if (forwardM < minMoveM) return false
        return forwardM >= fastMoveM || elapsedMs >= minIntervalMs
    }

    internal const val ROUTE_CASING_COLOR = "#071A15"
    internal const val NIGHT_ROUTE_CASING_COLOR = ROUTE_CASING_COLOR
    internal const val DAY_ROUTE_CASING_COLOR = ROUTE_CASING_COLOR
    internal const val NIGHT_ROUTE_CLEAR_COLOR = "#1FD199"
    internal const val DAY_ROUTE_CLEAR_COLOR = "#007A5E"
    internal const val NIGHT_ALT_ROUTE_CASING_COLOR = "#0B1F1A"
    internal const val DAY_ALT_ROUTE_CASING_COLOR = "#6E5A28"
    internal const val ALT_ROUTE_CASING_COLOR = NIGHT_ALT_ROUTE_CASING_COLOR
    internal const val NIGHT_ALT_ROUTE_COLOR = "#EF5350"
    internal const val DAY_ALT_ROUTE_COLOR = "#EF5350"
    internal const val NIGHT_ALT_FASTER_COLOR = "#00E676"
    internal const val DAY_ALT_FASTER_COLOR = "#00E676"
    internal const val NIGHT_ALT_SAME_ETA_COLOR = "#FFA726"
    internal const val DAY_ALT_SAME_ETA_COLOR = "#FFA726"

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
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z8 = 9.7f
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z13 = 17.0f
    internal const val ACTIVE_ROUTE_CASING_WIDTH_Z17 = 25.2f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z8 = 6.2f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z13 = 12.0f
    internal const val ACTIVE_ROUTE_LINE_WIDTH_Z17 = 18.4f
    internal const val NIGHT_ROUTE_MOD_COLOR = "#FFB300"
    internal const val NIGHT_ROUTE_SLOW_COLOR = "#FF9100"
    internal const val NIGHT_ROUTE_HEAVY_COLOR = "#FF3B30"
    internal const val DAY_ROUTE_MOD_COLOR = "#FFA726"
    internal const val DAY_ROUTE_SLOW_COLOR = "#FF8F00"
    internal const val DAY_ROUTE_HEAVY_COLOR = "#E53935"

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
    ): TurnArrowVisuals {
        if (distanceToStepMeters <= 0) {
            return TurnArrowVisuals(visible = false, opacity = 0f, headScale = TURN_ARROW_SCALE_MIN)
        }
        val maxVisM = TURN_ARROW_VISIBILITY_M + TURN_ARROW_HIDE_HYSTERESIS_M
        val visible = if (currentlyVisible) {
            distanceToStepMeters <= maxVisM
        } else {
            distanceToStepMeters <= TURN_ARROW_VISIBILITY_M
        }
        if (!visible) {
            return TurnArrowVisuals(visible = false, opacity = 0f, headScale = TURN_ARROW_SCALE_MIN)
        }
        val fadeSpan = (maxVisM - TURN_ARROW_FADE_FULL_M).toDouble().coerceAtLeast(1.0)
        val fadeT = ((maxVisM - distanceToStepMeters) / fadeSpan).coerceIn(0.0, 1.0)
        val smoothFade = fadeT * fadeT * (3.0 - 2.0 * fadeT)
        val opacity = (0.08 + 0.92 * smoothFade).toFloat().coerceIn(0f, 1f)

        val scaleSpan = (TURN_ARROW_SCALE_START_M - TURN_ARROW_SCALE_END_M).toDouble().coerceAtLeast(1.0)
        val scaleT = ((TURN_ARROW_SCALE_START_M - distanceToStepMeters) / scaleSpan).coerceIn(0.0, 1.0)
        val smoothScale = scaleT * scaleT * (3.0 - 2.0 * scaleT)
        val headScale = TURN_ARROW_SCALE_MIN + (TURN_ARROW_SCALE_MAX - TURN_ARROW_SCALE_MIN) * smoothScale
        return TurnArrowVisuals(visible = true, opacity = opacity, headScale = headScale)
    }

    /**
     * Visibility & head-scale hysteresis for the junction turn arrow so it never flickers
     * on/off at 350m or pulses between 0.44x/0.56x at 120m under GPS distance jitter.
     */
    internal fun computeTurnArrowVisibilityAndScale(
        distanceToStepMeters: Int,
        currentlyVisible: Boolean,
        currentlyLarge: Boolean
    ): Pair<Boolean, Boolean> {
        if (distanceToStepMeters <= 0) return false to false
        val visible = if (currentlyVisible) {
            distanceToStepMeters <= TURN_ARROW_VISIBILITY_M + TURN_ARROW_HIDE_HYSTERESIS_M
        } else {
            distanceToStepMeters <= TURN_ARROW_VISIBILITY_M
        }
        if (!visible) return false to false
        val large = if (currentlyLarge) {
            distanceToStepMeters <= TURN_ARROW_LARGE_EXIT_M
        } else {
            distanceToStepMeters <= TURN_ARROW_LARGE_ENTER_M
        }
        return true to large
    }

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
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHADOW)?.setProperties(lineColor("#030C09"), lineOpacity(0.58f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_GLOW)?.setProperties(lineColor("#10B981"), lineOpacity(0.32f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CASING)?.setProperties(lineColor(NIGHT_ROUTE_CASING_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CLEAR)?.setProperties(lineColor(NIGHT_ROUTE_CLEAR_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_MOD)?.setProperties(lineColor(modColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SLOW)?.setProperties(lineColor(slowColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_HEAVY)?.setProperties(lineColor(heavyColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHEEN)?.setProperties(lineColor("#FFFFFF"), lineOpacity(0.28f))
            } else {
                // High-Contrast Daylight: vivid emerald core + same dark #071A15 casing so traffic bands pop unmistakably
                style.getLayerAs<LineLayer>(LYR_ROUTE_TRAVERSED)?.setProperties(lineColor("#8A9E98"), lineOpacity(0.35f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHADOW)?.setProperties(lineColor("#053328"), lineOpacity(0.28f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_GLOW)?.setProperties(lineColor(DAY_ROUTE_CLEAR_COLOR), lineOpacity(0.18f))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CASING)?.setProperties(lineColor(DAY_ROUTE_CASING_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_CLEAR)?.setProperties(lineColor(DAY_ROUTE_CLEAR_COLOR))
                style.getLayerAs<LineLayer>(LYR_ROUTE_MOD)?.setProperties(lineColor(modColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SLOW)?.setProperties(lineColor(slowColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_HEAVY)?.setProperties(lineColor(heavyColor))
                style.getLayerAs<LineLayer>(LYR_ROUTE_SHEEN)?.setProperties(lineColor("#FFFFFF"), lineOpacity(0.42f))
            }
            if (st.routeCache != null) {
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = st.lastGradientProgressFrac,
                    trafficSpans = st.activeTrafficSpans,
                    isDark = isDark,
                    includeTrafficInCore = st.lastRouteIsNav,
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
        isDark: Boolean = true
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
            st.lastStructuralTrimTimeMs = 0L
            st.lastTrafficSig = ""
            st.routeCache = null
            st.lastAltPillsSig = ""
            st.lastTurnArrowSig = ""
            st.lastTurnArrowGeomSig = ""
            st.lastTurnArrowGeom = null
            st.lastTurnArrowVisible = false
            st.lastTurnArrowHeadLarge = false
            st.lastTurnArrowOpacityBucket = -1
            st.lastTurnArrowScaleBucket = -1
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
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_LINE)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_TURN_ARROW_HEAD)?.setGeoJson(emptyFeatureCollection)
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_SHADOW)?.setProperties(lineOpacity(0f))
                style.getLayerAs<LineLayer>(LYR_TURN_ARROW_LINE)?.setProperties(lineOpacity(0f))
                style.getLayerAs<SymbolLayer>(LYR_TURN_ARROW_HEAD)?.setProperties(iconOpacity(0f))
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
                    if (altPair != null) {
                        st.lastAltClippedSig = altPair.second
                        style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)?.setGeoJson(altPair.first)
                    }
                    st.activeTrafficSpans = updatedSpans
                    st.lastTrafficSig = trafficKey
                    // Merge fresh traffic colors directly into the GPU line-gradient on LYR_ROUTE_CLEAR
                    // while preserving the current passed-route progress prefix.
                    applyRouteTrimGradients(
                        style = style,
                        progressFrac = st.lastGradientProgressFrac,
                        trafficSpans = updatedSpans,
                        isDark = isDark,
                        includeTrafficInCore = true,
                        routeLengthMeters = st.baseRouteLengthM
                    )
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(emptyFeatureCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(emptyFeatureCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(emptyFeatureCollection)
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
                st.lastStructuralTrimTimeMs = SystemClock.uptimeMillis()
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = 0.0,
                    trafficSpans = initialTrafficSpans,
                    isDark = isDark,
                    includeTrafficInCore = isNav,
                    routeLengthMeters = st.baseRouteLengthM
                )
                if (isNav) {
                    // Active nav renders clear + moderate/slow/heavy traffic bands via GPU line-gradient
                    // on LYR_ROUTE_CLEAR so passed traffic never leaves an untrimmed tail behind the car.
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(emptyFeatureCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(emptyFeatureCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(emptyFeatureCollection)
                } else {
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD)?.setGeoJson(modCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_SLOW)?.setGeoJson(slowCollection)
                    style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY)?.setGeoJson(heavyCollection)
                }
                val connSrc = style.getSourceAs<GeoJsonSource>(SRC_DEST_CONNECTOR)
                if (destConnectorFeature != null) {
                    connSrc?.setGeoJson(destConnectorFeature)
                } else {
                    connSrc?.setGeoJson(emptyFeatureCollection)
                }
                style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(destFeature)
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
        val st = stateFor(style)
        val cache = st.routeCache ?: return
        if (cache.smoothedPoints.size < 2) return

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

        // Anchor vertex 0 of SRC_ROUTE_BASE cleanly 1.5m BEHIND the puck center (tucked directly
        // beneath the car body / arrow base) with progressFrac = 0.0 (100% opaque texel[0]!).
        // Why: MapLibre's 256-texel line-gradient texture has 82m/texel on a 21 km route, so a
        // non-zero transparent prefix on a long LineString erases 20-40m AHEAD of the puck and
        // snaps backward across async GeoJSON chops. Reusing pre-built smoothedMapLibrePts gives
        // exact meter-accurate trimming at every route length while preserving all traffic colors!
        val nextAlongM: Double
        var cachedProj: SegmentProjection? = null
        if (knownAlongMeters.isFinite() && knownAlongMeters >= 0.0) {
            nextAlongM = knownAlongMeters.coerceIn(0.0, cache.smoothedCumulativeDistances.lastOrNull() ?: knownAlongMeters)
        } else {
            val proj = projectOntoPolyline(cache.smoothedPoints, point, effectiveHint) ?: return
            cachedProj = proj
            nextAlongM = computeAlongDistance(cache.smoothedPoints, cache.smoothedCumulativeDistances, proj.segmentIndex, proj.projected)
        }

        val anchorAlongM = (nextAlongM - ROUTE_BEHIND_PUCK_ANCHOR_M).coerceAtLeast(0.0)
        if (st.lastTrimmedAlongM >= 0.0 && anchorAlongM < st.lastTrimmedAlongM) {
            return
        }
        val movedSinceTrimM = if (st.lastTrimmedAlongM >= 0.0) anchorAlongM - st.lastTrimmedAlongM else Double.MAX_VALUE
        val elapsedMs = nowMs - st.lastTrimTimeMs
        if (movedSinceTrimM < TRIM_MIN_MOVE_M) return
        if (movedSinceTrimM < TRIM_FAST_MOVE_M && elapsedMs < TRIM_MIN_INTERVAL_MS) return

        val jobRouteKey = cache.key
        st.trimJob?.cancel()
        st.trimJob = computeScope.launch {
            val cum = cache.smoothedCumulativeDistances
            val totalSmoothedLen = cum.lastOrNull() ?: return@launch
            val clampedAnchor = anchorAlongM.coerceIn(0.0, (totalSmoothedLen - 0.5).coerceAtLeast(0.0))
            // Binary-search exact segment at clampedAnchor on the smoothed polyline
            var lo = 0
            var hi = (cum.size - 2).coerceAtLeast(0)
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (cum[mid] <= clampedAnchor) lo = mid else hi = mid - 1
            }
            val segIdx = lo
            val segStartD = cum[segIdx]
            val segEndD = cum.getOrElse(segIdx + 1) { segStartD }
            val segLen = (segEndD - segStartD).coerceAtLeast(1e-6)
            val segT = ((clampedAnchor - segStartD) / segLen).coerceIn(0.0, 1.0)
            val a = cache.smoothedPoints[segIdx]
            val b = cache.smoothedPoints[(segIdx + 1).coerceAtMost(cache.smoothedPoints.lastIndex)]
            val splitGeo = GeoPoint(
                lat = a.lat + (b.lat - a.lat) * segT,
                lon = a.lon + (b.lon - a.lon) * segT
            )

            // Reuse pre-converted cache.smoothedMapLibrePts (zero Point.fromLngLat loop!)
            val allMl = cache.smoothedMapLibrePts
            val startIdx = if (segT > 1.0 - 1e-4 && segIdx + 1 < allMl.lastIndex) segIdx + 2 else segIdx + 1
            if (startIdx > allMl.lastIndex) return@launch
            val remainingMl = ArrayList<Point>(allMl.size - startIdx + 1)
            remainingMl.add(Point.fromLngLat(splitGeo.lon, splitGeo.lat))
            remainingMl.addAll(allMl.subList(startIdx, allMl.size))
            if (remainingMl.size < 2) return@launch

            val aheadFeature = Feature.fromGeometry(LineString.fromLngLats(remainingMl))
            val newBaseLen = (totalSmoothedLen - clampedAnchor).coerceAtLeast(1.0)
            val nextSpans = buildTrafficGradientSpans(
                cumulativeDistances = cum,
                trafficSections = cache.trafficSections,
                baseStartAlongM = clampedAnchor
            )

            runOnMainIfLoaded(style) {
                if (st.lastRouteKey != jobRouteKey) return@runOnMainIfLoaded
                if (st.lastTrimmedAlongM >= 0.0 && clampedAnchor < st.lastTrimmedAlongM) return@runOnMainIfLoaded
                val applyNow = SystemClock.uptimeMillis()
                st.lastTrimmedLat = splitGeo.lat
                st.lastTrimmedLon = splitGeo.lon
                st.lastTrimmedSegIdx = segIdx
                st.lastTrimmedAlongM = clampedAnchor
                st.lastTrimTimeMs = applyNow
                st.lastStructuralTrimTimeMs = applyNow
                st.baseRouteStartAlongM = clampedAnchor
                st.baseRouteLengthM = newBaseLen
                st.lastGradientAlongM = nextAlongM
                st.lastGradientProgressFrac = 0.0
                style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE)?.setGeoJson(aheadFeature)
                st.activeTrafficSpans = nextSpans
                val isDark = st.lastRouteThemeIsDark ?: true
                // Structural trims replace the complete GeoJSON LineString. Reset every gradient
                // layer to progress 0.0 on the new remaining-route length, not only the clear layer.
                applyRouteTrimGradients(
                    style = style,
                    progressFrac = 0.0,
                    trafficSpans = nextSpans,
                    isDark = isDark,
                    includeTrafficInCore = st.lastRouteIsNav,
                    routeLengthMeters = newBaseLen
                )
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
            val st = stateFor(style)
            if (maneuverPoint == null && st.lastTurnArrowSig == "empty") return@runOnMainIfLoaded
            ensureLayers(style)
            val cache = st.routeCache
            val smoothedPoints = cache?.smoothedPoints.orEmpty()
            val visuals = if (maneuverPoint == null || smoothedPoints.size < 2) {
                TurnArrowVisuals(visible = false, opacity = 0f, headScale = TURN_ARROW_SCALE_MIN)
            } else {
                computeTurnArrowVisuals(
                    distanceToStepMeters = distanceToStepMeters,
                    currentlyVisible = st.lastTurnArrowVisible
                )
            }
            st.lastTurnArrowVisible = visuals.visible
            st.lastTurnArrowHeadLarge = visuals.visible && visuals.headScale >= 0.50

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

            // Exclude hintSegmentIndex from geometry signature: the turn arrow is anchored at
            // maneuverPoint, so stem geometry only rebuilds once per maneuver.
            val geomSig = "${cache?.key}:${maneuverPoint.lat}:${maneuverPoint.lon}"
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
                    preMeters = TURN_ARROW_PRE_METERS,
                    postMeters = TURN_ARROW_POST_METERS
                )
            } else {
                st.lastTurnArrowGeom
            }

            if (geom == null) {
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
        formatEta: (RoutePlan, Int, Boolean) -> String
    ) {
        if (!style.isFullyLoaded) return
        val st = stateFor(style)
        if (alternatives.size <= 1) {
            if (st.lastAltPillsSig == "empty") return
            st.lastAltPillsSig = "empty"
            st.etaPillJob?.cancel()
            runOnMainIfLoaded(style) {
                ensureLayers(style)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_ETA_PILLS)?.setGeoJson(emptyFeatureCollection)
                style.getSourceAs<GeoJsonSource>(SRC_ALT_FORK_DOTS)?.setGeoJson(emptyFeatureCollection)
            }
            return
        }
        val labels = alternatives.mapIndexed { idx, alt -> formatEta(alt, idx, idx == selectedIndex) }
        val forkBucket = if (isNavigating) activeTraversedIndex / 2 else 0
        val sig = "$selectedIndex|$isDark|$isNavigating|$forkBucket|${alternatives.size}|${labels.joinToString("|")}|${alternatives.first().lengthMeters}"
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
                        activeTraversedIndex = if (isNavigating) activeTraversedIndex else 0
                    ) ?: return@forEachIndexed
                    val gate = clipped.gate
                    val emphasis = AlternativeRoutePolicy.classifyAltRouteEmphasis(
                        altTravelSeconds = alt.travelTimeSeconds,
                        activeTravelSeconds = activeTravelSec ?: alt.travelTimeSeconds
                    )
                    entries.add(
                        PillEntry(
                            idx = idx,
                            pillAnchor = gate.pillAnchor,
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
 * Pure-JVM VSync-aligned frame pacing & stationary battery-sleep policy shared between Phone
 * and Android Auto ChoreographerNavLoop instances:
 * - Stopped/parked (`speed < 1.5 m/s`, ~5.4 km/h) and settled: 0 FPS idle (render on-demand only).
 * - Phone moving: VSync-aligned 60 FPS (`16ms` nominal, `14.5ms` nanos tolerance so 60Hz/120Hz
 *   displays never skip a VSync frame).
 * - Android Auto moving: VSync-aligned 30 FPS straight cruise (`33ms` nominal, `30ms` nanos
 *   tolerance — zero 3:2 pull-down judder against AA's 30/60Hz H.264 encoder), boosting cleanly
 *   to VSync-aligned 60 FPS (`16ms`) during active turns, `< 150m` maneuvers, or camera swoops.
 */
object NavFrameThrottlePolicy {
    const val PHONE_MIN_FRAME_INTERVAL_MS = 16L // 60 FPS VSync-aligned on Phone
    const val CAR_MIN_FRAME_INTERVAL_MS = 33L   // 30 FPS VSync-aligned cruise on Android Auto
    const val PHONE_ACTIVE_MOTION_INTERVAL_MS = 16L // 60 FPS active motion on Phone
    const val CAR_ACTIVE_MOTION_INTERVAL_MS = 16L   // 60 FPS active turn / < 150m / swoop on AA
    const val VSYNC_TOLERANCE_60FPS_NS = 14_500_000L // 14.5 ms -> never skips 16.67ms VSync
    const val VSYNC_TOLERANCE_30FPS_NS = 30_000_000L // 30.0 ms -> never slips 33.33ms to 50ms
    const val TURN_BOOST_BEARING_RATE_DEG_PER_SEC = 4.0f
    const val TURN_BOOST_BEARING_DELTA_DEG = 2.0f
    const val TURN_BOOST_DISTANCE_TO_STEP_M = 150
    const val TURN_BOOST_HOLDOVER_MS = 350L
    const val STATIONARY_SPEED_MPS = 1.5f
    const val STATIONARY_SPEED_KMH = 5.4f
    const val STATIONARY_MOVE_THRESHOLD_M = 1.5
    const val STATIONARY_HEADING_THRESHOLD_DEG = 2f

    fun effectiveMinFrameIntervalMs(
        baseMinIntervalMs: Long,
        isSwooping: Boolean,
        bearingDeltaDeg: Float,
        dtSec: Float,
        distanceToNextStepMeters: Int = Int.MAX_VALUE
    ): Long {
        val safeBase = baseMinIntervalMs.coerceAtLeast(PHONE_ACTIVE_MOTION_INTERVAL_MS)
        val absDelta = if (bearingDeltaDeg.isFinite()) kotlin.math.abs(bearingDeltaDeg) else 0f
        val safeDt = if (dtSec.isFinite() && dtSec > 0.001f) dtSec else (safeBase / 1000f)
        val bearingRate = absDelta / safeDt
        val isTurning = absDelta >= TURN_BOOST_BEARING_DELTA_DEG ||
            bearingRate >= TURN_BOOST_BEARING_RATE_DEG_PER_SEC
        val isNearManeuver = distanceToNextStepMeters in 1..TURN_BOOST_DISTANCE_TO_STEP_M
        if (!isSwooping && !isTurning && !isNearManeuver) return safeBase
        return minOf(safeBase, CAR_ACTIVE_MOTION_INTERVAL_MS)
    }

    fun shouldIdleStopped(speedMps: Float, isSwooping: Boolean, interpFrac: Float): Boolean {
        if (isSwooping || interpFrac < 1f) return false
        return !speedMps.isFinite() || speedMps < STATIONARY_SPEED_MPS
    }

    fun shouldDispatchFrame(elapsedMsSinceLastDispatch: Long, minIntervalMs: Long): Boolean {
        if (elapsedMsSinceLastDispatch < 0L) return true
        return elapsedMsSinceLastDispatch >= minIntervalMs
    }

    /**
     * VSync-aligned nanosecond dispatch gate eliminating integer-millisecond phase truncation
     * and 3:2 pull-down judder on 60Hz/120Hz phones and Android Auto surfaces.
     */
    fun shouldDispatchFrameNanos(elapsedNanosSinceLastDispatch: Long, minIntervalMs: Long): Boolean {
        if (elapsedNanosSinceLastDispatch < 0L) return true
        val thresholdNs = when {
            minIntervalMs <= PHONE_MIN_FRAME_INTERVAL_MS -> VSYNC_TOLERANCE_60FPS_NS
            minIntervalMs <= CAR_MIN_FRAME_INTERVAL_MS -> VSYNC_TOLERANCE_30FPS_NS
            else -> (minIntervalMs * 1_000_000L - 1_500_000L).coerceAtLeast(VSYNC_TOLERANCE_60FPS_NS)
        }
        return elapsedNanosSinceLastDispatch >= thresholdNs
    }

    fun shouldSkipStationaryRedraw(
        speedKmh: Float,
        interpFrac: Float,
        distanceMovedM: Double,
        headingDeltaDeg: Float
    ): Boolean {
        if (speedKmh >= STATIONARY_SPEED_KMH) return false
        if (interpFrac < 1f) return false
        return distanceMovedM <= STATIONARY_MOVE_THRESHOLD_M &&
            kotlin.math.abs(headingDeltaDeg) <= STATIONARY_HEADING_THRESHOLD_DEG
    }
}

/**
 * VSync-locked Choreographer loop driving continuous velocity-integrated along-route spline glide
 * (on the same 2-pass Chaikin-smoothed polyline rendered on the map), exponential 1 Hz GPS error
 * convergence (`tau = 0.40s`), continuous C1 tangent bearing, GPU route-trim progress, cinematic
 * camera swoops, unified Android Auto free-drive follow, and true 0 FPS stationary sleep.
 */
class ChoreographerNavLoop(
    private val minFrameIntervalMs: Long = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
    private val cameraTargetProvider: com.sahl.maps.nav.NavCameraTargetProvider? = null,
    private val onFrame: (FrameState) -> Unit
) : Choreographer.FrameCallback {

    internal interface FrameScheduler {
        fun postFrameCallback(callback: Choreographer.FrameCallback)
        fun removeFrameCallback(callback: Choreographer.FrameCallback)
    }

    private object DefaultChoreographerScheduler : FrameScheduler {
        override fun postFrameCallback(callback: Choreographer.FrameCallback) {
            Choreographer.getInstance().postFrameCallback(callback)
        }

        override fun removeFrameCallback(callback: Choreographer.FrameCallback) {
            Choreographer.getInstance().removeFrameCallback(callback)
        }
    }

    @Volatile
    internal var frameScheduler: FrameScheduler = DefaultChoreographerScheduler

    @Volatile
    private var hostActive: Boolean = true

    val isHostActive: Boolean
        get() = hostActive

    val isRunning: Boolean
        get() = running

    fun setHostActive(active: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            hostActive = active
            if (!active) {
                mainHandler.post { cancel() }
            }
            return
        }
        hostActive = active
        if (!active) {
            cancel()
        }
    }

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
        val haloPulseScale: Float = 1f,
        val alongRouteMeters: Double = Double.NaN,
        val isFreeDriveFollow: Boolean = false,
        val relativeYawDeg: Float = 0f
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastFrameNanos = 0L
    private var lastDispatchedFrameNanos = 0L
    private var lastDispatchedPoint: GeoPoint? = null
    private var lastDispatchedBearing = Float.NaN

    private var targetPoint: GeoPoint? = null
    private var targetBearing = 0f
    private var targetAccuracy = 15f

    private var hasArcGlide = false
    private var currentAlongM = Double.NaN
    private var anchorFixAlongM = Double.NaN
    private var anchorFixMonoNanos = UNINITIALIZED_NANOS
    private var anchorFixRealtimeNanos = UNINITIALIZED_NANOS
    private var fixStartMonoNanos = UNINITIALIZED_NANOS
    private var fixStartRealtimeNanos = UNINITIALIZED_NANOS

    private var currentPuckPoint: GeoPoint? = null
    private var currentPuckBearing = 0f
    private var currentPuckAccuracy = 15f

    private var speedKmh = 0f
    private var smoothedSpeedMps = 0f
    private var lastFixSpeedMps = 0f
    private var prevFixSpeedMps: Float? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var cachedSmoothedPoints: List<GeoPoint> = emptyList()
    private var cachedOrigToSmoothed: IntArray = IntArray(0)
    private var cachedGeom: com.sahl.maps.nav.PrecomputedRouteGeometry? = null
    private var cachedRouteRef: List<GeoPoint>? = null
    private var cachedRouteGeomSig: String? = null
    private var wasSnappedOnRoute: Boolean = false
    private var hintSegmentIndex = 0
    private var isActiveNav = false
    private var isFreeDriveFollow = false
    private var distanceToNextStepMeters = Int.MAX_VALUE
    private var upcomingManeuver: ManeuverKind? = null

    private var cameraInitialized = false
    private var cameraBearing = 0f
    private var cameraZoom = 17.6
    private var cameraPitch = 52.0
    private var cameraTargetLat = Double.NaN
    private var cameraTargetLon = Double.NaN
    private var smoothedLookAheadM = 0.0

    private var swoopFromPose: MapRouteRenderer.CameraPose? = null
    private var swoopStartMonoNanos = UNINITIALIZED_NANOS
    private var swoopStartRealtimeNanos = UNINITIALIZED_NANOS
    private var swoopDurationNanos = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS * 1_000_000L
    private var turnBoostUntilMonoNanos = UNINITIALIZED_NANOS
    private var turnBoostUntilRealtimeNanos = UNINITIALIZED_NANOS
    private var lastMotionBearingDeltaDeg = 0f
    private var lastMotionDtSec = 1f / 60f

    internal val isSwoopActive: Boolean
        get() = swoopFromPose != null

    internal val isLoopRunning: Boolean
        get() = running

    internal val hasActiveTarget: Boolean
        get() = currentPuckPoint != null && targetPoint != null

    fun cancelCameraSwoop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancelCameraSwoop() }
            return
        }
        swoopFromPose = null
        swoopStartMonoNanos = UNINITIALIZED_NANOS
        swoopStartRealtimeNanos = UNINITIALIZED_NANOS
    }

    private fun mappedSmoothedHint(rawHint: Int): Int {
        val geom = cachedGeom ?: return rawHint.coerceAtLeast(0)
        val maxSeg = (geom.points.size - 2).coerceAtLeast(0)
        if (cachedOrigToSmoothed.isEmpty()) return rawHint.coerceIn(0, maxSeg)
        val clampedRaw = rawHint.coerceIn(0, cachedOrigToSmoothed.lastIndex)
        return cachedOrigToSmoothed[clampedRaw].coerceIn(0, maxSeg)
    }

    fun onLocationFix(
        target: GeoPoint,
        targetBearing: Float,
        targetAccuracy: Float = 15f,
        speedKmh: Float = 0f,
        routePoints: List<GeoPoint>? = null,
        hintSegmentIndex: Int = 0,
        isActiveNav: Boolean = false,
        distanceToNextStepMeters: Int = Int.MAX_VALUE,
        upcomingManeuver: ManeuverKind? = null,
        speedMps: Float = -1f,
        fixElapsedNanos: Long = 0L,
        isFreeDriveFollow: Boolean = false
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
                    upcomingManeuver,
                    speedMps,
                    fixElapsedNanos,
                    isFreeDriveFollow
                )
            }
            return
        }
        if (!target.lat.isFinite() || !target.lon.isFinite()) return
        if (!hostActive) return

        val safeBearing = if (targetBearing.isFinite()) ((targetBearing % 360f) + 360f) % 360f else currentPuckBearing
        val safeAcc = if (targetAccuracy.isFinite()) targetAccuracy else currentPuckAccuracy
        val safeSpeedKmh = if (speedKmh.isFinite()) speedKmh.coerceAtLeast(0f) else 0f
        val incomingSpeedMps = if (speedMps.isFinite() && speedMps >= 0f) {
            speedMps
        } else {
            safeSpeedKmh / 3.6f
        }

        val prevIsActiveNav = this.isActiveNav
        val prevIsFreeDrive = this.isFreeDriveFollow
        this.speedKmh = maxOf(safeSpeedKmh, incomingSpeedMps * 3.6f)
        val incomingRoute = routePoints.orEmpty()
        if (incomingRoute !== cachedRouteRef) {
            val newGeomSig = routeGeometrySignature(incomingRoute)
            cachedRouteRef = incomingRoute
            if (incomingRoute.size >= 2 && newGeomSig == cachedRouteGeomSig && cachedGeom != null) {
                // Background traffic/faster-route refresh on the same active polyline:
                // preserve cachedGeom and active spline glide with zero visual jump!
            } else {
                cachedRouteGeomSig = newGeomSig
                if (incomingRoute.size >= 2) {
                    val smoothed = MapRouteRenderer.smoothRouteCorners(incomingRoute)
                    cachedSmoothedPoints = smoothed.points
                    cachedOrigToSmoothed = smoothed.originalToSmoothedIndex
                    cachedGeom = GeoMath.precomputeRoute(smoothed.points)
                } else {
                    cachedSmoothedPoints = emptyList()
                    cachedOrigToSmoothed = IntArray(0)
                    cachedGeom = null
                }
                hasArcGlide = false
                currentAlongM = Double.NaN
                anchorFixAlongM = Double.NaN
            }
        }
        this.routePoints = incomingRoute
        this.hintSegmentIndex = hintSegmentIndex
        this.isActiveNav = isActiveNav
        this.isFreeDriveFollow = isFreeDriveFollow && !isActiveNav
        this.distanceToNextStepMeters = distanceToNextStepMeters
        this.upcomingManeuver = upcomingManeuver
        if (!isActiveNav) {
            wasSnappedOnRoute = false
            hasArcGlide = false
            currentAlongM = Double.NaN
            anchorFixAlongM = Double.NaN
        }

        // Preserve current velocity-integrated glide when a background state refresh
        // (e.g. checkFasterRouteIfDue / traffic / alert update) re-emits the exact same target fix.
        if (currentPuckPoint != null && isDuplicateFixTarget(
                currentTarget = targetPoint,
                incomingTarget = target,
                currentTargetBearing = this.targetBearing,
                incomingBearing = safeBearing,
                wasActiveNav = prevIsActiveNav,
                incomingActiveNav = isActiveNav
            ) && prevIsFreeDrive == this.isFreeDriveFollow
        ) {
            return
        }

        val nowRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val nowMonoNanos = System.nanoTime()
        val fixAgeNs = if (fixElapsedNanos > 0L) {
            val ageNs = nowRealtimeNanos - fixElapsedNanos
            if (ageNs in 0L..MAX_FIX_AGE_COMP_NS) ageNs else 0L
        } else {
            0L
        }

        prevFixSpeedMps = if (currentPuckPoint != null) lastFixSpeedMps else null
        lastFixSpeedMps = incomingSpeedMps
        smoothedSpeedMps = when {
            incomingSpeedMps < NavFrameThrottlePolicy.STATIONARY_SPEED_MPS -> incomingSpeedMps
            currentPuckPoint == null || smoothedSpeedMps < NavFrameThrottlePolicy.STATIONARY_SPEED_MPS -> incomingSpeedMps
            else -> smoothedSpeedMps * 0.45f + incomingSpeedMps * 0.55f
        }

        val prev = currentPuckPoint
        if (prev == null) {
            val geom = cachedGeom
            var initPt = target
            var initBearing = safeBearing
            if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
                val initSnap = GeoMath.snapToPolylineBearingAware(
                    point = target,
                    geom = geom,
                    hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                    bearingDeg = safeBearing,
                    hasValidBearing = this.speedKmh >= 3f
                )
                val aligned = GeoMath.isSnapAligned(
                    snap = initSnap,
                    polyline = cachedSmoothedPoints,
                    actualBearingDeg = safeBearing,
                    hasValidBearing = this.speedKmh >= 3f,
                    wasSnapped = true
                )
                if (aligned) {
                    wasSnappedOnRoute = true
                    hasArcGlide = true
                    currentAlongM = initSnap.distanceAlongRouteMeters
                    anchorFixAlongM = initSnap.distanceAlongRouteMeters
                    initPt = initSnap.snappedPoint
                    MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)?.let { initBearing = it }
                }
            }

            currentPuckPoint = initPt
            currentPuckBearing = initBearing
            currentPuckAccuracy = safeAcc
            targetPoint = target
            this.targetBearing = safeBearing
            this.targetAccuracy = safeAcc
            anchorFixMonoNanos = nowMonoNanos - fixAgeNs
            anchorFixRealtimeNanos = nowRealtimeNanos - fixAgeNs
            fixStartMonoNanos = nowMonoNanos
            fixStartRealtimeNanos = nowRealtimeNanos

            val (z, p) = if (this.isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(this.speedKmh)
                prof.zoom to prof.tilt
            } else {
                MapRouteRenderer.navAdaptiveCamera(this.speedKmh)
            }
            cameraBearing = initBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true

            val lookAheadM = if (isActiveNav) (18.0 + this.speedKmh * 0.35).coerceIn(18.0, 56.0) else 0.0
            smoothedLookAheadM = lookAheadM
            val camTarget = if (lookAheadM > 0.0) {
                GeoMath.projectPoint(initPt, initBearing.toDouble(), lookAheadM)
            } else initPt
            cameraTargetLat = camTarget.lat
            cameraTargetLon = camTarget.lon
            val initialPose = swoopFromPose?.let { from ->
                val elapsedNs = computeClockSafeElapsedNanos(
                    frameTimeNanos = nowMonoNanos,
                    nowMonoNanos = nowMonoNanos,
                    nowRealtimeNanos = nowRealtimeNanos,
                    startMonoNanos = swoopStartMonoNanos,
                    startRealtimeNanos = swoopStartRealtimeNanos
                )
                val t = (elapsedNs.toDouble() / swoopDurationNanos.toDouble()).coerceIn(0.0, 1.0)
                MapRouteRenderer.interpolateCameraSwoop(
                    from = from,
                    to = MapRouteRenderer.CameraPose(camTarget, cameraBearing, cameraZoom, cameraPitch),
                    progress = t
                )
            }
            lastDispatchedPoint = initPt
            lastDispatchedBearing = initBearing
            val resolvedCamBearing = initialPose?.bearing ?: cameraBearing
            onFrame(
                FrameState(
                    puckPoint = initPt,
                    puckBearing = initBearing,
                    puckAccuracy = safeAcc,
                    cameraTarget = initialPose?.target ?: camTarget,
                    cameraBearing = resolvedCamBearing,
                    cameraZoom = initialPose?.zoom ?: cameraZoom,
                    cameraPitch = initialPose?.pitch ?: cameraPitch,
                    isActiveNav = isActiveNav,
                    hintSegmentIndex = hintSegmentIndex,
                    alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                    isFreeDriveFollow = this.isFreeDriveFollow,
                    relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(resolvedCamBearing, initBearing)
                )
            )
            val movingNow = smoothedSpeedMps >= NavFrameThrottlePolicy.STATIONARY_SPEED_MPS
            if (movingNow || swoopFromPose != null) startLoopIfNeeded()
            return
        }

        val bearingDelta = GeoMath.shortestAngleDelta(currentPuckBearing, safeBearing)
        if (kotlin.math.abs(bearingDelta) >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_DELTA_DEG) {
            val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
            turnBoostUntilMonoNanos = nowMonoNanos + holdNs
            turnBoostUntilRealtimeNanos = nowRealtimeNanos + holdNs
            lastMotionBearingDeltaDeg = bearingDelta
        }

        targetPoint = target
        this.targetBearing = safeBearing
        this.targetAccuracy = safeAcc
        anchorFixMonoNanos = nowMonoNanos - fixAgeNs
        anchorFixRealtimeNanos = nowRealtimeNanos - fixAgeNs
        fixStartMonoNanos = nowMonoNanos
        fixStartRealtimeNanos = nowRealtimeNanos

        // Snap incoming GPS anchor onto the SAME smoothed polyline used for rendering.
        val geom = cachedGeom
        val hasValidBrng = this.speedKmh >= 3f
        val inRoundaboutApproach = upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..65
        if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
            val mappedHint = mappedSmoothedHint(hintSegmentIndex)
            val targetSnap = GeoMath.snapToPolylineBearingAware(
                point = target,
                geom = geom,
                hintSegmentIndex = mappedHint,
                bearingDeg = safeBearing,
                hasValidBearing = hasValidBrng,
                maxForwardWindowMeters = if (inRoundaboutApproach) 70.0 else 260.0
            )
            val targetAligned = inRoundaboutApproach && targetSnap.distanceOffRouteMeters <= 50.0 ||
                GeoMath.isSnapAligned(
                    snap = targetSnap,
                    polyline = cachedSmoothedPoints,
                    actualBearingDeg = safeBearing,
                    hasValidBearing = hasValidBrng,
                    wasSnapped = wasSnappedOnRoute
                )
            wasSnappedOnRoute = targetAligned
            if (targetAligned) {
                if (!hasArcGlide || !currentAlongM.isFinite()) {
                    val prevSnap = GeoMath.snapToPolylineBearingAware(
                        point = prev,
                        geom = geom,
                        hintSegmentIndex = mappedHint,
                        bearingDeg = currentPuckBearing,
                        hasValidBearing = hasValidBrng,
                        maxForwardWindowMeters = if (inRoundaboutApproach) 70.0 else 260.0
                    )
                    currentAlongM = prevSnap.distanceAlongRouteMeters
                }
                anchorFixAlongM = targetSnap.distanceAlongRouteMeters
                hasArcGlide = true
            } else {
                hasArcGlide = false
                currentAlongM = Double.NaN
                anchorFixAlongM = Double.NaN
            }
        } else {
            hasArcGlide = false
            currentAlongM = Double.NaN
            anchorFixAlongM = Double.NaN
        }

        if (!cameraInitialized) {
            val (z, p) = if (this.isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(this.speedKmh)
                prof.zoom to prof.tilt
            } else {
                MapRouteRenderer.navAdaptiveCamera(this.speedKmh)
            }
            cameraBearing = safeBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true
        }
        startLoopIfNeeded()
    }

    /**
     * Begins a cinematic cubic ease-out camera swoop from the live map camera pose into the
     * active driving camera target (tracking any moving vehicle seamlessly during the swoop).
     *
     * Records BOTH `CLOCK_MONOTONIC` (`System.nanoTime()`) and `CLOCK_BOOTTIME`
     * (`SystemClock.elapsedRealtimeNanos()`) start anchors so `doFrame(frameTimeNanos)` never
     * freezes at `t = 0.0` on Android devices whose deep-sleep offset separates those clocks.
     * When [resetLiveCameraTarget] is true (e.g. Recenter / Start Navigation), snaps internal
     * target zoom/pitch/bearing immediately to the crisp driving pose so the swoop lands
     * directly on the vehicle without trailing lag.
     */
    fun startCameraSwoopFrom(
        currentTarget: GeoPoint,
        currentBearing: Float,
        currentZoom: Double,
        currentPitch: Double,
        durationMs: Long = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS,
        resetLiveCameraTarget: Boolean = false
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                startCameraSwoopFrom(
                    currentTarget,
                    currentBearing,
                    currentZoom,
                    currentPitch,
                    durationMs,
                    resetLiveCameraTarget
                )
            }
            return
        }
        if (!currentTarget.lat.isFinite() || !currentTarget.lon.isFinite() ||
            !currentBearing.isFinite() || !currentZoom.isFinite() || !currentPitch.isFinite()
        ) return

        val normBearing = ((currentBearing % 360f) + 360f) % 360f
        swoopFromPose = MapRouteRenderer.CameraPose(
            target = currentTarget,
            bearing = normBearing,
            zoom = currentZoom,
            pitch = currentPitch
        )
        swoopStartMonoNanos = System.nanoTime()
        swoopStartRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        swoopDurationNanos = durationMs.coerceIn(200L, 1500L) * 1_000_000L

        if (resetLiveCameraTarget) {
            val desiredBearing = if (currentPuckBearing.isFinite()) currentPuckBearing else targetBearing
            if (desiredBearing.isFinite()) {
                cameraBearing = ((desiredBearing % 360f) + 360f) % 360f
            }
            if (isActiveNav) {
                val provided = cameraTargetProvider?.target(
                    speedKmh = speedKmh,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    upcomingManeuver = upcomingManeuver
                )
                val (targetZ, targetP) = if (provided != null) {
                    provided.zoom to provided.pitch
                } else {
                    MapRouteRenderer.navAdaptiveCamera(
                        speedKmh = speedKmh,
                        distanceToNextStepMeters = distanceToNextStepMeters,
                        upcomingManeuver = upcomingManeuver
                    )
                }
                cameraZoom = targetZ
                cameraPitch = targetP
                smoothedLookAheadM = provided?.lookAheadMeters
                    ?: (18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0)
            } else if (isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(speedKmh)
                cameraZoom = prof.zoom
                cameraPitch = prof.tilt
                smoothedLookAheadM = 0.0
            }
        }
        cameraInitialized = true
        // Reset last dispatched timestamp so frame 1 of the swoop renders immediately, even when
        // waking from 0 FPS stationary sleep.
        lastDispatchedFrameNanos = 0L
        lastFrameNanos = 0L
        if (hostActive) {
            startLoopIfNeeded()
        }
    }

    fun updateBearingImmediate(bearing: Float) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateBearingImmediate(bearing) }
            return
        }
        if (!bearing.isFinite()) return
        if (!hostActive) return
        val pt = currentPuckPoint ?: return
        if (running) return
        val norm = ((bearing % 360f) + 360f) % 360f
        if (kotlin.math.abs(GeoMath.shortestAngleDelta(currentPuckBearing, norm)) < 0.5f) return
        currentPuckBearing = norm
        targetBearing = norm
        lastDispatchedBearing = norm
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
                hintSegmentIndex = hintSegmentIndex,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(cameraBearing, norm)
            )
        )
    }

    fun snapCameraTo(point: GeoPoint, bearing: Float, zoom: Double, pitch: Double) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { snapCameraTo(point, bearing, zoom, pitch) }
            return
        }
        if (!hostActive) return
        swoopFromPose = null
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
                hintSegmentIndex = hintSegmentIndex,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(cameraBearing, currentPuckBearing)
            )
        )
    }

    private fun startLoopIfNeeded() {
        if (!hostActive || running) return
        running = true
        lastFrameNanos = 0L
        frameScheduler.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running || !hostActive) {
            running = false
            return
        }

        val nowMonoNanos = System.nanoTime()
        val nowRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val useRealtimeDomain = isFrameTimeInRealtimeDomain(frameTimeNanos, nowMonoNanos, nowRealtimeNanos)
        val activeTurnBoostUntil = if (useRealtimeDomain) turnBoostUntilRealtimeNanos else turnBoostUntilMonoNanos
        val activeFixStartNanos = if (useRealtimeDomain) fixStartRealtimeNanos else fixStartMonoNanos
        val activeAnchorFixNanos = if (useRealtimeDomain) anchorFixRealtimeNanos else anchorFixMonoNanos

        val swoopFrom = swoopFromPose
        val swoopActive = swoopFrom != null
        val inTurnBoostWindow = activeTurnBoostUntil != UNINITIALIZED_NANOS &&
            frameTimeNanos <= activeTurnBoostUntil &&
            (activeTurnBoostUntil - frameTimeNanos) <= NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 2_000_000L
        val effectiveIntervalMs = NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
            baseMinIntervalMs = minFrameIntervalMs,
            isSwooping = swoopActive || inTurnBoostWindow,
            bearingDeltaDeg = lastMotionBearingDeltaDeg,
            dtSec = lastMotionDtSec,
            distanceToNextStepMeters = if (isActiveNav) distanceToNextStepMeters else Int.MAX_VALUE
        )

        // VSync-aligned nanosecond frame pacing: 60 FPS on Phone, 30/60 FPS VSync-locked on AA.
        if (lastDispatchedFrameNanos > 0L) {
            val elapsedSinceDispatchNs = frameTimeNanos - lastDispatchedFrameNanos
            if (!NavFrameThrottlePolicy.shouldDispatchFrameNanos(elapsedSinceDispatchNs, effectiveIntervalMs)) {
                frameScheduler.postFrameCallback(this)
                return
            }
        }

        // Strict frameTimeNanos delta (never mixes CLOCK_BOOTTIME and CLOCK_MONOTONIC).
        val dtSec = when {
            lastFrameNanos > 0L && frameTimeNanos > lastFrameNanos ->
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.001, 0.1).toFloat()
            activeFixStartNanos != UNINITIALIZED_NANOS && frameTimeNanos > activeFixStartNanos ->
                ((frameTimeNanos - activeFixStartNanos) / 1_000_000_000.0).coerceIn(0.001, 0.1).toFloat()
            else -> (effectiveIntervalMs / 1000f).coerceIn(0.008f, 0.05f)
        }
        lastFrameNanos = frameTimeNanos

        val tp = targetPoint
        val curPt = currentPuckPoint
        if (tp == null || curPt == null) {
            running = false
            return
        }

        val isMoving = smoothedSpeedMps >= NavFrameThrottlePolicy.STATIONARY_SPEED_MPS
        val elapsedSinceFixSec = if (activeAnchorFixNanos != UNINITIALIZED_NANOS && frameTimeNanos >= activeAnchorFixNanos) {
            ((frameTimeNanos - activeAnchorFixNanos) / 1_000_000_000.0).coerceIn(0.0, MAX_PREDICTION_HORIZON_SEC)
        } else 0.0

        val brakingFactor = computeBrakingFactor(lastFixSpeedMps, prevFixSpeedMps)
        val effectiveVelMps = if (isMoving) smoothedSpeedMps.toDouble() * brakingFactor else 0.0
        val maxLeadBeforeTurnM = computeTurnOvershootCeilingMeters(
            isActiveNav = isActiveNav,
            upcomingManeuver = upcomingManeuver,
            distanceToNextStepMeters = distanceToNextStepMeters
        )
        val allowedLeadM = minOf(
            (effectiveVelMps * elapsedSinceFixSec).coerceIn(0.0, MAX_PREDICTION_LEAD_M),
            maxLeadBeforeTurnM
        )
        val convAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / ERROR_CONVERGENCE_TAU_SEC)

        var splineTangentBearing: Float? = null
        val geom = cachedGeom
        val puckPt: GeoPoint
        val positionSettled: Boolean

        if (isActiveNav && hasArcGlide && geom != null && cachedSmoothedPoints.size >= 2 &&
            currentAlongM.isFinite() && anchorFixAlongM.isFinite()
        ) {
            val totalLen = geom.totalLengthMeters
            val predictedTargetAlongM = (anchorFixAlongM + allowedLeadM).coerceIn(0.0, totalLen)
            val maxCeilingAlongM = minOf(totalLen, anchorFixAlongM + minOf(MAX_PREDICTION_LEAD_M, maxLeadBeforeTurnM))
            val posErrorM = predictedTargetAlongM - currentAlongM

            currentAlongM = when {
                !isMoving -> {
                    val diff = anchorFixAlongM - currentAlongM
                    if (kotlin.math.abs(diff) <= SETTLED_POSITION_EPSILON_M) anchorFixAlongM
                    else currentAlongM + diff * convAlpha
                }
                kotlin.math.abs(posErrorM) > HARD_TELEPORT_SNAP_M -> predictedTargetAlongM
                posErrorM < 0.0 && posErrorM > -BACKWARD_CRAWL_HOLD_M -> {
                    // Slightly ahead of the arriving 1 Hz fix: never reverse visually; ease forward
                    // at reduced pace until GPS naturally catches up.
                    (currentAlongM + effectiveVelMps * dtSec * 0.45).coerceAtMost(maxCeilingAlongM)
                }
                else -> {
                    val velStep = if (currentAlongM < maxCeilingAlongM) effectiveVelMps * dtSec else 0.0
                    val afterVel = currentAlongM + velStep
                    val residualErr = predictedTargetAlongM - afterVel
                    (afterVel + residualErr * convAlpha).coerceIn(0.0, maxCeilingAlongM)
                }
            }

            val sampled = GeoMath.pointAtDistanceAlongRoute(geom, currentAlongM)
            if (sampled != null) {
                puckPt = sampled.first
                splineTangentBearing = MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)
                    ?: geom.segmentBearings.getOrNull(sampled.second)?.takeIf { it.isFinite() }
            } else {
                puckPt = tp
            }
            positionSettled = !isMoving && kotlin.math.abs(anchorFixAlongM - currentAlongM) <= SETTLED_POSITION_EPSILON_M
        } else {
            val predictedTarget = if (isMoving && allowedLeadM > 0.0) {
                GeoMath.projectPoint(tp, targetBearing.toDouble(), allowedLeadM)
            } else {
                tp
            }
            val distToTarget = GeoMath.distanceMeters(curPt, predictedTarget)
            var nextPt = when {
                distToTarget > HARD_TELEPORT_SNAP_M -> predictedTarget
                !isMoving && distToTarget <= SETTLED_POSITION_EPSILON_M -> tp
                isMoving -> {
                    val stepped = GeoMath.projectPoint(curPt, targetBearing.toDouble(), effectiveVelMps * dtSec)
                    GeoPoint(
                        lat = stepped.lat + (predictedTarget.lat - stepped.lat) * convAlpha,
                        lon = stepped.lon + (predictedTarget.lon - stepped.lon) * convAlpha
                    )
                }
                else -> GeoPoint(
                    lat = curPt.lat + (tp.lat - curPt.lat) * convAlpha,
                    lon = curPt.lon + (tp.lon - curPt.lon) * convAlpha
                )
            }
            if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
                val snap = GeoMath.snapToPolylineBearingAware(
                    point = nextPt,
                    geom = geom,
                    hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                    bearingDeg = targetBearing,
                    hasValidBearing = speedKmh >= 3f
                )
                if (GeoMath.isSnapAligned(
                        snap = snap,
                        polyline = cachedSmoothedPoints,
                        actualBearingDeg = targetBearing,
                        hasValidBearing = speedKmh >= 3f,
                        wasSnapped = wasSnappedOnRoute
                    )
                ) {
                    wasSnappedOnRoute = true
                    hasArcGlide = true
                    currentAlongM = snap.distanceAlongRouteMeters
                    anchorFixAlongM = snap.distanceAlongRouteMeters
                    nextPt = snap.snappedPoint
                    splineTangentBearing = MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)
                } else {
                    wasSnappedOnRoute = false
                }
            }
            puckPt = nextPt
            positionSettled = !isMoving && GeoMath.distanceMeters(puckPt, tp) <= SETTLED_POSITION_EPSILON_M
        }

        val targetPuckB = MapRouteRenderer.resolveNavigationPuckBearing(
            rawBearing = targetBearing,
            snappedSegmentBearing = splineTangentBearing,
            isActiveNav = isActiveNav
        )
        val puckB = if (currentPuckBearing.isFinite()) {
            val rawDiff = kotlin.math.abs(GeoMath.shortestAngleDelta(currentPuckBearing, targetPuckB))
            // Responsive vehicle steering (tau = 0.08s in active nav / U-turns) decoupled from the
            // trailing chase camera (tau = 0.38s) so 3D turn-in yaw separation opens organically.
            val tau = when {
                isActiveNav || rawDiff > 120f -> MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC
                else -> MapRouteRenderer.PUCK_BEARING_SMOOTH_TAU_SEC
            }
            MapRouteRenderer.smoothPuckBearing(currentPuckBearing, targetPuckB, dtSec, tauSec = tau)
        } else {
            targetPuckB
        }
        val puckAcc = currentPuckAccuracy + (targetAccuracy - currentPuckAccuracy) * convAlpha.toFloat()

        // Track heading angular delta for adaptive AA turn FPS boost.
        val frameHeadingDelta = GeoMath.shortestAngleDelta(currentPuckBearing, puckB)
        lastMotionBearingDeltaDeg = frameHeadingDelta
        lastMotionDtSec = dtSec
        if (kotlin.math.abs(frameHeadingDelta) / dtSec >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_RATE_DEG_PER_SEC ||
            kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_DELTA_DEG
        ) {
            val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
            if (useRealtimeDomain) {
                turnBoostUntilRealtimeNanos = frameTimeNanos + holdNs
            } else {
                turnBoostUntilMonoNanos = frameTimeNanos + holdNs
            }
        }

        // True 0 FPS stationary sleep when stopped, settled, and not swooping.
        val interpFrac = if (positionSettled) 1f else 0f
        val prevPt = lastDispatchedPoint
        val prevB = lastDispatchedBearing
        if (!swoopActive && !isMoving && positionSettled && prevPt != null && prevB.isFinite()) {
            val movedM = GeoMath.distanceMeters(prevPt, puckPt)
            val headingDelta = kotlin.math.abs(GeoMath.shortestAngleDelta(prevB, puckB))
            val puckBearingDone = kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) < 0.5f
            if (puckBearingDone && NavFrameThrottlePolicy.shouldSkipStationaryRedraw(speedKmh, interpFrac, movedM, headingDelta)) {
                running = false
                return
            }
        }

        currentPuckPoint = puckPt
        currentPuckBearing = puckB
        currentPuckAccuracy = puckAcc
        lastDispatchedFrameNanos = frameTimeNanos
        lastDispatchedPoint = puckPt
        lastDispatchedBearing = puckB

        val desiredCamTarget = if (isActiveNav) {
            val predLookAhead = (14.0 + speedKmh * 0.12).coerceIn(14.0, 26.0)
            val predBearing = if (distanceToNextStepMeters in 1..80) {
                puckB
            } else {
                MapRouteRenderer.computePredictiveBearing(
                    currentPos = puckPt,
                    fallbackBearing = puckB,
                    routePoints = if (cachedSmoothedPoints.size >= 2) cachedSmoothedPoints else routePoints,
                    hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                    lookAheadMeters = predLookAhead,
                    distanceToNextStepMeters = distanceToNextStepMeters
                )
            }
            val targetCamBearing = if (splineTangentBearing != null) {
                MapRouteRenderer.blendCurveCameraBearing(
                    puckBearing = puckB,
                    predictiveBearing = predBearing,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    blendWeight = MapRouteRenderer.CAMERA_CHASE_CURVE_BLEND_WEIGHT
                )
            } else {
                predBearing
            }
            val prevCamBearing = cameraBearing
            cameraBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = cameraBearing,
                targetDeg = targetCamBearing,
                dtSec = dtSec,
                tauSec = MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC
            )
            val camTurnDelta = kotlin.math.abs(GeoMath.shortestAngleDelta(prevCamBearing, cameraBearing))
            if (camTurnDelta / dtSec >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_RATE_DEG_PER_SEC) {
                val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
                if (useRealtimeDomain) {
                    turnBoostUntilRealtimeNanos = frameTimeNanos + holdNs
                } else {
                    turnBoostUntilMonoNanos = frameTimeNanos + holdNs
                }
            }

            val providedTarget = cameraTargetProvider?.target(
                speedKmh = speedKmh,
                distanceToNextStepMeters = distanceToNextStepMeters,
                upcomingManeuver = upcomingManeuver
            )
            val (targetZ, targetP) = if (providedTarget != null) {
                providedTarget.zoom to providedTarget.pitch
            } else {
                MapRouteRenderer.navAdaptiveCamera(
                    speedKmh = speedKmh,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    upcomingManeuver = upcomingManeuver
                )
            }
            val pitchTau = providedTarget?.pitchTauSec?.coerceAtLeast(0.05) ?: 0.55
            val camAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / pitchTau)
            cameraZoom = MapRouteRenderer.smoothZoomWithHysteresis(
                currentZoom = cameraZoom,
                targetZoom = targetZ,
                dtSec = dtSec,
                deadband = providedTarget?.zoomDeadband ?: MapRouteRenderer.AUTO_ZOOM_DEADBAND,
                tauSec = providedTarget?.zoomTauSec ?: 0.65
            )
            cameraPitch += (targetP - cameraPitch) * camAlpha

            val isTurnApproach = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART &&
                distanceToNextStepMeters in 1..260
            val turnTighten = if (isTurnApproach) {
                (1.0 - distanceToNextStepMeters / 260.0).coerceIn(0.0, 1.0) * 0.35
            } else 0.0
            val targetLookAheadM = providedTarget?.lookAheadMeters
                ?: (((18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0)) * (1.0 - turnTighten))
            smoothedLookAheadM = if (smoothedLookAheadM > 0.0) {
                MapRouteRenderer.smoothScalar(smoothedLookAheadM, targetLookAheadM, dtSec, tauSec = 0.45f)
            } else targetLookAheadM

            // Anchor directly to projected look-ahead of the continuously smoothed puck & camera
            // bearing (no 8..120m threshold toggle -> zero camera velocity kicks).
            val projectedTarget = GeoMath.projectPoint(puckPt, cameraBearing.toDouble(), smoothedLookAheadM)
            cameraTargetLat = projectedTarget.lat
            cameraTargetLon = projectedTarget.lon
            projectedTarget
        } else if (isFreeDriveFollow) {
            // Unified smooth Android Auto free-drive camera following inside ChoreographerNavLoop
            // (eliminates competing animateCamera(450) calls on every 1 Hz fix).
            val profile = FreeDriveCameraPolicy.cameraForSpeed(speedKmh)
            cameraBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = cameraBearing,
                targetDeg = puckB,
                dtSec = dtSec,
                tauSec = MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC
            )
            cameraZoom = MapRouteRenderer.smoothZoomWithHysteresis(
                currentZoom = cameraZoom,
                targetZoom = profile.zoom,
                dtSec = dtSec,
                deadband = MapRouteRenderer.AUTO_ZOOM_DEADBAND,
                tauSec = 0.75
            )
            cameraPitch = MapRouteRenderer.smoothScalar(cameraPitch, profile.tilt, dtSec, tauSec = 0.60f)
            cameraTargetLat = puckPt.lat
            cameraTargetLon = puckPt.lon
            puckPt
        } else {
            puckPt
        }

        // Apply active cinematic camera swoop (e.g. Preview -> Navigating or Recenter) while
        // continuously tracking the live moving driving pose, timed strictly via frameTimeNanos.
        val outTarget: GeoPoint
        val outBearing: Float
        val outZoom: Double
        val outPitch: Double
        var stillSwooping = false
        if (swoopFrom != null && (isActiveNav || isFreeDriveFollow)) {
            val activeSwoopStart = if (useRealtimeDomain) swoopStartRealtimeNanos else swoopStartMonoNanos
            // Guard against synthetic test clocks or any unexpected clock skew: re-latch to frameTimeNanos
            // if the start anchor is in the future or unreasonably far (> 60s) from frameTimeNanos.
            val skewNs = if (activeSwoopStart == UNINITIALIZED_NANOS) Long.MAX_VALUE
            else kotlin.math.abs(frameTimeNanos - activeSwoopStart)
            val resolvedSwoopStart = if (activeSwoopStart == UNINITIALIZED_NANOS ||
                frameTimeNanos < activeSwoopStart ||
                skewNs > CLOCK_DOMAIN_MAX_SKEW_NS
            ) {
                if (useRealtimeDomain) swoopStartRealtimeNanos = frameTimeNanos
                else swoopStartMonoNanos = frameTimeNanos
                frameTimeNanos
            } else {
                activeSwoopStart
            }
            val swoopElapsedNs = (frameTimeNanos - resolvedSwoopStart).coerceAtLeast(0L)
            val swoopT = (swoopElapsedNs.toDouble() / swoopDurationNanos.toDouble()).coerceIn(0.0, 1.0)
            val livePose = MapRouteRenderer.CameraPose(
                target = desiredCamTarget,
                bearing = cameraBearing,
                zoom = cameraZoom,
                pitch = cameraPitch
            )
            val blended = MapRouteRenderer.interpolateCameraSwoop(swoopFrom, livePose, swoopT)
            outTarget = blended.target
            outBearing = blended.bearing
            outZoom = blended.zoom
            outPitch = blended.pitch
            if (swoopT >= 1.0) {
                swoopFromPose = null
                swoopStartMonoNanos = UNINITIALIZED_NANOS
                swoopStartRealtimeNanos = UNINITIALIZED_NANOS
                cameraTargetLat = livePose.target.lat
                cameraTargetLon = livePose.target.lon
            } else {
                stillSwooping = true
            }
        } else {
            if (!isActiveNav && !isFreeDriveFollow) {
                swoopFromPose = null
                swoopStartMonoNanos = UNINITIALIZED_NANOS
                swoopStartRealtimeNanos = UNINITIALIZED_NANOS
            }
            outTarget = desiredCamTarget
            outBearing = cameraBearing
            outZoom = cameraZoom
            outPitch = cameraPitch
        }

        val pulseScale = 1f + 0.06f * kotlin.math.sin((frameTimeNanos / 1_000_000_000.0) * 2.4).toFloat()
        val relYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(outBearing, puckB)

        onFrame(
            FrameState(
                puckPoint = puckPt,
                puckBearing = puckB,
                puckAccuracy = puckAcc,
                cameraTarget = outTarget,
                cameraBearing = outBearing,
                cameraZoom = outZoom,
                cameraPitch = outPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex,
                haloPulseScale = pulseScale,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = relYawDeg
            )
        )

        // True 0 FPS stationary idle when stopped & settled (zero red-light GPU/battery drain).
        val puckBearingSettled = kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) < 0.5f
        val camBearingSettled = (!isFreeDriveFollow && !isActiveNav) ||
            kotlin.math.abs(GeoMath.shortestAngleDelta(cameraBearing, puckB)) < 0.5f
        val keepRunning = !positionSettled ||
            stillSwooping ||
            isMoving ||
            !puckBearingSettled ||
            !camBearingSettled
        if (keepRunning && hostActive) {
            frameScheduler.postFrameCallback(this)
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
        lastDispatchedFrameNanos = 0L
        lastDispatchedPoint = null
        lastDispatchedBearing = Float.NaN
        hasArcGlide = false
        currentAlongM = Double.NaN
        anchorFixAlongM = Double.NaN
        anchorFixMonoNanos = UNINITIALIZED_NANOS
        anchorFixRealtimeNanos = UNINITIALIZED_NANOS
        fixStartMonoNanos = UNINITIALIZED_NANOS
        fixStartRealtimeNanos = UNINITIALIZED_NANOS
        wasSnappedOnRoute = false
        swoopFromPose = null
        swoopStartMonoNanos = UNINITIALIZED_NANOS
        swoopStartRealtimeNanos = UNINITIALIZED_NANOS
        turnBoostUntilMonoNanos = UNINITIALIZED_NANOS
        turnBoostUntilRealtimeNanos = UNINITIALIZED_NANOS
        lastMotionBearingDeltaDeg = 0f
        cameraTargetLat = Double.NaN
        cameraTargetLon = Double.NaN
        smoothedLookAheadM = 0.0
        frameScheduler.removeFrameCallback(this)
    }

    internal companion object {
        internal const val UNINITIALIZED_NANOS = Long.MIN_VALUE
        internal const val CLOCK_DOMAIN_MAX_SKEW_NS = 60_000_000_000L
        internal const val ERROR_CONVERGENCE_TAU_SEC = 0.40

        /**
         * Detects whether [frameTimeNanos] matches `CLOCK_BOOTTIME` (`elapsedRealtimeNanos`) or
         * `CLOCK_MONOTONIC` (`System.nanoTime()`). On real Android devices `Choreographer` passes
         * `CLOCK_MONOTONIC`, which lags `CLOCK_BOOTTIME` by total deep-sleep duration (often hours).
         * Returning the closest domain prevents cross-clock negative deltas from freezing swoops.
         */
        internal fun isFrameTimeInRealtimeDomain(
            frameTimeNanos: Long,
            nowMonoNanos: Long,
            nowRealtimeNanos: Long
        ): Boolean {
            val monoDiff = kotlin.math.abs(frameTimeNanos - nowMonoNanos)
            val realDiff = kotlin.math.abs(frameTimeNanos - nowRealtimeNanos)
            return realDiff < monoDiff
        }

        internal fun computeClockSafeElapsedNanos(
            frameTimeNanos: Long,
            nowMonoNanos: Long,
            nowRealtimeNanos: Long,
            startMonoNanos: Long,
            startRealtimeNanos: Long
        ): Long {
            val useRealtime = isFrameTimeInRealtimeDomain(frameTimeNanos, nowMonoNanos, nowRealtimeNanos)
            val startNs = if (useRealtime) startRealtimeNanos else startMonoNanos
            if (startNs == UNINITIALIZED_NANOS) return 0L
            return (frameTimeNanos - startNs).coerceAtLeast(0L)
        }
        internal const val MAX_PREDICTION_HORIZON_SEC = 1.25
        internal const val MAX_PREDICTION_LEAD_M = 30.0
        internal const val TURN_OVERSHOOT_STOP_MARGIN_M = 15.0
        internal const val SETTLED_POSITION_EPSILON_M = 0.25
        internal const val HARD_TELEPORT_SNAP_M = 120.0
        internal const val BACKWARD_CRAWL_HOLD_M = 10.0
        internal const val MAX_FIX_AGE_COMP_NS = 600_000_000L

        internal fun computeBrakingFactor(currentSpeedMps: Float, prevSpeedMps: Float?): Double {
            if (prevSpeedMps == null || !prevSpeedMps.isFinite() || !currentSpeedMps.isFinite()) return 1.0
            val deltaV = currentSpeedMps - prevSpeedMps
            if (deltaV >= -1.0f) return 1.0
            val decel = (-deltaV - 1.0f).toDouble()
            return (1.0 - decel / 3.0).coerceIn(0.0, 1.0)
        }

        internal fun computeTurnOvershootCeilingMeters(
            isActiveNav: Boolean,
            upcomingManeuver: ManeuverKind?,
            distanceToNextStepMeters: Int
        ): Double {
            if (!isActiveNav) return Double.POSITIVE_INFINITY
            if (upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..65) {
                // Tightly bound velocity extrapolation inside/entering roundabouts so the puck
                // glides monotonically around the circular arc instead of projecting across it.
                return minOf(4.0, (distanceToNextStepMeters.toDouble() - 6.0).coerceAtLeast(0.0))
            }
            val isTurn = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART
            if (!isTurn || distanceToNextStepMeters !in 1 until Int.MAX_VALUE) {
                return Double.POSITIVE_INFINITY
            }
            return (distanceToNextStepMeters.toDouble() - TURN_OVERSHOOT_STOP_MARGIN_M).coerceAtLeast(0.0)
        }

        internal fun routeGeometrySignature(points: List<GeoPoint>): String {
            if (points.isEmpty()) return ""
            val n = points.size
            val indices = intArrayOf(0, n / 4, n / 2, (3 * n) / 4, n - 1)
            val sb = StringBuilder(64).append(n)
            for (idx in indices) {
                val p = points[idx.coerceIn(0, n - 1)]
                sb.append('|')
                    .append((p.lat * 1e6).toLong())
                    .append(',')
                    .append((p.lon * 1e6).toLong())
            }
            return sb.toString()
        }

        internal fun isDuplicateFixTarget(
            currentTarget: GeoPoint?,
            incomingTarget: GeoPoint,
            currentTargetBearing: Float,
            incomingBearing: Float,
            wasActiveNav: Boolean,
            incomingActiveNav: Boolean
        ): Boolean {
            if (currentTarget == null || wasActiveNav != incomingActiveNav) return false
            if (GeoMath.distanceMeters(currentTarget, incomingTarget) >= 0.05) return false
            if (!currentTargetBearing.isFinite() || !incomingBearing.isFinite()) return false
            return kotlin.math.abs(GeoMath.shortestAngleDelta(currentTargetBearing, incomingBearing)) < 0.5f
        }
    }
}
