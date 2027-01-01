package com.sahl.maps.car

import android.os.Build
import com.sahl.maps.data.NavMode
import com.sahl.maps.nav.GpsThrottle
import com.sahl.maps.nav.NavigationService
import com.sahl.maps.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AaColdStartAndPipDismissTest {

    @Test
    fun shouldAllowPictureInPicture_onlyForPhoneOnlyActiveNavigation() {
        assertTrue(MainActivity.shouldAllowPictureInPicture(NavMode.NAVIGATING, carSessionActive = false))
        assertFalse(MainActivity.shouldAllowPictureInPicture(NavMode.NAVIGATING, carSessionActive = true))
        assertFalse(MainActivity.shouldAllowPictureInPicture(NavMode.EXPLORE, carSessionActive = false))
        assertFalse(MainActivity.shouldAllowPictureInPicture(NavMode.PREVIEW, carSessionActive = false))
        assertFalse(MainActivity.shouldAllowPictureInPicture(NavMode.ARRIVED, carSessionActive = false))
        assertFalse(MainActivity.shouldAllowPictureInPicture(NavMode.EXPLORE, carSessionActive = true))
    }

    @Test
    fun shouldDismissPictureInPicture_whenNotNavigatingOrCarActive() {
        assertTrue(MainActivity.shouldDismissPictureInPicture(isInPip = true, mode = NavMode.EXPLORE, carSessionActive = false))
        assertTrue(MainActivity.shouldDismissPictureInPicture(isInPip = true, mode = NavMode.PREVIEW, carSessionActive = false))
        assertTrue(MainActivity.shouldDismissPictureInPicture(isInPip = true, mode = NavMode.ARRIVED, carSessionActive = false))
        assertTrue(MainActivity.shouldDismissPictureInPicture(isInPip = true, mode = NavMode.NAVIGATING, carSessionActive = true))

        assertFalse(MainActivity.shouldDismissPictureInPicture(isInPip = true, mode = NavMode.NAVIGATING, carSessionActive = false))
        assertFalse(MainActivity.shouldDismissPictureInPicture(isInPip = false, mode = NavMode.EXPLORE, carSessionActive = true))
        assertFalse(MainActivity.shouldDismissPictureInPicture(isInPip = false, mode = NavMode.NAVIGATING, carSessionActive = true))
    }

    @Test
    fun shouldRetryStyleOnRecovery_retriesWhenUnloadedFailedOrFallback() {
        assertFalse(
            CarMapSurfaceRenderer.shouldRetryStyleOnRecovery(
                styleFullyLoaded = true,
                lastStyleLoadFailed = false,
                activeStyleChainIndex = 0
            )
        )
        assertTrue(
            CarMapSurfaceRenderer.shouldRetryStyleOnRecovery(
                styleFullyLoaded = false,
                lastStyleLoadFailed = false,
                activeStyleChainIndex = 0
            )
        )
        assertTrue(
            CarMapSurfaceRenderer.shouldRetryStyleOnRecovery(
                styleFullyLoaded = true,
                lastStyleLoadFailed = true,
                activeStyleChainIndex = 0
            )
        )
        assertTrue(
            CarMapSurfaceRenderer.shouldRetryStyleOnRecovery(
                styleFullyLoaded = true,
                lastStyleLoadFailed = false,
                activeStyleChainIndex = 1
            )
        )
    }

    @Test
    fun shouldHoldCarWakeLock_onlyWhenCarActiveAndPhoneBackgrounded() {
        assertTrue(NavigationService.shouldHoldCarWakeLock(isCarSessionActive = true, isPhoneUiForeground = false))
        assertFalse(NavigationService.shouldHoldCarWakeLock(isCarSessionActive = true, isPhoneUiForeground = true))
        assertFalse(NavigationService.shouldHoldCarWakeLock(isCarSessionActive = false, isPhoneUiForeground = false))
        assertFalse(NavigationService.shouldHoldCarWakeLock(isCarSessionActive = false, isPhoneUiForeground = true))
    }

    @Test
    fun shouldWatchdogReregisterLocation_coldStartSwitchesAfter4sEvenInStationary() {
        assertTrue(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = NavigationService.WATCHDOG_STALE_MS + 1L,
                hasPriorValidFix = false
            )
        )
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = NavigationService.WATCHDOG_STALE_MS,
                hasPriorValidFix = false
            )
        )
        // Existing behavior preserved when a prior valid fix has been received
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = 60_000L,
                hasPriorValidFix = true
            )
        )
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.MOVING,
                staleMs = NavigationService.WATCHDOG_FREE_DRIVE_MOVING_STALE_MS,
                hasPriorValidFix = true
            )
        )
        assertTrue(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.MOVING,
                staleMs = NavigationService.WATCHDOG_FREE_DRIVE_MOVING_STALE_MS + 1L,
                hasPriorValidFix = true
            )
        )
    }

    @Test
    fun lastKnownSeedMaxAge_atLeastTwelveHours() {
        val twelveHoursMs = 12 * 60 * 60_000L
        assertTrue(SahlCarSession.BACKUP_GPS_MAX_SEED_AGE_MS >= twelveHoursMs)
        assertTrue(NavigationService.LAST_KNOWN_SEED_MAX_AGE_MS >= twelveHoursMs)
    }

    @Test
    fun resolveActiveHighAccuracyProvider_prefersDirectGpsWhenRequested() {
        val direct = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.S,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = false,
            preferDirectGps = true
        )
        assertEquals(android.location.LocationManager.GPS_PROVIDER, direct)

        val fallback = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.S,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = true,
            preferDirectGps = true
        )
        assertEquals(android.location.LocationManager.FUSED_PROVIDER, fallback)

        val phoneDefault = NavigationService.resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION_CODES.S,
            hasFinePermission = true,
            fusedEnabled = true,
            gpsEnabled = true,
            useFallbackProvider = false,
            preferDirectGps = false
        )
        assertEquals(android.location.LocationManager.FUSED_PROVIDER, phoneDefault)
    }

    @Test
    fun shouldRecoverPrimaryProvider_neverYanksActiveCarSession() {
        assertFalse(
            NavigationService.shouldRecoverPrimaryProvider(
                currentlyUsingFallback = true,
                elapsedSinceFallbackSwitchMs = NavigationService.PRIMARY_RECOVERY_PROBE_MS * 2,
                staleMs = 0L,
                isCarSessionActive = true
            )
        )
        assertTrue(
            NavigationService.shouldRecoverPrimaryProvider(
                currentlyUsingFallback = true,
                elapsedSinceFallbackSwitchMs = NavigationService.PRIMARY_RECOVERY_PROBE_MS,
                staleMs = 0L,
                isCarSessionActive = false
            )
        )
    }

    @Test
    fun shouldPromoteCarForegroundFallback_onlyNonClusterWhenServiceDownAndPermitted() {
        assertTrue(
            SahlCarAppService.shouldPromoteCarForegroundFallback(
                navigationServiceRunning = false,
                canStartLocation = true,
                isCluster = false
            )
        )
        assertFalse(
            SahlCarAppService.shouldPromoteCarForegroundFallback(
                navigationServiceRunning = true,
                canStartLocation = true,
                isCluster = false
            )
        )
        assertFalse(
            SahlCarAppService.shouldPromoteCarForegroundFallback(
                navigationServiceRunning = false,
                canStartLocation = false,
                isCluster = false
            )
        )
        assertFalse(
            SahlCarAppService.shouldPromoteCarForegroundFallback(
                navigationServiceRunning = false,
                canStartLocation = true,
                isCluster = true
            )
        )
    }

    @Test
    fun shouldTriggerMidDriveRecovery_whenBackupLocationManagerInactiveAndFixStale() {
        assertTrue(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = true,
                hasLocationFix = true,
                msSinceLastLiveFix = SahlCarSession.MID_DRIVE_STALL_NAV_MS + 1L,
                backupGpsActive = false
            )
        )
        assertTrue(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = false,
                hasLocationFix = true,
                msSinceLastLiveFix = SahlCarSession.MID_DRIVE_STALL_FREE_DRIVE_MS + 1L,
                backupGpsActive = false
            )
        )
        assertFalse(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = true,
                hasLocationFix = true,
                msSinceLastLiveFix = SahlCarSession.MID_DRIVE_STALL_NAV_MS,
                backupGpsActive = false
            )
        )
    }
}
