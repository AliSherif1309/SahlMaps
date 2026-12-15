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

    fun getFavorites(): List<PlaceResult> = readList(KEY_FAVORITES)

    fun isFavorite(place: PlaceResult): Boolean =
        getFavorites().any { samePlace(it, place) }

    fun toggleFavorite(place: PlaceResult): Boolean {
        val current = getFavorites()
        val exists = current.any { samePlace(it, place) }
        val updated = if (exists) {
            current.filterNot { samePlace(it, place) }
        } else {
            buildList {
                add(place)
                addAll(current.take(MAX_FAVORITES - 1))
            }
        }
        writeList(KEY_FAVORITES, updated)
        return !exists
    }

    fun getRecents(): List<PlaceResult> = readList(KEY_RECENTS)

    fun addRecent(place: PlaceResult) {
        val updated = buildList {
            add(place)
            getRecents()
                .filterNot { samePlace(it, place) }
                .take(MAX_RECENTS - 1)
                .forEach { add(it) }
        }
        writeList(KEY_RECENTS, updated)
    }

    fun removeRecent(place: PlaceResult) {
        val updated = getRecents().filterNot { samePlace(it, place) }
        writeList(KEY_RECENTS, updated)
    }

    fun clearRecents() {
        prefs.edit().remove(KEY_RECENTS).apply()
    }

    private fun samePlace(a: PlaceResult, b: PlaceResult): Boolean =
        a.id == b.id || (a.name == b.name && a.address == b.address)

    private fun readList(key: String): List<PlaceResult> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    parsePlace(arr.getJSONObject(i))?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeList(key: String, list: List<PlaceResult>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(key, arr.toString()).apply()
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
        if (p.phone != null) put("phone", p.phone)
        if (p.website != null) put("website", p.website)
        if (p.brand != null) put("brand", p.brand)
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
            category = obj.optString("category").ifBlank { null },
            phone = obj.optString("phone").ifBlank { null },
            website = obj.optString("website").ifBlank { null },
            brand = obj.optString("brand").ifBlank { null }
        )
    }

    var parkedCar: ParkedCar?
        get() {
            val raw = prefs.getString(KEY_PARKED_CAR, null) ?: return null
            return runCatching {
                val obj = JSONObject(raw)
                val lat = obj.optDouble("lat", Double.NaN)
                val lon = obj.optDouble("lon", Double.NaN)
                val ts = obj.optLong("ts", 0L)
                if (lat.isNaN() || lon.isNaN() || ts <= 0L) null
                else ParkedCar(GeoPoint(lat, lon), ts, obj.optString("address", ""))
            }.getOrNull()
        }
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_PARKED_CAR).apply()
            } else {
                val obj = JSONObject().apply {
                    put("lat", value.point.lat)
                    put("lon", value.point.lon)
                    put("ts", value.savedAtMillis)
                    put("address", value.address)
                }
                prefs.edit().putString(KEY_PARKED_CAR, obj.toString()).apply()
            }
        }

    companion object {
        private const val KEY_HOME = "home"
        private const val KEY_WORK = "work"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_RECENTS = "recents"
        private const val KEY_PARKED_CAR = "parked_car"
        private const val MAX_RECENTS = 12
        private const val MAX_FAVORITES = 24
    }
}
