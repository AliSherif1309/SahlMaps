package com.sahl.maps.ui

import android.app.Application
import android.os.SystemClock
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.nav.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MotionPackTest {

    @Test
    fun cameraSwoop_cubicEaseOutAndShortestArcBearingInterpolation() {
        assertEquals(0.0, MapRouteRenderer.cubicEaseOut(0.0), 1e-6)
        assertEquals(0.875, MapRouteRenderer.cubicEaseOut(0.5), 1e-6)
        assertEquals(1.0, MapRouteRenderer.cubicEaseOut(1.0), 1e-6)
        assertEquals(1.0, MapRouteRenderer.cubicEaseOut(Double.NaN), 1e-6)

        val overview = MapRouteRenderer.CameraPose(
            target = GeoPoint(25.2800, 51.5300),
            bearing = 350f,
            zoom = 12.0,
            pitch = 0.0
        )
        val driving = MapRouteRenderer.CameraPose(
            target = GeoPoint(25.2900, 51.5320),
            bearing = 20f,
            zoom = 17.6,
            pitch = 52.0
        )

        val start = MapRouteRenderer.interpolateCameraSwoop(overview, driving, 0.0)
        assertEquals(12.0, start.zoom, 1e-5)
        assertEquals(0.0, start.pitch, 1e-5)
        assertEquals(350f, start.bearing, 1e-3f)

        val mid = MapRouteRenderer.interpolateCameraSwoop(overview, driving, 0.5)
        // Ease-out at t=0.5 is 0.875 -> 350 + 30*0.875 = 376.25 -> 16.25 deg (short arc through 0, never 180)
        assertEquals(16.25f, mid.bearing, 0.1f)
        assertEquals(12.0 + (17.6 - 12.0) * 0.875, mid.zoom, 1e-4)
        assertEquals(52.0 * 0.875, mid.pitch, 1e-4)

        val end = MapRouteRenderer.interpolateCameraSwoop(overview, driving, 1.0)
        assertEquals(20f, end.bearing, 1e-3f)
        assertEquals(17.6, end.zoom, 1e-5)
        assertEquals(52.0, end.pitch, 1e-5)
    }

    @Test
    fun choreographerNavLoop_cameraSwoopAnimatesEvenWhenStationaryAndCompletes() {
        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val startPt = GeoPoint(25.2850, 51.5310)
        loop.onLocationFix(
            target = startPt,
            targetBearing = 90f,
            speedKmh = 0f,
            isActiveNav = true
        )
        frames.clear()

        // Seed swoop from flat overview camera (zoom 12, tilt 0, north-up)
        loop.startCameraSwoopFrom(
            currentTarget = GeoPoint(25.2700, 51.5200),
            currentBearing = 0f,
            currentZoom = 12.0,
            currentPitch = 0.0,
            durationMs = 800L
        )
        assertTrue(loop.isSwoopActive)

        // Advance ~400ms into swoop -> camera should be smoothly mid-transition (not hard-cut to 17.6/52)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        loop.doFrame(SystemClock.elapsedRealtimeNanos())
        assertTrue("Expected swoop frame emitted while stationary", frames.isNotEmpty())
        val midFrame = frames.last()
        assertTrue("Expected intermediate zoom during swoop, got ${midFrame.cameraZoom}", midFrame.cameraZoom in 13.0..17.4)
        assertTrue("Expected intermediate pitch during swoop, got ${midFrame.cameraPitch}", midFrame.cameraPitch in 5.0..50.0)
        assertTrue(loop.isSwoopActive)

        // Advance past 800ms duration -> swoop finishes cleanly at live driving pose
        ShadowSystemClock.advanceBy(Duration.ofMillis(700))
        loop.doFrame(SystemClock.elapsedRealtimeNanos())
        val finalFrame = frames.last()
        assertFalse("Expected swoop to complete after duration", loop.isSwoopActive)
        assertTrue("Expected final nav zoom >= 17.0, got ${finalFrame.cameraZoom}", finalFrame.cameraZoom >= 17.0)
        assertTrue("Expected final nav pitch >= 50.0, got ${finalFrame.cameraPitch}", finalFrame.cameraPitch >= 50.0)

        loop.cancel()
    }

    @Test
    fun smoothPuckBearing_dampsVertexJumpAndWrapsAcrossNorth() {
        // Crossing a 30-degree curve vertex in one 33ms frame must damp smoothly instead of snapping
        val step1 = MapRouteRenderer.smoothPuckBearing(currentDeg = 0f, targetDeg = 30f, dtSec = 0.033f)
        assertTrue("Expected damped heading in (4, 15), got $step1", step1 in 4f..15f)

        // Repeated frames converge monotonically to target
        var h = step1
        repeat(20) {
            val next = MapRouteRenderer.smoothPuckBearing(h, 30f, dtSec = 0.033f)
            assertTrue("Expected monotonic convergence: $h -> $next", next >= h && next <= 30.01f)
            h = next
        }
        assertEquals(30f, h, 0.25f)

        // North wrap: 355 -> 10 takes short +15 deg arc through 0
        val wrapStep = MapRouteRenderer.smoothPuckBearing(currentDeg = 355f, targetDeg = 10f, dtSec = 0.033f)
        assertTrue("Expected short arc through 0, got $wrapStep", wrapStep > 355f || wrapStep < 10f)
    }

    @Test
    fun pointAtDistanceAlongRoute_andArcLengthGlideFollowCornerWithoutChordCutting() {
        // L-shaped route: 60m North then 60m East
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoMath.projectPoint(p0, 0.0, 60.0)
        val p2 = GeoMath.projectPoint(p1, 90.0, 60.0)
        val route = listOf(p0, p1, p2)
        val geom = GeoMath.precomputeRoute(route)

        val at30 = GeoMath.pointAtDistanceAlongRoute(geom, 30.0)
        assertNotNull(at30)
        assertEquals(0, at30!!.second)
        assertEquals(p0.lon, at30.first.lon, 1e-5)

        val at90 = GeoMath.pointAtDistanceAlongRoute(geom, 90.0)
        assertNotNull(at90)
        assertEquals(1, at90!!.second)
        assertEquals(p1.lat, at90.first.lat, 1e-5)
        assertTrue("Expected point east of corner", at90.first.lon > p1.lon)

        // Verify ChoreographerNavLoop glides continuously along the Chaikin-smoothed L-corner
        // polyline across 60Hz VSync frames without cutting a diagonal chord across the block.
        val emitted = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { emitted.add(it) }

        val fix1 = GeoMath.projectPoint(p0, 0.0, 30.0)   // 30m before corner
        val fix2 = GeoMath.projectPoint(p1, 90.0, 30.0)  // 30m after corner
        loop.onLocationFix(fix1, targetBearing = 0f, speedKmh = 36f, routePoints = route, hintSegmentIndex = 0, isActiveNav = true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        loop.onLocationFix(fix2, targetBearing = 90f, speedKmh = 36f, routePoints = route, hintSegmentIndex = 0, isActiveNav = true)
        emitted.clear()

        // Step 16.67ms VSync frames over ~350ms through the corner; every emitted point must
        // stay on the smoothed route spline (<= MAX_SMOOTH_DEVIATION_M from raw L-corner, never diagonal chord ~21m).
        var minDistToCorner = Double.MAX_VALUE
        repeat(22) {
            ShadowSystemClock.advanceBy(Duration.ofNanos(16_666_667L))
            loop.doFrame(SystemClock.elapsedRealtimeNanos())
        }
        assertTrue("Expected continuous 60Hz frames emitted", emitted.size >= 20)
        for (frame in emitted) {
            val dCorner = GeoMath.distanceMeters(frame.puckPoint, p1)
            if (dCorner < minDistToCorner) minDistToCorner = dCorner
            val offRouteDist = GeoMath.distanceToPolylineMeters(frame.puckPoint, route)
            assertTrue(
                "Expected zero chord-cutting off-route (<= 1.6m smooth radius), was ${offRouteDist}m",
                offRouteDist <= MapRouteRenderer.MAX_SMOOTH_DEVIATION_M + 0.1
            )
        }
        assertTrue("Expected arc-glide path to pass right by corner p1 (<= 2.0m), was ${minDistToCorner}m", minDistToCorner <= 2.0)

        loop.cancel()
    }

    @Test
    fun blendCurveCameraBearing_blendsGentlyAndHoldsWithin80mOfManeuver() {
        // Far from maneuver: 20 deg ahead curve blended at 0.30 -> +6 deg gentle anticipation
        val blended = MapRouteRenderer.blendCurveCameraBearing(
            puckBearing = 100f,
            predictiveBearing = 120f,
            distanceToNextStepMeters = 300
        )
        assertEquals(106f, blended, 0.1f)

        // Sharp 90 deg ahead bend is clamped to max 25 * 0.30 = 7.5 deg anticipation
        val clamped = MapRouteRenderer.blendCurveCameraBearing(
            puckBearing = 0f,
            predictiveBearing = 90f,
            distanceToNextStepMeters = 300
        )
        assertEquals(7.5f, clamped, 0.1f)

        // Within 80m of maneuver -> holds puckBearing strictly
        val held = MapRouteRenderer.blendCurveCameraBearing(
            puckBearing = 0f,
            predictiveBearing = 90f,
            distanceToNextStepMeters = 50
        )
        assertEquals(0f, held, 0.01f)

        // North wrap: 355 -> 15 (+20 deg) blended by 0.30 -> +6 deg -> 1 deg
        val wrapped = MapRouteRenderer.blendCurveCameraBearing(
            puckBearing = 355f,
            predictiveBearing = 15f,
            distanceToNextStepMeters = 250
        )
        assertTrue("Expected wrapped ~1 deg, got $wrapped", abs(GeoMath.shortestAngleDelta(1f, wrapped)) < 0.2f)
    }

    @Test
    fun adaptiveFrameThrottle_boostsDuringSwoopAndTurnsAndDropsToCruiseWhenStraight() {
        // Straight cruise -> stays at battery-saving 30 FPS (Phone) / 24 FPS (Car)
        assertEquals(
            NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.05f,
                dtSec = 0.033f
            )
        )
        assertEquals(
            NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.05f,
                dtSec = 0.041f
            )
        )

        // Active swoop -> boosts to 60 FPS (16ms) Phone and 30 FPS (33ms) Car
        assertEquals(
            NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
                isSwooping = true,
                bearingDeltaDeg = 0f,
                dtSec = 0.033f
            )
        )
        assertEquals(
            NavFrameThrottlePolicy.CAR_ACTIVE_MOTION_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
                isSwooping = true,
                bearingDeltaDeg = 0f,
                dtSec = 0.041f
            )
        )

        // Active turn (bearing rate >= 4 deg/s, e.g. 0.5 deg in 0.033s = 15 deg/s) -> boosts smoothly
        assertEquals(
            NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.5f,
                dtSec = 0.033f
            )
        )
        assertEquals(
            NavFrameThrottlePolicy.CAR_ACTIVE_MOTION_INTERVAL_MS,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.5f,
                dtSec = 0.041f
            )
        )
    }
}
