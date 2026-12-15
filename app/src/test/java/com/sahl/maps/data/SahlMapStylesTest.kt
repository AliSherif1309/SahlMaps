package com.sahl.maps.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SahlMapStylesTest {

    @Test
    fun dohaDuskStyle_includesTomTomTrafficZoomInterpolationAnd3DBuildings() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = true,
            tomtomApiKey = "test-key-123"
        )
        val obj = JSONObject(json)
        assertEquals(8, obj.getInt("version"))
        assertEquals("Sahl Doha Obsidian", obj.getString("name"))
        val sources = obj.getJSONObject("sources")
        assertTrue(sources.has("openmaptiles"))
        assertTrue(sources.has("tomtom-traffic"))
        assertTrue(json.contains("test-key-123"))
        assertTrue(json.contains("\"fill-extrusion\""))
        assertTrue(json.contains("\"exponential\""))
        assertTrue(json.contains("\"road-minor-casing\""))
        assertTrue(json.contains("\"road-secondary\""))
        assertTrue(json.contains("\"road-primary\""))
        assertTrue(json.contains("\"symbol-spacing\""))
        for (hex in listOf("#161E29", "#0D2438", "#142B24", "#212D3D", "#2A3749", "#35465C", "#425773", "#526C8F", "#0C1219")) {
            assertTrue("Missing Doha Obsidian color $hex", json.contains(hex))
        }
    }

    @Test
    fun daylightCreamStyle_remainsCrispAndHarmonious() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = false,
            tomtomApiKey = ""
        )
        val obj = JSONObject(json)
        assertEquals("Sahl Daylight Cream", obj.getString("name"))
        assertTrue(json.contains("#F4F1E8"))
    }

    @Test
    fun autoTheme_resolvesBySystemDarkModeOrSunsetHour() {
        assertEquals(
            SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            SahlMapStyles.resolveTheme(SahlMapStyles.MapTheme.AUTO, systemDarkMode = false, hourOfDay = 12)
        )
        assertEquals(
            SahlMapStyles.MapTheme.DOHA_DUSK,
            SahlMapStyles.resolveTheme(SahlMapStyles.MapTheme.AUTO, systemDarkMode = false, hourOfDay = 20)
        )
        assertEquals(
            SahlMapStyles.MapTheme.DOHA_DUSK,
            SahlMapStyles.resolveTheme(SahlMapStyles.MapTheme.AUTO, systemDarkMode = true, hourOfDay = 12)
        )
    }

    @Test
    fun arabicLabelLanguage_usesNameArCoalesceExpression() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = false,
            tomtomApiKey = "",
            labelLanguage = MapsPrefs.LabelLanguage.ARABIC
        )
        assertTrue(json.contains("\"name:ar\""))
    }
}
