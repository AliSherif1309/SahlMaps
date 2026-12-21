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

    @Test
    fun smoothRouteCorners_clampsDeviationWithinOnePointFiveMetersAndPreservesEndpoints() {
        // Includes a gentle bend, a sharp 90-degree corner, and a tight hairpin turn
        val raw = listOf(
            GeoPoint(25.280000, 51.530000),
            GeoPoint(25.280450, 51.530000), // ~50m north
            GeoPoint(25.280450, 51.530500), // 90 deg east (~50m)
            GeoPoint(25.280700, 51.530750), // 45 deg NE (~37m)
            GeoPoint(25.280300, 51.530600), // tight ~140 deg hairpin
            GeoPoint(25.280100, 51.531100)
        )
        val smoothed = MapRouteRenderer.smoothRouteCorners(raw)
        assertEquals(raw.first(), smoothed.points.first())
        assertEquals(raw.last(), smoothed.points.last())
        assertTrue("Expected multi-pass smoothing to insert curved vertices", smoothed.points.size > raw.size)
        assertEquals(raw.size, smoothed.originalToSmoothedIndex.size)
        assertEquals(0, smoothed.originalToSmoothedIndex.first())
        assertEquals(smoothed.points.lastIndex, smoothed.originalToSmoothedIndex.last())

        // Every smoothed vertex must lie within MAX_SMOOTH_DEVIATION_M (1.5m) of the raw polyline
        for (pt in smoothed.points) {
            val dev = GeoMath.distanceToPolylineMeters(pt, raw)
            assertTrue(
                "Smoothed vertex $pt deviated ${dev}m (> ${MapRouteRenderer.MAX_SMOOTH_DEVIATION_M}m) from raw polyline",
                dev <= MapRouteRenderer.MAX_SMOOTH_DEVIATION_M
            )
        }
    }

    @Test
    fun computeExitTangentBearing_usesFinalEightToTenMeterTangentOverTinyEndSegment() {
        // Straight 15m eastbound exit followed by a tiny 0.4m slightly noisy stub angled north-east
        val p0 = GeoPoint(25.285000, 51.531000)
        val p1 = GeoPoint(25.285000, 51.531150) // ~15m east
        val tinyStub = GeoPoint(25.2850025, 51.531153) // ~0.4m angled ~40 deg NE
        val stem = listOf(p0, p1, tinyStub)

        val tangentBearing = MapRouteRenderer.computeExitTangentBearing(
            stem = stem,
            fallbackBearing = 0f,
            tangentMeters = MapRouteRenderer.TURN_ARROW_EXIT_TANGENT_M
        )
        // Because the tangent spans ~9m backward, the tiny 0.4m stub cannot throw off the exit bearing
        val diffFromEast = abs(((tangentBearing - 90.0 + 540.0) % 360.0) - 180.0)
        assertTrue("Expected exit tangent bearing near 90 deg, got $tangentBearing (diff=$diffFromEast)", diffFromEast <= 3.0)
    }

    @Test
    fun smoothedCurveTurnArrow_spans28PreAnd32PostAndAlignsExitTangent() {
        val raw = listOf(
            GeoPoint(25.284500, 51.531000), // ~55m south of corner
            GeoPoint(25.285000, 51.531000), // corner vertex
            GeoPoint(25.285000, 51.531600)  // ~60m east of corner
        )
        val smoothed = MapRouteRenderer.smoothRouteCorners(raw)
        val geom = MapRouteRenderer.computeTurnArrowGeometry(
            routePoints = smoothed.points,
            maneuverPoint = raw[1],
            hintSegmentIndex = smoothed.originalToSmoothedIndex[1]
        )
        assertNotNull(geom)
        geom!!

        var totalLen = 0.0
        for (i in 1 until geom.stemPoints.size) {
            totalLen += GeoMath.distanceMeters(geom.stemPoints[i - 1], geom.stemPoints[i])
        }
        // ~28m approach + ~32m exit (~60m total, slightly shorter by the rounded corner arc)
        assertTrue("Expected arrow length near 56-62m, got ${totalLen}m", totalLen in 54.0..62.0)
        val diffFromEast = abs(((geom.exitBearing - 90.0 + 540.0) % 360.0) - 180.0)
        assertTrue("Expected smoothed exit bearing near 90 deg, got ${geom.exitBearing}", diffFromEast <= 1.0)
    }
}
