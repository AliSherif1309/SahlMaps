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
        assertTrue(json.contains("\"road-service\""))
        assertTrue(json.contains("\"road-minor-casing\""))
        assertTrue(json.contains("\"road-secondary\""))
        assertTrue(json.contains("\"road-primary\""))
        assertTrue(json.contains("\"symbol-spacing\""))
        for (hex in listOf("#1A2824", "#0E2936", "#1C3A2C", "#243631", "#4A6960", "#101B18", "#3D5A52", "#344F47", "#2C433C", "#253832", "#E5BC54")) {
            assertTrue("Missing Balanced Dark Emerald color $hex", json.contains(hex))
        }
        for (neon in listOf("#4EA68B", "#3C8C74", "#2E6E5B", "#235F4F", "#225848")) {
            assertFalse("Neon cyan/teal base road hex $neon must not appear in Night style", json.contains(neon, ignoreCase = true))
        }
        assertTrue("3D buildings should fade to dark-emerald translucent opacity", json.contains("0.54"))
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
        for (hex in listOf("#D6C4A0", "#CCBA94", "#9EC496", "#8DB685", "#7EBAD9", "#C2B08C", "#FFFFFF", "#F7F3EA", "#EDE7D9", "#9A8868", "#BDB094", "#10241E")) {
            assertTrue("Missing Qatar Desert Day color $hex", json.contains(hex))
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
        assertTrue(dayJson.contains("#D6C4A0"))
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
        for (hex in listOf("#1A2824", "#243631", "#4A6960", "#3D5A52", "#344F47", "#2C433C", "#101B18", "#E8F2EE")) {
            assertTrue("Missing Balanced car Night color $hex", json.contains(hex))
        }
        for (neon in listOf("#4EA68B", "#3C8C74", "#2E6E5B")) {
            assertFalse("Neon cyan hex $neon must not appear in Night car style", json.contains(neon, ignoreCase = true))
        }
        val obj = JSONObject(json)
        val roadLabels = (0 until obj.getJSONArray("layers").length())
            .map { obj.getJSONArray("layers").getJSONObject(it) }
            .first { it.getString("id") == "road-labels" }
        assertEquals("#E8F2EE", roadLabels.getJSONObject("paint").getString("text-color"))
        assertEquals(2.2, roadLabels.getJSONObject("paint").getDouble("text-halo-width"), 0.01)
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

    @Test
    fun skylineAndDepthPack_overlapsBuildingsBoostsLightTonesDayMotorwaysAndScalesBridges() {
        val darkObj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DOHA_DUSK, showTraffic = false, tomtomApiKey = "")
        )
        val dayObj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DAYLIGHT_CREAM, showTraffic = false, tomtomApiKey = "")
        )

        // Boosted scene light intensity (0.55 dark / 0.50 day)
        assertEquals(0.55, darkObj.getJSONObject("light").getDouble("intensity"), 0.001)
        assertEquals(0.50, dayObj.getJSONObject("light").getDouble("intensity"), 0.001)

        fun layerById(root: JSONObject, id: String): JSONObject {
            val arr = root.getJSONArray("layers")
            return (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("id") == id }
        }

        // z14 pop-out fix: buildings-2d fades 14.0 -> 15.0 (maxzoom 15) while buildings-3d fades in 14.0 -> 15.2
        val b2dDark = layerById(darkObj, "buildings-2d")
        assertEquals(15, b2dDark.getInt("maxzoom"))
        val b2dOpacity = b2dDark.getJSONObject("paint").getJSONArray("fill-opacity")
        assertEquals("interpolate", b2dOpacity.getString(0))
        assertEquals(14.0, b2dOpacity.getDouble(3), 0.001)
        assertEquals(15.0, b2dOpacity.getDouble(5), 0.001)
        assertEquals(0.0, b2dOpacity.getDouble(6), 0.001)

        val b3dDark = layerById(darkObj, "buildings-3d")
        val b3dHeight = b3dDark.getJSONObject("paint").getJSONArray("fill-extrusion-height")
        assertEquals("min", b3dHeight.getString(0))
        assertEquals(125, b3dHeight.getInt(1))
        assertEquals(0.65, b3dHeight.getJSONArray(2).getDouble(1), 0.001)

        val b3dDarkOp = b3dDark.getJSONObject("paint").getJSONArray("fill-extrusion-opacity")
        assertEquals(14.0, b3dDarkOp.getDouble(3), 0.001)
        assertEquals(0.0, b3dDarkOp.getDouble(4), 0.001)
        assertEquals(15.2, b3dDarkOp.getDouble(5), 0.001)
        assertEquals(0.54, b3dDarkOp.getDouble(6), 0.001)
        assertEquals(17.5, b3dDarkOp.getDouble(7), 0.001)
        assertTrue("3D opacity should taper at high zoom", b3dDarkOp.getDouble(10) < 0.54)

        val b3dDayOp = layerById(dayObj, "buildings-3d").getJSONObject("paint").getJSONArray("fill-extrusion-opacity")
        assertEquals(0.50, b3dDayOp.getDouble(6), 0.001)
        assertTrue("Day 3D opacity should taper at high zoom", b3dDayOp.getDouble(10) < 0.50)

        // Day motorways: warm champagne-ivory fill (#FFF3CC) + bronze casing (#A87E2E)
        assertEquals("#FFF3CC", layerById(dayObj, "road-highway").getJSONObject("paint").getString("line-color"))
        assertEquals("#A87E2E", layerById(dayObj, "road-motorway-casing").getJSONObject("paint").getString("line-color"))

        // Bridge casings scale cleanly by road class instead of flat 27px
        val bridgeCasingWidth = layerById(darkObj, "road-bridge-casing").getJSONObject("paint").getJSONArray("line-width")
        val z18Match = bridgeCasingWidth.getJSONArray(bridgeCasingWidth.length() - 1)
        assertEquals("match", z18Match.getString(0))
        val minorZ18Width = z18Match.getDouble(z18Match.length() - 1)
        assertTrue("Minor/service bridge casing at z18 should be much narrower than 27px, got $minorZ18Width", minorZ18Width < 16.0)
    }

    @Test
    fun labelHierarchyAndPoiDecluttering_addsSortKeysAndRefinesHighwayShields() {
        val obj = JSONObject(
            SahlMapStyles.buildStyleJson(SahlMapStyles.MapTheme.DOHA_DUSK, showTraffic = false, tomtomApiKey = "")
        )
        fun layerById(id: String): JSONObject {
            val arr = obj.getJSONArray("layers")
            return (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("id") == id }
        }

        val roadLabels = layerById("road-labels").getJSONObject("layout")
        assertTrue("road-labels must define symbol-sort-key", roadLabels.has("symbol-sort-key"))
        val roadSortJson = roadLabels.getJSONArray("symbol-sort-key").toString()
        assertTrue(roadSortJson.contains("\"motorway\"") && roadSortJson.contains("\"service\""))

        val poiLayout = layerById("poi-landmarks").getJSONObject("layout")
        assertTrue("poi-landmarks must define symbol-sort-key", poiLayout.has("symbol-sort-key"))
        assertTrue("poi-landmarks padding should declutter dense urban areas", poiLayout.getInt("text-padding") >= 10)

        val shieldsLayer = layerById("highway-shields")
        val shieldsLayout = shieldsLayer.getJSONObject("layout")
        assertTrue("highway-shields must define symbol-sort-key", shieldsLayout.has("symbol-sort-key"))
        assertEquals("viewport", shieldsLayout.getString("text-rotation-alignment"))
        assertEquals("viewport", shieldsLayout.getString("text-pitch-alignment"))
        assertTrue("highway-shields filter should guard ref length", shieldsLayer.getJSONArray("filter").toString().contains("\"length\""))
    }
}
