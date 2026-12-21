package com.sahl.maps.ui

import com.sahl.maps.nav.NavigationEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class PuckBearingAlignmentTest {

    @Test
    fun resolveNavigationPuckBearing_usesSnappedSegmentWhenActiveNav() {
        val result = MapRouteRenderer.resolveNavigationPuckBearing(
            rawBearing = 142f,
            snappedSegmentBearing = 150f,
            isActiveNav = true
        )
        assertEquals(150f, result, 0.001f)
    }

    @Test
    fun resolveNavigationPuckBearing_normalizesWrappedSnappedBearing() {
        assertEquals(
            350f,
            MapRouteRenderer.resolveNavigationPuckBearing(355f, -10f, isActiveNav = true),
            0.001f
        )
        assertEquals(
            15f,
            MapRouteRenderer.resolveNavigationPuckBearing(10f, 375f, isActiveNav = true),
            0.001f
        )
    }

    @Test
    fun resolveNavigationPuckBearing_fallsBackToRawWhenOffRouteOrExplore() {
        assertEquals(
            142f,
            MapRouteRenderer.resolveNavigationPuckBearing(142f, null, isActiveNav = true),
            0.001f
        )
        assertEquals(
            142f,
            MapRouteRenderer.resolveNavigationPuckBearing(142f, 150f, isActiveNav = false),
            0.001f
        )
        assertEquals(
            0f,
            MapRouteRenderer.resolveNavigationPuckBearing(Float.NaN, Float.NaN, isActiveNav = true),
            0.001f
        )
    }

    @Test
    fun resolveEffectiveBearing_prefersSnappedSegmentWhenAlignedEvenWithValidGpsBearing() {
        val effective = NavigationEngine.resolveEffectiveBearing(
            safeBearing = 84f,
            currentBearing = 80f,
            hasValidBearing = true,
            speedKmh = 60,
            snapAligned = true,
            segBearing = 90f
        )
        assertEquals(90f, effective, 0.001f)
    }

    @Test
    fun resolveEffectiveBearing_fallsBackToGpsWhenNotSnapAligned() {
        val effective = NavigationEngine.resolveEffectiveBearing(
            safeBearing = 84f,
            currentBearing = 80f,
            hasValidBearing = true,
            speedKmh = 60,
            snapAligned = false,
            segBearing = 90f
        )
        assertEquals(84f, effective, 0.001f)
    }

    @Test
    fun resolveEffectiveBearing_normalizesWrappedSegmentBearing() {
        val effective = NavigationEngine.resolveEffectiveBearing(
            safeBearing = 355f,
            currentBearing = 0f,
            hasValidBearing = true,
            speedKmh = 50,
            snapAligned = true,
            segBearing = -5f
        )
        assertEquals(355f, effective, 0.001f)
    }
}
