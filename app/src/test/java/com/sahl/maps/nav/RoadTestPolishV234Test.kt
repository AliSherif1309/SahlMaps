package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.SystemClock
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIconSpan
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.model.constraints.CarTextConstraints
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarExitShieldRenderer
import com.sahl.maps.car.CarIconCache
import com.sahl.maps.car.CarJunctionSignRenderer
import com.sahl.maps.car.CarLaneGuidanceRenderer
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.car.CarTemplateDeduplicator
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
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
import com.sahl.maps.data.TripSummary
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.NavFrameThrottlePolicy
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoadTestPolishV234Test {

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
        CarJunctionSignRenderer.clearCache()
        baseContext = RuntimeEnvironment.getApplication()
        baseContext.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        baseContext.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        CarIconCache.clear()
        CarExitShieldRenderer.clearCache()
        CarLaneGuidanceRenderer.clearCache()
        CarJunctionSignRenderer.clearCache()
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

    private fun localizedContext(locale: Locale): Context {
        val cfg = Configuration(baseContext.resources.configuration).apply {
            setLocale(locale)
        }
        return baseContext.createConfigurationContext(cfg)
    }

    private fun createCarContext(apiLevel: Int = 7, locale: Locale = Locale.ENGLISH): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, localizedContext(locale))
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    // -------------------------------------------------------------------------
    // 1. Richer Qatar Desert Day Palette, Complete Layer Coverage & Auto (Solar)
    // -------------------------------------------------------------------------

    @Test
    fun qatarDesertDayPalette_deepTokensCompleteLayerOverridesAndAutoSolarLabel() {
        val day = SahlMapStyles.dayDesertPalette()
        assertEquals("#D6C4A0", day.background)
        assertEquals("#D6C4A0", day.land)
        assertEquals("#CCBA94", day.landSand)
        assertEquals("#C2B08C", day.building)
        assertEquals("#9EC496", day.park)
        assertEquals("#8DB685", day.parkDeep)
        assertEquals("#7EBAD9", day.water)
        assertEquals("#FFFFFF", day.roadPrimary)
        assertEquals("#F7F3EA", day.roadSecondary)
        assertEquals("#EDE7D9", day.roadMinor)
        assertEquals("#9A8868", day.roadCasing)
        assertEquals("#BDB094", day.roadCasingMinor)

        // OpenFreeMap Day JSON contains every deepened token and never contains washed-out #E9DFCB
        val dayJson = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = false,
            tomtomApiKey = "",
            systemDarkMode = false,
            highContrastCar = true
        )
        assertFalse("Old washed-out #E9DFCB must be replaced", dayJson.contains("#E9DFCB", ignoreCase = true))
        for (hex in listOf("#D6C4A0", "#CCBA94", "#C2B08C", "#9EC496", "#8DB685", "#7EBAD9", "#FFFFFF", "#F7F3EA", "#EDE7D9", "#9A8868", "#BDB094")) {
            assertTrue("Expected Qatar Desert hex $hex in Day style JSON", dayJson.contains(hex))
        }

        // TomTom Driving Vector & OpenFreeMap layer classifier catches ALL land/area/road layers
        assertEquals(SahlMapStyles.TomTomLayerRole.BACKGROUND, SahlMapStyles.classifyTomTomLayer("background", "background"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("Earth cover", "fill", "Earth"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("Built-up area", "fill", "Built-up"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("Shopping center", "fill", "Landuse"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("Parking area", "fill", "Area"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("aeroway-area", "fill", "aeroway"))
        assertEquals(SahlMapStyles.TomTomLayerRole.LAND_FILL, SahlMapStyles.classifyTomTomLayer("Other polygon", "fill", "misc"))
        assertEquals(SahlMapStyles.TomTomLayerRole.SAND_FILL, SahlMapStyles.classifyTomTomLayer("Desert sand", "fill", "Sand"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PARK_FILL, SahlMapStyles.classifyTomTomLayer("Park lawn", "fill", "Park"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PARK_DEEP_FILL, SahlMapStyles.classifyTomTomLayer("Woodland trees", "fill", "Forest"))
        assertEquals(SahlMapStyles.TomTomLayerRole.WATER_FILL, SahlMapStyles.classifyTomTomLayer("Arabian Gulf Sea", "fill", "Water"))
        assertEquals(SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT, SahlMapStyles.classifyTomTomLayer("3D Building", "fill-extrusion", "Buildings"))
        assertEquals(SahlMapStyles.TomTomLayerRole.ROAD_CASING_LINE, SahlMapStyles.classifyTomTomLayer("Major road casing", "line", "Road"))
        assertEquals(SahlMapStyles.TomTomLayerRole.ROAD_MINOR_LINE, SahlMapStyles.classifyTomTomLayer("Local street", "line", "Road"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PRESERVE, SahlMapStyles.classifyTomTomLayer("sahl-route-clear", "line"))
        assertEquals(SahlMapStyles.TomTomLayerRole.PRESERVE, SahlMapStyles.classifyTomTomLayer("Traffic flow", "line", "Traffic"))

        // Settings Map Appearance label shortened cleanly to Auto (Solar) / تلقائي
        assertEquals("Auto (Solar)", localizedContext(Locale.ENGLISH).getString(R.string.theme_auto))
        assertEquals("تلقائي", localizedContext(Locale("ar")).getString(R.string.theme_auto))
    }

    // -------------------------------------------------------------------------
    // 2. Highway Gantry Signboard Renderer & setJunctionImage Lifecycle
    // -------------------------------------------------------------------------

    @Test
    fun highwayGantrySignboard_showsWithin800mOnExitOrForkAndClearsAfterPassing() {
        val p0 = GeoPoint(25.2000, 51.5000)
        val p1 = GeoPoint(25.2400, 51.5200)
        val p2 = GeoPoint(25.2700, 51.5400)
        val continueStep = NavStep(
            point = p0,
            routeOffsetMeters = 0,
            maneuver = ManeuverKind.STRAIGHT,
            instruction = "Continue on G-Ring Rd",
            street = "G-Ring Rd",
            routeOffsetSeconds = 0
        )
        val exitStep = NavStep(
            point = p1,
            routeOffsetMeters = 1200,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14 toward Al Wakrah / Mesaimeer",
            street = "G-Ring Rd",
            signpostText = "Al Wakrah / Mesaimeer",
            exitNumber = "14",
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            ),
            routeOffsetSeconds = 60
        )
        val afterExitStep = NavStep(
            point = p2,
            routeOffsetMeters = 3500,
            maneuver = ManeuverKind.STRAIGHT,
            instruction = "Continue on Al Wakrah Rd",
            street = "Al Wakrah Rd",
            routeOffsetSeconds = 180
        )
        val route = RoutePlan(
            destination = PlaceResult("d1", "Al Wakrah", "Qatar", p2),
            points = listOf(p0, p1, p2),
            steps = listOf(continueStep, exitStep, afterExitStep),
            trafficSections = emptyList(),
            lengthMeters = 3500,
            travelTimeSeconds = 180,
            trafficDelaySeconds = 0
        )

        val carCtx = createCarContext(apiLevel = 7, locale = Locale.ENGLISH)

        // > 800m away: junction signboard NOT shown yet
        val farState = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 100L,
            route = route,
            currentStepIndex = 1,
            distanceToNextStepMeters = 950,
            remainingDistanceMeters = 2600,
            remainingTimeSeconds = 120
        )
        assertNull(CarJunctionSignRenderer.resolveSpec(farState, carCtx))
        val farInfo = CarNavigationScreen.buildRoutingInfo(farState, "Navigate", carCtx)
        assertNull("Junction image must be omitted > 800m away", farInfo.junctionImage)

        // Within 800m (e.g., 650m): gantry signboard IS shown with straight road + EXIT 14 + signpost
        val approachState = farState.copy(distanceToNextStepMeters = 650)
        val spec = CarJunctionSignRenderer.resolveSpec(approachState, carCtx)
        assertNotNull(spec)
        assertFalse(spec!!.isLeftExit)
        assertEquals("EXIT 14", spec.exitBadge)
        assertEquals("Al Wakrah / Mesaimeer", spec.exitSignpost)
        assertEquals("G-Ring Rd", spec.straightRoadName)

        val bmp = CarJunctionSignRenderer.buildSignBitmap(spec)
        assertEquals(CarJunctionSignRenderer.SIGN_WIDTH_PX, bmp.width)
        assertEquals(CarJunctionSignRenderer.SIGN_HEIGHT_PX, bmp.height)
        assertFalse(bmp.isRecycled)

        val approachInfo = CarNavigationScreen.buildRoutingInfo(approachState, "Navigate", carCtx)
        assertNotNull("Expected RoutingInfo.junctionImage within 800m of highway exit", approachInfo.junctionImage)

        // Template deduplicator tracks junctionSignVisible crossing 800m threshold
        assertFalse(CarTemplateDeduplicator.keyFor(farState).junctionSignVisible)
        assertTrue(CarTemplateDeduplicator.keyFor(approachState).junctionSignVisible)

        // Once passed (step advanced to plain straight step): junction image automatically clears
        val passedState = approachState.copy(currentStepIndex = 2, distanceToNextStepMeters = 400)
        assertNull(CarJunctionSignRenderer.resolveSpec(passedState, carCtx))
        val passedInfo = CarNavigationScreen.buildRoutingInfo(passedState, "Navigate", carCtx)
        assertNull("Junction image must clear automatically once past the exit", passedInfo.junctionImage)

        // Left fork with signpost data (no exit number) also renders left-oriented gantry
        val leftForkStep = NavStep(
            point = p1,
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.SLIGHT_LEFT,
            instruction = "Keep left toward Lusail / The Pearl",
            street = "Lusail Expressway",
            signpostText = "Lusail / The Pearl"
        )
        val forkRoute = route.copy(steps = listOf(continueStep, leftForkStep, afterExitStep))
        val forkSpec = CarJunctionSignRenderer.resolveSpec(
            approachState.copy(route = forkRoute, distanceToNextStepMeters = 500),
            carCtx
        )
        assertNotNull(forkSpec)
        assertTrue(forkSpec!!.isLeftExit)
        assertEquals("Lusail / The Pearl", forkSpec.exitSignpost)
        assertNotNull(CarJunctionSignRenderer.buildSignBitmap(forkSpec))
    }

    // -------------------------------------------------------------------------
    // 3. Route-Snap Hysteresis, Noisy GPS Lateral Spike Filter & No Reset on Refresh
    // -------------------------------------------------------------------------

    @Test
    fun routeSnapHysteresisAndLateralSpikeFilter_preventExpresswayPuckJumps() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 1000.0) // 1 km due North expressway
        val route = listOf(p0, p1)
        val geom = GeoMath.precomputeRoute(route)

        // Point 24m left (West) of centerline on a 5-lane expressway, heading straight North (diff = 10 deg <= 35 deg)
        val midOnRoute = GeoMath.projectPoint(p0, 0.0, 400.0)
        val left24m = GeoMath.projectPoint(midOnRoute, 270.0, 24.0)
        val snap24 = GeoMath.snapToPolylineBearingAware(left24m, geom, 0, 10f, hasValidBearing = true)
        assertTrue(snap24.distanceOffRouteMeters in 22.0..26.0)

        // Without hysteresis (entry): 24m > 18m -> false
        assertFalse(GeoMath.isSnapAligned(snap24, route, actualBearingDeg = 10f, hasValidBearing = true, wasSnapped = false))
        // With heading-aligned hysteresis (wasSnapped = true, diff <= 35 deg, dist <= 30m): STAYS SNAPPED!
        assertTrue(GeoMath.isSnapAligned(snap24, route, actualBearingDeg = 10f, hasValidBearing = true, wasSnapped = true))
        // If heading diverges beyond 35 deg (e.g. 42 deg turn) at 24m: unsnaps cleanly!
        assertFalse(GeoMath.isSnapAligned(snap24, route, actualBearingDeg = 42f, hasValidBearing = true, wasSnapped = true))

        // Beyond 30m (e.g. 34m): unsnaps cleanly even when heading aligns
        val left34m = GeoMath.projectPoint(midOnRoute, 270.0, 34.0)
        val snap34 = GeoMath.snapToPolylineBearingAware(left34m, geom, 0, 0f, hasValidBearing = true)
        assertFalse(GeoMath.isSnapAligned(snap34, route, actualBearingDeg = 0f, hasValidBearing = true, wasSnapped = true))

        // Noisy GPS spike (accuracy = 42m > 30m) yanking puck 22m left near overpass -> suppressed & kept snapped!
        val noisyEval = PuckAntiJumpFilter.evaluateNavFix(
            rawPoint = left24m,
            snap = snap24,
            segBearingDeg = 0f,
            accuracyMeters = 42f,
            speedMps = 25f,
            bearingDeg = 5f,
            hasValidBearing = true,
            prevPoint = GeoMath.projectPoint(p0, 0.0, 375.0),
            prevBearingDeg = 0f,
            prevOffRouteMeters = 2.0,
            dtSec = 1.0,
            wasSnappedOnRoute = true,
            consecutiveSuppressedSpikes = 0
        )
        assertTrue("Expected noisy >30m accuracy spike to be suppressed", noisyEval.isSuppressedSpike)
        assertTrue(noisyEval.keepSnapped)
        assertTrue(GeoMath.distanceMeters(noisyEval.effectivePoint, snap24.snappedPoint) < 0.5)

        // Physically inconsistent sideways spike (good accuracy 12m, but teleported 28m left in 1s while heading 0 deg straight!)
        val prevPt = GeoMath.projectPoint(p0, 0.0, 380.0)
        val jumpedLeft = GeoMath.projectPoint(GeoMath.projectPoint(p0, 0.0, 400.0), 270.0, 28.0)
        val snapJump = GeoMath.snapToPolylineBearingAware(jumpedLeft, geom, 0, 0f, hasValidBearing = true)
        val spikeEval = PuckAntiJumpFilter.evaluateNavFix(
            rawPoint = jumpedLeft,
            snap = snapJump,
            segBearingDeg = 0f,
            accuracyMeters = 12f,
            speedMps = 20f,
            bearingDeg = 2f,
            hasValidBearing = true,
            prevPoint = prevPt,
            prevBearingDeg = 0f,
            prevOffRouteMeters = 1.5,
            dtSec = 1.0,
            wasSnappedOnRoute = true,
            consecutiveSuppressedSpikes = 0
        )
        assertTrue("Expected physically inconsistent lateral spike to be suppressed", spikeEval.isSuppressedSpike)
        assertTrue(spikeEval.keepSnapped)

        // Genuine turn away (heading changed 55 deg West) is NEVER suppressed!
        val genuineTurnEval = PuckAntiJumpFilter.evaluateNavFix(
            rawPoint = jumpedLeft,
            snap = snapJump,
            segBearingDeg = 0f,
            accuracyMeters = 10f,
            speedMps = 15f,
            bearingDeg = 305f,
            hasValidBearing = true,
            prevPoint = prevPt,
            prevBearingDeg = 0f,
            prevOffRouteMeters = 1.5,
            dtSec = 1.0,
            wasSnappedOnRoute = true,
            consecutiveSuppressedSpikes = 0
        )
        assertFalse("Genuine turn off route must NOT be suppressed", genuineTurnEval.isSuppressedSpike)
    }

    @Test
    fun choreographerNavLoop_preservesInterpolatedPuckOnBackgroundTrafficRefresh() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 500.0)
        val route1 = listOf(p0, p1)
        // Simulated background refresh from checkFasterRouteIfDue creating a fresh List with identical geometry
        val route2Copy = listOf(GeoPoint(p0.lat, p0.lon), GeoPoint(p1.lat, p1.lon))

        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val fix1 = GeoMath.projectPoint(p0, 0.0, 100.0)
        val fix2 = GeoMath.projectPoint(p0, 0.0, 125.0)
        loop.onLocationFix(fix1, targetBearing = 0f, speedKmh = 90f, routePoints = route1, hintSegmentIndex = 0, isActiveNav = true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        loop.onLocationFix(fix2, targetBearing = 0f, speedKmh = 90f, routePoints = route1, hintSegmentIndex = 0, isActiveNav = true)
        frames.clear()

        // Mid-glide at 80ms after fix2 arrives -> continuous forward velocity + exponential convergence
        ShadowSystemClock.advanceBy(Duration.ofMillis(80))
        loop.doFrame(SystemClock.elapsedRealtimeNanos())
        val midBeforeRefresh = frames.last()
        val alongBefore = GeoMath.distanceMeters(p0, midBeforeRefresh.puckPoint)
        assertTrue("Expected puck mid-glide past 104m, got $alongBefore", alongBefore in 104.0..120.0)

        // Background checkFasterRouteIfDue emits identical fix2 with refreshed route list copy -> MUST NOT reset glide!
        loop.onLocationFix(fix2, targetBearing = 0f, speedKmh = 90f, routePoints = route2Copy, hintSegmentIndex = 0, isActiveNav = true)

        // Advance another 60ms -> must continue smoothly forward past alongBefore (zero reset!)
        ShadowSystemClock.advanceBy(Duration.ofMillis(60))
        loop.doFrame(SystemClock.elapsedRealtimeNanos())
        val afterRefresh = frames.last()
        val alongAfter = GeoMath.distanceMeters(p0, afterRefresh.puckPoint)
        assertTrue(
            "Expected continuous glide forward past $alongBefore (zero animation reset), got $alongAfter",
            alongAfter > alongBefore + 2.0 && alongAfter <= 130.0
        )
        assertEquals(0f, afterRefresh.puckBearing, 0.5f)

        loop.cancel()
    }

    // -------------------------------------------------------------------------
    // 4. Robolectric AA CarNavigationScreen: Arrival State & Approaching Exit State
    // -------------------------------------------------------------------------

    @Test
    fun robolectricCarNavigationScreen_arrivalStateCleanCardAndOneTapActions_enAndAr() {
        val destPoint = GeoPoint(25.2854, 51.5310)
        val homeDest = PlaceResult(
            id = "home-doha",
            name = "Building 3, Street 991, Zone 45, Doha, Qatar",
            address = "Building 3, St 991, Zone 45, Doha, Qatar",
            point = destPoint
        )
        val unsavedDest = PlaceResult(
            id = "cafe-1",
            name = "West Bay Specialty Coffee",
            address = "Building 3, St 991, Zone 45, Doha",
            point = destPoint
        )

        val routeUnsaved = RoutePlan(
            destination = unsavedDest,
            points = listOf(GeoPoint(25.2500, 51.5100), destPoint),
            steps = listOf(NavStep(destPoint, 6200, ManeuverKind.ARRIVE, "Arrive", routeOffsetSeconds = 540)),
            trafficSections = emptyList(),
            lengthMeters = 6200,
            travelTimeSeconds = 540,
            trafficDelaySeconds = 0
        )

        // A. Unsaved destination -> 4 Arrival Actions (Save Parking, Parking, Favorite, Done), all CarColor.DEFAULT
        val carCtxEn = createCarContext(apiLevel = 7, locale = Locale.ENGLISH)
        val screenEn = CarNavigationScreen(carCtxEn, app, CarMapSurfaceRenderer(carCtxEn, app))
        val arrivedUnsaved = NavState(
            mode = NavMode.ARRIVED,
            route = routeUnsaved,
            currentLocation = destPoint,
            tripSummary = TripSummary(
                destinationName = unsavedDest.name,
                distanceMeters = 6200,
                elapsedSeconds = 540,
                arrivedAtMillis = 1_700_000_000_000L
            )
        )
        screenEn.setStateForTest(arrivedUnsaved)
        val tplUnsaved = screenEn.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(tplUnsaved.actionStrip!!.actions)
        ActionsConstraints.ACTIONS_CONSTRAINTS_MAP.validateOrThrow(tplUnsaved.mapActionStrip!!.actions)
        assertNotNull(Bundleable.create(tplUnsaved))

        val actionsUnsaved = tplUnsaved.actionStrip!!.actions
        assertEquals(4, actionsUnsaved.size)
        actionsUnsaved.forEach { assertEquals(CarColor.DEFAULT, it.backgroundColor) }
        // Done is ALWAYS first with title+icon so AA never clips it; secondary actions are icon-only
        assertEquals("Done", actionsUnsaved[0].title?.toString())
        assertNull(actionsUnsaved[1].title)
        assertNull(actionsUnsaved[2].title)
        assertNull(actionsUnsaved[3].title)

        val msgInfo = tplUnsaved.navigationInfo as MessageInfo
        assertEquals("Arrived", msgInfo.title.toString())
        val msgText = msgInfo.text.toString()
        assertTrue("Expected concise non-truncated address, got: $msgText", msgText.contains("Building 3, St 991"))
        assertFalse("Arrived card must strip stale minute suffix, got: $msgText", msgText.contains("min"))
        assertFalse("Arrival card must never contain mid-word ellipsis", msgText.contains("..."))

        val noOpDone = object : androidx.car.app.OnDoneCallback {}

        // 1-tap Save Parking (index 1) saves to My Car immediately
        assertNull(app.savedPlaces.parkedCar)
        actionsUnsaved[1].onClickDelegate!!.sendClick(noOpDone)
        assertNotNull("Save Parking action must save parkedCar immediately", app.savedPlaces.parkedCar)

        // 1-tap Favorite (index 3) saves destination to Favorites immediately
        assertFalse(app.savedPlaces.isFavorite(unsavedDest))
        actionsUnsaved[3].onClickDelegate!!.sendClick(noOpDone)
        assertTrue("Favorite action must save destination immediately", app.savedPlaces.isFavorite(unsavedDest))

        // After saving to Favorites, Favorite action disappears cleanly -> 3 actions (Done, Save Parking, Parking)
        val tplAfterFav = screenEn.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(tplAfterFav.actionStrip!!.actions)
        assertEquals(3, tplAfterFav.actionStrip!!.actions.size)
        assertEquals("Done", tplAfterFav.actionStrip!!.actions[0].title?.toString())

        // B. Saved Home destination -> clean "Arrived · Home" header & Arabic localization
        app.savedPlaces.home = homeDest
        val routeHome = routeUnsaved.copy(destination = homeDest)
        val arrivedHome = arrivedUnsaved.copy(route = routeHome)
        screenEn.setStateForTest(arrivedHome)
        val tplHomeEn = screenEn.onGetTemplate() as NavigationTemplate
        val msgHomeEn = tplHomeEn.navigationInfo as MessageInfo
        assertEquals("Arrived · Home", msgHomeEn.title.toString())
        assertEquals("Building 3, St 991 · Arrived safely, Alhamdulillah.", msgHomeEn.text.toString())
        assertEquals(3, tplHomeEn.actionStrip!!.actions.size)

        // Arabic locale Arrival state
        val carCtxAr = createCarContext(apiLevel = 7, locale = Locale("ar"))
        val screenAr = CarNavigationScreen(carCtxAr, app, CarMapSurfaceRenderer(carCtxAr, app))
        val newArDest = PlaceResult("ar-1", "سوق واقف", "مبنى 3، شارع 991، الدوحة", destPoint)
        screenAr.setStateForTest(
            arrivedUnsaved.copy(
                route = routeUnsaved.copy(destination = newArDest),
                tripSummary = TripSummary(newArDest.name, 6200, 540, 1_700_000_000_000L)
            )
        )
        val tplAr = screenAr.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(tplAr.actionStrip!!.actions)
        assertNotNull(Bundleable.create(tplAr))
        assertEquals(4, tplAr.actionStrip!!.actions.size)
        assertEquals("إنهاء", tplAr.actionStrip!!.actions[0].title?.toString())
        val msgAr = tplAr.navigationInfo as MessageInfo
        assertTrue("Expected Arabic arrived header, got: ${msgAr.title}", msgAr.title.toString().startsWith("وصلت"))
    }

    @Test
    fun robolectricCarNavigationScreen_approachingExitWithJunctionImageExitShieldAndLanes_zeroErrors() {
        val p0 = GeoPoint(25.2100, 51.5000)
        val p1 = GeoPoint(25.2500, 51.5200)
        val exitStep = NavStep(
            point = p0,
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14 toward Al Wakrah / Mesaimeer",
            street = "G-Ring Rd",
            signpostText = "Al Wakrah / Mesaimeer",
            exitNumber = "14",
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            ),
            routeOffsetSeconds = 25
        )
        val route = RoutePlan(
            destination = PlaceResult("d1", "Al Wakrah", "Qatar", p1),
            points = listOf(p0, p1),
            steps = listOf(
                exitStep,
                NavStep(p1, 4500, ManeuverKind.ARRIVE, "Arrive at Al Wakrah", street = "Al Wakrah Rd", routeOffsetSeconds = 260)
            ),
            trafficSections = emptyList(),
            lengthMeters = 4500,
            travelTimeSeconds = 260,
            trafficDelaySeconds = 0
        )

        val carCtx = createCarContext(apiLevel = 7, locale = Locale.ENGLISH)
        val screen = CarNavigationScreen(carCtx, app, CarMapSurfaceRenderer(carCtx, app))
        val approachState = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 200L,
            route = route,
            alternatives = listOf(route),
            currentStepIndex = 0,
            distanceToNextStepMeters = 450,
            remainingDistanceMeters = 4300,
            remainingTimeSeconds = 240,
            speedKmh = 100
        )
        screen.setStateForTest(approachState)

        val template = screen.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(template.actionStrip!!.actions)
        ActionsConstraints.ACTIONS_CONSTRAINTS_MAP.validateOrThrow(template.mapActionStrip!!.actions)
        template.actionStrip!!.actions.forEach { assertEquals(CarColor.DEFAULT, it.backgroundColor) }

        val routingInfo = template.navigationInfo as RoutingInfo
        assertNotNull("Expected overhead highway gantry junctionImage", routingInfo.junctionImage)
        val step = routingInfo.currentStep!!
        assertNotNull("Expected paired lanesImage", step.lanesImage)
        assertEquals(3, step.lanes.size)
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(step.cue!!)
        val spanned = step.cue!!.toCharSequence() as Spanned
        assertTrue(spanned.getSpans(0, spanned.length, CarIconSpan::class.java).isNotEmpty())
        assertNotNull("Junction image CarIcon must serialize cleanly over AA Binder IPC", Bundleable.create(routingInfo.junctionImage!!))

        // Fork step with junctionImage (without Robolectric-instrumented CarIconSpan) validates full Template Bundleable
        val forkOnlyStep = exitStep.copy(
            maneuver = ManeuverKind.SLIGHT_RIGHT,
            instruction = "Keep right toward Al Wakrah",
            exitNumber = ""
        )
        val forkRoute = route.copy(steps = listOf(forkOnlyStep, route.steps.last()))
        screen.setStateForTest(approachState.copy(route = forkRoute, alternatives = listOf(forkRoute)))
        val forkTemplate = screen.onGetTemplate() as NavigationTemplate
        assertNotNull((forkTemplate.navigationInfo as RoutingInfo).junctionImage)
        assertNotNull("Approaching fork template with junctionImage + lanes must serialize cleanly", Bundleable.create(forkTemplate))

        // After passing the exit -> junctionImage automatically clears
        screen.setStateForTest(approachState.copy(currentStepIndex = 1, distanceToNextStepMeters = 3800))
        val passedTemplate = screen.onGetTemplate() as NavigationTemplate
        val passedRouting = passedTemplate.navigationInfo as RoutingInfo
        assertNull("Junction image must be cleared after passing exit", passedRouting.junctionImage)
    }
}
