package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class SavedPlacesStore(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE)
    private val searchIndex: SavedPlacesSearchIndex by lazy {
        SavedPlacesSearchIndex(appContext)
    }
    @Volatile private var searchIndexReady = false

    private val _placesRevision = MutableStateFlow(0L)
    val placesRevision: StateFlow<Long> = _placesRevision.asStateFlow()

    @Volatile var onLocalMutation: (() -> Unit)? = null
    @Volatile private var suppressMutationCallback = false

    private val storeLock = Any()
    @Volatile private var cachedHome: PlaceResult? = null
    @Volatile private var homeLoaded = false
    @Volatile private var cachedWork: PlaceResult? = null
    @Volatile private var workLoaded = false
    @Volatile private var cachedFavorites: List<PlaceResult>? = null
    @Volatile private var cachedRecents: List<PlaceResult>? = null

    var home: PlaceResult?
        get() = synchronized(storeLock) {
            if (!homeLoaded) {
                cachedHome = readPlace(KEY_HOME)
                homeLoaded = true
            }
            cachedHome
        }
        set(value) {
            synchronized(storeLock) {
                val now = System.currentTimeMillis()
                if (value == null) {
                    recordTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.DOC_HOME, now)
                    writePlace(KEY_HOME, null)
                    cachedHome = null
                } else {
                    val stamped = value.copy(updatedAt = if (value.updatedAt > 0L) value.updatedAt else now)
                    clearTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.DOC_HOME)
                    writePlace(KEY_HOME, stamped)
                    cachedHome = stamped
                }
                homeLoaded = true
            }
            bumpRevisionAndNotify()
        }

    var work: PlaceResult?
        get() = synchronized(storeLock) {
            if (!workLoaded) {
                cachedWork = readPlace(KEY_WORK)
                workLoaded = true
            }
            cachedWork
        }
        set(value) {
            synchronized(storeLock) {
                val now = System.currentTimeMillis()
                if (value == null) {
                    recordTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.DOC_WORK, now)
                    writePlace(KEY_WORK, null)
                    cachedWork = null
                } else {
                    val stamped = value.copy(updatedAt = if (value.updatedAt > 0L) value.updatedAt else now)
                    clearTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.DOC_WORK)
                    writePlace(KEY_WORK, stamped)
                    cachedWork = stamped
                }
                workLoaded = true
            }
            bumpRevisionAndNotify()
        }

    fun getFavorites(): List<PlaceResult> {
        cachedFavorites?.let { return it }
        return readList(KEY_FAVORITES).also { cachedFavorites = it }
    }

    fun getFavoritesByCategory(category: PlaceCategory?): List<PlaceResult> {
        val all = getFavorites()
        if (category == null) return all
        return all.filter { it.savedCategory == category }
    }

    fun getCustomCategories(): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (fav in getFavorites()) {
            val clean = fav.effectiveFavoriteCategory
            if (clean.isNotEmpty()) {
                val key = clean.lowercase(java.util.Locale.ROOT)
                seen.putIfAbsent(key, clean)
            }
        }
        return seen.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    fun getCustomCategoryCounts(): Map<String, Int> {
        val canonicalNames = LinkedHashMap<String, String>()
        val countsByLower = LinkedHashMap<String, Int>()
        for (fav in getFavorites()) {
            val clean = fav.effectiveFavoriteCategory
            if (clean.isNotEmpty()) {
                val key = clean.lowercase(java.util.Locale.ROOT)
                canonicalNames.putIfAbsent(key, clean)
                countsByLower[key] = (countsByLower[key] ?: 0) + 1
            }
        }
        val ordered = LinkedHashMap<String, Int>()
        canonicalNames.entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
            .forEach { (key, display) ->
                ordered[display] = countsByLower[key] ?: 0
            }
        return ordered
    }

    fun getFavoritesByCustomCategory(category: String?): List<PlaceResult> {
        val all = getFavorites()
        val target = category?.trim().orEmpty()
        if (target.isEmpty()) return all
        return all.filter { it.effectiveFavoriteCategory.equals(target, ignoreCase = true) }
    }

    /**
     * Renames a custom favorite category across all matching favorites and triggers
     * sync/revision notifications. Returns the number of updated places.
     */
    fun renameFavoriteCategory(oldName: String, newName: String): Int {
        val cleanOld = oldName.trim()
        val cleanNew = newName.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty()) return 0
        val now = System.currentTimeMillis()
        var changed = 0
        synchronized(storeLock) {
            val updated = getFavorites().map { fav ->
                if (fav.effectiveFavoriteCategory.equals(cleanOld, ignoreCase = true)) {
                    changed++
                    fav.copy(favoriteCategory = cleanNew, updatedAt = now)
                } else fav
            }
            if (changed > 0) {
                cachedFavorites = updated
                writeList(KEY_FAVORITES, updated)
            }
        }
        if (changed > 0) bumpRevisionAndNotify()
        return changed
    }

    /**
     * Deletes a custom favorite category. When [deletePlaces] is false (default), places
     * are moved back to uncategorized (`""`). When true, places in that category are removed.
     * Returns the number of affected places.
     */
    fun deleteFavoriteCategory(categoryName: String, deletePlaces: Boolean = false): Int {
        val target = categoryName.trim()
        if (target.isEmpty()) return 0
        val now = System.currentTimeMillis()
        var affected = 0
        synchronized(storeLock) {
            val current = getFavorites()
            val updated = if (deletePlaces) {
                val removed = current.filter { it.effectiveFavoriteCategory.equals(target, ignoreCase = true) }
                affected = removed.size
                if (removed.isNotEmpty()) {
                    val map = readTombstones(KEY_PLACE_TOMBSTONES).toMutableMap()
                    removed.forEach { map[CloudSyncEngine.favoriteDocId(it)] = now }
                    writeTombstones(KEY_PLACE_TOMBSTONES, map)
                }
                current.filterNot { it.effectiveFavoriteCategory.equals(target, ignoreCase = true) }
            } else {
                current.map { fav ->
                    if (fav.effectiveFavoriteCategory.equals(target, ignoreCase = true)) {
                        affected++
                        fav.copy(favoriteCategory = "", updatedAt = now)
                    } else fav
                }
            }
            if (affected > 0) {
                cachedFavorites = updated
                writeList(KEY_FAVORITES, updated)
            }
        }
        if (affected > 0) bumpRevisionAndNotify()
        return affected
    }

    /**
     * Exports all favorites as a valid RFC 7946 GeoJSON FeatureCollection string.
     */
    fun exportFavoritesToGeoJson(): String {
        val features = JSONArray()
        for (fav in getFavorites()) {
            val coords = JSONArray().apply {
                put(fav.point.lon)
                put(fav.point.lat)
            }
            val geometry = JSONObject().apply {
                put("type", "Point")
                put("coordinates", coords)
            }
            val props = JSONObject().apply {
                put("id", fav.id)
                put("name", fav.displayTitle)
                put("originalName", fav.name)
                if (fav.address.isNotBlank()) put("address", fav.address)
                put("category", fav.effectiveFavoriteCategory)
                put("savedCategory", fav.savedCategory.name)
                if (!fav.note.isNullOrBlank()) put("note", fav.note)
                if (!fav.phone.isNullOrBlank()) put("phone", fav.phone)
                if (!fav.website.isNullOrBlank()) put("website", fav.website)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", geometry)
                    put("properties", props)
                }
            )
        }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString(2)
    }

    /**
     * Exports Home, Work, Favorites, Recents, and Parked Car as a structured JSON backup string.
     */
    fun exportAllSavedPlacesJson(): String {
        val favArr = JSONArray().apply { getFavorites().forEach { put(toJson(it)) } }
        val recArr = JSONArray().apply { getRecents().forEach { put(toJson(it)) } }
        return JSONObject().apply {
            put("schemaVersion", 1)
            put("exportedAtMillis", System.currentTimeMillis())
            home?.let { put("home", toJson(it)) }
            work?.let { put("work", toJson(it)) }
            put("favorites", favArr)
            put("recents", recArr)
            parkedCar?.let { car ->
                put(
                    "parkedCar",
                    JSONObject().apply {
                        put("lat", car.point.lat)
                        put("lon", car.point.lon)
                        put("savedAtMillis", car.savedAtMillis)
                        put("address", car.address)
                        if (car.note.isNotBlank()) put("note", car.note)
                    }
                )
            }
        }.toString(2)
    }

    fun countByCategory(): Map<PlaceCategory, Int> {
        val counts = mutableMapOf<PlaceCategory, Int>()
        PlaceCategory.entries.forEach { counts[it] = 0 }
        getFavorites().forEach { place ->
            counts[place.savedCategory] = (counts[place.savedCategory] ?: 0) + 1
        }
        return counts
    }

    fun findFavorite(place: PlaceResult): PlaceResult? =
        getFavorites().firstOrNull { samePlace(it, place) }

    fun isFavorite(place: PlaceResult): Boolean =
        findFavorite(place) != null

    fun saveOrUpdateFavorite(
        place: PlaceResult,
        customName: String? = place.customName,
        category: PlaceCategory = place.savedCategory,
        note: String? = place.note,
        favoriteCategory: String = place.favoriteCategory
    ): PlaceResult {
        val cleanedCustomName = customName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanedNote = note?.trim()?.takeIf { it.isNotEmpty() }
        val cleanedFavCategory = favoriteCategory.trim()
        val existing = findFavorite(place)
        val now = System.currentTimeMillis()
        val enriched = synchronized(storeLock) {
            val remaining = getFavorites().filterNot { samePlace(it, place) }
            val e = place.copy(
                customName = cleanedCustomName,
                savedCategory = category,
                favoriteCategory = cleanedFavCategory,
                note = cleanedNote,
                visitCount = maxOf(place.visitCount, existing?.visitCount ?: 0),
                lastVisitedAt = maxOf(place.lastVisitedAt, existing?.lastVisitedAt ?: 0L),
                updatedAt = now
            )
            val updated = buildList {
                add(e)
                addAll(remaining.take(MAX_FAVORITES - 1))
            }
            clearTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.favoriteDocId(e))
            existing?.let { clearTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.favoriteDocId(it)) }
            cachedFavorites = updated
            writeList(KEY_FAVORITES, updated)
            e
        }
        bumpRevisionAndNotify()
        return enriched
    }

    data class ImportMergeResult(
        val importedCount: Int,
        val skippedDuplicates: Int,
        val categoriesImported: Set<String>
    )

    /**
     * Non-destructively merges imported favorites into local storage.
     * Existing Favorites, Home, and Work always win on duplicates (matching placeId/CID,
     * same normalized name within ~100 m, or identical pin coordinates).
     */
    fun addImportedFavorites(candidates: List<PlaceResult>): ImportMergeResult {
        if (candidates.isEmpty()) return ImportMergeResult(0, 0, emptySet())
        val existingHome = home
        val existingWork = work
        val existingFavorites = getFavorites()
        val accepted = ArrayList<PlaceResult>()
        val categoriesImported = LinkedHashSet<String>()
        var skipped = 0
        val baseNow = System.currentTimeMillis()

        val allExisting = ArrayList<PlaceResult>(existingFavorites.size + 2).apply {
            existingHome?.let { add(it) }
            existingWork?.let { add(it) }
            addAll(existingFavorites)
        }

        for ((idx, raw) in candidates.withIndex()) {
            if (!isValidCoordinate(raw.point) || raw.displayTitle.isBlank()) continue
            val isDupOfPinned = (existingHome != null && isImportDuplicate(existingHome, raw, pinnedSlot = true)) ||
                (existingWork != null && isImportDuplicate(existingWork, raw, pinnedSlot = true))
            val isDupOfSaved = !isDupOfPinned && (
                existingFavorites.any { isImportDuplicate(it, raw, pinnedSlot = false) } ||
                    accepted.any { isImportDuplicate(it, raw, pinnedSlot = false) }
                )
            if (isDupOfPinned || isDupOfSaved) {
                skipped++
                continue
            }
            val cleanedCategory = raw.favoriteCategory.trim()
            val cleanedNote = raw.note?.trim()?.takeIf { it.isNotEmpty() }
            val cleanedCustom = raw.customName?.trim()?.takeIf { it.isNotEmpty() }
            val stamped = raw.copy(
                customName = cleanedCustom,
                favoriteCategory = cleanedCategory,
                note = cleanedNote,
                updatedAt = if (raw.updatedAt > 0L) raw.updatedAt else (baseNow + idx)
            )
            accepted.add(stamped)
            if (cleanedCategory.isNotEmpty()) categoriesImported.add(cleanedCategory)
        }

        if (accepted.isEmpty()) {
            return ImportMergeResult(0, skipped, emptySet())
        }

        // Preserve all existing favorites first, then append newly imported ones up to MAX_FAVORITES.
        val updated = buildList {
            addAll(existingFavorites)
            addAll(accepted)
        }.take(MAX_FAVORITES)
        val actuallyAdded = (updated.size - existingFavorites.size).coerceAtLeast(0)

        val tombstoneMap = readTombstones(KEY_PLACE_TOMBSTONES).toMutableMap()
        var tombstonesChanged = false
        for (item in accepted) {
            if (tombstoneMap.remove(CloudSyncEngine.favoriteDocId(item)) != null) {
                tombstonesChanged = true
            }
        }
        if (tombstonesChanged) {
            writeTombstones(KEY_PLACE_TOMBSTONES, tombstoneMap)
        }

        cachedFavorites = updated
        writeList(KEY_FAVORITES, updated)
        bumpRevisionAndNotify()
        return ImportMergeResult(
            importedCount = actuallyAdded,
            skippedDuplicates = skipped,
            categoriesImported = categoriesImported
        )
    }

    fun removeFavorite(place: PlaceResult) {
        val current = getFavorites()
        val removed = current.filter { samePlace(it, place) }
        val updated = current.filterNot { samePlace(it, place) }
        val now = System.currentTimeMillis()
        if (removed.isNotEmpty()) {
            removed.forEach { recordTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.favoriteDocId(it), now) }
        } else {
            recordTombstone(KEY_PLACE_TOMBSTONES, CloudSyncEngine.favoriteDocId(place), now)
        }
        cachedFavorites = updated
        writeList(KEY_FAVORITES, updated)
        bumpRevisionAndNotify()
    }

    fun toggleFavorite(place: PlaceResult): Boolean {
        val exists = isFavorite(place)
        if (exists) {
            removeFavorite(place)
            return false
        }
        saveOrUpdateFavorite(place)
        return true
    }

    fun getRecents(): List<PlaceResult> {
        cachedRecents?.let { return it }
        return readList(KEY_RECENTS).also { cachedRecents = it }
    }

    fun addRecent(place: PlaceResult, nowMillis: Long = System.currentTimeMillis()) {
        if (place.id == "parked_car") return
        val currentRecents = getRecents()
        val prev = currentRecents.firstOrNull { samePlace(it, place) }
        val entry = place.copy(
            customName = place.customName ?: prev?.customName,
            savedCategory = if (prev != null && place.savedCategory == PlaceCategory.FAVORITES) {
                prev.savedCategory
            } else {
                place.savedCategory
            },
            note = place.note ?: prev?.note,
            visitCount = (prev?.visitCount ?: place.visitCount) + 1,
            lastVisitedAt = nowMillis,
            updatedAt = nowMillis
        )
        val updated = buildList {
            add(entry)
            currentRecents
                .filterNot { samePlace(it, place) }
                .take(MAX_RECENTS - 1)
                .forEach { add(it) }
        }
        clearTombstone(KEY_RECENT_TOMBSTONES, CloudSyncEngine.recentDocId(entry))
        prev?.let { clearTombstone(KEY_RECENT_TOMBSTONES, CloudSyncEngine.recentDocId(it)) }
        cachedRecents = updated
        writeList(KEY_RECENTS, updated)
        bumpRevisionAndNotify()
    }

    fun removeRecent(place: PlaceResult) {
        val current = getRecents()
        val removed = current.filter { samePlace(it, place) }
        val updated = current.filterNot { samePlace(it, place) }
        val now = System.currentTimeMillis()
        if (removed.isNotEmpty()) {
            removed.forEach { recordTombstone(KEY_RECENT_TOMBSTONES, CloudSyncEngine.recentDocId(it), now) }
        } else {
            recordTombstone(KEY_RECENT_TOMBSTONES, CloudSyncEngine.recentDocId(place), now)
        }
        cachedRecents = updated
        writeList(KEY_RECENTS, updated)
        bumpRevisionAndNotify()
    }

    /** Clears only recent navigation/search history; never deletes saved favorites, Home, or Work. */
    fun clearHistory() {
        clearRecents()
    }

    fun clearRecents() {
        val existing = getRecents()
        val now = System.currentTimeMillis()
        if (existing.isNotEmpty()) {
            val map = readTombstones(KEY_RECENT_TOMBSTONES).toMutableMap()
            existing.forEach { map[CloudSyncEngine.recentDocId(it)] = now }
            writeTombstones(KEY_RECENT_TOMBSTONES, map)
        }
        cachedRecents = emptyList()
        prefs.edit().remove(KEY_RECENTS).apply()
        bumpRevisionAndNotify()
    }

    fun getPlaceTombstones(): Map<String, Long> = readTombstones(KEY_PLACE_TOMBSTONES)

    fun getRecentTombstones(): Map<String, Long> = readTombstones(KEY_RECENT_TOMBSTONES)

    /**
     * Atomically applies merged cloud state without triggering [onLocalMutation] echo pushes.
     * Always increments [placesRevision] so Phone UI and started Android Auto screens refresh.
     */
    fun applySyncedState(
        home: PlaceResult?,
        work: PlaceResult?,
        favorites: List<PlaceResult>,
        recents: List<PlaceResult>,
        placeTombstones: Map<String, Long>,
        recentTombstones: Map<String, Long>
    ) {
        synchronized(storeLock) {
            suppressMutationCallback = true
            try {
                val editor = prefs.edit()
                if (home == null) editor.remove(KEY_HOME) else editor.putString(KEY_HOME, toJson(home).toString())
                if (work == null) editor.remove(KEY_WORK) else editor.putString(KEY_WORK, toJson(work).toString())
                val favArr = JSONArray().apply { favorites.forEach { put(toJson(it)) } }
                val recArr = JSONArray().apply { recents.forEach { put(toJson(it)) } }
                editor.putString(KEY_FAVORITES, favArr.toString())
                editor.putString(KEY_RECENTS, recArr.toString())
                editor.putString(KEY_PLACE_TOMBSTONES, tombstonesToJson(placeTombstones))
                editor.putString(KEY_RECENT_TOMBSTONES, tombstonesToJson(recentTombstones))
                editor.apply()
                cachedHome = home
                homeLoaded = true
                cachedWork = work
                workLoaded = true
                cachedFavorites = favorites
                cachedRecents = recents
                searchIndexReady = false
                _placesRevision.value = _placesRevision.value + 1L
            } finally {
                suppressMutationCallback = false
            }
        }
        rebuildSearchIndex()
    }

    fun searchPlaces(query: String, limit: Int = 20): List<PlaceResult> {
        val normQuery = SearchCoordinateHelper.normalizePlaceName(query)
        if (normQuery.length < 2) return emptyList()
        val entries = synchronized(storeLock) {
            val all = buildIndexedEntries()
            if (!searchIndexReady) {
                runCatching { searchIndex.replaceAll(all) }
                searchIndexReady = true
            }
            all
        }
        if (entries.isEmpty()) return emptyList()
        val byKey = entries.associateBy({ it.docKey }, { it.place })
        val matchedKeys = runCatching { searchIndex.searchDocKeys(query, limit) }.getOrNull()
            ?: return emptyList()
        val seenIds = HashSet<String>()
        val results = ArrayList<PlaceResult>(matchedKeys.size)
        for (key in matchedKeys) {
            val place = byKey[key] ?: continue
            if (place.id.isBlank() || seenIds.add(place.id)) {
                results.add(place)
            }
        }
        return results
    }

    private fun buildIndexedEntries(): List<SavedPlacesSearchIndex.Entry> {
        val entries = ArrayList<SavedPlacesSearchIndex.Entry>()
        home?.let { entries.add(SavedPlacesSearchIndex.Entry("home", it)) }
        work?.let { entries.add(SavedPlacesSearchIndex.Entry("work", it)) }
        getFavorites().forEachIndexed { i, p ->
            entries.add(SavedPlacesSearchIndex.Entry("fav:$i:${p.id}", p))
        }
        getRecents().forEachIndexed { i, p ->
            entries.add(SavedPlacesSearchIndex.Entry("rec:$i:${p.id}", p))
        }
        return entries
    }

    private fun rebuildSearchIndex() {
        val entries = synchronized(storeLock) { buildIndexedEntries() }
        runCatching {
            searchIndex.replaceAll(entries)
            searchIndexReady = true
        }.onFailure {
            searchIndexReady = false
        }
    }

    private fun bumpRevisionAndNotify() {
        rebuildSearchIndex()
        _placesRevision.value = _placesRevision.value + 1L
        if (!suppressMutationCallback) {
            onLocalMutation?.invoke()
        }
    }

    private fun readTombstones(key: String): Map<String, Long> {
        val raw = prefs.getString(key, null) ?: return emptyMap()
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

    private fun tombstonesToJson(map: Map<String, Long>): String {
        val obj = JSONObject()
        // Keep the most recent tombstones bounded to avoid unbounded SharedPreferences growth
        map.entries
            .filter { it.key.isNotBlank() && it.value > 0L }
            .sortedByDescending { it.value }
            .take(MAX_TOMBSTONES)
            .forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun writeTombstones(key: String, map: Map<String, Long>) {
        prefs.edit().putString(key, tombstonesToJson(map)).apply()
    }

    private fun recordTombstone(key: String, docId: String, deletedAtMs: Long) {
        if (docId.isBlank()) return
        val map = readTombstones(key).toMutableMap()
        map[docId] = deletedAtMs.coerceAtLeast(1L)
        writeTombstones(key, map)
    }

    private fun clearTombstone(key: String, docId: String) {
        if (docId.isBlank()) return
        val map = readTombstones(key).toMutableMap()
        if (map.remove(docId) != null) {
            writeTombstones(key, map)
        }
    }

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
        if (!p.customName.isNullOrBlank()) put("customName", p.customName)
        put("savedCategory", p.savedCategory.name)
        if (p.favoriteCategory.isNotBlank()) put("favoriteCategory", p.favoriteCategory.trim())
        if (!p.note.isNullOrBlank()) put("note", p.note)
        if (p.visitCount > 0) put("visitCount", p.visitCount)
        if (p.lastVisitedAt > 0L) put("lastVisitedAt", p.lastVisitedAt)
        if (p.updatedAt > 0L) put("updatedAt", p.updatedAt)
    }

    private fun parsePlace(obj: JSONObject): PlaceResult? {
        val name = obj.optString("name").ifBlank { return null }
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val rawSavedCat = obj.optString("savedCategory", "")
        val savedCategory = PlaceCategory.entries.firstOrNull { it.name == rawSavedCat }
            ?: PlaceCategory.FAVORITES
        return PlaceResult(
            id = obj.optString("id", "$lat,$lon"),
            name = name,
            address = obj.optString("address", ""),
            point = GeoPoint(lat, lon),
            category = obj.optString("category").ifBlank { null },
            phone = obj.optString("phone").ifBlank { null },
            website = obj.optString("website").ifBlank { null },
            brand = obj.optString("brand").ifBlank { null },
            customName = obj.optString("customName").ifBlank { null },
            savedCategory = savedCategory,
            favoriteCategory = obj.optString("favoriteCategory", "").trim(),
            note = obj.optString("note").ifBlank { null },
            visitCount = obj.optInt("visitCount", 0).coerceAtLeast(0),
            lastVisitedAt = obj.optLong("lastVisitedAt", 0L).coerceAtLeast(0L),
            updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(0L)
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
                else ParkedCar(
                    point = GeoPoint(lat, lon),
                    savedAtMillis = ts,
                    address = obj.optString("address", ""),
                    note = obj.optString("note", "")
                )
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
                    if (value.note.isNotBlank()) put("note", value.note.trim())
                }
                prefs.edit().putString(KEY_PARKED_CAR, obj.toString()).apply()
            }
        }

    companion object {
        private const val KEY_HOME = "home"
        private const val KEY_WORK = "work"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_RECENTS = "recents"
        private const val KEY_PLACE_TOMBSTONES = "place_tombstones"
        private const val KEY_RECENT_TOMBSTONES = "recent_tombstones"
        private const val KEY_PARKED_CAR = "parked_car"
        private const val MAX_RECENTS = 20
        private const val MAX_FAVORITES = 500
        private const val MAX_TOMBSTONES = 200
        private const val IMPORT_DEDUP_NAME_RADIUS_M = 100.0
        private const val IMPORT_DEDUP_EXACT_PIN_RADIUS_M = 30.0

        private fun isValidCoordinate(p: GeoPoint): Boolean =
            p.lat.isFinite() && p.lon.isFinite() &&
                p.lat in -90.0..90.0 && p.lon in -180.0..180.0 &&
                !(p.lat == 0.0 && p.lon == 0.0)

        internal fun samePlace(a: PlaceResult, b: PlaceResult): Boolean {
            if (a.id == b.id && a.id.isNotBlank()) return true
            val normA = a.name.trim().lowercase(java.util.Locale.ROOT)
            val normB = b.name.trim().lowercase(java.util.Locale.ROOT)
            val distM = com.sahl.maps.nav.GeoMath.distanceMeters(a.point, b.point)
            // Only treat same-named places as identical when they are actually at the same location (~35m)
            return normA.isNotEmpty() && normA == normB && distM <= 35.0
        }

        internal fun isImportDuplicate(
            existing: PlaceResult,
            candidate: PlaceResult,
            pinnedSlot: Boolean
        ): Boolean {
            if (existing.id.isNotBlank() && candidate.id.isNotBlank() &&
                existing.id.equals(candidate.id, ignoreCase = true)
            ) {
                return true
            }
            val distM = com.sahl.maps.nav.GeoMath.distanceMeters(existing.point, candidate.point)
            if (!distM.isFinite()) return false
            if (pinnedSlot && distM <= IMPORT_DEDUP_NAME_RADIUS_M) return true
            if (distM <= IMPORT_DEDUP_EXACT_PIN_RADIUS_M) return true
            if (distM <= IMPORT_DEDUP_NAME_RADIUS_M) {
                val existingNames = listOf(existing.name, existing.displayTitle)
                    .map { SearchCoordinateHelper.normalizePlaceName(it) }
                    .filter { it.isNotEmpty() }
                val candidateNames = listOf(candidate.name, candidate.displayTitle)
                    .map { SearchCoordinateHelper.normalizePlaceName(it) }
                    .filter { it.isNotEmpty() }
                if (existingNames.any { en -> candidateNames.any { cn -> en == cn } }) {
                    return true
                }
            }
            return false
        }

        internal fun filterExcludingHomeAndWork(
            places: List<PlaceResult>,
            home: PlaceResult?,
            work: PlaceResult?
        ): List<PlaceResult> {
            if (home == null && work == null) return places
            return places.filterNot { place ->
                (home != null && samePlace(place, home)) ||
                    (work != null && samePlace(place, work))
            }
        }
    }
}
