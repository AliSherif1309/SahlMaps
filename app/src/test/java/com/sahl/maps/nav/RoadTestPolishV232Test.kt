package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIconSpan
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.model.constraints.CarTextConstraints
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarExitShieldRenderer
import com.sahl.maps.car.CarIconCache
import com.sahl.maps.car.CarLaneGuidanceRenderer
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoadTestPolishV232Test {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun setUp() {
        CarIconCache.clear()
        CarExitShieldRenderer.clearCache()
        CarLaneGuidanceRenderer.clearCache()
        baseContext = RuntimeEnvironment.getApplication()
        baseContext.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        File(baseContext.filesDir, "cameras_custom_pins.json").delete()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        CarIconCache.clear()
        CarExitShieldRenderer.clearCache()
        CarLaneGuidanceRenderer.clearCache()
        File(baseContext.filesDir, "cameras_custom_pins.json").delete()
    }

    private fun createTestSahlMapsApp(ctx: Context): SahlMapsApp {
        val sahlApp = SahlMapsApp()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(sahlApp, ctx)

        val prefs = MapsPrefs(ctx)
        val savedPlaces = SavedPlacesStore(ctx)
        val roadReports = RoadReportsStore(ctx)
        val cameraStore = CameraStore(ctx)
        val navEngine = NavigationEngine(
            appContext = ctx,
            prefs = prefs,
            savedPlaces = savedPlaces,
            enableVoice = false,
            roadReports = roadReports,
            cameraStore = cameraStore
        )

        fun setField(name: String, value: Any) {
            SahlMapsApp::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(sahlApp, value)
            }
        }
        setField("prefs", prefs)
        setField("savedPlaces", savedPlaces)
        setField("roadReports", roadReports)
        setField("cameraStore", cameraStore)
        setField("navEngine", navEngine)
        return sahlApp
    }

    private fun createCarContext(apiLevel: Int = 7, locale: Locale = Locale.ENGLISH): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        val cfg = Configuration(baseContext.resources.configuration).apply {
            setLocale(locale)
        }
        val localizedCtx = baseContext.createConfigurationContext(cfg)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, localizedCtx)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    // -------------------------------------------------------------------------
    // 1. Alt-Route Laser-Line Fix (Drop Passed Forks + Strict <= 45 m Max-Gap)
    // -------------------------------------------------------------------------

    @Test
    fun clipAltRouteFromFork_dropsPassedForkAtOrBehindTraversedIndexIncludingGradualRamp() {
        val base = GeoPoint(25.2200, 51.5100)
        // Dense 25m expressway going straight north
        val active = (0..30).map { i -> GeoMath.projectPoint(base, 0.0, i * 25.0) }
        // Gradual off-ramp that physically splits at idx 4 (100m), stays 12m east at idx 5, 22m at idx 6, 40m at idx 7+
        val alt = (0..30).map { i ->
            val eastOffset = when {
                i <= 4 -> 0.0
                i == 5 -> 12.0
                i == 6 -> 22.0
                else -> 40.0 + (i - 7) * 15.0
            }
            val north = GeoMath.projectPoint(base, 0.0, i * 25.0)
            if (eastOffset > 0.0) GeoMath.projectPoint(north, 90.0, eastOffset) else north
        }

        // Before fork (traversed = 2 < 4): valid upcoming fork
        val before = AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 2)
        assertNotNull("Expected upcoming fork to be rendered before idx 4", before)

        // Exactly at fork (traversed = 4 == forkPrimaryIndex 4): MUST be dropped
        assertNull(
            "Alt route with forkPrimaryIndex == traversedPointIndex must be dropped",
            AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 4)
        )

        // Just past fork while off-ramp is still < 28m away (traversed = 5, 6): MUST be dropped (never re-anchored!)
        assertNull(
            "Gradual off-ramp whose physical fork was behind car must NOT be re-anchored at idx 5",
            AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 5)
        )
        assertNull(
            "Gradual off-ramp whose physical fork was behind car must NOT be re-anchored at idx 6",
            AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 6)
        )
    }

    @Test
    fun clipAltRouteFromFork_strictMaxGap45mNeverDrawsLaserChordAcrossBuildings() {
        val base = GeoPoint(25.2400, 51.5200)
        val active = (0..25).map { i -> GeoMath.projectPoint(base, 0.0, i * 30.0) }

        // Broken alt polyline running 75m east with NO shared road vertex <= 45m from primary
        val disconnectedAlt = (0..25).map { i ->
            val north = GeoMath.projectPoint(base, 0.0, i * 30.0)
            GeoMath.projectPoint(north, 90.0, 75.0)
        }
        assertNull(
            "Disconnected alt polyline (> 45m gap) must be skipped, NEVER connected by a laser chord",
            AlternativeRoutePolicy.clipAltRouteFromFork(disconnectedAlt, active, activeTraversedIndex = 0)
        )

        // Alt with a real shared vertex <= 25m (18m) ahead of the car -> allowed, anchor chord strictly <= 45m
        val validAlt = buildList {
            for (i in 0..8) add(GeoMath.projectPoint(base, 0.0, i * 30.0))
            add(GeoMath.projectPoint(GeoMath.projectPoint(base, 0.0, 9 * 30.0), 90.0, 18.0))
            for (i in 10..25) {
                add(GeoMath.projectPoint(GeoMath.projectPoint(base, 0.0, i * 30.0), 90.0, 60.0 + (i - 10) * 10.0))
            }
        }
        val clipped = AlternativeRoutePolicy.clipAltRouteFromFork(validAlt, active, activeTraversedIndex = 3)
        assertNotNull(clipped)
        val anchorToFirstAlt = GeoMath.distanceMeters(clipped!!.points[0], clipped.points[1])
        assertTrue(
            "Anchor-to-first-vertex chord must stay <= 45m (got ${anchorToFirstAlt}m)",
            anchorToFirstAlt <= AlternativeRoutePolicy.FORK_ANCHOR_MAX_GAP_M
        )
    }

    // -------------------------------------------------------------------------
    // 2. Rich Exit Shield + Road/Destination Signpost Extraction (EN & AR)
    // -------------------------------------------------------------------------

    @Test
    fun exitAndSignpostExtraction_parsesEnglishArabicGoogleAndTomTomRichly() {
        // English Google instruction
        val enInstr = "Take exit 14 toward Al Wakrah / Mesaimeer"
        assertEquals("14", HighwayExitHelper.extractFromInstruction(enInstr, ManeuverKind.EXIT_RIGHT))
        assertEquals("Al Wakrah / Mesaimeer", HighwayExitHelper.extractSignpostFromInstruction(enInstr, ManeuverKind.EXIT_RIGHT))

        val enOnto = "Take exit 14B onto Sabah Al Ahmad Corridor"
        assertEquals("14B", HighwayExitHelper.extractFromInstruction(enOnto, ManeuverKind.EXIT_RIGHT))
        assertEquals("Sabah Al Ahmad Corridor", HighwayExitHelper.extractSignpostFromInstruction(enOnto, ManeuverKind.EXIT_RIGHT))

        // Arabic Google instructions
        val arInstr = "اسلك المخرج 14 نحو الوكرة / مسيمير"
        assertEquals("14", HighwayExitHelper.extractFromInstruction(arInstr, ManeuverKind.EXIT_RIGHT))
        assertEquals("الوكرة / مسيمير", HighwayExitHelper.extractSignpostFromInstruction(arInstr, ManeuverKind.EXIT_RIGHT))

        val arIndic = "خذ المخرج ١٤B إلى طريق سلوى"
        assertEquals("14B", HighwayExitHelper.extractFromInstruction(arIndic, ManeuverKind.EXIT_LEFT))
        assertEquals("طريق سلوى", HighwayExitHelper.extractSignpostFromInstruction(arIndic, ManeuverKind.EXIT_LEFT))

        // Google Routes JSON end-to-end populates both exitNumber and signpostText
        val googleJson = """
            {
              "routes": [
                {
                  "distanceMeters": 6000,
                  "duration": "320s",
                  "staticDuration": "320s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "legs": [
                    {
                      "steps": [
                        {
                          "distanceMeters": 3000,
                          "staticDuration": "160s",
                          "navigationInstruction": {
                            "maneuver": "OFF_RAMP_RIGHT",
                            "instructions": "Take <b>exit 14</b> toward Al Wakrah / Mesaimeer"
                          },
                          "startLocation": { "latLng": { "latitude": 25.21, "longitude": 51.51 } }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dest = PlaceResult("d1", "Al Wakrah", "", GeoPoint(25.17, 51.60))
        val googleStep = GoogleRoutesClient.parseRoutesResponse(googleJson, dest).first().steps.first()
        assertEquals("14", googleStep.exitNumber)
        assertEquals("Al Wakrah / Mesaimeer", googleStep.signpostText)

        // TomTom JSON strips redundant exit prefix from signpostText cleanly
        val tomtomJson = """
            {
              "routes": [
                {
                  "summary": { "lengthInMeters": 4000, "travelTimeInSeconds": 240, "trafficDelayInSeconds": 0 },
                  "legs": [
                    { "points": [ { "latitude": 25.20, "longitude": 51.50 }, { "latitude": 25.24, "longitude": 51.52 } ] }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "routeOffsetInMeters": 400,
                        "point": { "latitude": 25.21, "longitude": 51.505 },
                        "maneuver": "MOTORWAY_EXIT_RIGHT",
                        "message": "Take the exit right",
                        "street": "G-Ring Road",
                        "signpostText": "Exit 22 Al Khor / Lusail",
                        "roadNumbers": ["G-Ring"]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val tomtomStep = TomTomClient.parseRouteResponse(tomtomJson, dest).steps.first()
        assertEquals("22", tomtomStep.exitNumber)
        assertEquals("Al Khor / Lusail", tomtomStep.signpostText)
    }

    // -------------------------------------------------------------------------
    // 3. Qatar Desert Day Palette, 3 Dark Contrast Presets & Prefs Persistence
    // -------------------------------------------------------------------------

    @Test
    fun mapPalettesAndDarkContrastPersistence_matchExactSahlColorTokens() {
        // Day Mode: Qatar Desert
        val day = SahlMapStyles.dayDesertPalette()
        assertEquals("#D6C4A0", day.background)
        assertEquals("#D6C4A0", day.land)
        assertEquals("#CCBA94", day.landSand)
        assertEquals("#9EC496", day.park)
        assertEquals("#8DB685", day.parkDeep)
        assertEquals("#7EBAD9", day.water)
        assertEquals("#C2B08C", day.building)
        assertEquals("#FFFFFF", day.roadPrimary)
        assertEquals("#F7F3EA", day.roadSecondary)
        assertEquals("#EDE7D9", day.roadMinor)
        assertEquals("#9A8868", day.roadCasing)
        assertEquals("#BDB094", day.roadCasingMinor)

        val dayJson = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = false,
            tomtomApiKey = ""
        )
        for (hex in listOf("#D6C4A0", "#CCBA94", "#9EC496", "#8DB685", "#7EBAD9", "#C2B08C", "#FFFFFF", "#F7F3EA", "#EDE7D9", "#9A8868", "#BDB094")) {
            assertTrue("Expected Qatar Desert hex $hex in Day style JSON", dayJson.contains(hex))
        }

        // Dark Preset 1: Deep Night
        val deep = SahlMapStyles.darkPaletteFor(MapsPrefs.DarkMapContrast.DEEP_NIGHT)
        assertEquals("#121D1A", deep.land)
        assertEquals("#142B21", deep.park)
        assertEquals("#091C24", deep.water)

        // Dark Preset 2: Balanced (Default)
        val balanced = SahlMapStyles.darkPaletteFor(MapsPrefs.DarkMapContrast.BALANCED)
        assertEquals("#1A2824", balanced.land)
        assertEquals("#1C3A2C", balanced.park)
        assertEquals("#0E2936", balanced.water)
        assertEquals("#344F47", balanced.roadSecondary)
        assertEquals("#4A6960", balanced.roadMotorway)

        // Dark Preset 3: High-Contrast / Sunglasses
        val high = SahlMapStyles.darkPaletteFor(MapsPrefs.DarkMapContrast.HIGH_CONTRAST)
        assertEquals("#263632", high.land)
        assertEquals("#4E6E64", high.roadSecondary)
        assertEquals("#6F9186", high.roadMotorway)
        assertEquals("#254D3B", high.park)
        assertEquals("#194152", high.water)
        assertEquals("#F4F8F6", high.textColor)
        assertEquals("#0A1613", high.textHaloColor)

        val highJson = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = false,
            tomtomApiKey = "",
            darkContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST
        )
        for (hex in listOf("#263632", "#4E6E64", "#6F9186", "#254D3B", "#194152", "#F4F8F6", "#0A1613")) {
            assertTrue("Expected High-Contrast hex $hex in Night style JSON", highJson.contains(hex))
        }

        // Layer classifier maps sand, wood, roads, and preserves Sahl/traffic layers
        assertEquals(SahlMapStyles.TomTomLayerRole.SAND_FILL, SahlMapStyles.classifyTomTomLayer("desert-sand", "fill"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PARK_DEEP_FILL, SahlMapStyles.classifyTomTomLayer("forest-wood", "fill"))
        assertEquals(SahlMapStyles.TomTomLayerRole.ROAD_MOTORWAY_LINE, SahlMapStyles.classifyTomTomLayer("motorway-fill", "line"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PRESERVE, SahlMapStyles.classifyTomTomLayer("traffic-flow-line", "line"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PRESERVE, SahlMapStyles.classifyTomTomLayer("sahl-route-clear", "line"))

        // Preference persistence under dark_map_contrast
        val prefs1 = MapsPrefs(baseContext)
        assertEquals(MapsPrefs.DarkMapContrast.BALANCED, prefs1.darkMapContrast)
        prefs1.darkMapContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST
        val prefs2 = MapsPrefs(baseContext)
        assertEquals(MapsPrefs.DarkMapContrast.HIGH_CONTRAST, prefs2.darkMapContrast)
        prefs2.darkMapContrast = MapsPrefs.DarkMapContrast.DEEP_NIGHT
        assertEquals(MapsPrefs.DarkMapContrast.DEEP_NIGHT, MapsPrefs(baseContext).darkMapContrast)
    }

    // -------------------------------------------------------------------------
    // 4. Robolectric AA CarNavigationScreen: CarIconSpan Exit Shield + Paired Lanes
    // -------------------------------------------------------------------------

    @Test
    fun robolectricCarNavigationScreen_rendersCarIconSpanExitShieldAndPairedLanesCrashFree() {
        val p0 = GeoPoint(25.2200, 51.5100)
        val p1 = GeoPoint(25.2600, 51.5400)
        val exitStepEn = NavStep(
            point = p0,
            routeOffsetMeters = 450,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14 toward Al Wakrah / Mesaimeer",
            street = "G-Ring Road",
            signpostText = "Al Wakrah / Mesaimeer",
            exitNumber = "14",
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            ),
            routeOffsetSeconds = 20
        )
        val routeEn = RoutePlan(
            destination = PlaceResult("d1", "Al Wakrah", "Qatar", p1),
            points = listOf(p0, p1),
            steps = listOf(
                exitStepEn,
                NavStep(p1, 5000, ManeuverKind.ARRIVE, "Arrive at Al Wakrah", routeOffsetSeconds = 300)
            ),
            trafficSections = emptyList(),
            lengthMeters = 5000,
            travelTimeSeconds = 300,
            trafficDelaySeconds = 0
        )

        val carCtxEn = createCarContext(apiLevel = 7, locale = Locale.ENGLISH)
        val screenEn = CarNavigationScreen(carCtxEn, app, CarMapSurfaceRenderer(carCtxEn, app))
        val navStateNear = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 80L,
            route = routeEn,
            alternatives = listOf(routeEn),
            currentStepIndex = 0,
            distanceToNextStepMeters = 450,
            remainingDistanceMeters = 4800,
            remainingTimeSeconds = 280,
            speedKmh = 100
        )
        screenEn.setStateForTest(navStateNear)
        val templateEn = screenEn.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(templateEn.actionStrip!!.actions)
        ActionsConstraints.ACTIONS_CONSTRAINTS_MAP.validateOrThrow(templateEn.mapActionStrip!!.actions)
        templateEn.actionStrip!!.actions.forEach { assertEquals(CarColor.DEFAULT, it.backgroundColor) }

        val routingEn = templateEn.navigationInfo as RoutingInfo
        val stepEn = routingEn.currentStep!!
        assertEquals("G-Ring Road", stepEn.road.toString())
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(stepEn.cue!!)
        val cueEn = stepEn.cue!!.toCharSequence()
        assertTrue("Cue must include EXIT 14 and signpost, got: $cueEn", cueEn.toString().contains("EXIT 14"))
        assertTrue("Cue must include signpost, got: $cueEn", cueEn.toString().contains("Al Wakrah / Mesaimeer"))
        val spannedEn = cueEn as Spanned
        val iconSpans = spannedEn.getSpans(0, spannedEn.length, CarIconSpan::class.java)
        val colorSpans = spannedEn.getSpans(0, spannedEn.length, ForegroundCarColorSpan::class.java)
        assertTrue("Expected official CarIconSpan in Step.cue", iconSpans.isNotEmpty())
        assertTrue("ForegroundCarColorSpan must NEVER be used in Step.cue", colorSpans.isEmpty())

        // Paired lanes + lanesImage invariant
        assertEquals(3, stepEn.lanes.size)
        assertNotNull("lanesImage must be set whenever addLane is called", stepEn.lanesImage)

        // Inferred lanes when routing API omits lanes on approaching exit (<= 600m)
        val noApiLanesStep = exitStepEn.copy(lanes = emptyList())
        val routeInferred = routeEn.copy(steps = listOf(noApiLanesStep, routeEn.steps.last()))
        screenEn.setStateForTest(navStateNear.copy(route = routeInferred, alternatives = listOf(routeInferred), distanceToNextStepMeters = 550))
        val templateInferred = screenEn.onGetTemplate() as NavigationTemplate
        val inferredStep = (templateInferred.navigationInfo as RoutingInfo).currentStep!!
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(inferredStep.cue!!)
        assertTrue("Expected inferred lanes within 600m", inferredStep.lanes.isNotEmpty())
        assertNotNull("Expected paired lanesImage with inferred lanes", inferredStep.lanesImage)

        // Omitted lanes (> 850m highway range) & non-exit turn step -> BOTH lanes and lanesImage omitted + Bundleable check
        val plainTurnStep = NavStep(
            point = p0,
            routeOffsetMeters = 1000,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right onto Al Corniche St",
            street = "Al Corniche St",
            routeOffsetSeconds = 40
        )
        val routeFar = routeEn.copy(steps = listOf(plainTurnStep, routeEn.steps.last()))
        screenEn.setStateForTest(navStateNear.copy(route = routeFar, alternatives = listOf(routeFar), distanceToNextStepMeters = 950))
        val templateFar = screenEn.onGetTemplate() as NavigationTemplate
        assertNotNull("Template without lanes must serialize cleanly", Bundleable.create(templateFar))
        val farStep = (templateFar.navigationInfo as RoutingInfo).currentStep!!
        assertTrue("Lanes must be omitted beyond 850m", farStep.lanes.isEmpty())
        assertNull("lanesImage must be null when lanes are omitted", farStep.lanesImage)

        // Arabic locale end-to-end check
        val carCtxAr = createCarContext(apiLevel = 7, locale = Locale("ar"))
        val screenAr = CarNavigationScreen(carCtxAr, app, CarMapSurfaceRenderer(carCtxAr, app))
        val exitStepAr = exitStepEn.copy(
            instruction = "اسلك المخرج 14 نحو الوكرة / مسيمير",
            signpostText = "الوكرة / مسيمير",
            street = "الطريق الدائري السابع"
        )
        val routeAr = routeEn.copy(steps = listOf(exitStepAr, routeEn.steps.last()))
        screenAr.setStateForTest(navStateNear.copy(route = routeAr, alternatives = listOf(routeAr)))
        val templateAr = screenAr.onGetTemplate() as NavigationTemplate
        val stepAr = (templateAr.navigationInfo as RoutingInfo).currentStep!!
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(stepAr.cue!!)
        assertTrue(stepAr.cue.toString().contains("مخرج 14"))
        assertTrue(stepAr.cue.toString().contains("الوكرة / مسيمير"))
        assertEquals(3, stepAr.lanes.size)
        assertNotNull(stepAr.lanesImage)
        assertEquals(CarLaneGuidanceRenderer.COLOR_MUTED_LANE, 0xFF6A7F78.toInt())
    }

    // -------------------------------------------------------------------------
    // 5. Turn Visibility (600m), Bolder Route, AA Turn Framing (< 500m) & Expressway Guard (> 75 km/h)
    // -------------------------------------------------------------------------

    @Test
    fun turnArrowVisibilityBolderRouteAaFramingAndExpresswaySpeedGuard() {
        // Turn arrow visible from 600m right down to 1m
        assertEquals(600, MapRouteRenderer.TURN_ARROW_VISIBILITY_M)
        assertTrue(MapRouteRenderer.computeTurnArrowVisuals(600, currentlyVisible = false).visible)
        assertTrue(MapRouteRenderer.computeTurnArrowVisuals(450, currentlyVisible = true).opacity > 0.9f)
        assertTrue(MapRouteRenderer.computeTurnArrowVisuals(15, currentlyVisible = true).visible)
        assertFalse(MapRouteRenderer.computeTurnArrowVisuals(700, currentlyVisible = false).visible)

        // Active route line is bolder (+15-20%) with dark #071A15 casing
        assertEquals("#071A15", MapRouteRenderer.ROUTE_CASING_COLOR)
        assertTrue(MapRouteRenderer.ACTIVE_ROUTE_LINE_WIDTH_Z13 >= 11.7f)
        assertTrue(MapRouteRenderer.ACTIVE_ROUTE_LINE_WIDTH_Z17 >= 17.9f)
        assertTrue(MapRouteRenderer.ACTIVE_ROUTE_CASING_WIDTH_Z17 >= 24.5f)

        // AA camera keeps upcoming turn inside view within < 500m
        val approach420 = ManeuverZoomPolicy.target(
            band = ManeuverZoomPolicy.Band.CRUISE,
            speedKmh = 70f,
            distanceToNextStepMeters = 420,
            upcomingManeuver = ManeuverKind.TURN_RIGHT
        )
        val cruise900 = ManeuverZoomPolicy.target(
            band = ManeuverZoomPolicy.Band.CRUISE,
            speedKmh = 70f,
            distanceToNextStepMeters = 900,
            upcomingManeuver = ManeuverKind.TURN_RIGHT
        )
        assertNotNull("Expected forward look-ahead framing at 420m (< 500m)", approach420.lookAheadMeters)
        assertTrue("Expected flattened pitch at 420m (${approach420.pitch} < ${cruise900.pitch})", approach420.pitch < cruise900.pitch)

        // Expressway speed-limit guard at > 75 km/h (e.g. 78 km/h on motorway/trunk) blocks 60 km/h side-street drops
        val guarded78Service = SpeedHudPolicy.resolveEffectiveSpeedLimit(
            tomtomRouteLimitKmh = null,
            approachingCameraLimitKmh = null,
            reverseGeocodeLimitKmh = 60,
            reverseGeocodeRoadClass = RoadClass.SERVICE_OR_RAMP,
            currentSpeedKmh = 78,
            previousLimitKmh = 100
        )
        assertEquals("Must not drop from 100 to 60 side street at 78 km/h", 100, guarded78Service)

        val guarded78Unknown = SpeedHudPolicy.resolveEffectiveSpeedLimit(
            tomtomRouteLimitKmh = null,
            approachingCameraLimitKmh = null,
            reverseGeocodeLimitKmh = 60,
            reverseGeocodeRoadClass = RoadClass.UNKNOWN,
            currentSpeedKmh = 78,
            previousLimitKmh = 120
        )
        assertEquals("Must not drop from 120 to 60 unknown side street at 78 km/h", 120, guarded78Unknown)

        // Candidate selection at 78 km/h prefers trunk/motorway over closer 60 km/h side street
        val picked78 = SpeedHudPolicy.selectBestRoadSpeedLimit(
            candidates = listOf(
                RoadSpeedCandidate(60, RoadClass.LOCAL, distanceMeters = 8.0, wayBearingDeg = 0f),
                RoadSpeedCandidate(100, RoadClass.TRUNK, distanceMeters = 16.0, wayBearingDeg = 2f)
            ),
            vehicleSpeedKmh = 78,
            vehicleBearingDeg = 0f,
            hasValidBearing = true
        )
        assertNotNull(picked78)
        assertEquals(100, picked78!!.speedLimitKmh)
        assertEquals(RoadClass.TRUNK, picked78.roadClass)
    }
}
