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
 * - 3D fill-extrusion buildings at zoom >= 14 (height-graded colour + scene light)
 * - Locale-aware Arabic / English road & place labels
 * - TomTom real-time Traffic Flow tile overlay when enabled
 */
object SahlMapStyles {

    enum class MapTheme { AUTO, DOHA_DUSK, DAYLIGHT_CREAM }

    private const val OPENFREEMAP_TILES = "https://tiles.openfreemap.org/planet"
    private const val OPENFREEMAP_GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

    fun trafficTileUrl(apiKey: String): String =
        "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?tileSize=256&thickness=6&key=$apiKey"

    fun resolveMapBaseEngine(
        requested: MapsPrefs.MapBaseEngine,
        tomtomApiKey: String
    ): MapsPrefs.MapBaseEngine =
        if (requested == MapsPrefs.MapBaseEngine.TOMTOM_MAPS && tomtomApiKey.isNotBlank()) {
            MapsPrefs.MapBaseEngine.TOMTOM_MAPS
        } else {
            MapsPrefs.MapBaseEngine.OPEN_FREE_MAP
        }

    fun tomtomBaseTileUrl(
        apiKey: String,
        isDark: Boolean,
        labelLanguage: MapsPrefs.LabelLanguage = MapsPrefs.LabelLanguage.AUTO
    ): String {
        val style = if (isDark) "night" else "main"
        val preferArabic = when (labelLanguage) {
            MapsPrefs.LabelLanguage.ARABIC -> true
            MapsPrefs.LabelLanguage.ENGLISH -> false
            MapsPrefs.LabelLanguage.AUTO -> Locale.getDefault().language.equals("ar", ignoreCase = true)
        }
        val lang = if (preferArabic) "ar" else "en-US"
        return "https://api.tomtom.com/map/1/tile/basic/$style/{z}/{x}/{y}.png?tileSize=256&view=Unified&language=$lang&key=$apiKey"
    }

    private fun buildTomTomStyleJson(
        isDark: Boolean,
        showTraffic: Boolean,
        tomtomApiKey: String,
        labelLanguage: MapsPrefs.LabelLanguage
    ): String {
        val bg = if (isDark) "#071813" else "#F2F5F3"
        val sources = JSONObject().apply {
            put("tomtom-base", JSONObject().apply {
                put("type", "raster")
                put("tiles", JSONArray().put(tomtomBaseTileUrl(tomtomApiKey, isDark, labelLanguage)))
                put("tileSize", 256)
                put("minzoom", 0)
                put("maxzoom", 22)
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
                put("id", "tomtom-base-layer")
                put("type", "raster")
                put("source", "tomtom-base")
            })
            if (showTraffic && tomtomApiKey.isNotBlank()) {
                put(JSONObject().apply {
                    put("id", "tomtom-traffic-layer")
                    put("type", "raster")
                    put("source", "tomtom-traffic")
                    put("paint", JSONObject().put("raster-opacity", 0.85))
                })
            }
        }
        return JSONObject().apply {
            put("version", 8)
            put("name", if (isDark) "Sahl TomTom Night" else "Sahl TomTom Main")
            put("sources", sources)
            put("layers", layers)
        }.toString()
    }

