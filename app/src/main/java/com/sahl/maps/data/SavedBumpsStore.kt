package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SavedBump(
    val id: String,
    val lat: Double,
    val lon: Double,
    val createdAt: Long
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)
}

/**
 * Lightweight local persistence for user-saved speed bumps (zero third-party deps).
 * Shared across Phone and Android Auto via [bumpsFlow].
 */
class SavedBumpsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _bumpsFlow = MutableStateFlow(loadFromPrefs())
    val bumpsFlow: StateFlow<List<SavedBump>> = _bumpsFlow.asStateFlow()

    fun getAll(): List<SavedBump> = _bumpsFlow.value

    fun count(): Int = _bumpsFlow.value.size

    /**
     * Persists a speed bump at [point]. If an existing saved bump is already within
     * [DEDUP_RADIUS_M] (15m), returns that existing bump without duplicating it.
     */
    fun addBump(point: GeoPoint, nowMs: Long = System.currentTimeMillis()): SavedBump? {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return null
        val current = _bumpsFlow.value
        val existing = current.firstOrNull {
            com.sahl.maps.nav.GeoMath.distanceMeters(it.point, point) <= DEDUP_RADIUS_M
        }
        if (existing != null) return existing

        val added = SavedBump(
            id = UUID.randomUUID().toString(),
            lat = point.lat,
            lon = point.lon,
            createdAt = nowMs
        )
        val updated = listOf(added) + current
        saveToPrefs(updated)
        return added
    }

    /** Removes a saved bump by [id] (used for 1-tap Undo). */
    fun removeById(id: String): Boolean {
        val current = _bumpsFlow.value
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return false
        saveToPrefs(updated)
        return true
    }

    fun clearAll() {
        saveToPrefs(emptyList())
    }

    private fun loadFromPrefs(): List<SavedBump> =
        deserializeBumps(prefs.getString(KEY_BUMPS_JSON, null))

    private fun saveToPrefs(bumps: List<SavedBump>) {
        prefs.edit().putString(KEY_BUMPS_JSON, serializeBumps(bumps)).apply()
        _bumpsFlow.value = bumps
    }

    companion object {
        const val PREFS_NAME = "sahl_maps_saved_bumps"
        const val KEY_BUMPS_JSON = "bumps_json"
        const val DEDUP_RADIUS_M = 15.0

        fun serializeBumps(bumps: List<SavedBump>): String {
            val arr = JSONArray()
            for (b in bumps) {
                if (!b.lat.isFinite() || !b.lon.isFinite()) continue
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("lat", b.lat)
                        put("lon", b.lon)
                        put("createdAt", b.createdAt)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeBumps(raw: String?): List<SavedBump> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val lat = obj.optDouble("lat", Double.NaN)
                        val lon = obj.optDouble("lon", Double.NaN)
                        if (!lat.isFinite() || !lon.isFinite()) continue
                        val createdAt = obj.optLong("createdAt", 0L)
                        add(SavedBump(id = id, lat = lat, lon = lon, createdAt = createdAt))
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
