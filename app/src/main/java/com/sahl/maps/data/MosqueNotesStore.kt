package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import com.sahl.maps.nav.JamaahCatchEvaluator
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Offline store for favorite mosques and practical Muslim notes per mosque.
 * Keyed by rounded coordinates (`lat4,lon4`) so notes survive across search providers.
 */
data class MosqueNote(
    val key: String,
    val mosqueName: String,
    val lat: Double,
    val lon: Double,
    val isFavorite: Boolean = false,
    val hasWomenSection: Boolean = false,
    val hasParking: Boolean = false,
    val hasWudu: Boolean = false,
    val iqamahOffsetMin: Int = JamaahCatchEvaluator.DEFAULT_IQAMAH_OFFSET_MIN,
    val customNote: String = "",
    val updatedAtMs: Long = 0L
) {
    val point: GeoPoint get() = GeoPoint(lat, lon)

    fun toPlaceResult(): PlaceResult = PlaceResult(
        id = "mosque:$key",
        name = mosqueName,
        address = customNote.trim(),
        point = point,
        category = "mosque",
        note = customNote.trim().ifEmpty { null }
    )
}

class MosqueNotesStore(context: Context) {

    private val prefs: SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val lock = Any()
    @Volatile private var cache: LinkedHashMap<String, MosqueNote>? = null

    private fun loadLocked(): LinkedHashMap<String, MosqueNote> {
        cache?.let { return it }
        val raw = prefs.getString(KEY_NOTES, null)
        val map = LinkedHashMap<String, MosqueNote>()
        if (!raw.isNullOrBlank()) {
            decodeJson(raw).forEach { note ->
                map[note.key] = note
            }
        }
        cache = map
        return map
    }

    private fun persistLocked(map: Map<String, MosqueNote>) {
        prefs.edit().putString(KEY_NOTES, encodeJson(map.values.toList())).apply()
    }

    fun get(key: String): MosqueNote? = synchronized(lock) {
        loadLocked()[key]
    }

    fun getByLocation(lat: Double, lon: Double): MosqueNote? = get(keyFor(lat, lon))

    fun getAll(): List<MosqueNote> = synchronized(lock) {
        loadLocked().values.sortedWith(
            compareByDescending<MosqueNote> { it.isFavorite }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.mosqueName }
        )
    }

    fun getFavorites(): List<MosqueNote> = synchronized(lock) {
        loadLocked().values
            .filter { it.isFavorite }
            .sortedWith(compareByDescending<MosqueNote> { it.updatedAtMs }.thenBy { it.mosqueName })
    }

    fun upsert(note: MosqueNote): MosqueNote {
        val normalizedKey = note.key.ifBlank { keyFor(note.lat, note.lon) }
        val cleaned = note.copy(
            key = normalizedKey,
            mosqueName = note.mosqueName.trim().ifBlank { normalizedKey },
            iqamahOffsetMin = JamaahCatchEvaluator.clampIqamahOffset(note.iqamahOffsetMin),
            customNote = note.customNote.trim(),
            updatedAtMs = if (note.updatedAtMs > 0L) note.updatedAtMs else System.currentTimeMillis()
        )
        synchronized(lock) {
            val map = loadLocked()
            map[normalizedKey] = cleaned
            persistLocked(map)
        }
        return cleaned
    }

    fun toggleFavorite(mosqueName: String, lat: Double, lon: Double): MosqueNote {
        val key = keyFor(lat, lon)
        val existing = get(key)
        val next = (existing ?: MosqueNote(
            key = key,
            mosqueName = mosqueName,
            lat = lat,
            lon = lon
        )).copy(
            mosqueName = mosqueName.trim().ifBlank { existing?.mosqueName.orEmpty() },
            isFavorite = !(existing?.isFavorite ?: false),
            updatedAtMs = System.currentTimeMillis()
        )
        return upsert(next)
    }

    fun remove(key: String) {
        synchronized(lock) {
            val map = loadLocked()
            if (map.remove(key) != null) {
                persistLocked(map)
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "sahl_maps_mosque_notes"
        private const val KEY_NOTES = "mosque_notes_v1"

        fun keyFor(lat: Double, lon: Double): String =
            String.format(Locale.US, "%.4f,%.4f", lat, lon)

        fun encodeJson(notes: List<MosqueNote>): String {
            val arr = JSONArray()
            for (n in notes) {
                arr.put(JSONObject().apply {
                    put("key", n.key)
                    put("mosqueName", n.mosqueName)
                    put("lat", n.lat)
                    put("lon", n.lon)
                    put("isFavorite", n.isFavorite)
                    put("hasWomenSection", n.hasWomenSection)
                    put("hasParking", n.hasParking)
                    put("hasWudu", n.hasWudu)
                    put("iqamahOffsetMin", JamaahCatchEvaluator.clampIqamahOffset(n.iqamahOffsetMin))
                    if (n.customNote.isNotEmpty()) put("customNote", n.customNote)
                    if (n.updatedAtMs > 0L) put("updatedAtMs", n.updatedAtMs)
                })
            }
            return arr.toString()
        }

        fun decodeJson(raw: String): List<MosqueNote> = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lon = obj.optDouble("lon", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val key = obj.optString("key", "").ifBlank { keyFor(lat, lon) }
                    val name = obj.optString("mosqueName", "").ifBlank { key }
                    add(
                        MosqueNote(
                            key = key,
                            mosqueName = name,
                            lat = lat,
                            lon = lon,
                            isFavorite = obj.optBoolean("isFavorite", false),
                            hasWomenSection = obj.optBoolean("hasWomenSection", false),
                            hasParking = obj.optBoolean("hasParking", false),
                            hasWudu = obj.optBoolean("hasWudu", false),
                            iqamahOffsetMin = JamaahCatchEvaluator.clampIqamahOffset(
                                obj.optInt("iqamahOffsetMin", JamaahCatchEvaluator.DEFAULT_IQAMAH_OFFSET_MIN)
                            ),
                            customNote = obj.optString("customNote", "").trim(),
                            updatedAtMs = obj.optLong("updatedAtMs", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
