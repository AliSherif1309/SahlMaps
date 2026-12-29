package com.sahl.maps.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Manages offline vector map region caching via MapLibre Native's OfflineManager
 * so Sahl Maps continues rendering streets & landmarks cleanly in weak-signal areas.
 */
object OfflineRegionManager {

    const val DEFAULT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val DEFAULT_MIN_ZOOM = 9.0
    // OpenFreeMap OpenMapTiles vector tiles max out at native z14 (GPU overzooms cleanly beyond z14)
    const val DEFAULT_MAX_ZOOM = 14.0
    const val MAX_TILES_PER_REGION = 2_500L
    const val OFFLINE_TILE_COUNT_LIMIT = 50_000L
    private const val DEFAULT_FALLBACK_DELTA = 0.12

    data class OfflineDownloadProgress(
        val regionName: String,
        val completedTiles: Long,
        val requiredTiles: Long,
        val isComplete: Boolean = false,
        val errorMessage: String? = null
    )

    private val _activeDownload = MutableStateFlow<OfflineDownloadProgress?>(null)
    val activeDownload: StateFlow<OfflineDownloadProgress?> = _activeDownload.asStateFlow()

    private val stateLock = Any()

    @Volatile
    private var activeHandle: DownloadHandle? = null

    internal fun hasActiveHandle(): Boolean = synchronized(stateLock) { activeHandle != null }

    internal fun isCurrentHandle(handle: DownloadHandle): Boolean =
        synchronized(stateLock) { activeHandle === handle }

    internal fun registerActiveHandle(
        regionName: String,
        deleteOnCancel: Boolean = true
    ): DownloadHandle {
        val previous: DownloadHandle?
        val handle = DownloadHandle(
            deleteOnCancel = deleteOnCancel,
            onCancelStateClear = { cancelledHandle ->
                clearActiveStateIfCurrent(cancelledHandle, clearFlow = true)
            }
        )
        synchronized(stateLock) {
            previous = activeHandle
            activeHandle = handle
            _activeDownload.value = OfflineDownloadProgress(
                regionName = regionName,
                completedTiles = 0L,
                requiredTiles = 0L
            )
        }
        // Cancel any superseded download outside stateLock to avoid re-entrant deadlocks.
        previous?.cancel()
        return handle
    }

    internal fun clearActiveStateIfCurrent(handle: DownloadHandle, clearFlow: Boolean = false) {
        synchronized(stateLock) {
            if (activeHandle === handle) {
                activeHandle = null
                if (clearFlow) {
                    _activeDownload.value = null
                }
            }
        }
    }

    internal fun emitProgressIfCurrent(
        handle: DownloadHandle,
        progress: OfflineDownloadProgress
    ): Boolean {
        synchronized(stateLock) {
            if (activeHandle !== handle || handle.isCancelled()) return false
            _activeDownload.value = progress
            if (progress.isComplete) {
                activeHandle = null
            }
            return true
        }
    }

    internal fun emitErrorIfCurrent(
        handle: DownloadHandle,
        regionName: String,
        errorMessage: String
    ): Boolean {
        synchronized(stateLock) {
            if (activeHandle !== handle || handle.isCancelled()) return false
            val current = _activeDownload.value
            activeHandle = null
            _activeDownload.value = OfflineDownloadProgress(
                regionName = regionName,
                completedTiles = current?.completedTiles ?: 0L,
                requiredTiles = current?.requiredTiles ?: 0L,
                isComplete = false,
                errorMessage = errorMessage
            )
            return true
        }
    }

    /**
     * Resolves the offline-compatible vector style URL used for caching and offline map display.
     * Defaults safely to OpenFreeMap Liberty regardless of the active online base engine.
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolveOfflineStyleUrl(prefs: MapsPrefs, isDark: Boolean): String = DEFAULT_STYLE_URL

    /**
     * Cancels any currently running offline region download and clears [activeDownload].
     */
    fun cancelActiveDownload(onDone: (() -> Unit)? = null) {
        val handle: DownloadHandle?
        synchronized(stateLock) {
            handle = activeHandle
            activeHandle = null
            _activeDownload.value = null
        }
        if (handle != null) {
            handle.cancel(onDone)
        } else {
            onDone?.invoke()
        }
    }

