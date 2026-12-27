package com.sahl.maps.ui

import android.app.Application
import android.os.SystemClock
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.NavigationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SmoothTurnV271Test {

    @Test
    fun splineArcGlide_continuesSmoothlyThroughPreTurnZoneInsteadOfStallingAtZero() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 200.0)
        val p2 = GeoMath.projectPoint(p1, 90.0, 200.0)
        val route = listOf(p0, p1, p2)

        for (maneuver in listOf(ManeuverKind.TURN_LEFT, ManeuverKind.TURN_RIGHT)) {
            val frames = ArrayList<ChoreographerNavLoop.FrameState>()
            val loop = ChoreographerNavLoop(
                minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
            ) { frames.add(it) }

            // 10m before the 90° corner at ~36 km/h (10 m/s)
            val fixNearTurn = GeoMath.projectPoint(p0, 0.0, 190.0)
            loop.onLocationFix(
                target = fixNearTurn,
                targetBearing = 0f,
                speedKmh = 36f,
                speedMps = 10f,
                routePoints = route,
                hintSegmentIndex = 0,
                isActiveNav = true,
                distanceToNextStepMeters = 10,
                upcomingManeuver = maneuver
            )
            frames.clear()

            repeat(40) {
                ShadowSystemClock.advanceBy(Duration.ofNanos(16_666_667L))
                loop.doFrame(SystemClock.elapsedRealtimeNanos())
            }

            assertTrue("Expected frames emitted for $maneuver", frames.size >= 30)
            val startAlong = frames.first().alongRouteMeters
            val endAlong = frames.last().alongRouteMeters
            assertTrue(
                "Expected smooth forward spline glide past 10m pre-turn zone for $maneuver (start=$startAlong, end=$endAlong)",
                endAlong - startAlong > 4.0
            )
            loop.cancel()
        }

        // Direct helper check: on-route spline glide bypasses 0m stall inside <= 15m for normal turns
        val lead = ChoreographerNavLoop.computeSplineAllowedLeadMeters(
            isActiveNav = true,
            hasArcGlide = true,
            upcomingManeuver = ManeuverKind.TURN_RIGHT,
            distanceToNextStepMeters = 10,
            effectiveVelMps = 10.0,
            elapsedSinceFixSec = 0.5
        )
        assertEquals(5.0, lead, 1e-6)
    }

    @Test
    fun roundaboutAndUTurnTightCeilingsRemainIntact() {
        assertEquals(
            4.0,
            ChoreographerNavLoop.computeTurnOvershootCeilingMeters(true, ManeuverKind.ROUNDABOUT, 30),
            1e-6
        )
        assertEquals(
            4.0,
            ChoreographerNavLoop.computeTurnOvershootCeilingMeters(true, ManeuverKind.UTURN, 30),
            1e-6
        )
        assertEquals(
            4.0,
            ChoreographerNavLoop.computeSplineAllowedLeadMeters(
                isActiveNav = true,
                hasArcGlide = true,
                upcomingManeuver = ManeuverKind.ROUNDABOUT,
                distanceToNextStepMeters = 30,
                effectiveVelMps = 15.0,
                elapsedSinceFixSec = 1.0
            ),
            1e-6
        )
        assertEquals(
            4.0,
            ChoreographerNavLoop.computeSplineAllowedLeadMeters(
                isActiveNav = true,
                hasArcGlide = true,
                upcomingManeuver = ManeuverKind.UTURN,
                distanceToNextStepMeters = 30,
                effectiveVelMps = 15.0,
                elapsedSinceFixSec = 1.0
            ),
            1e-6
        )
    }

    @Test
    fun simulationCornerSpeed_slowsSmoothlyBeforeTurnAndCruisesOnStraights() {
        val straightSpeed = NavigationEngine.computeSimulatedSpeedKmh(70, 20, ManeuverKind.STRAIGHT)
        assertEquals(70f, straightSpeed, 1e-4f)

        val farSpeed = NavigationEngine.computeSimulatedSpeedKmh(70, 120, ManeuverKind.TURN_RIGHT)
        assertEquals(70f, farSpeed, 1e-4f)

        val midSpeed = NavigationEngine.computeSimulatedSpeedKmh(70, 38, ManeuverKind.TURN_RIGHT)
        assertTrue("Expected intermediate corner deceleration at 38m, got $midSpeed", midSpeed in 35f..65f)

        val nearSpeed = NavigationEngine.computeSimulatedSpeedKmh(70, 10, ManeuverKind.TURN_LEFT)
        assertEquals(NavigationEngine.SIM_TURN_CORNER_SPEED_KMH, nearSpeed, 1e-4f)
    }
}
