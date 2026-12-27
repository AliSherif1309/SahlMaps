package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingExperienceV261Test {

    @Test
    fun `off-route camera bearing follows live vehicle heading instead of abandoned route`() {
        // Route goes strictly North (0 deg)
        val northRoute = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2810, 51.5300),
            GeoPoint(25.2820, 51.5300),
            GeoPoint(25.2830, 51.5300)
        )
        // Driver turned East (90 deg) and is off-route
        val liveEastHeading = 90f
        val offRouteCamBearing = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = false,
            puckBearing = liveEastHeading,
            puckPoint = GeoPoint(25.2805, 51.5306),
            routePoints = northRoute,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 600,
            hasSplineTangent = true
        )
        assertEquals(liveEastHeading, offRouteCamBearing, 0.01f)

        // When snapped on-route with spline tangent well before the next turn, predictive bearing blends from puck (25) toward route (0)
        val onRouteCamBearing = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = GeoPoint(25.2805, 51.5300),
            routePoints = northRoute,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 600,
            hasSplineTangent = true
        )
        assertTrue(
            "Expected on-route predictive bearing blended toward 0 deg (north), got $onRouteCamBearing",
            onRouteCamBearing > 0f && onRouteCamBearing < 25f
        )

        // When hasSplineTangent == false, bearing smoothstep-tapers (max 0.30 weight) over 140m -> 80m
        val noSplineFar = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = GeoPoint(25.2805, 51.5300),
            routePoints = northRoute,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 600,
            hasSplineTangent = false
        )
        val noSplineMid = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = GeoPoint(25.2805, 51.5300),
            routePoints = northRoute,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 110,
            hasSplineTangent = false
        )
        val noSplineClose = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = GeoPoint(25.2805, 51.5300),
            routePoints = northRoute,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 80,
            hasSplineTangent = false
        )
        assertEquals(17.5f, noSplineFar, 0.2f)
        assertTrue("Expected smoothstep taper at 110m between far ($noSplineFar) and close ($noSplineClose), got $noSplineMid", noSplineMid > noSplineFar && noSplineMid < noSplineClose)
        assertEquals(25f, noSplineClose, 0.01f)
    }

    @Test
    fun `reroute timeout and cooldown constants are sane`() {
        assertEquals(15_000L, NavigationEngine.REROUTE_COOLDOWN_MS)
        assertTrue(
            "Reroute request timeout should prevent stuck banner while allowing slow mobile networks",
            NavigationEngine.REROUTE_REQUEST_TIMEOUT_MS in 8_000L..20_000L
        )
    }

    @Test
    fun `declutterCamerasForDisplay collapses dense intersection clusters and prioritizes speed limit`() {
        // 4 cameras clustered within ~20m at the same Doha intersection
        val baseLat = 25.285400
        val baseLon = 51.531000
        val cluster = listOf(
            CameraPin(id = "c_surv", type = CameraType.SURVEILLANCE, lat = baseLat, lon = baseLon),
            CameraPin(id = "c_red", type = CameraType.RED_LIGHT, lat = baseLat + 0.00008, lon = baseLon + 0.00005),
            CameraPin(id = "c_speed_nolimit", type = CameraType.SPEED, lat = baseLat + 0.00005, lon = baseLon - 0.00005, speedLimitKmh = null),
            CameraPin(id = "c_speed_80", type = CameraType.SPEED, lat = baseLat - 0.00004, lon = baseLon + 0.00004, speedLimitKmh = 80),
            // Separate corridor camera ~200m north — MUST be kept
            CameraPin(id = "c_far", type = CameraType.RED_LIGHT, lat = baseLat + 0.0018, lon = baseLon)
        )

        val display = MapRouteRenderer.declutterCamerasForDisplay(cluster, minSpacingMeters = 45.0)
        assertEquals(2, display.size)
        val ids = display.map { it.id }.toSet()
        assertTrue("Verified speed-limit camera must win cluster priority", "c_speed_80" in ids)
        assertTrue("Separate corridor camera ~200m away must be preserved", "c_far" in ids)
    }

    @Test
    fun `declutterCamerasForDisplay breaks ties deterministically by id`() {
        val baseLat = 25.285400
        val baseLon = 51.531000
        val reversed = listOf(
            CameraPin(id = "cam_b", type = CameraType.RED_LIGHT, lat = baseLat, lon = baseLon),
            CameraPin(id = "cam_a", type = CameraType.RED_LIGHT, lat = baseLat + 0.00005, lon = baseLon)
        )
        val forward = reversed.reversed()
        assertEquals(
            MapRouteRenderer.declutterCamerasForDisplay(reversed).map { it.id },
            MapRouteRenderer.declutterCamerasForDisplay(forward).map { it.id }
        )
        assertEquals("cam_a", MapRouteRenderer.declutterCamerasForDisplay(reversed).single().id)
    }

    @Test
    fun `map tap policy suppresses detail and avatar sheets during active navigation`() {
        assertTrue(MainActivity.shouldAllowMapOverlayDetailSheet(NavMode.EXPLORE))
        assertFalse(MainActivity.shouldAllowMapOverlayDetailSheet(NavMode.PREVIEW))
        assertFalse(MainActivity.shouldAllowMapOverlayDetailSheet(NavMode.NAVIGATING))
        assertFalse(MainActivity.shouldAllowMapOverlayDetailSheet(NavMode.ARRIVED))

        assertTrue(MainActivity.shouldAllowPuckAvatarSheet(NavMode.EXPLORE))
        assertTrue(MainActivity.shouldAllowPuckAvatarSheet(NavMode.PREVIEW))
        assertFalse(MainActivity.shouldAllowPuckAvatarSheet(NavMode.NAVIGATING))
    }

    @Test
    fun `normalizeInstructionText cleans newlines and secondary clauses without breaking punctuation or Arabic`() {
        assertEquals(
            "Turn left onto Al Mansour St · Go through 1 roundabout",
            Formatters.normalizeInstructionText("Turn left onto Al Mansour St\nGo through 1 roundabout")
        )
        assertEquals(
            "Turn left onto Al Mansour St · Go through 1 roundabout",
            Formatters.normalizeInstructionText("Turn left onto Al Mansour St Go through 1 roundabout")
        )
        assertEquals(
            "Continue on Corniche · Pass by Museum",
            Formatters.normalizeInstructionText("Continue on Corniche Pass by Museum")
        )
        assertEquals(
            "Arrive at target · Destination will be on the right",
            Formatters.normalizeInstructionText("Arrive at target Destination will be on the right")
        )
        // Already punctuated clause should not gain a duplicate middle dot
        assertEquals(
            "Turn left onto Al Mansour St. Go through 1 roundabout",
            Formatters.normalizeInstructionText("Turn left onto Al Mansour St. Go through 1 roundabout")
        )
        // Arabic text with newline normalized cleanly
        assertEquals(
            "انعطف يسارًا نحو شارع المنصور · عبر الدوار الأول",
            Formatters.normalizeInstructionText("انعطف يسارًا نحو شارع المنصور\nعبر الدوار الأول")
        )
    }

    @Test
    fun `isJunctionManeuver excludes plain straight depart and arrive for turn arrows`() {
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(null))
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.STRAIGHT))
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.DEPART))
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.ARRIVE))

        assertTrue(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.TURN_LEFT))
        assertTrue(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.TURN_RIGHT))
        assertTrue(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.ROUNDABOUT))
        assertTrue(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.UTURN))
    }

    @Test
    fun `passed-route behind puck anchor stays tight for clean dimming`() {
        assertTrue(
            "Route vertex-0 anchor behind puck should stay tight (<= 3m)",
            MapRouteRenderer.ROUTE_BEHIND_PUCK_ANCHOR_M in 0.5..3.0
        )
        assertTrue(MapRouteRenderer.CAMERA_ICON_ALLOW_OVERLAP)
        assertTrue(MapRouteRenderer.CAMERA_ICON_IGNORE_PLACEMENT)
    }

    @Test
    fun `computeEffectiveTurnArrowPreMeters shrinks smoothly and zeroes at 6m or less`() {
        assertEquals(0.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(0), 0.001)
        assertEquals(0.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(6), 0.001)
        assertEquals(0.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(-5), 0.001)

        assertEquals(3.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(7), 0.001)
        assertEquals(3.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(9), 0.001)
        assertEquals(6.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(12), 0.001)
        assertEquals(14.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(20), 0.001)
        assertEquals(16.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(22), 0.001)
        assertEquals(16.0, MapRouteRenderer.computeEffectiveTurnArrowPreMeters(150), 0.001)
        assertEquals(22.0, MapRouteRenderer.computeEffectiveTurnArrowPostMeters(), 0.001)
    }

    @Test
    fun `shouldDisplayTurnArrowForGeometry suppresses near-straight slight bends and keeps real turns`() {
        val straightStem = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2805, 51.5300),
            GeoPoint(25.2810, 51.5300)
        )
        // ~6 deg gentle drift (well below 18 deg threshold)
        val gentleSlightLeft = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2805, 51.5300),
            GeoPoint(25.2810, 51.52994)
        )
        // ~28 deg curved left bend (above 18 deg threshold)
        val curvedSlightLeft = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2805, 51.5300),
            GeoPoint(25.28095, 51.52974)
        )
        val ninetyRight = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2805, 51.5300),
            GeoPoint(25.2805, 51.5305)
        )

        assertFalse(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(null, ninetyRight))
        assertFalse(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.STRAIGHT, straightStem))
        assertFalse(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.SLIGHT_LEFT, straightStem))
        assertFalse(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.SLIGHT_LEFT, gentleSlightLeft))
        assertFalse(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.SLIGHT_RIGHT, gentleSlightLeft))

        assertTrue(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.SLIGHT_LEFT, curvedSlightLeft))
        assertTrue(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.TURN_RIGHT, ninetyRight))
        assertTrue(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.EXIT_RIGHT, ninetyRight))
        assertTrue(MapRouteRenderer.shouldDisplayTurnArrowForGeometry(ManeuverKind.ROUNDABOUT, ninetyRight))
    }

    @Test
    fun `buildTrimmedTrafficBands trims traffic cleanly at split point with zero tail behind car`() {
        val pts = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2810, 51.5300),
            GeoPoint(25.2820, 51.5300),
            GeoPoint(25.2830, 51.5300)
        )
        val spans = listOf(
            MapRouteRenderer.RouteTrafficSpan(startIdx = 0, endIdx = 2, level = CongestionLevel.HEAVY),
            MapRouteRenderer.RouteTrafficSpan(startIdx = 2, endIdx = 3, level = CongestionLevel.MODERATE)
        )
        val splitPoint = GeoPoint(25.2815, 51.5300)
        val trimmed = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = pts,
            trafficSections = spans,
            splitSegmentIndex = 1,
            splitPoint = splitPoint
        )

        assertEquals(1, trimmed.heavy.size)
        assertEquals(splitPoint.lat, trimmed.heavy[0].first().lat, 1e-6)
        assertEquals(pts[2].lat, trimmed.heavy[0].last().lat, 1e-6)
        assertTrue("Heavy band must not contain any vertex behind splitPoint", trimmed.heavy[0].all { it.lat >= splitPoint.lat - 1e-7 })

        assertEquals(1, trimmed.moderate.size)
        assertEquals(pts[2], trimmed.moderate[0].first())
        assertEquals(pts[3], trimmed.moderate[0].last())

        val pastHeavy = MapRouteRenderer.buildTrimmedTrafficBands(
            smoothedPoints = pts,
            trafficSections = spans,
            splitSegmentIndex = 2,
            splitPoint = GeoPoint(25.2825, 51.5300)
        )
        assertTrue("Passed heavy band must be cleared completely", pastHeavy.heavy.isEmpty())
        assertEquals(1, pastHeavy.moderate.size)
        assertEquals(25.2825, pastHeavy.moderate[0].first().lat, 1e-6)
    }
}
