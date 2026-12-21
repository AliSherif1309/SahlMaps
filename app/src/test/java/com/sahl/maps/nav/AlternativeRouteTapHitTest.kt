package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Test

class AlternativeRouteTapHitTest {

    private fun route(id: String, pts: List<GeoPoint>): RoutePlan {
        val dest = PlaceResult(id = id, name = id, address = "", point = pts.last())
        return RoutePlan(
            destination = dest,
            points = pts,
            steps = emptyList(),
            lengthMeters = 1000,
            travelTimeSeconds = 120,
            trafficDelaySeconds = 0,
            trafficSections = emptyList()
        )
    }

    @Test
    fun screenMetersTolerance_clampsAndHandlesInvalidInputs() {
        assertEquals(60.0, AlternativeRoutePolicy.screenMetersTolerance(0.5, 50.0, minMeters = 60.0), 0.01)
        assertEquals(5000.0, AlternativeRoutePolicy.screenMetersTolerance(200.0, 50.0, maxMeters = 5000.0), 0.01)
        assertEquals(280.0, AlternativeRoutePolicy.screenMetersTolerance(5.0, 56.0), 0.01)
        assertEquals(60.0, AlternativeRoutePolicy.screenMetersTolerance(Double.NaN, 50.0, minMeters = 60.0), 0.01)
        assertEquals(140.0, AlternativeRoutePolicy.screenMetersTolerance(0.0, 50.0, minMeters = 140.0), 0.01)
    }

    @Test
    fun findTappedAlternativeIndex_selectsClosestNonSelectedAndSwitchesBack() {
        val r0 = route("r0", listOf(GeoPoint(25.280, 51.500), GeoPoint(25.290, 51.500)))
        val r1 = route("r1", listOf(GeoPoint(25.280, 51.510), GeoPoint(25.290, 51.510)))
        val r2 = route("r2", listOf(GeoPoint(25.280, 51.520), GeoPoint(25.290, 51.520)))
        val alts = listOf(r0, r1, r2)

        // Tap near r1 while r0 is selected -> promotes r1 (index 1)
        val tapNearR1 = GeoPoint(25.285, 51.5104)
        assertEquals(1, AlternativeRoutePolicy.findTappedAlternativeIndex(tapNearR1, alts, selectedIndex = 0, maxDistanceMeters = 200.0))

        // Once r1 is selected, tapping near r0 switches right back to r0 (index 0)
        val tapNearR0 = GeoPoint(25.285, 51.5004)
        assertEquals(0, AlternativeRoutePolicy.findTappedAlternativeIndex(tapNearR0, alts, selectedIndex = 1, maxDistanceMeters = 200.0))

        // Tapping near the already-selected route returns -1
        assertEquals(-1, AlternativeRoutePolicy.findTappedAlternativeIndex(tapNearR1, alts, selectedIndex = 1, maxDistanceMeters = 200.0))

        // Tapping far from every route returns -1
        val tapFar = GeoPoint(25.285, 51.550)
        assertEquals(-1, AlternativeRoutePolicy.findTappedAlternativeIndex(tapFar, alts, selectedIndex = 0, maxDistanceMeters = 200.0))
    }

    @Test
    fun findTappedAlternativeIndex_ignoresSingleRouteList() {
        val r0 = route("r0", listOf(GeoPoint(25.280, 51.500), GeoPoint(25.290, 51.500)))
        assertEquals(-1, AlternativeRoutePolicy.findTappedAlternativeIndex(GeoPoint(25.285, 51.500), listOf(r0), 0, 500.0))
    }
}
