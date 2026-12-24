package com.sahl.maps.nav

import android.content.res.Configuration
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.VehiclePuckStyle
import com.sahl.maps.ui.CameraIconRenderer
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavAvatarRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoadTestFixesV236Test {

    // ── 1. High-Contrast White Navigation Arrow Puck ─────────────────────────────────────────

    @Test
    fun whiteNavigationArrowPuck_usesPureWhiteFillAndDarkEmeraldBorder() {
        assertEquals(0xFFFFFFFF.toInt(), NavAvatarRenderer.ARROW_FILL_COLOR)
        assertEquals(0xFF071A14.toInt(), NavAvatarRenderer.ARROW_BORDER_COLOR)

        val ctx = RuntimeEnvironment.getApplication()
        NavAvatarRenderer.init(ctx)
        val bmp = NavAvatarRenderer.renderVehiclePuck(VehiclePuckStyle.PEARL_WHITE)
        assertEquals(256, bmp.width)
        assertEquals(256, bmp.height)

        var sawPureWhite = false
        var sawDarkEmerald = false
        for (y in 0 until bmp.height step 2) {
            for (x in 0 until bmp.width step 2) {
                val px = bmp.getPixel(x, y)
                if (px == 0xFFFFFFFF.toInt()) sawPureWhite = true
                if (px == 0xFF071A14.toInt()) sawDarkEmerald = true
            }
        }
        assertTrue("Expected crisp pure white (#FFFFFF) arrow fill", sawPureWhite)
        assertTrue("Expected thick dark emerald (#071A14) border", sawDarkEmerald)
    }

    // ── 2. Zero-Lag Puck, Fix Age Compensation & Instant Post-Turn Lock-On ───────────────────

    @Test
    fun gpsFixAgeCompensation_clampsBetweenZeroAndOneSecond() {
        assertEquals(0.0, NavigationEngine.computeFixAgeSec(0L, 5_000_000_000L), 1e-6)
        assertEquals(0.0, NavigationEngine.computeFixAgeSec(5_000_000_000L, 4_000_000_000L), 1e-6)
        assertEquals(0.4, NavigationEngine.computeFixAgeSec(1_000_000_000L, 1_400_000_000L), 1e-6)
        assertEquals(1.0, NavigationEngine.computeFixAgeSec(1_000_000_000L, 4_500_000_000L), 1e-6)
    }

    @Test
    fun forwardExtrapolation_enforcesSpeedFloorCapsBrakingAndTurnOvershootGuard() {
        // Below 1.5 m/s -> zero extrapolation
        assertEquals(0.0, NavigationEngine.computeForwardExtrapolationMeters(1.2f, null, 0.8, 0.0, null), 1e-6)

        // Normal cruise at 10 m/s for 0.8s -> 8m
        assertEquals(8.0, NavigationEngine.computeForwardExtrapolationMeters(10f, 10f, 0.8, 0.0, 100.0), 0.01)

        // Capped at <= 1.2s even if age + dtExtra > 1.2s (10 m/s * 1.2s = 12m)
        assertEquals(12.0, NavigationEngine.computeForwardExtrapolationMeters(10f, 10f, 1.0, 0.8, 200.0), 0.01)

        // Capped at <= 30m at high highway speed (35 m/s * 1.2s = 42m -> 30m)
        assertEquals(30.0, NavigationEngine.computeForwardExtrapolationMeters(35f, 35f, 1.0, 0.2, 500.0), 0.01)

        // Turn-overshoot guard: within <= 15m of next turn -> 0m
        assertEquals(0.0, NavigationEngine.computeForwardExtrapolationMeters(12f, 12f, 0.8, 0.0, 15.0), 1e-6)
        assertEquals(0.0, NavigationEngine.computeForwardExtrapolationMeters(12f, 12f, 0.8, 0.0, 8.0), 1e-6)

        // Turn-overshoot guard: 21m from turn -> capped at 6m (21 - 15)
        assertEquals(6.0, NavigationEngine.computeForwardExtrapolationMeters(20f, 20f, 0.8, 0.0, 21.0), 0.01)

        // Braking taper reduces lead cleanly
        val cruise = NavigationEngine.computeForwardExtrapolationMeters(15f, 15f, 0.8, 0.0, 200.0)
        val braking = NavigationEngine.computeForwardExtrapolationMeters(15f, 18f, 0.8, 0.0, 200.0)
        assertTrue("Expected braking ($braking) < cruise ($cruise)", braking < cruise)
    }

    @Test
    fun instantPostTurnLockOn_commitsOntoPostTurnLegOnlyAfterBearingRotates() {
        val start = GeoPoint(25.2800, 51.5300)
        val corner = GeoPoint(25.2810, 51.5300) // ~111m North
        val eastEnd = GeoPoint(25.2810, 51.5312) // ~120m East
        val geom = GeoMath.precomputeRoute(listOf(start, corner, eastEnd))
        val turnStep = NavStep(
            point = corner,
            routeOffsetMeters = 111,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right"
        )

        // Approaching straight North (0°) 15m before corner -> must NOT lock prematurely
        val beforeTurn = GeoPoint(25.28086, 51.5300)
        val preLock = NavigationEngine.findPostTurnLockSnap(
            point = beforeTurn,
            geom = geom,
            activeStep = turnStep,
            currentBearingDeg = 0f,
            hasValidBearing = true,
            speedMps = 8f
        )
        assertNull("Should not prematurely lock onto post-turn leg before bearing rotates", preLock)

        // Turning East (80° — within ±35° of 90° leg) within 25m of corner -> immediate lock onto seg 1!
        val midTurn = GeoPoint(25.28098, 51.53008)
        val locked = NavigationEngine.findPostTurnLockSnap(
            point = midTurn,
            geom = geom,
            activeStep = turnStep,
            currentBearingDeg = 80f,
            hasValidBearing = true,
            speedMps = 6f
        )
        assertNotNull("Expected instant lock onto post-turn leg", locked)
        assertEquals(1, locked!!.segmentIndex)
    }

    // ── 3. Higher Bird's-Eye Approach-Turn Camera ────────────────────────────────────────────

    @Test
    fun birdseyeApproachCamera_flattensPitchAndZoomsInAt80mThenReturnsToCruise() {
        val far = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.CRUISE, 80f, 600, ManeuverKind.TURN_RIGHT)
        val near80 = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.NEAR, 80f, 80, ManeuverKind.TURN_RIGHT)
        val roundabout80 = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.NEAR, 60f, 80, ManeuverKind.ROUNDABOUT)

        assertTrue("Cruise pitch should stay 3D (> 45°), got ${far.pitch}", far.pitch > 45.0)
        assertTrue("Turn pitch at 80m should be 22..26°, got ${near80.pitch}", near80.pitch in 22.0..26.0)
        assertTrue("Turn zoom at 80m should be 17.6..18.2, got ${near80.zoom}", near80.zoom in 17.6..18.2)
        assertTrue("Roundabout pitch at 80m should be 22..26°, got ${roundabout80.pitch}", roundabout80.pitch in 22.0..26.0)
        assertTrue("Roundabout zoom at 80m should be 17.6..18.2, got ${roundabout80.zoom}", roundabout80.zoom in 17.6..18.2)

        // Phone helper matches same bird's-eye envelope
        val (phoneZoom, phonePitch) = MapRouteRenderer.navAdaptiveCamera(80f, 80, ManeuverKind.EXIT_RIGHT)
        assertTrue("Phone zoom at 80m should be 17.6..18.2, got $phoneZoom", phoneZoom in 17.6..18.2)
        assertTrue("Phone pitch at 80m should be 22..26°, got $phonePitch", phonePitch in 22.0..26.0)
    }

    // ── 4. Highway Exit Number Coverage & OSM Enrichment ─────────────────────────────────────

    @Test
    fun exitNumberExtraction_supportsEnglishArabicAndArabicIndicAndLetteredExits() {
        assertEquals("14", HighwayExitHelper.extractFromInstruction("Take exit 14 toward Al Wakrah", ManeuverKind.EXIT_RIGHT))
        assertEquals("29B", HighwayExitHelper.extractFromInstruction("Keep right at exit 29B", ManeuverKind.EXIT_RIGHT))
        assertEquals("29B", HighwayExitHelper.extractFromInstruction("Keep right at exit 29 b toward Lusail", ManeuverKind.SLIGHT_RIGHT))
        assertEquals("14", HighwayExitHelper.extractFromInstruction("مخرج 14 باتجاه الوكرة", ManeuverKind.EXIT_RIGHT))
        assertEquals("14", HighwayExitHelper.extractFromInstruction("مخرج ١٤ باتجاه الوكرة", ManeuverKind.EXIT_RIGHT))
        assertEquals("29B", HighwayExitHelper.extractFromInstruction("اسلك المخرج رقم 29B", ManeuverKind.EXIT_RIGHT))
        assertEquals("29B", HighwayExitHelper.extractFromInstruction("الزم اليمين عند المخرج رقم ٢٩B", ManeuverKind.SLIGHT_RIGHT))
        assertEquals("", HighwayExitHelper.extractFromInstruction("At the roundabout, take exit 2", ManeuverKind.ROUNDABOUT))
        assertTrue(GoogleRoutesClient.PRO_TIER_FIELD_MASK.contains("routes.legs.steps"))
    }

    @Test
    fun osmExitEnricher_batchesQueryAndPopulatesMissingExitAndSignpost() {
        val p0 = GeoPoint(25.2500, 51.5000)
        val p1 = GeoPoint(25.2510, 51.5000)
        val p2 = GeoPoint(25.2515, 51.5008)
        val route = RoutePlan(
            destination = PlaceResult("d", "Airport", "", p2),
            points = listOf(p0, p1, p2),
            steps = listOf(
                NavStep(p0, 0, ManeuverKind.DEPART, "Head north"),
                NavStep(p1, 111, ManeuverKind.EXIT_RIGHT, "Take the ramp toward Al Wakrah")
            ),
            trafficSections = emptyList(),
            lengthMeters = 220,
            travelTimeSeconds = 30,
            trafficDelaySeconds = 0
        )

        val missing = OsmExitEnricher.findStepsNeedingExitEnrichment(route.steps)
        assertEquals(listOf(1), missing)

        val query = OsmExitEnricher.buildBatchedJunctionQuery(listOf(p1))
        assertTrue(query.contains("motorway_junction"))
        assertTrue(query.contains("\"ref\""))

        val json = """
            {"elements":[
              {"type":"node","id":99,"lat":25.25115,"lon":51.50005,
               "tags":{"highway":"motorway_junction","ref":"14B","destination":"Al Wakrah","destination:ref":"E45"}}
            ]}
        """.trimIndent()
        val parsed = OsmExitEnricher.parseMotorwayJunctions(json)
        assertEquals(1, parsed.size)
        assertEquals("14B", parsed[0].ref)

        val enriched = OsmExitEnricher.enrichSteps(route, parsed)
        assertEquals("14B", enriched.steps[1].exitNumber)
        assertTrue(enriched.steps[1].signpostText.contains("Al Wakrah"))
        assertTrue(enriched.steps[1].signpostText.contains("E45"))
    }

    // ── 5. Qatar Legal Speed Bounds (<= 120 km/h) & Camera Alert Formatting ──────────────────

    @Test
    fun qatarSpeedBounds_rejects140AndInvalidRangesAndBundledAssetIsClean() {
        val doha = GeoPoint(25.2854, 51.5310)
        assertTrue(SpeedHudPolicy.isInQatar(doha))
        assertFalse(SpeedHudPolicy.isValidSpeedLimitForLocation(140, doha))
        assertFalse(SpeedHudPolicy.isValidSpeedLimitForLocation(15, doha))
        assertTrue(SpeedHudPolicy.isValidSpeedLimitForLocation(80, doha))
        assertTrue(SpeedHudPolicy.isValidSpeedLimitForLocation(120, doha))

        assertNull(
            SpeedHudPolicy.resolveEffectiveSpeedLimit(
                tomtomRouteLimitKmh = 140,
                approachingCameraLimitKmh = 140,
                reverseGeocodeLimitKmh = 140,
                previousLimitKmh = 80,
                location = doha
            )?.takeIf { it > 120 }
        )
        assertEquals(
            80,
            SpeedHudPolicy.resolveEffectiveSpeedLimit(
                tomtomRouteLimitKmh = 80,
                approachingCameraLimitKmh = 140,
                location = doha
            )
        )

        // Variable range like 20-140 rejected
        assertNull(CameraIconRenderer.extractSpeedLimitKmh("20-140 km/h", doha.lat, doha.lon))
        assertNull(CameraIconRenderer.extractSpeedLimitKmh("140 km/h", doha.lat, doha.lon))

        // Red-light camera never reports a verified speed limit
        val redLightWith140 = CameraPin("r1", CameraType.RED_LIGHT, 25.2854, 51.5310, label = "140 km/h", speedLimitKmh = 140)
        assertNull(CameraStore.verifiedSpeedLimitKmh(redLightWith140))

        // Speed camera with valid 80 returns 80
        val speed80 = CameraPin("s80", CameraType.SPEED, 25.2854, 51.5310, label = "80 km/h", speedLimitKmh = 80)
        assertEquals(80, CameraStore.verifiedSpeedLimitKmh(speed80))

        // Tight road matching rejects > 18m lateral and > ±35° heading delta
        val serviceRoad = RoadSpeedCandidate(80, RoadClass.SECONDARY, 6.0, 90f)
        val parallelExpr = RoadSpeedCandidate(120, RoadClass.MOTORWAY, 24.0, 90f)
        val crossStreet = RoadSpeedCandidate(60, RoadClass.LOCAL, 4.0, 140f)
        val best = SpeedHudPolicy.selectBestRoadSpeedLimit(
            candidates = listOf(serviceRoad, parallelExpr, crossStreet),
            vehicleSpeedKmh = 80,
            vehicleBearingDeg = 90f,
            hasValidBearing = true,
            location = doha
        )
        assertEquals(80, best?.speedLimitKmh)

        // Shipped bundled_speed_cameras.json contains ZERO Qatar speed limits > 120 or red-light speeds
        val bundledFile = File("src/main/assets/bundled_speed_cameras.json")
        if (bundledFile.exists()) {
            val pins = CameraStore.parseBundledCamerasJson(bundledFile.readText(Charsets.UTF_8))
            val badQatar = pins.filter {
                SpeedHudPolicy.isInQatar(it.lat, it.lon) &&
                    ((CameraStore.verifiedSpeedLimitKmh(it) ?: 0) > 120 ||
                        it.label.contains("140"))
            }
            assertTrue("Found bad Qatar camera speeds: $badQatar", badQatar.isEmpty())
        }
    }

    @Test
    fun cameraAlertFormatting_speaksVerifiedSpeedOrOmitsWhenUnknown() {
        val baseCtx = RuntimeEnvironment.getApplication()
        val arCfg = Configuration(baseCtx.resources.configuration).apply { setLocale(Locale("ar")) }
        val arCtx = baseCtx.createConfigurationContext(arCfg)

        val enVerified = NavigationEngine.formatCameraSpokenAlert(baseCtx, "Speed Camera", 400, 80)
        assertTrue("Expected EN speed 80 in '$enVerified'", enVerified.contains("80"))
        val enUnknown = NavigationEngine.formatCameraSpokenAlert(baseCtx, "Speed Camera", 400, null)
        assertFalse("Unknown camera should not guess a speed in '$enUnknown'", enUnknown.contains("80") || enUnknown.contains("140"))

        val arVerified = NavigationEngine.formatCameraSpokenAlert(arCtx, "رادار سرعة", 400, 100)
        assertTrue(
            "Expected AR speed 100/١٠٠ in '$arVerified'",
            arVerified.contains("100") || arVerified.contains("١٠٠")
        )
        val arUnknown = NavigationEngine.formatCameraSpokenAlert(arCtx, "رادار سرعة", 400, null)
        assertFalse("Unknown AR camera should not guess a speed", arUnknown.contains("100") || arUnknown.contains("140"))

        val signBmp = CameraIconRenderer.renderSpeedLimitSignIcon(80)
        assertEquals(128, signBmp.width)
        assertEquals(128, signBmp.height)
    }

    // ── 6. Adaptive FPS & Compass Driving Pause ──────────────────────────────────────────────

    @Test
    fun adaptiveFpsAndCompassBudget_idleStoppedCruise24Boost30() {
        assertTrue(NavFrameThrottlePolicy.shouldIdleStopped(0.5f, isSwooping = false, interpFrac = 1f))
        assertFalse(NavFrameThrottlePolicy.shouldIdleStopped(1.5f, isSwooping = false, interpFrac = 1f))
        assertFalse(NavFrameThrottlePolicy.shouldIdleStopped(0.0f, isSwooping = true, interpFrac = 1f))

        // Phone VSync-aligned 60 FPS (16ms) cruise
        assertEquals(
            16L,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.05f,
                dtSec = 0.016f,
                distanceToNextStepMeters = 400
            )
        )
        // Android Auto VSync-aligned 30 FPS (33ms) straight cruise -> boosts to 60 FPS (16ms) < 150m from turn
        assertEquals(
            33L,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.05f,
                dtSec = 0.033f,
                distanceToNextStepMeters = 400
            )
        )
        assertEquals(
            16L,
            NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
                baseMinIntervalMs = NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS,
                isSwooping = false,
                bearingDeltaDeg = 0.2f,
                dtSec = 0.033f,
                distanceToNextStepMeters = 120
            )
        )
        assertEquals(1.5f, CompassHeadingProvider.DRIVING_PAUSE_SPEED_MPS, 1e-4f)
    }
}
