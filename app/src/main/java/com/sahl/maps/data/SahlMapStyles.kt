package com.sahl.maps.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Generates Sahl Maps' custom MapLibre vector styles:
 * - Doha Dusk (calm dark emerald terrain + warm gold accents)
 * - Daylight Cream (soft warm parchment + crisp emerald labels)
 * - Auto (follows system dark mode or local sunset/sunrise hours)
 *
 * Uses OpenFreeMap's free worldwide OpenMapTiles vector tiles with:
 * - Zoom-interpolated exponential road widths
 * - 3D fill-extrusion buildings at zoom >= 15
 * - Locale-aware Arabic / English road & place labels
 * - TomTom real-time Traffic Flow tile overlay when enabled
 */
object SahlMapStyles {

    enum class MapTheme { AUTO, DOHA_DUSK, DAYLIGHT_CREAM }

    private const val OPENFREEMAP_TILES = "https://tiles.openfreemap.org/planet"
    private const val OPENFREEMAP_GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

    fun trafficTileUrl(apiKey: String): String =
        "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?tileSize=256&thickness=6&key=$apiKey"

    /**
     * Resolves [MapTheme.AUTO] to Doha Dusk or Daylight Cream using system dark mode
     * or local evening/night hours (18:00..05:59).
     */
    fun resolveTheme(
        theme: MapTheme,
        systemDarkMode: Boolean,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    ): MapTheme = when (theme) {
        MapTheme.DOHA_DUSK -> MapTheme.DOHA_DUSK
        MapTheme.DAYLIGHT_CREAM -> MapTheme.DAYLIGHT_CREAM
        MapTheme.AUTO -> if (systemDarkMode || hourOfDay >= 18 || hourOfDay < 6) {
            MapTheme.DOHA_DUSK
        } else {
            MapTheme.DAYLIGHT_CREAM
        }
    }

    private fun expZoomWidth(base: Double, vararg stops: Pair<Int, Double>): JSONArray {
        return JSONArray().apply {
            put("interpolate")
            put(JSONArray().put("exponential").put(base))
            put(JSONArray().put("zoom"))
            for ((z, w) in stops) {
                put(z)
                put(w)
            }
        }
    }

    fun buildStyleJson(
        theme: MapTheme,
        showTraffic: Boolean,
        tomtomApiKey: String,
        labelLanguage: MapsPrefs.LabelLanguage = MapsPrefs.LabelLanguage.AUTO,
        systemDarkMode: Boolean = true
    ): String {
        val resolved = resolveTheme(theme, systemDarkMode)
        val isDark = resolved == MapTheme.DOHA_DUSK

        val bg = if (isDark) "#161E29" else "#F4F1E8"
        val water = if (isDark) "#0D2438" else "#C5DFDF"
        val park = if (isDark) "#142B24" else "#DAEBD9"
        val building = if (isDark) "#1C2634" else "#EAE5D8"
        val building3d = if (isDark) "#212D3D" else "#E0DACA"
        val roadResidential = if (isDark) "#2A3749" else "#FFFFFF"
        val roadSecondary = if (isDark) "#35465C" else "#FFFDF8"
        val roadPrimary = if (isDark) "#425773" else "#FFF8E8"
        val roadMotorway = if (isDark) "#526C8F" else "#F5DFB0"
        val roadOutline = if (isDark) "#0C1219" else "#CFC6B2"
        val textColor = if (isDark) "#EDF2F7" else "#182622"
        val textHalo = if (isDark) "#101720" else "#F8F5EE"
        val placeColor = if (isDark) "#E5C67D" else "#0E4D3B"

        val preferArabic = when (labelLanguage) {
            MapsPrefs.LabelLanguage.ARABIC -> true
            MapsPrefs.LabelLanguage.ENGLISH -> false
            MapsPrefs.LabelLanguage.AUTO -> Locale.getDefault().language.equals("ar", ignoreCase = true)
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
            // 2D building footprints at mid-zoom (13..15)
            put(JSONObject().apply {
                put("id", "buildings-2d")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "building")
                put("minzoom", 13)
                put("maxzoom", 15)
                put("paint", JSONObject().apply {
                    put("fill-color", building)
                    put("fill-opacity", if (isDark) 0.65 else 0.78)
                })
            })
            // Subtle 3D extruded buildings at zoom >= 15
            put(JSONObject().apply {
                put("id", "buildings-3d")
                put("type", "fill-extrusion")
                put("source", "openmaptiles")
                put("source-layer", "building")
                put("minzoom", 15)
                put("paint", JSONObject().apply {
                    put("fill-extrusion-color", building3d)
                    put("fill-extrusion-height", JSONArray()
                        .put("coalesce")
                        .put(JSONArray().put("get").put("render_height"))
                        .put(12))
                    put("fill-extrusion-base", JSONArray()
                        .put("coalesce")
                        .put(JSONArray().put("get").put("render_min_height"))
                        .put(0))
                    put("fill-extrusion-opacity", if (isDark) 0.50 else 0.58)
                })
            })
            // Road casing (zoom-interpolated exponential)
            put(JSONObject().apply {
                put("id", "road-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("motorway").put("trunk").put("primary").put("secondary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutline)
                    put("line-width", expZoomWidth(1.5, 6 to 1.2, 11 to 3.8, 14 to 8.5, 18 to 20.0))
                })
            })
            // Minor road casing for crisp residential street geometry
            put(JSONObject().apply {
                put("id", "road-minor-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 13)
                put("filter", JSONArray().put("in").put("class").put("minor").put("service").put("tertiary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutline)
                    put("line-width", expZoomWidth(1.5, 13 to 3.6, 15 to 6.2, 18 to 14.0))
                })
            })
            // Minor / residential roads
            put(JSONObject().apply {
                put("id", "road-minor")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("minor").put("service").put("tertiary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadResidential)
                    put("line-width", expZoomWidth(1.5, 11 to 0.8, 14 to 2.8, 18 to 11.0))
                })
            })
            // Secondary roads
            put(JSONObject().apply {
                put("id", "road-secondary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("==").put("class").put("secondary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadSecondary)
                    put("line-width", expZoomWidth(1.5, 8 to 0.9, 12 to 2.8, 15 to 6.5, 18 to 14.5))
                })
            })
            // Primary roads
            put(JSONObject().apply {
                put("id", "road-primary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("==").put("class").put("primary"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadPrimary)
                    put("line-width", expZoomWidth(1.5, 8 to 1.0, 12 to 3.4, 15 to 7.4, 18 to 16.5))
                })
            })
            // Highways / motorways
            put(JSONObject().apply {
                put("id", "road-highway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("in").put("class").put("motorway").put("trunk"))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMotorway)
                    put("line-width", expZoomWidth(1.5, 6 to 1.0, 11 to 3.0, 14 to 7.0, 18 to 18.0))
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
                    put("symbol-spacing", 420)
                    put("text-field", labelExpression())
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", expZoomWidth(1.2, 12 to 11.0, 16 to 13.5))
                    put("text-padding", 10)
                    put("text-max-angle", 30)
                })
                put("paint", JSONObject().apply {
                    put("text-color", textColor)
                    put("text-halo-color", textHalo)
                    put("text-halo-width", 2.4)
                    put("text-halo-blur", 0.5)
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
                    put("text-size", expZoomWidth(1.2, 8 to 11.5, 14 to 14.5))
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
            put("name", if (isDark) "Sahl Doha Obsidian" else "Sahl Daylight Cream")
            put("glyphs", OPENFREEMAP_GLYPHS)
            put("sources", sources)
            put("layers", layers)
        }.toString()
    }
}
