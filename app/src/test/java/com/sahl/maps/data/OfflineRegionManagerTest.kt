package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRegionManagerTest {

    @Test
    fun cityAreaIsWithinTileLimit() {
        // ~26 km x 26 km box around Doha (delta = 0.12) across zoom 9..15
        val centerLat = 25.2854
        val centerLon = 51.5310
        val delta = 0.12
        val tiles = OfflineRegionManager.estimateTileCount(
            north = centerLat + delta,
            south = centerLat - delta,
            east = centerLon + delta,
            west = centerLon - delta,
            minZoom = 9,
            maxZoom = 15
        )
        assertTrue("Expected > 0 tiles, got $tiles", tiles > 0)
        assertTrue(
            "Expected ~26 km box ($tiles tiles) to fit under ${OfflineRegionManager.MAX_TILES_PER_REGION}",
            OfflineRegionManager.isWithinTileLimit(
                north = centerLat + delta,
                south = centerLat - delta,
                east = centerLon + delta,
                west = centerLon - delta
            )
        )
    }

    @Test
    fun countryScaleAreaExceedsTileLimit() {
        // Huge multi-degree bounding box should be rejected by the safe tile cap
        val tiles = OfflineRegionManager.estimateTileCount(
            north = 28.0,
            south = 22.0,
            east = 54.0,
            west = 46.0,
            minZoom = 9,
            maxZoom = 15
        )
        assertTrue("Expected country-scale area ($tiles) to exceed cap", tiles > OfflineRegionManager.MAX_TILES_PER_REGION)
        assertFalse(
            OfflineRegionManager.isWithinTileLimit(
                north = 28.0,
                south = 22.0,
                east = 54.0,
                west = 46.0
            )
        )
    }

    @Test
    fun bytesToMbConvertsAccurately() {
        assertEquals(0.0, OfflineRegionManager.bytesToMb(-10L), 0.0001)
        assertEquals(1.0, OfflineRegionManager.bytesToMb(1024L * 1024L), 0.0001)
        assertEquals(2.5, OfflineRegionManager.bytesToMb((2.5 * 1024 * 1024).toLong()), 0.001)
    }

    @Test
    fun totalSizeBytesSumsNonNegativeValues() {
        assertEquals(0L, OfflineRegionManager.totalSizeBytes(emptyList()))
        assertEquals(350L, OfflineRegionManager.totalSizeBytes(listOf(100L, -50L, 250L)))
    }

    @Test
    fun boundsAroundCreatesValidBoxWithinTileLimit() {
        val center = GeoPoint(25.2854, 51.5310)
        val bounds = OfflineRegionManager.boundsAround(center, 15.0)
        assertEquals(center.lat, bounds.center.latitude, 0.001)
        assertEquals(center.lon, bounds.center.longitude, 0.001)
        assertTrue(bounds.latitudeNorth > center.lat)
        assertTrue(bounds.latitudeSouth < center.lat)
        assertTrue(bounds.longitudeEast > center.lon)
        assertTrue(bounds.longitudeWest < center.lon)
        assertTrue(OfflineRegionManager.estimateTileCount(bounds) <= OfflineRegionManager.MAX_TILES_PER_REGION)
    }
}
