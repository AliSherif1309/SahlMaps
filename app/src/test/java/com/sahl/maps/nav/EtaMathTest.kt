package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import org.junit.Assert.assertEquals
import org.junit.Test

class EtaMathTest {
    private fun step(offM: Int, offS: Int) =
        NavStep(GeoPoint(0.0, 0.0), offM, ManeuverKind.STRAIGHT, "x", routeOffsetSeconds = offS)

    @Test
    fun jamNearTheEnd_isNotSpreadEvenly() {
        // 10 km: first 8 km take 400 s, last 2 km take 800 s (jam).
        val steps = listOf(step(8000, 400))
        // At 8 km, the remaining 800 s must be reported, not 20% of 1200 = 240 s.
        assertEquals(800, EtaMath.remainingSeconds(steps, 8000.0, 10000.0, 1200))
    }

    @Test
    fun interpolatesInsideASegment() {
        val steps = listOf(step(8000, 400))
        assertEquals(1000, EtaMath.remainingSeconds(steps, 4000.0, 10000.0, 1200))
    }

    @Test
    fun missingTimes_fallBackToDistanceRatio() {
        val steps = listOf(step(8000, -1))
        assertEquals(600, EtaMath.remainingSeconds(steps, 5000.0, 10000.0, 1200))
    }

    @Test
    fun startAndEnd() {
        val steps = listOf(step(8000, 400))
        assertEquals(1200, EtaMath.remainingSeconds(steps, 0.0, 10000.0, 1200))
        assertEquals(0, EtaMath.remainingSeconds(steps, 10000.0, 10000.0, 1200))
    }
}
