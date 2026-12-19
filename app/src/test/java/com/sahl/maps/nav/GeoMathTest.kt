package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import org.junit.Assert.*
import org.junit.Test

class GeoMathTest {

    @Test
    fun distanceMeters_dohaCornicheToKataraIsApprox8Km() {
        val corniche = GeoPoint(25.2854, 51.5310)
        val katara = GeoPoint(25.3596, 51.5256)
        val dist = GeoMath.distanceMeters(corniche, katara)
        assertTrue("Expected ~8.2 km, got $dist", dist in 7800.0..8600.0)
    }

    @Test
    fun snapToPolyline_computesAlongRouteAndRemainingDistance() {
        val line = listOf(
            GeoPoint(25.2854, 51.5310),
            GeoPoint(25.2954, 51.5310),
            GeoPoint(25.3054, 51.5310)
        )
        // Roughly halfway along segment 0, slightly east (~20m)
        val gps = GeoPoint(25.2904, 51.5312)
        val snap = GeoMath.snapToPolyline(gps, line)

        assertEquals(0, snap.segmentIndex)
        assertTrue("Expected off-route < 30m, got ${snap.distanceOffRouteMeters}", snap.distanceOffRouteMeters < 30.0)
        assertEquals(25.2904, snap.snappedPoint.lat, 1e-4)
        assertEquals(51.5310, snap.snappedPoint.lon, 1e-4)
        assertTrue(snap.distanceAlongRouteMeters in 500.0..620.0)
        assertTrue(snap.remainingDistanceMeters in 1600.0..1750.0)
    }

    @Test
    fun snapToPolyline_forwardBiasedHintPreventsUTurnJump() {
        // Build a long U-turn / loop polyline: 50 segments north (0..49), turnaround, then 50 segments south (51..100)
        // Outbound leg runs at lon=51.5310; return leg runs parallel 15m east at lon=51.53115
        val points = mutableListOf<GeoPoint>()
        for (i in 0..50) {
            points.add(GeoPoint(25.2800 + i * 0.0005, 51.5310))
        }
        for (i in 50 downTo 0) {
            points.add(GeoPoint(25.2800 + i * 0.0005, 51.53115))
        }

        // Car is near segment 5 on the outbound leg, slightly closer to the return leg (segment 95)
        val gps = GeoPoint(25.2800 + 5 * 0.0005, 51.53112)

        // Without hint, full-route scan snaps to the return leg (~segment 95)
        val fullScan = GeoMath.snapToPolyline(gps, points, hintSegmentIndex = null)
        assertTrue("Full scan should pick closer return leg, got seg ${fullScan.segmentIndex}", fullScan.segmentIndex > 80)

        // With forward-biased hint=4, local window [0..44] keeps the car on the outbound leg (~segment 5)
        val hinted = GeoMath.snapToPolyline(gps, points, hintSegmentIndex = 4)
        assertTrue("Hinted snap should stay on outbound leg, got seg ${hinted.segmentIndex}", hinted.segmentIndex in 3..7)
        assertTrue(hinted.distanceOffRouteMeters < 20.0)

        // If car truly jumped far away (>45m from local window), it falls back to full-route scan
        val farOnReturn = GeoPoint(25.2800 + 5 * 0.0005, 51.5320) // ~100m east, still closer to return leg
        val fallback = GeoMath.snapToPolyline(farOnReturn, points, hintSegmentIndex = 4)
        assertTrue("Fallback should scan full route when >45m off local window", fallback.segmentIndex > 80)
    }

    @Test
    fun gpsFilter_rejectsLowAccuracyOrNetworkWhenRecentGpsExists() {
        val t0 = 100_000L
        // Reject network provider when GPS fix was 2s ago
        assertFalse(GpsFilter.shouldAccept(isGpsProvider = false, accuracyMeters = 12f, timestampMs = t0 + 2_000L, lastGpsFixMs = t0))
        // Reject low-accuracy GPS fix (>35m) when recent GPS fix exists (<5s)
        assertFalse(GpsFilter.shouldAccept(isGpsProvider = true, accuracyMeters = 48f, timestampMs = t0 + 2_000L, lastGpsFixMs = t0))
        // Accept good GPS fix (<=35m)
        assertTrue(GpsFilter.shouldAccept(isGpsProvider = true, accuracyMeters = 12f, timestampMs = t0 + 1_000L, lastGpsFixMs = t0))
        // Accept fix when last GPS is stale (>=5s)
        assertTrue(GpsFilter.shouldAccept(isGpsProvider = true, accuracyMeters = 42f, timestampMs = t0 + 6_000L, lastGpsFixMs = t0))
    }

    @Test
    fun shortestAngleDelta_handlesWrapAround() {
        assertEquals(20f, GeoMath.shortestAngleDelta(350f, 10f), 0.01f)
        assertEquals(-20f, GeoMath.shortestAngleDelta(10f, 350f), 0.01f)
    }

