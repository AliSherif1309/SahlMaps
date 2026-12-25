package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.ui.MapRouteRenderer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapClarityAndForkCalloutTest {

    private fun route(id: String, pts: List<GeoPoint>, sec: Int = 600): RoutePlan = RoutePlan(
        destination = PlaceResult(id = id, name = id, address = "", point = pts.last()),
        points = pts,
        steps = emptyList(),
        trafficSections = emptyList(),
        lengthMeters = 5_000,
        travelTimeSeconds = sec,
        trafficDelaySeconds = 0
    )

    // -------------------------------------------------------------------------
    // 1. computeAltRouteCalloutPoint(...) — Early, Mid-Trip, Short, Fallback
    // -------------------------------------------------------------------------

    @Test
    fun computeAltRouteCalloutPoint_earlyFork_anchors150To350mPastDivergence() {
        // 5 km straight north active route (~111m per 0.001 deg lat)
        val active = (0..45).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val forkPt = GeoPoint(25.2820, 51.5300) // ~222m from start

        // Alternative shares first ~222m, then diverges east quickly and runs north for ~4.8 km
        val alt = buildList {
            for (i in 0..2) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2820 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 7..45) add(GeoPoint(25.2800 + k * 0.001, 51.5340))
        }

        val anchor = AlternativeRoutePolicy.computeAltRouteCalloutPoint(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = 0
        )
        assertNotNull(anchor)
        val distFromFork = GeoMath.distanceMeters(forkPt, anchor!!)
        val distFromActive = GeoMath.distanceToPolylineMeters(anchor, active)
        val distFromMidpoint = GeoMath.distanceMeters(alt[alt.size / 2], anchor)

        assertTrue("Expected callout near early fork (150..380m), got ${distFromFork}m", distFromFork in 150.0..380.0)
        assertTrue("Expected callout clearly separated from active route (>=28m), got ${distFromActive}m", distFromActive >= 28.0)
        assertTrue("Expected callout far closer than distant route midpoint, got distFromMidpoint=${distFromMidpoint}m", distFromMidpoint > 1500.0)
    }

    @Test
    fun computeAltRouteCalloutPoint_midTripFork_skipsTraversedPrefixAndAnchorsAheadOfDriver() {
        // 8 km north-south active route (80 points, ~111m spacing)
        val active = (0..80).map { i -> GeoPoint(25.2500 + i * 0.001, 51.5300) }
        // Driver is already 3.3 km into the trip (index 30, lat 25.2800)
        val traversedIdx = 30
        val driverPos = active[traversedIdx]
        val upcomingForkPt = GeoPoint(25.2850, 51.5300) // index 35 (~555m ahead of driver)

        // Alt shares the route from start up to index 35, then forks east for the remaining 4.5 km
        val alt = buildList {
            for (i in 0..35) add(GeoPoint(25.2500 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2850 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 40..80) add(GeoPoint(25.2500 + k * 0.001, 51.5340))
        }

        val anchor = AlternativeRoutePolicy.computeAltRouteCalloutPoint(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = traversedIdx
        )
        assertNotNull(anchor)
        // Must NEVER be placed behind the driver near trip start!
        assertTrue(
            "Expected callout north (ahead) of driver (${driverPos.lat}), got ${anchor!!.lat}",
            anchor.lat > upcomingForkPt.lat
        )
        val distFromFork = GeoMath.distanceMeters(upcomingForkPt, anchor)
        assertTrue("Expected callout 150..380m past mid-trip fork, got ${distFromFork}m", distFromFork in 150.0..380.0)
    }

    @Test
    fun computeAltRouteCalloutPoint_shortForkUnder300m_anchorsAtMidpointOfDivergedBranch() {
        // Straight active route going north every 50m (~0.00045 deg lat)
        val active = (0..40).map { i -> GeoPoint(25.2800 + i * 0.00045, 51.5300) }
        // Short ~200m east bypass between index 4 and index 8 (offset ~80m east, ~0.0008 deg lon)
        val alt = active.mapIndexed { idx, pt ->
            when (idx) {
                5, 6, 7 -> GeoPoint(pt.lat, pt.lon + 0.0008)
                else -> pt
            }
        }

        val anchor = AlternativeRoutePolicy.computeAltRouteCalloutPoint(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = 0
        )
        assertNotNull(anchor)
        val expectedMid = alt[6] // center of the short 200m bypass
        val errM = GeoMath.distanceMeters(expectedMid, anchor!!)
        val sepFromActive = GeoMath.distanceToPolylineMeters(anchor, active)
        assertTrue("Expected short fork callout near branch midpoint (<=55m), got ${errM}m", errM <= 55.0)
        assertTrue("Expected short fork callout separated from active route (>=50m), got ${sepFromActive}m", sepFromActive >= 50.0)
    }

    @Test
    fun computeAltRouteCalloutPoint_overlappingFallbackAndEdgeCases_areSafe() {
        assertNull(AlternativeRoutePolicy.computeAltRouteCalloutPoint(emptyList(), emptyList()))

        val single = listOf(GeoPoint(25.2850, 51.5300))
        assertEquals(single.first(), AlternativeRoutePolicy.computeAltRouteCalloutPoint(single, single))

        // Completely overlapping 4 km routes (0m separation) -> falls back to early-route point, not distant midpoint
        val shared = (0..40).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val fallbackAnchor = AlternativeRoutePolicy.computeAltRouteCalloutPoint(
            altPoints = shared,
            activePoints = shared,
            activeTraversedIndex = 0
        )
        assertNotNull(fallbackAnchor)
        val distFromStart = GeoMath.distanceMeters(shared.first(), fallbackAnchor!!)
        assertTrue("Fallback anchor should be an early-route point (<=300m from start), got ${distFromStart}m", distFromStart in 100.0..300.0)
    }

    @Test
    fun tapHitTarget_alignsWithComputedCalloutAnchor() {
        val activePts = (0..30).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val altPts = buildList {
            for (i in 0..3) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2830 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 8..30) add(GeoPoint(25.2800 + k * 0.001, 51.5340))
        }
        val anchor = AlternativeRoutePolicy.computeAltRouteCalloutPoint(altPts, activePts, 0)!!
        val alts = listOf(route("active", activePts, 600), route("alt", altPts, 720))
        assertEquals(28f, AlternativeRoutePolicy.TAP_TOLERANCE_DP, 0.001f)
        assertEquals(
            1,
            AlternativeRoutePolicy.findTappedAlternativeIndex(
                tapPoint = anchor,
                alternatives = alts,
                selectedIndex = 0,
                maxDistanceMeters = 60.0
            )
        )
    }

    // -------------------------------------------------------------------------
    // 2. OpenFreeMap Night Palette & Active/Alt Route Ribbon Contrast
    // -------------------------------------------------------------------------

    @Test
    fun openFreeMapNightPalette_eliminatesNeonCyanAndDecluttersServiceRoads() {
        val darkPhone = JSONObject(
            SahlMapStyles.buildStyleJson(
                theme = SahlMapStyles.MapTheme.DOHA_DUSK,
                showTraffic = false,
                tomtomApiKey = "",
                highContrastCar = false
            )
        )
        fun layerPaint(root: JSONObject, id: String): JSONObject {
            val arr = root.getJSONArray("layers")
            return (0 until arr.length()).map { arr.getJSONObject(it) }
                .first { it.getString("id") == id }
                .getJSONObject("paint")
        }

        assertEquals("#4A6960", layerPaint(darkPhone, "road-highway").getString("line-color"))
        assertEquals("#101B18", layerPaint(darkPhone, "road-motorway-casing").getString("line-color"))
        assertEquals("#3D5A52", layerPaint(darkPhone, "road-primary").getString("line-color"))
        assertEquals("#344F47", layerPaint(darkPhone, "road-secondary").getString("line-color"))
        assertEquals("#101B18", layerPaint(darkPhone, "road-casing").getString("line-color"))
        assertEquals("#2C433C", layerPaint(darkPhone, "road-minor").getString("line-color"))
        assertEquals("#253832", layerPaint(darkPhone, "road-service").getString("line-color"))

        // Service roads have reduced opacity at driving zoom in Night mode
        val serviceOpacity = layerPaint(darkPhone, "road-service").getJSONArray("line-opacity")
        assertEquals("interpolate", serviceOpacity.getString(0))
        assertTrue("Service road Night opacity should stay quiet (<= 0.65)", serviceOpacity.getDouble(serviceOpacity.length() - 1) <= 0.65)

        // Route ribbon tokens: wide dark casing #071A15 + vivid emerald #1FD199 vs sleek Champagne Gold #F0CE74 alt
        assertEquals("#071A15", MapRouteRenderer.NIGHT_ROUTE_CASING_COLOR)
        assertEquals("#1FD199", MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR)
        assertEquals("#EF5350", MapRouteRenderer.NIGHT_ALT_ROUTE_COLOR)
        assertEquals("#EF5350", MapRouteRenderer.DAY_ALT_ROUTE_COLOR)
        assertEquals("#0B1F1A", MapRouteRenderer.ALT_ROUTE_CASING_COLOR)
        assertEquals("#6E5A28", MapRouteRenderer.DAY_ALT_ROUTE_CASING_COLOR)
    }

    // -------------------------------------------------------------------------
    // 3. TomTom Vector Driving Style URL, Fallback Chain & Layer Classifier
    // -------------------------------------------------------------------------

    @Test
    fun tomtomVectorStyle_buildsDrivingNightDayAndSafeOpenFreeMapFallbackChain() {
        val nightDriving = SahlMapStyles.tomtomVectorStyleUrl(
            apiKey = "tt-key",
            isDark = true,
            showTraffic = true,
            variant = SahlMapStyles.TomTomVectorVariant.DRIVING
        )
        assertTrue(nightDriving.contains("api.tomtom.com/style/1/style/"))
        assertTrue(nightDriving.contains("map=2/basic_street-dark-driving"))
        assertTrue(nightDriving.contains("poi=2/poi_dark"))
        assertTrue(nightDriving.contains("traffic_flow=2/flow_relative-dark"))

        val dayDriving = SahlMapStyles.tomtomVectorStyleUrl(
            apiKey = "tt-key",
            isDark = false,
            showTraffic = false,
            variant = SahlMapStyles.TomTomVectorVariant.DRIVING
        )
        assertTrue(dayDriving.contains("map=2/basic_street-light-driving"))
        assertTrue(dayDriving.contains("poi=2/poi_light"))
        assertFalse(dayDriving.contains("traffic_flow="))

        // Full TomTom fallback chain: Driving -> Classic -> OpenFreeMap inline JSON
        val chain = SahlMapStyles.buildStyleFallbackChain(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = true,
            tomtomApiKey = "tt-key",
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
        )
        assertEquals(3, chain.size)
        assertTrue(chain[0] is SahlMapStyles.ResolvedStyleSource.VectorUri)
        assertEquals(SahlMapStyles.TomTomVectorVariant.DRIVING, (chain[0] as SahlMapStyles.ResolvedStyleSource.VectorUri).variant)
        assertTrue(chain[1] is SahlMapStyles.ResolvedStyleSource.VectorUri)
        assertEquals(SahlMapStyles.TomTomVectorVariant.CLASSIC, (chain[1] as SahlMapStyles.ResolvedStyleSource.VectorUri).variant)
        assertTrue(chain[2] is SahlMapStyles.ResolvedStyleSource.InlineJson)
        assertTrue((chain[2] as SahlMapStyles.ResolvedStyleSource.InlineJson).json.contains("\"openmaptiles\""))

        // Without API key, falls back directly to OpenFreeMap
        val noKeyChain = SahlMapStyles.buildStyleFallbackChain(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = false,
            tomtomApiKey = "",
            mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
        )
        assertEquals(1, noKeyChain.size)
        assertTrue(noKeyChain[0] is SahlMapStyles.ResolvedStyleSource.InlineJson)
    }

    @Test
    fun classifyTomTomLayer_fixesDarkLabelsDeepensNightContrastAndPreservesRoadsAndSahlOverlays() {
        assertEquals(
            SahlMapStyles.TomTomLayerRole.TEXT_SYMBOL,
            SahlMapStyles.classifyTomTomLayer("POI - Hospital", "symbol", "Point of Interest", hasTextField = true)
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.TEXT_SYMBOL,
            SahlMapStyles.classifyTomTomLayer("Ministry label", "symbol", "POI", hasTextField = false)
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.BACKGROUND,
            SahlMapStyles.classifyTomTomLayer("background", "background")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.WATER_FILL,
            SahlMapStyles.classifyTomTomLayer("Water polygon", "fill", "Water")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.PARK_FILL,
            SahlMapStyles.classifyTomTomLayer("City Park", "fill", "Park")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.LAND_FILL,
            SahlMapStyles.classifyTomTomLayer("Built-up area", "fill", "Built-up")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT,
            SahlMapStyles.classifyTomTomLayer("Building Footprint", "fill", "Buildings")
        )
        // Classify TomTom road lines for live dark-contrast presets while preserving traffic, arrows, and Sahl overlays
        assertEquals(
            SahlMapStyles.TomTomLayerRole.ROAD_MOTORWAY_LINE,
            SahlMapStyles.classifyTomTomLayer("Motorway line", "line", "Motorway")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.PRESERVE,
            SahlMapStyles.classifyTomTomLayer("Traffic flow line", "line", "Traffic flow")
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.PRESERVE,
            SahlMapStyles.classifyTomTomLayer("One-way arrow", "symbol", "Road", hasTextField = false)
        )
        assertEquals(
            SahlMapStyles.TomTomLayerRole.PRESERVE,
            SahlMapStyles.classifyTomTomLayer("sahl-alt-eta-pills", "symbol", null, hasTextField = true)
        )

        // Verify exact Balanced Night polish tokens
        assertEquals("#E8F2EE", SahlMapStyles.TOMTOM_NIGHT_TEXT_COLOR)
        assertEquals("#0A1613", SahlMapStyles.TOMTOM_NIGHT_TEXT_HALO_COLOR)
        assertEquals(1.8f, SahlMapStyles.TOMTOM_NIGHT_TEXT_HALO_WIDTH, 0.001f)
    }
}
