package com.sahl.maps.nav

import android.app.Application
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.text.Spanned
import androidx.car.app.model.CarColor
import androidx.car.app.model.ForegroundCarColorSpan
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.data.VehiclePitchBand
import com.sahl.maps.data.VehicleTurntableCatalog
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavHudTransitionHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoadTestPolishPackV242Test {

    // -------------------------------------------------------------------------
    // 1. 3D Vehicle (White 4x4) — Updated Turntable Assets & +10% Size Stops
    // -------------------------------------------------------------------------

    @Test
    fun white4x4TurntableAssets_all56FilesDecodeWithTransparentCornersAndSolidVehicle() {
        val assetDir = File("src/main/assets/vehicles/white_4x4")
        assertTrue("Expected white_4x4 asset directory at ${assetDir.absolutePath}", assetDir.isDirectory)

        val expectedFiles = buildList {
            for (yaw in VehicleTurntableCatalog.CHASE_YAW_ANGLES) {
                add(VehicleTurntableCatalog.assetFileName(VehiclePitchBand.CHASE_3D, yaw))
            }
            for (yaw in VehicleTurntableCatalog.BIRDSEYE_YAW_ANGLES) {
                add(VehicleTurntableCatalog.assetFileName(VehiclePitchBand.BIRDSEYE_APPROACH, yaw))
            }
            add(VehicleTurntableCatalog.assetFileName(VehiclePitchBand.TOP_DOWN_2D, 0))
            add(VehicleTurntableCatalog.shadowFileName())
        }
        assertEquals(56, expectedFiles.size)

        for (name in expectedFiles) {
            val file = File(assetDir, name)
            assertTrue("Missing turntable asset $name", file.exists() && file.length() > 100L)
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            assertNotNull("Failed to decode $name", bmp)
            assertEquals("Expected 144px width for $name", VehicleTurntableCatalog.SPRITE_SIZE_PX, bmp.width)
            assertEquals("Expected 144px height for $name", VehicleTurntableCatalog.SPRITE_SIZE_PX, bmp.height)
            // Corners must be transparent (no opaque backdrop)
            assertEquals("Top-left corner must be transparent in $name", 0, Color.alpha(bmp.getPixel(0, 0)))
            assertEquals("Top-right corner must be transparent in $name", 0, Color.alpha(bmp.getPixel(bmp.width - 1, 0)))
            // Center region must contain visible pixels
            var maxAlpha = 0
            for (y in 40 until 115 step 3) {
                for (x in 40 until 105 step 3) {
                    val a = Color.alpha(bmp.getPixel(x, y))
                    if (a > maxAlpha) maxAlpha = a
                }
            }
            assertTrue("Expected visible alpha in center of $name, got $maxAlpha", maxAlpha >= 100)
            bmp.recycle()
        }
    }

    @Test
    fun white4x4BaseZoomStops_areBumpedByTenPercent() {
        val stops = MapRouteRenderer.VEHICLE_TURNTABLE_ZOOM_BASE_STOPS
        assertEquals(7, stops.size)
        assertEquals(0.46f, stops[0].second, 0.001f)
        assertEquals(0.88f, stops[3].second, 0.001f)
        assertEquals(1.39f, stops[6].second, 0.001f)
    }

    // -------------------------------------------------------------------------
    // 2. Traffic Signal Icons — 40m Clustering, Red-Light Coverage & Zoom Gate
    // -------------------------------------------------------------------------

    @Test
    fun trafficSignalClustering_collapsesFourCornerJunctionIntoOneAndFiltersOffRoute() {
        // Straight north-south route in Doha (~1 km long)
        val routePts = listOf(
            GeoPoint(25.2700, 51.5300),
            GeoPoint(25.2750, 51.5300),
            GeoPoint(25.2800, 51.5300)
        )
        // 4 signal nodes around one 4-corner intersection near 25.2750, 51.5300 (all within ~18m of each other)
        val rawSignals = listOf(
            GeoPoint(25.27505, 51.53006),
            GeoPoint(25.27505, 51.52994),
            GeoPoint(25.27495, 51.53006),
            GeoPoint(25.27495, 51.52994),
            // A second distinct intersection ~300m further north
            GeoPoint(25.27770, 51.53002),
            // An off-route signal 120m away laterally (must be excluded)
            GeoPoint(25.27500, 51.53120)
        )

        val clustered = RouteTrafficSignalEnricher.clusterTrafficSignals(rawSignals, routePts)
        assertEquals("4-corner junction must collapse into 1 icon + 1 second junction = 2 total", 2, clustered.size)
        // Both clustered points must be snapped close to the route polyline (lon ~ 51.5300)
        for (pt in clustered) {
            val d = GeoMath.distanceMeters(pt, GeoPoint(pt.lat, 51.5300))
            assertTrue("Snapped signal should lie on/beside route, lateral drift=${d}m", d <= 3.0)
        }
    }

    @Test
    fun trafficSignalLayer_includesBundledRedLightCamerasAndZoomGate15_2() {
        val routePts = listOf(
            GeoPoint(25.2700, 51.5300),
            GeoPoint(25.2750, 51.5300)
        )
        val cams = listOf(
            CameraPin(id = "rl-1", type = CameraType.RED_LIGHT, lat = 25.2725, lon = 51.53005, label = "Red light"),
            CameraPin(id = "sp-1", type = CameraType.SPEED, lat = 25.2735, lon = 51.53005, label = "80 km/h"),
            CameraPin(id = "rl-far", type = CameraType.RED_LIGHT, lat = 25.2725, lon = 51.5350, label = "Far red light")
        )
        val instant = RouteTrafficSignalEnricher.extractRedLightCameraSignals(routePts, cams)
        assertEquals("Only on-route RED_LIGHT cameras should be extracted", 1, instant.size)
        assertEquals(15.2f, MapRouteRenderer.TRAFFIC_SIGNAL_MIN_ZOOM, 0.001f)

        val icon = MapRouteRenderer.createTrafficSignalBitmap()
        assertEquals(64, icon.width)
        assertEquals(64, icon.height)
    }

    // -------------------------------------------------------------------------
    // 3. Route Alignment — HIGH_QUALITY Polyline & <= 1.5m Smoothing Deviation
    // -------------------------------------------------------------------------

    @Test
    fun googleRoutesRequest_usesHighQualityPolylineWithoutBumpingTier() {
        val reqJson = GoogleRoutesClient.buildRequestJson(
            origin = GeoPoint(25.2854, 51.5310),
            destination = GeoPoint(25.1715, 51.6034),
            language = "en",
            avoidTolls = false,
            avoidHighways = false,
            computeAlternatives = true,
            waypoints = emptyList()
        )
        val req = JSONObject(reqJson)
        assertEquals("HIGH_QUALITY", req.optString("polylineQuality"))
        assertEquals("TRAFFIC_AWARE", req.optString("routingPreference"))
    }

    @Test
    fun smoothRouteCorners_neverDriftsMoreThan1Point5MetersOnSharpTurnOrRamp() {
        // Sharp 90-degree turn + highway slip ramp
        val raw = listOf(
            GeoPoint(25.20000, 51.55000),
            GeoPoint(25.20080, 51.55000), // ~89m north
            GeoPoint(25.20080, 51.55090), // sharp 90° right (~90m east)
            GeoPoint(25.20025, 51.55135), // ~55° slip ramp
            GeoPoint(25.19940, 51.55135)
        )
        val smoothed = MapRouteRenderer.smoothRouteCorners(raw)
        assertTrue(smoothed.points.size >= raw.size)
        var maxDeviationM = 0.0
        for (pt in smoothed.points) {
            var best = Double.MAX_VALUE
            for (i in 0 until raw.lastIndex) {
                val d = distancePointToSegmentMeters(pt, raw[i], raw[i + 1])
                if (d < best) best = d
            }
            if (best > maxDeviationM) maxDeviationM = best
        }
        assertTrue(
            "Smoothed route must stay within 1.5m of raw road geometry, got ${"%.2f".format(maxDeviationM)}m",
            maxDeviationM <= MapRouteRenderer.MAX_SMOOTH_DEVIATION_M + 0.05
        )
    }

    // -------------------------------------------------------------------------
    // 4. Traffic-Colored ETA & Delay Text (EN / AR & Android Auto)
    // -------------------------------------------------------------------------

    @Test
    fun trafficEtaSeverity_andShortDelayFormatting_matchPhoneAndAndroidAutoInEnAndAr() {
        val baseCtx = RuntimeEnvironment.getApplication()
        val enCtx = baseCtx.createConfigurationContext(Configuration(baseCtx.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        })
        val arCtx = baseCtx.createConfigurationContext(Configuration(baseCtx.resources.configuration).apply {
            setLocale(Locale("ar"))
        })

        // Clear
        assertEquals(Formatters.TrafficEtaSeverity.CLEAR, Formatters.trafficEtaSeverity(30))
        assertNull(Formatters.formatShortTrafficDelay(enCtx, 30))

        // Moderate (2 min)
        assertEquals(Formatters.TrafficEtaSeverity.MODERATE, Formatters.trafficEtaSeverity(120))
        assertEquals("+2 min", Formatters.formatShortTrafficDelay(enCtx, 120))
        val arMod = Formatters.formatShortTrafficDelay(arCtx, 120)
        assertEquals(arCtx.getString(com.sahl.maps.R.string.route_slower_fmt, 2), arMod)
        assertTrue("Expected Arabic minute symbol in $arMod", arMod!!.contains("د"))

        // Heavy (4 min)
        assertEquals(Formatters.TrafficEtaSeverity.HEAVY, Formatters.trafficEtaSeverity(240))
        assertEquals("+4 min", Formatters.formatShortTrafficDelay(enCtx, 240))
        val arHeavy = Formatters.formatShortTrafficDelay(arCtx, 240)
        assertEquals(arCtx.getString(com.sahl.maps.R.string.route_slower_fmt, 4), arHeavy)
        assertTrue("Expected Arabic minute symbol in $arHeavy", arHeavy!!.contains("د"))

        // Heavy congestion section ahead escalates to HEAVY even with < 3 min delay
        val heavyRoute = RoutePlan(
            destination = PlaceResult("d", "Doha", "", GeoPoint(25.28, 51.54)),
            points = listOf(GeoPoint(25.27, 51.53), GeoPoint(25.275, 51.535), GeoPoint(25.28, 51.54)),
            steps = emptyList(),
            trafficSections = listOf(TrafficSection(1, 2, CongestionLevel.HEAVY, delaySeconds = 90)),
            lengthMeters = 4000,
            travelTimeSeconds = 420,
            trafficDelaySeconds = 90
        )
        assertEquals(
            Formatters.TrafficEtaSeverity.HEAVY,
            Formatters.trafficEtaSeverity(90, heavyRoute, traversedPointIndex = 0)
        )

        // Android Auto TravelEstimate colors & ForegroundCarColorSpan on delay text + prayer coexistence
        val stHeavy = NavState(
            mode = NavMode.NAVIGATING,
            route = heavyRoute,
            remainingDistanceMeters = 3200,
            remainingTimeSeconds = 420,
            trafficDelaySeconds = 180
        )
        val estHeavy = CarNavModelMapper.buildDestinationEstimate(
            st = stHeavy,
            tripText = "Arrives before Maghrib",
            context = enCtx
        )
        assertEquals(CarColor.RED, estHeavy.remainingTimeColor)
        val tripCharSeq = estHeavy.tripText?.toCharSequence()
        assertNotNull(tripCharSeq)
        assertTrue(tripCharSeq.toString().startsWith("+3 min · Arrives before Maghrib"))
        val spans = (tripCharSeq as Spanned).getSpans(0, 6, ForegroundCarColorSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals(CarColor.RED, spans[0].color)

        val stMod = stHeavy.copy(route = null, trafficDelaySeconds = 120)
        val estMod = CarNavModelMapper.buildDestinationEstimate(st = stMod, tripText = null, context = arCtx)
        assertEquals(CarColor.YELLOW, estMod.remainingTimeColor)
        assertEquals(arCtx.getString(com.sahl.maps.R.string.route_slower_fmt, 2), estMod.tripText?.toString())

        val stClear = stHeavy.copy(route = null, trafficDelaySeconds = 0)
        val estClear = CarNavModelMapper.buildDestinationEstimate(st = stClear, tripText = null, context = enCtx)
        assertEquals(CarColor.GREEN, estClear.remainingTimeColor)
        assertNull(estClear.tripText)
    }

    // -------------------------------------------------------------------------
    // 5. Lower Puck Anchor Safely — Better Forward Visibility on Phone & AA
    // -------------------------------------------------------------------------

    @Test
    fun lowerPuckAnchor_improvesForwardVisibilityWhileRespectingSafeBottomFloorOnPhoneAndAA() {
        // Android Auto: camera center lowers to ~28% above safeBottom, puck stays >= 20% above safeBottom
        val pad = CarMapSurfaceRenderer.computeSafeCarPadding(
            visibleArea = Rect(0, 60, 1280, 620),
            stableArea = Rect(400, 60, 1280, 600),
            surfaceWidth = 1280,
            surfaceHeight = 720,
            isNavigating = true
        )
        assertNotNull(pad)
        val safeHeight = (pad!!.safeBottom - pad.safeTop).toDouble()
        val camCenterFracFromBottom = (pad.safeBottom - pad.camCenterY) / safeHeight
        assertTrue(
            "AA camera center should sit around 28%..34% above safeBottom for forward visibility, got $camCenterFracFromBottom",
            camCenterFracFromBottom in 0.27..0.35
        )
        assertEquals(0.20, ManeuverZoomPolicy.MIN_PUCK_BOTTOM_FRACTION, 0.001)
        assertTrue("maxPuckOffsetPx must stay positive", pad.maxPuckOffsetPx > 0.0)

        // Phone: computeMapPadding adds ~30% look-ahead bias while clamping total padding <= 78% of screen height
        val phonePad = NavHudTransitionHelper.computeMapPadding(
            mode = NavMode.NAVIGATING,
            topOverlayHeight = 260,
            bottomOverlayHeight = 220,
            rootHeight = 2400,
            mapHeight = 2400,
            sheetTop = 0,
            navBarBottomInset = 0,
            dp96 = 288
        )
        val topPad = phonePad[1]
        val bottomPad = phonePad[3]
        val topRatio = topPad.toFloat() / 2400f
        assertTrue("Phone nav top padding should push puck lower (topRatio=$topRatio)", topRatio > 0.35f)
        assertTrue(
            "Phone combined padding must remain <= 78% of height to prevent clipping",
            topPad + bottomPad <= (2400 * 0.78f).toInt() + 2
        )
    }

    private fun distancePointToSegmentMeters(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val abLat = b.lat - a.lat
        val abLon = b.lon - a.lon
        val lenSq = abLat * abLat + abLon * abLon
        val t = if (lenSq <= 1e-18) 0.0 else {
            (((p.lat - a.lat) * abLat + (p.lon - a.lon) * abLon) / lenSq).coerceIn(0.0, 1.0)
        }
        val proj = GeoPoint(a.lat + abLat * t, a.lon + abLon * t)
        return GeoMath.distanceMeters(p, proj)
    }
}
