package com.sahl.maps.nav

import android.app.Application
import android.os.SystemClock
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RecenterHotfixV240Test {

    @Test
    fun recenterSwoop_completesCleanlyWhenElapsedRealtimeIsHoursAheadOfChoreographerNanoTime() {
        // Simulate a real Android device that has slept for 10 hours since boot:
        // CLOCK_BOOTTIME (SystemClock.elapsedRealtimeNanos) is +10h ahead of CLOCK_MONOTONIC (System.nanoTime).
        ShadowSystemClock.advanceBy(Duration.ofHours(10))

        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val vehiclePos = GeoPoint(25.2854, 51.5310)
        loop.onLocationFix(
            target = vehiclePos,
            targetBearing = 45f,
            speedKmh = 70f,
            isActiveNav = true,
            speedMps = 70f / 3.6f,
            fixElapsedNanos = SystemClock.elapsedRealtimeNanos()
        )
        frames.clear()

        // Tap Recenter while zoomed out over the city (zoom 11.5, flat tilt 0)
        val cityOverview = GeoPoint(25.2500, 51.5000)
        val swoopMonoStart = System.nanoTime()
        loop.startCameraSwoopFrom(
            currentTarget = cityOverview,
            currentBearing = 0f,
            currentZoom = 11.5,
            currentPitch = 0.0,
            durationMs = 680L,
            resetLiveCameraTarget = true
        )
        assertTrue(loop.isSwoopActive)

        // Feed real Android Choreographer CLOCK_MONOTONIC frameTimeNanos (+200ms, +450ms, +750ms)
        loop.doFrame(swoopMonoStart + 200_000_000L)
        assertTrue("Expected mid-swoop frame to be emitted", frames.isNotEmpty())
        val mid = frames.last()
        assertTrue(
            "Camera must NOT freeze at zoomed-out city overview (zoom=11.5); got ${mid.cameraZoom}",
            mid.cameraZoom > 13.5
        )
        assertTrue("Mid-swoop pitch must rise above 15 deg, got ${mid.cameraPitch}", mid.cameraPitch > 15.0)
        assertTrue(loop.isSwoopActive)

        loop.doFrame(swoopMonoStart + 750_000_000L)
        val done = frames.last()
        assertFalse("Swoop must complete after 680ms even with 10h deep-sleep clock offset", loop.isSwoopActive)
        assertTrue("Expected nav zoom >= 16.0 after recenter, got ${done.cameraZoom}", done.cameraZoom >= 16.0)
        assertTrue("Expected 3D nav pitch >= 50.0 after recenter, got ${done.cameraPitch}", done.cameraPitch >= 50.0)
        val distToVehicle = GeoMath.distanceMeters(done.cameraTarget, done.puckPoint)
        assertTrue("Camera target must return to vehicle look-ahead (< 80m), got ${distToVehicle}m", distToVehicle < 80.0)

        loop.cancel()
    }

    @Test
    fun recenterWhileStationary0To5Kmh_wakes0FpsLoopAndReturnsToSleepAfterLanding() {
        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val stoppedPos = GeoPoint(25.2854, 51.5310)
        loop.onLocationFix(
            target = stoppedPos,
            targetBearing = 90f,
            speedKmh = 3.0f, // Below 5.4 km/h stationary threshold
            isActiveNav = true,
            speedMps = 3.0f / 3.6f,
            fixElapsedNanos = SystemClock.elapsedRealtimeNanos()
        )
        // Loop starts asleep (0 FPS) when stationary on initial settled fix
        assertFalse("Stationary settled loop should sleep at 0 FPS", loop.isLoopRunning)
        frames.clear()

        // Tap Recenter while stationary (0-5 km/h) from zoomed-out view
        val pannedAway = GeoPoint(25.2600, 51.5100)
        loop.startCameraSwoopFrom(
            currentTarget = pannedAway,
            currentBearing = 0f,
            currentZoom = 12.0,
            currentPitch = 0.0,
            durationMs = 680L,
            resetLiveCameraTarget = true
        )
        assertTrue("Recenter must immediately wake 0 FPS stationary loop", loop.isLoopRunning)
        assertTrue(loop.isSwoopActive)

        // Advance smoothly across 680ms swoop at 60fps steps
        var elapsedMs = 0L
        while (elapsedMs < 760L) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(17))
            elapsedMs += 17L
            loop.doFrame(SystemClock.elapsedRealtimeNanos())
        }

        assertTrue("Expected swoop frames while waking from stationary", frames.size >= 10)
        val landed = frames.last()
        assertFalse("Swoop must finish cleanly", loop.isSwoopActive)
        assertTrue("Expected landed nav zoom >= 17.0 at 3 km/h, got ${landed.cameraZoom}", landed.cameraZoom >= 17.0)
        assertTrue("Expected landed nav pitch >= 50.0, got ${landed.cameraPitch}", landed.cameraPitch >= 50.0)
        assertTrue(
            "Expected landed camera target near stopped vehicle (< 40m), got ${GeoMath.distanceMeters(landed.cameraTarget, stoppedPos)}m",
            GeoMath.distanceMeters(landed.cameraTarget, stoppedPos) < 40.0
        )
        assertFalse("Loop must return to 0 FPS stationary sleep after recenter lands", loop.isLoopRunning)

        loop.cancel()
    }

    @Test
    fun recenterDuring70KmhSimulation_glidesOntoMovingVehicleAtNavZoomAndPitch() {
        // Also simulate a realistic 6-hour deep-sleep clock offset
        ShadowSystemClock.advanceBy(Duration.ofHours(6))

        val route = List(30) { idx ->
            GeoMath.projectPoint(GeoPoint(25.2800, 51.5200), 0.0, idx * 40.0)
        }
        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }

        val simSpeedKmh = 70f
        val simSpeedMps = simSpeedKmh / 3.6f
        loop.onLocationFix(
            target = route[2],
            targetBearing = 0f,
            speedKmh = simSpeedKmh,
            routePoints = route,
            hintSegmentIndex = 2,
            isActiveNav = true,
            speedMps = simSpeedMps,
            fixElapsedNanos = SystemClock.elapsedRealtimeNanos()
        )
        frames.clear()

        // Recenter from zoomed-out city overview 2.5km away
        val monoStart = System.nanoTime()
        loop.startCameraSwoopFrom(
            currentTarget = GeoPoint(25.2580, 51.4950),
            currentBearing = 120f,
            currentZoom = 11.2,
            currentPitch = 0.0,
            durationMs = 680L,
            resetLiveCameraTarget = true
        )

        // Drive 45 frames at 60 FPS (~750ms) using CLOCK_MONOTONIC timestamps (matching real Choreographer)
        for (i in 1..45) {
            loop.doFrame(monoStart + i * 16_666_667L)
        }

        assertFalse("Simulation recenter swoop must complete", loop.isSwoopActive)
        val end = frames.last()
        assertTrue("Expected nav zoom in [16.0..17.8] at 70 km/h, got ${end.cameraZoom}", end.cameraZoom in 16.0..17.8)
        assertTrue("Expected 3D pitch >= 52.0 at 70 km/h, got ${end.cameraPitch}", end.cameraPitch >= 52.0)
        assertTrue(
            "Expected vehicle to have smoothly advanced forward during 70 km/h glide",
            GeoMath.distanceMeters(route[2], end.puckPoint) > 8.0
        )
        val camGap = GeoMath.distanceMeters(end.puckPoint, end.cameraTarget)
        assertTrue("Camera must lock onto moving vehicle look-ahead (< 65m), got ${camGap}m", camGap < 65.0)

        loop.cancel()
    }

    @Test
    fun cancelCameraSwoop_abortsInFlightRecenterCleanlyOnUserGesture() {
        val frames = ArrayList<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop { frames.add(it) }
        loop.onLocationFix(
            target = GeoPoint(25.2854, 51.5310),
            targetBearing = 0f,
            speedKmh = 50f,
            isActiveNav = true
        )
        loop.startCameraSwoopFrom(
            currentTarget = GeoPoint(25.2500, 51.5000),
            currentBearing = 0f,
            currentZoom = 11.0,
            currentPitch = 0.0,
            durationMs = 680L,
            resetLiveCameraTarget = true
        )
        assertTrue(loop.isSwoopActive)

        loop.cancelCameraSwoop()
        assertFalse("Manual gesture must cancel in-flight swoop immediately", loop.isSwoopActive)
        loop.cancel()
    }

    @Test
    fun clockDomainDetection_selectsCorrectDomainUnderDeepSleepOffset() {
        val monoNow = 100_000_000_000L // 100s uptime
        val realNow = monoNow + 36_000_000_000_000L // +10h deep sleep

        // Real Choreographer frameTimeNanos (near monoNow) -> monotonic domain
        assertFalse(
            ChoreographerNavLoop.isFrameTimeInRealtimeDomain(
                frameTimeNanos = monoNow + 16_000_000L,
                nowMonoNanos = monoNow,
                nowRealtimeNanos = realNow
            )
        )
        // Robolectric test passing elapsedRealtimeNanos -> realtime domain
        assertTrue(
            ChoreographerNavLoop.isFrameTimeInRealtimeDomain(
                frameTimeNanos = realNow + 16_000_000L,
                nowMonoNanos = monoNow,
                nowRealtimeNanos = realNow
            )
        )
        assertEquals(
            200_000_000L,
            ChoreographerNavLoop.computeClockSafeElapsedNanos(
                frameTimeNanos = monoNow + 200_000_000L,
                nowMonoNanos = monoNow + 200_000_000L,
                nowRealtimeNanos = realNow + 200_000_000L,
                startMonoNanos = monoNow,
                startRealtimeNanos = realNow
            )
        )
    }
}