    /**
     * Resolves [MapsPrefs.MapThemeMode] directly against live system / head-unit dark mode
     * (`Configuration.UI_MODE_NIGHT_MASK` on Phone, `carContext.isDarkMode` on Android Auto).
     */
    fun resolveIsDark(
        mode: MapsPrefs.MapThemeMode,
        systemDarkMode: Boolean
    ): Boolean = when (mode) {
        MapsPrefs.MapThemeMode.NIGHT -> true
        MapsPrefs.MapThemeMode.DAY -> false
        MapsPrefs.MapThemeMode.AUTO -> systemDarkMode
    }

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
        systemDarkMode: Boolean = true,
        highContrastCar: Boolean = false,
        mapBaseEngine: MapsPrefs.MapBaseEngine = MapsPrefs.MapBaseEngine.OPEN_FREE_MAP
    ): String {
        val resolved = resolveTheme(theme, systemDarkMode)
        val isDark = resolved == MapTheme.DOHA_DUSK
        if (resolveMapBaseEngine(mapBaseEngine, tomtomApiKey) == MapsPrefs.MapBaseEngine.TOMTOM_MAPS) {
            return buildTomTomStyleJson(
                isDark = isDark,
                showTraffic = showTraffic,
                tomtomApiKey = tomtomApiKey,
                labelLanguage = labelLanguage
            )
        }
        val vividCar = isDark && highContrastCar
        val brightCar = !isDark && highContrastCar

        // Doha Dusk keeps Sahl's signature #071813 dark-emerald base & #E5BC54 gold accents,
        // with clear figure-ground separation: Gulf blue-teal water, warm champagne-bronze motorways,
        // and genuine high-contrast luminance boosts when highContrastCar = true for car dashboards.
        val bg = when {
            vividCar -> "#071813"
            isDark -> "#071813"
            else -> "#F2F5F3"
        }
        val water = when {
            vividCar -> "#062422"
            isDark -> "#07282A"
            else -> "#B7DCE8"
        }
        val park = when {
            vividCar -> "#0F382B"
            isDark -> "#0B2C22"
            else -> "#DCEBE1"
        }
        val building = when {
            vividCar -> "#113329"
            isDark -> "#0B241D"
            else -> "#E1E7E4"
        }
        val bldLow = when {
            vividCar -> "#103228"
            isDark -> "#0B241D"
            else -> "#E1E7E4"
        }
        val bldMid = when {
            vividCar -> "#143E32"
            isDark -> "#0F2F25"
            else -> "#D3DDD8"
        }
        val bldHigh = when {
            vividCar -> "#1A4D3E"
            isDark -> "#143D31"
            else -> "#C4D1CC"
        }
        val landResidential = when {
            vividCar -> "#091E18"
            isDark -> "#091E18"
            else -> "#ECF0EE"
        }
        val landCommercial = when {
            vividCar -> "#0E2B22"
            isDark -> "#0C251E"
            else -> "#E5ECE8"
        }
        val landCivic = when {
            vividCar -> "#0C2E24"
            isDark -> "#0A271E"
            else -> "#E0EAE4"
        }
        val roadResidential = when {
            vividCar -> "#2E6E5B"
            isDark -> "#225848"
            brightCar -> "#FFFFFF"
            else -> "#FFFFFF"
        }
        val roadSecondary = when {
            vividCar -> "#3C8C74"
            isDark -> "#1B4B3E"
            brightCar -> "#FFFFFF"
            else -> "#FFFFFF"
        }
        val roadPrimary = when {
            vividCar -> "#4EA68B"
            isDark -> "#235F4F"
            brightCar -> "#FFFFFF"
            else -> "#FFFFFF"
        }
        val roadMotorway = when {
            vividCar -> "#8A764A"
            isDark -> "#4F462E"
            else -> "#FFF4D6"
        }
        val roadMotorwayCasing = when {
            vividCar -> "#04110D"
            isDark -> "#061510"
            else -> "#B8913F"
        }
        val roadOutline = when {
            vividCar -> "#04110D"
            isDark -> "#061510"
            else -> "#3A524C"
        }
        val roadOutlineMinor = when {
            vividCar -> "#04110D"
            isDark -> "#061510"
            else -> "#6E827C"
        }
        val textColor = when {
            vividCar -> "#FFFFFF"
            isDark -> "#F5FAF7"
            else -> "#10241E"
        }
        val textHalo = when {
            vividCar -> "#030D0A"
            isDark -> "#061510"
            else -> "#FFFFFF"
        }
        val placeColor = when {
            vividCar -> "#F7D36C"
            isDark -> "#E5BC54"
            brightCar -> "#053328"
            else -> "#0E4D3B"
        }
        val carWidthMult = if (highContrastCar) 1.15 else 1.0
        fun carExpZoomWidth(base: Double, vararg stops: Pair<Int, Double>): JSONArray {
            return JSONArray().apply {
                put("interpolate")
                put(JSONArray().put("exponential").put(base))
                put(JSONArray().put("zoom"))
                for ((z, w) in stops) {
                    put(z)
                    put((w * carWidthMult * 100.0).toInt() / 100.0)
                }
            }
        }

        val preferArabic = when (labelLanguage) {
            MapsPrefs.LabelLanguage.ARABIC -> true
            MapsPrefs.LabelLanguage.ENGLISH -> false
            MapsPrefs.LabelLanguage.AUTO -> Locale.getDefault().language.equals("ar", ignoreCase = true)
        }
        val primaryNameField = if (preferArabic) "name:ar" else "name:en"
        fun labelExpression(): JSONArray = JSONArray()
            .put("coalesce")
            .put(JSONArray().put("get").put(primaryNameField))
            .put(JSONArray().put("get").put("name:latin"))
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
            // Subtle land-use tones so the map has structure instead of one flat colour
            put(JSONObject().apply {
                put("id", "landuse-residential")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "landuse")
                put("filter", JSONArray().put("in").put("class").put("residential").put("suburb").put("neighbourhood"))
                put("paint", JSONObject().put("fill-color", landResidential))
            })
            put(JSONObject().apply {
                put("id", "landuse-commercial")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "landuse")
                put("filter", JSONArray().put("in").put("class").put("commercial").put("retail").put("industrial"))
                put("paint", JSONObject().put("fill-color", landCommercial))
            })
            put(JSONObject().apply {
                put("id", "landuse-civic")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "landuse")
                put("filter", JSONArray().put("in").put("class").put("hospital").put("school").put("university").put("college"))
                put("paint", JSONObject().put("fill-color", landCivic))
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
                put("id", "water-shoreline")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "water")
                put("minzoom", 13)
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#0F3D36" else "#96C5C5")
                    put("line-width", expZoomWidth(1.3, 13 to 0.9, 18 to 1.8))
                    put("line-opacity", 0.22)
                })
            })
            // Waterways (streams, canals, rivers)
            put(JSONObject().apply {
                put("id", "waterway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "waterway")
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", water)
                    put("line-width", expZoomWidth(1.4, 8 to 0.8, 13 to 2.2, 17 to 5.0))
                    put("line-opacity", 0.9)
                })
            })
            // Aeroway (runways, taxiways, aprons)
            put(JSONObject().apply {
                put("id", "aeroway-area")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "aeroway")
                put("minzoom", 11)
                put("filter", JSONArray().put("in").put("class").put("apron").put("aerodrome"))
                put("paint", JSONObject().apply {
                    put("fill-color", if (isDark) "#112621" else "#E5DFCF")
                    put("fill-opacity", 0.75)
                })
            })
            put(JSONObject().apply {
                put("id", "aeroway-runway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "aeroway")
                put("minzoom", 11)
                put("filter", JSONArray().put("in").put("class").put("runway").put("taxiway"))
                put("layout", JSONObject().put("line-cap", "butt").put("line-join", "miter"))
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#1B3830" else "#CFC7B4")
                    put("line-width", expZoomWidth(1.5, 11 to 2.0, 14 to 8.0, 17 to 22.0))
                })
            })
            // 2D building footprints at mid-zoom (13..15) overlapping 3D fade-in to eliminate z14 pop-out gap
            put(JSONObject().apply {
                put("id", "buildings-2d")
                put("type", "fill")
                put("source", "openmaptiles")
                put("source-layer", "building")
                put("minzoom", 13)
                put("maxzoom", 15)
                put("paint", JSONObject().apply {
                    put("fill-color", building)
                    put("fill-opacity", JSONArray()
                        .put("interpolate").put(JSONArray().put("linear"))
                        .put(JSONArray().put("zoom"))
                        .put(14.0).put(if (isDark) 0.78 else 0.84)
                        .put(15.0).put(0.0))
                })
            })
            // Translucent 3D extruded skyline at zoom >= 14, overlapping 2D fade-out and tapering at z >= 17.5
            put(JSONObject().apply {
                put("id", "buildings-3d")
                put("type", "fill-extrusion")
                put("source", "openmaptiles")
                put("source-layer", "building")
                put("minzoom", 14)
                put("paint", JSONObject().apply {
                    put("fill-extrusion-color", JSONArray()
                        .put("interpolate").put(JSONArray().put("linear"))
                        .put(JSONArray().put("coalesce").put(JSONArray().put("get").put("render_height")).put(12))
                        .put(0).put(bldLow)
                        .put(40).put(bldMid)
                        .put(150).put(bldHigh))
                    put("fill-extrusion-height", JSONArray()
                        .put("min")
                        .put(125)
                        .put(
                            JSONArray().put("*").put(0.65).put(
                                JSONArray().put("coalesce")
                                    .put(JSONArray().put("get").put("render_height"))
                                    .put(10)
                            )
                        ))
                    put("fill-extrusion-base", JSONArray()
                        .put("min")
                        .put(120)
                        .put(
                            JSONArray().put("*").put(0.65).put(
                                JSONArray().put("coalesce")
                                    .put(JSONArray().put("get").put("render_min_height"))
                                    .put(0)
                            )
                        ))
                    put("fill-extrusion-opacity", JSONArray()
                        .put("interpolate").put(JSONArray().put("linear"))
                        .put(JSONArray().put("zoom"))
                        .put(14.0).put(0.0)
                        .put(15.2).put(if (isDark) 0.54 else 0.50)
                        .put(17.5).put(if (isDark) 0.54 else 0.50)
                        .put(19.0).put(if (isDark) 0.36 else 0.34))
                    put("fill-extrusion-vertical-gradient", true)
                })
            })
            val notTunnelOrBridge = listOf(
                JSONArray().put("!=").put("brunnel").put("tunnel"),
                JSONArray().put("!=").put("brunnel").put("bridge")
            )
            fun surfaceFilter(classFilter: JSONArray): JSONArray = JSONArray().apply {
                put("all")
                put(classFilter)
                put(notTunnelOrBridge[0])
                put(notTunnelOrBridge[1])
            }
            fun bridgeFilter(classFilter: JSONArray): JSONArray = JSONArray().apply {
                put("all")
                put(classFilter)
                put(JSONArray().put("==").put("brunnel").put("bridge"))
            }

            val roadClasses = JSONArray().put("in").put("class")
                .put("motorway").put("trunk").put("primary").put("secondary").put("tertiary").put("minor")
            // Tunnel tier (drawn below surface roads with muted opacity + dashed casing)
            put(JSONObject().apply {
                put("id", "road-tunnel-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("all").put(roadClasses).put(JSONArray().put("==").put("brunnel").put("tunnel")))
                put("layout", JSONObject().put("line-cap", "butt").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutline)
                    put("line-opacity", 0.55)
                    put("line-dasharray", JSONArray().put(3.0).put(2.0))
                    put("line-width", expZoomWidth(1.5, 11 to 3.0, 14 to 7.2, 18 to 17.5))
                })
            })
            put(JSONObject().apply {
                put("id", "road-tunnel-fill")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", JSONArray().put("all").put(roadClasses).put(JSONArray().put("==").put("brunnel").put("tunnel")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadSecondary)
                    put("line-opacity", 0.55)
                    put("line-width", expZoomWidth(1.5, 11 to 2.0, 14 to 5.4, 18 to 13.5))
                })
            })

            // Road casing (zoom-interpolated exponential, surface tier)
            put(JSONObject().apply {
                put("id", "road-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", surfaceFilter(JSONArray().put("in").put("class").put("motorway").put("trunk").put("primary").put("secondary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutline)
                    put("line-width", expZoomWidth(1.5, 6 to 1.2, 11 to 3.8, 14 to 8.5, 18 to 20.0))
                })
            })
            // Dedicated motorway/trunk casing for unmistakable highway hierarchy
            put(JSONObject().apply {
                put("id", "road-motorway-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", surfaceFilter(JSONArray().put("in").put("class").put("motorway").put("trunk")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMotorwayCasing)
                    put("line-width", expZoomWidth(1.5, 6 to 1.8, 11 to 5.2, 14 to 11.2, 18 to 25.0))
                })
            })
            // Subtle pedestrian paths & transit rail for walk/bike & Doha Metro context
            put(JSONObject().apply {
                put("id", "road-pedestrian")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 15)
                put("filter", JSONArray().put("in").put("class").put("path").put("footway").put("pedestrian"))
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#1D463A" else "#D9D2C0")
                    put("line-opacity", 0.55)
                    put("line-dasharray", JSONArray().put(2.0).put(2.0))
                    put("line-width", expZoomWidth(1.3, 15 to 0.9, 18 to 2.4))
                })
            })
            put(JSONObject().apply {
                put("id", "transit-rail")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 12)
                put("filter", JSONArray().put("in").put("class").put("rail").put("transit"))
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#466E62" else "#8A9E96")
                    put("line-opacity", 0.45)
                    put("line-dasharray", JSONArray().put(4.0).put(2.5))
                    put("line-width", expZoomWidth(1.3, 12 to 1.2, 16 to 2.8))
                })
            })

            // Minor road casing for crisp residential street geometry
            put(JSONObject().apply {
                put("id", "road-minor-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 12)
                put("filter", surfaceFilter(JSONArray().put("in").put("class").put("minor").put("service").put("tertiary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadOutlineMinor)
                    put("line-width", carExpZoomWidth(1.5, 12 to 2.6, 15 to 6.5, 18 to 14.5))
                })
            })
            // Minor / residential roads
            put(JSONObject().apply {
                put("id", "road-minor")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 11)
                put("filter", surfaceFilter(JSONArray().put("in").put("class").put("minor").put("service").put("tertiary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadResidential)
                    put("line-width", carExpZoomWidth(1.5, 11 to 1.0, 14 to 3.2, 18 to 11.6))
                })
            })
            // Secondary roads
            put(JSONObject().apply {
                put("id", "road-secondary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", surfaceFilter(JSONArray().put("==").put("class").put("secondary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadSecondary)
                    put("line-width", carExpZoomWidth(1.5, 8 to 1.1, 12 to 3.1, 15 to 7.0, 18 to 15.0))
                })
            })
            // Primary roads
            put(JSONObject().apply {
                put("id", "road-primary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", surfaceFilter(JSONArray().put("==").put("class").put("primary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadPrimary)
                    put("line-width", carExpZoomWidth(1.5, 8 to 1.0, 12 to 3.4, 15 to 7.4, 18 to 16.5))
                })
            })
            // Highways / motorways
            put(JSONObject().apply {
                put("id", "road-highway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", surfaceFilter(JSONArray().put("in").put("class").put("motorway").put("trunk")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMotorway)
                    put("line-width", carExpZoomWidth(1.5, 6 to 1.0, 11 to 3.0, 14 to 7.0, 18 to 18.0))
                })
            })
            // Bridge / overpass tier (drawn above surface roads with class-scaled dark casings & drop shadow)
            val bridgeCasingColor = when {
                isDark -> "#030D09"
                else -> "#1E332D"
            }
            val bridgeClasses = JSONArray().put("in").put("class")
                .put("motorway").put("trunk").put("primary").put("secondary").put("tertiary").put("minor").put("service")
            fun bridgeClassMatchWidth(highwayW: Double, arterialW: Double, minorW: Double): JSONArray =
                JSONArray()
                    .put("match")
                    .put(JSONArray().put("get").put("class"))
                    .put(JSONArray().put("motorway").put("trunk")).put(highwayW)
                    .put(JSONArray().put("primary").put("secondary")).put(arterialW)
                    .put(minorW)
            put(JSONObject().apply {
                put("id", "road-bridge-shadow")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 12)
                put("filter", bridgeFilter(bridgeClasses))
                put("layout", JSONObject().put("line-cap", "butt").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#020806" else "#1A2B26")
                    put("line-opacity", if (isDark) 0.68 else 0.42)
                    put("line-blur", 2.8)
                    put("line-translate", JSONArray().put(0).put(3.0))
                    put("line-width", JSONArray()
                        .put("interpolate").put(JSONArray().put("exponential").put(1.5))
                        .put(JSONArray().put("zoom"))
                        .put(12).put(bridgeClassMatchWidth(7.0, 5.6, 3.4))
                        .put(14).put(bridgeClassMatchWidth(13.6, 10.8, 6.4))
                        .put(18).put(bridgeClassMatchWidth(26.8, 22.0, 16.2)))
                })
            })
            put(JSONObject().apply {
                put("id", "road-bridge-casing")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", bridgeFilter(bridgeClasses))
                put("layout", JSONObject().put("line-cap", "butt").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", bridgeCasingColor)
                    put("line-width", JSONArray()
                        .put("interpolate").put(JSONArray().put("exponential").put(1.5))
                        .put(JSONArray().put("zoom"))
                        .put(8).put(bridgeClassMatchWidth(2.2, 1.8, 1.0))
                        .put(12).put(bridgeClassMatchWidth(6.2, 4.8, 2.8))
                        .put(14).put(bridgeClassMatchWidth(12.2, 9.4, 5.4))
                        .put(18).put(bridgeClassMatchWidth(24.5, 20.0, 14.2)))
                })
            })
            put(JSONObject().apply {
                put("id", "road-bridge-minor")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", bridgeFilter(JSONArray().put("in").put("class").put("minor").put("service").put("tertiary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadResidential)
                    put("line-width", expZoomWidth(1.5, 11 to 0.8, 14 to 2.8, 18 to 11.0))
                })
            })
            put(JSONObject().apply {
                put("id", "road-bridge-secondary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", bridgeFilter(JSONArray().put("==").put("class").put("secondary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadSecondary)
                    put("line-width", expZoomWidth(1.5, 8 to 0.9, 12 to 2.8, 15 to 6.5, 18 to 14.5))
                })
            })
            put(JSONObject().apply {
                put("id", "road-bridge-primary")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", bridgeFilter(JSONArray().put("==").put("class").put("primary")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadPrimary)
                    put("line-width", expZoomWidth(1.5, 8 to 1.0, 12 to 3.4, 15 to 7.4, 18 to 16.5))
                })
            })
            put(JSONObject().apply {
                put("id", "road-bridge-highway")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("filter", bridgeFilter(JSONArray().put("in").put("class").put("motorway").put("trunk")))
                put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                put("paint", JSONObject().apply {
                    put("line-color", roadMotorway)
                    put("line-width", expZoomWidth(1.5, 6 to 1.0, 11 to 3.0, 14 to 7.0, 18 to 18.0))
                })
            })
            // Subtle highway lane centerlines at close driving zoom
            put(JSONObject().apply {
                put("id", "road-centerline-dashes")
                put("type", "line")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 16)
                put("filter", JSONArray().put("all")
                    .put(JSONArray().put("in").put("class").put("motorway").put("trunk").put("primary"))
                    .put(JSONArray().put("!=").put("brunnel").put("tunnel")))
                put("paint", JSONObject().apply {
                    put("line-color", if (isDark) "#D8E6DF" else "#B8A98A")
                    put("line-opacity", 0.32)
                    put("line-dasharray", JSONArray().put(2.5).put(3.5))
                    put("line-width", expZoomWidth(1.4, 16 to 0.9, 18 to 1.6))
                })
            })
            // One-way directional chevrons at street zoom
            put(JSONObject().apply {
                put("id", "road-oneway-arrows")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "transportation")
                put("minzoom", 16)
                put("filter", JSONArray().put("all")
                    .put(JSONArray().put("==").put("oneway").put(1))
                    .put(JSONArray().put("!=").put("brunnel").put("tunnel")))
                put("layout", JSONObject().apply {
                    put("symbol-placement", "line")
                    put("symbol-spacing", 140)
                    put("text-field", "›")
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", 14)
                    put("text-keep-upright", false)
                })
                put("paint", JSONObject().apply {
                    put("text-color", if (isDark) "#C4D9CF" else "#7E7767")
                    put("text-opacity", 0.65)
                })
            })
            // TomTom live traffic overlay right above roads, below labels
            if (showTraffic && tomtomApiKey.isNotBlank()) {
                put(JSONObject().apply {
                    put("id", "tomtom-traffic-layer")
                    put("type", "raster")
                    put("source", "tomtom-traffic")
                    put("paint", JSONObject().put("raster-opacity", 0.88))
                })
            }
            // Selective landmark POIs (priority-sorted & decluttered)
            put(JSONObject().apply {
                put("id", "poi-landmarks")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "poi")
                put("minzoom", 14)
                put("filter", JSONArray().put("in").put("class")
                    .put("place_of_worship").put("hospital").put("airport")
                    .put("park").put("stadium").put("shopping_mall")
                    .put("fuel").put("university").put("museum").put("attraction"))
                put("layout", JSONObject().apply {
                    put("text-field", labelExpression())
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", expZoomWidth(1.2, 14 to 10.5, 17 to 12.5))
                    put("symbol-sort-key", JSONArray()
                        .put("+")
                        .put(
                            JSONArray()
                                .put("match")
                                .put(JSONArray().put("get").put("class"))
                                .put("airport").put(10)
                                .put("hospital").put(20)
                                .put("shopping_mall").put(30)
                                .put("stadium").put(30)
                                .put("university").put(35)
                                .put("place_of_worship").put(40)
                                .put("museum").put(45)
                                .put("park").put(50)
                                .put("fuel").put(55)
                                .put("attraction").put(60)
                                .put(70)
                        )
                        .put(
                            JSONArray()
                                .put("min")
                                .put(9)
                                .put(JSONArray().put("coalesce").put(JSONArray().put("get").put("rank")).put(9))
                        ))
                    put("text-padding", 12)
                    put("text-max-width", 9)
                })
                put("paint", JSONObject().apply {
                    put("text-color", if (isDark) "#E5BC54" else "#3D524A")
                    put("text-halo-color", textHalo)
                    put("text-halo-width", 1.6)
                    put("text-halo-blur", 0.5)
                    put("text-opacity", JSONArray()
                        .put("interpolate").put(JSONArray().put("linear"))
                        .put(JSONArray().put("zoom"))
                        .put(14.0).put(0.0)
                        .put(14.6).put(0.92))
                })
            })
            // Highway route shields (crisp viewport-aligned badges, short refs only, hierarchy-sorted)
            put(JSONObject().apply {
                put("id", "highway-shields")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "transportation_name")
                put("minzoom", 11)
                put("filter", JSONArray()
                    .put("all")
                    .put(JSONArray().put("match")
                        .put(JSONArray().put("get").put("class"))
                        .put(JSONArray().put("motorway").put("trunk").put("primary"))
                        .put(true)
                        .put(false))
                    .put(JSONArray().put("has").put("ref"))
                    .put(JSONArray().put("<=")
                        .put(JSONArray().put("length").put(JSONArray().put("to-string").put(JSONArray().put("get").put("ref"))))
                        .put(8)))
                put("layout", JSONObject().apply {
                    put("symbol-placement", "line")
                    put("symbol-spacing", 460)
                    put("symbol-sort-key", JSONArray()
                        .put("match")
                        .put(JSONArray().put("get").put("class"))
                        .put("motorway").put(1)
                        .put("trunk").put(2)
                        .put("primary").put(3)
                        .put(4))
                    put("text-field", JSONArray().put("get").put("ref"))
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", expZoomWidth(1.2, 11 to 10.5, 16 to 12.5))
                    put("text-rotation-alignment", "viewport")
                    put("text-pitch-alignment", "viewport")
                    put("text-padding", 10)
                })
                put("paint", JSONObject().apply {
                    put("text-color", if (isDark) "#F5D68B" else "#FFFFFF")
                    put("text-halo-color", if (isDark) "#0B2820" else "#0D4A38")
                    put("text-halo-width", 2.8)
                    put("text-halo-blur", 0.15)
                })
            })
            // Road labels (priority-sorted so motorways/arterials always beat minor streets & alleys)
            put(JSONObject().apply {
                put("id", "road-labels")
                put("type", "symbol")
                put("source", "openmaptiles")
                put("source-layer", "transportation_name")
                put("minzoom", 12)
                put("layout", JSONObject().apply {
                    put("symbol-placement", "line")
                    put("symbol-spacing", 420)
                    put("symbol-sort-key", JSONArray()
                        .put("match")
                        .put(JSONArray().put("get").put("class"))
                        .put("motorway").put(1)
                        .put("trunk").put(2)
                        .put("primary").put(3)
                        .put("secondary").put(4)
                        .put("tertiary").put(5)
                        .put("minor").put(7)
                        .put("service").put(9)
                        .put(10))
                    put("text-field", labelExpression())
                    put("text-font", JSONArray().put("Noto Sans Bold"))
                    put("text-size", expZoomWidth(1.2, 12 to 11.0, 16 to 13.5))
                    put("text-padding", 6)
                    put("text-max-angle", 30)
                })
                put("paint", JSONObject().apply {
                    put("text-color", textColor)
                    put("text-halo-color", textHalo)
                    put("text-halo-width", when {
                        vividCar -> 2.4
                        isDark -> 2.2
                        else -> 2.0
                    })
                    put("text-halo-blur", if (isDark) 0.4 else 0.2)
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
                    put("symbol-sort-key", JSONArray().put("coalesce").put(JSONArray().put("get").put("rank")).put(10))
                    put("text-padding", 4)
                })
                put("paint", JSONObject().apply {
                    put("text-color", placeColor)
                    put("text-halo-color", textHalo)
                    put("text-halo-width", 2.3)
                    put("text-halo-blur", 0.5)
                })
            })
        }

        return JSONObject().apply {
            put("version", 8)
            put("name", if (isDark) "Sahl Doha Obsidian" else "Sahl Daylight Cream")
            put("glyphs", OPENFREEMAP_GLYPHS)
            put("light", JSONObject().apply {
                put("anchor", "viewport")
                put("color", if (isDark) "#D6D2C4" else "#FFF1D0")
                put("intensity", if (isDark) 0.55 else 0.50)
                put("position", JSONArray().put(1.4).put(215).put(38))
            })
            put("sources", sources)
            put("layers", layers)
        }.toString()
    }
}
