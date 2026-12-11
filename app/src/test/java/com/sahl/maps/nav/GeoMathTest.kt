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
    fun distanceToPolylineMeters_detectsOnRouteAndOffRoute() {
        val line = listOf(
            GeoPoint(25.2854, 51.5310),
            GeoPoint(25.2954, 51.5310)
        )
        val onRoute = GeoPoint(25.2900, 51.5310)
        val offRoute = GeoPoint(25.2900, 51.5330) // ~200m east

        assertTrue(GeoMath.distanceToPolylineMeters(onRoute, line) < 5.0)
        assertTrue(GeoMath.distanceToPolylineMeters(offRoute, line) > 150.0)
    }
}
