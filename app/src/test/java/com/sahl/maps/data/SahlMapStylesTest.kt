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
        for (hex in listOf("#F2F5F3", "#DCEBE1", "#B7DCE8", "#E1E7E4", "#FFFFFF", "#3A524C", "#6E827C", "#10241E")) {
            assertTrue("Missing high-contrast Daylight color $hex", json.contains(hex))
        }
        val roadLabels = (0 until obj.getJSONArray("layers").length())
            .map { obj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "road-labels" }
        assertEquals(2.0, roadLabels.getJSONObject("paint").getDouble("text-halo-width"), 0.01)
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

    @Test
    fun tomtomMapsDayStyle_usesMainTilesAndMatteLightBackground() {
        val dayJson = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = true,
            tomtomApiKey = "tt-day-1",
            labelLanguage = MapsPrefs.LabelLanguage.ENGLISH,
            systemDarkMode = false,
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
        )
        val obj = JSONObject(dayJson)
        assertEquals("Sahl TomTom Main", obj.getString("name"))
        val url = obj.getJSONObject("sources").getJSONObject("tomtom-base").getJSONArray("tiles").getString(0)
        assertTrue(url.contains("api.tomtom.com/map/1/tile/basic/main"))
        assertTrue(dayJson.contains("#F2F5F3"))
    }

    @Test
    fun resolveIsDark_respectsAutoDayNightModesWithoutSunsetOverride() {
        assertTrue(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.NIGHT, systemDarkMode = false))
        assertTrue(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.NIGHT, systemDarkMode = true))
        assertFalse(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.DAY, systemDarkMode = false))
        assertFalse(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.DAY, systemDarkMode = true))
        assertFalse(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.AUTO, systemDarkMode = false))
        assertTrue(SahlMapStyles.resolveIsDark(MapsPrefs.MapThemeMode.AUTO, systemDarkMode = true))
    }

    @Test
    fun nightCarStyle_boostsSecondaryAndResidentialContrastAndLabelBrightness() {
        val json = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = false,
            tomtomApiKey = "",
            systemDarkMode = true,
            highContrastCar = true
        )
        for (hex in listOf("#091E18", "#2E6E5B", "#3C8C74", "#4EA68B", "#8A764A", "#FFFFFF")) {
            assertTrue("Missing boosted night car contrast color $hex", json.contains(hex))
        }
        val obj = JSONObject(json)
        val roadLabels = (0 until obj.getJSONArray("layers").length())
            .map { obj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "road-labels" }
        assertEquals("#FFFFFF", roadLabels.getJSONObject("paint").getString("text-color"))
        assertEquals(2.4, roadLabels.getJSONObject("paint").getDouble("text-halo-width"), 0.01)
    }

    @Test
    fun bridgeOverpassCasings_areCrispDarkInBothDaylightAndDarkThemes() {
        val darkObj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DOHA_DUSK, showTraffic = false, tomtomApiKey = "")
        )
        val darkCasing = (0 until darkObj.getJSONArray("layers").length())
            .map { darkObj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "road-bridge-casing" }
        assertEquals("#030D09", darkCasing.getJSONObject("paint").getString("line-color"))
        assertTrue(darkCasing.getJSONArray("filter").toString().contains("\"service\""))

        val dayObj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DAYLIGHT_CREAM, showTraffic = false, tomtomApiKey = "")
        )
        val dayCasing = (0 until dayObj.getJSONArray("layers").length())
            .map { dayObj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "road-bridge-casing" }
        assertEquals("#1E332D", dayCasing.getJSONObject("paint").getString("line-color"))
        assertTrue(dayCasing.getJSONArray("filter").toString().contains("\"service\""))
    }
}
