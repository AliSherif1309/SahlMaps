package com.sahl.maps.ui

import android.app.Application
import android.os.Build
import com.sahl.maps.data.DeviceSetupEvaluator
import com.sahl.maps.data.MapsPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UxAndSettingsPolishV228Test {

    @Test
    fun gentleRemembrance_isEnabledByDefaultAndPersistsItsToggle() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", android.content.Context.MODE_PRIVATE)
            .edit().remove("gentle_remembrance_enabled").commit()
        val prefs = MapsPrefs(ctx)
        assertTrue(prefs.gentleRemembranceEnabled)
        prefs.gentleRemembranceEnabled = false
        assertFalse(MapsPrefs(ctx).gentleRemembranceEnabled)
        prefs.gentleRemembranceEnabled = true
        assertTrue(MapsPrefs(ctx).gentleRemembranceEnabled)
    }

    @Test
    fun cameraIconScale_defaultsTo75PercentAndClampsAndSnapsTo5PercentSteps() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)

        // Default compact 75%
        assertEquals(0.75f, MapsPrefs.DEFAULT_CAMERA_ICON_SCALE, 0.0001f)
        assertEquals(0.75f, prefs.cameraIconScale, 0.0001f)
        assertEquals(75, MapsPrefs.cameraIconScaleToPercent(prefs.cameraIconScale))

        // Clamp below minimum (0.60f)
        prefs.cameraIconScale = 0.25f
        assertEquals(0.60f, prefs.cameraIconScale, 0.0001f)
        assertEquals(60, MapsPrefs.cameraIconScaleToPercent(prefs.cameraIconScale))

        // Clamp above maximum (1.30f)
        prefs.cameraIconScale = 2.00f
        assertEquals(1.30f, prefs.cameraIconScale, 0.0001f)
        assertEquals(130, MapsPrefs.cameraIconScaleToPercent(prefs.cameraIconScale))

        // Non-finite falls back to default 0.75f
        assertEquals(0.75f, MapsPrefs.clampCameraIconScale(Float.NaN), 0.0001f)
        assertEquals(0.75f, MapsPrefs.clampCameraIconScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.75f, MapsPrefs.clampCameraIconScale(Float.NEGATIVE_INFINITY), 0.0001f)

        // Snapping to 0.05f steps
        assertEquals(0.75f, MapsPrefs.clampCameraIconScale(0.77f), 0.0001f)
        assertEquals(0.80f, MapsPrefs.clampCameraIconScale(0.78f), 0.0001f)
        assertEquals(1.00f, MapsPrefs.clampCameraIconScale(1.01f), 0.0001f)

        // Persists across instances
        prefs.cameraIconScale = 1.15f
        assertEquals(1.15f, MapsPrefs(ctx).cameraIconScale, 0.0001f)
        assertEquals(115, MapsPrefs.cameraIconScaleToPercent(MapsPrefs(ctx).cameraIconScale))
    }

    @Test
    fun mapRouteRenderer_cameraIconZoomStopsScaleProportionally() {
        val compactStops = MapRouteRenderer.cameraIconZoomStops(0.75f)
        val fullStops = MapRouteRenderer.cameraIconZoomStops(1.00f)
        val largeStops = MapRouteRenderer.cameraIconZoomStops(1.30f)

        assertEquals(MapRouteRenderer.CAMERA_BASE_ZOOM_STOPS.size, compactStops.size)
        for (i in MapRouteRenderer.CAMERA_BASE_ZOOM_STOPS.indices) {
            val (z, base) = MapRouteRenderer.CAMERA_BASE_ZOOM_STOPS[i]
            assertEquals(z, compactStops[i].first)
            assertEquals(base * 0.75f, compactStops[i].second, 0.0001f)
            assertEquals(base, fullStops[i].second, 0.0001f)
            assertEquals(base * 1.30f, largeStops[i].second, 0.0001f)
        }

        // Out-of-bounds scale is clamped inside cameraIconZoomStops
        val clampedLow = MapRouteRenderer.cameraIconZoomStops(0.10f)
        assertEquals(MapRouteRenderer.CAMERA_BASE_ZOOM_STOPS.first().second * 0.60f, clampedLow.first().second, 0.0001f)
    }

    @Test
    fun deviceSetupEvaluator_allReadyOnAndroid14() {
        val snap = DeviceSetupEvaluator.evaluate(
            gpsServicesEnabled = true,
            fineLocationGranted = true,
            backgroundLocationGranted = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            notificationsEnabled = true,
            postNotificationsGranted = true,
            batteryOptimizationIgnored = true,
            ttsReady = true
        )
        assertTrue(snap.allReady)
        assertEquals(5, snap.readyCount)
        assertEquals(5, snap.totalCount)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.gpsState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.locationPermissionState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.notificationsState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.batteryOptimizationState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.ttsState)
        assertFalse(snap.needsBackgroundLocationOnly)
    }

    @Test
    fun deviceSetupEvaluator_flagsBackgroundLocationOnlyOnApi29Plus() {
        val snap = DeviceSetupEvaluator.evaluate(
            gpsServicesEnabled = true,
            fineLocationGranted = true,
            backgroundLocationGranted = false,
            sdkInt = Build.VERSION_CODES.Q,
            notificationsEnabled = true,
            postNotificationsGranted = false, // ignored below API 33
            batteryOptimizationIgnored = false,
            ttsReady = false
        )
        assertFalse(snap.allReady)
        assertEquals(2, snap.readyCount) // GPS + Notifications
        assertEquals(DeviceSetupEvaluator.ItemState.ACTION_NEEDED, snap.locationPermissionState)
        assertTrue(snap.needsBackgroundLocationOnly)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, snap.notificationsState)
        assertEquals(DeviceSetupEvaluator.ItemState.ACTION_NEEDED, snap.batteryOptimizationState)
        assertEquals(DeviceSetupEvaluator.ItemState.ACTION_NEEDED, snap.ttsState)
    }

    @Test
    fun deviceSetupEvaluator_requiresPostNotificationsOnAndroid13PlusAndNotBelow() {
        val api33Denied = DeviceSetupEvaluator.evaluate(
            gpsServicesEnabled = true,
            fineLocationGranted = true,
            backgroundLocationGranted = true,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            notificationsEnabled = true,
            postNotificationsGranted = false,
            batteryOptimizationIgnored = true,
            ttsReady = true
        )
        assertEquals(DeviceSetupEvaluator.ItemState.ACTION_NEEDED, api33Denied.notificationsState)
        assertEquals(4, api33Denied.readyCount)

        val api28NoBgRequired = DeviceSetupEvaluator.evaluate(
            gpsServicesEnabled = false,
            fineLocationGranted = true,
            backgroundLocationGranted = false,
            sdkInt = Build.VERSION_CODES.P,
            notificationsEnabled = true,
            postNotificationsGranted = false,
            batteryOptimizationIgnored = true,
            ttsReady = true
        )
        assertEquals(DeviceSetupEvaluator.ItemState.ACTION_NEEDED, api28NoBgRequired.gpsState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, api28NoBgRequired.locationPermissionState)
        assertEquals(DeviceSetupEvaluator.ItemState.READY, api28NoBgRequired.notificationsState)
        assertEquals(4, api28NoBgRequired.readyCount)
    }

    @Test
    fun activityMainXml_compactSimStopIconAndNonOccludedGpsBanner() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(File("src/main/res/layout/activity_main.xml"))
        val nodes = doc.getElementsByTagName("*")
        val byId = mutableMapOf<String, Element>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val id = el.getAttribute("android:id")
            if (id.isNotBlank()) byId[id.substringAfter("/")] = el
        }

        // Compact icon-only simulation stop button (44dp..48dp, zero text, localized contentDescription)
        val simStopBtn = byId.getValue("btnSimPill")
        assertEquals("ImageButton", simStopBtn.tagName)
        assertEquals("46dp", simStopBtn.getAttribute("android:layout_width"))
        assertEquals("46dp", simStopBtn.getAttribute("android:layout_height"))
        assertEquals("", simStopBtn.getAttribute("android:text"))
        assertEquals("@string/sim_stop_desc", simStopBtn.getAttribute("android:contentDescription"))
        assertEquals(
            "bottomStartHudGroup",
            (simStopBtn.parentNode as Element).getAttribute("android:id").substringAfter("/")
        )

        // GPS-off floating banner lives in topOverlayContainer (never occluded by bottom sheet)
        val gpsBanner = byId.getValue("gpsOffBannerCard")
        assertNotNull(gpsBanner)
        assertEquals(
            "topOverlayContainer",
            (gpsBanner.parentNode as Element).getAttribute("android:id").substringAfter("/")
        )
        val enableBtn = byId.getValue("btnEnableGps")
        assertNotNull(enableBtn)
        assertEquals("@string/gps_off_action", enableBtn.getAttribute("android:text"))
    }
}
