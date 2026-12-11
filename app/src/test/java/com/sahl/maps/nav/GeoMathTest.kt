package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import org.junit.Assert.*
import org.junit.Test

class GeoMathTest {

    @Test
    fun distanceMeters_dohaCornicheToKataraIsApprox8Km() {
        val corniche = GeoPoint(25.2854, 51.5310)
        val katara = GeoPoint(25.3596, 51.5256)
        val dist = GeoMath.distanceMeters(corniche, katara)
        assertTrue("Expected ~8.2 km, got $dist", dist in 7800.0..8600.0)
    }

    @Test
    fun snapToPolyline_computesAlongRouteAndRemainingDistance() {
        val line = listOf(
            GeoPoint(25.2854, 51.5310),
            GeoPoint(25.2954, 51.5310),
            GeoPoint(25.3054, 51.5310)
        )
        // Roughly halfway along segment 0, slightly east (~20m)
        val gps = GeoPoint(25.2904, 51.5312)
        val snap = GeoMath.snapToPolyline(gps, line)

        assertEquals(0, snap.segmentIndex)
        assertTrue("Expected off-route < 30m, got ${snap.distanceOffRouteMeters}", snap.distanceOffRouteMeters < 30.0)
        assertEquals(25.2904, snap.snappedPoint.lat, 1e-4)
        assertEquals(51.5310, snap.snappedPoint.lon, 1e-4)
        // Along distance should be ~1/4 of total 2-segment length (~556m of ~2224m)
        assertTrue(snap.distanceAlongRouteMeters in 500.0..620.0)
        assertTrue(snap.remainingDistanceMeters in 1600.0..1750.0)
    }

    @Test
    fun shortestAngleDelta_handlesWrapAround() {
        assertEquals(20f, GeoMath.shortestAngleDelta(350f, 10f), 0.01f)
        assertEquals(-20f, GeoMath.shortestAngleDelta(10f, 350f), 0.01f)
    }

    @Test
    fun speedAdaptiveCamera_transitionsFromCityToHighway() {
        val (cityZoom, cityTilt) = GeoMath.speedAdaptiveCamera(25)
        val (hwyZoom, hwyTilt) = GeoMath.speedAdaptiveCamera(115)
        assertEquals(16.8, cityZoom, 0.05)
        assertEquals(48.0, cityTilt, 0.1)
        assertEquals(15.0, hwyZoom, 0.05)
        assertEquals(55.0, hwyTilt, 0.1)
    }
}
