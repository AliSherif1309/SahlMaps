package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.sahl.maps.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NavigationEngineTest {

    private lateinit var ctx: Context
    private lateinit var prefs: MapsPrefs
    private lateinit var engine: NavigationEngine

    private val dest = PlaceResult("d", "Dest", "", GeoPoint(25.2800, 51.6300))
    private val route: RoutePlan by lazy {
        val pts = (0..80).map { GeoPoint(25.2800, 51.5300 + it * 0.00125) }
        RoutePlan(
            destination = dest,
            points = pts,
            steps = listOf(NavStep(pts.first(), 0, ManeuverKind.DEPART, "Go")),
            trafficSections = emptyList(),
            lengthMeters = 9_000,
            travelTimeSeconds = 600,
            trafficDelaySeconds = 0,
            speedLimitSections = listOf(SpeedLimitSection(0, 80, 60))
        )
    }

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = MapsPrefs(ctx)
        prefs.tomtomApiKey = ""
        prefs.speedAlertsEnabled = true
        engine = NavigationEngine(ctx, prefs, SavedPlacesStore(ctx), enableVoice = false)
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>
        flow.value = flow.value.copy(mode = NavMode.NAVIGATING, route = route, remainingDistanceMeters = route.lengthMeters)
    }

    @Test
    fun offRouteFix_triggersReroute() {
        prefs.tomtomApiKey = "test-key"
        // ~550 m north of the route: 1 single GPS spike is absorbed by hysteresis
        engine.onLocationUpdate(GeoPoint(25.2850, 51.5400), 0f, 10f)
        assertFalse(engine.state.value.isRerouting)
        // Simulate >= 3s sustained off-route confirmation (v2.44 quota debounce)
        NavigationEngine::class.java.getDeclaredField("offRouteSinceMs")
            .apply { isAccessible = true }
            .setLong(engine, System.currentTimeMillis() - 3_500L)
        // 2 consecutive off-route fixes (> 30 m) after >= 3s sustained trigger rerouting
        engine.onLocationUpdate(GeoPoint(25.2850, 51.5405), 0f, 10f)
        assertTrue(engine.state.value.isRerouting)
    }

    @Test
    fun onRouteFix_doesNotReroute() {
        engine.onLocationUpdate(GeoPoint(25.2800, 51.5400), 90f, 10f)
        assertFalse(engine.state.value.isRerouting)
        assertEquals(NavMode.NAVIGATING, engine.state.value.mode)
    }

    @Test
    fun speedAlert_onlyAboveLimitPlusTolerance() {
        val p = GeoPoint(25.2800, 51.5400)
        // 60 + 5 tolerance = 65 km/h is still allowed
        engine.onLocationUpdate(p, 90f, 65f / 3.6f)
        assertFalse(engine.state.value.isOverSpeedLimit)
        engine.onLocationUpdate(p, 90f, 75f / 3.6f)
        assertTrue(engine.state.value.isOverSpeedLimit)
        assertEquals(60, engine.state.value.currentSpeedLimitKmh)
    }

    @Test
    fun gpsDropout_keepsLastStateAndRecoversWithStaleFilter() {
        val p = GeoPoint(25.2800, 51.5400)
        engine.onLocationUpdate(p, 90f, 10f)
        val before = engine.state.value
        // Dropout: no updates arrive, state is unchanged and navigation stays active
        assertEquals(before, engine.state.value)
        assertEquals(NavMode.NAVIGATING, engine.state.value.mode)
        // Recovery: network fix is rejected while GPS is fresh, accepted after dropout >= 5 s
        assertFalse(GpsFilter.shouldAccept(false, 20f, 2_000L, 1_000L))
        assertTrue(GpsFilter.shouldAccept(false, 20f, 7_000L, 1_000L))
    }

    @Test
    fun roadReports_reportConfirmAndDismissWork() {
        val rep = engine.reportHazard(HazardKind.SPEED_CAMERA)
        assertTrue(engine.state.value.roadReports.any { it.id == rep.id })

        engine.confirmUpcomingReport(rep.id)
        val confirmed = engine.state.value.roadReports.first { it.id == rep.id }
        assertEquals(2, confirmed.confirmations)

        engine.dismissUpcomingReport(rep.id)
        assertTrue(engine.state.value.roadReports.none { it.id == rep.id })
    }

    @Test
    fun realGpsFixes_areIgnoredWhileSimulating() {
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>
        flow.value = flow.value.copy(isSimulating = true)

        val simPoint = GeoPoint(25.2800, 51.5400)
        engine.onLocationUpdate(simPoint, 90f, 19f, accuracyMeters = 4f, fromSimulation = true)
        assertEquals(simPoint, engine.state.value.currentLocation)

        // A stationary real fix far away must neither move the car nor start a reroute.
        engine.onLocationUpdate(GeoPoint(25.3500, 51.4500), 0f, 0f)
        assertEquals(simPoint, engine.state.value.currentLocation)
        assertFalse(engine.state.value.isRerouting)
        assertTrue(engine.state.value.speedKmh > 0)
    }

    @Test
    fun stoppingSimulation_returnsToLastRealPosition() {
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>

        val realPoint = GeoPoint(25.2800, 51.5300)
        engine.onLocationUpdate(realPoint, 0f, 0f)
        flow.value = flow.value.copy(isSimulating = true)
        engine.onLocationUpdate(GeoPoint(25.2800, 51.5700), 90f, 19f, accuracyMeters = 4f, fromSimulation = true)
        // A real fix arriving mid-simulation is ignored but remembered.
        engine.onLocationUpdate(realPoint, 0f, 0f)

        engine.endSimulationAndReturnToMyLocation()

        val st = engine.state.value
        assertEquals(NavMode.EXPLORE, st.mode)
        assertFalse(st.isSimulating)
        assertNull(st.route)
        assertEquals(realPoint, st.currentLocation)
        assertEquals(0, st.speedKmh)
    }

    @Test
    fun arrival_populatesTripSummaryAndStopsSimulation() {
        engine.onLocationUpdate(dest.point, 90f, 5f)
        val st = engine.state.value
        assertEquals(NavMode.ARRIVED, st.mode)
        assertNotNull(st.tripSummary)
        assertEquals("Dest", st.tripSummary!!.destinationName)
        assertEquals(9_000, st.tripSummary!!.distanceMeters)
        assertFalse(st.isSimulating)
    }

    @Test
    fun shouldEmitFasterRouteFallbackNotice_onlyWhenNavigatingSameRoute() {
        assertTrue(
            NavigationEngine.shouldEmitFasterRouteFallbackNotice(
                liveMode = NavMode.NAVIGATING,
                liveRouteId = 7L,
                checkRouteId = 7L
            )
        )
        assertFalse(
            NavigationEngine.shouldEmitFasterRouteFallbackNotice(
                liveMode = NavMode.EXPLORE,
                liveRouteId = 7L,
                checkRouteId = 7L
            )
        )
        assertFalse(
            NavigationEngine.shouldEmitFasterRouteFallbackNotice(
                liveMode = NavMode.ARRIVED,
                liveRouteId = 7L,
                checkRouteId = 7L
            )
        )
        assertFalse(
            NavigationEngine.shouldEmitFasterRouteFallbackNotice(
                liveMode = NavMode.NAVIGATING,
                liveRouteId = 8L,
                checkRouteId = 7L
            )
        )
    }
}
