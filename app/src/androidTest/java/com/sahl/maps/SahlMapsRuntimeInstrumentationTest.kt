package com.sahl.maps

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sahl.maps.car.SahlCarAppService
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.nav.NavigationService
import com.sahl.maps.ui.CompositeTouchDelegate
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SahlMapsRuntimeInstrumentationTest {

    private fun targetContext(): Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    private fun localizedResources(locale: Locale): android.content.res.Resources {
        val base = targetContext()
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config).resources
    }

    @Test
    fun encryptedSharedPreferencesWorkAndNeverLeakPlaintext() {
        val context = targetContext()
        val prefs = MapsPrefs(context)
        assertTrue(
            "Android Keystore EncryptedSharedPreferences must be available on device/emulator",
            prefs.isSecureStorageAvailable
        )

        val originalKey = prefs.customTomtomApiKey
        val sentinel = "instr_test_sentinel_key_9f8e7d6c"
        try {
            prefs.customTomtomApiKey = sentinel
            assertEquals(sentinel, prefs.customTomtomApiKey)

            val plainPrefs = context.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)
            assertFalse(
                "Plaintext sahl_maps_prefs must never contain tomtom_api_key",
                plainPrefs.contains("tomtom_api_key")
            )
            assertFalse(
                "Plaintext sahl_maps_prefs must never contain google_places_api_key",
                plainPrefs.contains("google_places_api_key")
            )
            val allPlainValues = plainPrefs.all.values.joinToString("|") { it?.toString().orEmpty() }
            assertFalse(
                "Sentinel secret must never appear in plaintext sahl_maps_prefs",
                allPlainValues.contains(sentinel)
            )
        } finally {
            prefs.customTomtomApiKey = originalKey
        }
        assertEquals(originalKey, prefs.customTomtomApiKey)
    }

    @Test
    fun allPluralsFormatCleanlyInEnglishAndArabicWithRtl() {
        val enRes = localizedResources(Locale.ENGLISH)
        val arRes = localizedResources(Locale("ar"))

        assertEquals(
            "Arabic configuration context must resolve to RTL layout direction",
            View.LAYOUT_DIRECTION_RTL,
            arRes.configuration.layoutDirection
        )

        val enCounts = listOf(1, 2, 5)
        val arCounts = listOf(0, 1, 2, 3, 11, 100)

        data class PluralCase(
            val name: String,
            val resId: Int,
            val formatter: (android.content.res.Resources, Int) -> String
        )

        val cases = listOf(
            PluralCase("speed_alert_spoken", R.plurals.speed_alert_spoken) { r, n ->
                r.getQuantityString(R.plurals.speed_alert_spoken, n, n)
            },
            PluralCase("report_ahead_spoken", R.plurals.report_ahead_spoken) { r, n ->
                r.getQuantityString(R.plurals.report_ahead_spoken, n, "Hazard", n)
            },
            PluralCase("offline_area_too_large_fmt", R.plurals.offline_area_too_large_fmt) { r, n ->
                r.getQuantityString(R.plurals.offline_area_too_large_fmt, n, n)
            },
            PluralCase("offline_total_storage_fmt", R.plurals.offline_total_storage_fmt) { r, n ->
                r.getQuantityString(R.plurals.offline_total_storage_fmt, n, 12.5, n)
            },
            PluralCase("camera_ahead_spoken", R.plurals.camera_ahead_spoken) { r, n ->
                r.getQuantityString(R.plurals.camera_ahead_spoken, n, "Speed camera", n)
            },
            PluralCase("settings_cameras_refreshed_fmt", R.plurals.settings_cameras_refreshed_fmt) { r, n ->
                r.getQuantityString(R.plurals.settings_cameras_refreshed_fmt, n, n)
            },
            PluralCase("settings_cameras_import_report_fmt", R.plurals.settings_cameras_import_report_fmt) { r, n ->
                r.getQuantityString(R.plurals.settings_cameras_import_report_fmt, n, "OSM", 4, 5, n)
            },
            PluralCase("settings_setup_summary_ready_fmt", R.plurals.settings_setup_summary_ready_fmt) { r, n ->
                r.getQuantityString(R.plurals.settings_setup_summary_ready_fmt, n, n, 5)
            },
            PluralCase("car_list_count_many_fmt", R.plurals.car_list_count_many_fmt) { r, n ->
                r.getQuantityString(R.plurals.car_list_count_many_fmt, n, n)
            },
            PluralCase("takeout_import_summary_fmt", R.plurals.takeout_import_summary_fmt) { r, n ->
                r.getQuantityString(R.plurals.takeout_import_summary_fmt, n, 7, n)
            },
            PluralCase("takeout_import_summary_unresolved_fmt", R.plurals.takeout_import_summary_unresolved_fmt) { r, n ->
                r.getQuantityString(R.plurals.takeout_import_summary_unresolved_fmt, n, 7, n, 1)
            },
            PluralCase("place_details_reviews_fmt", R.plurals.place_details_reviews_fmt) { r, n ->
                r.getQuantityString(R.plurals.place_details_reviews_fmt, n, n)
            },
            PluralCase("jam_ahead_spoken", R.plurals.jam_ahead_spoken) { r, n ->
                r.getQuantityString(R.plurals.jam_ahead_spoken, n, "500 m", n)
            }
        )

        assertEquals("Expected all 13 plural resources", 13, cases.size)

        for (case in cases) {
            for (n in enCounts) {
                val formatted = case.formatter(enRes, n)
                assertTrue("EN ${case.name}($n) must not be blank", formatted.isNotBlank())
                assertFalse("EN ${case.name}($n) must not leave unformatted placeholders: $formatted", formatted.contains("%1\$"))
            }
            for (n in arCounts) {
                val formatted = case.formatter(arRes, n)
                assertTrue("AR ${case.name}($n) must not be blank", formatted.isNotBlank())
                assertFalse("AR ${case.name}($n) must not leave unformatted placeholders: $formatted", formatted.contains("%1\$"))
            }
        }

        // Verify Arabic ICU distinguishes dual/few/many/other on real Android Resources
        val arReview1 = arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 1, 1)
        val arReview2 = arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 2, 2)
        val arReview3 = arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 3, 3)
        val arReview11 = arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 11, 11)
        val arReview100 = arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 100, 100)
        assertTrue(
            "Arabic plurals must differentiate forms across 1/2/3/11/100: [$arReview1 | $arReview2 | $arReview3 | $arReview11 | $arReview100]",
            setOf(arReview1, arReview2, arReview3, arReview11, arReview100).size >= 3
        )
    }

    @Test
    fun settingsActivityLaunchesResumesAndFinishesCleanly() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull("SettingsActivity content container must exist", content)
                assertTrue(
                    "SettingsActivity must inflate/attach child views",
                    content.childCount > 0
                )
                assertFalse("SettingsActivity must not be finishing on launch", activity.isFinishing)
            }
        }
    }

    @Test
    fun mainActivityLaunchesWithKeyViewsAndCompositeTouchDelegate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // On a fresh device without pre-granted location permission, Android's system
            // permission prompt overlays MainActivity and transitions it to STARTED.
            assertTrue(
                "MainActivity must reach at least STARTED (was ${scenario.state})",
                scenario.state.isAtLeast(Lifecycle.State.STARTED)
            )
            scenario.onActivity { activity ->
                val requiredIds = listOf(
                    R.id.btnSettings,
                    R.id.btnMapLayers,
                    R.id.btnTraffic,
                    R.id.btnVoice,
                    R.id.btnVoiceSearch,
                    R.id.btnClearSearch,
                    R.id.btnSearchOverlayBack
                )
                for (id in requiredIds) {
                    val view = activity.findViewById<View>(id)
                    assertNotNull("MainActivity view $id must exist", view)
                }

                val compactControls = listOf(
                    R.id.btnSettings,
                    R.id.btnMapLayers,
                    R.id.btnTraffic,
                    R.id.btnVoice,
                    R.id.btnVoiceSearch,
                    R.id.btnClearSearch
                ).map { activity.findViewById<View>(it) }

                var compositeDelegateCount = 0
                val seenParents = mutableSetOf<View>()
                for (control in compactControls) {
                    val parent = control.parent as? View ?: continue
                    if (seenParents.add(parent) && parent.touchDelegate is CompositeTouchDelegate) {
                        compositeDelegateCount++
                    }
                }
                assertTrue(
                    "At least one MainActivity compact button parent must attach CompositeTouchDelegate",
                    compositeDelegateCount > 0
                )
            }
        }
    }

    @Test
    fun serviceMetadataAndOfflineRegionManagerResolveCorrectly() {
        val context = targetContext()
        val pm = context.packageManager

        val navServiceInfo = pm.getServiceInfo(
            ComponentName(context, NavigationService::class.java),
            PackageManager.GET_META_DATA
        )
        assertFalse("NavigationService must not be exported", navServiceInfo.exported)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertTrue(
                "NavigationService must declare foregroundServiceType=location",
                (navServiceInfo.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) != 0
            )
        }

        val carServiceInfo = pm.getServiceInfo(
            ComponentName(context, SahlCarAppService::class.java),
            PackageManager.GET_META_DATA
        )
        assertTrue("SahlCarAppService must be exported for Android Auto", carServiceInfo.exported)

        val prefs = MapsPrefs(context)
        val styleUrl = OfflineRegionManager.resolveOfflineStyleUrl(prefs, isDark = false)
        assertEquals(OfflineRegionManager.DEFAULT_STYLE_URL, styleUrl)
        assertTrue("Offline style URL must use HTTPS", styleUrl.startsWith("https://"))

        val doha = GeoPoint(25.2854, 51.5310)
        val bounds = OfflineRegionManager.boundsAround(doha, radiusKm = 15.0)
        assertTrue("North lat must exceed center", bounds.latitudeNorth > doha.lat)
        assertTrue("South lat must be below center", bounds.latitudeSouth < doha.lat)
        assertTrue("East lon must exceed center", bounds.longitudeEast > doha.lon)
        assertTrue("West lon must be below center", bounds.longitudeWest < doha.lon)

        val tileCount = OfflineRegionManager.estimateTileCount(bounds, 9, 14)
        assertTrue("Estimated tile count must be positive", tileCount > 0L)
        assertTrue(
            "15km Doha region must fit within MAX_TILES_PER_REGION ($tileCount)",
            OfflineRegionManager.isWithinTileLimit(
                north = bounds.latitudeNorth,
                south = bounds.latitudeSouth,
                east = bounds.longitudeEast,
                west = bounds.longitudeWest,
                minZoom = 9,
                maxZoom = 14
            )
        )

        val corridor = OfflineRegionManager.buildRouteCorridorBounds(
            listOf(GeoPoint(25.2854, 51.5310), GeoPoint(25.3548, 51.1839))
        )
        assertNotNull("Route corridor bounds must resolve for valid points", corridor)
    }
}