    data class RegionInfo(
        val id: Long,
        val name: String,
        val sizeBytes: Long,
        val bounds: LatLngBounds?,
        val region: OfflineRegion,
        val isComplete: Boolean = true
    )

    /**
     * Disambiguates [desiredName] against [existingNames] case-insensitively,
     * returning `"Name (2)"`, `"Name (3)"`, etc. when duplicates exist.
     */
    fun resolveUniqueRegionName(desiredName: String, existingNames: Collection<String>): String {
        val base = desiredName.trim()
        if (base.isEmpty()) return base
        val taken = existingNames.mapTo(HashSet(existingNames.size)) {
            it.trim().lowercase(java.util.Locale.ROOT)
        }
        if (base.lowercase(java.util.Locale.ROOT) !in taken) return base
        var suffix = 2
        while (true) {
            val candidate = "$base ($suffix)"
            if (candidate.lowercase(java.util.Locale.ROOT) !in taken) return candidate
            suffix++
        }
    }

    /**
     * Handle for an active offline region download allowing safe cancellation at any stage
     * (including before MapLibre finishes creating the region entry).
     */
    class DownloadHandle internal constructor(
        private val deleteOnCancel: Boolean = true,
        private val onCancelStateClear: ((DownloadHandle) -> Unit)? = null
    ) {
        constructor(deleteOnCancel: Boolean = true) : this(deleteOnCancel, null)

        private val cancelled = AtomicBoolean(false)
        private val lock = Any()
        private var attachedRegion: OfflineRegion? = null

        fun isCancelled(): Boolean = cancelled.get()

        internal fun attach(region: OfflineRegion): Boolean {
            synchronized(lock) {
                if (cancelled.get()) {
                    stopAndDelete(region, null)
                    return false
                }
                attachedRegion = region
                return true
            }
        }

        fun cancel(onDone: (() -> Unit)? = null) {
            val regionToDelete: OfflineRegion?
            synchronized(lock) {
                if (!cancelled.compareAndSet(false, true)) {
                    onDone?.invoke()
                    return
                }
                regionToDelete = attachedRegion
                attachedRegion = null
            }
            onCancelStateClear?.invoke(this)
            if (regionToDelete != null) {
                stopAndDelete(regionToDelete, onDone)
            } else {
                onDone?.invoke()
            }
        }

        private fun stopAndDelete(region: OfflineRegion, onDone: (() -> Unit)?) {
            runCatching {
                region.setObserver(null)
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                if (!deleteOnCancel) {
                    onDone?.invoke()
                    return
                }
                region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() {
                        onDone?.invoke()
                    }

                    override fun onError(error: String) {
                        onDone?.invoke()
                    }
                })
            }.onFailure {
                onDone?.invoke()
            }
        }
    }

    fun lonToTileX(lon: Double, zoom: Int): Int {
        val n = 1 shl zoom.coerceIn(0, 22)
        val x = floor((lon + 180.0) / 360.0 * n).toInt()
        return x.coerceIn(0, n - 1)
    }

    fun latToTileY(lat: Double, zoom: Int): Int {
        val clampedLat = lat.coerceIn(-85.05112878, 85.05112878)
        val latRad = Math.toRadians(clampedLat)
        val n = 1 shl zoom.coerceIn(0, 22)
        val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt()
        return y.coerceIn(0, n - 1)
    }

    /**
     * Estimates the total Web Mercator tile count across [minZoom]..[maxZoom] for the given bounding box.
     */
    fun estimateTileCount(
        north: Double,
        south: Double,
        east: Double,
        west: Double,
        minZoom: Int = DEFAULT_MIN_ZOOM.toInt(),
        maxZoom: Int = DEFAULT_MAX_ZOOM.toInt()
    ): Long {
        val nLat = max(north, south).coerceIn(-85.05112878, 85.05112878)
        val sLat = min(north, south).coerceIn(-85.05112878, 85.05112878)
        val eLon = max(east, west).coerceIn(-180.0, 180.0)
        val wLon = min(east, west).coerceIn(-180.0, 180.0)
        val zMin = min(minZoom, maxZoom).coerceAtLeast(0)
        val zMax = max(minZoom, maxZoom).coerceAtMost(20)

        var total = 0L
        for (z in zMin..zMax) {
            val xMin = lonToTileX(wLon, z)
            val xMax = lonToTileX(eLon, z)
            val yMin = latToTileY(nLat, z)
            val yMax = latToTileY(sLat, z)
            val cols = (abs(xMax - xMin) + 1).toLong()
            val rows = (abs(yMax - yMin) + 1).toLong()
            total += cols * rows
        }
        return total
    }

    fun estimateTileCount(
        bounds: LatLngBounds,
        minZoom: Int = DEFAULT_MIN_ZOOM.toInt(),
        maxZoom: Int = DEFAULT_MAX_ZOOM.toInt()
    ): Long = estimateTileCount(
        north = bounds.latitudeNorth,
        south = bounds.latitudeSouth,
        east = bounds.longitudeEast,
        west = bounds.longitudeWest,
        minZoom = minZoom,
        maxZoom = maxZoom
    )

    fun isWithinTileLimit(
        north: Double,
        south: Double,
        east: Double,
        west: Double,
        minZoom: Int = DEFAULT_MIN_ZOOM.toInt(),
        maxZoom: Int = DEFAULT_MAX_ZOOM.toInt()
    ): Boolean = estimateTileCount(north, south, east, west, minZoom, maxZoom) <= MAX_TILES_PER_REGION

    fun bytesToMb(bytes: Long): Double = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)

    fun totalSizeBytes(sizes: Iterable<Long>): Long = sizes.sumOf { it.coerceAtLeast(0L) }

    fun boundsAround(center: GeoPoint, radiusKm: Double = 15.0): LatLngBounds {
        val latDelta = radiusKm / 111.0
        val cosLat = kotlin.math.cos(Math.toRadians(center.lat)).coerceAtLeast(0.1)
        val lonDelta = radiusKm / (111.0 * cosLat)
        return LatLngBounds.Builder()
            .include(LatLng(center.lat + latDelta, center.lon + lonDelta))
            .include(LatLng(center.lat - latDelta, center.lon - lonDelta))
            .build()
    }

    fun listRegions(context: Context, onResult: (List<RegionInfo>) -> Unit) {
        OfflineManager.getInstance(context).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val regs = offlineRegions?.toList().orEmpty()
                if (regs.isEmpty()) {
                    onResult(emptyList())
                    return
                }
                val results = arrayOfNulls<RegionInfo>(regs.size)
                val remaining = AtomicInteger(regs.size)

                regs.forEachIndexed { idx, reg ->
                    val meta = runCatching { JSONObject(String(reg.metadata, Charsets.UTF_8)) }.getOrNull()
                    val name = meta?.optString("name", "")?.takeIf { it.isNotBlank() } ?: "Region #${reg.id}"
                    val metaBounds = parseBoundsFromMeta(meta)
                        ?: (reg.definition as? OfflineTilePyramidRegionDefinition)?.bounds

                    reg.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                        override fun onStatus(status: OfflineRegionStatus?) {
                            val bytes = status?.completedResourceSize ?: 0L
                            val isComplete = status?.isComplete ?: false
                            results[idx] = RegionInfo(reg.id, name, bytes, metaBounds, reg, isComplete = isComplete)
                            if (remaining.decrementAndGet() == 0) {
                                onResult(results.filterNotNull().sortedBy { it.id })
                            }
                        }

                        override fun onError(error: String?) {
                            results[idx] = RegionInfo(reg.id, name, 0L, metaBounds, reg, isComplete = false)
                            if (remaining.decrementAndGet() == 0) {
                                onResult(results.filterNotNull().sortedBy { it.id })
                            }
                        }
                    })
                }
            }

            override fun onError(error: String) {
                onResult(emptyList())
            }
        })
    }

    private fun parseBoundsFromMeta(meta: JSONObject?): LatLngBounds? {
        if (meta == null) return null
        if (!meta.has("north") || !meta.has("south") || !meta.has("east") || !meta.has("west")) return null
        return runCatching {
            val north = meta.getDouble("north")
            val south = meta.getDouble("south")
            val east = meta.getDouble("east")
            val west = meta.getDouble("west")
            LatLngBounds.Builder()
                .include(LatLng(north, east))
                .include(LatLng(south, west))
                .build()
        }.getOrNull()
    }

    /**
     * Downloads offline vector tiles for the given [bounds] (default zoom 9..15).
     */
    fun downloadBounds(
        context: Context,
        name: String,
        bounds: LatLngBounds,
        styleUrlOrJson: String = DEFAULT_STYLE_URL,
        minZoom: Double = DEFAULT_MIN_ZOOM,
        maxZoom: Double = DEFAULT_MAX_ZOOM,
        onProgress: (percent: Int, downloadedBytes: Long) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ): DownloadHandle {
        val handle = registerActiveHandle(regionName = name, deleteOnCancel = true)
        runCatching {
            OfflineManager.getInstance(context).setOfflineMapboxTileCountLimit(OFFLINE_TILE_COUNT_LIMIT)
        }
        val density = context.resources.displayMetrics.density
        val definition = OfflineTilePyramidRegionDefinition(
            styleUrlOrJson,
            bounds,
            minZoom,
            maxZoom,
            density
        )
        val metadata = JSONObject()
            .put("name", name)
            .put("north", bounds.latitudeNorth)
            .put("south", bounds.latitudeSouth)
            .put("east", bounds.longitudeEast)
            .put("west", bounds.longitudeWest)
            .toString()
            .toByteArray(Charsets.UTF_8)

        OfflineManager.getInstance(context).createOfflineRegion(
            definition,
            metadata,
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    if (!handle.attach(offlineRegion)) {
                        clearActiveStateIfCurrent(handle, clearFlow = true)
                        onComplete(false, "")
                        return
                    }
                    observeDownload(offlineRegion, handle, name, onProgress, onComplete)
                }

                override fun onError(error: String) {
                    if (handle.isCancelled()) {
                        clearActiveStateIfCurrent(handle, clearFlow = true)
                        return
                    }
                    emitErrorIfCurrent(handle, name, error)
                    onComplete(false, error)
                }
            }
        )
        return handle
    }

    /**
     * Convenience fallback: downloads a ~26 km x 26 km offline vector tile box centered on [center] (zoom 9..15).
     */
    fun downloadAround(
        context: Context,
        name: String,
        center: GeoPoint,
        styleUrlOrJson: String = DEFAULT_STYLE_URL,
        onProgress: (percent: Int, downloadedBytes: Long) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ): DownloadHandle {
        val bounds = LatLngBounds.Builder()
            .include(LatLng(center.lat + DEFAULT_FALLBACK_DELTA, center.lon + DEFAULT_FALLBACK_DELTA))
            .include(LatLng(center.lat - DEFAULT_FALLBACK_DELTA, center.lon - DEFAULT_FALLBACK_DELTA))
            .build()
        return downloadBounds(
            context = context,
            name = name,
            bounds = bounds,
            styleUrlOrJson = styleUrlOrJson,
            minZoom = DEFAULT_MIN_ZOOM,
            maxZoom = DEFAULT_MAX_ZOOM,
            onProgress = onProgress,
            onComplete = onComplete
        )
    }

    fun updateRegion(
        region: OfflineRegion,
        name: String,
        onProgress: (percent: Int, downloadedBytes: Long) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ): DownloadHandle {
        val handle = registerActiveHandle(regionName = name, deleteOnCancel = false)
        if (!handle.attach(region)) {
            clearActiveStateIfCurrent(handle, clearFlow = true)
            onComplete(false, "")
            return handle
        }
        region.invalidate(object : OfflineRegion.OfflineRegionInvalidateCallback {
            override fun onInvalidate() {
                if (handle.isCancelled()) return
                observeDownload(region, handle, name, onProgress, onComplete)
            }

            override fun onError(error: String) {
                if (handle.isCancelled()) {
                    clearActiveStateIfCurrent(handle, clearFlow = true)
                    return
                }
                emitErrorIfCurrent(handle, name, error)
                onComplete(false, error)
            }
        })
        return handle
    }

    private fun observeDownload(
        offlineRegion: OfflineRegion,
        handle: DownloadHandle,
        name: String,
        onProgress: (percent: Int, downloadedBytes: Long) -> Unit,
        onComplete: (Boolean, String) -> Unit
    ) {
        offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
        offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                if (handle.isCancelled()) return
                val completed = status.completedResourceCount
                val required = status.requiredResourceCount
                val pct = if (required > 0) {
                    ((100.0 * completed) / required)
                        .toInt().coerceIn(0, 100)
                } else 0
                emitProgressIfCurrent(
                    handle,
                    OfflineDownloadProgress(
                        regionName = name,
                        completedTiles = completed,
                        requiredTiles = required,
                        isComplete = status.isComplete
                    )
                )
                onProgress(pct, status.completedResourceSize)
                if (status.isComplete) {
                    clearActiveStateIfCurrent(handle, clearFlow = false)
                    offlineRegion.setObserver(null)
                    offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    onComplete(true, name)
                }
            }

            override fun onError(error: OfflineRegionError) {
                if (handle.isCancelled()) return
                emitErrorIfCurrent(handle, name, error.message)
                offlineRegion.setObserver(null)
                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                onComplete(false, error.message)
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                if (handle.isCancelled()) return
                val msg = "Tile limit exceeded ($limit)"
                emitErrorIfCurrent(handle, name, msg)
                offlineRegion.setObserver(null)
                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                onComplete(false, msg)
            }
        })
    }

    internal fun dispatchDeleteCallback(
        succeeded: Boolean,
        error: String = "",
        onError: ((String) -> Unit)? = null,
        onDone: () -> Unit
    ) {
        if (succeeded) {
            onDone()
        } else if (onError != null) {
            onError(error)
        } else {
            onDone()
        }
    }

    fun deleteRegion(
        region: OfflineRegion,
        onError: ((String) -> Unit)? = null,
        onDone: () -> Unit
    ) {
        region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() = dispatchDeleteCallback(succeeded = true, onError = onError, onDone = onDone)
            override fun onError(error: String) =
                dispatchDeleteCallback(succeeded = false, error = error, onError = onError, onDone = onDone)
        })
    }

    /** Preset bounding box covering all of Qatar (z8–z14 stays comfortably within tile caps). */
    val FULL_QATAR_BOUNDS: LatLngBounds by lazy {
        LatLngBounds.Builder()
            .include(LatLng(24.45, 50.72))
            .include(LatLng(26.20, 51.68))
            .build()
    }

    /**
     * Computes a padded bounding box enclosing an active route corridor for offline caching.
     */
    fun buildRouteCorridorBounds(points: List<GeoPoint>, padDeg: Double = 0.04): LatLngBounds? {
        if (points.isEmpty()) return null
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (!p.lat.isFinite() || !p.lon.isFinite()) continue
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        if (!minLat.isFinite() || !maxLat.isFinite()) return null
        val safePad = padDeg.coerceIn(0.005, 0.5)
        return LatLngBounds.Builder()
            .include(LatLng((minLat - safePad).coerceAtLeast(-85.0), (minLon - safePad).coerceAtLeast(-180.0)))
            .include(LatLng((maxLat + safePad).coerceAtMost(85.0), (maxLon + safePad).coerceAtMost(180.0)))
            .build()
    }
}