    @Test
    fun findUpcomingIncident_detectsIncidentWithin80mAnd1500mAhead() {
        val route = listOf(
            GeoPoint(25.2800, 51.5310),
            GeoPoint(25.2850, 51.5310), // ~556m north
            GeoPoint(25.2900, 51.5310), // ~1112m north
            GeoPoint(25.3100, 51.5310)  // ~3336m north
        )
        val tooFarOffRoute = com.sahl.maps.data.TrafficIncident(
            id = "far-off",
            kind = com.sahl.maps.data.IncidentKind.ACCIDENT,
            point = GeoPoint(25.2850, 51.5330), // ~200m east
            description = "Side street accident",
            delaySeconds = 120
        )
        val tooFarAhead = com.sahl.maps.data.TrafficIncident(
            id = "far-ahead",
            kind = com.sahl.maps.data.IncidentKind.CLOSURE,
            point = GeoPoint(25.3050, 51.5310), // ~2.7km ahead
            description = "Distant closure",
            delaySeconds = 300
        )
        val rightAhead = com.sahl.maps.data.TrafficIncident(
            id = "ahead",
            kind = com.sahl.maps.data.IncidentKind.ROADWORK,
            point = GeoPoint(25.2870, 51.5312), // ~780m ahead, ~20m off route
            description = "Roadwork ahead",
            delaySeconds = 180
        )

        val found = GeoMath.findUpcomingIncident(
            incidents = listOf(tooFarOffRoute, tooFarAhead, rightAhead),
            routePoints = route,
            traversedPointIndex = 0
        )
        assertNotNull(found)
        assertEquals("ahead", found?.id)

        // Once traversed past segment 2, the earlier incident is no longer ahead
        val afterPassing = GeoMath.findUpcomingIncident(
            incidents = listOf(rightAhead),
            routePoints = route,
            traversedPointIndex = 2
        )
        assertNull(afterPassing)
    }

    @Test
    fun speedAdaptiveCamera_transitionsFromCityToHighway() {
        val (cityZoom, cityTilt) = GeoMath.speedAdaptiveCamera(25)
        val (hwyZoom, hwyTilt) = GeoMath.speedAdaptiveCamera(115)
        assertEquals(16.8, cityZoom, 0.05)
        assertEquals(48.0, cityTilt, 0.1)
        assertEquals(15.0, hwyZoom, 0.05)
        assertEquals(55.0, hwyTilt, 0.1)
    }

    @Test
    fun projectPoint_projectsForwardAlongBearing() {
        val origin = GeoPoint(25.2854, 51.5310)
        val projected = GeoMath.projectPoint(origin, 0.0, 500.0)
        assertTrue(projected.lat > origin.lat)
        assertEquals(origin.lon, projected.lon, 1e-4)
        assertEquals(500.0, GeoMath.distanceMeters(origin, projected), 5.0)
    }

    @Test
    fun findUpcomingReport_findsNearestOnRouteReportWithinLookahead() {
        val pts = (0..10).map { GeoPoint(25.2800, 51.5300 + it * 0.001) } // ~1000 m east
        val onRoute = com.sahl.maps.data.RoadReport(
            id = "rep-1",
            kind = com.sahl.maps.data.HazardKind.POLICE,
            point = GeoPoint(25.2800, 51.5340), // ~400 m ahead
            createdAtMillis = 1L,
            expiresAtMillis = 9_999_999L
        )
        val farOffRoute = com.sahl.maps.data.RoadReport(
            id = "rep-2",
            kind = com.sahl.maps.data.HazardKind.ACCIDENT,
            point = GeoPoint(25.2860, 51.5320), // ~660 m north, off corridor
            createdAtMillis = 1L,
            expiresAtMillis = 9_999_999L
        )
        val found = GeoMath.findUpcomingReport(listOf(farOffRoute, onRoute), pts, traversedPointIndex = 0)
        assertNotNull(found)
        assertEquals("rep-1", found!!.first.id)
        assertTrue(found.second in 300..500)
    }

    @Test
    fun remainingRoutePoints_slicesStrictlyAtProjectedPointWithZeroTail() {
        val poly = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2800, 51.5320),
            GeoPoint(25.2800, 51.5340),
            GeoPoint(25.2800, 51.5360)
        )
        // Vehicle midway along segment 1 (between 51.5320 and 51.5340), slightly off-axis
        val vehicle = GeoPoint(25.2801, 51.5330)
        val remaining = GeoMath.remainingRoutePoints(poly, vehicle, hintSegmentIndex = 1)
        assertEquals(3, remaining.size)
        // First point must be the forward-snapped projection on segment 1, NOT any point behind the vehicle
        assertEquals(25.2800, remaining.first().lat, 1e-5)
        assertEquals(51.5330, remaining.first().lon, 1e-5)
        // Vertices 0 and 1 behind the vehicle must be completely absent
        assertTrue(remaining.none { it.lon < 51.5329 })
        assertEquals(poly[2], remaining[1])
        assertEquals(poly[3], remaining[2])
    }

    @Test
    fun remainingRoutePoints_explicitProjectedPointAndSegmentIndex_dropsEarlierVertices() {
        val poly = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2800, 51.5320),
            GeoPoint(25.2800, 51.5340)
        )
        val snapped = GeoPoint(25.2800, 51.5325)
        val remaining = GeoMath.remainingRoutePoints(poly, snapped, segmentIndex = 1)
        assertEquals(2, remaining.size)
        assertEquals(snapped, remaining[0])
        assertEquals(poly[2], remaining[1])
    }
}
