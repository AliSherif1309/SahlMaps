package com.sahl.maps.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

enum class CameraType {
    SPEED,
    SEATBELT_PHONE,
    RED_LIGHT,
    AVERAGE_SPEED,
    SURVEILLANCE
}

data class CameraPin(
    val id: String,
    val type: CameraType,
    val lat: Double,
    val lon: Double,
    val bearingDeg: Float? = null,
    val isCustom: Boolean = false,
    val label: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
    val speedLimitKmh: Int? = null,
    val monitorsBeltPhone: Boolean = (type == CameraType.SEATBELT_PHONE)
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)
}

data class CameraImportReport(
    val format: String,
    val parsedCount: Int,
    val addedCount: Int,
    val duplicateCount: Int
)

data class CameraStats(
    val totalActive: Int,
    val builtInCount: Int,
    val bundledCount: Int,
    val osmLiveCount: Int,
    val importedCount: Int,
    val personalCount: Int
)

/**
 * Local offline camera database storing:
 * 1. Bundled multi-source regional offline DB (MapAtlas CC BY 4.0 + SpeedCams.world ODbL 1.0)
 * 2. Live regional OSM fixed & relation enforcement cameras downloaded via Overpass API
 * 3. User-pinned personal cameras & user-imported files (CSV / GPX / KML / GeoJSON / iGO .txt)
 *    with 30m spatial deduplication that preserves speed limits, bearings, and custom pins.
 */
class CameraStore(private val context: Context) {

    private val osmFile: File get() = File(context.filesDir, "cameras_osm_cache.json")
    private val customFile: File get() = File(context.filesDir, "cameras_custom_pins.json")
    private val prefs get() = context.getSharedPreferences("sahl_cameras_meta", Context.MODE_PRIVATE)

    private val fileLock = Any()

    private val _camerasRevision = MutableStateFlow(0L)
    val camerasRevision: StateFlow<Long> = _camerasRevision.asStateFlow()

    @Volatile var onLocalMutation: (() -> Unit)? = null
    @Volatile private var suppressMutationCallback = false

    @Volatile
    private var autoSyncInFlight = false

    @Volatile
    private var cachedBundled: List<CameraPin>? = null

    private fun getBundled(): List<CameraPin> {
        cachedBundled?.let { return it }
        return synchronized(fileLock) {
            cachedBundled ?: loadBundledAsset().also { cachedBundled = it }
        }
    }

    @Volatile
    private var cachedOsm: List<CameraPin>? = null

    private fun getOsm(): List<CameraPin> {
        cachedOsm?.let { return it }
        return synchronized(fileLock) {
            cachedOsm ?: loadList(osmFile, isCustomDefault = false).also { cachedOsm = it }
        }
    }

    @Volatile
    private var cachedCustom: List<CameraPin>? = null

    private fun getCustom(): List<CameraPin> {
        cachedCustom?.let { return it }
        return synchronized(fileLock) {
            cachedCustom ?: loadList(customFile, isCustomDefault = true).also { cachedCustom = it }
        }
    }

    @Volatile
    private var cachedBuiltInMerged: List<CameraPin>? = null

    @Volatile
    private var cachedAllMerged: List<CameraPin>? = null

    fun lastOsmRefreshMs(): Long = prefs.getLong(KEY_LAST_OSM_REFRESH_MS, 0L)

    fun lastOsmSyncPoint(): GeoPoint? {
        val latStr = prefs.getString(KEY_LAST_OSM_LAT, null) ?: return null
        val lonStr = prefs.getString(KEY_LAST_OSM_LON, null) ?: return null
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        return GeoPoint(lat, lon)
    }

    fun getBundledCameras(): List<CameraPin> = getBundled()

    fun getOsmCameras(): List<CameraPin> = getOsm()

    fun getCustomCameras(): List<CameraPin> = getCustom()

    fun getAllCamerasIfWarm(): List<CameraPin>? = cachedAllMerged

    suspend fun getAllCamerasAsync(): List<CameraPin> = withContext(Dispatchers.IO) {
        getAllCameras()
    }

    fun warmUpAsync(scope: CoroutineScope) {
        if (cachedAllMerged != null) return
        scope.launch(Dispatchers.IO) {
            val wasCold = cachedAllMerged == null
            getAllCameras()
            if (wasCold) {
                _camerasRevision.value = _camerasRevision.value + 1L
            }
        }
    }

    fun getBuiltInCameras(): List<CameraPin> {
        cachedBuiltInMerged?.let { return it }
        val bundled = getBundled()
        val osm = getOsm()
        val merged = when {
            bundled.isEmpty() -> osm
            osm.isEmpty() -> bundled
            else -> deduplicateCameras(bundled + osm, DEDUPE_DISTANCE_M)
        }
        cachedBuiltInMerged = merged
        return merged
    }

    fun getAllCameras(): List<CameraPin> {
        cachedAllMerged?.let { return it }
        val custom = getCustom()
        val builtIn = getBuiltInCameras()
        val merged = when {
            custom.isEmpty() -> builtIn
            builtIn.isEmpty() -> custom
            else -> deduplicateCameras(custom + builtIn, DEDUPE_DISTANCE_M)
        }
        cachedAllMerged = merged
        return merged
    }

    fun getStats(): CameraStats {
        val custom = getCustom()
        val personal = custom.count { it.id.startsWith("cam_") }
        val imported = (custom.size - personal).coerceAtLeast(0)
        val builtIn = getBuiltInCameras().size
        val total = getAllCameras().size
        return CameraStats(
            totalActive = total,
            builtInCount = builtIn,
            bundledCount = getBundled().size,
            osmLiveCount = getOsm().size,
            importedCount = imported,
            personalCount = personal
        )
    }

    /**
     * Reloads bundled, OSM cache, and user-imported/personal camera files from disk and rebuilds
     * the merged spatial cache without altering or overwriting any saved user pins.
     */
    fun reload(): CameraStats {
        synchronized(fileLock) {
            cachedBundled = loadBundledAsset()
            cachedOsm = loadList(osmFile, isCustomDefault = false)
            cachedCustom = loadList(customFile, isCustomDefault = true)
            invalidateMergedCaches()
        }
        return getStats()
    }

    private fun invalidateMergedCaches() {
        cachedBuiltInMerged = null
        cachedAllMerged = null
        _camerasRevision.value = _camerasRevision.value + 1L
    }

    fun saveCustomCamera(
        type: CameraType,
        point: GeoPoint,
        bearingDeg: Float? = null,
        label: String = "",
        speedLimitKmh: Int? = null,
        monitorsBeltPhone: Boolean = (type == CameraType.SEATBELT_PHONE)
    ): CameraPin {
        val cleanBearing = bearingDeg?.takeIf { it.isFinite() }?.let { ((it % 360f) + 360f) % 360f }
        val now = System.currentTimeMillis()
        val cleanLabel = label.trim()
        val resolvedSpeed = com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(speedLimitKmh, point.lat, point.lon)
            ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(
                CloudSyncEngine.extractSpeedLimitKmh(cleanLabel),
                point.lat,
                point.lon
            )
        val pin = CameraPin(
            id = "cam_${UUID.randomUUID().toString().take(8)}",
            type = type,
            lat = point.lat,
            lon = point.lon,
            bearingDeg = cleanBearing,
            isCustom = true,
            label = cleanLabel,
            createdAtMs = now,
            updatedAtMs = now,
            speedLimitKmh = resolvedSpeed,
            monitorsBeltPhone = monitorsBeltPhone || type == CameraType.SEATBELT_PHONE
        )
        synchronized(fileLock) {
            val updated = listOf(pin) + getCustom()
            cachedCustom = updated
            clearCameraTombstoneLocked(CloudSyncEngine.cameraDocId(pin))
            invalidateMergedCaches()
            persistListLocked(customFile, updated)
        }
        notifyLocalMutation()
        return pin
    }

