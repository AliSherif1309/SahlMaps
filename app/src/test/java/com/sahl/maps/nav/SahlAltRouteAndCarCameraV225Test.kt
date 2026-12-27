package com.sahl.maps.nav

import android.app.Application
import android.graphics.Rect
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SahlAltRouteAndCarCameraV225Test {

    private fun route(id: String, pts: List<GeoPoint>, sec: Int = 600): RoutePlan = RoutePlan(
        destination = PlaceResult(id = id, name = id, address = "", point = pts.last()),
        points = pts,
        steps = emptyList(),
        trafficSections = emptyList(),
        lengthMeters = 5_000,
        travelTimeSeconds = sec,
        trafficDelaySeconds = 0
    )

    private fun layer(id: String, isSymbol: Boolean = false) =
        MapRouteRenderer.StyleLayerDescriptor(id = id, isSymbol = isSymbol)

    // -------------------------------------------------------------------------
    // 1. Alt-Route Z-Order Placement (TomTom Vector & OpenFreeMap)
    // -------------------------------------------------------------------------

    @Test
    fun altRouteZOrder_placesGroupAboveAllBaseRoadBuildingTrafficLayersAndBelowActiveCasing() {
        // TomTom Vector style with an early interleaved water symbol BELOW roads, 3D buildings & traffic flow
        val tomtomWithEarlySymbol = listOf(
            layer("background"),
            layer("Water"),
            layer("Water label", isSymbol = true), // early symbol layer that used to bury routes!
            layer("Motorway"),
            layer(SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID),
            layer("Traffic flow motorway"),
            layer("Road label", isSymbol = true),
            layer("City label", isSymbol = true)
        )
        assertEquals("Road label", MapRouteRenderer.resolveRouteStackAnchor(tomtomWithEarlySymbol))

        // TomTom Vector where traffic flow is at the very top of base layers -> anchor is null (insert above traffic)
        val tomtomTrafficAtTop = listOf(
            layer("background"),
            layer("Motorway"),
            layer("Road label", isSymbol = true),
            layer("Traffic flow motorway")
        )
        assertNull(MapRouteRenderer.resolveRouteStackAnchor(tomtomTrafficAtTop))

        // OpenFreeMap style -> anchor sits right above buildings-3d / road-bridge-highway / tomtom-traffic-layer
        val openFreeMap = listOf(
            layer("background"),
            layer("buildings-3d"),
            layer("road-bridge-highway"),
            layer("road-oneway-arrows", isSymbol = true),
            layer("tomtom-traffic-layer"),
            layer("poi-landmarks", isSymbol = true),
            layer("road-labels", isSymbol = true)
        )
        assertEquals("poi-landmarks", MapRouteRenderer.resolveRouteStackAnchor(openFreeMap))

        // Optimal stack: alt-route geometry layers above all base road/building/traffic and immediately below active casing
        val optimal = listOf(
            layer("background"),
            layer("buildings-3d"),
            layer("road-highway"),
            layer("tomtom-traffic-layer"),
            layer("sahl-route-traversed"),
            layer("sahl-route-shadow"),
            layer("sahl-route-glow"),
            layer(MapRouteRenderer.LYR_ALT_ROUTES_CASING),
            layer(MapRouteRenderer.LYR_ALT_ROUTES),
            layer(MapRouteRenderer.LYR_ALT_FORK_DOT, isSymbol = true),
            layer(MapRouteRenderer.LYR_ROUTE_CASING),
            layer("sahl-route-clear"),
            layer("poi-landmarks", isSymbol = true),
            layer(MapRouteRenderer.LYR_ALT_ETA_PILLS, isSymbol = true),
            layer(MapRouteRenderer.LYR_CAMERAS, isSymbol = true),
            layer(MapRouteRenderer.LYR_USER_CHEVRON, isSymbol = true)
        )
        val optPlan = MapRouteRenderer.resolveAltRouteLayerPlacement(optimal)
        assertTrue(optPlan.alreadyOptimal)
        assertFalse(optPlan.activeRouteNeedsRelift)
        assertEquals(MapRouteRenderer.LYR_ROUTE_CASING, optPlan.belowLayerId)

        // Buried alt layers (under 3D buildings / traffic) -> must be re-ordered below LYR_ROUTE_CASING
        val buriedAlt = listOf(
            layer("background"),
            layer(MapRouteRenderer.LYR_ALT_ROUTES_CASING),
            layer(MapRouteRenderer.LYR_ALT_ROUTES),
            layer("buildings-3d"),
            layer("tomtom-traffic-layer"),
            layer(MapRouteRenderer.LYR_ROUTE_CASING),
            layer("poi-landmarks", isSymbol = true),
            layer(MapRouteRenderer.LYR_ALT_ETA_PILLS, isSymbol = true)
        )
        val buriedPlan = MapRouteRenderer.resolveAltRouteLayerPlacement(buriedAlt)
        assertFalse(buriedPlan.alreadyOptimal)
        assertFalse(buriedPlan.activeRouteNeedsRelift)
        assertEquals(MapRouteRenderer.LYR_ROUTE_CASING, buriedPlan.belowLayerId)

        // Active route casing itself buried under TomTom traffic -> triggers active relift above traffic
        val buriedActive = listOf(
            layer("background"),
            layer(MapRouteRenderer.LYR_ALT_ROUTES_CASING),
            layer(MapRouteRenderer.LYR_ALT_ROUTES),
            layer(MapRouteRenderer.LYR_ROUTE_CASING),
            layer("Traffic flow motorway"),
            layer("Road label", isSymbol = true)
        )
        val buriedActivePlan = MapRouteRenderer.resolveAltRouteLayerPlacement(buriedActive)
        assertFalse(buriedActivePlan.alreadyOptimal)
        assertTrue(buriedActivePlan.activeRouteNeedsRelift)
        assertEquals("Road label", buriedActivePlan.belowLayerId)
    }

    // -------------------------------------------------------------------------
    // 2. Alternative Route Retention (TomTom Routing & Google Routes)
    // -------------------------------------------------------------------------

    @Test
    fun routingKeyCheck_supportsBothTomTomAndGoogleRoutesDuringActiveNav() {
        assertTrue(NavigationEngine.hasUsableRoutingKey(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, "tt-key", ""))
        assertFalse(NavigationEngine.hasUsableRoutingKey(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, "", "g-key"))
        assertTrue(NavigationEngine.hasUsableRoutingKey(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, "", "g-key"))
        assertTrue(NavigationEngine.hasUsableRoutingKey(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, "tt-key", ""))
        assertFalse(NavigationEngine.hasUsableRoutingKey(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, "", ""))
    }

    @Test
    fun mergeLiveAlternatives_retainsStillDivergingExistingBranchesWhenPollReturnsNone() {
        val activePts = (0..30).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val altPts = buildList {
            for (i in 0..5) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            for (j in 6..30) add(GeoPoint(25.2800 + j * 0.001, 51.5335))
        }
        val active = route("active", activePts, sec = 600)
        val existingAlt = route("existing_alt", altPts, sec = 720)

        val (merged, selectedIdx) = NavigationEngine.mergeLiveAlternatives(
            activeRoute = active,
            divergingCandidates = emptyList(),
            maxAlternatives = 2,
            existingAlternatives = listOf(active, existingAlt),
            existingSelectedIndex = 0,
            traversedPointIndex = 2
        )
        assertEquals(0, selectedIdx)
        assertEquals(2, merged.size)
        assertEquals("active", merged[0].destination.id)
        assertEquals("existing_alt", merged[1].destination.id)
    }

    // -------------------------------------------------------------------------
    // 3. Gold Dashed Track & Fork Gate Badge Helpers + Bitmap Smoke Tests
    // -------------------------------------------------------------------------

    @Test
    fun goldDashedTrackTokensAndEmphasis_distinguishCompetitiveVsInferiorRoutes() {
        assertEquals("#647C96", MapRouteRenderer.NIGHT_ALT_ROUTE_COLOR)
        assertEquals("#687E96", MapRouteRenderer.DAY_ALT_ROUTE_COLOR)
        assertEquals("#0F1D2B", MapRouteRenderer.ALT_ROUTE_CASING_COLOR)
        assertEquals("#0F1D2B", MapRouteRenderer.NIGHT_ALT_ROUTE_CASING_COLOR)
        assertEquals("#2B4058", MapRouteRenderer.DAY_ALT_ROUTE_CASING_COLOR)
        assertEquals(3.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[0], 0.001f)
        assertEquals(2.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[1], 0.001f)
        assertTrue(MapRouteRenderer.ALT_PILL_ICON_ALLOW_OVERLAP)
        assertTrue(MapRouteRenderer.ALT_PILL_ICON_IGNORE_PLACEMENT)

        // Width ~70% of active route (active clear at z17 = 15.6f, active casing at z17 = 21.4f)
        assertEquals(0.70f, MapRouteRenderer.ALT_LINE_WIDTH_Z17 / 15.6f, 0.03f)
        assertEquals(0.70f, MapRouteRenderer.ALT_CASING_WIDTH_Z17 / 21.4f, 0.03f)

        // Faster routes keep full opacity with slightly thinner widthScale so active emerald stays primary
        val faster = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 480, activeTravelSeconds = 600)
        assertTrue(faster.isFaster)
        assertFalse(faster.isInferior)
        assertEquals(1.0f, faster.lineOpacity, 0.001f)
        assertEquals(AlternativeRoutePolicy.FASTER_ALT_WIDTH_SCALE, faster.widthScale, 0.001f)

        val atEightMin = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 1080, activeTravelSeconds = 600)
        assertFalse(atEightMin.isInferior)
        assertEquals(1.0f, atEightMin.lineOpacity, 0.001f)
        assertEquals(1.0f, atEightMin.widthScale, 0.001f)

        // Clearly inferior (> 8 min slower, e.g. +9 min) is de-emphasized
        val inferior = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 1140, activeTravelSeconds = 600)
        assertTrue(inferior.isInferior)
        assertFalse(inferior.isFaster)
        assertTrue(inferior.lineOpacity < 0.8f)
        assertTrue(inferior.widthScale < 0.9f)
    }

    @Test
    fun forkGateBadge_formatsCompactDeltasComputesForkGeometryAndRendersCleanBitmaps() {
        assertEquals("+4m", AlternativeRoutePolicy.formatForkGateDeltaLabel(840, 600, isArabic = false))
        assertEquals("-2m", AlternativeRoutePolicy.formatForkGateDeltaLabel(480, 600, isArabic = false))
        assertEquals("≈", AlternativeRoutePolicy.formatForkGateDeltaLabel(610, 600, isArabic = false))
        assertEquals("+4د", AlternativeRoutePolicy.formatForkGateDeltaLabel(840, 600, isArabic = true))
        assertEquals("-2د", AlternativeRoutePolicy.formatForkGateDeltaLabel(480, 600, isArabic = true))
        assertEquals("≈", AlternativeRoutePolicy.formatForkGateDeltaLabel(600, 600, isArabic = true))

        // Day & Night high-contrast cool-blue palettes + cyan faster accent
        val dayStd = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = false, isFaster = false)
        assertEquals("#F1F5F9", dayStd.bgHex)
        assertEquals("#334155", dayStd.textHex)
        assertEquals("#687E96", dayStd.borderHex)

        val nightStd = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = true, isFaster = false)
        assertEquals("#141E29", nightStd.bgHex)
        assertEquals("#D8E4F0", nightStd.textHex)
        assertEquals("#647C96", nightStd.borderHex)

        val nightFast = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = true, isFaster = true)
        assertEquals(MapRouteRenderer.FORK_GATE_FASTER_NIGHT_BG, nightFast.bgHex)
        assertEquals("#E0F7FF", nightFast.textHex)
        assertEquals(MapRouteRenderer.FORK_GATE_FASTER_ACCENT, nightFast.borderHex)
        assertEquals(MapRouteRenderer.FORK_GATE_FASTER_ACCENT, nightFast.arrowHex)

        // Fork Gate geometry detects RIGHT vs LEFT branch side and fork point vs 150-350m pill anchor
        val activeNorth = (0..40).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val altRightEast = buildList {
            for (i in 0..3) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2830 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 8..40) add(GeoPoint(25.2800 + k * 0.001, 51.5340))
        }
        val altLeftWest = buildList {
            for (i in 0..3) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2830 + j * 0.001, 51.5300 - j * 0.001))
            for (k in 8..40) add(GeoPoint(25.2800 + k * 0.001, 51.5260))
        }

        val gateRight = AlternativeRoutePolicy.computeForkGateGeometry(altRightEast, activeNorth, 0)
        val gateLeft = AlternativeRoutePolicy.computeForkGateGeometry(altLeftWest, activeNorth, 0)
        assertNotNull(gateRight)
        assertNotNull(gateLeft)
        assertEquals(AlternativeRoutePolicy.ForkBranchSide.RIGHT, gateRight!!.branchSide)
        assertEquals(AlternativeRoutePolicy.ForkBranchSide.LEFT, gateLeft!!.branchSide)
        val forkToPillM = GeoMath.distanceMeters(gateRight.forkPoint, gateRight.pillAnchor)
        assertTrue("Pill should sit 150..350m past fork, got ${forkToPillM}m", forkToPillM in 150.0..350.0)

        // Canvas vector bitmap rendering smoke check (zero emojis, non-empty dimensions)
        for (isDark in listOf(false, true)) {
            for (isFaster in listOf(false, true)) {
                val dot = MapRouteRenderer.createForkDotBitmap(isFaster = isFaster, isDark = isDark)
                assertTrue(dot.width > 0 && dot.height > 0)
                val pill = MapRouteRenderer.createForkGatePillBitmap(
                    label = if (isFaster) "-2m" else "+4m",
                    isSelected = false,
                    isDark = isDark,
                    isFaster = isFaster,
                    branchSide = AlternativeRoutePolicy.ForkBranchSide.RIGHT
                )
                assertTrue(pill.width >= 86 && pill.height >= 58)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Safe Bottom Puck Clamp on Android Auto (Even During NEAR Zoom-In)
    // -------------------------------------------------------------------------

    @Test
    fun androidAutoSafeBottomClamp_keepsPuckAbove30PercentSafeHeightEvenAtNearZoomIn() {
        data class CarScreenCase(val name: String, val w: Int, val h: Int, val visible: Rect, val stable: Rect, val density: Float)
        val cases = listOf(
            CarScreenCase("720p_standard", 1280, 720, Rect(0, 60, 1280, 620), Rect(400, 60, 1280, 600), 1.5f),
            CarScreenCase("widescreen_tight_dock", 1920, 720, Rect(0, 80, 1920, 580), Rect(520, 80, 1920, 560), 2.0f),
            CarScreenCase("compact_800x480", 800, 480, Rect(0, 48, 800, 410), Rect(280, 48, 800, 396), 1.0f)
        )

        for (c in cases) {
            val pad = CarMapSurfaceRenderer.computeSafeCarPadding(
                visibleArea = c.visible,
                stableArea = c.stable,
                surfaceWidth = c.w,
                surfaceHeight = c.h,
                isNavigating = true
            )
            assertNotNull(pad)
            val safeHeight = (pad!!.safeBottom - pad.safeTop).toDouble()
            assertEquals("Bottom padding must clear tighter stable/visible dock bar", c.h - pad.safeBottom, pad.bottom)
            assertTrue("Camera center must remain above 30% puck floor on ${c.name}", pad.camCenterY <= pad.maxPuckY)

            val controller = ManeuverZoomPolicy.Controller(clockMs = { 10_000L })
            controller.updateViewport(maxPuckOffsetPx = pad.maxPuckOffsetPx, density = c.density, latitudeDeg = 25.2854)

            // Tight NEAR roundabout zoom-in (where raw anchor used to push puck 72m behind center -> off-screen!)
            val nearTarget = controller.targetAt(
                speedKmh = 45f,
                distanceToNextStepMeters = 180,
                upcomingManeuver = ManeuverKind.ROUNDABOUT,
                nowMs = 10_000L
            )
            assertNotNull(nearTarget.lookAheadMeters)
            val pxPerM = ManeuverZoomPolicy.verticalPixelsPerMeterBehindCenter(
                zoom = nearTarget.zoom,
                pitchDeg = nearTarget.pitch,
                latitudeDeg = 25.2854,
                density = c.density
            )
            val projectedPuckY = pad.camCenterY + nearTarget.lookAheadMeters!! * pxPerM
            val clearanceFromSafeBottomFrac = (pad.safeBottom - projectedPuckY) / safeHeight
            assertTrue(
                "${c.name}: puck clearance ${(clearanceFromSafeBottomFrac * 100)}% dropped below 30% floor!",
                clearanceFromSafeBottomFrac >= ManeuverZoomPolicy.MIN_PUCK_BOTTOM_FRACTION - 0.001
            )
        }
    }

    // -------------------------------------------------------------------------
    // 5. Smooth ~1.2s Zoom & Tilt Band Transitions (FAR / CRUISE / NEAR)
    // -------------------------------------------------------------------------

    @Test
    fun maneuverZoomPolicy_easesZoomAndTiltSmoothlyOver1200msAcrossBandTransitions() {
        assertEquals(1_200L, ManeuverZoomPolicy.BAND_TRANSITION_DURATION_MS)

        var now = 1_000L
        val controller = ManeuverZoomPolicy.Controller(clockMs = { now })

        // Start settled in FAR (> 1500m)
        val farStart = controller.targetAt(90f, 2_200, ManeuverKind.TURN_RIGHT, now)
        assertEquals(ManeuverZoomPolicy.Band.FAR, controller.band)

        // Sudden transition to NEAR (150m turn at 50 km/h) -> must NOT jump instantaneously at t=0
        val rawNear = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.NEAR, 50f, 150, ManeuverKind.TURN_RIGHT)
        assertTrue("Sanity: raw NEAR zoom should be substantially higher than FAR", rawNear.zoom - farStart.zoom > 1.0)
        assertTrue("Sanity: raw NEAR pitch should be substantially flatter than FAR", farStart.pitch - rawNear.pitch > 8.0)

        now += 16L
        val t0 = controller.targetAt(50f, 150, ManeuverKind.TURN_RIGHT, now)
        assertEquals(ManeuverZoomPolicy.Band.NEAR, controller.band)
        assertEquals("Zero sudden zoom jump at band transition start", farStart.zoom, t0.zoom, 0.001)
        assertEquals("Zero sudden pitch jump at band transition start", farStart.pitch, t0.pitch, 0.001)

        // Halfway through 1.2s transition (600ms) -> smooth midpoint between FAR and NEAR
        val tMid = controller.targetAt(50f, 150, ManeuverKind.TURN_RIGHT, now + 600L)
        val expectedMidZoom = (farStart.zoom + rawNear.zoom) / 2.0
        val expectedMidPitch = (farStart.pitch + rawNear.pitch) / 2.0
        assertEquals(expectedMidZoom, tMid.zoom, 0.02)
        assertEquals(expectedMidPitch, tMid.pitch, 0.2)

        // At 1200ms -> arrived smoothly at target NEAR zoom & pitch
        val tEnd = controller.targetAt(50f, 150, ManeuverKind.TURN_RIGHT, now + 1_200L)
        assertEquals(rawNear.zoom, tEnd.zoom, 0.001)
        assertEquals(rawNear.pitch, tEnd.pitch, 0.001)

        // Mid-transition re-anchor (NEAR -> CRUISE -> FAR mid-flight) never snaps backward
        val switchToCruiseAt = now + 1_500L
        val cruiseT0 = controller.targetAt(80f, 900, ManeuverKind.TURN_RIGHT, switchToCruiseAt)
        assertEquals(ManeuverZoomPolicy.Band.CRUISE, controller.band)
        assertEquals(tEnd.zoom, cruiseT0.zoom, 0.001)
        val cruiseT300 = controller.targetAt(80f, 900, ManeuverKind.TURN_RIGHT, switchToCruiseAt + 300L)
        val farInterrupt = controller.targetAt(90f, 2_200, ManeuverKind.TURN_RIGHT, switchToCruiseAt + 316L)
        assertEquals(ManeuverZoomPolicy.Band.FAR, controller.band)
        assertEquals("Mid-transition band switch re-anchors smoothly from current eased zoom", cruiseT300.zoom, farInterrupt.zoom, 0.01)
    }
}
