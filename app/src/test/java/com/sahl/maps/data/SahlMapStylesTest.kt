package com.sahl.maps.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SahlMapStylesTest {

    @Test
    fun dohaDuskStyle_includesTomTomTrafficLayerWhenEnabledWithKey() {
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
    }

    @Test
    fun daylightCreamStyle_omitsTrafficLayerWhenDisabledOrNoKey() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = true,
            tomtomApiKey = ""
        )
        val obj = JSONObject(json)
        assertEquals("Sahl Daylight Cream", obj.getString("name"))
        assertFalse(obj.getJSONObject("sources").has("tomtom-traffic"))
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
