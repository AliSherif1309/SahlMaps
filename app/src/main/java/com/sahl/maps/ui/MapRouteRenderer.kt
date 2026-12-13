package com.sahl.maps.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.animation.OvershootInterpolator
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.HazardKind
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

    private const val SRC_ALT_ROUTES = "sahl-alt-routes-src"
    private const val SRC_ROUTE_TRAVERSED = "sahl-route-traversed-src"
    private const val SRC_ROUTE_BASE = "sahl-route-base-src"
    private const val SRC_ROUTE_TRAFFIC_MOD = "sahl-route-mod-src"
    private const val SRC_ROUTE_TRAFFIC_HEAVY = "sahl-route-heavy-src"
    private const val SRC_INCIDENTS = "sahl-incidents-src"
    private const val SRC_REPORTS = "sahl-reports-src"
    private const val SRC_USER = "sahl-user-src"
    private const val SRC_DEST = "sahl-dest-src"
    private const val SRC_DROPPED_PIN = "sahl-dropped-pin-src"

    private const val LYR_ALT_ROUTES = "sahl-alt-routes"
    private const val LYR_ROUTE_TRAVERSED = "sahl-route-traversed"
    private const val LYR_ROUTE_GLOW = "sahl-route-glow"
    private const val LYR_ROUTE_CASING = "sahl-route-casing"
    private const val LYR_ROUTE_CLEAR = "sahl-route-clear"
    private const val LYR_ROUTE_MOD = "sahl-route-mod"
    private const val LYR_ROUTE_HEAVY = "sahl-route-heavy"
    private const val LYR_INCIDENTS = "sahl-incidents"
    private const val LYR_REPORTS = "sahl-reports"
    private const val LYR_DEST_GLOW = "sahl-dest-glow"
    private const val LYR_DEST_RING = "sahl-dest-ring"
    private const val LYR_DEST_DOT = "sahl-dest-dot"
    private const val LYR_DROPPED_RING = "sahl-dropped-ring"
    private const val LYR_DROPPED_DOT = "sahl-dropped-dot"
    private const val LYR_USER_HALO = "sahl-user-halo"
    private const val LYR_USER_CHEVRON = "sahl-user-chevron"

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val badgeCache = ConcurrentHashMap<String, Bitmap>()
    private var currentAvatarStyle: NavAvatarStyle = NavAvatarStyle.FLOATING_ARROW_3D
    private var currentAvatarColor: NavAvatarColor = NavAvatarColor.PEARL_WHITE
    private var droppedPinAnimator: ValueAnimator? = null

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

            addSourceIfMissing(style, GeoJsonSource(SRC_ALT_ROUTES))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAVERSED))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_BASE))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_MOD))
            addSourceIfMissing(style, GeoJsonSource(SRC_ROUTE_TRAFFIC_HEAVY))
            addSourceIfMissing(style, GeoJsonSource(SRC_INCIDENTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_REPORTS))
            addSourceIfMissing(style, GeoJsonSource(SRC_DEST))
            addSourceIfMissing(style, GeoJsonSource(SRC_DROPPED_PIN))
            addSourceIfMissing(style, GeoJsonSource(SRC_USER))

            // Inactive alternative routes (muted emerald/slate)
            addLayerIfMissing(
                style,
                LineLayer(LYR_ALT_ROUTES, SRC_ALT_ROUTES).withProperties(
                    lineColor("#4D6E64"),
                    lineOpacity(0.68f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8f, 17 to 11.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )

            // Already-traversed portion dimmed behind the user
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_TRAVERSED, SRC_ROUTE_TRAVERSED).withProperties(
                    lineColor("#5B706A"),
                    lineOpacity(0.42f),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4f, 13 to 7.5f, 17 to 11f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )

            // Active route ahead: soft gold outer glow + warm gold casing + traffic colors
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_GLOW, SRC_ROUTE_BASE).withProperties(
                    lineColor("#D4A359"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 12f, 13 to 21f, 17 to 30f)),
                    lineOpacity(0.26f),
                    lineBlur(8f),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_CASING, SRC_ROUTE_BASE).withProperties(
                    lineColor("#D4A359"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 7.5f, 13 to 13f, 17 to 19f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_CLEAR, SRC_ROUTE_BASE).withProperties(
                    lineColor("#10B981"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8.5f, 17 to 12.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_MOD, SRC_ROUTE_TRAFFIC_MOD).withProperties(
                    lineColor("#F59E0B"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8.5f, 17 to 12.5f)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
            addLayerIfMissing(
                style,
                LineLayer(LYR_ROUTE_HEAVY, SRC_ROUTE_TRAFFIC_HEAVY).withProperties(
                    lineColor("#EF4444"),
                    lineWidth(zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8.5f, 17 to 12.5f)),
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

            // Destination gold pin + soft pulse halo
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_GLOW, SRC_DEST).withProperties(
                    circleRadius(18f),
                    circleColor("#D4A359"),
                    circleOpacity(0.30f),
                    circleBlur(0.8f)
                )
            )
            addLayerIfMissing(
                style,
                CircleLayer(LYR_DEST_RING, SRC_DEST).withProperties(
                    circleRadius(10f),
                    circleColor("#D4A359"),
                    circleStrokeColor("#0E4D3B"),
                    circleStrokeWidth(2.5f)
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

            // User location subtle accuracy halo + directional emerald/gold chevron
            addLayerIfMissing(
                style,
                CircleLayer(LYR_USER_HALO, SRC_USER).withProperties(
                    circleRadius(Expression.coalesce(Expression.get("haloRadius"), Expression.literal(18.0))),
                    circleColor("#0D9488"),
                    circleOpacity(0.20f)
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
        accuracyMeters: Float = 15f
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val src = style.getSourceAs<GeoJsonSource>(SRC_USER) ?: return@runOnMainIfLoaded
            val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
            val safeAcc = if (accuracyMeters.isFinite()) accuracyMeters else 15f
            val clampedAcc = safeAcc.coerceIn(6f, 45f)
            val haloRadiusDp = 14f + ((clampedAcc - 6f) / 39f) * 22f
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
        traversedPointIndex: Int = 0
    ) {
        runOnMainIfLoaded(style) {
            ensureLayers(style)
            val altSrc = style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES) ?: return@runOnMainIfLoaded
            val travSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAVERSED) ?: return@runOnMainIfLoaded
            val baseSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE) ?: return@runOnMainIfLoaded
            val modSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD) ?: return@runOnMainIfLoaded
            val heavySrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY) ?: return@runOnMainIfLoaded
            val destSrc = style.getSourceAs<GeoJsonSource>(SRC_DEST) ?: return@runOnMainIfLoaded

            val validRoutePts = route?.points
                ?.filter { it.lat.isFinite() && it.lon.isFinite() }
                .orEmpty()
            val destPt = route?.destination?.point
            val hasValidDest = destPt != null && destPt.lat.isFinite() && destPt.lon.isFinite()

            if (route == null || validRoutePts.size < 2 || !hasValidDest) {
                val empty = FeatureCollection.fromFeatures(emptyList())
                altSrc.setGeoJson(empty)
                travSrc.setGeoJson(empty)
                baseSrc.setGeoJson(empty)
                modSrc.setGeoJson(empty)
                heavySrc.setGeoJson(empty)
                destSrc.setGeoJson(empty)
                return@runOnMainIfLoaded
            }

            // Render inactive alternative routes in muted emerald/slate
            val altFeatures = alternatives.mapIndexedNotNull { idx, alt ->
                if (idx == selectedIndex) return@mapIndexedNotNull null
                val validAltPts = alt.points.filter { it.lat.isFinite() && it.lon.isFinite() }
                if (validAltPts.size < 2) return@mapIndexedNotNull null
                Feature.fromGeometry(LineString.fromLngLats(validAltPts.map { Point.fromLngLat(it.lon, it.lat) }))
            }
            altSrc.setGeoJson(FeatureCollection.fromFeatures(altFeatures))

            val allPts = validRoutePts.map { Point.fromLngLat(it.lon, it.lat) }
            val splitIdx = traversedPointIndex.coerceIn(0, allPts.lastIndex - 1)

            // Dimmed traversed portion behind user
            if (splitIdx >= 1) {
                travSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(allPts.subList(0, splitIdx + 1))))
            } else {
                travSrc.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            }

            // Remaining active route ahead
            val aheadPts = allPts.subList(splitIdx, allPts.size)
            baseSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(aheadPts)))

            val modFeatures = mutableListOf<Feature>()
            val heavyFeatures = mutableListOf<Feature>()
            for (sec in route.trafficSections) {
                val start = sec.startPointIndex.coerceIn(splitIdx, allPts.lastIndex)
                val end = sec.endPointIndex.coerceIn(start, allPts.lastIndex)
                if (end - start < 1) continue
                val seg = Feature.fromGeometry(LineString.fromLngLats(allPts.subList(start, end + 1)))
                when (sec.level) {
                    CongestionLevel.MODERATE -> modFeatures.add(seg)
                    CongestionLevel.HEAVY -> heavyFeatures.add(seg)
                    CongestionLevel.CLEAR -> Unit
                }
            }
            modSrc.setGeoJson(FeatureCollection.fromFeatures(modFeatures))
            heavySrc.setGeoJson(FeatureCollection.fromFeatures(heavyFeatures))
            destSrc.setGeoJson(
                Feature.fromGeometry(
                    Point.fromLngLat(destPt!!.lon, destPt.lat)
                )
            )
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
