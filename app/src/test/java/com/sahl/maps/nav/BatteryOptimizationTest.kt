package com.sahl.maps.nav

import com.sahl.maps.data.NavMode
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryOptimizationTest {

    @Test
    fun frameThrottlePolicy_enforcesPhoneAndCarFpsCaps() {
        assertEquals(16L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS)
        assertEquals(33L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS)
        assertEquals(16L, NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS)
        assertEquals(16L, NavFrameThrottlePolicy.CAR_ACTIVE_MOTION_INTERVAL_MS)

        // Phone VSync-aligned 60 FPS (16ms nominal, 14.5ms nanos tolerance so 60/120Hz never skips)
        assertFalse(NavFrameThrottlePolicy.shouldDispatchFrameNanos(8_333_333L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(14_500_000L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(16_666_667L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))

        // Android Auto VSync-aligned 30 FPS cruise (33ms nominal, 30ms nanos tolerance -> zero 3:2 judder)
        assertFalse(NavFrameThrottlePolicy.shouldDispatchFrameNanos(16_666_667L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(30_000_000L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(33_333_333L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
    }

    @Test
    fun frameThrottlePolicy_skipsSettledStationaryRedrawsAndWakesOnMoveOrTurn() {
        // Stationary & settled & minimal move/turn -> skip redraw
        assertTrue(
            NavFrameThrottlePolicy.shouldSkipStationaryRedraw(
                speedKmh = 0f,
                interpFrac = 1f,
                distanceMovedM = 0.8,
                headingDeltaDeg = 1.0f
            )
        )
        // Still interpolating -> must NOT skip
        assertFalse(
            NavFrameThrottlePolicy.shouldSkipStationaryRedraw(
                speedKmh = 0f,
                interpFrac = 0.6f,
                distanceMovedM = 0.2,
                headingDeltaDeg = 0.5f
            )
        )
        // Moving >= 5.4 km/h (1.5 m/s) -> must NOT skip
        assertFalse(
            NavFrameThrottlePolicy.shouldSkipStationaryRedraw(
                speedKmh = 5.4f,
                interpFrac = 1f,
                distanceMovedM = 0.0,
                headingDeltaDeg = 0.0f
            )
        )
        // Position shifted > 1.5m -> wake up and redraw
        assertFalse(
            NavFrameThrottlePolicy.shouldSkipStationaryRedraw(
                speedKmh = 0.5f,
                interpFrac = 1f,
                distanceMovedM = 1.6,
                headingDeltaDeg = 0.0f
            )
        )
        // Heading rotated > 2 deg -> wake up and redraw
        assertFalse(
            NavFrameThrottlePolicy.shouldSkipStationaryRedraw(
                speedKmh = 0.5f,
                interpFrac = 1f,
                distanceMovedM = 0.0,
                headingDeltaDeg = 2.5f
            )
        )
    }

    @Test
    fun alternativeRoutePolling_skippedWhenStationaryAllowedWhenMoving() {
        assertFalse(NavigationEngine.shouldPollAlternatives(0f))
        assertFalse(NavigationEngine.shouldPollAlternatives(5f))
        assertFalse(NavigationEngine.shouldPollAlternatives(7.9f))
        assertTrue(NavigationEngine.shouldPollAlternatives(8f))
        assertTrue(NavigationEngine.shouldPollAlternatives(60f))
    }

    @Test
    fun navigationService_shouldStayRunning_falseWhenParkedAndIdle() {
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.EXPLORE))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.PREVIEW))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.ARRIVED))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.NAVIGATING))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.EXPLORE))
    }
}