    fun deleteCustomCamera(id: String): Boolean {
        val removedPin: CameraPin?
        synchronized(fileLock) {
            val before = getCustom()
            removedPin = before.firstOrNull { it.id == id }
            val after = before.filterNot { it.id == id }
            if (after.size == before.size) return false
            cachedCustom = after
            val docId = removedPin?.let { CloudSyncEngine.cameraDocId(it) } ?: id
            recordCameraTombstoneLocked(docId, System.currentTimeMillis())
            invalidateMergedCaches()
            persistListLocked(customFile, after)
        }
        notifyLocalMutation()
        return true
    }

    fun getCameraTombstones(): Map<String, Long> = synchronized(fileLock) {
        readCameraTombstonesLocked()
    }

    /**
     * Atomically applies merged cloud custom cameras & tombstones without triggering [onLocalMutation].
     */
    fun applySyncedCustomCameras(cameras: List<CameraPin>, tombstones: Map<String, Long>) {
        suppressMutationCallback = true
        try {
            synchronized(fileLock) {
                cachedCustom = cameras
                writeCameraTombstonesLocked(tombstones)
                invalidateMergedCaches()
                persistListLocked(customFile, cameras)
            }
        } finally {
            suppressMutationCallback = false
        }
    }

    private fun notifyLocalMutation() {
        if (!suppressMutationCallback) {
            onLocalMutation?.invoke()
        }
    }

