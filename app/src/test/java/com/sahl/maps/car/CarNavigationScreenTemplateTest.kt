package com.sahl.maps.car

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.CarColor
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.IncidentKind
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReport
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.TrafficIncident
import com.sahl.maps.data.TripSummary
import com.sahl.maps.data.FasterRouteSuggestion
import com.sahl.maps.nav.NavigationEngine
import com.sahl.maps.nav.TrafficAheadPolicy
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarNavigationScreenTemplateTest {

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
        baseContext = RuntimeEnvironment.getApplication()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        CarIconCache.clear()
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

    private fun createCarContext(apiLevel: Int = 7): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, baseContext)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    private fun createScreen(apiLevel: Int = 7): CarNavigationScreen {
        val carContext = createCarContext(apiLevel)
        val renderer = CarMapSurfaceRenderer(carContext, app)
        return CarNavigationScreen(carContext, app, renderer)
    }

    private fun sampleRoute(id: String = "r1", lengthMeters: Int = 5_400, seconds: Int = 420): RoutePlan {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2900, 51.5350)
        return RoutePlan(
            destination = PlaceResult(id, "Souq Waqif", "Doha, Qatar", p1),
            points = listOf(p0, p1),
            steps = listOf(
                NavStep(
                    point = p0,
                    routeOffsetMeters = 0,
                    maneuver = ManeuverKind.TURN_RIGHT,
                    instruction = "Turn right onto Al Corniche St",
                    street = "Al Corniche St",
                    lanes = listOf(
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
                    ),
                    routeOffsetSeconds = 40
                ),
                NavStep(
                    point = p1,
                    routeOffsetMeters = lengthMeters,
                    maneuver = ManeuverKind.ARRIVE,
                    instruction = "Arrive at Souq Waqif",
                    street = "Souq Waqif",
                    routeOffsetSeconds = seconds
                )
            ),
            trafficSections = emptyList(),
            lengthMeters = lengthMeters,
            travelTimeSeconds = seconds,
            trafficDelaySeconds = 0
        )
    }

    private fun assertValidNavigationTemplate(template: NavigationTemplate, expectMapActionStrip: Boolean = true) {
        assertEquals(CarIconCache.EMERALD_BG, template.backgroundColor)

        val actionStrip = template.actionStrip
        assertNotNull("NavigationTemplate must include main ActionStrip", actionStrip)
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(actionStrip!!.actions)
        actionStrip.actions.forEach { action ->
            assertEquals(
                "ActionStrip actions must not set custom background colors",
                CarColor.DEFAULT,
                action.backgroundColor
            )
        }

        if (expectMapActionStrip) {
            val mapStrip = template.mapActionStrip
            assertNotNull("API >= 2 NavigationTemplate must include MapActionStrip", mapStrip)
            ActionsConstraints.ACTIONS_CONSTRAINTS_MAP.validateOrThrow(mapStrip!!.actions)
            mapStrip.actions.forEach { action ->
                assertEquals(
                    "MapActionStrip actions must not set custom background colors",
                    CarColor.DEFAULT,
                    action.backgroundColor
                )
            }
        } else {
            assertNull("API 1 NavigationTemplate must omit MapActionStrip", template.mapActionStrip)
        }
    }

    @Test
    fun onGetTemplate_idleFreeDrive_buildsValidNavigationTemplate() {
        val screen = createScreen(apiLevel = 7)
        screen.setStateForTest(NavState(mode = NavMode.EXPLORE))

        val template = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(template)
        assertNull(template.navigationInfo)
        assertEquals(4, template.actionStrip!!.actions.size)
    }

    @Test
    fun onGetTemplate_routePreviewSingleAndMultiRoute_buildsValidNavigationTemplate() {
        val screen = createScreen(apiLevel = 7)
        val r1 = sampleRoute("r1", 5_400, 420)
        val r2 = sampleRoute("r2", 6_100, 480)

        // Single route preview
        screen.setStateForTest(
            NavState(
                mode = NavMode.PREVIEW,
                routeId = 1L,
                route = r1,
                alternatives = listOf(r1),
                currentStepIndex = 0,
                distanceToNextStepMeters = 350,
                remainingDistanceMeters = r1.lengthMeters,
                remainingTimeSeconds = r1.travelTimeSeconds
            )
        )
        val singleTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(singleTemplate)
        assertTrue(singleTemplate.navigationInfo is RoutingInfo)
        assertNotNull(singleTemplate.destinationTravelEstimate)
        assertEquals(4, singleTemplate.actionStrip!!.actions.size)

        // Multi-alternative route preview
        screen.setStateForTest(
            NavState(
                mode = NavMode.PREVIEW,
                routeId = 2L,
                route = r1,
                alternatives = listOf(r1, r2),
                currentStepIndex = 0,
                distanceToNextStepMeters = 350,
                remainingDistanceMeters = r1.lengthMeters,
                remainingTimeSeconds = r1.travelTimeSeconds
            )
        )
        val multiTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(multiTemplate)
        assertTrue(multiTemplate.navigationInfo is RoutingInfo)
        assertNotNull(multiTemplate.destinationTravelEstimate)
        assertEquals(4, multiTemplate.actionStrip!!.actions.size)
    }

    @Test
    fun onGetTemplate_activeNavigationSingleAndMultiAlt_buildsValidNavigationTemplate() {
        val screen = createScreen(apiLevel = 7)
        val r1 = sampleRoute("r1", 5_400, 420)
        val r2 = sampleRoute("r2", 5_900, 460)

        // Standard active navigation (with report action)
        screen.setStateForTest(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 10L,
                route = r1,
                alternatives = listOf(r1),
                currentStepIndex = 0,
                distanceToNextStepMeters = 280,
                remainingDistanceMeters = 5_100,
                remainingTimeSeconds = 390,
                voiceMuted = false
            )
        )
        val navTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(navTemplate)
        val routingInfo = navTemplate.navigationInfo as RoutingInfo
        assertFalse(routingInfo.isLoading)
        assertNotNull(routingInfo.currentStep)
        assertNotNull(navTemplate.destinationTravelEstimate)
        assertEquals(4, navTemplate.actionStrip!!.actions.size)

        // Active navigation with multiple alternatives + muted voice
        screen.setStateForTest(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 11L,
                route = r1,
                alternatives = listOf(r1, r2),
                currentStepIndex = 0,
                distanceToNextStepMeters = 180,
                remainingDistanceMeters = 4_900,
                remainingTimeSeconds = 370,
                voiceMuted = true
            )
        )
        val altNavTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(altNavTemplate)
        assertEquals(4, altNavTemplate.actionStrip!!.actions.size)
    }

    @Test
    fun onGetTemplate_activeRerouteAndAlerts_buildsValidTemplateAndAlerts() {
        val screen = createScreen(apiLevel = 7)
        val r1 = sampleRoute("r1", 5_400, 420)
        val faster = sampleRoute("r_fast", 4_800, 240)

        // Rerouting state
        val rerouteState = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 20L,
            route = r1,
            alternatives = listOf(r1),
            isRerouting = true,
            remainingDistanceMeters = 4_200,
            remainingTimeSeconds = 340
        )
        screen.setStateForTest(rerouteState)
        val rerouteTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(rerouteTemplate)
        val rerouteInfo = rerouteTemplate.navigationInfo as RoutingInfo
        assertTrue(rerouteInfo.isLoading)

        // Active faster-route alert state
        val fasterState = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 21L,
            route = r1,
            alternatives = listOf(r1),
            remainingDistanceMeters = 4_200,
            remainingTimeSeconds = 340,
            fasterRoute = FasterRouteSuggestion(faster, savedSeconds = 180, summaryLabel = "Save 3 min")
        )
        screen.setStateForTest(fasterState)
        val fasterTemplate = screen.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(fasterTemplate)
        val fasterAlert = screen.buildActiveAlert(fasterState)
        assertNotNull(fasterAlert)
        assertEquals(2, fasterAlert!!.actions.size)
        assertNotNull(Bundleable.create(fasterAlert))

        // Upcoming camera alert
        val cameraState = fasterState.copy(
            fasterRoute = null,
            upcomingCamera = CameraPin(
                id = "cam-1",
                type = CameraType.SPEED,
                lat = 25.285,
                lon = 51.532
            ),
            distanceToUpcomingCameraMeters = 250
        )
        screen.setStateForTest(cameraState)
        assertValidNavigationTemplate(screen.onGetTemplate() as NavigationTemplate)
        val cameraAlert = screen.buildActiveAlert(cameraState)
        assertNotNull(cameraAlert)
        assertNotNull(Bundleable.create(cameraAlert!!))

        // Upcoming road report alert
        val reportState = fasterState.copy(
            fasterRoute = null,
            upcomingReport = RoadReport(
                id = "rep-1",
                kind = HazardKind.POLICE,
                point = GeoPoint(25.285, 51.532),
                createdAtMillis = 1_000L,
                expiresAtMillis = 999_999L
            ),
            distanceToUpcomingReportMeters = 300
        )
        screen.setStateForTest(reportState)
        assertValidNavigationTemplate(screen.onGetTemplate() as NavigationTemplate)
        val reportAlert = screen.buildActiveAlert(reportState)
        assertNotNull(reportAlert)
        assertEquals(2, reportAlert!!.actions.size)
        assertNotNull(Bundleable.create(reportAlert))

        // Upcoming traffic incident alert
        val incidentState = fasterState.copy(
            fasterRoute = null,
            upcomingIncident = TrafficIncident(
                id = "inc-1",
                kind = IncidentKind.ACCIDENT,
                point = GeoPoint(25.285, 51.532),
                description = "Accident ahead",
                delaySeconds = 300
            )
        )
        screen.setStateForTest(incidentState)
        assertValidNavigationTemplate(screen.onGetTemplate() as NavigationTemplate)
        val incidentAlert = screen.buildActiveAlert(incidentState)
        assertNotNull(incidentAlert)
        assertNotNull(Bundleable.create(incidentAlert!!))

        // Jam ahead alert
        val jamAlert = screen.buildJamAlert(
            TrafficAheadPolicy.JamAheadAlert(
                distanceMeters = 450,
                delaySeconds = 240,
                severity = CongestionLevel.HEAVY,
                startPointIndex = 1
            )
        )
        assertNotNull(Bundleable.create(jamAlert))
    }

    @Test
    fun onGetTemplate_arrivedAndApiLevel1_buildsValidNavigationTemplate() {
        val r1 = sampleRoute("r1", 5_400, 420)
        val arrivedState = NavState(
            mode = NavMode.ARRIVED,
            route = r1,
            tripSummary = TripSummary(
                destinationName = "Souq Waqif",
                distanceMeters = 5_400,
                elapsedSeconds = 420,
                arrivedAtMillis = 1_700_000_000_000L
            )
        )

        val screenApi7 = createScreen(apiLevel = 7)
        screenApi7.setStateForTest(arrivedState)
        val arrivedTemplate = screenApi7.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(arrivedTemplate, expectMapActionStrip = true)
        assertTrue(arrivedTemplate.navigationInfo is MessageInfo)

        val screenApi1 = createScreen(apiLevel = 1)
        screenApi1.setStateForTest(
            NavState(
                mode = NavMode.NAVIGATING,
                route = r1,
                alternatives = listOf(r1),
                remainingDistanceMeters = 1_000,
                remainingTimeSeconds = 90
            )
        )
        val api1Template = screenApi1.onGetTemplate() as NavigationTemplate
        assertValidNavigationTemplate(api1Template, expectMapActionStrip = false)
    }

    @Test
    fun staleAlertCallback_doesNotClobberReplacementAlert() {
        val screen = createScreen(apiLevel = 7)
        val jamAlert = screen.buildJamAlert(
            TrafficAheadPolicy.JamAheadAlert(
                distanceMeters = 500,
                delaySeconds = 300,
                severity = CongestionLevel.HEAVY,
                startPointIndex = 1
            )
        )
        val bumpAlert = screen.buildSpeedBumpAlert(120)
        val noOpDone = object : androidx.car.app.OnDoneCallback {
            override fun onSuccess(response: androidx.car.app.serialization.Bundleable?) = Unit
            override fun onFailure(response: androidx.car.app.serialization.Bundleable) = Unit
        }

        // Simulate jamAlert replaced by bumpAlert as the currently shown alert
        screen.lastShownAlertId = bumpAlert.id
        screen.lastShownAlertSig = "bump:120"

        // Late onCancel / onDismiss from the stale jamAlert must NOT clear bumpAlert tracking
        jamAlert.callbackDelegate?.sendCancel(androidx.car.app.model.AlertCallback.REASON_TIMEOUT, noOpDone)
        assertEquals(bumpAlert.id, screen.lastShownAlertId)
        assertEquals("bump:120", screen.lastShownAlertSig)

        jamAlert.callbackDelegate?.sendDismiss(noOpDone)
        assertEquals(bumpAlert.id, screen.lastShownAlertId)
        assertEquals("bump:120", screen.lastShownAlertSig)

        // Matching dismiss for the active bumpAlert DOES clear tracking
        bumpAlert.callbackDelegate?.sendDismiss(noOpDone)
        assertEquals(null, screen.lastShownAlertId)
        assertEquals(null, screen.lastShownAlertSig)
    }

    @Test
    fun urgentInvalidation_triggersImmediatelyOnRouteIdChange() {
        val r1 = sampleRoute("r1", 5_400, 420)
        val k1 = CarTemplateDeduplicator.keyFor(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 1L,
                route = r1,
                currentStepIndex = 0,
                distanceToNextStepMeters = 600,
                remainingDistanceMeters = 5_400,
                remainingTimeSeconds = 420
            )
        )
        val kRouteSwapped = k1.copy(routeId = 2L)
        val kDistOnly = k1.copy(stepDistBucket = 550)

        assertTrue(CarNavigationScreen.isUrgentTemplateChange(k1, kRouteSwapped))
        assertTrue(!CarNavigationScreen.isUrgentTemplateChange(k1, kDistOnly))
        assertTrue(CarClusterScreen.isUrgentClusterChange(k1, kRouteSwapped))
        assertTrue(!CarClusterScreen.isUrgentClusterChange(k1, kDistOnly))
    }
}
