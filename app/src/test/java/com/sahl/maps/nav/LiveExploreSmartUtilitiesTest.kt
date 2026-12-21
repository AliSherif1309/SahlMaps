package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.SavedPlacesStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LiveExploreSmartUtilitiesTest {

    @Test
    fun trafficRasterLayerPlacedAboveRoadFillsAndBelowLabels() {
        val styleJson = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            labelLanguage = MapsPrefs.LabelLanguage.AUTO,
            showTraffic = true,
            tomtomApiKey = "test-key",
            systemDarkMode = true
        )
        val root = JSONObject(styleJson)
        val layers = root.getJSONArray("layers")
        var trafficIdx = -1
        var lastRoadFillIdx = -1
        var firstLabelIdx = -1
        var trafficOpacity = -1.0

        for (i in 0 until layers.length()) {
            val layer = layers.getJSONObject(i)
            val id = layer.getString("id")
            if (id == "tomtom-traffic-layer") {
                trafficIdx = i
                trafficOpacity = layer.getJSONObject("paint").getDouble("raster-opacity")
            }
            if (id.startsWith("road-") && !id.contains("label") && !id.contains("oneway") && !id.contains("shield")) {
                lastRoadFillIdx = i
            }
            if (firstLabelIdx == -1 && (id == "poi-landmarks" || id.contains("label"))) {
                firstLabelIdx = i
            }
        }

        assertTrue("Expected tomtom-traffic-layer to be present", trafficIdx >= 0)
        assertTrue("Expected traffic layer above road fills ($trafficIdx > $lastRoadFillIdx)", trafficIdx > lastRoadFillIdx)
        assertTrue("Expected traffic layer below labels ($trafficIdx < $firstLabelIdx)", trafficIdx < firstLabelIdx)
        assertEquals(0.88, trafficOpacity, 0.01)
    }

    @Test
    fun commutePeekLimiterRespectsTenMinuteCooldown() {
        val limiter = CommutePeekLimiter()
        val t0 = 1_700_000_000_000L
        assertTrue(limiter.shouldFetch(t0))

        limiter.markFetched(t0)
        assertFalse(limiter.shouldFetch(t0 + 60_000L))
        assertFalse(limiter.shouldFetch(t0 + 9L * 60L * 1000L + 59_000L))
        assertTrue(limiter.shouldFetch(t0 + 10L * 60L * 1000L))

        limiter.reset()
        assertTrue(limiter.shouldFetch(t0))
    }

    @Test
    fun shareEtaFormatterProducesLocalizedEnAndArWithMapLink() {
        val en = ShareEtaFormatter.format(
            isArabic = false,
            destName = "Hamad Hospital",
            arrivalClock = "14:25",
            remainingSeconds = 18 * 60,
            lat = 25.291234,
            lon = 51.502345
        )
        assertTrue(en.contains("Hamad Hospital"))
        assertTrue(en.contains("14:25"))
        assertTrue(en.contains("18 min"))
        assertTrue(en.contains("https://maps.google.com/?q=25.291234,51.502345"))

        val ar = ShareEtaFormatter.format(
            isArabic = true,
            destName = "مستشفى حمد",
            arrivalClock = "14:25",
            remainingSeconds = 18 * 60,
            lat = 25.291234,
            lon = 51.502345
        )
        assertTrue(ar.contains("مستشفى حمد"))
        assertTrue(ar.contains("14:25"))
        assertTrue(ar.contains("18 دقيقة"))
        assertTrue(ar.contains("https://maps.google.com/?q=25.291234,51.502345"))
    }

    @Test
    fun autoSaveParkingDefaultTrueAndNotePersists() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        assertTrue(prefs.autoSaveParkingOnCarDisconnect)
        prefs.autoSaveParkingOnCarDisconnect = false
        assertFalse(prefs.autoSaveParkingOnCarDisconnect)

        val store = SavedPlacesStore(ctx)
        store.parkedCar = ParkedCar(
            point = GeoPoint(25.2854, 51.5310),
            savedAtMillis = 1_700_000_000_000L,
            address = "Doha Mall",
            note = "P2 - B4"
        )
        val loaded = store.parkedCar
        assertNotNull(loaded)
        assertEquals("P2 - B4", loaded!!.note)
        assertEquals("Doha Mall", loaded.address)
    }
}
