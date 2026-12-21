package com.sahl.maps.ui

import android.app.Application
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.nav.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class JunctionTurnArrowTest {

    @Test
    fun ninetyDegreeRightTurn_arrowFollowsExactRouteVerticesAndExitBearing() {
        // Approach heading north (0 deg) to intersection, then sharp 90 deg right heading east (90 deg)
        val approachStart = GeoPoint(25.285000, 51.531000)
        val corner = GeoPoint(25.285450, 51.531000) // ~50m north
        val exitEnd = GeoPoint(25.285450, 51.531500) // ~50m east
        val route = listOf(approachStart, corner, exitEnd)

        val geom = MapRouteRenderer.computeTurnArrowGeometry(
            routePoints = route,
            maneuverPoint = corner,
            hintSegmentIndex = 0
        )
        assertNotNull(geom)
        geom!!

        assertTrue("Expected at least 3 vertices (approach, corner, exit)", geom.stemPoints.size >= 3)
        // Every vertex in the arrow stem must lie strictly ON the exact route polyline
        for (pt in geom.stemPoints) {
            val dist = GeoMath.distanceToPolylineMeters(pt, route)
            assertTrue("Vertex $pt deviated ${dist}m from route polyline", dist <= 0.5)
        }
        // Corner vertex itself must be preserved (never cut diagonally across the intersection)
        val cornerDist = geom.stemPoints.minOf { GeoMath.distanceMeters(it, corner) }
        assertTrue("Expected arrow stem to pass through corner vertex, min dist=${cornerDist}m", cornerDist <= 0.1)

        // Arrowhead must sit at the exact end point and match outgoing segment bearing
        assertEquals(geom.stemPoints.last(), geom.tipPoint)
        val expectedBearing = GeoMath.bearingDegrees(corner, exitEnd)
        val bearingDiff = abs(((geom.exitBearing - expectedBearing + 540.0) % 360.0) - 180.0)
        assertTrue("Expected bearing ~$expectedBearing deg, got ${geom.exitBearing} deg (diff=$bearingDiff)", bearingDiff <= 0.5)
    }

    @Test
    fun slipLaneRightTurn_preservesAllIntermediateVertices() {
        // Approach north, enter a curved slip lane with 3 intermediate vertices, merge east
        val route = listOf(
            GeoPoint(25.285000, 51.531000),
            GeoPoint(25.285250, 51.531000),
            GeoPoint(25.285330, 51.531040),
            GeoPoint(25.285390, 51.531110),
            GeoPoint(25.285420, 51.531200),
            GeoPoint(25.285420, 51.531550)
        )
        val maneuver = route[2]
        val geom = MapRouteRenderer.computeTurnArrowGeometry(
            routePoints = route,
            maneuverPoint = maneuver,
            hintSegmentIndex = 2
        )
        assertNotNull(geom)
        geom!!

        for (pt in geom.stemPoints) {
            val dist = GeoMath.distanceToPolylineMeters(pt, route)
            assertTrue("Slip-lane vertex $pt deviated ${dist}m from route polyline", dist <= 0.5)
        }
        val expectedBearing = GeoMath.bearingDegrees(
            geom.stemPoints[geom.stemPoints.lastIndex - 1],
            geom.stemPoints.last()
        )
        val bearingDiff = abs(((geom.exitBearing - expectedBearing + 540.0) % 360.0) - 180.0)
        assertTrue("Bearing mismatch: expected $expectedBearing, got ${geom.exitBearing}", bearingDiff <= 0.2)
    }
}
