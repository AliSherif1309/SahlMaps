package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class ZeroTailRouteTrimV262Test {

    @Test
    fun activeRouteAnchorIsDirectlyUnderPuckCenter() {
        assertEquals(0.0, MapRouteRenderer.ACTIVE_ROUTE_PUCK_ANCHOR_OFFSET_M, 0.0)
        assertEquals(1.0, MapRouteRenderer.ACTIVE_TRIM_MIN_MOVE_M, 0.0)
        assertEquals(2.5, MapRouteRenderer.ACTIVE_TRIM_FAST_MOVE_M, 0.0)
        assertEquals(60L, MapRouteRenderer.ACTIVE_TRIM_MIN_INTERVAL_MS)
    }

    @Test
    fun shouldTrimActiveRouteTailHandlesInitialJitterAndThresholds() {
        assertTrue(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 0L, movedMeters = 0.0, isInitialTrim = true))
        assertFalse(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 500L, movedMeters = 0.99))
        assertFalse(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 500L, movedMeters = Double.NaN))
        assertFalse(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 59L, movedMeters = 1.5))
        assertTrue(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 60L, movedMeters = 1.0))
        assertTrue(MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs = 0L, movedMeters = 2.5))
    }

    @Test
    fun sliceRemainingRouteAtAlongMetersHandlesStartMidVertexAndNearEnd() {
        val pts = listOf(
            GeoPoint(24.7000, 46.6000),
            GeoPoint(24.7010, 46.6000),
            GeoPoint(24.7010, 46.6010),
            GeoPoint(24.7020, 46.6010)
        )
        val mlPts = pts.map { Point.fromLngLat(it.lon, it.lat) }
        val cum = doubleArrayOf(0.0, 100.0, 200.0, 300.0)

        // Start
        val start = MapRouteRenderer.sliceRemainingRouteAtAlongMeters(pts, mlPts, cum, 0.0)
        assertNotNull(start)
        assertEquals(0, start!!.segIdx)
        assertEquals(4, start.remainingPoints.size)
        assertEquals(24.7000, start.splitPoint.lat, 1e-9)
        assertEquals(300.0, start.newBaseLengthMeters, 1e-6)

        // Mid-segment
        val mid = MapRouteRenderer.sliceRemainingRouteAtAlongMeters(pts, mlPts, cum, 150.0)
        assertNotNull(mid)
        assertEquals(1, mid!!.segIdx)
        assertEquals(3, mid.remainingPoints.size)
        assertEquals(24.7010, mid.splitPoint.lat, 1e-9)
        assertEquals(46.6005, mid.splitPoint.lon, 1e-9)
        assertEquals(24.7010, mid.remainingPoints[0].latitude(), 1e-9)
        assertEquals(46.6005, mid.remainingPoints[0].longitude(), 1e-9)
        assertEquals(150.0, mid.newBaseLengthMeters, 1e-6)

        // Exact vertex
        val vertex = MapRouteRenderer.sliceRemainingRouteAtAlongMeters(pts, mlPts, cum, 200.0)
        assertNotNull(vertex)
        assertEquals(2, vertex!!.segIdx)
        assertEquals(2, vertex.remainingPoints.size)
        assertEquals(24.7010, vertex.splitPoint.lat, 1e-9)
        assertEquals(46.6010, vertex.splitPoint.lon, 1e-9)
        assertEquals(100.0, vertex.newBaseLengthMeters, 1e-6)

        // Near end (clamped safely to keep 2 vertices)
        val end = MapRouteRenderer.sliceRemainingRouteAtAlongMeters(pts, mlPts, cum, 299.9)
        assertNotNull(end)
        assertEquals(2, end!!.segIdx)
        assertEquals(2, end.remainingPoints.size)
        assertEquals(1.0, end.newBaseLengthMeters, 1e-6)
    }

    @Test
    fun monotonicProgressionAt60FpsNeverLivelocksAndCapsTailLag() {
        val speedsKmh = listOf(29.0, 100.0)
        for (speedKmh in speedsKmh) {
            val metersPerSecond = speedKmh / 3.6
            val tickMs = 16L
            val pts = List(40) { i -> GeoPoint(24.7000 + i * 0.0005, 46.6000) }
            val mlPts = pts.map { Point.fromLngLat(it.lon, it.lat) }
            val cum = DoubleArray(pts.size) { i -> i * 50.0 }

            var lastTrimmedAlongM = -1.0
            var lastTrimTimeMs = 0L
            var trimCount = 0
            var maxLagM = 0.0

            for (tick in 0 until 100) {
                val nowMs = tick * tickMs
                val alongM = (tick * tickMs / 1000.0) * metersPerSecond
                val anchorAlongM = (alongM - MapRouteRenderer.ACTIVE_ROUTE_PUCK_ANCHOR_OFFSET_M).coerceAtLeast(0.0)
                val movedM = if (lastTrimmedAlongM >= 0.0) anchorAlongM - lastTrimmedAlongM else Double.MAX_VALUE
                val elapsedMs = nowMs - lastTrimTimeMs

                if (MapRouteRenderer.shouldTrimActiveRouteTail(elapsedMs, movedM, isInitialTrim = lastTrimmedAlongM < 0.0)) {
                    val slice = MapRouteRenderer.sliceRemainingRouteAtAlongMeters(pts, mlPts, cum, anchorAlongM)
                    assertNotNull(slice)
                    assertTrue(anchorAlongM >= lastTrimmedAlongM)
                    lastTrimmedAlongM = anchorAlongM
                    lastTrimTimeMs = nowMs
                    trimCount++
                }

                val lagM = alongM - lastTrimmedAlongM
                if (lagM > maxLagM) maxLagM = lagM
            }

            assertTrue("Expected frequent trims at $speedKmh km/h, got $trimCount", trimCount >= 10)
            assertTrue("Expected zero-tail lag <= 2.5m at $speedKmh km/h, got $maxLagM", maxLagM <= 2.5 + 1e-6)
        }
    }
}
