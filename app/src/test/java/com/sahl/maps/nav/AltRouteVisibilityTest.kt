package com.sahl.maps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AltRouteVisibilityTest {

    @Test
    fun alternativeRefreshConstants_matchFasterForkCadence() {
        assertEquals(90_000L, NavigationEngine.ALT_REFRESH_INTERVAL_MS)
        assertEquals(1_200.0, NavigationEngine.ALT_REFRESH_MIN_DRIVEN_M, 0.01)
        assertEquals(1_000.0, NavigationEngine.ALT_REFRESH_MIN_REMAINING_M, 0.01)
        assertTrue(NavigationEngine.shouldPollAlternatives(8f))
        assertTrue(NavigationEngine.shouldPollAlternatives(60f))
        assertFalse(NavigationEngine.shouldPollAlternatives(7.9f))
    }
}
