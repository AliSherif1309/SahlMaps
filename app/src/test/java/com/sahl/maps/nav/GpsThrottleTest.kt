package com.sahl.maps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsThrottleTest {
    @Test
    fun staysFullRateWhileMoving() {
        val t = GpsThrottle()
        assertNull(t.onSpeedSample(40f, 0L))
        assertEquals(GpsThrottle.MOVING, t.current)
    }

    @Test
    fun relaxesOnlyAfterFifteenSecondsStationary() {
        val t = GpsThrottle()
        assertNull(t.onSpeedSample(0f, 1_000L))
        assertNull(t.onSpeedSample(2f, 15_000L))
        assertEquals(GpsThrottle.STATIONARY, t.onSpeedSample(1f, 16_500L))
        assertEquals(3000L, t.current.minTimeMs)
        assertEquals(5f, t.current.minDistanceM, 0f)
    }

    @Test
    fun recoversWhenMovingAgain() {
        val t = GpsThrottle()
        t.onSpeedSample(0f, 0L)
        t.onSpeedSample(0f, 20_000L)
        assertEquals(GpsThrottle.MOVING, t.onSpeedSample(30f, 21_000L))
    }
}
