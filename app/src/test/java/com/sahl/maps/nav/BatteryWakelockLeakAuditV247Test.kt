package com.sahl.maps.nav

import android.app.Application
import android.view.Choreographer
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavMode
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BatteryWakelockLeakAuditV247Test {

    private class FakeWakeLock(override var isHeld: Boolean = true) : NavigationService.Companion.WakeLockHandle {
        var releaseCount = 0
        override fun release() {
            releaseCount++
            isHeld = false
        }
    }

    private class RecordingFrameScheduler : ChoreographerNavLoop.FrameScheduler {
        var postCount = 0
        var removeCount = 0
        override fun postFrameCallback(callback: Choreographer.FrameCallback) {
            postCount++
        }

        override fun removeFrameCallback(callback: Choreographer.FrameCallback) {
            removeCount++
        }
    }

    @Test
    fun choreographerNavLoop_setHostActiveFalseRemovesCallbackAndBlocksBackgroundRestarts() {
        val scheduler = RecordingFrameScheduler()
        val frames = mutableListOf<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        ) { frames.add(it) }
        loop.frameScheduler = scheduler

        // Active driving starts frame loop normally
        loop.onLocationFix(
            target = GeoPoint(25.2854, 51.5310),
            targetBearing = 45f,
            speedKmh = 60f,
            speedMps = 16.67f,
            isActiveNav = true
        )
        assertTrue(loop.isRunning)
        assertTrue(scheduler.postCount > 0)

        val postsBeforePause = scheduler.postCount
        val removesBeforePause = scheduler.removeCount

        // Phone backgrounded / AA surface hidden
        loop.setHostActive(false)
        ShadowLooper.idleMainLooper()
        assertFalse(loop.isHostActive)
        assertFalse(loop.isRunning)
        assertEquals(removesBeforePause + 1, scheduler.removeCount)

        // Incoming GPS updates, camera swoops, and compass updates MUST NOT restart VSync while inactive
        frames.clear()
        loop.onLocationFix(
            target = GeoPoint(25.2860, 51.5315),
            targetBearing = 50f,
            speedKmh = 65f,
            speedMps = 18.0f,
            isActiveNav = true
        )
        loop.startCameraSwoopFrom(
            currentTarget = GeoPoint(25.2854, 51.5310),
            currentBearing = 45f,
            currentZoom = 16.0,
            currentPitch = 45.0,
            resetLiveCameraTarget = true
        )
        loop.updateBearingImmediate(90f)
        ShadowLooper.idleMainLooper()
        assertFalse(loop.isRunning)
        assertEquals(postsBeforePause, scheduler.postCount)
        assertTrue(frames.isEmpty())

        // Re-activating host allows normal 60fps loop again
        loop.setHostActive(true)
        assertTrue(loop.isHostActive)
        loop.onLocationFix(
            target = GeoPoint(25.2870, 51.5320),
            targetBearing = 55f,
            speedKmh = 70f,
            speedMps = 19.4f,
            isActiveNav = true
        )
        ShadowLooper.idleMainLooper()
        assertTrue(loop.isRunning)
        assertTrue(scheduler.postCount > postsBeforePause)
    }

    @Test
    fun navigationService_shouldStayRunningOnlyWhenCarActiveOrNavigating() {
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = null))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.EXPLORE))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.PREVIEW))
        assertFalse(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.ARRIVED))

        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = false, mode = NavMode.NAVIGATING))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.EXPLORE))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.ARRIVED))
        assertTrue(NavigationService.shouldStayRunning(isCarSessionActive = true, mode = NavMode.NAVIGATING))
    }

    @Test
    fun navigationService_releaseWakeLockOnDisconnectOnlyWhenFullyIdle() {
        val wlActiveCar = FakeWakeLock()
        assertFalse(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                wakeLock = wlActiveCar,
                isCarSessionActive = true,
                isPhoneUiForeground = false
            )
        )
        assertTrue(wlActiveCar.isHeld)
        assertEquals(0, wlActiveCar.releaseCount)

        val wlPhoneFg = FakeWakeLock()
        assertFalse(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                wakeLock = wlPhoneFg,
                isCarSessionActive = false,
                isPhoneUiForeground = true
            )
        )
        assertTrue(wlPhoneFg.isHeld)
        assertEquals(0, wlPhoneFg.releaseCount)

        val wlIdle = FakeWakeLock()
        assertTrue(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                wakeLock = wlIdle,
                isCarSessionActive = false,
                isPhoneUiForeground = false
            )
        )
        assertFalse(wlIdle.isHeld)
        assertEquals(1, wlIdle.releaseCount)
    }

    @Test
    fun navigationEngine_shouldAutoDismissArrivedAfterTwoMinuteSafetyTimeout() {
        assertFalse(
            NavigationEngine.shouldAutoDismissArrived(
                mode = NavMode.ARRIVED,
                elapsedSinceArrivalMs = NavigationEngine.ARRIVED_AUTO_DISMISS_MS - 1L
            )
        )
        assertTrue(
            NavigationEngine.shouldAutoDismissArrived(
                mode = NavMode.ARRIVED,
                elapsedSinceArrivalMs = NavigationEngine.ARRIVED_AUTO_DISMISS_MS
            )
        )
        assertFalse(
            NavigationEngine.shouldAutoDismissArrived(
                mode = NavMode.NAVIGATING,
                elapsedSinceArrivalMs = NavigationEngine.ARRIVED_AUTO_DISMISS_MS * 2
            )
        )
        assertFalse(
            NavigationEngine.shouldAutoDismissArrived(
                mode = NavMode.EXPLORE,
                elapsedSinceArrivalMs = NavigationEngine.ARRIVED_AUTO_DISMISS_MS * 2
            )
        )
    }

    @Test
    fun navigationService_shouldAutoStopPocketNavigationGuardsActiveDriving() {
        assertFalse(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = true,
                isPhoneUiForeground = false,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS + 60_000L
            )
        )
        assertFalse(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = false,
                isPhoneUiForeground = true,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS + 60_000L
            )
        )
        assertTrue(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = false,
                isPhoneUiForeground = false,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS
            )
        )
    }
}
