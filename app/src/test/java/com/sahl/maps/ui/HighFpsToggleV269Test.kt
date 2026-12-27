package com.sahl.maps.ui

import android.app.Application
import com.sahl.maps.data.MapsPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HighFpsToggleV269Test {

    @Test
    fun highFrameRateMotion_defaultsFalseAndResolves33MsForPhoneAndCar() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(context)

        assertFalse(prefs.highFrameRateMotion)
        assertEquals(
            NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS,
            prefs.resolveBaseFrameIntervalMs(isCarSurface = false)
        )
        assertEquals(
            NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
            prefs.resolveBaseFrameIntervalMs(isCarSurface = true)
        )
    }

    @Test
    fun highFrameRateMotion_enabledPersistsAndResolves16MsForPhoneAndCar() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(context)

        prefs.highFrameRateMotion = true

        val reloaded = MapsPrefs(context)
        assertTrue(reloaded.highFrameRateMotion)
        assertEquals(
            NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
            reloaded.resolveBaseFrameIntervalMs(isCarSurface = false)
        )
        assertEquals(
            NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
            reloaded.resolveBaseFrameIntervalMs(isCarSurface = true)
        )
    }

    @Test
    fun choreographerNavLoop_setBaseMinFrameIntervalMsUpdatesCurrentValue() {
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS,
            onFrame = {}
        )
        assertEquals(
            NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS,
            loop.currentBaseMinFrameIntervalMs
        )

        loop.setBaseMinFrameIntervalMs(NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS)
        assertEquals(
            NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
            loop.currentBaseMinFrameIntervalMs
        )

        loop.setBaseMinFrameIntervalMs(NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS)
        assertEquals(
            NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
            loop.currentBaseMinFrameIntervalMs
        )

        loop.setBaseMinFrameIntervalMs(4L)
        assertEquals(
            NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS,
            loop.currentBaseMinFrameIntervalMs
        )
    }

    @Test
    fun pausePhoneMapOnCar_defaultsTrueAndPersists() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(context)

        assertTrue(prefs.pausePhoneMapOnCar)

        prefs.pausePhoneMapOnCar = false
        val reloaded = MapsPrefs(context)
        assertFalse(reloaded.pausePhoneMapOnCar)
    }

    @Test
    fun shouldPausePhoneMapForCar_coversAllStates() {
        // Pauses only when car session active, pref enabled, and user did not temporarily show map
        assertTrue(
            MapsPrefs.shouldPausePhoneMapForCar(
                carSessionActive = true,
                pausePhoneMapPref = true,
                userTemporarilyShowedMap = false
            )
        )
        assertFalse(
            MapsPrefs.shouldPausePhoneMapForCar(
                carSessionActive = false,
                pausePhoneMapPref = true,
                userTemporarilyShowedMap = false
            )
        )
        assertFalse(
            MapsPrefs.shouldPausePhoneMapForCar(
                carSessionActive = true,
                pausePhoneMapPref = false,
                userTemporarilyShowedMap = false
            )
        )
        assertFalse(
            MapsPrefs.shouldPausePhoneMapForCar(
                carSessionActive = true,
                pausePhoneMapPref = true,
                userTemporarilyShowedMap = true
            )
        )
        assertFalse(
            MapsPrefs.shouldPausePhoneMapForCar(
                carSessionActive = false,
                pausePhoneMapPref = false,
                userTemporarilyShowedMap = false
            )
        )
    }
}
