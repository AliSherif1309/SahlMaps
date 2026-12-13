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
        assertEquals("Sahl Doha Dusk", obj.getString("name"))
        val sources = obj.getJSONObject("sources")
        assertTrue(sources.has("openmaptiles"))
        assertTrue(sources.has("tomtom-traffic"))
        assertTrue(json.contains("test-key-123"))
        assertTrue(json.contains("\"fill-extrusion\""))
        assertTrue(json.contains("\"exponential\""))
        assertTrue(json.contains("\"road-minor-casing\""))
        assertTrue(json.contains("\"symbol-spacing\""))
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