    private fun readCameraTombstonesLocked(): Map<String, Long> {
        val raw = prefs.getString(KEY_CAMERA_TOMBSTONES, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (k.isNotBlank() && v > 0L) out[k] = v
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun writeCameraTombstonesLocked(map: Map<String, Long>) {
        val obj = JSONObject()
        map.entries
            .filter { it.key.isNotBlank() && it.value > 0L }
            .sortedByDescending { it.value }
            .take(MAX_CAMERA_TOMBSTONES)
            .forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(KEY_CAMERA_TOMBSTONES, obj.toString()).apply()
    }

    private fun recordCameraTombstoneLocked(docId: String, deletedAtMs: Long) {
        if (docId.isBlank()) return
        val map = readCameraTombstonesLocked().toMutableMap()
        map[docId] = deletedAtMs.coerceAtLeast(1L)
        writeCameraTombstonesLocked(map)
    }

    private fun clearCameraTombstoneLocked(docId: String) {
        if (docId.isBlank()) return
        val map = readCameraTombstonesLocked().toMutableMap()
        if (map.remove(docId) != null) {
            writeCameraTombstonesLocked(map)
        }
    }

    fun exportCustomJson(): String = exportCustomCamerasJson(getCustom())

    fun importCustomJson(json: String): Result<Int> = runCatching {
        val incoming = importCustomCamerasJson(json)
        if (incoming.isEmpty()) {
            throw IllegalArgumentException("No valid cameras found in JSON file.")
        }
        synchronized(fileLock) {
            val existing = getCustom()
            val beforeSize = existing.size
            val merged = deduplicateCameras(existing + incoming, DEDUPE_DISTANCE_M)
            cachedCustom = merged
            invalidateMergedCaches()
            persistListLocked(customFile, merged)
            val added = (merged.size - beforeSize).coerceAtLeast(0)
            if (added > 0) notifyLocalMutation()
            added
        }
    }

    /**
     * Imports cameras from native Sahl JSON, MapAtlas GeoJSON `FeatureCollection`, GPX, KML,
     * iGO `.txt` SpeedCam, or headered/headerless CSV. Never overwrites existing personal/imported
     * pins and deduplicates within 30m, returning the number of newly added cameras.
     */
    fun importCustomFile(content: String, fileNameHint: String? = null): Result<Int> =
        importCustomFileDetailed(content, fileNameHint).map { it.addedCount }

    /**
     * Hardened multi-format custom file importer returning detailed diagnostics (detected format,
     * parsed count, newly added count, and skipped duplicate count). Fails explicitly instead of
     * silently returning 0 when a file is empty, malformed, or contains zero valid cameras.
     */
    fun importCustomFileDetailed(
        content: String,
        fileNameHint: String? = null
    ): Result<CameraImportReport> = runCatching {
        val (format, incoming) = parseAnyCameraFile(content, fileNameHint)
        if (incoming.isEmpty()) {
            throw IllegalArgumentException(
                "No valid cameras found in file (supported: CSV, GPX, KML, GeoJSON, JSON, iGO .txt)."
            )
        }
        synchronized(fileLock) {
            val existing = getCustom()
            val beforeSize = existing.size
            val merged = deduplicateCameras(existing + incoming, DEDUPE_DISTANCE_M)
            cachedCustom = merged
            invalidateMergedCaches()
            persistListLocked(customFile, merged)
            val added = (merged.size - beforeSize).coerceAtLeast(0)
            val dupes = (incoming.size - added).coerceAtLeast(0)
            if (added > 0) notifyLocalMutation()
            CameraImportReport(
                format = format,
                parsedCount = incoming.size,
                addedCount = added,
                duplicateCount = dupes
            )
        }
    }

    /**
     * Silently refreshes regional OSM enforcement cameras when > 7 days have elapsed OR
     * the user's live location is > 40 km from the last synced center.
     */
    suspend fun autoSyncIfNeeded(
        currentPoint: GeoPoint,
        nowMs: Long = System.currentTimeMillis(),
        radiusMeters: Int = 60_000
    ): Result<Int>? {
        if (autoSyncInFlight) return null
        if (!shouldAutoSync(lastOsmRefreshMs(), lastOsmSyncPoint(), nowMs, currentPoint)) return null
        autoSyncInFlight = true
        return try {
            refreshRegionalOsmCameras(currentPoint, radiusMeters)
        } finally {
            autoSyncInFlight = false
        }
    }

    suspend fun refreshRegionalOsmCameras(
        center: GeoPoint,
        radiusMeters: Int = 60_000
    ): Result<Int> = withContext(Dispatchers.IO) {
        val query = buildOverpassQuery(center.lat, center.lon, radiusMeters)
        val encoded = URLEncoder.encode(query, "UTF-8")
        val errors = mutableListOf<String>()
        for (mirror in OVERPASS_MIRRORS) {
            val result = runCatching {
                val body = httpGet("$mirror?data=$encoded")
                parseOverpassCameras(body)
            }
            if (result.isSuccess) {
                val parsed = result.getOrThrow()
                synchronized(fileLock) {
                    cachedOsm = parsed
                    invalidateMergedCaches()
                    persistListLocked(osmFile, parsed)
                }
                prefs.edit()
                    .putLong(KEY_LAST_OSM_REFRESH_MS, System.currentTimeMillis())
                    .putString(KEY_LAST_OSM_LAT, center.lat.toString())
                    .putString(KEY_LAST_OSM_LON, center.lon.toString())
                    .apply()
                return@withContext Result.success(parsed.size)
            } else {
                val host = runCatching { URL(mirror).host }.getOrDefault(mirror)
                val msg = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: "unknown error"
                errors.add("$host: $msg")
            }
        }
        Result.failure(IllegalStateException(errors.joinToString(" | ")))
    }

    private fun loadBundledAsset(): List<CameraPin> = runCatching {
        context.assets.open(BUNDLED_CAMERAS_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
            parseBundledCamerasJson(reader.readText())
        }
    }.getOrDefault(emptyList())

    private fun loadList(file: File, isCustomDefault: Boolean): List<CameraPin> {
        if (!file.exists()) return emptyList()
        return runCatching {
            parseCamerasArray(file.readText(), isCustomDefault)
        }.getOrDefault(emptyList())
    }

    private fun persistListLocked(file: File, list: List<CameraPin>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val serialized = exportCustomCamerasJson(list)
            tmp.writeText(serialized, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(serialized, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = OVERPASS_CONNECT_TIMEOUT_MS
            readTimeout = OVERPASS_READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", OVERPASS_USER_AGENT)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val BUNDLED_CAMERAS_ASSET = "bundled_speed_cameras.json"

        private const val KEY_LAST_OSM_REFRESH_MS = "last_osm_refresh_ms"
        private const val KEY_LAST_OSM_LAT = "last_osm_sync_lat"
        private const val KEY_LAST_OSM_LON = "last_osm_sync_lon"
        private const val KEY_CAMERA_TOMBSTONES = "camera_tombstones"
        private const val MAX_CAMERA_TOMBSTONES = 200

        const val AUTO_SYNC_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
        const val AUTO_SYNC_DISTANCE_M = 40_000.0 // 40 km
        const val DEDUPE_DISTANCE_M = 30.0
        private const val GRID_CELL_DEG = 0.0005 // ~55m cells for O(N) spatial deduplication

        const val OVERPASS_CONNECT_TIMEOUT_MS = 15_000
        const val OVERPASS_READ_TIMEOUT_MS = 30_000
        const val OVERPASS_USER_AGENT = "SahlMaps/1.95 (Android)"

        val OVERPASS_MIRRORS: List<String> = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )

        private val SPEED_NUM_REGEX = Regex("\\b(\\d{2,3})\\b")

        /**
         * Parses compact bundled regional asset (`bundled_speed_cameras.json`):
         * `{"version":1,"cameras":[["id","S|R|A|B|V",lat,lon,"speed",bearing,"src"],...]}`
         */
        fun parseBundledCamerasJson(json: String): List<CameraPin> {
            val trimmed = stripBom(json).trim()
            if (trimmed.isEmpty()) return emptyList()
            val root = JSONObject(trimmed)
            val arr = root.optJSONArray("cameras") ?: return emptyList()
            val out = ArrayList<CameraPin>(arr.length())
            for (i in 0 until arr.length()) {
                val row = arr.optJSONArray(i) ?: continue
                if (row.length() < 4) continue
                val id = row.optString(0).ifBlank { "bundled_$i" }
                val typeCode = row.optString(1, "S").uppercase(Locale.ROOT)
                val type = when (typeCode) {
                    "R" -> CameraType.RED_LIGHT
                    "A" -> CameraType.AVERAGE_SPEED
                    "B" -> CameraType.SEATBELT_PHONE
                    "V" -> CameraType.SURVEILLANCE
                    else -> CameraType.SPEED
                }
                val lat = row.optDouble(2, Double.NaN)
                val lon = row.optDouble(3, Double.NaN)
                if (!isValidLatLon(lat, lon)) continue
                val rawSpeed = if (row.length() > 4 && !row.isNull(4)) row.optString(4, "").trim() else ""
                val bearing = if (row.length() > 5 && !row.isNull(5)) {
                    row.optDouble(5, Double.NaN).toFloat().takeIf { it.isFinite() }?.let { normalizeBearing(it) }
                } else null
                val sanitizedLabel = if (type == CameraType.SPEED || type == CameraType.AVERAGE_SPEED) {
                    sanitizeCameraSpeedLabel(rawSpeed, lat, lon)
                } else {
                    ""
                }
                val parsedSpeed = if (type == CameraType.SPEED || type == CameraType.AVERAGE_SPEED) {
                    com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(sanitizedLabel, lat, lon)
                } else null
                out.add(
                    CameraPin(
                        id = id,
                        type = type,
                        lat = lat,
                        lon = lon,
                        bearingDeg = bearing,
                        isCustom = false,
                        label = sanitizedLabel,
                        createdAtMs = 0L,
                        speedLimitKmh = parsedSpeed
                    )
                )
            }
            return out
        }

        /**
         * Travel-aware auto-sync policy: triggers if never synced, older than 7 days,
         * or if [currentPoint] is more than 40 km away from [lastSyncPoint].
         */
        fun shouldAutoSync(
            lastSyncMs: Long,
            lastSyncPoint: GeoPoint?,
            nowMs: Long,
            currentPoint: GeoPoint
        ): Boolean {
            if (lastSyncMs <= 0L || lastSyncPoint == null) return true
            if (nowMs - lastSyncMs >= AUTO_SYNC_INTERVAL_MS) return true
            return com.sahl.maps.nav.GeoMath.distanceMeters(lastSyncPoint, currentPoint) > AUTO_SYNC_DISTANCE_M
        }

        fun buildOverpassBbox(lat: Double, lon: Double, radiusMeters: Int = 60_000): String {
            val safeRadius = radiusMeters.coerceIn(5_000, 120_000)
            val dLat = safeRadius / 111_320.0
            val cosLat = kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.1)
            val dLon = safeRadius / (111_320.0 * cosLat)
            val south = (lat - dLat).coerceIn(-90.0, 90.0)
            val north = (lat + dLat).coerceIn(-90.0, 90.0)
            val west = (lon - dLon).coerceIn(-180.0, 180.0)
            val east = (lon + dLon).coerceIn(-180.0, 180.0)
            return String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", south, west, north, east)
        }

        fun buildOverpassQuery(lat: Double, lon: Double, radiusMeters: Int = 60_000): String {
            val bbox = buildOverpassBbox(lat, lon, radiusMeters)
            return "[out:json][timeout:30];(" +
                "node[\"highway\"=\"speed_camera\"]($bbox);" +
                "node[\"enforcement\"~\"maxspeed|traffic_signals|average_speed|mobile_phone|seatbelt|mindistance\"]($bbox);" +
                "node[\"man_made\"=\"surveillance\"][\"surveillance:type\"=\"camera\"][\"surveillance:zone\"=\"traffic\"]($bbox);" +
                "relation[\"type\"=\"enforcement\"]($bbox);" +
                ");out body;>;out skel qt;"
        }

        private fun isValidLatLon(lat: Double, lon: Double): Boolean =
            lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

        private fun normalizeBearing(deg: Float): Float = ((deg % 360f) + 360f) % 360f

        private fun stripBom(raw: String): String =
            if (raw.startsWith('\uFEFF')) raw.substring(1) else raw

        private fun hasSpeedLimit(label: String): Boolean {
            if (label.isBlank()) return false
            if (label.contains('-') || label.contains('–')) return false
            val num = SPEED_NUM_REGEX.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return false
            return num in 20..160
        }

        private fun isSpeedEnforcementType(type: CameraType): Boolean =
            type == CameraType.SPEED || type == CameraType.AVERAGE_SPEED

        /**
         * Returns the camera's verified, location-sanitized speed limit (km/h) ONLY for
         * speed / average-speed enforcement cameras (never red-light, seatbelt, or surveillance).
         * Rejects bogus out-of-bounds values (e.g. `140` or `20-140` inside Qatar where legal max is `120`).
         */
        fun verifiedSpeedLimitKmh(cam: CameraPin?): Int? {
            if (cam == null || !isSpeedEnforcementType(cam.type)) return null
            val direct = com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(
                cam.speedLimitKmh,
                cam.lat,
                cam.lon
            )
            if (direct != null) return direct
            return com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(cam.label, cam.lat, cam.lon)
        }

        /**
         * Drops invalid/variable/out-of-bounds speed labels (e.g. `140` or `20-140` in Qatar).
         */
        internal fun sanitizeCameraSpeedLabel(rawSpeed: String, lat: Double, lon: Double, unitHint: String = ""): String {
            val formatted = formatMaxSpeedLabel(rawSpeed, unitHint)
            if (formatted.isEmpty()) return ""
            if (formatted.contains('-') || formatted.contains('–')) return ""
            val num = com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(formatted)
            if (num != null && !com.sahl.maps.nav.SpeedHudPolicy.isValidSpeedLimitForLocation(num, lat, lon)) {
                return ""
            }
            return formatted
        }

        private fun classifyCameraTypeText(raw: String): CameraType {
            val s = raw.lowercase(Locale.ROOT)
            return when {
                s.contains("corridor") || s.contains("average") || s.contains("avg") || s.contains("section") -> CameraType.AVERAGE_SPEED
                s.contains("signal") || s.contains("red_light") || s.contains("red light") || s.contains("redlight") || s.contains("traffic_light") || s.contains("traffic light") -> CameraType.RED_LIGHT
                s.contains("seat") || s.contains("phone") || s.contains("mobile") -> CameraType.SEATBELT_PHONE
                s.contains("surv") || s.contains("cctv") -> CameraType.SURVEILLANCE
                else -> CameraType.SPEED
            }
        }

        private fun classifyEnforcementType(
            highwayTag: String,
            enforcement: String,
            manMade: String
        ): CameraType = when {
            enforcement.contains("average_speed") || enforcement.contains("avg_speed") -> CameraType.AVERAGE_SPEED
            enforcement.contains("traffic_signals") || enforcement.contains("red_light") -> CameraType.RED_LIGHT
            enforcement.contains("mobile_phone") || enforcement.contains("seatbelt") || enforcement.contains("phone") -> CameraType.SEATBELT_PHONE
            highwayTag == "speed_camera" || enforcement.contains("maxspeed") || enforcement.contains("mindistance") -> CameraType.SPEED
            manMade == "surveillance" -> CameraType.SURVEILLANCE
            else -> CameraType.SPEED
        }

        private fun formatMaxSpeedLabel(raw: String, unitHint: String = ""): String {
            val clean = raw.trim()
            if (clean.isEmpty() || clean == "0" || clean.equals("null", ignoreCase = true)) return ""
            if (clean.any { it.isLetter() }) return clean
            val unit = when {
                unitHint.equals("mph", ignoreCase = true) -> "mph"
                else -> "km/h"
            }
            return "$clean $unit"
        }

        fun parseOverpassCameras(json: String): List<CameraPin> {
            val root = JSONObject(stripBom(json))
            val remark = root.optString("remark", "").trim()
            if (remark.isNotEmpty() &&
                (remark.contains("timeout", ignoreCase = true) ||
                    remark.contains("runtime error", ignoreCase = true) ||
                    remark.contains("out of memory", ignoreCase = true))
            ) {
                throw IllegalStateException("Overpass error: ${remark.take(120)}")
            }
            val elements = root.optJSONArray("elements") ?: return emptyList()

            val nodeCoordsById = HashMap<Long, GeoPoint>()
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                if (el.optString("type") == "node") {
                    val lat = el.optDouble("lat", Double.NaN)
                    val lon = el.optDouble("lon", Double.NaN)
                    val id = el.optLong("id", Long.MIN_VALUE)
                    if (id != Long.MIN_VALUE && lat.isFinite() && lon.isFinite()) {
                        nodeCoordsById[id] = GeoPoint(lat, lon)
                    }
                }
            }

            val raw = buildList {
                for (i in 0 until elements.length()) {
                    val el = elements.optJSONObject(i) ?: continue
                    val elType = el.optString("type")
                    val tags = el.optJSONObject("tags") ?: continue
                    val highwayTag = tags.optString("highway").lowercase(Locale.ROOT)
                    val manMade = tags.optString("man_made").lowercase(Locale.ROOT)
                    val enforcement = tags.optString("enforcement").lowercase(Locale.ROOT)
                    val survZone = tags.optString("surveillance:zone").lowercase(Locale.ROOT)
                    val maxSpeed = tags.optString("maxspeed").trim()
                    val dirRaw = tags.optString("direction").trim()
                    val bearing = parseDirectionDegrees(dirRaw)

                    val lat: Double
                    val lon: Double
                    when (elType) {
                        "node" -> {
                            val isExplicitTraffic = highwayTag == "speed_camera" || enforcement.isNotEmpty()
                            val isTrafficSurv = manMade == "surveillance" && survZone == "traffic"
                            if (!isExplicitTraffic && !isTrafficSurv) continue
                            lat = el.optDouble("lat", Double.NaN)
                            lon = el.optDouble("lon", Double.NaN)
                        }
                        "relation" -> {
                            if (tags.optString("type").lowercase(Locale.ROOT) != "enforcement" && enforcement.isEmpty()) continue
                            val deviceCoord = resolveRelationDeviceCoord(el, nodeCoordsById)
                                ?: el.optJSONObject("center")?.let { c ->
                                    val cLat = c.optDouble("lat", Double.NaN)
                                    val cLon = c.optDouble("lon", Double.NaN)
                                    if (cLat.isFinite() && cLon.isFinite()) GeoPoint(cLat, cLon) else null
                                }
                                ?: continue
                            lat = deviceCoord.lat
                            lon = deviceCoord.lon
                        }
                        else -> continue
                    }
                    if (!isValidLatLon(lat, lon)) continue
                    val id = "osm_${elType}_${el.optLong("id", i.toLong())}"
                    val type = classifyEnforcementType(highwayTag, enforcement, manMade)
                    val safeLabel = if (isSpeedEnforcementType(type)) {
                        sanitizeCameraSpeedLabel(maxSpeed, lat, lon)
                    } else ""
                    val safeSpeed = if (isSpeedEnforcementType(type)) {
                        com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(safeLabel, lat, lon)
                    } else null
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = false,
                            label = safeLabel,
                            createdAtMs = 0L,
                            speedLimitKmh = safeSpeed
                        )
                    )
                }
            }
            return deduplicateCameras(raw, DEDUPE_DISTANCE_M)
        }

