package com.sahl.maps.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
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

enum class CameraType {
    SPEED,
    SEATBELT_PHONE,
    RED_LIGHT,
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
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)
}

/**
 * Local offline camera database storing:
 * 1. Regional OSM fixed `highway=speed_camera` nodes downloaded via Overpass API
 * 2. User-pinned personal cameras (Speed, Seatbelt & Phone, Red Light) with GPS + heading
 * 3. Full JSON export/import so custom Qatar camera maps are never lost
 */
class CameraStore(private val context: Context) {

    private val osmFile: File get() = File(context.filesDir, "cameras_osm_cache.json")
    private val customFile: File get() = File(context.filesDir, "cameras_custom_pins.json")
    private val prefs get() = context.getSharedPreferences("sahl_cameras_meta", Context.MODE_PRIVATE)

    private val fileLock = Any()

    @Volatile
    private var cachedOsm: List<CameraPin> = loadList(osmFile, isCustomDefault = false)

    @Volatile
    private var cachedCustom: List<CameraPin> = loadList(customFile, isCustomDefault = true)

    fun lastOsmRefreshMs(): Long = prefs.getLong(KEY_LAST_OSM_REFRESH_MS, 0L)

    fun getOsmCameras(): List<CameraPin> = cachedOsm

    fun getCustomCameras(): List<CameraPin> = cachedCustom

    fun getAllCameras(): List<CameraPin> {
        val custom = cachedCustom
        val osm = cachedOsm
        if (custom.isEmpty()) return osm
        if (osm.isEmpty()) return custom
        return ArrayList<CameraPin>(custom.size + osm.size).apply {
            addAll(custom)
            addAll(osm)
        }
    }

    fun saveCustomCamera(
        type: CameraType,
        point: GeoPoint,
        bearingDeg: Float? = null,
        label: String = ""
    ): CameraPin {
        val cleanBearing = bearingDeg?.takeIf { it.isFinite() }?.let { ((it % 360f) + 360f) % 360f }
        val pin = CameraPin(
            id = "cam_${UUID.randomUUID().toString().take(8)}",
            type = type,
            lat = point.lat,
            lon = point.lon,
            bearingDeg = cleanBearing,
            isCustom = true,
            label = label.trim(),
            createdAtMs = System.currentTimeMillis()
        )
        val updated = listOf(pin) + cachedCustom
        cachedCustom = updated
        persistList(customFile, updated)
        return pin
    }

    fun deleteCustomCamera(id: String): Boolean {
        val before = cachedCustom
        val after = before.filterNot { it.id == id }
        if (after.size == before.size) return false
        cachedCustom = after
        persistList(customFile, after)
        return true
    }

    fun exportCustomJson(): String = exportCustomCamerasJson(cachedCustom)

    fun importCustomJson(json: String): Result<Int> = runCatching {
        val incoming = importCustomCamerasJson(json)
        val merged = deduplicateCameras(cachedCustom + incoming)
        cachedCustom = merged
        persistList(customFile, merged)
        incoming.size
    }

