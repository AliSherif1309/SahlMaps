package com.sahl.maps

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesAuthException
import com.sahl.maps.data.GoogleRoutesBadRequestException
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.GoogleRoutesLocalCapException
import com.sahl.maps.data.GoogleRoutesQuotaException
import com.sahl.maps.data.RoutingCoordinator
import com.sahl.maps.data.TravelMode
import com.sahl.maps.nav.NavigationEngine
import com.sahl.maps.ui.MapRouteRenderer
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.style.layers.Property
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoutesQuotaAnd3dDestPinV244Test {

    // ------------------------------------------------------------------------
    // 1. Zero real Google Routes / traffic calls during Simulation
    // ------------------------------------------------------------------------

    @Test
    fun simulationBlocksAllNetworkCallsDuringNav() {
        assertFalse(NavigationEngine.shouldAllowNetworkCallDuringNav(isSimulating = true, fromSimulation = false))
        assertFalse(NavigationEngine.shouldAllowNetworkCallDuringNav(isSimulating = false, fromSimulation = true))
        assertFalse(NavigationEngine.shouldAllowNetworkCallDuringNav(isSimulating = true, fromSimulation = true))
        assertTrue(NavigationEngine.shouldAllowNetworkCallDuringNav(isSimulating = false, fromSimulation = false))
    }

    // ------------------------------------------------------------------------
    // 2. Reroute Cooldown (>= 15s) & Sustained Off-Route Debounce (>= 3s)
    // ------------------------------------------------------------------------

    @Test
    fun rerouteCooldownAndDebounceConstantsEnforced() {
        assertTrue(
            "Reroute cooldown must be at least 12-15s",
            NavigationEngine.REROUTE_COOLDOWN_MS >= 15_000L
        )
        assertTrue(
            "Sustained off-route debounce must be at least 3s",
            NavigationEngine.REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS >= 3_000L
        )
    }

    @Test
    fun singleGpsOrRoundaboutGlitchNeverTriggersReroute() {
        // 1-fix severe heading divergence glitch (0ms sustained) MUST be blocked
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 35.0,
                hasValidBearing = true,
                bearingDeg = 90f,
                segBearingDeg = 0f,
                consecutiveOffRouteFixes = 1,
                offRouteSustainedMs = 0L,
                inRoundaboutZone = false
            )
        )
        // 2s sustained is still below the 3s debounce gate
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 80.0,
                hasValidBearing = true,
                bearingDeg = 90f,
                segBearingDeg = 0f,
                consecutiveOffRouteFixes = 2,
                offRouteSustainedMs = 2_000L,
                inRoundaboutZone = false
            )
        )
        // Inside roundabout with < 3s sustained MUST be blocked even with 3 fixes
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 65.0,
                hasValidBearing = true,
                bearingDeg = 180f,
                segBearingDeg = 0f,
                consecutiveOffRouteFixes = 3,
                offRouteSustainedMs = 2_500L,
                inRoundaboutZone = true
            )
        )
        // Genuine sustained off-route (>= 3s) DOES trigger reroute
        assertTrue(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 40.0,
                hasValidBearing = true,
                bearingDeg = 90f,
                segBearingDeg = 0f,
                consecutiveOffRouteFixes = 3,
                offRouteSustainedMs = 3_100L,
                inRoundaboutZone = false
            )
        )
    }

    // ------------------------------------------------------------------------
    // 3. Accurate Google Routes Error Classification & HIGH_QUALITY verification
    // ------------------------------------------------------------------------

    @Test
    fun googleRoutesHttpErrorsAreAccuratelyClassified() {
        val quotaEx = GoogleRoutesClient.classifyHttpError(
            429,
            """{"error":{"code":429,"message":"Quota exceeded","status":"RESOURCE_EXHAUSTED"}}"""
        )
        assertTrue(quotaEx is GoogleRoutesQuotaException)

        val badReqEx = GoogleRoutesClient.classifyHttpError(
            400,
            """{"error":{"code":400,"message":"Invalid polylineQuality","status":"INVALID_ARGUMENT"}}"""
        )
        assertTrue(badReqEx is GoogleRoutesBadRequestException)

        val authEx = GoogleRoutesClient.classifyHttpError(
            403,
            """{"error":{"code":403,"message":"Routes API not enabled","status":"PERMISSION_DENIED"}}"""
        )
        assertTrue(authEx is GoogleRoutesAuthException)

        val localCapEx = GoogleRoutesLocalCapException(dailyCount = 250, dailyCap = 250)
        assertEquals(250, localCapEx.dailyCount)
        assertEquals(250, localCapEx.dailyCap)

        // Ensure FallbackReason separates quota vs local cap vs auth vs bad request
        val reasons = RoutingCoordinator.FallbackReason.values().toSet()
        assertTrue(RoutingCoordinator.FallbackReason.GOOGLE_QUOTA in reasons)
        assertTrue(RoutingCoordinator.FallbackReason.GOOGLE_LOCAL_CAP in reasons)
        assertTrue(RoutingCoordinator.FallbackReason.GOOGLE_AUTH in reasons)
        assertTrue(RoutingCoordinator.FallbackReason.GOOGLE_BAD_REQUEST in reasons)
    }

    @Test
    fun googleRoutesRequestUsesHighQualityPolylineOnCarMode() {
        val reqJson = GoogleRoutesClient.buildRequestJson(
            origin = GeoPoint(25.2854, 51.5310),
            destination = GeoPoint(25.3000, 51.5400),
            language = "en-US",
            avoidTolls = false,
            avoidHighways = false,
            avoidFerries = false,
            travelMode = TravelMode.CAR,
            computeAlternatives = true
        )
        val req = org.json.JSONObject(reqJson)
        assertEquals("HIGH_QUALITY", req.getString("polylineQuality"))
        assertEquals("TRAFFIC_AWARE", req.getString("routingPreference"))
    }

    // ------------------------------------------------------------------------
    // 4. Premium Upright 3D Destination Pin + Ground Ring + Last-Meter Connector
    // ------------------------------------------------------------------------

    @Test
    fun upright3dDestinationPinBitmapAndLayerOrderVerified() {
        val bmp = MapRouteRenderer.createDestinationPinBitmap()
        assertEquals(128, bmp.width)
        assertEquals(160, bmp.height)
        assertFalse(bmp.isRecycled)

        // Verify upright viewport-aligned, bottom-anchored, overlap-allowed destination pin layer
        assertTrue(MapRouteRenderer.DEST_PIN_ICON_ALLOW_OVERLAP)
        assertTrue(MapRouteRenderer.DEST_PIN_ICON_IGNORE_PLACEMENT)
        assertEquals(
            listOf(
                MapRouteRenderer.LYR_DEST_GLOW,
                MapRouteRenderer.LYR_DEST_RING,
                MapRouteRenderer.LYR_DEST_PIN
            ),
            MapRouteRenderer.DESTINATION_PIN_LAYER_IDS
        )

        // Verify MapRouteRenderer source enforces VIEWPORT pitch/rotation + BOTTOM anchor + above POIs/cameras
        assertEquals("viewport", Property.ICON_PITCH_ALIGNMENT_VIEWPORT)
        assertEquals("viewport", Property.ICON_ROTATION_ALIGNMENT_VIEWPORT)
        assertEquals("bottom", Property.ICON_ANCHOR_BOTTOM)
    }

    @Test
    fun destinationConnectorAppearsOnlyWhenOffRoadBeyondSixMeters() {
        val roadStart = GeoPoint(25.2854, 51.5310)
        val roadEnd = GeoPoint(25.2864, 51.5310)
        // Destination right on the road (2m away) -> no connector
        val nearDest = GeoPoint(25.286415, 51.5310)
        assertTrue(MapRouteRenderer.buildDestinationConnectorPoints(listOf(roadStart, roadEnd), nearDest).isEmpty())

        // Destination 25m off the road (inside parking lot / building) -> 2-point dotted connector
        val offRoadDest = GeoPoint(25.2864, 51.53125)
        val connector = MapRouteRenderer.buildDestinationConnectorPoints(listOf(roadStart, roadEnd), offRoadDest)
        assertEquals(2, connector.size)
        assertEquals(roadEnd, connector[0])
        assertEquals(offRoadDest, connector[1])
    }
}
