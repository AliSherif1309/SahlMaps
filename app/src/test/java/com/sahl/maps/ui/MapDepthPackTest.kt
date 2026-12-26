package com.sahl.maps.ui

import android.app.Application
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MapDepthPackTest {

    @Test
    fun horizonHaze_isZeroAtFlatAndBelow20_andRampsSmoothlyTo58() {
        assertEquals(0f, HorizonHazePolicy.alphaForTilt(0.0), 0.0001f)
        assertEquals(0f, HorizonHazePolicy.alphaForTilt(-5.0), 0.0001f)
        assertEquals(0f, HorizonHazePolicy.alphaForTilt(15.0), 0.0001f)
        assertEquals(0f, HorizonHazePolicy.alphaForTilt(20.0), 0.0001f)
        assertEquals(0f, HorizonHazePolicy.alphaForTilt(Double.NaN), 0.0001f)

        val a28 = HorizonHazePolicy.alphaForTilt(28.0)
        val a39 = HorizonHazePolicy.alphaForTilt(39.0)
        val a50 = HorizonHazePolicy.alphaForTilt(50.0)
        val a58 = HorizonHazePolicy.alphaForTilt(58.0)
        val a65 = HorizonHazePolicy.alphaForTilt(65.0)

        assertTrue("Expected continuous monotonic ramp", a28 > 0f && a28 < a39 && a39 < a50 && a50 < a58)
        assertEquals(0.5f, a39, 0.02f)
        assertEquals(1f, a58, 0.0001f)
        assertEquals(1f, a65, 0.0001f)
    }

    @Test
    fun horizonHaze_matchesExactSkyRgbAndAppliesViewVisibility() {
        val darkStops = HorizonHazePolicy.gradientColors(isDark = true)
        val dayStops = HorizonHazePolicy.gradientColors(isDark = false)
        assertTrue(darkStops.size >= 3)
        assertTrue(dayStops.size >= 3)
        for (c in darkStops) {
            assertEquals("Dark haze RGB must match #121D1A", 0x121D1A, c and 0x00FFFFFF)
        }
        for (c in dayStops) {
            assertEquals("Day haze RGB must match #D6C4A0", 0xD6C4A0, c and 0x00FFFFFF)
        }
        assertEquals(0, (darkStops.last() ushr 24) and 0xFF)
        assertEquals(0, (dayStops.last() ushr 24) and 0xFF)

        val ctx = RuntimeEnvironment.getApplication()
        val view = View(ctx)
        HorizonHazePolicy.applyTilt(view, 0.0)
        assertEquals(0f, view.alpha, 0.0001f)
        assertEquals(View.INVISIBLE, view.visibility)

        HorizonHazePolicy.applyTilt(view, 45.0)
        assertEquals(View.VISIBLE, view.visibility)
        assertTrue(view.alpha in 0.6f..0.9f)

        HorizonHazePolicy.applyTilt(view, 12.0)
        assertEquals(0f, view.alpha, 0.0001f)
        assertEquals(View.INVISIBLE, view.visibility)

        val carH = HorizonHazePolicy.computeCarHazeHeightPx(surfaceHeightPx = 720, density = 1.5f)
        assertTrue("Car haze height should be proportional (~172px clamped), got $carH", carH in 108..240)
    }

    @Test
    fun nightRouteTrafficColors_distinguishSlowFromModerate() {
        val (nightMod, nightSlow, nightHeavy) = MapRouteRenderer.routeTrafficColors(isDark = true)
        assertEquals("#FFB300", nightMod)
        assertEquals("#FF9100", nightSlow)
        assertEquals("#FF3B30", nightHeavy)
        assertNotEquals("Night SLOW must be distinct from MOD", nightMod, nightSlow)

        val (dayMod, daySlow, dayHeavy) = MapRouteRenderer.routeTrafficColors(isDark = false)
        assertEquals("#FFA726", dayMod)
        assertEquals("#FF8F00", daySlow)
        assertEquals("#E53935", dayHeavy)
        assertNotEquals("Day SLOW must be distinct from MOD", dayMod, daySlow)

        assertEquals("#071A15", MapRouteRenderer.NIGHT_ROUTE_CASING_COLOR)
        assertEquals("#071A15", MapRouteRenderer.DAY_ROUTE_CASING_COLOR)
    }

    @Test
    fun turnArrowVisuals_fadesInSmoothlyAndScalesContinuouslyWithDistance() {
        // Hidden outside 600m when not visible, kept alive until 620m hysteresis when already visible
        assertFalse(MapRouteRenderer.computeTurnArrowVisuals(610, currentlyVisible = false).visible)
        assertTrue(MapRouteRenderer.computeTurnArrowVisuals(600, currentlyVisible = false).visible)
        assertTrue(MapRouteRenderer.computeTurnArrowVisuals(615, currentlyVisible = true).visible)
        assertFalse(MapRouteRenderer.computeTurnArrowVisuals(621, currentlyVisible = true).visible)

        val v600 = MapRouteRenderer.computeTurnArrowVisuals(600, currentlyVisible = false)
        val v540 = MapRouteRenderer.computeTurnArrowVisuals(540, currentlyVisible = true)
        val v480 = MapRouteRenderer.computeTurnArrowVisuals(480, currentlyVisible = true)
        val v265 = MapRouteRenderer.computeTurnArrowVisuals(265, currentlyVisible = true)
        val v80 = MapRouteRenderer.computeTurnArrowVisuals(80, currentlyVisible = true)

        // Smooth fade-in from 600m -> 480m
        assertTrue("Expected gradual opacity fade-in", v600.opacity < v540.opacity && v540.opacity < v480.opacity)
        assertEquals(1f, v480.opacity, 0.001f)
        assertEquals(1f, v80.opacity, 0.001f)

        // Smooth continuous scale transition from 0.50 (450m+) -> 0.64 (<= 80m)
        assertEquals(0.50, v600.headScale, 0.001)
        assertTrue("Expected smooth intermediate scale at 265m", v265.headScale > 0.55 && v265.headScale < 0.59)
        assertEquals(0.64, v80.headScale, 0.001)
    }
}
