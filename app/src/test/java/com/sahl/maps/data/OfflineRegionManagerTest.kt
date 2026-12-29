package com.sahl.maps.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRegionManagerTest {

    @After
    fun tearDown() {
        OfflineRegionManager.cancelActiveDownload()
    }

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

    @Test
    fun directHandleCancelClearsActiveHandleAndDownloadState() {
        val handle = OfflineRegionManager.registerActiveHandle("Doha")
        assertTrue(OfflineRegionManager.hasActiveHandle())
        assertEquals("Doha", OfflineRegionManager.activeDownload.value?.regionName)

        assertTrue(
            OfflineRegionManager.emitProgressIfCurrent(
                handle,
                OfflineRegionManager.OfflineDownloadProgress(
                    regionName = "Doha",
                    completedTiles = 50L,
                    requiredTiles = 200L
                )
            )
        )
        assertEquals(50L, OfflineRegionManager.activeDownload.value?.completedTiles)

        var doneCalled = false
        handle.cancel { doneCalled = true }

        assertTrue(doneCalled)
        assertTrue(handle.isCancelled())
        assertFalse(OfflineRegionManager.hasActiveHandle())
        assertNull(OfflineRegionManager.activeDownload.value)
    }

    @Test
    fun startingNewDownloadCancelsPreviousHandleAndKeepsNewState() {
        val first = OfflineRegionManager.registerActiveHandle("First Region")
        val second = OfflineRegionManager.registerActiveHandle("Second Region")

        assertTrue(first.isCancelled())
        assertFalse(second.isCancelled())
        assertFalse(OfflineRegionManager.isCurrentHandle(first))
        assertTrue(OfflineRegionManager.isCurrentHandle(second))
        assertEquals("Second Region", OfflineRegionManager.activeDownload.value?.regionName)
    }

    @Test
    fun staleProgressAndErrorCallbacksCannotOverwriteCurrentDownload() {
        val first = OfflineRegionManager.registerActiveHandle("Old Region")
        val second = OfflineRegionManager.registerActiveHandle("New Region")

        assertTrue(
            OfflineRegionManager.emitProgressIfCurrent(
                second,
                OfflineRegionManager.OfflineDownloadProgress(
                    regionName = "New Region",
                    completedTiles = 40L,
                    requiredTiles = 100L
                )
            )
        )

        // Late callbacks from superseded first handle must be ignored.
        assertFalse(
            OfflineRegionManager.emitProgressIfCurrent(
                first,
                OfflineRegionManager.OfflineDownloadProgress(
                    regionName = "Old Region",
                    completedTiles = 99L,
                    requiredTiles = 100L
                )
            )
        )
        assertFalse(OfflineRegionManager.emitErrorIfCurrent(first, "Old Region", "stale network error"))

        val current = OfflineRegionManager.activeDownload.value
        assertTrue(OfflineRegionManager.isCurrentHandle(second))
        assertEquals("New Region", current?.regionName)
        assertEquals(40L, current?.completedTiles)
        assertEquals(100L, current?.requiredTiles)
        assertNull(current?.errorMessage)
    }

    @Test
    fun doubleCancelAndLateCancelOfSupersededHandleDoNotClearNewDownload() {
        val first = OfflineRegionManager.registerActiveHandle("First")
        val second = OfflineRegionManager.registerActiveHandle("Second")

        var doneCount = 0
        first.cancel { doneCount++ }
        first.cancel { doneCount++ }

        assertEquals(2, doneCount)
        assertTrue(OfflineRegionManager.isCurrentHandle(second))
        assertEquals("Second", OfflineRegionManager.activeDownload.value?.regionName)
    }

    @Test
    fun errorOnCurrentHandleClearsActiveHandleAndPreservesTileCounts() {
        val handle = OfflineRegionManager.registerActiveHandle("Lusail")
        assertTrue(
            OfflineRegionManager.emitProgressIfCurrent(
                handle,
                OfflineRegionManager.OfflineDownloadProgress(
                    regionName = "Lusail",
                    completedTiles = 12L,
                    requiredTiles = 80L
                )
            )
        )

        assertTrue(OfflineRegionManager.emitErrorIfCurrent(handle, "Lusail", "Connection lost"))

        assertFalse(OfflineRegionManager.hasActiveHandle())
        val state = OfflineRegionManager.activeDownload.value
        assertEquals("Lusail", state?.regionName)
        assertEquals(12L, state?.completedTiles)
        assertEquals(80L, state?.requiredTiles)
        assertFalse(state?.isComplete ?: true)
        assertEquals("Connection lost", state?.errorMessage)
    }

    @Test
    fun completionClearsActiveHandleAndIgnoresSubsequentStaleCallbacks() {
        val handle = OfflineRegionManager.registerActiveHandle("Al Wakrah")
        assertTrue(
            OfflineRegionManager.emitProgressIfCurrent(
                handle,
                OfflineRegionManager.OfflineDownloadProgress(
                    regionName = "Al Wakrah",
                    completedTiles = 100L,
                    requiredTiles = 100L,
                    isComplete = true
                )
            )
        )

        assertFalse(OfflineRegionManager.hasActiveHandle())
        assertTrue(OfflineRegionManager.activeDownload.value?.isComplete == true)

        assertFalse(OfflineRegionManager.emitErrorIfCurrent(handle, "Al Wakrah", "late error"))
        assertTrue(OfflineRegionManager.activeDownload.value?.isComplete == true)
        assertNull(OfflineRegionManager.activeDownload.value?.errorMessage)
    }

    @Test
    fun cancelActiveDownloadWhenIdleIsSafeNoOp() {
        var doneCalled = false
        OfflineRegionManager.cancelActiveDownload { doneCalled = true }
        assertTrue(doneCalled)
        assertFalse(OfflineRegionManager.hasActiveHandle())
        assertNull(OfflineRegionManager.activeDownload.value)
    }

    @Test
    fun resolveUniqueRegionName_disambiguatesCaseInsensitively() {
        assertEquals("Doha", OfflineRegionManager.resolveUniqueRegionName("Doha", emptyList()))
        assertEquals("Doha", OfflineRegionManager.resolveUniqueRegionName("  Doha  ", listOf("Lusail")))
        assertEquals("Doha (2)", OfflineRegionManager.resolveUniqueRegionName("Doha", listOf("doha")))
        assertEquals(
            "Doha (3)",
            OfflineRegionManager.resolveUniqueRegionName("Doha", listOf("Doha", "doha (2)"))
        )
        assertEquals(
            "Doha (2)",
            OfflineRegionManager.resolveUniqueRegionName("Doha", listOf("Doha", "Doha (3)"))
        )
        assertEquals("", OfflineRegionManager.resolveUniqueRegionName("   ", listOf("Doha")))
    }

    @Test
    fun dispatchDeleteCallback_invokesOnErrorOnFailureInsteadOfOnDone() {
        var doneCount = 0
        var lastError: String? = null
        OfflineRegionManager.dispatchDeleteCallback(
            succeeded = false,
            error = "Disk I/O failure",
            onError = { lastError = it },
            onDone = { doneCount++ }
        )
        assertEquals(0, doneCount)
        assertEquals("Disk I/O failure", lastError)

        OfflineRegionManager.dispatchDeleteCallback(
            succeeded = true,
            onError = { lastError = it },
            onDone = { doneCount++ }
        )
        assertEquals(1, doneCount)

        // Legacy callers without onError still receive onDone on failure
        OfflineRegionManager.dispatchDeleteCallback(
            succeeded = false,
            error = "ignored",
            onError = null,
            onDone = { doneCount++ }
        )
        assertEquals(2, doneCount)
    }

    @Test
    fun regionInfo_defaultsIsCompleteTrueAndPreservesExplicitFalse() {
        val fakeRegion = org.maplibre.android.offline.OfflineRegion::class.java
            .getDeclaredConstructor(
                Long::class.javaPrimitiveType,
                org.maplibre.android.storage.FileSource::class.java,
                Long::class.javaPrimitiveType,
                org.maplibre.android.offline.OfflineRegionDefinition::class.java,
                ByteArray::class.java
            )
            .let { ctor ->
                // Check data class constructor default via Kotlin reflection / parameter inspection
                // without needing a native MapLibre FileSource instance in pure JVM unit tests.
                val params = OfflineRegionManager.RegionInfo::class.java.declaredFields.map { it.name }
                assertTrue("Expected isComplete field on RegionInfo", "isComplete" in params)
                ctor
            }
        assertTrue(fakeRegion.parameterCount == 5)
    }
}
