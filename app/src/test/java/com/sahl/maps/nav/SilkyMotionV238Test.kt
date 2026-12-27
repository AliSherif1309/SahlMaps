package com.sahl.maps.nav

import android.app.Application
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class SilkyMotionV238Test {

    // ── 1. Continuous Velocity Progression Between 1 Hz GPS Ticks (Zero 800ms Freeze) ────────

    @Test
    fun choreographerNavLoop_glidesContinuouslyAcrossEntire1000msGpsIntervalWithZeroFreeze() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 1_000.0)
        val route = listOf(p0, p1)

        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        // Seed initial 1 Hz fix at 100m, cruising at 72 km/h (20.0 m/s)
        val fix1 = GeoMath.projectPoint(p0, 0.0, 100.0)
        loop.onLocationFix(
            target = fix1,
            targetBearing = 0f,
            speedKmh = 72f,
            speedMps = 20f,
            routePoints = route,
            hintSegmentIndex = 0,
            isActiveNav = true,
            distanceToNextStepMeters = 600,
            upcomingManeuver = ManeuverKind.STRAIGHT
        )
        frames.clear()

        // Drive 60 VSync frames at 16.67ms (1 full second before the next 1 Hz GPS fix arrives)
        val stepNs = 16_666_667L
        repeat(60) {
            ShadowSystemClock.advanceBy(Duration.ofNanos(stepNs))
            loop.doFrame(SystemClock.elapsedRealtimeNanos())
        }

        // Every single VSync frame should dispatch (60 FPS on Phone) with continuous forward motion
        assertEquals("Expected all 60 VSync frames dispatched at 60 FPS", 60, frames.size)
        val at200ms = frames[11].alongRouteMeters
        val at500ms = frames[29].alongRouteMeters
        val at950ms = frames[56].alongRouteMeters

        assertTrue("Expected ~104m at 200ms, got $at200ms", at200ms in 103.0..105.5)
        assertTrue("Expected ~110m at 500ms (must NOT freeze after 200ms!), got $at500ms", at500ms in 108.5..112.0)
        assertTrue("Expected ~119m at 950ms, got $at950ms", at950ms in 117.0..121.0)

        // Verify strictly monotonic forward motion on every frame across 200..1000ms (zero stall!)
        for (i in 1 until frames.size) {
            val deltaM = frames[i].alongRouteMeters - frames[i - 1].alongRouteMeters
            assertTrue("Frame $i stalled or jumped (delta=${deltaM}m)", deltaM in 0.20..0.50)
        }

        loop.cancel()
    }

    @Test
    fun choreographerNavLoop_turnOvershootGuardStopsPrediction15mBeforeSharpTurn() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 200.0)
        val p2 = GeoMath.projectPoint(p1, 90.0, 200.0)
        val route = listOf(p0, p1, p2)

        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        // Vehicle 20m before a sharp right turn at 54 km/h (15 m/s) -> max allowed lead is 20 - 15 = 5m
        val fixNearTurn = GeoMath.projectPoint(p0, 0.0, 180.0)
        loop.onLocationFix(
            target = fixNearTurn,
            targetBearing = 0f,
            speedKmh = 54f,
            speedMps = 15f,
            routePoints = route,
            hintSegmentIndex = 0,
            isActiveNav = true,
            distanceToNextStepMeters = 20,
            upcomingManeuver = ManeuverKind.TURN_RIGHT
        )
        frames.clear()

        repeat(45) {
            ShadowSystemClock.advanceBy(Duration.ofNanos(16_666_667L))
            loop.doFrame(SystemClock.elapsedRealtimeNanos())
        }

        val maxAlong = frames.maxOf { it.alongRouteMeters }
        assertTrue(
            "Turn-overshoot guard must stop at <= 185.5m (15m before 200m corner), got $maxAlong",
            maxAlong <= 185.5
        )
        assertEquals(
            0.0,
            ChoreographerNavLoop.computeTurnOvershootCeilingMeters(true, ManeuverKind.TURN_RIGHT, 12),
            1e-6
        )
        assertEquals(
            Double.POSITIVE_INFINITY,
            ChoreographerNavLoop.computeTurnOvershootCeilingMeters(true, ManeuverKind.STRAIGHT, 12),
            1e-6
        )
        loop.cancel()
    }

    @Test
    fun choreographerNavLoop_goesTrulyIdleZeroFpsWhenStationaryAndSettled() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoMath.projectPoint(p0, 0.0, 500.0)
        val route = listOf(p0, p1)

        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        // Parked at 0 km/h
        loop.onLocationFix(
            target = p0,
            targetBearing = 0f,
            speedKmh = 0f,
            speedMps = 0f,
            routePoints = route,
            hintSegmentIndex = 0,
            isActiveNav = true
        )
        assertFalse("Stationary settled loop must stay at 0 FPS", loop.isLoopRunning)
        val countAfterSeed = frames.size

        // Further ticks while stopped must not dispatch redundant frames
        ShadowSystemClock.advanceBy(Duration.ofMillis(50))
        loop.doFrame(SystemClock.elapsedRealtimeNanos())
        assertEquals(countAfterSeed, frames.size)
        assertFalse(loop.isLoopRunning)
        loop.cancel()
    }

    // ── 2. VSync-Aligned Frame Pacing (Zero 3:2 Pull-Down Slip) ──────────────────────────────

    @Test
    fun vsyncFramePacing_accepts60HzAnd30HzNanosCadenceWithoutSlipping() {
        // Phone 60 FPS: 16.67ms VSync (or slightly early 15.2ms VSync) always dispatches; 8.33ms 120Hz half-step skips
        assertFalse(NavFrameThrottlePolicy.shouldDispatchFrameNanos(8_333_333L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(15_200_000L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(16_666_667L, NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS))

        // Android Auto 30 FPS cruise: 16.67ms skips, 32.5ms & 33.33ms dispatch cleanly (never slips to 50ms)
        assertFalse(NavFrameThrottlePolicy.shouldDispatchFrameNanos(16_666_667L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(32_500_000L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
        assertTrue(NavFrameThrottlePolicy.shouldDispatchFrameNanos(33_333_333L, NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS))
    }

    // ── 3. Single Active GPS Provider + 4s Stall Fallback & Recovery ─────────────────────────

    @Test
    fun singleProviderSelector_prefersFusedFailsOverToGpsAfterStallAndRecoversCleanly() {
        // API 31+ healthy -> strictly FUSED_PROVIDER (never both simultaneously)
        val primary = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.S,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = false
        )
        assertEquals(LocationManager.FUSED_PROVIDER, primary)

        // After 4s watchdog stall -> toggles to GPS_PROVIDER fallback
        val afterStall = NavigationService.nextFallbackStateAfterStall(
            currentlyUsingFallback = false,
            fusedEnabled = true,
            gpsEnabled = true
        )
        assertTrue(afterStall)
        val fallback = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.S,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = afterStall
        )
        assertEquals(LocationManager.GPS_PROVIDER, fallback)

        // Pre-API 31 -> strictly GPS_PROVIDER
        val legacy = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.R,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = false
        )
        assertEquals(LocationManager.GPS_PROVIDER, legacy)

        // Recovery back to FUSED_PROVIDER once healthy on fallback for PRIMARY_RECOVERY_PROBE_MS
        assertFalse(
            NavigationService.shouldRecoverPrimaryProvider(
                currentlyUsingFallback = true,
                elapsedSinceFallbackSwitchMs = 30_000L,
                staleMs = 500L
            )
        )
        assertTrue(
            NavigationService.shouldRecoverPrimaryProvider(
                currentlyUsingFallback = true,
                elapsedSinceFallbackSwitchMs = NavigationService.PRIMARY_RECOVERY_PROBE_MS,
                staleMs = 500L
            )
        )
        assertNull(
            NavigationService.resolveActiveHighAccuracyProvider(
                sdkInt = Build.VERSION_CODES.S,
                hasFinePermission = false,
                fusedEnabled = true,
                gpsEnabled = true,
                useFallbackProvider = false
            )
        )
    }

    // ── 4. Smoothed-Polyline Continuous Tangent Bearing ──────────────────────────────────────

    @Test
    fun sampleSplineTangentBearing_rotatesContinuouslyThrough90DegreeCorner() {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoMath.projectPoint(p0, 0.0, 50.0)
        val p2 = GeoMath.projectPoint(p1, 90.0, 50.0)
        val smoothed = MapRouteRenderer.smoothRouteCorners(listOf(p0, p1, p2))
        val geom = GeoMath.precomputeRoute(smoothed.points)

        val beforeCorner = MapRouteRenderer.sampleSplineTangentBearing(geom, 20.0)
        val atCorner = MapRouteRenderer.sampleSplineTangentBearing(geom, geom.totalLengthMeters * 0.5)
        val afterCorner = MapRouteRenderer.sampleSplineTangentBearing(geom, geom.totalLengthMeters - 20.0)

        assertNotNull(beforeCorner)
        assertNotNull(atCorner)
        assertNotNull(afterCorner)
        assertTrue("Expected ~0° before corner, got $beforeCorner", abs(GeoMath.shortestAngleDelta(0f, beforeCorner!!)) < 2f)
        assertTrue("Expected smooth intermediate angle (~45°) at corner, got $atCorner", atCorner!! in 25f..65f)
        assertTrue("Expected ~90° after corner, got $afterCorner", abs(GeoMath.shortestAngleDelta(90f, afterCorner!!)) < 2f)
    }

    // ── 5. GPU line-gradient Preserves Traffic Colors Alongside Passed-Route Prefix ──────────

    @Test
    fun gpuLineGradient_preservesTrafficBandsWhileTrimmingPassedPrefix() {
        val cumDist = doubleArrayOf(0.0, 100.0, 300.0, 500.0, 800.0, 1000.0)
        val spans = listOf(
            MapRouteRenderer.RouteTrafficSpan(1, 2, CongestionLevel.MODERATE), // 100..300m
            MapRouteRenderer.RouteTrafficSpan(3, 4, CongestionLevel.HEAVY)     // 500..800m
        )
        val gradSpans = MapRouteRenderer.buildTrafficGradientSpans(cumDist, spans, baseStartAlongM = 0.0)
        assertEquals(2, gradSpans.size)
        assertEquals(0.10, gradSpans[0].startFrac, 1e-4)
        assertEquals(0.30, gradSpans[0].endFrac, 1e-4)
        assertEquals(0.50, gradSpans[1].startFrac, 1e-4)
        assertEquals(0.80, gradSpans[1].endFrac, 1e-4)

        // Progress = 0.20 (inside MODERATE traffic span) -> must keep transparent prefix, MODERATE & HEAVY colors
        val exprDark = MapRouteRenderer.buildRouteGradientExpression(
            progressFrac = 0.20,
            trafficSpans = gradSpans,
            clearColorHex = MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR,
            isDark = true
        ).toString()
        assertTrue(exprDark.contains("line-progress"))
        assertTrue("Expected transparent passed prefix in $exprDark", exprDark.contains("[\"rgba\", 0.0, 0.0, 0.0, 0.0]"))
        assertTrue("Expected MODERATE amber color (#FFD43B)", exprDark.contains("255.0, 212.0, 59.0"))
        assertTrue("Expected HEAVY red color (#FF2D2D)", exprDark.contains("255.0, 45.0, 45.0"))

        // Daylight palette preserves day traffic colors too
        val exprDay = MapRouteRenderer.buildRouteGradientExpression(
            progressFrac = 0.05,
            trafficSpans = gradSpans,
            clearColorHex = MapRouteRenderer.DAY_ROUTE_CLEAR_COLOR,
            isDark = false
        ).toString()
        assertTrue("Expected DAY HEAVY red color (#C62828)", exprDay.contains("198.0, 40.0, 40.0"))
    }

    // ── 6. Unified Android Auto Free-Drive Camera Follow Inside ChoreographerNavLoop ─────────

    @Test
    fun choreographerNavLoop_drivesSmoothFreeDriveCameraWithoutSeparateAnimator() {
        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val p0 = GeoPoint(25.2854, 51.5310)
        loop.onLocationFix(
            target = p0,
            targetBearing = 45f,
            speedKmh = 60f,
            speedMps = 60f / 3.6f,
            isActiveNav = false,
            isFreeDriveFollow = true
        )
        frames.clear()

        repeat(15) {
            ShadowSystemClock.advanceBy(Duration.ofNanos(33_333_333L))
            loop.doFrame(SystemClock.elapsedRealtimeNanos())
        }

        assertTrue("Expected continuous free-drive frames at 30 FPS on AA", frames.size >= 14)
        val last = frames.last()
        assertTrue(last.isFreeDriveFollow)
        assertFalse(last.isActiveNav)
        val expectedProfile = FreeDriveCameraPolicy.cameraForSpeed(60f)
        assertEquals(expectedProfile.zoom, last.cameraZoom, 0.35)
        assertEquals(expectedProfile.tilt, last.cameraPitch, 2.5)
        assertTrue("Expected free-drive puck advancing forward smoothly", GeoMath.distanceMeters(p0, last.puckPoint) > 5.0)

        loop.cancel()
    }
}
