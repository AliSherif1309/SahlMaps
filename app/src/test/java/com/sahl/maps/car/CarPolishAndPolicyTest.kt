package com.sahl.maps.car

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.nav.ManeuverZoomPolicy
import com.sahl.maps.nav.NavigationService
import com.sahl.maps.nav.SolarDayNight
import com.sahl.maps.ui.HorizonHazePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CarPolishAndPolicyTest {

    // 1. Android Auto Day/Night palettes & Solar Auto theme
    @Test
    fun carDayStyle_usesWarmLowGlarePalette() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = false,
            tomtomApiKey = "",
            systemDarkMode = false,
            highContrastCar = true
        )
        for (hex in listOf("#D6C4A0", "#CCBA94", "#9EC496", "#8DB685", "#7EBAD9", "#C2B08C", "#FFFFFF", "#F7F3EA", "#EDE7D9", "#9A8868", "#BDB094")) {
            assertTrue("Expected Qatar Desert Day hex $hex", json.contains(hex))
        }
    }

    @Test
    fun solarAutoTheme_followsSunEvenWhenCarSystemChromeIsDark() {
        val doha = GeoPoint(25.2854, 51.5310)
        val tz = TimeZone.getTimeZone("Asia/Qatar")
        val noon = Calendar.getInstance(tz).apply {
            set(2026, Calendar.JUNE, 21, 12, 0, 0)
        }.timeInMillis
        val midnight = Calendar.getInstance(tz).apply {
            set(2026, Calendar.JUNE, 21, 23, 30, 0)
        }.timeInMillis

        assertFalse(SolarDayNight.isNight(doha, noon, tz))
        assertTrue(SolarDayNight.isNight(doha, midnight, tz))

        // On Android Auto (followSystemDark = false), dark system chrome MUST NOT force Night at noon
        assertFalse(
            SahlMapStyles.resolveIsDarkSolar(
                mode = MapsPrefs.MapThemeMode.AUTO,
                systemDarkMode = true,
                location = doha,
                followSystemDark = false,
                nowMillis = noon,
                timeZone = tz
            )
        )
        // At night, AUTO switches to Night regardless of system chrome
        assertTrue(
            SahlMapStyles.resolveIsDarkSolar(
                mode = MapsPrefs.MapThemeMode.AUTO,
                systemDarkMode = false,
                location = doha,
                followSystemDark = false,
                nowMillis = midnight,
                timeZone = tz
            )
        )
        // Explicit DAY / NIGHT overrides always win
        assertFalse(
            SahlMapStyles.resolveIsDarkSolar(
                mode = MapsPrefs.MapThemeMode.DAY,
                systemDarkMode = true,
                location = doha,
                followSystemDark = true,
                nowMillis = midnight,
                timeZone = tz
            )
        )
        assertTrue(
            SahlMapStyles.resolveIsDarkSolar(
                mode = MapsPrefs.MapThemeMode.NIGHT,
                systemDarkMode = false,
                location = doha,
                followSystemDark = false,
                nowMillis = noon,
                timeZone = tz
            )
        )
    }

    // 2. Horizon haze policy on Android Auto
    @Test
    fun horizonHaze_isOffInCarDayAndSubtleInCarNight() {
        assertEquals(0f, HorizonHazePolicy.alphaFor(60.0, isDark = false, isCarSurface = true), 0.0001f)
        assertEquals(0f, HorizonHazePolicy.alphaFor(45.0, isDark = false, isCarSurface = true), 0.0001f)

        val carNightFull = HorizonHazePolicy.alphaFor(60.0, isDark = true, isCarSurface = true)
        assertEquals(HorizonHazePolicy.CAR_NIGHT_MAX_ALPHA, carNightFull, 0.0001f)
        assertTrue(carNightFull in 0.2f..0.7f)

        val carNightStops = HorizonHazePolicy.gradientColors(isDark = true, isCarSurface = true)
        assertEquals(HorizonHazePolicy.CAR_NIGHT_RGB, carNightStops[0] and 0x00FFFFFF)

        // Phone surface retains full tilt-reactive alpha in both Day and Night
        assertEquals(1f, HorizonHazePolicy.alphaFor(60.0, isDark = false, isCarSurface = false), 0.0001f)
    }

    // 3. CarSpeedHudView dimensions
    @Test
    fun carSpeedHud_isEnlargedForDrivingReadability() {
        assertTrue(
            "Expected enlarged AA Speed HUD width in 76..84dp, got ${CarSpeedHudView.FIXED_WIDTH_DP}",
            CarSpeedHudView.FIXED_WIDTH_DP in 76f..84f
        )
    }

    // 4. Dynamic maneuver-distance zoom, tilt, anchor & hysteresis
    @Test
    fun maneuverZoomPolicy_zoomsOutFarCruisesMidAndFramesNearJunctions() {
        val far = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.FAR, 90f, 2200, ManeuverKind.TURN_RIGHT)
        val cruise = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.CRUISE, 90f, 900, ManeuverKind.TURN_RIGHT)
        val near = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.NEAR, 50f, 120, ManeuverKind.TURN_RIGHT)
        val roundabout = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.NEAR, 40f, 120, ManeuverKind.ROUNDABOUT)

        assertTrue("FAR zoom (${far.zoom}) should be wider than CRUISE (${cruise.zoom})", far.zoom < cruise.zoom)
        assertTrue("NEAR zoom (${near.zoom}) should be closer than CRUISE (${cruise.zoom})", near.zoom > cruise.zoom)
        assertTrue("NEAR pitch (${near.pitch}) should flatten to avoid top-edge clipping", near.pitch < cruise.pitch)
        assertNotNull("NEAR target should override camera anchor look-ahead", near.lookAheadMeters)
        assertTrue("Roundabout should zoom in more tightly than regular turn", roundabout.zoom > near.zoom)
        assertTrue("Roundabout should flatten tilt even further", roundabout.pitch <= near.pitch)
    }

    @Test
    fun maneuverZoomPolicy_hysteresisPreventsBandJitter() {
        val controller = ManeuverZoomPolicy.Controller()
        // Enter FAR at > 1500m
        controller.target(80f, 1600, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.FAR, controller.band)
        // Noise dipping to 1400m stays in FAR (>= 1350m exit threshold)
        controller.target(80f, 1400, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.FAR, controller.band)
        // Drop below 1350m -> CRUISE
        controller.target(80f, 1200, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.CRUISE, controller.band)
        // Enter NEAR at < 350m
        controller.target(50f, 300, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.NEAR, controller.band)
        // Noise rising to 400m stays in NEAR (<= 430m exit threshold)
        controller.target(50f, 400, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.NEAR, controller.band)
        // Above 430m exits back to CRUISE
        controller.target(50f, 460, ManeuverKind.TURN_LEFT)
        assertEquals(ManeuverZoomPolicy.Band.CRUISE, controller.band)
    }

    // 6. WakeLock release on Android Auto disconnect
    @Test
    fun wakeLock_releasedPromptlyWhenAaDisconnectsWithoutPhoneUi() {
        var releasedCount = 0
        var held = true
        val fakeLock = object : NavigationService.Companion.WakeLockHandle {
            override val isHeld: Boolean get() = held
            override fun release() {
                releasedCount++
                held = false
            }
        }

        // AA still connected -> do NOT release
        assertFalse(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                fakeLock,
                isCarSessionActive = true,
                isPhoneUiForeground = false
            )
        )
        assertEquals(0, releasedCount)

        // AA disconnected, phone UI visible -> keep held
        assertFalse(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                fakeLock,
                isCarSessionActive = false,
                isPhoneUiForeground = true
            )
        )
        assertEquals(0, releasedCount)

        // AA disconnected, no phone UI -> release promptly
        assertTrue(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                fakeLock,
                isCarSessionActive = false,
                isPhoneUiForeground = false
            )
        )
        assertEquals(1, releasedCount)
        assertFalse(fakeLock.isHeld)

        // Releasing again is a safe no-op
        assertFalse(
            NavigationService.releaseWakeLockOnDisconnectIfNeeded(
                fakeLock,
                isCarSessionActive = false,
                isPhoneUiForeground = false
            )
        )
        assertEquals(1, releasedCount)
    }
}