        private fun resolveRelationDeviceCoord(
            relationObj: JSONObject,
            nodeCoordsById: Map<Long, GeoPoint>
        ): GeoPoint? {
            val members = relationObj.optJSONArray("members") ?: return null
            var fallback: GeoPoint? = null
            for (m in 0 until members.length()) {
                val mem = members.optJSONObject(m) ?: continue
                if (mem.optString("type") != "node") continue
                val ref = mem.optLong("ref", Long.MIN_VALUE)
                val pt = nodeCoordsById[ref] ?: continue
                if (mem.optString("role").equals("device", ignoreCase = true)) {
                    return pt
                }
                if (fallback == null) fallback = pt
            }
            return fallback
        }

        private fun typePriority(type: CameraType): Int = when (type) {
            CameraType.RED_LIGHT -> 4
            CameraType.SEATBELT_PHONE -> 4
            CameraType.AVERAGE_SPEED -> 3
            CameraType.SPEED -> 2
            CameraType.SURVEILLANCE -> 1
        }

        /**
         * Spatial O(N) grid-indexed deduplication within [minDistanceMeters] (default 30m):
         * - Retains personal/imported (`isCustom`) pins above built-in/OSM entries.
         * - Prefers entries that include speed limit, direction/bearing, and specific camera type.
         * - Preserves opposite-carriageway cameras when both have bearings differing by > 90°.
         * - Enriches kept entries with missing speed limit or bearing from suppressed duplicates.
         */
        internal fun deduplicateCameras(
            pins: List<CameraPin>,
            minDistanceMeters: Double = DEDUPE_DISTANCE_M
        ): List<CameraPin> {
            if (pins.size <= 1) return pins
            val sorted = pins.sortedWith(
                compareByDescending<CameraPin> { if (it.isCustom) 1 else 0 }
                    .thenByDescending { if (hasSpeedLimit(it.label)) 1 else 0 }
                    .thenByDescending { if (it.bearingDeg != null) 1 else 0 }
                    .thenByDescending { typePriority(it.type) }
                    .thenByDescending { if (it.label.isNotBlank()) 1 else 0 }
            )
            val cellDeg = maxOf(GRID_CELL_DEG, (minDistanceMeters / 111_000.0) * 1.5)
            val grid = HashMap<Long, MutableList<Int>>(sorted.size)
            val seenIds = HashSet<String>(sorted.size * 2)
            val result = ArrayList<CameraPin>(sorted.size)

            fun cellKey(gx: Int, gy: Int): Long = (gx.toLong() shl 32) xor (gy.toLong() and 0xFFFFFFFFL)

            for (pin in sorted) {
                if (seenIds.contains(pin.id)) continue
                val gx = floor(pin.lat / cellDeg).toInt()
                val gy = floor(pin.lon / cellDeg).toInt()
                var matchedResultIdx = -1

                outer@ for (dx in -1..1) {
                    for (dy in -1..1) {
                        val bucket = grid[cellKey(gx + dx, gy + dy)] ?: continue
                        for (idx in bucket) {
                            val existing = result[idx]
                            if (existing.id == pin.id) {
                                matchedResultIdx = idx
                                break@outer
                            }
                            if (com.sahl.maps.nav.GeoMath.distanceMeters(existing.point, pin.point) >= minDistanceMeters) {
                                continue
                            }
                            val b1 = existing.bearingDeg
                            val b2 = pin.bearingDeg
                            if (b1 != null && b2 != null &&
                                abs(com.sahl.maps.nav.GeoMath.shortestAngleDelta(b1, b2)) > 90f
                            ) {
                                continue
                            }
                            matchedResultIdx = idx
                            break@outer
                        }
                    }
                }

                if (matchedResultIdx >= 0) {
                    // Enrich kept entry ONLY with verified same-family speed limits (never copy from red-light/surv)
                    val kept = result[matchedResultIdx]
                    val keptVerified = verifiedSpeedLimitKmh(kept)
                    val pinVerified = verifiedSpeedLimitKmh(pin)
                    val needLabel = isSpeedEnforcementType(kept.type) && keptVerified == null && pinVerified != null
                    val needBearing = kept.bearingDeg == null && pin.bearingDeg != null
                    if (needLabel || needBearing) {
                        result[matchedResultIdx] = kept.copy(
                            label = if (needLabel) pin.label else kept.label,
                            speedLimitKmh = if (needLabel) pinVerified else kept.speedLimitKmh,
                            bearingDeg = if (needBearing) pin.bearingDeg else kept.bearingDeg
                        )
                    }
                } else {
                    val newIdx = result.size
                    result.add(pin)
                    seenIds.add(pin.id)
                    grid.getOrPut(cellKey(gx, gy)) { ArrayList(2) }.add(newIdx)
                }
            }
            return result
        }

