package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.car.CarCategoriesScreen
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoadPolishV198Test {

    @Test
    fun offRouteThresholdsAndAltRouteAutoAdoptAreFaster() {
        assertEquals(30.0, NavigationEngine.OFF_ROUTE_THRESHOLD_M, 0.01)
        assertEquals(2, NavigationEngine.OFF_ROUTE_CONSECUTIVE_FIXES)
        assertEquals(15_000L, NavigationEngine.REROUTE_COOLDOWN_MS)
        assertEquals(25.0, AlternativeRoutePolicy.AUTO_ADOPT_SNAP_THRESHOLD_M, 0.01)

        // Immediate off-route when > 22m off-route AND heading diverges > 55 deg
        assertTrue(
            NavigationEngine.shouldTriggerImmediateOffRoute(
                distOffRouteMeters = 25.0,
                hasValidBearing = true,
                bearingDeg = 90f,
                segBearingDeg = 0f
            )
        )
        // Not immediate when aligned with route
        assertFalse(
            NavigationEngine.shouldTriggerImmediateOffRoute(
                distOffRouteMeters = 25.0,
                hasValidBearing = true,
                bearingDeg = 10f,
                segBearingDeg = 0f
            )
        )
        // Not immediate when < 22m off-route
        assertFalse(
            NavigationEngine.shouldTriggerImmediateOffRoute(
                distOffRouteMeters = 15.0,
                hasValidBearing = true,
                bearingDeg = 120f,
                segBearingDeg = 0f
            )
        )
    }

    @Test
    fun remainingRouteVertexZeroAnchorsAtExactPuckPosition() {
        val next1 = GeoPoint(25.2860, 51.5310)
        val next2 = GeoPoint(25.2870, 51.5310)
        val puck = GeoPoint(25.2855, 51.53105)

        val anchored = MapRouteRenderer.anchorRemainingRoutePoints(listOf(next1, next2), puck)
        assertEquals(3, anchored.size)
        assertEquals(puck, anchored[0])
        assertEquals(next1, anchored[1])
        assertEquals(next2, anchored[2])
    }

    @Test
    fun tunnelAndOverpassRedLightCameraAlertsAreSuppressed() {
        val cam = CameraPin(
            id = "rl_1",
            type = CameraType.RED_LIGHT,
            lat = 25.2860,
            lon = 51.5310,
            bearingDeg = 0f
        )
        val route = listOf(
            GeoPoint(25.2840, 51.5310),
            GeoPoint(25.2880, 51.5310)
        )
        val pos = GeoPoint(25.2845, 51.5310)

        // Suppressed when GPS accuracy degraded (> 28m, e.g. tunnel/underpass)
        val degraded = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam),
            currentPos = pos,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 50f,
            routePoints = route,
            traversedPointIndex = 0,
            accuracyMeters = 35f
        )
        assertNull(degraded)

        // Detected when GPS accuracy is good and within <= 20m corridor
        val clean = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam),
            currentPos = pos,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 50f,
            routePoints = route,
            traversedPointIndex = 0,
            accuracyMeters = 8f
        )
        assertNotNull(clean)
    }

    @Test
    fun aaCategoriesListContainsAllSixRequiredEntries() {
        assertEquals(6, CarCategoriesScreen.CATEGORIES.size)
        val queries = CarCategoriesScreen.CATEGORIES.map { it.second }.toSet()
        assertTrue(queries.contains("gas station"))
        assertTrue(queries.contains("mosque"))
        assertTrue(queries.contains("restaurant"))
        assertTrue(queries.contains("pharmacy"))
        assertTrue(queries.contains("parking"))
        assertTrue(queries.contains("hospital"))
    }
}
