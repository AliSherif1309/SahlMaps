package com.sahl.maps.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates Sahl Maps' custom MapLibre vector styles:
 * - Doha Dusk (calm dark emerald terrain + warm gold accents)
 * - Daylight Cream (soft warm parchment + crisp emerald labels)
 *
 * Uses OpenFreeMap's free worldwide OpenMapTiles vector tiles (no API key required)
 * and layers TomTom's real-time Traffic Flow tiles on top when enabled.
 */
object SahlMapStyles {

    enum class MapTheme { DOHA_DUSK, DAYLIGHT_CREAM }

    private const val OPENFREEMAP_TILES = "https://tiles.openfreemap.org/planet"
    private const val OPENFREEMAP_GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

    fun trafficTileUrl(apiKey: String): String =
        "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?tileSize=256&thickness=6&key=$apiKey"

    fun buildStyleJson(
        theme: MapTheme,
        showTraffic: Boolean,
        tomtomApiKey: String,
        labelLanguage: MapsPrefs.LabelLanguage = MapsPrefs.LabelLanguage.AUTO
    ): String {
        val isDark = theme == MapTheme.DOHA_DUSK

        val bg = if (isDark) "#131C19" else "#F3F0E6"
        val water = if (isDark) "#0C2326" else "#C9E2E1"
        val park = if (isDark) "#152A23" else "#DDECE2"
        val building = if (isDark) "#192622" else "#E9E4D6"
        val roadMinor = if (isDark) "#1F2D28" else "#FFFFFF"
        val roadMajor = if (isDark) "#2A3E37" else "#FFFDF7"
        val roadHighway = if (isDark) "#334C43" else "#F7E7C6"
        val roadOutline = if (isDark) "#0C1411" else "#D6CEBD"
        val textColor = if (isDark) "#CFE0D9" else "#1B2A26"
        val textHalo = if (isDark) "#131C19" else "#F3F0E6"
        val placeColor = if (isDark) "#D4A359" else "#0E4D3B"

        val preferArabic = when (labelLanguage) {
            MapsPrefs.LabelLanguage.ARABIC -> true
            MapsPrefs.LabelLanguage.ENGLISH -> false
            MapsPrefs.LabelLanguage.AUTO -> java.util.Locale.getDefault().language.equals("ar", ignoreCase = true)
        }
        val primaryNameField = if (preferArabic) "name:ar" else "name:en"
        fun labelExpression(): JSONArray = JSONArray()
            .put("coalesce")
            .put(JSONArray().put("get").put(primaryNameField))
            .put(JSONArray().put("get").put("name"))

        val sources = JSONObject().apply {
            put("openmaptiles", JSONObject().apply {
                put("type", "vector")
                put("url", OPENFREEMAP_TILES)
            })
            if (showTraffic && tomtomApiKey.isNotBlank()) {
                put("tomtom-traffic", JSONObject().apply {
                    put("type", "raster")
                    put("tiles", JSONArray().put(trafficTileUrl(tomtomApiKey)))
                    put("tileSize", 256)
                    put("minzoom", 6)
                    put("maxzoom", 20)
                })
            }
        }

        val layers = JSONArray().apply {
            put(JSONObject().apply {
                put("id", "background")
                put("type", "background")
                put("paint", JSONObject().put("background-color", bg))
            })
            put(JSONObject().apply {
                put("id", "park")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "park")
                put("paint", JSONObject().put("fill-color", park))
            })
            put(JSONObject().apply {
                put("id", "landuse-green")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "landuse")
                put("filter", JSONArray().put("in").put("class").put("grass").put("park").put("cemetery"))
                put("paint", JSONObject().put("fill-color", park))
            })
            put(JSONObject().apply {
                put("id", "water")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "water")
                put("paint", JSONObject().put("fill-color", water))
            })
            put(JSONObject().apply {
                put("id", "buildings")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "building")
                put("minzoom", 13)
                put("paint", JSONObject().apply {
                    put("fill-color", building)
                    put("fill-opacity", 0.85)
                })
            })
            // Road casing
            put(JSONObject().apply {
                put("id", "road-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("motorway").put("trunk").put("primary").put("secondary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutline)
                    put("line-width", 7.5)
                })
            })
            // Minor roads
            put(JSONObject().apply {
                put("id", "road-minor")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("minor").put("service").put("tertiary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMinor)
                    put("line-width", 2.5)
                })
            })
            // Major roads
            put(JSONObject().apply {
                put("id", "road-major")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("primary").put("secondary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMajor)
                    put("line-width", 5.0)
                })
            })
            // Highways
            put(JSONObject().apply {
                put("id", "road-highway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("motorway").put("trunk"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadHighway)
                    put("line-width", 6.5)
                })
            })
            // TomTom live traffic overlay right above roads, below labels
            if (showTraffic && tomtomApiKey.isNotBlank()) {
                put(JSONObject().apply {
                    put("id", "tomtom-traffic-layer")
                    put("type", "raster")
                    put("source", "tomtom-traffic")
                    put("paint", JSONObject().put("raster-opacity", 0.85))
                })
            }
            // Road labels
            put(JSONObject().apply {
                put("id", "road-labels")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "transportation_name")
                put("minzoom", 12)
                put("layout", JSONObject().apply {
                    put("symbol-placement", "line")
                    put("text-field", labelExpression())
                    put("text-font", JSONArray().put("Noto Sans Regular"))
                    put("text-size", 11)
                })
                put("paint", JSONObject().apply {
                    put("text-color", textColor)
                    put("text-halo-color", textHalo)
                    put("text-halo-width", 1.5)
                })
            })
            // City & neighborhood labels
            put(JSONObject().apply {
                put("id", "place-labels")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "place")
                put("layout", JSONObject().apply {
                    put("text-field", labelExpression())
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", 13)
                })
                put("paint", JSONObject().apply {
                    put("text-color", placeColor)
                    put("text-halo-color", textHalo)
                    put("text-halo-width", 2.0)
                })
            })
        }

        return JSONObject().apply {
            put("version", 8)
            put("name", if (isDark) "Sahl Doha Dusk" else "Sahl Daylight Cream")
            put("glyphs", OPENFREEMAP_GLYPHS)
            put("sources", sources)
            put("layers", layers)
        }.toString()
    }
}