        private fun parseDirectionDegrees(raw: String): Float? {
            val clean = raw.trim()
            if (clean.isEmpty()) return null
            val upper = clean.uppercase(Locale.ROOT)
            val cardinal = when (upper) {
                "N" -> 0f
                "NE" -> 45f
                "E" -> 90f
                "SE" -> 135f
                "S" -> 180f
                "SW" -> 225f
                "W" -> 270f
                "NW" -> 315f
                else -> null
            }
            if (cardinal != null) return cardinal
            return upper.toFloatOrNull()?.takeIf { it.isFinite() }?.let { normalizeBearing(it) }
        }

        /**
         * Auto-detects and parses any supported speed camera file format:
         * - GeoJSON (including MapAtlas Camera Index) / Sahl JSON
         * - GPX (including SpeedCams.world & Garmin POI)
         * - KML (including SpeedCams.world & Google Earth)
         * - iGO `.txt` SpeedCam (`X,Y,TYPE,SPEED,DIRTYPE,DIRECTION`)
         * - CSV / TSV / Semicolon-delimited (MapAtlas CSV, SpeedCams.world CSV, generic CSV)
         */
        fun parseAnyCameraFile(
            content: String,
            fileNameHint: String? = null
        ): Pair<String, List<CameraPin>> {
            val trimmed = stripBom(content).trim()
            if (trimmed.isEmpty()) return "Empty" to emptyList()
            val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()

            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val root = if (trimmed.startsWith("{")) runCatching { JSONObject(trimmed) }.getOrNull() else null
                val isGeoJson = root != null &&
                    (root.optString("type").equals("FeatureCollection", ignoreCase = true) || root.has("features"))
                val format = if (isGeoJson) "GeoJSON" else "JSON"
                return format to importCustomCamerasJson(trimmed)
            }

            if (trimmed.startsWith("<") || ext == "gpx" || ext == "kml") {
                val lowerHead = trimmed.take(1024).lowercase(Locale.ROOT)
                if (lowerHead.contains("<gpx") || lowerHead.contains("<wpt")) {
                    return "GPX" to parseGpxCameras(trimmed)
                }
                if (lowerHead.contains("<kml") || lowerHead.contains("<placemark")) {
                    return "KML" to parseKmlCameras(trimmed)
                }
            }

            if (looksLikeIgoSpeedCam(trimmed, ext)) {
                val igo = parseIgoSpeedCamTxt(trimmed)
                if (igo.isNotEmpty()) return "iGO SpeedCam" to igo
            }

