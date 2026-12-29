package com.sahl.maps.nav

import android.app.Application
import android.widget.TextView
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import com.sahl.maps.ui.setTextIfChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SilkyMotionAntiHangAndRoundaboutTest {

    @Test
    fun structuralRouteTrim_neverDefersTo256TexelGradientAndMatchesTightTailGate() {
        assertEquals(MapRouteRenderer.ACTIVE_TRIM_MIN_MOVE_M, MapRouteRenderer.STRUCTURAL_TRIM_MIN_MOVE_M, 1e-6)
        assertEquals(MapRouteRenderer.ACTIVE_TRIM_MIN_INTERVAL_MS, MapRouteRenderer.STRUCTURAL_TRIM_MIN_INTERVAL_MS)

        // First trim always runs structurally.
        assertTrue(
            MapRouteRenderer.shouldRunStructuralRouteTrim(
                movedSinceStructuralM = 0.0,
                elapsedSinceStructuralMs = 0L,
                isInitialTrim = true
            )
        )

        // Tiny sub-meter jitter or invalid values are skipped.
        assertFalse(MapRouteRenderer.shouldRunStructuralRouteTrim(0.0, 0L))
        assertFalse(MapRouteRenderer.shouldRunStructuralRouteTrim(0.99, 500L))
        assertFalse(MapRouteRenderer.shouldRunStructuralRouteTrim(1.5, 59L))
        assertFalse(MapRouteRenderer.shouldRunStructuralRouteTrim(Double.NaN, 1_000L))
        assertFalse(MapRouteRenderer.shouldRunStructuralRouteTrim(-5.0, 1_000L))

        // At >= 1.0m after 60ms OR >= 2.5m immediately, structural slicing fires directly
        // so MapLibre's 256-texel line-gradient never creates a growing-then-snapping route tail
        // on 3.5–20 km routes and chevrons/traffic bands trim cleanly with the car.
        assertTrue(MapRouteRenderer.shouldRunStructuralRouteTrim(1.0, 60L))
        assertTrue(MapRouteRenderer.shouldRunStructuralRouteTrim(2.5, 0L))
        assertTrue(MapRouteRenderer.shouldRunStructuralRouteTrim(12.5, 500L))
    }

    @Test
    fun roundaboutCameraStabilization_damps35DegInnerCircleSwingButPreserves90DegTurn() {
        // Straight-through small roundabout (~12m radius, 24m diameter):
        // Approach heading North (0°) -> deflects around right arc (+35° tangent) -> exits North (0°).
        val center = GeoPoint(25.2850, 51.5300)
        val radiusM = 12.0
        val rbPts = ArrayList<GeoPoint>()
        // Entry leg (South -> roundabout edge, 40m)
        rbPts.add(GeoMath.projectPoint(center, 180.0, 52.0))
        rbPts.add(GeoMath.projectPoint(center, 180.0, radiusM))
        // Right half-circle arc heading North (180° -> 135° -> 90° -> 45° -> 0°)
        val midArcIdx = rbPts.size + 1
        for (deg in listOf(135.0, 90.0, 45.0, 0.0)) {
            rbPts.add(GeoMath.projectPoint(center, deg, radiusM))
        }
        // Exit leg continuing straight North (0°)
        rbPts.add(GeoMath.projectPoint(center, 0.0, 65.0))

        val midPos = rbPts[midArcIdx]
        val swungPuckBearing = 35f // ~35° sideways inner-circle deflection
        val stabilized = ChoreographerNavLoop.computeStabilizedCameraBearing(
            currentPos = midPos,
            puckBearing = swungPuckBearing,
            routePoints = rbPts,
            hintSegmentIndex = midArcIdx
        )
        val deltaFromNorth = abs(GeoMath.shortestAngleDelta(stabilized, 0f))
        assertTrue(
            "Expected ~35° roundabout camera swing damped strongly toward 0° exit chord (got $stabilized°, delta=$deltaFromNorth°)",
            deltaFromNorth <= 15f
        )

        // Genuine 90° right turn: North approach -> East exit (55m+ ahead).
        val t0 = GeoPoint(25.2800, 51.5300)
        val corner = GeoMath.projectPoint(t0, 0.0, 40.0)
        val tEnd = GeoMath.projectPoint(corner, 90.0, 80.0)
        val turnPts = listOf(t0, corner, tEnd)
        val midTurnBearing = 45f
        val turnResult = ChoreographerNavLoop.computeStabilizedCameraBearing(
            currentPos = corner,
            puckBearing = midTurnBearing,
            routePoints = turnPts,
            hintSegmentIndex = 0
        )
        assertEquals(
            "Genuine 90° turn must NOT be damped toward approach chord",
            midTurnBearing,
            turnResult,
            0.5f
        )
    }

    @Test
    fun roundaboutArcGlide_doesNotStallAt6mAndUTurnStaysClamped() {
        // When snapped onto a smoothed roundabout spline (hasArcGlide = true), lead stays >= 4.0m
        // even right at distanceToNextStepMeters = 6 (previously clamped to 0.0m -> visible hang).
        val rbLeadAt6m = ChoreographerNavLoop.computeSplineAllowedLeadMeters(
            isActiveNav = true,
            hasArcGlide = true,
            upcomingManeuver = ManeuverKind.ROUNDABOUT,
            distanceToNextStepMeters = 6,
            effectiveVelMps = 8.0,
            elapsedSinceFixSec = 0.8
        )
        assertEquals(4.0, rbLeadAt6m, 1e-6)

        val rbLeadAt2m = ChoreographerNavLoop.computeSplineAllowedLeadMeters(
            isActiveNav = true,
            hasArcGlide = true,
            upcomingManeuver = ManeuverKind.ROUNDABOUT,
            distanceToNextStepMeters = 2,
            effectiveVelMps = 8.0,
            elapsedSinceFixSec = 0.8
        )
        assertEquals(4.0, rbLeadAt2m, 1e-6)

        // U-turn safety clamping stays tight at 0.0m when <= 6m away.
        val uTurnLeadAt6m = ChoreographerNavLoop.computeSplineAllowedLeadMeters(
            isActiveNav = true,
            hasArcGlide = true,
            upcomingManeuver = ManeuverKind.UTURN,
            distanceToNextStepMeters = 6,
            effectiveVelMps = 8.0,
            elapsedSinceFixSec = 0.8
        )
        assertEquals(0.0, uTurnLeadAt6m, 1e-6)
    }

    @Test
    fun stationaryHysteresis_preventsStopAndGoTogglingAround4To6Kmh() {
        // Hysteresis band: enter sleep < 0.9 m/s (~3.2 km/h), exit sleep >= 1.5 m/s (~5.4 km/h).
        assertTrue(NavFrameThrottlePolicy.isStationaryWithHysteresis(0.5f, wasStationary = false))
        assertFalse(NavFrameThrottlePolicy.isStationaryWithHysteresis(1.2f, wasStationary = false)) // stays moving
        assertTrue(NavFrameThrottlePolicy.isStationaryWithHysteresis(1.2f, wasStationary = true))   // stays sleeping
        assertFalse(NavFrameThrottlePolicy.isStationaryWithHysteresis(1.5f, wasStationary = true))  // wakes up
        assertTrue(NavFrameThrottlePolicy.isStationaryWithHysteresis(Float.NaN, wasStationary = false))
    }

    @Test
    fun overshootEaseFactor_softensBrakePulseFloorTo072() {
        assertEquals(1.0, ChoreographerNavLoop.computeOvershootEaseFactor(0.0), 1e-6)
        assertEquals(1.0, ChoreographerNavLoop.computeOvershootEaseFactor(2.0), 1e-6)

        val at3m = ChoreographerNavLoop.computeOvershootEaseFactor(-3.0)
        assertTrue("Expected smooth ease >= 0.85 at -3m error, got $at3m", at3m >= 0.85)

        val at6m = ChoreographerNavLoop.computeOvershootEaseFactor(-6.0)
        assertTrue("Expected softened ease >= 0.72 at -6m error, got $at6m", at6m >= 0.72)

        val at10m = ChoreographerNavLoop.computeOvershootEaseFactor(-10.0)
        assertEquals(0.72, at10m, 1e-6)
    }

    @Test
    fun textViewSetTextIfChanged_skipsRedundantSetTextCalls() {
        val ctx = RuntimeEnvironment.getApplication()
        var setTextCalls = 0
        val tv = object : TextView(ctx) {
            override fun setText(text: CharSequence?, type: BufferType?) {
                setTextCalls++
                super.setText(text, type)
            }
        }
        // Reset counter after TextView constructor call.
        setTextCalls = 0

        tv.setTextIfChanged("12 min")
        assertEquals(1, setTextCalls)
        assertEquals("12 min", tv.text.toString())

        // Identical text must NOT invoke setText again.
        tv.setTextIfChanged("12 min")
        assertEquals(1, setTextCalls)

        // Different text updates once.
        tv.setTextIfChanged("11 min")
        assertEquals(2, setTextCalls)
        assertEquals("11 min", tv.text.toString())

        // Null normalizes to empty string and only writes when changing.
        tv.setTextIfChanged(null)
        assertEquals(3, setTextCalls)
        tv.setTextIfChanged(null)
        assertEquals(3, setTextCalls)
    }
}
