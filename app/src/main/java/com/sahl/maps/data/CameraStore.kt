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
    RED_LIGHT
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
        val existingById = LinkedHashMap<String, CameraPin>()
        cachedCustom.forEach { existingById[it.id] = it }
        incoming.forEach { existingById[it.id] = it }
        val merged = existingById.values.toList()
        cachedCustom = merged
        persistList(customFile, merged)
        incoming.size
    }

    suspend fun refreshRegionalOsmCameras(
        center: GeoPoint,
        radiusMeters: Int = 60_000
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val query = buildOverpassQuery(center.lat, center.lon, radiusMeters)
            val body = httpGet("https://overpass-api.de/api/interpreter?data=${URLEncoder.encode(query, "UTF-8")}")
            val parsed = parseOverpassCameras(body)
            cachedOsm = parsed
            persistList(osmFile, parsed)
            prefs.edit().putLong(KEY_LAST_OSM_REFRESH_MS, System.currentTimeMillis()).apply()
            parsed.size
        }
    }

    private fun loadList(file: File, isCustomDefault: Boolean): List<CameraPin> {
        if (!file.exists()) return emptyList()
        return runCatching {
            parseCamerasArray(file.readText(), isCustomDefault)
        }.getOrDefault(emptyList())
    }

    private fun persistList(file: File, list: List<CameraPin>) {
        runCatching {
            file.writeText(exportCustomCamerasJson(list))
        }
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "SahlMaps/1.78")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Overpass HTTP $code: ${body.take(120)}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val KEY_LAST_OSM_REFRESH_MS = "last_osm_refresh_ms"

        fun buildOverpassQuery(lat: Double, lon: Double, radiusMeters: Int = 60_000): String {
            val safeRadius = radiusMeters.coerceIn(5_000, 120_000)
            return "[out:json][timeout:18];node[\"highway\"=\"speed_camera\"](around:$safeRadius,$lat,$lon);out body;"
        }

        fun parseOverpassCameras(json: String): List<CameraPin> {
            val root = JSONObject(json)
            val elements = root.optJSONArray("elements") ?: return emptyList()
            return buildList {
                for (i in 0 until elements.length()) {
                    val el = elements.optJSONObject(i) ?: continue
                    if (el.optString("type") != "node") continue
                    val lat = el.optDouble("lat", Double.NaN)
                    val lon = el.optDouble("lon", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val id = "osm_${el.optLong("id", i.toLong())}"
                    val tags = el.optJSONObject("tags")
                    val maxSpeed = tags?.optString("maxspeed")?.trim().orEmpty()
                    val dirRaw = tags?.optString("direction")?.trim().orEmpty()
                    val bearing = parseDirectionDegrees(dirRaw)
                    val enforcement = tags?.optString("enforcement")?.lowercase(Locale.ROOT).orEmpty()
                    val type = when {
                        enforcement.contains("red_light") -> CameraType.RED_LIGHT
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
