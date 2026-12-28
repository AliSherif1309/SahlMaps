package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.car.SahlCarSession
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SavedPlacesStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackgroundReliabilityAuditFixTest {

    @Test
    fun watchdog_neverResetsGnssWhenStationaryInFreeDrive() {
        // Stationary free-drive (5m minDistance): must never tear down/re-register GNSS
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = 5_000L
            )
        )
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = 300_000L
            )
        )

        // Free-drive moving (1m minDistance): tolerates brief traffic-light stops (< 20s)
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.MOVING,
                staleMs = 15_000L
            )
        )
        assertTrue(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = true,
                isNavigating = false,
                currentProfile = GpsThrottle.MOVING,
                staleMs = 25_000L
            )
        )

        // Active navigation (minDistance = 0f): fast 4s stall recovery remains active
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = false,
                isNavigating = true,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = 3_500L
            )
        )
        assertTrue(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = false,
                isNavigating = true,
                currentProfile = GpsThrottle.STATIONARY,
                staleMs = 4_500L
            )
        )

        // Idle (neither AA nor navigating): never resets
        assertFalse(
            NavigationService.shouldWatchdogReregisterLocation(
                isCarSessionActive = false,
                isNavigating = false,
                currentProfile = GpsThrottle.MOVING,
                staleMs = 60_000L
            )
        )
    }

    @Test
    fun pocketAutoStop_triggersOnlyWhenDisconnectedBackgroundedAndStationaryForTimeout() {
        // Connected to AA -> never auto-stop
        assertFalse(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = true,
                isPhoneUiForeground = false,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS + 10_000L
            )
        )
        // Phone UI open -> never auto-stop
        assertFalse(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = false,
                isPhoneUiForeground = true,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS + 10_000L
            )
        )
        // Below 10 min timeout -> do not auto-stop yet
        assertFalse(
            NavigationService.shouldAutoStopPocketNavigation(
                isCarSessionActive = false,
                isPhoneUiForeground = false,
                isNavigating = true,
                isSimulating = false,
                stationaryInPocketMs = NavigationService.POCKET_AUTO_STOP_MS - 1_000L
            )
        )
        // AA disconnected, phone UI closed, stationary >= 10 min -> auto-stop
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

    @Test
    fun backupCarGps_skippedWhenNavigationServiceHealthyWithFreshFix() {
        assertFalse(
            SahlCarSession.shouldUseBackupCarGps(
                serviceRunning = true,
                hasLocationFix = true,
                msSinceLastFix = 1_500L
            )
        )
        assertTrue(
            SahlCarSession.shouldUseBackupCarGps(
                serviceRunning = false,
                hasLocationFix = true,
                msSinceLastFix = 1_500L
            )
        )
        assertTrue(
            SahlCarSession.shouldUseBackupCarGps(
                serviceRunning = true,
                hasLocationFix = false,
                msSinceLastFix = 1_500L
            )
        )
        assertTrue(
            SahlCarSession.shouldUseBackupCarGps(
                serviceRunning = true,
                hasLocationFix = true,
                msSinceLastFix = SahlCarSession.BACKUP_GPS_STALE_FIX_MS + 1_000L
            )
        )
    }

    @Test
    fun cameraCorridor_slicesByDistanceMetersOnDensePolylineBeyond40Vertices() {
        val origin = GeoPoint(25.2800, 51.5300)
        // Dense polyline: 160 points spaced 5m apart (~800m total). Old +40 vertex slice only covered ~200m!
        val denseRoute = (0..160).map { i -> GeoMath.projectPoint(origin, 0.0, i * 5.0) }
        val camPos = GeoMath.projectPoint(origin, 0.0, 550.0)
        val cam550m = CameraPin("dense_550", CameraType.SPEED, camPos.lat, camPos.lon, bearingDeg = 0f)

        val slice = CameraAlertEngine.sliceUpcomingRouteByDistance(denseRoute, 0, 700.0)
        assertNotNull(slice)
        assertTrue("Dense polyline slice should exceed 40 vertices to cover 700m", slice!!.size > 120)

        // At 90 km/h (600m lead), camera at 550m ahead must be detected on the dense route
        val detected = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam550m),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 90f,
            routePoints = denseRoute,
            traversedPointIndex = 0,
            accuracyMeters = 6f
        )
        assertNotNull(detected)
        assertEquals("dense_550", detected!!.camera.id)
    }

    @Test
    fun freeDriveRedLightCamera_suppressedInUnderpassWhenAccuracyDegraded() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx).apply { speedAlertsEnabled = true }
        val store = CameraStore(ctx)
        val origin = GeoPoint(25.2800, 51.5300)
        val camPt = GeoMath.projectPoint(origin, 0.0, 200.0)
        store.saveCustomCamera(CameraType.RED_LIGHT, camPt, bearingDeg = 0f, label = "Underpass Test")

        val engine = NavigationEngine(
            ctx,
            prefs,
            SavedPlacesStore(ctx),
            enableVoice = false,
            cameraStore = store
        )

        // Degraded GPS accuracy (> 28m, e.g. Doha underpass) in free-drive must suppress RED_LIGHT alert
        engine.onLocationUpdate(
            point = origin,
            bearingDeg = 0f,
            speedMps = 15f, // 54 km/h
            accuracyMeters = 35f,
            hasBearing = true,
            fixElapsedNanos = 1_000_000_000L
        )
        assertNull(engine.state.value.upcomingCamera)

        // Clean GPS accuracy (8m) in free-drive detects the same approaching RED_LIGHT camera
        engine.onLocationUpdate(
            point = GeoMath.projectPoint(origin, 0.0, 10.0),
            bearingDeg = 0f,
            speedMps = 15f,
            accuracyMeters = 8f,
            hasBearing = true,
            fixElapsedNanos = 2_000_000_000L
        )
        assertNotNull(engine.state.value.upcomingCamera)
        assertEquals(CameraType.RED_LIGHT, engine.state.value.upcomingCamera?.type)
    }

    @Test
    fun carCameraAlertDedupe_showsOncePerCameraAcrossCountdownBuckets() {
        val sig1 = CarNavigationScreen.cameraAlertSignature("cam_1")
        assertTrue(CarNavigationScreen.shouldShowCameraAlert("cam_1", lastShownSig = null))
        // Repeated distance ticks for the same camera must not re-trigger showAlert
        assertFalse(CarNavigationScreen.shouldShowCameraAlert("cam_1", lastShownSig = sig1))
        // A different approaching camera triggers a fresh alert
        assertTrue(CarNavigationScreen.shouldShowCameraAlert("cam_2", lastShownSig = sig1))
        // Passing cam_1 clears lastShownSig; encountering it later can trigger again
        assertTrue(CarNavigationScreen.shouldShowCameraAlert("cam_1", lastShownSig = null))
    }
    @Test
    fun gpsWatchdogHeartbeat_requiresFreshQualityAcceptedFix() {
        val nowElapsedNanos = 100_000_000_000L
        val nowMs = 100_000L

        assertTrue(
            GpsFilter.shouldAcceptServiceFix(
                fixElapsedNanos = nowElapsedNanos - 1_000_000_000L,
                nowElapsedNanos = nowElapsedNanos,
                isGpsProvider = true,
                accuracyMeters = 8f,
                timestampMs = nowMs,
                lastGpsFixMs = 0L
            )
        )
        assertFalse(
            GpsFilter.shouldAcceptServiceFix(
                fixElapsedNanos = nowElapsedNanos - 15_000_000_001L,
                nowElapsedNanos = nowElapsedNanos,
                isGpsProvider = true,
                accuracyMeters = 8f,
                timestampMs = nowMs,
                lastGpsFixMs = 0L
            )
        )
        assertFalse(
            GpsFilter.shouldAcceptServiceFix(
                fixElapsedNanos = nowElapsedNanos + 1L,
                nowElapsedNanos = nowElapsedNanos,
                isGpsProvider = true,
                accuracyMeters = 8f,
                timestampMs = nowMs,
                lastGpsFixMs = 0L
            )
        )
        // A fresh timestamp with rejected accuracy must not refresh the watchdog either.
        assertFalse(
            GpsFilter.shouldAcceptServiceFix(
                fixElapsedNanos = nowElapsedNanos,
                nowElapsedNanos = nowElapsedNanos,
                isGpsProvider = true,
                accuracyMeters = 121f,
                timestampMs = nowMs,
                lastGpsFixMs = 0L,
                hasPriorFix = false
            )
        )
    }

}