package com.sahl.maps.ui

import com.sahl.maps.nav.NavigationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTrimAndFlickerTest {

    @Test
    fun shouldAdvanceTrim_allowsInitialTrim() {
        assertTrue(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 0L,
                nextAlongM = 12.5,
                lastAlongM = -1.0,
                nextSegIdx = 1,
                lastSegIdx = -1
            )
        )
    }

    @Test
    fun shouldAdvanceTrim_blocksBackwardJitterAndSegmentRegression() {
        assertFalse(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 500L,
                nextAlongM = 98.0,
                lastAlongM = 100.0,
                nextSegIdx = 4,
                lastSegIdx = 4
            )
        )
        assertFalse(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 500L,
                nextAlongM = 105.0,
                lastAlongM = 100.0,
                nextSegIdx = 3,
                lastSegIdx = 4
            )
        )
    }

    @Test
    fun shouldAdvanceTrim_throttlesSub2mAndRapidSmallAdvances() {
        assertFalse(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 500L,
                nextAlongM = 101.9,
                lastAlongM = 100.0,
                nextSegIdx = 4,
                lastSegIdx = 4
            )
        )
        assertFalse(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 40L,
                nextAlongM = 102.5,
                lastAlongM = 100.0,
                nextSegIdx = 4,
                lastSegIdx = 4
            )
        )
        assertTrue(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 100L,
                nextAlongM = 102.5,
                lastAlongM = 100.0,
                nextSegIdx = 4,
                lastSegIdx = 4
            )
        )
        assertTrue(
            MapRouteRenderer.shouldAdvanceTrim(
                elapsedMs = 40L,
                nextAlongM = 104.2,
                lastAlongM = 100.0,
                nextSegIdx = 4,
                lastSegIdx = 4
            )
        )
    }

    @Test
    fun computeTurnArrowVisibilityAndScale_appliesBoundaryHysteresis() {
        assertEquals(false to false, MapRouteRenderer.computeTurnArrowVisibilityAndScale(610, false, false))
        assertEquals(true to false, MapRouteRenderer.computeTurnArrowVisibilityAndScale(600, false, false))
        assertEquals(true to false, MapRouteRenderer.computeTurnArrowVisibilityAndScale(615, true, false))
        assertEquals(false to false, MapRouteRenderer.computeTurnArrowVisibilityAndScale(621, true, false))

        assertEquals(true to true, MapRouteRenderer.computeTurnArrowVisibilityAndScale(120, true, false))
        assertEquals(true to true, MapRouteRenderer.computeTurnArrowVisibilityAndScale(132, true, true))
        assertEquals(true to false, MapRouteRenderer.computeTurnArrowVisibilityAndScale(136, true, true))
    }

    @Test
    fun advanceTraversedIndexMonotonic_holdsOnSmallBackwardJitter() {
        assertEquals(
            8,
            NavigationEngine.advanceTraversedIndexMonotonic(
                currentIndex = 5,
                snappedIndex = 8,
                snapAligned = true,
                isOnRoute = true,
                currentAlongMeters = 100.0,
                snappedAlongMeters = 125.0
            )
        )
        assertEquals(
            5,
            NavigationEngine.advanceTraversedIndexMonotonic(
                currentIndex = 5,
                snappedIndex = 4,
                snapAligned = true,
                isOnRoute = true,
                currentAlongMeters = 100.0,
                snappedAlongMeters = 96.0
            )
        )
        assertEquals(
            2,
            NavigationEngine.advanceTraversedIndexMonotonic(
                currentIndex = 5,
                snappedIndex = 2,
                snapAligned = true,
                isOnRoute = true,
                currentAlongMeters = 100.0,
                snappedAlongMeters = 60.0
            )
        )
        assertEquals(
            5,
            NavigationEngine.advanceTraversedIndexMonotonic(
                currentIndex = 5,
                snappedIndex = 8,
                snapAligned = false,
                isOnRoute = true,
                currentAlongMeters = 100.0,
                snappedAlongMeters = 125.0
            )
        )
    }
}