    fun importCustomFile(content: String): Result<Int> = runCatching {
        val trimmed = content.trim()
        val incoming = if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            importCustomCamerasJson(trimmed)
        } else {
            parseCamerasCsv(trimmed)
        }
        val merged = deduplicateCameras(cachedCustom + incoming)
        cachedCustom = merged
        persistList(customFile, merged)
        incoming.size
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
                cachedOsm = parsed
                persistList(osmFile, parsed)
                prefs.edit().putLong(KEY_LAST_OSM_REFRESH_MS, System.currentTimeMillis()).apply()
                return@withContext Result.success(parsed.size)
            } else {
                val host = runCatching { URL(mirror).host }.getOrDefault(mirror)
                val msg = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: "unknown error"
                errors.add("$host: $msg")
            }
        }
        Result.failure(IllegalStateException(errors.joinToString(" | ")))
    }

    private fun loadList(file: File, isCustomDefault: Boolean): List<CameraPin> {
        if (!file.exists()) return emptyList()
        return runCatching {
            parseCamerasArray(file.readText(), isCustomDefault)
        }.getOrDefault(emptyList())
    }

    private fun persistList(file: File, list: List<CameraPin>) {
        synchronized(fileLock) {
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(exportCustomCamerasJson(list))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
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
        private const val KEY_LAST_OSM_REFRESH_MS = "last_osm_refresh_ms"
        const val OVERPASS_CONNECT_TIMEOUT_MS = 15_000
        const val OVERPASS_READ_TIMEOUT_MS = 30_000
        const val OVERPASS_USER_AGENT = "SahlMaps/1.84 (Android)"

        val OVERPASS_MIRRORS: List<String> = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )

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
            return "[out:json][timeout:25];(" +
                "node[\"highway\"=\"speed_camera\"]($bbox);" +
                "node[\"enforcement\"=\"maxspeed\"]($bbox);" +
                "node[\"enforcement\"=\"traffic_signals\"]($bbox);" +
                "node[\"man_made\"=\"surveillance\"][\"surveillance:type\"=\"camera\"]($bbox);" +
                ");out body;"
        }

        fun parseOverpassCameras(json: String): List<CameraPin> {
            val root = JSONObject(json)
            val remark = root.optString("remark", "").trim()
            if (remark.isNotEmpty() &&
                (remark.contains("timeout", ignoreCase = true) ||
                    remark.contains("runtime error", ignoreCase = true) ||
                    remark.contains("out of memory", ignoreCase = true))
            ) {
                throw IllegalStateException("Overpass error: ${remark.take(120)}")
            }
            val elements = root.optJSONArray("elements") ?: return emptyList()
            val raw = buildList {
                for (i in 0 until elements.length()) {
                    val el = elements.optJSONObject(i) ?: continue
                    val elType = el.optString("type")
                    val lat: Double
                    val lon: Double
                    when (elType) {
                        "node" -> {
                            lat = el.optDouble("lat", Double.NaN)
                            lon = el.optDouble("lon", Double.NaN)
                        }
                        "relation", "way" -> {
                            val center = el.optJSONObject("center") ?: continue
                            lat = center.optDouble("lat", Double.NaN)
                            lon = center.optDouble("lon", Double.NaN)
                        }
                        else -> continue
                    }
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val id = "osm_${elType}_${el.optLong("id", i.toLong())}"
                    val tags = el.optJSONObject("tags")
                    val highwayTag = tags?.optString("highway")?.lowercase(Locale.ROOT).orEmpty()
                    val manMade = tags?.optString("man_made")?.lowercase(Locale.ROOT).orEmpty()
                    val enforcement = tags?.optString("enforcement")?.lowercase(Locale.ROOT).orEmpty()
                    val survZone = tags?.optString("surveillance:zone")?.lowercase(Locale.ROOT).orEmpty()
                    val maxSpeed = tags?.optString("maxspeed")?.trim().orEmpty()
                    val dirRaw = tags?.optString("direction")?.trim().orEmpty()
                    val bearing = parseDirectionDegrees(dirRaw)
                    // Skip non-traffic building/shop/indoor CCTV cameras
                    val isExplicitTraffic = highwayTag == "speed_camera" || enforcement.isNotEmpty()
                    if (!isExplicitTraffic && manMade == "surveillance" &&
                        survZone in setOf("shop", "building", "indoor", "bank", "atm", "home")
                    ) {
                        continue
                    }
                    val type = when {
                        enforcement.contains("traffic_signals") || enforcement.contains("red_light") -> CameraType.RED_LIGHT
                        highwayTag == "speed_camera" || enforcement.contains("maxspeed") -> CameraType.SPEED
                        manMade == "surveillance" -> CameraType.SURVEILLANCE
                        else -> CameraType.SPEED
                    }
                    val label = if (maxSpeed.isNotBlank()) "$maxSpeed km/h" else ""
                    add(
                        CameraPin(
                            id = id,
                            type = type,
                            lat = lat,
                            lon = lon,
                            bearingDeg = bearing,
                            isCustom = false,
                            label = label,
                            createdAtMs = 0L
                        )
                    )
                }
            }
            return deduplicateCameras(raw)
        }

        private fun typePriority(type: CameraType): Int = when (type) {
            CameraType.RED_LIGHT -> 3
            CameraType.SEATBELT_PHONE -> 3
            CameraType.SPEED -> 2
            CameraType.SURVEILLANCE -> 1
        }

        internal fun deduplicateCameras(pins: List<CameraPin>, minDistanceMeters: Double = 25.0): List<CameraPin> {
            val sorted = pins.sortedByDescending { typePriority(it.type) }
            val result = ArrayList<CameraPin>(sorted.size)
            for (pin in sorted) {
                val duplicate = result.any { existing ->
                    if (existing.id == pin.id) return@any true
                    if (com.sahl.maps.nav.GeoMath.distanceMeters(existing.point, pin.point) >= minDistanceMeters) {
                        return@any false
                    }
                    val b1 = existing.bearingDeg
                    val b2 = pin.bearingDeg
                    // Preserve opposite-carriageway cameras on divided highways
                    if (b1 != null && b2 != null &&
                        kotlin.math.abs(com.sahl.maps.nav.GeoMath.shortestAngleDelta(b1, b2)) > 90f
                    ) {
                        return@any false
                    }
                    true
                }
                if (!duplicate) {
                    result.add(pin)
                }
            }
            return result
        }

        private fun parseDirectionDegrees(raw: String): Float? {
            if (raw.isBlank()) return null
            val upper = raw.uppercase(Locale.ROOT)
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
            return upper.toFloatOrNull()?.takeIf { it.isFinite() }?.let { ((it % 360f) + 360f) % 360f }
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
                if (pin.bearingDeg != null && pin.bearingDeg.isFinite()) {
                    obj.put("bearingDeg", pin.bearingDeg.toDouble())
                }
                arr.put(obj)
            }
            return JSONObject().put("version", 1).put("cameras", arr).toString(2)
        }

        fun importCustomCamerasJson(json: String): List<CameraPin> {
            val trimmed = json.trim()
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("cameras") ?: JSONArray()
            }
            return parseCamerasArray(arr, isCustomDefault = true)
        }

        /**
         * Parses common speedcam CSV formats (e.g. `lat,lon,type,speed,bearing` or `lon,lat,type,speed`).
         * Automatically handles optional header rows and ignores malformed lines.
         */
        fun parseCamerasCsv(csv: String): List<CameraPin> {
            val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
            if (lines.isEmpty()) return emptyList()
            var startIdx = 0
            val firstLower = lines.first().lowercase(Locale.ROOT)
            var lonFirst = false
            var latCol = 0
            var lonCol = 1
            var typeCol = 2
            var labelCol = 3
            var bearingCol = 4
            if (firstLower.contains("lat") && firstLower.contains("lon")) {
                startIdx = 1
                val headers = firstLower.split(",").map { it.trim().removeSurrounding("\"") }
                latCol = headers.indexOfFirst { it == "lat" || it == "latitude" || it == "y" }.takeIf { it >= 0 } ?: 0
                lonCol = headers.indexOfFirst { it == "lon" || it == "lng" || it == "longitude" || it == "x" }.takeIf { it >= 0 } ?: 1
                typeCol = headers.indexOfFirst { it == "type" || it == "category" }
                labelCol = headers.indexOfFirst { it == "label" || it == "speed" || it == "maxspeed" || it == "name" }
                bearingCol = headers.indexOfFirst { it == "bearing" || it == "direction" || it == "dir" }
                lonFirst = lonCol < latCol
            }
            return buildList {
                for (idx in startIdx until lines.size) {
                    val cols = lines[idx].split(",").map { it.trim().removeSurrounding("\"") }
                    if (cols.size < 2) continue
                    var lat = cols.getOrNull(latCol)?.toDoubleOrNull() ?: continue
                    var lon = cols.getOrNull(lonCol)?.toDoubleOrNull() ?: continue
                    // Heuristic swap for headerless lon,lat rows (e.g. Qatar: lon ~51, lat ~25)
                    if (startIdx == 0 && !lonFirst && lat in 45.0..60.0 && lon in 20.0..30.0) {
                        val tmp = lat
                        lat = lon
                        lon = tmp
                    }
                    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                    val rawType = if (typeCol >= 0) cols.getOrNull(typeCol).orEmpty().uppercase(Locale.ROOT) else ""
                    val type = when {
                        rawType.contains("RED") || rawType.contains("SIGNAL") -> CameraType.RED_LIGHT
                        rawType.contains("SEAT") || rawType.contains("PHONE") -> CameraType.SEATBELT_PHONE
                        rawType.contains("SURV") -> CameraType.SURVEILLANCE
                        else -> CameraType.SPEED
                    }
                    val label = if (labelCol >= 0) cols.getOrNull(labelCol).orEmpty() else ""
                    val bearing = if (bearingCol >= 0) cols.getOrNull(bearingCol)?.let { parseDirectionDegrees(it) } else null
                    add(
                        CameraPin(
                            id = "csv_${idx}_${"%.5f".format(Locale.US, lat)}_${"%.5f".format(Locale.US, lon)}",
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
        }

        private fun parseCamerasArray(json: String, isCustomDefault: Boolean): List<CameraPin> {
            val trimmed = json.trim()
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
                if (!lat.isFinite() || !lon.isFinite()) continue
                val typeName = obj.optString("type", CameraType.SPEED.name)
                val type = runCatching { CameraType.valueOf(typeName) }.getOrDefault(CameraType.SPEED)
                val bearing = if (obj.has("bearingDeg") && !obj.isNull("bearingDeg")) {
                    obj.optDouble("bearingDeg", Double.NaN).toFloat().takeIf { it.isFinite() }
                } else null
                val id = obj.optString("id").ifBlank { "cam_${i}_${lat}_${lon}" }
                add(
                    CameraPin(
                        id = id,
                        type = type,
                        lat = lat,
                        lon = lon,
                        bearingDeg = bearing,
                        isCustom = obj.optBoolean("isCustom", isCustomDefault),
                        label = obj.optString("label", ""),
                        createdAtMs = obj.optLong("createdAtMs", 0L)
                    )
                )
            }
        }
    }
}
