package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavStep
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RouteGradientRoundaboutAndRecenterV241Test {

    @Test
    fun passedRouteGradientStops_neverEraseAheadOfPuckOn25KmRouteAndStayContinuousAcrossTrims() {
        val totalLen = 25_000.0

        // 1. On full 25 km route at 200m, 5000m, 18000m: solid start must stay <= puckFrac
        // and transition width must be strictly <= 1.5m (NOT 20-60m!)
        for (alongM in listOf(200.0, 5_000.0, 18_000.0)) {
            val stops = MapRouteRenderer.computePassedRouteGradientStops(
                puckAlongM = alongM,
                trimmedBaseAlongM = 0.0,
                currentLineLengthM = totalLen
            )
            val expectedPuckFrac = alongM / totalLen
            assertEquals(expectedPuckFrac, stops.puckFrac, 1e-9)
            assertTrue("solidStart (${stops.solidStartFrac}) must NEVER exceed puckFrac ($expectedPuckFrac)", stops.solidStartFrac <= expectedPuckFrac + 1e-12)
            assertTrue("transparentEnd (${stops.transparentEndFrac}) must be strictly behind solidStart (${stops.solidStartFrac})", stops.transparentEndFrac < stops.solidStartFrac)
            val transitionMeters = (stops.solidStartFrac - stops.transparentEndFrac) * totalLen
            assertTrue("Transition feather must be <= 1.6m on 25 km route, got ${transitionMeters}m", transitionMeters <= 1.6)
        }

        // 2. Immediately after a structural GeoJSON trim at 12,000m: progress resets cleanly relative
        // to the remaining 13,000m LineString (zero backward snap or ahead erase).
        val postTrimAtPuck = MapRouteRenderer.computePassedRouteGradientStops(
            puckAlongM = 12_000.5,
            trimmedBaseAlongM = 12_000.0,
            currentLineLengthM = 13_000.0
        )
        assertEquals(0.0, postTrimAtPuck.transparentEndFrac, 1e-9)
        assertEquals(0.0, postTrimAtPuck.solidStartFrac, 1e-9)

        // 3. Gradient expression on 25 km route preserves traffic bands ahead of puckFrac and places
        // no transparent stop past puckFrac.
        val puckFrac = 5_000.0 / 25_000.0
        val spans = listOf(
            MapRouteRenderer.TrafficGradientSpan(0.30, 0.45, CongestionLevel.MODERATE),
            MapRouteRenderer.TrafficGradientSpan(0.60, 0.75, CongestionLevel.HEAVY)
        )
        val exprStr = MapRouteRenderer.buildRouteGradientExpression(
            progressFrac = puckFrac,
            trafficSpans = spans,
            isDark = true,
            routeLengthMeters = totalLen
        ).toString()
        assertTrue("Traffic moderate amber band must remain preserved ahead of puck", exprStr.contains("255.0, 212.0, 59.0, 1.0"))
        assertTrue("Traffic heavy red band must remain preserved ahead of puck", exprStr.contains("255.0, 45.0, 45.0, 1.0"))

        val solidAtZero = MapRouteRenderer.buildSolidTrimGradientExpression(
            progressFrac = 0.0,
            colorHex = MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR,
            routeLengthMeters = totalLen
        ).toString()
        assertFalse("progressFrac=0.0 must be 100% opaque with zero transparent stop", solidAtZero.contains("0.0, 0.0, 0.0, 0.0"))
    }

    @Test
    fun roundaboutArc_snapsMonotonicallyAroundCircleWithoutJumpingToExitOrFlashingReroute() {
        // Build a realistic 25m-radius roundabout:
        // Entry heading North -> 12 circular arc vertices around 270 deg CCW -> Exit heading West
        val center = GeoPoint(25.2850, 51.5300)
        val radiusM = 25.0
        val pts = ArrayList<GeoPoint>()
        // Entry leg from South
        pts.add(GeoMath.projectPoint(center, 180.0, 90.0))
        pts.add(GeoMath.projectPoint(center, 180.0, 55.0))
        pts.add(GeoMath.projectPoint(center, 180.0, radiusM))
        // Roundabout arc (South -> East -> North -> West, 12 steps of ~22.5 deg = 270 deg)
        val arcStartIdx = pts.size - 1
        for (step in 1..12) {
            val angleFromNorthDeg = (180.0 - step * 22.5 + 360.0) % 360.0
            pts.add(GeoMath.projectPoint(center, angleFromNorthDeg, radiusM))
        }
        val exitStartIdx = pts.size - 1
        // Exit leg heading West
        pts.add(GeoMath.projectPoint(center, 270.0, 60.0))
        pts.add(GeoMath.projectPoint(center, 270.0, 110.0))

        val geom = GeoMath.precomputeRoute(pts)
        val rbStep = NavStep(
            instruction = "At the roundabout take the 3rd exit",
            maneuver = ManeuverKind.ROUNDABOUT,
            point = pts[arcStartIdx],
            routeOffsetMeters = geom.cumulativeDistances[arcStartIdx].toInt(),
            roundaboutExitNumber = 3
        )

        // 1. Instant post-turn lock-on MUST be disabled on roundabouts (never teleports across circle)
        val nearEntrance = pts[arcStartIdx + 1]
        val lockSnap = NavigationEngine.findPostTurnLockSnap(
            point = nearEntrance,
            geom = geom,
            activeStep = rbStep,
            currentBearingDeg = 270f, // Even if transient heading matches exit leg
            hasValidBearing = true,
            speedMps = 8f
        )
        assertNull("findPostTurnLockSnap must never teleport across a roundabout", lockSnap)

        // 2. Walking step-by-step around the roundabout arc must progress monotonically through
        // arc segments and NEVER leap early onto the exit leg.
        var hintSeg = arcStartIdx
        var prevAlong = geom.cumulativeDistances[arcStartIdx]
        for (i in (arcStartIdx + 1) until exitStartIdx) {
            val probe = pts[i]
            val bearing = GeoMath.bearingDegrees(pts[i - 1], pts[i])
            val snap = GeoMath.snapToPolylineBearingAware(
                point = probe,
                geom = geom,
                hintSegmentIndex = hintSeg,
                bearingDeg = bearing,
                hasValidBearing = true,
                maxForwardWindowMeters = NavigationEngine.ROUNDABOUT_SNAP_FORWARD_WINDOW_M
            )
            assertTrue(
                "Roundabout snap jumped early onto exit leg (seg=${snap.segmentIndex} >= $exitStartIdx) at arc vertex $i",
                snap.segmentIndex < exitStartIdx
            )
            assertTrue(
                "Roundabout progression must be monotonic (prev=$prevAlong, now=${snap.distanceAlongRouteMeters})",
                snap.distanceAlongRouteMeters >= prevAlong - 2.0
            )
            prevAlong = snap.distanceAlongRouteMeters
            hintSeg = snap.segmentIndex
        }

        // 3. Single-fix curvature heading swing inside roundabout must NEVER trigger Rerouting...
        val inZone = NavigationEngine.isInsideRoundaboutZone(
            point = pts[arcStartIdx + 3],
            activeStep = rbStep,
            prevStep = null,
            distanceToNextStepMeters = 18,
            steps = listOf(rbStep)
        )
        assertTrue("Expected vehicle inside roundabout zone", inZone)
        assertFalse(
            "Single fix with 95 deg heading swing and 32m offset inside roundabout must NOT flash Rerouting",
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 32.0,
                offRouteLimitMeters = NavigationEngine.OFF_ROUTE_THRESHOLD_M,
                hasValidBearing = true,
                bearingDeg = 100f,
                segBearingDeg = 5f,
                consecutiveOffRouteFixes = 1,
                inRoundaboutZone = true
            )
        )
        assertTrue(
            "Sustained > 55m off-route for 3+ fixes and >= 3s should still reroute after missing the roundabout",
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 62.0,
                offRouteLimitMeters = NavigationEngine.OFF_ROUTE_THRESHOLD_M,
                hasValidBearing = true,
                bearingDeg = 100f,
                segBearingDeg = 5f,
                consecutiveOffRouteFixes = 3,
                offRouteSustainedMs = 3_500L,
                inRoundaboutZone = true
            )
        )

        // 4. Velocity dead-reckoning lead is tightly bounded entering/inside roundabouts
        val rbCeiling = ChoreographerNavLoop.computeTurnOvershootCeilingMeters(
            isActiveNav = true,
            upcomingManeuver = ManeuverKind.ROUNDABOUT,
            distanceToNextStepMeters = 35
        )
        assertTrue("Roundabout velocity projection ceiling must be <= 4.0m, got $rbCeiling", rbCeiling <= 4.0)
    }

    @Test
    fun recenterPillVisibility_alwaysHiddenWhileActivelyFollowingInNavAndSimulation() {
        // Actively following in real nav or simulation -> Recenter pill MUST be hidden
        assertFalse(
            MainActivity.shouldShowRecenterPill(
                mode = NavMode.NAVIGATING,
                isFollowing = true,
                isOverviewMode = false
            )
        )
        // User panned away / free-look during nav -> Recenter pill MUST be visible
        assertTrue(
            MainActivity.shouldShowRecenterPill(
                mode = NavMode.NAVIGATING,
                isFollowing = false,
                isOverviewMode = false
            )
        )
        // User entered route Overview during nav -> Recenter pill MUST be visible
        assertTrue(
            MainActivity.shouldShowRecenterPill(
                mode = NavMode.NAVIGATING,
                isFollowing = true,
                isOverviewMode = true
            )
        )
        // Non-navigating modes -> Recenter pill is hidden (Explore uses fabRecenter)
        for (mode in listOf(NavMode.EXPLORE, NavMode.PREVIEW, NavMode.ARRIVED)) {
            assertFalse(
                MainActivity.shouldShowRecenterPill(
                    mode = mode,
                    isFollowing = false,
                    isOverviewMode = false
                )
            )
        }
    }
}
