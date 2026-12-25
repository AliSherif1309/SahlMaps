package com.sahl.maps.nav

import android.app.Application
import android.graphics.Rect
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.car.CarRouteTrafficBarView
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.data.TripSummary
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoadTestFixPackV243Test {

    // --- 1. Premature "Arrived" Trigger Across Divided Roads Before U-Turn ---

    @Test
    fun arrivalGuard_blocksPrematureArrivalAcrossMedian_whenRouteRemainingIsLarge() {
        val steps = listOf(
            NavStep(
                instruction = "Make a U-turn ahead",
                maneuver = ManeuverKind.UTURN,
                point = GeoPoint(25.2900, 51.5300),
                routeOffsetMeters = 300
            ),
            NavStep(
                instruction = "Arrive at destination",
                maneuver = ManeuverKind.ARRIVE,
                point = GeoPoint(25.2870, 51.5300),
                routeOffsetMeters = 600
            )
        )
        // Even if straight-line distance is 10m across the median, 600m along route + UTURN ahead MUST block arrival
        assertFalse(
            NavigationEngine.shouldTriggerArrival(
                remainingRouteMeters = 600.0,
                steps = steps,
                currentStepIndex = 0,
                vehicleHeadingDeg = 0f,
                hasValidBearing = true,
                speedMps = 12f,
                finalLegBearingDeg = 180f
            )
        )
    }

    @Test
    fun arrivalGuard_blocksWhenUpcomingTurnRemainsEvenIfRemainingDistShort() {
        val steps = listOf(
            NavStep(
                instruction = "Turn right",
                maneuver = ManeuverKind.TURN_RIGHT,
                point = GeoPoint(25.2872, 51.5300),
                routeOffsetMeters = 20
            ),
            NavStep(
                instruction = "Arrive",
                maneuver = ManeuverKind.ARRIVE,
                point = GeoPoint(25.2870, 51.5302),
                routeOffsetMeters = 40
            )
        )
        assertFalse(
            NavigationEngine.shouldTriggerArrival(
                remainingRouteMeters = 35.0,
                steps = steps,
                currentStepIndex = 0,
                vehicleHeadingDeg = 90f,
                hasValidBearing = true,
                speedMps = 5f,
                finalLegBearingDeg = 90f
            )
        )
    }

    @Test
    fun arrivalGuard_blocksOnOppositeCarriagewayHeadingWhileMoving() {
        val steps = listOf(
            NavStep(
                instruction = "Arrive",
                maneuver = ManeuverKind.ARRIVE,
                point = GeoPoint(25.2870, 51.5300),
                routeOffsetMeters = 500
            )
        )
        // Moving North (0°) while final arrival leg is South (180°) -> 180° delta > 115° -> block!
        assertFalse(
            NavigationEngine.shouldTriggerArrival(
                remainingRouteMeters = 25.0,
                steps = steps,
                currentStepIndex = 0,
                vehicleHeadingDeg = 0f,
                hasValidBearing = true,
                speedMps = 8f,
                finalLegBearingDeg = 180f
            )
        )
    }

    @Test
    fun arrivalGuard_triggersCleanlyWhenAllThreeGatesPass() {
        val steps = listOf(
            NavStep(
                instruction = "Arrive",
                maneuver = ManeuverKind.ARRIVE,
                point = GeoPoint(25.2870, 51.5300),
                routeOffsetMeters = 500
            )
        )
        assertTrue(
            NavigationEngine.shouldTriggerArrival(
                remainingRouteMeters = 30.0,
                steps = steps,
                currentStepIndex = 0,
                vehicleHeadingDeg = 175f,
                hasValidBearing = true,
                speedMps = 6f,
                finalLegBearingDeg = 180f
            )
        )
    }

    // --- 2. Consistent Bird's-Eye Camera Lift on ALL Turns ---

    @Test
    fun birdseyeLift_triggersConsistentlyForAllTurningManeuvers_onPhoneAndAA() {
        val turnKinds = listOf(
            ManeuverKind.TURN_LEFT,
            ManeuverKind.TURN_RIGHT,
            ManeuverKind.SHARP_LEFT,
            ManeuverKind.SHARP_RIGHT,
            ManeuverKind.UTURN,
            ManeuverKind.ROUNDABOUT,
            ManeuverKind.EXIT_LEFT,
            ManeuverKind.EXIT_RIGHT,
            ManeuverKind.SLIGHT_LEFT,
            ManeuverKind.SLIGHT_RIGHT
        )
        for (kind in turnKinds) {
            assertTrue("Expected junction maneuver for $kind", ManeuverZoomPolicy.isJunctionManeuver(kind))
            val (phoneZoom, phonePitch) = MapRouteRenderer.navAdaptiveCamera(
                speedKmh = 55f,
                distanceToNextStepMeters = 90,
                upcomingManeuver = kind
            )
            assertTrue("Phone pitch for $kind should be bird's-eye 22..26°, was $phonePitch", phonePitch in 22.0..26.0)
            assertTrue("Phone zoom for $kind should be wider 16.8..17.4, was $phoneZoom", phoneZoom in 16.8..17.4)

            val aaTarget = ManeuverZoomPolicy.target(
                band = ManeuverZoomPolicy.Band.NEAR,
                speedKmh = 55f,
                distanceToNextStepMeters = 90,
                upcomingManeuver = kind
            )
            assertTrue("AA pitch for $kind should be bird's-eye 22..26°, was ${aaTarget.pitch}", aaTarget.pitch in 22.0..26.0)
            assertTrue("AA zoom for $kind should be wider 16.8..17.4, was ${aaTarget.zoom}", aaTarget.zoom in 16.8..17.4)
        }
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.STRAIGHT))
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.DEPART))
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.ARRIVE))
    }

    @Test
    fun birdseyeLift_rampsSmoothly240mTo110m_andHoldsPostTurn25m() {
        assertEquals(0.0, ManeuverZoomPolicy.birdseyeFocus(250), 1e-6)
        val mid = ManeuverZoomPolicy.birdseyeFocus(175)
        assertTrue("Expected smooth mid-ramp at 175m, was $mid", mid in 0.35..0.65)
        assertEquals(1.0, ManeuverZoomPolicy.birdseyeFocus(110), 1e-6)
        assertEquals(1.0, ManeuverZoomPolicy.birdseyeFocus(20), 1e-6)

        val ctrl = ManeuverZoomPolicy.Controller()
        // Approach turn at 30m -> full bird's-eye
        val preTurn = ctrl.targetAt(speedKmh = 36f, distanceToNextStepMeters = 30, upcomingManeuver = ManeuverKind.TURN_LEFT, nowMs = 1_000L)
        assertTrue("Pre-turn pitch should be <= 26°, was ${preTurn.pitch}", preTurn.pitch <= 26.0)
        // Step advances to next straight leg 600m away; 1s later at 36 km/h (10 m/s) -> only 10m past vertex (< 25m hold)
        val postTurn10m = ctrl.targetAt(speedKmh = 36f, distanceToNextStepMeters = 600, upcomingManeuver = ManeuverKind.STRAIGHT, nowMs = 2_000L)
        assertTrue("Should hold bird's-eye pitch at 10m past turn, was ${postTurn10m.pitch}", postTurn10m.pitch <= 26.0)
        // 2s later (+20m -> total 30m > 25m hold) -> starts easing back to chase tilt
        ctrl.targetAt(speedKmh = 36f, distanceToNextStepMeters = 580, upcomingManeuver = ManeuverKind.STRAIGHT, nowMs = 4_000L)
        val afterEase = ctrl.targetAt(speedKmh = 36f, distanceToNextStepMeters = 550, upcomingManeuver = ManeuverKind.STRAIGHT, nowMs = 5_500L)
        assertTrue("Should ease back to 3D chase tilt after post-turn hold, was ${afterEase.pitch}", afterEase.pitch > 45.0)
    }

    // --- 3. AA Arrived Banner Clean & Drive-Away Auto-Dismiss ---

    @Test
    fun arrivedCardContent_stripsStaleMinuteSuffix() {
        val ctx = RuntimeEnvironment.getApplication()
        val dest = PlaceResult("d1", "Mall of Qatar", "Al Rayyan, Doha", GeoPoint(25.325, 51.352))
        val st = NavState(
            mode = NavMode.ARRIVED,
            route = RoutePlan(dest, listOf(GeoPoint(25.30, 51.35), dest.point), emptyList(), emptyList(), 3200, 300, trafficDelaySeconds = 0),
            tripSummary = TripSummary("Mall of Qatar", distanceMeters = 3200, elapsedSeconds = 300, arrivedAtMillis = 1000L)
        )
        val card = CarNavigationScreen.buildArrivalCardContent(ctx, st)
        assertFalse("Arrived card must not contain stale 'min' suffix: ${card.text}", card.text.contains("min", ignoreCase = true))
        assertEquals(
            "Al Rayyan, Doha · ${ctx.getString(com.sahl.maps.R.string.safe_arrival_subtitle)}",
            card.text
        )
    }

    @Test
    fun arrivedDriveAway_dismissesOnlyAfter120mAt15KmhFor4Seconds() {
        val dest = GeoPoint(25.2850, 51.5310)
        val nearby = GeoPoint(25.2854, 51.5310) // ~44m
        val far = GeoPoint(25.2866, 51.5310)    // ~178m

        val (dismissNear, sinceNear) = NavigationEngine.evaluateArrivedDriveAway(nearby, dest, speedKmh = 30, nowMs = 10_000L, driveAwaySinceMs = 0L)
        assertFalse(dismissNear)
        assertEquals(0L, sinceNear)

        val (dismissSlow, sinceSlow) = NavigationEngine.evaluateArrivedDriveAway(far, dest, speedKmh = 10, nowMs = 10_000L, driveAwaySinceMs = 0L)
        assertFalse(dismissSlow)
        assertEquals(0L, sinceSlow)

        val (dismissStart, sinceStart) = NavigationEngine.evaluateArrivedDriveAway(far, dest, speedKmh = 25, nowMs = 10_000L, driveAwaySinceMs = 0L)
        assertFalse(dismissStart)
        assertEquals(10_000L, sinceStart)

        val (dismissMid, _) = NavigationEngine.evaluateArrivedDriveAway(far, dest, speedKmh = 25, nowMs = 13_000L, driveAwaySinceMs = sinceStart)
        assertFalse(dismissMid)

        val (dismissDone, _) = NavigationEngine.evaluateArrivedDriveAway(far, dest, speedKmh = 25, nowMs = 14_100L, driveAwaySinceMs = sinceStart)
        assertTrue(dismissDone)
    }

    // --- 4. AA First-Tap Live GPS Recenter ---

    @Test
    fun aaRecenterPoint_usesLiveCurrentLocationInArrivedAndPreview_andDisplayLocationInNav() {
        val liveGps = GeoPoint(25.2910, 51.5340)
        val oldDestSnapped = GeoPoint(25.2800, 51.5200)

        val arrivedState = NavState(mode = NavMode.ARRIVED, currentLocation = liveGps, snappedLocation = oldDestSnapped)
        assertEquals(liveGps, CarMapSurfaceRenderer.resolveRecenterPoint(arrivedState))

        val previewState = NavState(mode = NavMode.PREVIEW, currentLocation = liveGps, snappedLocation = oldDestSnapped)
        assertEquals(liveGps, CarMapSurfaceRenderer.resolveRecenterPoint(previewState))

        val navState = NavState(mode = NavMode.NAVIGATING, currentLocation = liveGps, snappedLocation = oldDestSnapped)
        assertEquals(oldDestSnapped, CarMapSurfaceRenderer.resolveRecenterPoint(navState))
    }

    // --- 5. Color-Coded Alternative Routes by Time Delta ---

    @Test
    fun altRouteDeltaTone_assignsGreenFaster_SkyBlueSameEta_AmberSlower() {
        val faster = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 480, activeTravelSeconds = 600)
        assertEquals(AlternativeRoutePolicy.AltRouteDeltaTone.FASTER, faster.deltaTone)
        assertTrue(faster.widthScale < 1.0f)
        assertEquals(MapRouteRenderer.NIGHT_ALT_FASTER_COLOR, MapRouteRenderer.resolveAltRouteLineColor(faster.deltaTone, isDark = true))
        val fasterPill = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = true, isFaster = true, deltaTone = faster.deltaTone)
        assertEquals(MapRouteRenderer.FORK_GATE_FASTER_ACCENT, fasterPill.borderHex)

        val same = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 610, activeTravelSeconds = 600)
        assertEquals(AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA, same.deltaTone)
        assertEquals("#64B5F6", MapRouteRenderer.resolveAltRouteLineColor(same.deltaTone, isDark = true))
        val samePill = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = true, isFaster = false, deltaTone = same.deltaTone)
        assertEquals("#64B5F6", samePill.borderHex)

        val slower = AlternativeRoutePolicy.classifyAltRouteEmphasis(altTravelSeconds = 780, activeTravelSeconds = 600)
        assertEquals(AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER, slower.deltaTone)
        assertEquals(MapRouteRenderer.NIGHT_ALT_ROUTE_COLOR, MapRouteRenderer.resolveAltRouteLineColor(slower.deltaTone, isDark = true))
        val slowerPill = MapRouteRenderer.resolveForkGatePalette(isSelected = false, isDark = true, isFaster = false, deltaTone = slower.deltaTone)
        assertEquals(MapRouteRenderer.FORK_GATE_NIGHT_BORDER, slowerPill.borderHex)
    }

    // --- 6. Relocated Android Auto Route Traffic Bar ---

    @Test
    fun relocatedTrafficBar_positionsAboveBottomLeftEtaCard_andMeasuresWiderThanSpeedHud() {
        val ctx = RuntimeEnvironment.getApplication()
        val bar = CarRouteTrafficBarView(ctx)
        val pts = listOf(GeoPoint(25.285, 51.531), GeoPoint(25.286, 51.532), GeoPoint(25.287, 51.533))
        val route = RoutePlan(
            destination = PlaceResult("d", "Corniche", "Doha", pts.last()),
            points = pts,
            steps = emptyList(),
            trafficSections = listOf(TrafficSection(1, 2, CongestionLevel.MODERATE, 180)),
            lengthMeters = 1500,
            travelTimeSeconds = 300,
            trafficDelaySeconds = 180
        )
        bar.update(route = route, traversedPointIndex = 0, isNavigating = false)
        assertFalse(bar.hasActiveRoute)

        bar.update(route = route, traversedPointIndex = 0, isNavigating = true)
        assertTrue(bar.hasActiveRoute)

        val unspec = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        bar.measure(unspec, unspec)
        assertTrue("Traffic bar should be wider than speed card", bar.measuredWidth > 120)

        // Safe area simulating AA NavigationTemplate with left card + bottom ETA card
        val safe = Rect(24, 100, 1256, 560)
        val (leftMargin, bottomMargin) = CarMapSurfaceRenderer.computeTrafficBarMargins(
            safe = safe,
            surfaceWidth = 1280,
            surfaceHeight = 720,
            marginPx = 12
        )
        assertEquals(36, leftMargin)
        assertEquals(172, bottomMargin)
    }
}
