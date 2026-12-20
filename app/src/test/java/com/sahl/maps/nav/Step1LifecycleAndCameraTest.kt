package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.ui.MapRouteRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Step1LifecycleAndCameraTest {

    private fun sampleRoute(id: String): RoutePlan {
        val pts = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2850, 51.5300),
            GeoPoint(25.2900, 51.5300)
        )
        return RoutePlan(
            destination = PlaceResult(id, "Dest $id", "Doha", pts.last()),
            points = pts,
            steps = listOf(NavStep(pts.first(), 0, ManeuverKind.DEPART, "Head north")),
            trafficSections = emptyList(),
            lengthMeters = 1_100,
            travelTimeSeconds = 120,
            trafficDelaySeconds = 0
        )
    }

    @Test
    fun stopNavigation_withCarSessionActive_resetsToExploreAndAllowsSecondRoute() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        val engine = NavigationEngine(ctx, prefs, SavedPlacesStore(ctx), enableVoice = false)

        val counterField = NavigationService::class.java.getDeclaredField("activeMainCarSessions")
            .apply { isAccessible = true }
        val activeSessions = counterField.get(null) as AtomicInteger
        val prevCount = activeSessions.get()
        try {
            activeSessions.set(1)
            assertTrue(NavigationService.carSessionActive)
            assertTrue(NavigationService.shouldStayRunning(NavigationService.carSessionActive, NavMode.EXPLORE))
            assertFalse(NavigationService.shouldStayRunning(false, NavMode.EXPLORE))

            @Suppress("UNCHECKED_CAST")
            val stateFlow = NavigationEngine::class.java.getDeclaredField("_state")
                .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>

            // Start 1st route
            stateFlow.value = stateFlow.value.copy(mode = NavMode.PREVIEW, route = sampleRoute("r1"), routeId = 1L)
            engine.startNavigation()
            assertEquals(NavMode.NAVIGATING, engine.state.value.mode)

            // Tap End -> EXPLORE, service must stay eligible to run for AA free-drive
            engine.stopNavigation()
            assertEquals(NavMode.EXPLORE, engine.state.value.mode)
            assertNull(engine.state.value.route)
            assertTrue(NavigationService.carSessionActive)
            assertTrue(NavigationService.shouldStayRunning(NavigationService.carSessionActive, engine.state.value.mode))

            // Start 2nd route immediately after End
            stateFlow.value = stateFlow.value.copy(mode = NavMode.PREVIEW, route = sampleRoute("r2"), routeId = 2L)
            engine.startNavigation()
            assertEquals(NavMode.NAVIGATING, engine.state.value.mode)
            assertEquals("r2", engine.state.value.route?.destination?.id)
        } finally {
            activeSessions.set(prevCount)
        }
    }

    @Test
    fun cameraAlertEngine_speedAdaptiveLeadDistances() {
        assertEquals(600.0, CameraAlertEngine.leadDistanceMetersForSpeed(80f), 0.01)
        assertEquals(600.0, CameraAlertEngine.leadDistanceMetersForSpeed(120f), 0.01)
        assertEquals(450.0, CameraAlertEngine.leadDistanceMetersForSpeed(79f), 0.01)
        assertEquals(450.0, CameraAlertEngine.leadDistanceMetersForSpeed(50f), 0.01)
        assertEquals(300.0, CameraAlertEngine.leadDistanceMetersForSpeed(49f), 0.01)

        val origin = GeoPoint(25.2800, 51.5300)
        val p520 = GeoMath.projectPoint(origin, 0.0, 520.0)
        val p380 = GeoMath.projectPoint(origin, 0.0, 380.0)
        val cam520mNorth = CameraPin("c520", CameraType.SPEED, p520.lat, p520.lon, bearingDeg = 0f)
        val cam380mNorth = CameraPin("c380", CameraType.SPEED, p380.lat, p380.lon, bearingDeg = 0f)

        // At 90 km/h (600m lead), 520m camera triggers
        assertNotNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(cam520mNorth),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 90f
            )
        )
        // At 60 km/h (450m lead), 520m camera does NOT trigger yet, 380m camera DOES
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(cam520mNorth),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f
            )
        )
        assertNotNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(cam380mNorth),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f
            )
        )
        // At 40 km/h (300m lead), 380m camera does NOT trigger yet
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(cam380mNorth),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 40f
            )
        )
    }

    @Test
    fun cameraAlertEngine_ignoresBehindCameraAndDismissesAfterPassing() {
        val origin = GeoPoint(25.2800, 51.5300)
        val pBehind = GeoMath.projectPoint(origin, 180.0, 120.0)
        val pAhead = GeoMath.projectPoint(origin, 0.0, 35.0)
        val camBehind = CameraPin("behind", CameraType.SPEED, pBehind.lat, pBehind.lon, bearingDeg = 0f)
        val camAhead = CameraPin("ahead", CameraType.SPEED, pAhead.lat, pAhead.lon, bearingDeg = 0f)

        // Behind camera must never trigger when driving north (0°)
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(camBehind),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 70f
            )
        )

        // Approaching camera at 35m triggers while closing
        assertNotNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(camAhead),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 70f,
                activeCameraId = "ahead",
                activeCameraMinDistMeters = 35
            )
        )

        // Once min distance was < 40m (e.g. 20m) and distance increases (35m), dismiss immediately
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(camAhead),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 70f,
                activeCameraId = "ahead",
                activeCameraMinDistMeters = 20
            )
        )
    }

    @Test
    fun computePredictiveBearing_holdsActualHeadingWithin80mOfManeuver() {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoMath.projectPoint(p0, 0.0, 30.0)
        val p2 = GeoMath.projectPoint(p1, 90.0, 60.0) // sharp right turn ahead

        val held = MapRouteRenderer.computePredictiveBearing(
            currentPos = p0,
            fallbackBearing = 0f,
            routePoints = listOf(p0, p1, p2),
            hintSegmentIndex = 0,
            lookAheadMeters = 35.0,
            distanceToNextStepMeters = 60
        )
        assertEquals(0f, held, 0.01f)
    }
}
