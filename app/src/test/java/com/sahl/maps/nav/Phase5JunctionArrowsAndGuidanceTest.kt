package com.sahl.maps.nav

import androidx.car.app.navigation.model.Maneuver
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5JunctionArrowsAndGuidanceTest {

    @Test
    fun carManeuverMapper_mapsTurnsForksRampsAndRoundaboutExit() {
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.TURN_LEFT))
        assertEquals(Maneuver.TYPE_TURN_NORMAL_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.TURN_RIGHT))
        assertEquals(Maneuver.TYPE_TURN_SLIGHT_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SLIGHT_LEFT))
        assertEquals(Maneuver.TYPE_TURN_SLIGHT_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SLIGHT_RIGHT))
        assertEquals(Maneuver.TYPE_TURN_SHARP_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SHARP_LEFT))
        assertEquals(Maneuver.TYPE_TURN_SHARP_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SHARP_RIGHT))
        assertEquals(Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.EXIT_RIGHT))
        assertEquals(Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.EXIT_LEFT))
        assertEquals(Maneuver.TYPE_U_TURN_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.UTURN))

        val roundabout = CarNavModelMapper.buildManeuver(ManeuverKind.ROUNDABOUT, exitNum = 2)
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, roundabout.type)
        assertEquals(2, roundabout.roundaboutExitNumber)
    }

    @Test
    fun nextStepLookahead_showsOnlyWithin250m() {
        val current = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right"
        )
        val closeNext = NavStep(
            point = GeoPoint(25.2854, 51.5325),
            routeOffsetMeters = 680, // 180m gap <= 250m
            maneuver = ManeuverKind.TURN_LEFT,
            instruction = "Turn left"
        )
        val farNext = NavStep(
            point = GeoPoint(25.2854, 51.5360),
            routeOffsetMeters = 920, // 420m gap > 250m
            maneuver = ManeuverKind.TURN_LEFT,
            instruction = "Turn left"
        )

        assertTrue(CarNavModelMapper.shouldIncludeNextStep(current, closeNext))
        assertFalse(CarNavModelMapper.shouldIncludeNextStep(current, farNext))
        assertFalse(CarNavModelMapper.shouldIncludeNextStep(current, null))
    }

    @Test
    fun junctionTurnArrow_computesOutgoingBearingAtTurnVertex() {
        // Northbound then sharp right eastbound
        val route = listOf(
            GeoPoint(25.2840, 51.5310),
            GeoPoint(25.2850, 51.5310), // maneuver vertex
            GeoPoint(25.2850, 51.5325)
        )
        val geom = MapRouteRenderer.computeTurnArrowGeometry(
            routePoints = route,
            maneuverPoint = route[1],
            hintSegmentIndex = 0
        )
        assertNotNull(geom)
        assertTrue(geom!!.stemPoints.size >= 2)
        // Outgoing branch heads due East (~90 degrees)
        assertTrue("Expected eastbound bearing ~90°, got ${geom.exitBearing}", geom.exitBearing in 75f..105f)
    }

    @Test
    fun approachAutoZoom_zoomsInWithin350mAndEasesBackAfterTurn() {
        val (baseZoom, _) = MapRouteRenderer.navAdaptiveCamera(speedKmh = 60f)
        val (farZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, distanceToNextStepMeters = 500, upcomingManeuver = ManeuverKind.TURN_RIGHT)
        val (midZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, distanceToNextStepMeters = 180, upcomingManeuver = ManeuverKind.TURN_RIGHT)
        val (nearZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, distanceToNextStepMeters = 40, upcomingManeuver = ManeuverKind.TURN_RIGHT)

        assertEquals(baseZoom, farZoom, 1e-4)
        assertTrue(midZoom > baseZoom)
        assertTrue(nearZoom > midZoom)
        assertTrue(nearZoom <= 18.4)
    }

    @Test
    fun spokenStep_includesRoundaboutExitAndForkCuesInEnAndAr() {
        val rb = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 300,
            maneuver = ManeuverKind.ROUNDABOUT,
            instruction = "At the roundabout",
            roundaboutExitNumber = 2
        )
        assertTrue(NavigationEngine.formatSpokenStep(rb, isArabic = false).contains("Take exit 2"))
        assertTrue(NavigationEngine.formatSpokenStep(rb, isArabic = true).contains("خذ المخرج 2"))

        val forkRight = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 300,
            maneuver = ManeuverKind.SLIGHT_RIGHT,
            instruction = ""
        )
        assertEquals("Keep right", NavigationEngine.formatSpokenStep(forkRight, isArabic = false))
        assertEquals("الزم اليمين", NavigationEngine.formatSpokenStep(forkRight, isArabic = true))
    }
}
