package com.sahl.maps.nav

import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.data.TravelMode
import com.sahl.maps.ui.MapRouteRenderer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTrafficBandsV227Test {

    private val dest = PlaceResult(
        id = "doha-dest",
        name = "Corniche",
        address = "Doha, Qatar",
        point = GeoPoint(25.3200, 51.5300)
    )

    // -------------------------------------------------------------------------
    // 1. Google Routes API v2: TRAFFIC_ON_POLYLINE + speedReadingIntervals
    // -------------------------------------------------------------------------

    @Test
    fun googleRoutes_requestsTrafficOnPolylineAndParsesSlowAndJamIntervals() {
        val req = JSONObject(
            GoogleRoutesClient.buildRequestJson(
                origin = GeoPoint(25.2800, 51.5300),
                destination = dest.point,
                language = "en-US",
                travelMode = TravelMode.CAR
            )
        )
        assertEquals("TRAFFIC_AWARE", req.getString("routingPreference"))
        val extra = req.getJSONArray("extraComputations")
        val extraList = (0 until extra.length()).map { extra.getString(it) }
        assertTrue("Expected TRAFFIC_ON_POLYLINE in extraComputations", "TRAFFIC_ON_POLYLINE" in extraList)

        val maskFields = GoogleRoutesClient.PRO_TIER_FIELD_MASK.split(",").toSet()
        assertTrue("routes.travelAdvisory.speedReadingIntervals" in maskFields)
        assertTrue("routes.legs.steps" in maskFields)

        // Encoded 4-point polyline:
        // (25.280,51.530), (25.290,51.530), (25.300,51.530), (25.310,51.530)
        // Encode inline via known Google polyline with 3 points -> "_p~iF~ps|U_ulLnnqC_mqNvxq`@" (indices 0, 1, 2)
        // Use proto3 JSON where startPolylinePointIndex=0 is omitted on the first interval!
        val responseJson = """
            {
              "routes": [
                {
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "distanceMeters": 6000,
                  "duration": "600s",
                  "staticDuration": "480s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "travelAdvisory": {
                    "speedReadingIntervals": [
                      { "endPolylinePointIndex": 1, "speed": "SLOW" },
                      { "startPolylinePointIndex": 1, "endPolylinePointIndex": 2, "speed": "TRAFFIC_JAM" }
                    ]
                  },
                  "legs": [{ "steps": [] }]
                }
              ]
            }
        """.trimIndent()

        val plans = GoogleRoutesClient.parseRoutesResponse(responseJson, dest)
        assertEquals(1, plans.size)
        val plan = plans[0]
        assertEquals(120, plan.trafficDelaySeconds)
        assertEquals(2, plan.trafficSections.size)

        val slow = plan.trafficSections[0]
        assertEquals(0, slow.startPointIndex)
        assertEquals(1, slow.endPointIndex)
        assertEquals(CongestionLevel.SLOW, slow.level)
        assertTrue(slow.delaySeconds > 0)

        val jam = plan.trafficSections[1]
        assertEquals(1, jam.startPointIndex)
        assertEquals(2, jam.endPointIndex)
        assertEquals(CongestionLevel.HEAVY, jam.level)
        assertTrue(jam.delaySeconds > 0)
    }

    @Test
    fun googleRoutes_fallsBackToLegTravelAdvisorySpeedReadingIntervals() {
        val responseJson = """
            {
              "routes": [
                {
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "distanceMeters": 5000,
                  "duration": "540s",
                  "staticDuration": "420s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "legs": [
                    {
                      "travelAdvisory": {
                        "speedReadingIntervals": [
                          { "startPolylinePointIndex": 0, "endPolylinePointIndex": 1, "speed": "NORMAL" },
                          { "startPolylinePointIndex": 1, "endPolylinePointIndex": 2, "speed": "SLOW" }
                        ]
                      },
                      "steps": []
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val plans = GoogleRoutesClient.parseRoutesResponse(responseJson, dest)
        assertEquals(1, plans[0].trafficSections.size)
        assertEquals(CongestionLevel.SLOW, plans[0].trafficSections[0].level)
        assertEquals(1, plans[0].trafficSections[0].startPointIndex)
        assertEquals(2, plans[0].trafficSections[0].endPointIndex)
    }

    // -------------------------------------------------------------------------
    // 2. TomTom Routing API: traffic=true, sectionType=traffic, minor/moderate delay
    // -------------------------------------------------------------------------

    @Test
    fun tomtomRouting_requestsTrafficSectionsAndDoesNotIgnoreMinorOrUnknownMagnitudeDelays() {
        val url = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.2800, 51.5300),
            destination = dest.point,
            language = "en-US",
            apiKey = "tt-key",
            travelMode = TravelMode.CAR
        )
        assertTrue(url.contains("traffic=true"))
        assertTrue(url.contains("sectionType=traffic"))

        // Unknown magnitudeOfDelay=0 with delayInSeconds > 0 must NOT be dropped as CLEAR!
        assertEquals(CongestionLevel.MODERATE, TomTomClient.mapTrafficLevel(0, delaySeconds = 25))
        assertEquals(CongestionLevel.SLOW, TomTomClient.mapTrafficLevel(0, delaySeconds = 75))
        assertEquals(CongestionLevel.HEAVY, TomTomClient.mapTrafficLevel(0, delaySeconds = 210))
        assertEquals(CongestionLevel.SLOW, TomTomClient.mapTrafficLevel(0, simpleCategory = "JAM"))
        assertEquals(CongestionLevel.HEAVY, TomTomClient.mapTrafficLevel(0, simpleCategory = "ROAD_CLOSED"))
        assertEquals(CongestionLevel.MODERATE, TomTomClient.mapTrafficLevel(0, routeTrafficDelaySeconds = 120))
        assertEquals(CongestionLevel.SLOW, TomTomClient.mapTrafficLevel(1, delaySeconds = 120))

        val sample = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 6200,
                    "travelTimeInSeconds": 720,
                    "noTrafficTravelTimeInSeconds": 600,
                    "trafficDelayInSeconds": 120
                  },
                  "legs": [
                    {
                      "points": [
                        { "latitude": 25.2800, "longitude": 51.5300 },
                        { "latitude": 25.2900, "longitude": 51.5300 },
                        { "latitude": 25.3000, "longitude": 51.5300 },
                        { "latitude": 25.3100, "longitude": 51.5300 },
                        { "latitude": 25.3200, "longitude": 51.5300 }
                      ]
                    }
                  ],
                  "sections": [
                    {
                      "startPointIndex": 0,
                      "endPointIndex": 1,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 0,
                      "delayInSeconds": 60
                    },
                    {
                      "startPointIndex": 1,
                      "endPointIndex": 2,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 1,
                      "delayInSeconds": 30
                    },
                    {
                      "startPointIndex": 2,
                      "endPointIndex": 3,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 2,
                      "delayInSeconds": 60
                    },
                    {
                      "startPointIndex": 3,
                      "endPointIndex": 4,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 3,
                      "delayInSeconds": 180
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val plan = TomTomClient.parseRouteResponse(sample, dest)
        assertEquals(120, plan.trafficDelaySeconds)
        assertEquals(4, plan.trafficSections.size)
        assertEquals(CongestionLevel.SLOW, plan.trafficSections[0].level)
        assertEquals(CongestionLevel.MODERATE, plan.trafficSections[1].level)
        assertEquals(CongestionLevel.SLOW, plan.trafficSections[2].level)
        assertEquals(CongestionLevel.HEAVY, plan.trafficSections[3].level)
    }

    // -------------------------------------------------------------------------
    // 3. Traffic-Segment Trimming Preservation Along Advancing Car
    // -------------------------------------------------------------------------

    @Test
    fun trafficBandTrimming_preservesUpcomingBandsAndTrimsActiveBandWithoutIndexDrift() {
        // 10-point polyline with a right-angle bend at index 5 (so corner smoothing adds vertices!)
        val rawPts = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2810, 51.5300),
            GeoPoint(25.2820, 51.5300),
            GeoPoint(25.2830, 51.5300),
            GeoPoint(25.2840, 51.5300),
            GeoPoint(25.2850, 51.5300),
            GeoPoint(25.2850, 51.5310),
            GeoPoint(25.2850, 51.5320),
            GeoPoint(25.2850, 51.5330),
            GeoPoint(25.2850, 51.5340)
        )
        val rawTraffic = listOf(
            TrafficSection(startPointIndex = 2, endPointIndex = 4, level = CongestionLevel.SLOW, delaySeconds = 60),
            TrafficSection(startPointIndex = 6, endPointIndex = 9, level = CongestionLevel.HEAVY, delaySeconds = 180)
        )

        val smoothed = MapRouteRenderer.smoothRouteCorners(rawPts)
        val mappedSpans = MapRouteRenderer.mapTrafficSectionsToSmoothed(
            rawSections = rawTraffic,
            origToSmoothed = smoothed.originalToSmoothedIndex,
            smoothedSize = smoothed.points.size
        )
        assertEquals(2, mappedSpans.size)
        val slowSpan = mappedSpans[0]
        val heavySpan = mappedSpans[1]

        // Step A: Car is BEFORE the first traffic band (between raw 0 and 1)
        val sliceBefore = MapRouteRenderer.sliceRouteAtPoint(smoothed.points, GeoPoint(25.2805, 51.5300), 0)!!
        val bandsBefore = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = smoothed.points,
            trafficSections = mappedSpans,
            splitSegmentIndex = sliceBefore.segmentIndex,
            splitPoint = sliceBefore.splitPoint
        )
        assertEquals(1, bandsBefore.slow.size)
        assertEquals(1, bandsBefore.heavy.size)
        // Untouched full SLOW band starts exactly at smoothed[slowSpan.startIdx] and ends at smoothed[slowSpan.endIdx]
        assertEquals(smoothed.points[slowSpan.startIdx], bandsBefore.slow[0].first())
        assertEquals(smoothed.points[slowSpan.endIdx], bandsBefore.slow[0].last())
        assertEquals(smoothed.points[heavySpan.startIdx], bandsBefore.heavy[0].first())
        assertEquals(smoothed.points[heavySpan.endIdx], bandsBefore.heavy[0].last())

        // Step B: Car enters MID-WAY through SLOW band (at lat 25.2825)
        val midSlowCar = GeoPoint(25.2825, 51.5300)
        val sliceMidSlow = MapRouteRenderer.sliceRouteAtPoint(smoothed.points, midSlowCar, sliceBefore.segmentIndex)!!
        val bandsMidSlow = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = smoothed.points,
            trafficSections = mappedSpans,
            splitSegmentIndex = sliceMidSlow.segmentIndex,
            splitPoint = sliceMidSlow.splitPoint
        )
        assertEquals(1, bandsMidSlow.slow.size)
        assertEquals(1, bandsMidSlow.heavy.size)
        // SLOW band trimmed cleanly right at the car's nose; tail endpoint preserved; HEAVY band completely untouched!
        assertEquals(sliceMidSlow.splitPoint.lat, bandsMidSlow.slow[0].first().lat, 1e-5)
        assertEquals(smoothed.points[slowSpan.endIdx], bandsMidSlow.slow[0].last())
        assertEquals(smoothed.points[heavySpan.startIdx], bandsMidSlow.heavy[0].first())
        assertEquals(smoothed.points[heavySpan.endIdx], bandsMidSlow.heavy[0].last())

        // Step C: Car passes SLOW band completely (at corner lat 25.2850, lon 51.5305, before HEAVY band)
        val afterSlowCar = GeoPoint(25.2850, 51.5305)
        val sliceAfterSlow = MapRouteRenderer.sliceRouteAtPoint(smoothed.points, afterSlowCar, sliceMidSlow.segmentIndex)!!
        val bandsAfterSlow = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = smoothed.points,
            trafficSections = mappedSpans,
            splitSegmentIndex = sliceAfterSlow.segmentIndex,
            splitPoint = sliceAfterSlow.splitPoint
        )
        assertTrue("Passed SLOW band must clear", bandsAfterSlow.slow.isEmpty())
        assertEquals("Upcoming HEAVY band must remain preserved", 1, bandsAfterSlow.heavy.size)
        assertEquals(smoothed.points[heavySpan.startIdx], bandsAfterSlow.heavy[0].first())
        assertEquals(smoothed.points[heavySpan.endIdx], bandsAfterSlow.heavy[0].last())

        // Step D: Car is halfway through HEAVY band (lon 51.5325)
        val midHeavyCar = GeoPoint(25.2850, 51.5325)
        val sliceMidHeavy = MapRouteRenderer.sliceRouteAtPoint(smoothed.points, midHeavyCar, sliceAfterSlow.segmentIndex)!!
        val bandsMidHeavy = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = smoothed.points,
            trafficSections = mappedSpans,
            splitSegmentIndex = sliceMidHeavy.segmentIndex,
            splitPoint = sliceMidHeavy.splitPoint
        )
        assertTrue(bandsMidHeavy.slow.isEmpty())
        assertEquals(1, bandsMidHeavy.heavy.size)
        assertEquals(sliceMidHeavy.splitPoint.lon, bandsMidHeavy.heavy[0].first().lon, 1e-5)
        assertEquals(smoothed.points[heavySpan.endIdx], bandsMidHeavy.heavy[0].last())
    }

    // -------------------------------------------------------------------------
    // 4. Route Traffic Layer Z-Order Strictly Above sahl-route-clear & Below Turn Arrow/Puck
    // -------------------------------------------------------------------------

    @Test
    fun routeTrafficLayerZOrder_strictlyAboveActiveRouteLineAndBelowTurnArrowAndPuck() {
        // Canonical core layer order check
        val clearCoreIdx = MapRouteRenderer.ACTIVE_ROUTE_CORE_LAYER_IDS.indexOf(MapRouteRenderer.LYR_ROUTE_CLEAR)
        val modCoreIdx = MapRouteRenderer.ACTIVE_ROUTE_CORE_LAYER_IDS.indexOf(MapRouteRenderer.LYR_ROUTE_MOD)
        val slowCoreIdx = MapRouteRenderer.ACTIVE_ROUTE_CORE_LAYER_IDS.indexOf(MapRouteRenderer.LYR_ROUTE_SLOW)
        val heavyCoreIdx = MapRouteRenderer.ACTIVE_ROUTE_CORE_LAYER_IDS.indexOf(MapRouteRenderer.LYR_ROUTE_HEAVY)
        val turnCoreIdx = MapRouteRenderer.ACTIVE_ROUTE_CORE_LAYER_IDS.indexOf(MapRouteRenderer.LYR_TURN_ARROW_SHADOW)
        assertTrue(clearCoreIdx >= 0)
        assertTrue(clearCoreIdx < modCoreIdx && modCoreIdx < slowCoreIdx && slowCoreIdx < heavyCoreIdx)
        assertTrue(heavyCoreIdx < turnCoreIdx)

        // Optimal stack -> alreadyOptimal = true
        val optimalStack = listOf(
            "background",
            "road-highway",
            MapRouteRenderer.LYR_ROUTE_CASING,
            MapRouteRenderer.LYR_ROUTE_CLEAR,
            MapRouteRenderer.LYR_ROUTE_MOD,
            MapRouteRenderer.LYR_ROUTE_SLOW,
            MapRouteRenderer.LYR_ROUTE_HEAVY,
            MapRouteRenderer.LYR_ROUTE_SHEEN,
            MapRouteRenderer.LYR_ROUTE_CHEVRONS,
            MapRouteRenderer.LYR_TURN_ARROW_SHADOW,
            MapRouteRenderer.LYR_TURN_ARROW_LINE,
            MapRouteRenderer.LYR_TURN_ARROW_HEAD,
            MapRouteRenderer.LYR_CAMERAS,
            MapRouteRenderer.LYR_USER_HALO,
            MapRouteRenderer.LYR_USER_CONE,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val optPlan = MapRouteRenderer.resolveRouteTrafficLayerPlacement(optimalStack)
        assertTrue(optPlan.alreadyOptimal)
        assertFalse(optPlan.activeRouteNeedsReorder)

        // Traffic layers buried UNDER sahl-route-clear -> must be reordered strictly above sahl-route-clear & below sheen/turn arrow
        val buriedUnderEmerald = listOf(
            "background",
            MapRouteRenderer.LYR_ROUTE_CASING,
            MapRouteRenderer.LYR_ROUTE_MOD,
            MapRouteRenderer.LYR_ROUTE_SLOW,
            MapRouteRenderer.LYR_ROUTE_HEAVY,
            MapRouteRenderer.LYR_ROUTE_CLEAR,
            MapRouteRenderer.LYR_ROUTE_SHEEN,
            MapRouteRenderer.LYR_TURN_ARROW_SHADOW,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val buriedPlan = MapRouteRenderer.resolveRouteTrafficLayerPlacement(buriedUnderEmerald)
        assertFalse(buriedPlan.alreadyOptimal)
        assertFalse(buriedPlan.activeRouteNeedsReorder)
        assertEquals(MapRouteRenderer.LYR_ROUTE_SHEEN, buriedPlan.belowLayerId)
        assertEquals(MapRouteRenderer.LYR_ROUTE_CLEAR, buriedPlan.aboveLayerId)

        // Traffic layers accidentally above turn arrow / puck -> must be pulled back below turn arrow
        val aboveTurnArrow = listOf(
            "background",
            MapRouteRenderer.LYR_ROUTE_CASING,
            MapRouteRenderer.LYR_ROUTE_CLEAR,
            MapRouteRenderer.LYR_TURN_ARROW_SHADOW,
            MapRouteRenderer.LYR_ROUTE_MOD,
            MapRouteRenderer.LYR_ROUTE_SLOW,
            MapRouteRenderer.LYR_ROUTE_HEAVY,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val aboveTurnPlan = MapRouteRenderer.resolveRouteTrafficLayerPlacement(aboveTurnArrow)
        assertFalse(aboveTurnPlan.alreadyOptimal)
        assertEquals(MapRouteRenderer.LYR_TURN_ARROW_SHADOW, aboveTurnPlan.belowLayerId)

        // Inverted severity (HEAVY under SLOW) -> must reorder so HEAVY paints over SLOW
        val invertedSeverity = listOf(
            MapRouteRenderer.LYR_ROUTE_CASING,
            MapRouteRenderer.LYR_ROUTE_CLEAR,
            MapRouteRenderer.LYR_ROUTE_HEAVY,
            MapRouteRenderer.LYR_ROUTE_SLOW,
            MapRouteRenderer.LYR_ROUTE_MOD,
            MapRouteRenderer.LYR_TURN_ARROW_SHADOW,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        assertFalse(MapRouteRenderer.resolveRouteTrafficLayerPlacement(invertedSeverity).alreadyOptimal)

        // Active emerald route itself misplaced above turn arrow -> triggers full active core reorder
        val clearAboveTurn = listOf(
            MapRouteRenderer.LYR_TURN_ARROW_SHADOW,
            MapRouteRenderer.LYR_ROUTE_CLEAR,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val reorderPlan = MapRouteRenderer.resolveRouteTrafficLayerPlacement(clearAboveTurn)
        assertFalse(reorderPlan.alreadyOptimal)
        assertTrue(reorderPlan.activeRouteNeedsReorder)
        assertEquals(MapRouteRenderer.LYR_TURN_ARROW_SHADOW, reorderPlan.belowLayerId)
    }

    // -------------------------------------------------------------------------
    // 5. Live Traffic Refresh During Active Navigation
    // -------------------------------------------------------------------------

    @Test
    fun refreshActiveRouteTraffic_projectsPolledTrafficAheadOfTraversedIndexAndUpdatesDelay() {
        // 21-point straight north active route (~2.2 km)
        val activePts = (0..20).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val activeRoute = RoutePlan(
            destination = dest,
            points = activePts,
            steps = emptyList(),
            trafficSections = emptyList(),
            lengthMeters = 2_200,
            travelTimeSeconds = 300,
            trafficDelaySeconds = 0
        )

        // Driver is already at index 8 (~888m into trip); periodic poll runs from index 8 -> 20
        val traversedIdx = 8
        val polledPts = (8..20).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        // Polled route reports a new SLOW section from polled index 2..5 (= active index 10..13)
        // and a HEAVY jam from polled index 7..10 (= active index 15..18)
        val polledMatching = RoutePlan(
            destination = dest,
            points = polledPts,
            steps = emptyList(),
            trafficSections = listOf(
                TrafficSection(startPointIndex = 2, endPointIndex = 5, level = CongestionLevel.SLOW, delaySeconds = 70),
                TrafficSection(startPointIndex = 7, endPointIndex = 10, level = CongestionLevel.HEAVY, delaySeconds = 140)
            ),
            lengthMeters = 1_320,
            travelTimeSeconds = 360,
            trafficDelaySeconds = 210
        )

        val updated = NavigationEngine.refreshActiveRouteTraffic(
            activeRoute = activeRoute,
            polledPlans = listOf(polledMatching),
            traversedPointIndex = traversedIdx
        )
        assertEquals(210, updated.trafficDelaySeconds)
        assertEquals(2, updated.trafficSections.size)

        val slow = updated.trafficSections[0]
        assertEquals(CongestionLevel.SLOW, slow.level)
        assertTrue("SLOW must be projected ahead of traversedIdx=8, got ${slow.startPointIndex}", slow.startPointIndex in 9..11)
        assertTrue("SLOW end must align near active idx 13, got ${slow.endPointIndex}", slow.endPointIndex in 12..14)

        val jam = updated.trafficSections[1]
        assertEquals(CongestionLevel.HEAVY, jam.level)
        assertTrue("HEAVY must align near active idx 15, got ${jam.startPointIndex}", jam.startPointIndex in 14..16)
        assertTrue("HEAVY end must align near active idx 18, got ${jam.endPointIndex}", jam.endPointIndex in 17..19)

        // Re-running with identical conditions returns the exact same RoutePlan instance (zero churn)
        val unchanged = NavigationEngine.refreshActiveRouteTraffic(
            activeRoute = updated,
            polledPlans = listOf(polledMatching),
            traversedPointIndex = traversedIdx
        )
        assertSame(updated, unchanged)

        // If polled plan only contains a diverging alternative (different road 500m east), active route stays untouched
        val divergingPts = (8..20).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5360) }
        val divergingPlan = polledMatching.copy(points = divergingPts, trafficDelaySeconds = 999)
        val untouched = NavigationEngine.refreshActiveRouteTraffic(
            activeRoute = updated,
            polledPlans = listOf(divergingPlan),
            traversedPointIndex = traversedIdx
        )
        assertSame(updated, untouched)
    }
}
