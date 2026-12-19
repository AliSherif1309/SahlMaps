package com.sahl.maps.nav

import com.sahl.maps.data.NavMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedHudPolicyTest {

    @Test
    fun isOverSpeedLimit_triggersStrictlyAboveLimitPlus5() {
        assertFalse(SpeedHudPolicy.isOverSpeedLimit(60, 60))
        assertFalse(SpeedHudPolicy.isOverSpeedLimit(65, 60))
        assertTrue(SpeedHudPolicy.isOverSpeedLimit(66, 60))
        assertFalse(SpeedHudPolicy.isOverSpeedLimit(120, null))
        assertFalse(SpeedHudPolicy.isOverSpeedLimit(120, 0))
    }

    @Test
    fun alertLevel_distinguishesNormalAmberAndRed() {
        assertEquals(SpeedAlertLevel.NORMAL, SpeedHudPolicy.alertLevel(80, 80))
        assertEquals(SpeedAlertLevel.NORMAL, SpeedHudPolicy.alertLevel(85, 80))
        assertEquals(SpeedAlertLevel.WARNING_AMBER, SpeedHudPolicy.alertLevel(86, 80))
        assertEquals(SpeedAlertLevel.WARNING_AMBER, SpeedHudPolicy.alertLevel(95, 80))
        assertEquals(SpeedAlertLevel.OVER_RED, SpeedHudPolicy.alertLevel(96, 80))
        assertEquals(SpeedAlertLevel.NORMAL, SpeedHudPolicy.alertLevel(100, null))
    }

    @Test
    fun smoothSpeedKmh_clampsNoiseAndSmoothsGradually() {
        assertEquals(0f, SpeedHudPolicy.smoothSpeedKmh(0f, 0.2f), 1e-3f)
        val first = SpeedHudPolicy.smoothSpeedKmh(0f, 20f) // 72 km/h raw
        assertTrue(first > 0f && first < 72f)
        val second = SpeedHudPolicy.smoothSpeedKmh(first, 20f)
        assertTrue(second > first && second < 72f)
    }

    @Test
    fun navigationService_shouldStayRunning_keepsAliveForCarSessionEvenWhenIdle() {
        // Car session active in free-drive -> MUST stay running
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.EXPLORE))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.PREVIEW))
        // Phone navigating with car disconnected -> MUST stay running
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.NAVIGATING))
        // Both car disconnected AND navigation idle -> stop cleanly
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.EXPLORE))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.PREVIEW))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.ARRIVED))
    }
}
