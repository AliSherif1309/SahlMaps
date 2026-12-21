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
        for (hex in listOf("#071813", "#07282A", "#0B241D", "#1B4B3E", "#235F4F", "#4F462E", "#061510", "#E5BC54")) {
            assertTrue("Missing Velvet-Emerald color $hex", json.contains(hex))
        }
        assertTrue("3D buildings should fade to dark-emerald opacity", json.contains("0.45"))
    }

    @Test
    fun style_hasSceneLightHeightGradedBuildingsAndLandTones() {
        val obj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DOHA_DUSK, false, "")
        )
        assertEquals("viewport", obj.getJSONObject("light").getString("anchor"))
        val ids = (0 until obj.getJSONArray("layers").length())
            .map { obj.getJSONArray("layers").getJSONObject(it).getString("id") }
        assertTrue(ids.containsAll(listOf("landuse-residential", "landuse-commercial", "landuse-civic")))
        val b3d = (0 until obj.getJSONArray("layers").length())
            .map { obj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "buildings-3d" }
        assertEquals(14, b3d.getInt("minzoom"))
        assertEquals("interpolate", b3d.getJSONObject("paint").getJSONArray("fill-extrusion-color").getString(0))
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

    @Test
    fun style_includesShorelineMotorwayCasingAndVerticalBuildingGradient() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = false,
            tomtomApiKey = ""
        )
        assertTrue(json.contains("\"water-shoreline\""))
        assertTrue(json.contains("\"road-motorway-casing\""))
        assertTrue(json.contains("\"fill-extrusion-vertical-gradient\":true"))
    }

    @Test
    fun flagshipCartography_includesTunnelsBridgesShieldsCenterlinesOneWayAndPoisInBothThemes() {
        val requiredIds = listOf(
            "waterway",
            "aeroway-area",
            "aeroway-runway",
            "road-tunnel-casing",
            "road-tunnel-fill",
            "road-bridge-shadow",
            "road-bridge-casing",
            "road-bridge-highway",
            "road-centerline-dashes",
            "road-oneway-arrows",
            "highway-shields",
            "poi-landmarks",
            "road-labels",
            "place-labels"
        )
        for (theme in listOf(SahlMapStyles.MapTheme.DOHA_DUSK, SahlMapStyles.MapTheme.DAYLIGHT_CREAM)) {
            val obj = JSONObject(SahlMapStyles.buildStyleJson(theme, showTraffic = false, tomtomApiKey = ""))
            val layers = obj.getJSONArray("layers")
            val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
            assertTrue("Missing flagship layers for $theme", ids.containsAll(requiredIds))
            assertTrue(ids.indexOf("road-tunnel-fill") < ids.indexOf("road-highway"))
            assertTrue(ids.indexOf("road-highway") < ids.indexOf("road-bridge-highway"))
            assertTrue(ids.indexOf("road-bridge-highway") < ids.indexOf("road-labels"))
        }
    }

    @Test
    fun tomtomMapsBaseStyle_usesTomTomTilesAndFallsBackWithoutKey() {
        val withKey = JSONObject(
            SahlMapStyles.buildStyleJson(
                theme = SahlMapStyles.MapTheme.DOHA_DUSK,
                showTraffic = true,
                tomtomApiKey = "tt-key-99",
                labelLanguage = MapsPrefs.LabelLanguage.ARABIC,
                mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
            )
        )
        assertEquals("Sahl TomTom Night", withKey.getString("name"))
        val sources = withKey.getJSONObject("sources")
        assertTrue(sources.has("tomtom-base"))
        assertTrue(sources.has("tomtom-traffic"))
        val url = sources.getJSONObject("tomtom-base").getJSONArray("tiles").getString(0)
        assertTrue(url.contains("api.tomtom.com/map/1/tile/basic/night"))
        assertTrue(url.contains("language=ar"))
        assertTrue(url.contains("key=tt-key-99"))

        val fallback = JSONObject(
            SahlMapStyles.buildStyleJson(
                theme = SahlMapStyles.MapTheme.DOHA_DUSK,
                showTraffic = false,
                tomtomApiKey = "",
                mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
            )
        )
        assertEquals("Sahl Doha Obsidian", fallback.getString("name"))
        assertTrue(fallback.getJSONObject("sources").has("openmaptiles"))
    }
}
