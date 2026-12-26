package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.RoutingCoordinator
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingAccuracyAltColorsBatteryV258Test {

    private val dest = PlaceResult("dest", "Lusail Marina", "Doha, Qatar", GeoPoint(25.3900, 51.5300))

    // -------------------------------------------------------------------------
    // 1. Long-Segment & Roundabout Map-Matching (Fixes 65m Turn-Vertex Freeze)
    // -------------------------------------------------------------------------

    @Test
    fun snapToPolylineBearingAware_neverFreezesAtEndOfLongHighwaySegment() {
        // Segment 0 is a 450m straight highway stretch (> 260m window), followed by a right turn east (Segment 1)
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.28405, 51.5300) // ~450m north
        val p2 = GeoPoint(25.28405, 51.5330) // ~300m east after turning right
        val geom = GeoMath.precomputeRoute(listOf(p0, p1, p2))

        // Driver has just turned right onto segment 1 (25m east of corner), hintSegmentIndex is still 0!
        val driverAfterTurn = GeoPoint(25.28405, 51.53025)
        val snap = GeoMath.snapToPolylineBearingAware(
            point = driverAfterTurn,
            geom = geom,
            hintSegmentIndex = 0,
            bearingDeg = 90f,
            hasValidBearing = true,
            maxForwardWindowMeters = 260.0,
            hintAlongMeters = 440.0,
            speedMps = 20f
        )
        assertEquals("Must immediately advance to segment 1 past a >260m highway segment", 1, snap.segmentIndex)
        assertTrue("Off-route distance should be near 0m, was ${snap.distanceOffRouteMeters}", snap.distanceOffRouteMeters < 3.0)
    }

    @Test
    fun snapToPolylineBearingAware_neverFreezesAtPreRoundaboutSegmentLongerThan70m() {
        // Segment 0 is 110m leading into a roundabout (where maxForwardWindowMeters = 70m)
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2810, 51.5300) // ~111m north
        val p2 = GeoPoint(25.2812, 51.5302) // roundabout entry arc
        val p3 = GeoPoint(25.2814, 51.5300)
        val geom = GeoMath.precomputeRoute(listOf(p0, p1, p2, p3))

        val insideRoundabout = GeoPoint(25.28115, 51.53015)
        val snap = GeoMath.snapToPolylineBearingAware(
            point = insideRoundabout,
            geom = geom,
            hintSegmentIndex = 0,
            bearingDeg = 42f,
            hasValidBearing = true,
            maxForwardWindowMeters = NavigationEngine.ROUNDABOUT_SNAP_FORWARD_WINDOW_M,
            hintAlongMeters = 105.0,
            speedMps = 8f
        )
        assertEquals("Must enter roundabout segment 1 even when approach segment > 70m", 1, snap.segmentIndex)
    }

    // -------------------------------------------------------------------------
    // 2. Strict Post-Maneuver Step Advance (No Premature 22m-Early Turn Flip)
    // -------------------------------------------------------------------------

    @Test
    fun shouldAdvanceStep_neverAdvancesPrematurely20mBeforeTurn() {
        val turnPt = GeoPoint(25.2820, 51.5300)
        val turnStep = NavStep(
            point = turnPt,
            routeOffsetMeters = 200,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right onto Al Waab St"
        )
        // Driver is 18m BEFORE the turn (along = 182m), still heading north (0 deg) approaching the intersection
        val approachingPos = GeoPoint(25.28184, 51.5300)
        val premature = NavigationEngine.shouldAdvanceStep(
            step = turnStep,
            stepIndex = 1,
            scaledAlongMeters = 182.0,
            snappedPos = approachingPos,
            vehicleBearingDeg = 0f,
            hasValidBearing = true,
            incomingBearingDeg = 0f,
            outgoingBearingDeg = 90f
        )
        assertFalse("Must NOT advance past turn 18m before reaching it", premature)

        // Once driver reaches the corner (along = 201m) and rotates east (85 deg) onto outgoing leg -> advances cleanly!
        val turnedPos = GeoPoint(25.2820, 51.53005)
        val completed = NavigationEngine.shouldAdvanceStep(
            step = turnStep,
            stepIndex = 1,
            scaledAlongMeters = 201.0,
            snappedPos = turnedPos,
            vehicleBearingDeg = 85f,
            hasValidBearing = true,
            incomingBearingDeg = 0f,
            outgoingBearingDeg = 90f
        )
        assertTrue("Should advance cleanly once rotated onto outgoing leg at the turn", completed)

        // Past routeOffsetMeters + 12m -> always advances
        val pastOffset = NavigationEngine.shouldAdvanceStep(
            step = turnStep,
            stepIndex = 1,
            scaledAlongMeters = 215.0,
            snappedPos = GeoPoint(25.2820, 51.53015),
            vehicleBearingDeg = 90f,
            hasValidBearing = true,
            incomingBearingDeg = 0f,
            outgoingBearingDeg = 90f
        )
        assertTrue(pastOffset)
    }

    // -------------------------------------------------------------------------
    // 3. Google Routes & TomTom Parsing + RouteStepAligner
    // -------------------------------------------------------------------------

    @Test
    fun googleRoutes_disambiguatesMergeDirection_promotesStep0ToDepart_andExtractsStreet() {
        assertEquals(
            ManeuverKind.SLIGHT_RIGHT,
            GoogleRoutesClient.mapManeuver("MERGE", "Merge right onto Lusail Expy")
        )
        assertEquals(
            ManeuverKind.SLIGHT_LEFT,
            GoogleRoutesClient.mapManeuver("MERGE", "اندمج يسارًا إلى طريق الشمال")
        )

        val json = """
            {
              "routes": [
                {
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "distanceMeters": 3000,
                  "duration": "300s",
                  "staticDuration": "200s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "legs": [
                    {
                      "steps": [
                        {
                          "distanceMeters": 1000,
                          "staticDuration": "80s",
                          "startLocation": { "latLng": { "latitude": 38.5, "longitude": -120.2 } },
                          "navigationInstruction": {
                            "instructions": "Head north on Salwa Rd"
                          }
                        },
                        {
                          "distanceMeters": 2000,
                          "staticDuration": "120s",
                          "startLocation": { "latLng": { "latitude": 40.7, "longitude": -120.95 } },
                          "navigationInstruction": {
                            "maneuver": "MERGE",
                            "instructions": "Merge right onto Doha Expressway"
                          }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val plan = GoogleRoutesClient.parseRoutesResponse(json, dest).first()
        assertEquals("Missing step 0 maneuver must become DEPART", ManeuverKind.DEPART, plan.steps[0].maneuver)
        assertEquals("Salwa Rd", plan.steps[0].street)
        assertEquals(ManeuverKind.SLIGHT_RIGHT, plan.steps[1].maneuver)
        assertEquals("Doha Expressway", plan.steps[1].street)
        // Traffic-scaled offsetSeconds: 80s * (300/200) = 120s
        assertEquals(120, plan.steps[1].routeOffsetSeconds)
    }

    @Test
    fun tomtom_mapsServiceRoadSwitchAndMainRoadMergeUsingTurnAngle() {
        assertEquals(
            ManeuverKind.EXIT_RIGHT,
            TomTomClient.mapManeuver("SWITCH_PARALLEL_ROAD", turnAngleDeg = 22f, instruction = "Take the service road")
        )
        assertEquals(
            ManeuverKind.SLIGHT_LEFT,
            TomTomClient.mapManeuver("SWITCH_MAIN_ROAD", turnAngleDeg = -20f, instruction = "Enter main road")
        )
        val url = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.28, 51.53),
            destination = GeoPoint(25.32, 51.50),
            language = "en-US",
            apiKey = "k"
        )
        assertTrue(url.contains("departAt=now"))
        assertTrue(url.contains("routeRepresentation=polyline"))
    }

    @Test
    fun routingCoordinator_fallsBackToGoogleOnTomTomTransientFailure() = runTest {
        RoutingCoordinator.resetCircuitBreakers()
        val fallbackPlan = RoutePlan(
            destination = dest,
            points = listOf(GeoPoint(25.28, 51.53), dest.point),
            steps = emptyList(),
            trafficSections = emptyList(),
            lengthMeters = 1200,
            travelTimeSeconds = 120,
            trafficDelaySeconds = 0
        )
        val outcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
            googleApiKey = "valid-google-key",
            tomtomApiKey = "valid-tt-key",
            googleCall = { Result.success(listOf(fallbackPlan)) },
            tomtomCall = { Result.failure(IllegalStateException("TomTom service error (HTTP 503)")) }
        )
        assertTrue("Transient TomTom 503 must fall back to Google", outcome.result.isSuccess)
        assertEquals(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, outcome.usedEngine)
    }

    // -------------------------------------------------------------------------
    // 4. Compound Back-to-Back Voice Prompts, Exit Voice & Unified Lane Guidance
    // -------------------------------------------------------------------------

    @Test
    fun compoundVoicePrompt_announcesBackToBackTurnsInEnglishAndArabic() {
        val exitStep = NavStep(
            point = GeoPoint(25.2800, 51.5300),
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Keep right onto ramp",
            exitNumber = "14"
        )
        val quickLeft = NavStep(
            point = GeoPoint(25.2810, 51.5305),
            routeOffsetMeters = 620,
            maneuver = ManeuverKind.TURN_LEFT,
            instruction = "Turn left onto Al Waab St"
        )
        val en = NavigationEngine.formatCompoundSpokenStep(exitStep, quickLeft, speedKmh = 80, isArabic = false)
        assertTrue("Should weave exit number into spoken text: $en", en.contains("Exit 14"))
        assertTrue("Should chain quick next turn with 'then': $en", en.contains(", then turn left"))

        val exitAr = exitStep.copy(instruction = "الزم اليمين إلى المنحدر")
        val leftAr = quickLeft.copy(instruction = "انعطف يسارًا إلى شارع الوعب")
        val ar = NavigationEngine.formatCompoundSpokenStep(exitAr, leftAr, speedKmh = 80, isArabic = true)
        assertTrue("Should include Arabic exit number: $ar", ar.contains("مخرج 14"))
        assertTrue("Should chain Arabic next turn with 'ثم': $ar", ar.contains("، ثم انعطف يسارًا"))
    }

    @Test
    fun laneGuidancePolicy_supportsRoundaboutsAndHighway850mRange() {
        val rb1 = NavStep(GeoPoint(25.28, 51.53), 200, ManeuverKind.ROUNDABOUT, "Take 1st exit", roundaboutExitNumber = 1)
        val lanes1 = LaneGuidancePolicy.resolveEffectiveLanes(rb1, distanceToStepMeters = 300)
        assertEquals(2, lanes1.size)
        assertTrue(lanes1.last().recommended)
        assertEquals(listOf(LaneArrow.RIGHT), lanes1.last().directions)

        val rb3 = rb1.copy(roundaboutExitNumber = 3)
        val lanes3 = LaneGuidancePolicy.resolveEffectiveLanes(rb3, distanceToStepMeters = 300)
        assertEquals(3, lanes3.size)
        assertTrue(lanes3.first().recommended)
        assertEquals(listOf(LaneArrow.LEFT), lanes3.first().directions)

        val hwyExit = NavStep(GeoPoint(25.28, 51.53), 800, ManeuverKind.EXIT_RIGHT, "Take exit 14", exitNumber = "14")
        val earlyLanes = LaneGuidancePolicy.resolveEffectiveLanes(hwyExit, distanceToStepMeters = 800, speedKmh = 100)
        assertTrue("Highway exit lanes must appear by 800m", earlyLanes.isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // 5. Alternate Route Palette Never Collides With Active Emerald or Traffic Colors
    // -------------------------------------------------------------------------

    @Test
    fun alternateRouteColors_neverCollideWithActiveEmeraldOrTrafficBands() {
        val trafficAndActive = setOf(
            MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR,
            MapRouteRenderer.DAY_ROUTE_CLEAR_COLOR,
            MapRouteRenderer.NIGHT_ROUTE_MOD_COLOR,
            MapRouteRenderer.NIGHT_ROUTE_SLOW_COLOR,
            MapRouteRenderer.NIGHT_ROUTE_HEAVY_COLOR,
            MapRouteRenderer.DAY_ROUTE_MOD_COLOR,
            MapRouteRenderer.DAY_ROUTE_SLOW_COLOR,
            MapRouteRenderer.DAY_ROUTE_HEAVY_COLOR
        )
        for (tone in AlternativeRoutePolicy.AltRouteDeltaTone.values()) {
            for (isDark in listOf(true, false)) {
                val color = MapRouteRenderer.resolveAltRouteLineColor(tone, isDark)
                assertFalse("Alt route color $color must NOT collide with active/traffic colors", color in trafficAndActive)
            }
        }
        assertNotEquals(MapRouteRenderer.NIGHT_ALT_FASTER_COLOR, MapRouteRenderer.NIGHT_ALT_ROUTE_COLOR)
    }

    // -------------------------------------------------------------------------
    // 6. Battery Optimizations (Adaptive 30/60 FPS, GeoJSON Trim Throttle, Anti-Jump Ramp)
    // -------------------------------------------------------------------------

    @Test
    fun batteryOptimizations_throttleGeoJsonTrimsAndUse30FpsPhoneCruise() {
        assertEquals(33L, NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS)
        // Boosts cleanly from 30 FPS cruise to 60 FPS during a turn
        assertEquals(
            16L,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 5f,
                dtSec = 0.033f
            )
        )
        // Heavy GeoJSON route trim throttled for small moves (< 8m) and rapid intervals (< 750ms)
        assertFalse(MapRouteRenderer.shouldPerformGeoJsonRouteTrim(elapsedMs = 300L, movedMeters = 6.0))
        assertFalse(MapRouteRenderer.shouldPerformGeoJsonRouteTrim(elapsedMs = 400L, movedMeters = 15.0))
        assertTrue(MapRouteRenderer.shouldPerformGeoJsonRouteTrim(elapsedMs = 750L, movedMeters = 12.0))
        assertTrue(MapRouteRenderer.shouldPerformGeoJsonRouteTrim(elapsedMs = 300L, movedMeters = 32.0))

        // Stationary GNSS profile defined for active-nav red-light stops (2.5s interval, 0m so 4s stall watchdog never thrashes)
        assertTrue(GpsThrottle.NAV_STATIONARY.minTimeMs >= 2000L)
        assertEquals(0f, GpsThrottle.NAV_STATIONARY.minDistanceM, 0.001f)
    }

    @Test
    fun puckAntiJumpFilter_neverSuppressesMonotonicRampDivergence() {
        val snap = PolylineSnap(
            snappedPoint = GeoPoint(25.2800, 51.5300),
            segmentIndex = 0,
            distanceOffRouteMeters = 28.0,
            distanceAlongRouteMeters = 100.0,
            totalRouteLengthMeters = 1000.0
        )
        val res = PuckAntiJumpFilter.evaluateNavFix(
            rawPoint = GeoPoint(25.2800, 51.53028),
            snap = snap,
            segBearingDeg = 0f,
            accuracyMeters = 35f,
            speedMps = 20f,
            bearingDeg = 20f,
            hasValidBearing = true,
            prevPoint = GeoPoint(25.2798, 51.53015),
            prevBearingDeg = 18f,
            prevOffRouteMeters = 15.0,
            dtSec = 1.0,
            wasSnappedOnRoute = true,
            consecutiveSuppressedSpikes = 0
        )
        assertFalse("Consistent ramp divergence (15m -> 28m) must not be suppressed as GPS spike", res.isSuppressedSpike)
        assertFalse(res.keepSnapped)
    }
}
