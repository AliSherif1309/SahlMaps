package com.sahl.maps.car

import android.app.Application
import android.graphics.Color
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CarColdStartV272Test {

    @Test
    fun shouldKeepBackupCarGpsActive_staysTrueUntilServiceRunningWithFreshFix() {
        // Service not running: must stay active even if a recent fix exists
        assertTrue(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = false,
                hasLocationFix = true,
                msSinceLastFix = 500L
            )
        )
        assertTrue(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = false,
                hasLocationFix = false,
                msSinceLastFix = Long.MAX_VALUE
            )
        )

        // Service running but no fix yet: keep backup active
        assertTrue(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = true,
                hasLocationFix = false,
                msSinceLastFix = 0L
            )
        )

        // Service running with stale fix: keep backup active
        assertTrue(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = true,
                hasLocationFix = true,
                msSinceLastFix = SahlCarSession.BACKUP_GPS_STALE_FIX_MS + 1L
            )
        )

        // Service running with fresh fix (boundary and below): safe to release backup GPS
        assertFalse(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = true,
                hasLocationFix = true,
                msSinceLastFix = SahlCarSession.BACKUP_GPS_STALE_FIX_MS
            )
        )
        assertFalse(
            SahlCarSession.shouldKeepBackupCarGpsActive(
                serviceRunning = true,
                hasLocationFix = true,
                msSinceLastFix = 1_200L
            )
        )
    }

    @Test
    fun resolveSurfaceLandColor_matchesPaletteAndNeverUsesWhite() {
        for (contrast in MapsPrefs.DarkMapContrast.entries) {
            val darkColor = CarMapSurfaceRenderer.resolveSurfaceLandColor(
                useDark = true,
                darkContrast = contrast
            )
            val expectedDark = Color.parseColor(SahlMapStyles.paletteFor(true, contrast).land)
            assertEquals(expectedDark, darkColor)
            assertNotEquals(Color.WHITE, darkColor)
            assertTrue(
                "Dark Doha Dusk surface background must have low brightness for $contrast",
                Color.red(darkColor) < 80 && Color.green(darkColor) < 80 && Color.blue(darkColor) < 80
            )
        }

        val lightColor = CarMapSurfaceRenderer.resolveSurfaceLandColor(
            useDark = false,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED
        )
        val expectedLight = Color.parseColor(
            SahlMapStyles.paletteFor(false, MapsPrefs.DarkMapContrast.BALANCED).land
        )
        assertEquals(expectedLight, lightColor)
        assertNotEquals(Color.WHITE, lightColor)
    }

    @Test
    fun carStyleKeyAndReloadDedupe_skipsOnlyMatchingLoadedStyle() {
        val baseKey = CarMapSurfaceRenderer.buildCarStyleKey(
            useDark = true,
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC.name,
            showTraffic = true,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS.name,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED.name,
            tomtomApiKeyHash = 12345
        )
        val identicalKey = CarMapSurfaceRenderer.buildCarStyleKey(
            useDark = true,
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC.name,
            showTraffic = true,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS.name,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED.name,
            tomtomApiKeyHash = 12345
        )
        assertEquals(baseKey, identicalKey)
        assertTrue(CarMapSurfaceRenderer.shouldSkipStyleReload(identicalKey, baseKey, styleFullyLoaded = true))
        assertFalse(CarMapSurfaceRenderer.shouldSkipStyleReload(identicalKey, baseKey, styleFullyLoaded = false))
        assertFalse(CarMapSurfaceRenderer.shouldSkipStyleReload(identicalKey, lastStyleKey = "", styleFullyLoaded = true))

        val changedTheme = CarMapSurfaceRenderer.buildCarStyleKey(
            useDark = false,
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC.name,
            showTraffic = true,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS.name,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED.name,
            tomtomApiKeyHash = 12345
        )
        val changedTraffic = CarMapSurfaceRenderer.buildCarStyleKey(
            useDark = true,
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC.name,
            showTraffic = false,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS.name,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED.name,
            tomtomApiKeyHash = 12345
        )
        val changedKeyHash = CarMapSurfaceRenderer.buildCarStyleKey(
            useDark = true,
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC.name,
            showTraffic = true,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS.name,
            darkContrast = MapsPrefs.DarkMapContrast.BALANCED.name,
            tomtomApiKeyHash = 99999
        )
        assertFalse(CarMapSurfaceRenderer.shouldSkipStyleReload(changedTheme, baseKey, styleFullyLoaded = true))
        assertFalse(CarMapSurfaceRenderer.shouldSkipStyleReload(changedTraffic, baseKey, styleFullyLoaded = true))
        assertFalse(CarMapSurfaceRenderer.shouldSkipStyleReload(changedKeyHash, baseKey, styleFullyLoaded = true))
    }
}
