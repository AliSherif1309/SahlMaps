package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class SavedPlacesStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE)

    var home: PlaceResult?
        get() = readPlace(KEY_HOME)
        set(value) = writePlace(KEY_HOME, value)

    var work: PlaceResult?
        get() = readPlace(KEY_WORK)
        set(value) = writePlace(KEY_WORK, value)

    fun getRecents(): List<PlaceResult> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    parsePlace(arr.getJSONObject(i))?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addRecent(place: PlaceResult) {
        val updated = buildList {
            add(place)
            getRecents()
                .filterNot { it.id == place.id || (it.name == place.name && it.address == place.address) }
                .take(MAX_RECENTS - 1)
                .forEach { add(it) }
        }
        val arr = JSONArray()
        updated.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(KEY_RECENTS, arr.toString()).apply()
    }

    private fun readPlace(key: String): PlaceResult? {
        val raw = prefs.getString(key, null) ?: return null
        return runCatching { parsePlace(JSONObject(raw)) }.getOrNull()
    }

    private fun writePlace(key: String, place: PlaceResult?) {
        if (place == null) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, toJson(place).toString()).apply()
        }
    }

    private fun toJson(p: PlaceResult): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("address", p.address)
        put("lat", p.point.lat)
        put("lon", p.point.lon)
        if (p.category != null) put("category", p.category)
    }

    private fun parsePlace(obj: JSONObject): PlaceResult? {
        val name = obj.optString("name").ifBlank { return null }
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        return PlaceResult(
            id = obj.optString("id", "$lat,$lon"),
            name = name,
            address = obj.optString("address", ""),
            point = GeoPoint(lat, lon),
            category = obj.optString("category").ifBlank { null }
        )
    }

    companion object {
        private const val KEY_HOME = "home"
        private const val KEY_WORK = "work"
        private const val KEY_RECENTS = "recents"
        private const val MAX_RECENTS = 12
    }
}
