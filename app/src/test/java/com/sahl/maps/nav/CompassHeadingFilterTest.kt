package com.sahl.maps.nav

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompassHeadingFilterTest {

    @Test
    fun wrapAroundClockwiseAcrossZeroTakesShortestPath() {
        val filter = CircularHeadingFilter(alpha = 0.25f, deadbandDeg = 0.5f)
        assertEquals(355f, filter.update(355f), 0.01f)
        // Target 5 deg is +10 deg clockwise from 355, so 25% step -> 357.5 deg (NOT ~267 deg)
        val next = filter.update(5f)
        assertEquals(357.5f, next, 0.01f)
    }

    @Test
    fun wrapAroundCounterClockwiseAcrossZeroTakesShortestPath() {
        val filter = CircularHeadingFilter(alpha = 0.5f, deadbandDeg = 0.5f)
        assertEquals(5f, filter.update(5f), 0.01f)
        // Target 355 deg is -10 deg counter-clockwise from 5, so 50% step -> 0.0 deg
        val next = filter.update(355f)
        assertEquals(0f, next, 0.01f)
    }

    @Test
    fun deadbandSuppressesMicroJitter() {
        val filter = CircularHeadingFilter(alpha = 0.2f, deadbandDeg = 1.0f)
        filter.update(120f)
        assertEquals(120f, filter.update(120.6f), 0.001f)
        assertEquals(120f, filter.update(119.3f), 0.001f)
    }

    @Test
    fun convergesOnRepeatedIdenticalReadings() {
        val filter = CircularHeadingFilter(alpha = 0.3f, deadbandDeg = 0.5f)
        filter.update(0f)
        var out = 0f
        repeat(25) {
            out = filter.update(90f)
        }
        assertTrue("Expected convergence near 90, got $out", kotlin.math.abs(out - 90f) < 1.0f)
    }

    @Test
    fun normalizesNegativeAndOverflowAngles() {
        assertEquals(350f, CircularHeadingFilter.normalizeDegrees(-10f), 0.01f)
        assertEquals(15f, CircularHeadingFilter.normalizeDegrees(375f), 0.01f)
        assertEquals(0f, CircularHeadingFilter.normalizeDegrees(Float.NaN), 0.01f)
    }

    @Test
    fun adjustForDisplayRotationOffsetsCorrectly() {
        assertEquals(10f, adjustForDisplayRotation(10f, Surface.ROTATION_0), 0.01f)
        assertEquals(100f, adjustForDisplayRotation(10f, Surface.ROTATION_90), 0.01f)
        assertEquals(190f, adjustForDisplayRotation(10f, Surface.ROTATION_180), 0.01f)
        assertEquals(280f, adjustForDisplayRotation(10f, Surface.ROTATION_270), 0.01f)
        assertEquals(10f, adjustForDisplayRotation(280f, Surface.ROTATION_90), 0.01f)
    }

    @Test
    fun bearingSourceSelectorHysteresisHandsOffCleanly() {
        val selector = BearingSourceSelector()
        assertTrue(selector.shouldUseCompass(speedKmh = 0, isSimulating = false))
        assertTrue(selector.shouldUseCompass(speedKmh = 2, isSimulating = false))
        // Hysteresis band [3..4]: retains compass until driving threshold (5 km/h)
        assertTrue(selector.shouldUseCompass(speedKmh = 4, isSimulating = false))
        // Driving >= 5 km/h hands off to GPS
        assertFalse(selector.shouldUseCompass(speedKmh = 5, isSimulating = false))
        assertFalse(selector.shouldUseCompass(speedKmh = 60, isSimulating = false))
        // Slowing back to 4 km/h stays on GPS until < 3 km/h
        assertFalse(selector.shouldUseCompass(speedKmh = 4, isSimulating = false))
        // Stationary < 3 km/h re-engages compass
        assertTrue(selector.shouldUseCompass(speedKmh = 1, isSimulating = false))
        // Simulation always uses route/GPS bearing
        assertFalse(selector.shouldUseCompass(speedKmh = 0, isSimulating = true))
    }
}