            return "CSV" to parseCamerasCsv(trimmed)
        }

        fun exportCustomCamerasJson(pins: List<CameraPin>): String {
            val arr = JSONArray()
            for (pin in pins) {
                val obj = JSONObject()
                    .put("id", pin.id)
                    .put("type", pin.type.name)
                    .put("lat", pin.lat)
                    .put("lon", pin.lon)
                    .put("isCustom", pin.isCustom)
                    .put("label", pin.label)
                    .put("createdAtMs", pin.createdAtMs)
                    .put("updatedAtMs", pin.updatedAtMs)
                    .put("monitorsBeltPhone", pin.monitorsBeltPhone)
                if (pin.speedLimitKmh != null) {
                    obj.put("speedLimitKmh", pin.speedLimitKmh)
                }
                if (pin.bearingDeg != null && pin.bearingDeg.isFinite()) {
                    obj.put("bearingDeg", pin.bearingDeg.toDouble())
                }
                arr.put(obj)
            }
            return JSONObject().put("version", 1).put("cameras", arr).toString(2)
        }

        fun importCustomCamerasJson(json: String): List<CameraPin> {
            val trimmed = stripBom(json).trim()
            if (trimmed.startsWith("[")) {
                return parseCamerasArray(JSONArray(trimmed), isCustomDefault = true)
            }
            val root = JSONObject(trimmed)
            if (root.optString("type").equals("FeatureCollection", ignoreCase = true) || root.has("features")) {
                return parseGeoJsonCameras(root)
            }
            val arr = root.optJSONArray("cameras") ?: JSONArray()
            return parseCamerasArray(arr, isCustomDefault = true)
        }

        /**
         * Parses MapAtlas Camera Index (`class`, `limitKph`, `facingDeg`, `ref`) and standard
         * GeoJSON `FeatureCollection` using exact `[lon, lat]` coordinate order.
         */
        fun parseGeoJsonCameras(json: String): List<CameraPin> = parseGeoJsonCameras(JSONObject(stripBom(json)))

        private fun parseGeoJsonCameras(root: JSONObject): List<CameraPin> {
            val features = root.optJSONArray("features") ?: return emptyList()
            val pins = buildList {
                for (i in 0 until features.length()) {
                    val feat = features.optJSONObject(i) ?: continue
                    val geom = feat.optJSONObject("geometry") ?: continue
                    if (!geom.optString("type").equals("Point", ignoreCase = true)) continue
                    val coords = geom.optJSONArray("coordinates") ?: continue
                    if (coords.length() < 2) continue
                    val lon = coords.optDouble(0, Double.NaN)
                    val lat = coords.optDouble(1, Double.NaN)
                    if (!isValidLatLon(lat, lon)) continue

                    val props = feat.optJSONObject("properties")
                    if (props?.optBoolean("reportedInactive", false) == true) continue

                    val rawType = listOfNotNull(
                        props?.optString("class"),
                        props?.optString("type"),
                        props?.optString("category"),
                        props?.optString("camera_type"),
                        props?.optString("enforcement"),
                        props?.optString("highway")
                    ).joinToString(" ")
                    val type = classifyCameraTypeText(rawType)

                    val limitKph = props?.takeIf { it.has("limitKph") && !it.isNull("limitKph") }
                        ?.optString("limitKph", "")?.trim().orEmpty()
                    val adaptiveRange = if (limitKph.isBlank() && props != null &&
                        props.has("limitMinKph") && !props.isNull("limitMinKph") &&
                        props.has("limitMaxKph") && !props.isNull("limitMaxKph")
                    ) {
                        "${props.optString("limitMinKph")}-${props.optString("limitMaxKph")}"
                    } else ""
                    val maxSpeed = limitKph
                        .ifBlank { adaptiveRange }
                        .ifBlank { props?.optString("limitMaxKph").orEmpty().trim() }
                        .ifBlank { props?.optString("limit_kph").orEmpty().trim() }
                        .ifBlank { props?.optString("maxspeed").orEmpty().trim() }
                        .ifBlank { props?.optString("speed").orEmpty().trim() }
                    val name = props?.optString("name").orEmpty().ifBlank {
                        props?.optString("label").orEmpty()
                    }
                    val label = if (maxSpeed.isNotBlank() && !maxSpeed.equals("null", ignoreCase = true)) {
                        formatMaxSpeedLabel(maxSpeed)
                    } else {
                        name.trim()
                    }

                    val dirRaw = props?.takeIf { it.has("facingDeg") && !it.isNull("facingDeg") }
                        ?.optString("facingDeg", "")?.trim().orEmpty()
                        .ifBlank { props?.optString("direction").orEmpty().trim() }
                        .ifBlank { props?.optString("bearing").orEmpty().trim() }
                        .ifBlank { props?.optString("heading").orEmpty().trim() }
                    val bearing = parseDirectionDegrees(dirRaw)

                    val ref = props?.optString("ref").orEmpty().trim()
                    val id = when {
                        ref.isNotBlank() -> "imp_geojson_$ref"
                        feat.optString("id").isNotBlank() -> "imp_geojson_${feat.optString("id")}"
                        else -> "imp_geojson_${i}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}"
                    }
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = true,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(pins, DEDUPE_DISTANCE_M)
        }

        private val GPX_WPT_REGEX = Regex(
            "<wpt\\b([^>]*)(?:/>|>([\\s\\S]*?)</wpt>)",
            setOf(RegexOption.IGNORE_CASE)
        )
        private val KML_PLACEMARK_REGEX = Regex(
            "<Placemark\\b[^>]*>([\\s\\S]*?)</Placemark>",
            setOf(RegexOption.IGNORE_CASE)
        )

        private fun xmlAttr(attrs: String, name: String): String? {
            val rx = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
            return rx.find(attrs)?.groupValues?.getOrNull(1)?.let { decodeXmlEntities(it.trim()) }
        }

        private fun xmlTagText(xml: String, tagName: String): String? {
            val rx = Regex(
                "<(?:[a-zA-Z0-9_-]+:)?$tagName\\b[^>]*>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?$tagName>",
                RegexOption.IGNORE_CASE
            )
            val raw = rx.find(xml)?.groupValues?.getOrNull(1) ?: return null
            val stripped = raw.replace(Regex("<!\\[CDATA\\[([\\s\\S]*?)]]>"), "$1").trim()
            return decodeXmlEntities(stripped)
        }

        private fun decodeXmlEntities(s: String): String = s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")

        /**
         * Parses GPX speed camera waypoints (SpeedCams.world `<scw:camera>`, Garmin POI, OsmAnd).
         */
        fun parseGpxCameras(gpx: String): List<CameraPin> {
            val clean = stripBom(gpx)
            val scwCamRx = Regex("<scw:camera\\b([^>]*)/>", RegexOption.IGNORE_CASE)
            val parsed = buildList {
                var idx = 0
                for (m in GPX_WPT_REGEX.findAll(clean)) {
                    val attrs = m.groupValues[1]
                    val body = m.groupValues.getOrNull(2).orEmpty()
                    val lat = xmlAttr(attrs, "lat")?.toDoubleOrNull() ?: continue
                    val lon = xmlAttr(attrs, "lon")?.toDoubleOrNull() ?: continue
                    if (!isValidLatLon(lat, lon)) continue

                    val scwAttrs = scwCamRx.find(body)?.groupValues?.getOrNull(1).orEmpty()
                    val scwId = xmlAttr(scwAttrs, "id").orEmpty()
                    val scwType = xmlAttr(scwAttrs, "type").orEmpty()
                    val scwSpeed = xmlAttr(scwAttrs, "maxspeed").orEmpty()
                    val scwUnit = xmlAttr(scwAttrs, "unit").orEmpty()

                    val name = xmlTagText(body, "name").orEmpty()
                    val desc = xmlTagText(body, "desc").orEmpty()
                    val cmt = xmlTagText(body, "cmt").orEmpty()
                    val typeTag = xmlTagText(body, "type").orEmpty()
                    val speedTag = xmlTagText(body, "speed").orEmpty()
                        .ifBlank { xmlTagText(body, "maxspeed").orEmpty() }
                    val dirTag = xmlTagText(body, "course").orEmpty()
                        .ifBlank { xmlTagText(body, "direction").orEmpty() }
                        .ifBlank { xmlTagText(body, "bearing").orEmpty() }

                    val type = classifyCameraTypeText("$scwType $typeTag $name $desc $cmt")
                    val speedText = scwSpeed.ifBlank { speedTag }
                    val label = when {
                        speedText.isNotBlank() -> formatMaxSpeedLabel(speedText, scwUnit)
                        hasSpeedLimit(name) -> formatMaxSpeedLabel(SPEED_NUM_REGEX.find(name)!!.groupValues[1])
                        name.isNotBlank() -> name
                        else -> ""
                    }
                    val bearing = parseDirectionDegrees(dirTag)
                    val id = if (scwId.isNotBlank()) {
                        "imp_gpx_$scwId"
                    } else {
                        "imp_gpx_${idx}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}"
                    }
                    idx++
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = true,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(parsed, DEDUPE_DISTANCE_M)
        }

        /**
         * Parses KML Placemarks (SpeedCams.world `<scw:camera>`, Google Earth/My Maps KML).
         */
        fun parseKmlCameras(kml: String): List<CameraPin> {
            val clean = stripBom(kml)
            val scwCamRx = Regex("<scw:camera\\b([^>]*)/>", RegexOption.IGNORE_CASE)
            val dataRx = Regex(
                "<(?:Data|SimpleData)\\s+name=[\"']([^\"']+)[\"'][^>]*>(?:\\s*<value>)?([\\s\\S]*?)(?:</value>\\s*)?</(?:Data|SimpleData)>",
                RegexOption.IGNORE_CASE
            )
            val parsed = buildList {
                var idx = 0
                for (m in KML_PLACEMARK_REGEX.findAll(clean)) {
                    val body = m.groupValues[1]
                    val coordText = xmlTagText(body, "coordinates")?.trim() ?: continue
                    val firstTuple = coordText.split(Regex("\\s+")).firstOrNull { it.contains(",") } ?: continue
                    val parts = firstTuple.split(",")
                    if (parts.size < 2) continue
                    val lon = parts[0].trim().toDoubleOrNull() ?: continue
                    val lat = parts[1].trim().toDoubleOrNull() ?: continue
                    if (!isValidLatLon(lat, lon)) continue

                    val extMap = HashMap<String, String>()
                    for (dm in dataRx.findAll(body)) {
                        val k = dm.groupValues[1].trim().lowercase(Locale.ROOT)
                        val v = decodeXmlEntities(dm.groupValues[2].trim())
                        if (k.isNotEmpty() && v.isNotEmpty()) extMap[k] = v
                    }
                    val scwAttrs = scwCamRx.find(body)?.groupValues?.getOrNull(1).orEmpty()
                    val scwId = xmlAttr(scwAttrs, "id").orEmpty()
                    val scwType = xmlAttr(scwAttrs, "type").orEmpty().ifBlank { extMap["type"].orEmpty() }
                    val scwSpeed = xmlAttr(scwAttrs, "maxspeed").orEmpty()
                        .ifBlank { extMap["maxspeed"].orEmpty() }
                        .ifBlank { extMap["speed"].orEmpty() }
                        .ifBlank { extMap["limit_kph"].orEmpty() }
                    val scwUnit = xmlAttr(scwAttrs, "unit").orEmpty().ifBlank { extMap["unit"].orEmpty() }

                    val name = xmlTagText(body, "name").orEmpty()
                    val desc = xmlTagText(body, "description").orEmpty()
                    val type = classifyCameraTypeText("$scwType ${extMap["class"].orEmpty()} $name $desc")
                    val label = when {
                        scwSpeed.isNotBlank() -> formatMaxSpeedLabel(scwSpeed, scwUnit)
                        hasSpeedLimit(name) -> formatMaxSpeedLabel(SPEED_NUM_REGEX.find(name)!!.groupValues[1])
                        name.isNotBlank() -> name
                        else -> ""
                    }
                    val dirRaw = extMap["direction"].orEmpty()
                        .ifBlank { extMap["bearing"].orEmpty() }
                        .ifBlank { extMap["facingdeg"].orEmpty() }
                    val bearing = parseDirectionDegrees(dirRaw)
                    val id = if (scwId.isNotBlank()) {
                        "imp_kml_$scwId"
                    } else {
                        "imp_kml_${idx}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}"
                    }
                    idx++
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = true,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(parsed, DEDUPE_DISTANCE_M)
        }

        private fun looksLikeIgoSpeedCam(trimmed: String, ext: String): Boolean {
            val firstLine = trimmed.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }
                ?: return false
            val upper = firstLine.uppercase(Locale.ROOT).replace(" ", "")
            if (upper.startsWith("X,Y,TYPE,SPEED") || upper.startsWith("IDX,X,Y,TYPE,SPEED") ||
                upper.startsWith("X;Y;TYPE;SPEED") || upper.startsWith("IDX;X;Y;TYPE;SPEED")
            ) {
                return true
            }
            if (ext == "txt") {
                val sep = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
                val cols = firstLine.split(sep).map { it.trim() }
                if (cols.size == 6) {
                    val x = cols[0].toDoubleOrNull()
                    val y = cols[1].toDoubleOrNull()
                    val type = cols[2].toIntOrNull()
                    val speed = cols[3].toIntOrNull()
                    val dirType = cols[4].toIntOrNull()
                    val dir = cols[5].toIntOrNull()
                    if (x != null && y != null && type != null && speed != null &&
                        dirType != null && dir != null &&
                        type in 1..31 && speed in 0..250 && dirType in 0..2 && dir in 0..360
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        /**
         * Parses iGO Primo / NextGen SpeedCam `.txt` files:
         * `X,Y,TYPE,SPEED,DIRTYPE,DIRECTION` or `IDX,X,Y,TYPE,SPEED,DIRTYPE,DIRECTION`
         * (supports comma or semicolon separators, with or without header row).
         */
        fun parseIgoSpeedCamTxt(content: String): List<CameraPin> {
            val lines = stripBom(content).lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }
                .toList()
            if (lines.isEmpty()) return emptyList()

            val first = lines.first()
            val sep = if (first.count { it == ';' } > first.count { it == ',' }) ';' else ','
            val firstCols = first.split(sep).map { it.trim().uppercase(Locale.ROOT) }
            val hasHeader = firstCols.any { it == "X" || it == "TYPE" || it == "DIRTYPE" }
            val startIdx = if (hasHeader) 1 else 0
            val hasIdxCol = if (hasHeader) firstCols.firstOrNull() == "IDX" else (firstCols.size >= 7)
            val off = if (hasIdxCol) 1 else 0

            val parsed = buildList {
                for (i in startIdx until lines.size) {
                    val cols = lines[i].split(sep).map { it.trim().removeSurrounding("\"") }
                    if (cols.size < off + 4) continue
                    val lon = cols.getOrNull(off)?.toDoubleOrNull() ?: continue
                    val lat = cols.getOrNull(off + 1)?.toDoubleOrNull() ?: continue
                    if (!isValidLatLon(lat, lon)) continue

                    val igoType = cols.getOrNull(off + 2)?.toIntOrNull() ?: 1
                    val type = when (igoType) {
                        2, 3, 11 -> CameraType.RED_LIGHT
                        4 -> CameraType.AVERAGE_SPEED
                        7, 12 -> CameraType.SURVEILLANCE
                        else -> CameraType.SPEED
                    }
                    val speedVal = cols.getOrNull(off + 3)?.toIntOrNull() ?: 0
                    val label = if (speedVal in 10..200) "$speedVal km/h" else ""

                    val dirType = cols.getOrNull(off + 4)?.toIntOrNull() ?: 0
                    val dirRaw = cols.getOrNull(off + 5)?.toFloatOrNull()
                    // DIRTYPE: 0 = all directions, 1 = single direction, 2 = bidirectional
                    val bearing = if (dirType == 1 && dirRaw != null && dirRaw.isFinite()) {
                        normalizeBearing(dirRaw)
                    } else {
                        null
                    }
                    val id = "imp_igo_${i}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}"
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = true,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(parsed, DEDUPE_DISTANCE_M)
        }

        private fun splitCsvLine(line: String, delimiter: Char): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '"' -> {
                        if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                            cur.append('"')
                            i++
                        } else {
                            inQuotes = !inQuotes
                        }
                    }
                    ch == delimiter && !inQuotes -> {
                        out.add(cur.toString().trim())
                        cur.setLength(0)
                    }
                    else -> cur.append(ch)
                }
                i++
            }
            out.add(cur.toString().trim())
            return out
        }

        /**
         * Parses speedcam CSV/TSV formats including:
         * - MapAtlas CSV (`ref,longitude,latitude,class,limit_kph`)
         * - SpeedCams.world CSV (`id,latitude,longitude,name,type,maxspeed,unit,country_code,source`)
         * - Generic headered or headerless CSV (`lat,lon,type,speed,bearing` or `lon,lat,...`).
         * Quote-aware, delimiter-aware (`,`, `;`, `\t`), and tolerant of malformed rows.
         */
        fun parseCamerasCsv(csv: String): List<CameraPin> {
            val lines = stripBom(csv).lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
            if (lines.isEmpty()) return emptyList()

            val firstLine = lines.first()
            val delimiter = when {
                firstLine.count { it == '\t' } > firstLine.count { it == ',' } -> '\t'
                firstLine.count { it == ';' } > firstLine.count { it == ',' } -> ';'
                else -> ','
            }

            var startIdx = 0
            val firstLower = firstLine.lowercase(Locale.ROOT)
            var lonFirst = false
            var idCol = -1
            var latCol = 0
            var lonCol = 1
            var typeCol = 2
            var speedCol = 3
            var nameCol = -1
            var unitCol = -1
            var bearingCol = 4

            val firstColsLower = splitCsvLine(firstLower, delimiter)
            val hasCoordHeader = firstColsLower.any { it == "lat" || it == "latitude" || it == "y" } &&
                firstColsLower.any { it == "lon" || it == "lng" || it == "longitude" || it == "x" }

            if (hasCoordHeader) {
                startIdx = 1
                idCol = firstColsLower.indexOfFirst { it == "ref" || it == "id" }
                latCol = firstColsLower.indexOfFirst { it == "lat" || it == "latitude" || it == "y" }.takeIf { it >= 0 } ?: 0
                lonCol = firstColsLower.indexOfFirst { it == "lon" || it == "lng" || it == "longitude" || it == "x" }.takeIf { it >= 0 } ?: 1
                typeCol = firstColsLower.indexOfFirst {
                    it == "class" || it == "type" || it == "category" || it == "camera_type" || it == "enforcement"
                }
                speedCol = firstColsLower.indexOfFirst {
                    it == "limit_kph" || it == "limitkph" || it == "maxspeed" || it == "speed" || it == "limit"
                }
                nameCol = firstColsLower.indexOfFirst { it == "name" || it == "label" || it == "title" || it == "description" }
                unitCol = firstColsLower.indexOfFirst { it == "unit" || it == "units" }
                bearingCol = firstColsLower.indexOfFirst {
                    it == "facingdeg" || it == "facing_deg" || it == "bearing" || it == "direction" || it == "dir" || it == "heading" || it == "course"
                }
                lonFirst = lonCol < latCol
            }

            val parsed = buildList {
                for (idx in startIdx until lines.size) {
                    val cols = splitCsvLine(lines[idx], delimiter)
                    if (cols.size < 2) continue
                    var lat = cols.getOrNull(latCol)?.toDoubleOrNull() ?: continue
                    var lon = cols.getOrNull(lonCol)?.toDoubleOrNull() ?: continue
                    // Heuristic swap for headerless lon,lat rows in MENA (lon ~45..60, lat ~20..30)
                    if (startIdx == 0 && !lonFirst && lat in 45.0..60.0 && lon in 20.0..30.0) {
                        val tmp = lat
                        lat = lon
                        lon = tmp
                    }
                    if (!isValidLatLon(lat, lon)) continue

                    val rawType = if (typeCol >= 0) cols.getOrNull(typeCol).orEmpty() else ""
                    val rawName = if (nameCol >= 0) cols.getOrNull(nameCol).orEmpty() else ""
                    val type = classifyCameraTypeText("$rawType $rawName")

                    val rawSpeed = if (speedCol >= 0) cols.getOrNull(speedCol).orEmpty() else ""
                    val rawUnit = if (unitCol >= 0) cols.getOrNull(unitCol).orEmpty() else ""
                    val label = when {
                        rawSpeed.isNotBlank() -> formatMaxSpeedLabel(rawSpeed, rawUnit)
                        rawName.isNotBlank() -> rawName
                        else -> ""
                    }
                    val bearing = if (bearingCol >= 0) cols.getOrNull(bearingCol)?.let { parseDirectionDegrees(it) } else null
                    val rawId = if (idCol >= 0) cols.getOrNull(idCol).orEmpty().trim() else ""
                    val id = if (rawId.isNotBlank()) {
                        "imp_csv_$rawId"
                    } else {
                        "imp_csv_${idx}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}"
                    }
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = true,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(parsed, DEDUPE_DISTANCE_M)
        }

        private fun parseCamerasArray(json: String, isCustomDefault: Boolean): List<CameraPin> {
            val trimmed = stripBom(json).trim()
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("cameras") ?: JSONArray()
            }
            return parseCamerasArray(arr, isCustomDefault)
        }

        private fun parseCamerasArray(arr: JSONArray, isCustomDefault: Boolean): List<CameraPin> = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val lat = obj.optDouble("lat", Double.NaN)
                val lon = obj.optDouble("lon", Double.NaN)
                if (!isValidLatLon(lat, lon)) continue
                val typeName = obj.optString("type", CameraType.SPEED.name)
                val type = runCatching { CameraType.valueOf(typeName) }.getOrDefault(CameraType.SPEED)
                val bearing = if (obj.has("bearingDeg") && !obj.isNull("bearingDeg")) {
                    obj.optDouble("bearingDeg", Double.NaN).toFloat().takeIf { it.isFinite() }
                } else null
                val id = obj.optString("id").ifBlank { "cam_${i}_${lat}_${lon}" }
                val createdAtMs = obj.optLong("createdAtMs", 0L)
                val updatedAtMs = obj.optLong("updatedAtMs", createdAtMs)
                val rawSpeedLimitKmh = if (obj.has("speedLimitKmh") && !obj.isNull("speedLimitKmh")) {
                    obj.optInt("speedLimitKmh", -1)
                } else null
                val rawLabel = obj.optString("label", "")
                val safeSpeedLimitKmh = if (isSpeedEnforcementType(type)) {
                    com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(rawSpeedLimitKmh, lat, lon)
                        ?: com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(rawLabel, lat, lon)
                } else null
                val safeLabel = if (isSpeedEnforcementType(type)) {
                    val extracted = com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(rawLabel)
                    if (extracted != null && !com.sahl.maps.nav.SpeedHudPolicy.isValidSpeedLimitForLocation(extracted, lat, lon)) {
                        ""
                    } else if (rawLabel.contains('-') || rawLabel.contains('–')) {
                        ""
                    } else {
                        rawLabel
                    }
                } else {
                    rawLabel.takeUnless {
                        val ex = com.sahl.maps.ui.CameraIconRenderer.extractSpeedLimitKmh(it)
                        ex != null && !com.sahl.maps.nav.SpeedHudPolicy.isValidSpeedLimitForLocation(ex, lat, lon)
                    }.orEmpty()
                }
                val monitorsBeltPhone = obj.optBoolean("monitorsBeltPhone", type == CameraType.SEATBELT_PHONE)
                add(
                    CameraPin(
                        id = id,
                        type = type,
                        lat = lat,
                        lon = lon,
                        bearingDeg = bearing,
                        isCustom = obj.optBoolean("isCustom", isCustomDefault),
                        label = safeLabel,
                        createdAtMs = createdAtMs,
                        updatedAtMs = updatedAtMs,
                        speedLimitKmh = safeSpeedLimitKmh,
                        monitorsBeltPhone = monitorsBeltPhone
                    )
                )
            }
        }
    }
}
