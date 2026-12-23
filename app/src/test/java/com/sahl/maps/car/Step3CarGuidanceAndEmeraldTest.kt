package com.sahl.maps.car

import android.app.Application
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Step3CarGuidanceAndEmeraldTest {

    private fun dummyRoute(id: String, lengthM: Int, timeSec: Int): RoutePlan {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2900, 51.5300)
        return RoutePlan(
            destination = PlaceResult(id, "Dest $id", "Doha", p1),
            points = listOf(p0, p1),
            steps = listOf(
                NavStep(p0, 0, ManeuverKind.TURN_RIGHT, "Turn right onto Al Amir St", street = "Al Amir St", routeOffsetSeconds = 40),
                NavStep(p1, lengthM, ManeuverKind.ARRIVE, "Arrive", routeOffsetSeconds = timeSec)
            ),
            trafficSections = emptyList(),
            lengthMeters = lengthM,
            travelTimeSeconds = timeSec,
            trafficDelaySeconds = 0
        )
    }

    @Test
    fun mapsPrefs_alwaysDarkOnCarDefaultsTrue() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        assertTrue(prefs.alwaysDarkOnCar)
    }

    @Test
    fun sahlMapStyles_darkCarUsesEmeraldPaletteAndNoLegacyBlueSlateHexes() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = true,
            tomtomApiKey = "dummy",
            highContrastCar = true
        )
        listOf("#0A3642", "#165066", "#222E3E", "#304157", "#B9CAE2", "#9EB2CC", "#B9C9DC", "#A8BEE0").forEach { hex ->
            assertFalse("Legacy blue-slate hex $hex should not appear in dark car style", json.contains(hex, ignoreCase = true))
        }
        listOf("#1A2824", "#243631", "#3D5A52", "#344F47", "#4A6960", "#0E2936", "#1C3A2C", "#0F3D36", "#112621", "#1B3830", "#D8E6DF", "#C4D9CF", "#E5BC54", "#D6D2C4").forEach { hex ->
            assertTrue("Expected Balanced Dark Emerald hex $hex in dark car style", json.contains(hex, ignoreCase = true))
        }
    }

    @Test
    fun carNavModelMapper_buildsDistinctStepAndDestinationEstimatesAndValidRoutingInfo() {
        val route = dummyRoute("r1", 5_400, 420)
        val st = NavState(
            mode = NavMode.NAVIGATING,
            route = route,
            currentStepIndex = 0,
            distanceToNextStepMeters = 320,
            remainingDistanceMeters = 5_400,
            remainingTimeSeconds = 420
        )
        val stepEst = CarNavModelMapper.buildStepEstimate(st)
        val destEst = CarNavModelMapper.buildDestinationEstimate(st)
        assertTrue(stepEst.remainingTimeSeconds >= 5L)
        assertEquals(420L, destEst.remainingTimeSeconds)
        assertEquals(5.4, destEst.remainingDistance!!.displayDistance, 0.05)

        val info = CarNavigationScreen.buildRoutingInfo(st, "Continue")
        assertNotNull(info.currentStep)
        assertNotNull(info.currentDistance)
        assertEquals("Turn right onto Al Amir St", info.currentStep!!.cue!!.toString())
    }

    @Test
    fun altRouteActionInNav_visibleOnlyWhenNavigatingWithMultipleAlternatives() {
        val r1 = dummyRoute("r1", 5_000, 400)
        val r2 = dummyRoute("r2", 5_600, 460)
        val navSingle = NavState(mode = NavMode.NAVIGATING, route = r1, alternatives = listOf(r1))
        val navMulti = NavState(mode = NavMode.NAVIGATING, route = r1, alternatives = listOf(r1, r2))
        val previewMulti = NavState(mode = NavMode.PREVIEW, route = r1, alternatives = listOf(r1, r2))

        assertFalse(CarNavigationScreen.shouldShowAltRouteActionInNav(navSingle))
        assertTrue(CarNavigationScreen.shouldShowAltRouteActionInNav(navMulti))
        assertFalse(CarNavigationScreen.shouldShowAltRouteActionInNav(previewMulti))
    }
}
