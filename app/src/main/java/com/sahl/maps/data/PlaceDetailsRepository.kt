package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

enum class PlaceDetailsSource {
    GOOGLE_PLACES,
    OPENSTREETMAP,
    LOCAL_POI
}

data class PlaceReview(
    val authorName: String,
    val rating: Double,
    val relativeTime: String,
    val text: String
)

data class PlaceDetails(
    val id: String,
    val name: String,
    val category: String? = null,
    val formattedAddress: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val isOpenNow: Boolean? = null,
    val todayHours: String? = null,
    val weekdayDescriptions: List<String> = emptyList(),
    val rawOpeningHours: String? = null,
    val rating: Double? = null,
    val userRatingCount: Int? = null,
    val reviews: List<PlaceReview> = emptyList(),
    val lat: Double,
    val lon: Double,
    val source: PlaceDetailsSource = PlaceDetailsSource.LOCAL_POI,
    val fetchedAtMs: Long = 0L
) {
    fun toPlaceResult(): PlaceResult = PlaceResult(
        id = id,
        name = name,
        address = formattedAddress.orEmpty().ifBlank {
            String.format(Locale.US, "%.5f, %.5f", lat, lon)
        },
        point = GeoPoint(lat, lon),
        category = category,
        phone = phone,
        website = website
    )
}

data class HttpResponseData(
    val code: Int,
    val body: String
)

interface PlaceDetailsHttpClient {
    fun post(
        url: String,
        body: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 8_000
    ): HttpResponseData
}

class DefaultPlaceDetailsHttpClient : PlaceDetailsHttpClient {
    override fun post(
        url: String,
        body: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpResponseData {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            for ((k, v) in headers) {
                setRequestProperty(k, v)
            }
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body)
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            }.orEmpty()
            HttpResponseData(code, text)
        } finally {
            conn.disconnect()
        }
    }
}

interface PlaceDetailsCache {
    fun get(key: String, nowMs: Long): PlaceDetails?
    fun put(key: String, details: PlaceDetails, nowMs: Long)
}

class InMemoryPlaceDetailsCache(
    private val ttlMs: Long = PlaceDetailsRepository.CACHE_TTL_MS,
    private val maxEntries: Int = PlaceDetailsRepository.MAX_CACHE_ENTRIES
) : PlaceDetailsCache {
    private val map = object : LinkedHashMap<String, PlaceDetails>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaceDetails>?): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    override fun get(key: String, nowMs: Long): PlaceDetails? {
        val entry = map[key] ?: return null
        if (nowMs - entry.fetchedAtMs >= ttlMs) {
            map.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    override fun put(key: String, details: PlaceDetails, nowMs: Long) {
        map[key] = details.copy(fetchedAtMs = if (details.fetchedAtMs > 0L) details.fetchedAtMs else nowMs)
    }
}

/**
 * Lightweight two-tier (in-memory + SharedPreferences JSON LRU) cache with a 24-hour TTL.
 */
class PrefsPlaceDetailsCache(
    context: Context,
    private val ttlMs: Long = PlaceDetailsRepository.CACHE_TTL_MS,
    private val maxEntries: Int = PlaceDetailsRepository.MAX_CACHE_ENTRIES
) : PlaceDetailsCache {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val memory = InMemoryPlaceDetailsCache(ttlMs, maxEntries)
    @Volatile
    private var loaded = false

    @Synchronized
    private fun ensureLoaded(nowMs: Long) {
        if (loaded) return
        loaded = true
        val raw = prefs.getString(KEY_ENTRIES, null).orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("k", "").takeIf { it.isNotEmpty() } ?: continue
                val dObj = obj.optJSONObject("d") ?: continue
                val details = PlaceDetailsRepository.deserializeDetails(dObj) ?: continue
                if (nowMs - details.fetchedAtMs < ttlMs) {
                    memory.put(key, details, nowMs)
                }
            }
        }
    }

    @Synchronized
    override fun get(key: String, nowMs: Long): PlaceDetails? {
        ensureLoaded(nowMs)
        return memory.get(key, nowMs)
    }

    @Synchronized
    override fun put(key: String, details: PlaceDetails, nowMs: Long) {
        ensureLoaded(nowMs)
        val stamped = details.copy(fetchedAtMs = if (details.fetchedAtMs > 0L) details.fetchedAtMs else nowMs)
        memory.put(key, stamped, nowMs)
        runCatching {
            val raw = prefs.getString(KEY_ENTRIES, null).orEmpty()
            val list = mutableListOf<Pair<String, JSONObject>>()
            if (raw.isNotBlank()) {
                val existing = JSONArray(raw)
                for (i in 0 until existing.length()) {
                    val item = existing.optJSONObject(i) ?: continue
                    val k = item.optString("k", "")
                    val d = item.optJSONObject("d") ?: continue
                    val ts = d.optLong("fetchedAtMs", 0L)
                    if (k.isNotEmpty() && k != key && nowMs - ts < ttlMs) {
                        list.add(k to d)
                    }
                }
            }
            list.add(key to PlaceDetailsRepository.serializeDetails(stamped))
            val trimmed = if (list.size > maxEntries) list.takeLast(maxEntries) else list
            val out = JSONArray()
            for ((k, d) in trimmed) {
                out.put(JSONObject().put("k", k).put("d", d))
            }
            prefs.edit().putString(KEY_ENTRIES, out.toString()).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "sahl_place_details_cache"
        private const val KEY_ENTRIES = "entries_json"
    }
}

/**
 * Quota-safe hybrid place details repository.
 *
 * - Primary: Google Places API (New) `places:searchText` with strict `X-Goog-FieldMask`
 *   (only when an API key is configured, not in simulation mode, and not in cooldown).
 * - Fallback: Free OpenStreetMap Overpass API (`around:60,lat,lng`).
 * - Cache: 24-hour local LRU cache keyed by ~30m rounded coordinates + normalized name.
 * - Strictly invoked ONLY on explicit user tap (never on pan/zoom).
 */
class PlaceDetailsRepository(
    private val cache: PlaceDetailsCache = InMemoryPlaceDetailsCache(),
    private val httpClient: PlaceDetailsHttpClient = DefaultPlaceDetailsHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val androidPackageName: String? = null,
    private val androidCertSha1: String? = null
) {
    @Volatile
    private var googleCooldownUntilMs: Long = 0L

    fun isGoogleInCooldown(nowMs: Long = clockMs()): Boolean = nowMs < googleCooldownUntilMs

    suspend fun fetchDetails(
        poiName: String,
        lat: Double,
        lon: Double,
        categoryHint: String? = null,
        languageCode: String = "en",
        googleApiKey: String = "",
        isSimulating: Boolean = false
    ): PlaceDetails = withContext(Dispatchers.IO) {
        val nowMs = clockMs()
        val lang = if (languageCode.lowercase(Locale.ROOT).startsWith("ar")) "ar" else "en"
        val key = buildCacheKey(poiName, lat, lon, lang)

        cache.get(key, nowMs)?.let { return@withContext it }

        val fallbackLocal = PlaceDetails(
            id = "local:$key",
            name = poiName,
            category = categoryHint,
            lat = lat,
            lon = lon,
            source = PlaceDetailsSource.LOCAL_POI,
            fetchedAtMs = nowMs
        )

        // Strict guard: NEVER call Google Places API during simulation mode.
        val cleanKey = googleApiKey.trim()
        if (!isSimulating && cleanKey.isNotEmpty() && !isGoogleInCooldown(nowMs)) {
            val googleOutcome = runCatching {
                callGooglePlacesNew(
                    poiName = poiName,
                    lat = lat,
                    lon = lon,
                    languageCode = lang,
                    apiKey = cleanKey,
                    nowMs = nowMs
                )
            }
            val outcome = googleOutcome.getOrNull()
            if (outcome != null) {
                when (outcome) {
                    is GoogleCallResult.Success -> {
                        cache.put(key, outcome.details, nowMs)
                        return@withContext outcome.details
                    }
                    is GoogleCallResult.Cooldown -> {
                        googleCooldownUntilMs = nowMs + outcome.durationMs
                    }
                    GoogleCallResult.Empty -> Unit
                }
            }
        }

        // Silent automatic fallback to free OpenStreetMap Overpass API
        val osmDetails = runCatching {
            callOverpassFallback(
                poiName = poiName,
                lat = lat,
                lon = lon,
                preferArabic = lang == "ar",
                categoryHint = categoryHint,
                nowMs = nowMs
            )
        }.getOrNull()

        if (osmDetails != null) {
            cache.put(key, osmDetails, nowMs)
            return@withContext osmDetails
        }

        fallbackLocal
    }

    private sealed class GoogleCallResult {
        data class Success(val details: PlaceDetails) : GoogleCallResult()
        data class Cooldown(val durationMs: Long) : GoogleCallResult()
        data object Empty : GoogleCallResult()
    }

    private fun callGooglePlacesNew(
        poiName: String,
        lat: Double,
        lon: Double,
        languageCode: String,
        apiKey: String,
        nowMs: Long
    ): GoogleCallResult {
        val requestJson = buildGoogleSearchTextRequest(poiName, lat, lon, languageCode)
        val headers = buildMap {
            put("Content-Type", "application/json; charset=UTF-8")
            put("Accept", "application/json")
            put("X-Goog-Api-Key", apiKey)
            put("X-Goog-FieldMask", GOOGLE_FIELD_MASK)
            if (!androidPackageName.isNullOrBlank()) {
                put("X-Android-Package", androidPackageName)
            }
            if (!androidCertSha1.isNullOrBlank()) {
                put("X-Android-Cert", androidCertSha1)
            }
        }
        val response = httpClient.post(GOOGLE_SEARCH_TEXT_URL, requestJson, headers)
        if (response.code == 429 || response.body.contains("RESOURCE_EXHAUSTED", ignoreCase = true)) {
            return GoogleCallResult.Cooldown(COOLDOWN_RATE_LIMIT_MS)
        }
        if (response.code == 403 || response.code == 401) {
            return GoogleCallResult.Cooldown(COOLDOWN_AUTH_MS)
        }
        if (response.code !in 200..299) {
            return GoogleCallResult.Empty
        }
        val parsed = parseGooglePlacesResponse(response.body, fallbackName = poiName, fallbackLat = lat, fallbackLon = lon, nowMs = nowMs)
            ?: return GoogleCallResult.Empty
        return GoogleCallResult.Success(parsed)
    }

    private fun callOverpassFallback(
        poiName: String,
        lat: Double,
        lon: Double,
        preferArabic: Boolean,
        categoryHint: String?,
        nowMs: Long
    ): PlaceDetails? {
        val query = buildOverpassQuery(lat, lon)
        val formBody = "data=" + URLEncoder.encode(query, "UTF-8")
        val headers = mapOf(
            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
            "Accept" to "application/json",
            "User-Agent" to "SahlMaps/2.48 (Android)"
        )
        val response = httpClient.post(OVERPASS_URL, formBody, headers, connectTimeoutMs = 6_000, readTimeoutMs = 9_000)
        if (response.code !in 200..299) return null
        return parseOverpassResponse(
            jsonBody = response.body,
            poiName = poiName,
            targetLat = lat,
            targetLon = lon,
            preferArabic = preferArabic,
            categoryHint = categoryHint,
            nowMs = nowMs
        )
    }

    companion object {
        const val GOOGLE_SEARCH_TEXT_URL = "https://places.googleapis.com/v1/places:searchText"
        const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"

        const val GOOGLE_FIELD_MASK =
            "places.id,places.displayName,places.primaryTypeDisplayName," +
                "places.formattedAddress,places.internationalPhoneNumber," +
                "places.websiteUri,places.currentOpeningHours," +
                "places.regularOpeningHours,places.rating,places.userRatingCount,places.reviews"

        const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        const val MAX_CACHE_ENTRIES = 80
        const val COOLDOWN_RATE_LIMIT_MS = 15L * 60L * 1000L
        const val COOLDOWN_AUTH_MS = 60L * 60L * 1000L
        const val MAX_REVIEWS = 4

        /**
         * ~30m grid cell size in degrees of latitude (0.00027 deg ≈ 30.0m).
         */
        private const val GRID_STEP_DEG = 0.00027

        fun buildCacheKey(poiName: String, lat: Double, lon: Double, languageCode: String = "en"): String {
            val latBucket = (lat / GRID_STEP_DEG).roundToLong()
            val lonBucket = (lon / GRID_STEP_DEG).roundToLong()
            val normalizedName = normalizeName(poiName)
            val lang = if (languageCode.lowercase(Locale.ROOT).startsWith("ar")) "ar" else "en"
            return "$lang:$latBucket:$lonBucket:$normalizedName"
        }

        fun normalizeName(name: String): String =
            name.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")

        fun buildGoogleSearchTextRequest(
            poiName: String,
            lat: Double,
            lon: Double,
            languageCode: String
        ): String {
            val center = JSONObject()
                .put("latitude", lat)
                .put("longitude", lon)
            val circle = JSONObject()
                .put("center", center)
                .put("radius", 100.0)
            val bias = JSONObject().put("circle", circle)
            return JSONObject()
                .put("textQuery", poiName)
                .put("locationBias", bias)
                .put("maxResultCount", 1)
                .put("languageCode", languageCode)
                .toString()
        }

        fun buildOverpassQuery(lat: Double, lon: Double, radiusMeters: Int = 60): String {
            val latStr = String.format(Locale.US, "%.6f", lat)
            val lonStr = String.format(Locale.US, "%.6f", lon)
            return "[out:json][timeout:10];" +
                "(node(around:$radiusMeters,$latStr,$lonStr);" +
                "way(around:$radiusMeters,$latStr,$lonStr););" +
                "out tags center 15;"
        }

        fun parseGooglePlacesResponse(
            jsonBody: String,
            fallbackName: String,
            fallbackLat: Double,
            fallbackLon: Double,
            nowMs: Long = System.currentTimeMillis()
        ): PlaceDetails? {
            if (jsonBody.isBlank()) return null
            val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
            val places = root.optJSONArray("places") ?: return null
            if (places.length() == 0) return null
            val place = places.optJSONObject(0) ?: return null

            val id = place.optString("id", "").trim().ifEmpty {
                "google:${String.format(Locale.US, "%.5f,%.5f", fallbackLat, fallbackLon)}"
            }
            val displayName = place.optJSONObject("displayName")
                ?.optString("text", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: fallbackName
            val category = place.optJSONObject("primaryTypeDisplayName")
                ?.optString("text", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val address = place.optString("formattedAddress", "").trim().takeIf { it.isNotEmpty() }
            val phone = place.optString("internationalPhoneNumber", "").trim().takeIf { it.isNotEmpty() }
            val website = place.optString("websiteUri", "").trim().takeIf { it.isNotEmpty() }

            val currentHours = place.optJSONObject("currentOpeningHours")
            val regularHours = place.optJSONObject("regularOpeningHours")

            val isOpenNow = when {
                currentHours != null && currentHours.has("openNow") -> currentHours.optBoolean("openNow")
                regularHours != null && regularHours.has("openNow") -> regularHours.optBoolean("openNow")
                else -> null
            }

            val weekdayArray = regularHours?.optJSONArray("weekdayDescriptions")
                ?: currentHours?.optJSONArray("weekdayDescriptions")
            val weekdayDescriptions = buildList {
                if (weekdayArray != null) {
                    for (i in 0 until weekdayArray.length()) {
                        val line = weekdayArray.optString(i, "").trim()
                        if (line.isNotEmpty()) add(line)
                    }
                }
            }

            val todayHours = pickTodayDescription(weekdayDescriptions, nowMs)

            val rating = if (place.has("rating") && !place.isNull("rating")) {
                place.optDouble("rating").takeIf { it.isFinite() && it > 0.0 }
            } else null
            val reviewCount = if (place.has("userRatingCount") && !place.isNull("userRatingCount")) {
                place.optInt("userRatingCount").takeIf { it >= 0 }
            } else null

            val reviewsArr = place.optJSONArray("reviews")
            val reviews = buildList {
                if (reviewsArr != null) {
                    val count = minOf(reviewsArr.length(), MAX_REVIEWS)
                    for (i in 0 until count) {
                        val r = reviewsArr.optJSONObject(i) ?: continue
                        val author = r.optJSONObject("authorAttribution")
                            ?.optString("displayName", "")
                            ?.trim()
                            .orEmpty()
                        val rRating = r.optDouble("rating", 0.0).takeIf { it.isFinite() } ?: 0.0
                        val relTime = r.optString("relativePublishTimeDescription", "").trim()
                        val text = r.optJSONObject("text")
                            ?.optString("text", "")
                            ?.trim()
                            ?: r.optJSONObject("originalText")
                                ?.optString("text", "")
                                ?.trim()
                                .orEmpty()
                        if (author.isNotEmpty() || text.isNotEmpty()) {
                            add(PlaceReview(authorName = author, rating = rRating, relativeTime = relTime, text = text))
                        }
                    }
                }
            }

            return PlaceDetails(
                id = id,
                name = displayName,
                category = category,
                formattedAddress = address,
                phone = phone,
                website = website,
                isOpenNow = isOpenNow,
                todayHours = todayHours,
                weekdayDescriptions = weekdayDescriptions,
                rating = rating,
                userRatingCount = reviewCount,
                reviews = reviews,
                lat = fallbackLat,
                lon = fallbackLon,
                source = PlaceDetailsSource.GOOGLE_PLACES,
                fetchedAtMs = nowMs
            )
        }

        private fun pickTodayDescription(descriptions: List<String>, nowMs: Long): String? {
            if (descriptions.isEmpty()) return null
            // Google's weekdayDescriptions starts on Monday (index 0) ... Sunday (index 6)
            val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
            val idx = when (cal.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> 0
                Calendar.TUESDAY -> 1
                Calendar.WEDNESDAY -> 2
                Calendar.THURSDAY -> 3
                Calendar.FRIDAY -> 4
                Calendar.SATURDAY -> 5
                Calendar.SUNDAY -> 6
                else -> 0
            }
            return descriptions.getOrNull(idx) ?: descriptions.firstOrNull()
        }

        fun parseOverpassResponse(
            jsonBody: String,
            poiName: String,
            targetLat: Double,
            targetLon: Double,
            preferArabic: Boolean,
            categoryHint: String? = null,
            nowMs: Long = System.currentTimeMillis()
        ): PlaceDetails? {
            if (jsonBody.isBlank()) return null
            val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
            val elements = root.optJSONArray("elements") ?: return null
            if (elements.length() == 0) return null

            val normalizedTarget = normalizeName(poiName)
            var bestEl: JSONObject? = null
            var bestScore = Double.NEGATIVE_INFINITY
            var bestLat = targetLat
            var bestLon = targetLon

            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val tags = el.optJSONObject("tags") ?: continue
                val elName = tags.optString("name", "").trim()
                val elNameAr = tags.optString("name:ar", "").trim()
                val elNameEn = tags.optString("name:en", "").trim()
                val hasName = elName.isNotEmpty() || elNameAr.isNotEmpty() || elNameEn.isNotEmpty()
                val hasCategory = tags.has("amenity") || tags.has("shop") || tags.has("tourism") ||
                    tags.has("leisure") || tags.has("healthcare") || tags.has("office")
                if (!hasName && !hasCategory) continue

                val elLat = when {
                    el.has("lat") -> el.optDouble("lat")
                    el.has("center") -> el.optJSONObject("center")?.optDouble("lat") ?: targetLat
                    else -> targetLat
                }
                val elLon = when {
                    el.has("lon") -> el.optDouble("lon")
                    el.has("center") -> el.optJSONObject("center")?.optDouble("lon") ?: targetLon
                    else -> targetLon
                }

                val dist = approxDistanceMeters(targetLat, targetLon, elLat, elLon)
                var score = -dist
                if (normalizedTarget.isNotEmpty()) {
                    val candidates = listOf(elName, elNameAr, elNameEn).map(::normalizeName).filter { it.isNotEmpty() }
                    when {
                        candidates.any { it == normalizedTarget } -> score += 200.0
                        candidates.any { it.contains(normalizedTarget) || normalizedTarget.contains(it) } -> score += 100.0
                    }
                }
                if (hasName) score += 20.0
                if (tags.has("opening_hours")) score += 10.0
                if (tags.has("phone") || tags.has("contact:phone")) score += 8.0
                if (tags.has("website") || tags.has("contact:website")) score += 6.0

                if (score > bestScore) {
                    bestScore = score
                    bestEl = el
                    bestLat = elLat
                    bestLon = elLon
                }
            }

            val chosen = bestEl ?: return null
            val tags = chosen.optJSONObject("tags") ?: return null
            val name = if (preferArabic) {
                tags.optString("name:ar", "").trim()
                    .ifEmpty { tags.optString("name", "").trim() }
                    .ifEmpty { tags.optString("name:en", "").trim() }
            } else {
                tags.optString("name:en", "").trim()
                    .ifEmpty { tags.optString("name", "").trim() }
                    .ifEmpty { tags.optString("name:ar", "").trim() }
            }.ifEmpty { poiName }

            val rawCategory = tags.optString("amenity", "").trim()
                .ifEmpty { tags.optString("shop", "").trim() }
                .ifEmpty { tags.optString("tourism", "").trim() }
                .ifEmpty { tags.optString("leisure", "").trim() }
                .ifEmpty { tags.optString("healthcare", "").trim() }
                .ifEmpty { categoryHint.orEmpty() }
                .takeIf { it.isNotEmpty() }
                ?.replace('_', ' ')
                ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

            val phone = tags.optString("phone", "").trim()
                .ifEmpty { tags.optString("contact:phone", "").trim() }
                .takeIf { it.isNotEmpty() }
            val website = tags.optString("website", "").trim()
                .ifEmpty { tags.optString("contact:website", "").trim() }
                .takeIf { it.isNotEmpty() }
            val rawHours = tags.optString("opening_hours", "").trim().takeIf { it.isNotEmpty() }
            val address = buildOsmAddress(tags)
            val id = "osm:${chosen.optString("type", "node")}:${chosen.optLong("id", 0L)}"

            return PlaceDetails(
                id = id,
                name = name,
                category = rawCategory,
                formattedAddress = address,
                phone = phone,
                website = website,
                isOpenNow = rawHours?.let { evaluateOsmOpenNow(it) },
                todayHours = rawHours,
                weekdayDescriptions = if (rawHours != null) rawHours.split(';').map { it.trim() }.filter { it.isNotEmpty() } else emptyList(),
                rawOpeningHours = rawHours,
                lat = bestLat,
                lon = bestLon,
                source = PlaceDetailsSource.OPENSTREETMAP,
                fetchedAtMs = nowMs
            )
        }

        private fun buildOsmAddress(tags: JSONObject): String? {
            val full = tags.optString("addr:full", "").trim()
            if (full.isNotEmpty()) return full
            val house = tags.optString("addr:housenumber", "").trim()
            val street = tags.optString("addr:street", "").trim()
            val suburb = tags.optString("addr:suburb", "").trim()
            val city = tags.optString("addr:city", "").trim()
            val parts = listOf(
                listOf(house, street).filter { it.isNotEmpty() }.joinToString(" "),
                suburb,
                city
            ).filter { it.isNotEmpty() }
            return parts.joinToString(", ").takeIf { it.isNotEmpty() }
        }

        private fun evaluateOsmOpenNow(raw: String): Boolean? {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            return if (normalized == "24/7") true else null
        }

        private fun approxDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt((1 - a).coerceAtLeast(0.0)))
            return abs(r * c)
        }

        fun serializeDetails(d: PlaceDetails): JSONObject {
            val reviewsArr = JSONArray()
            for (r in d.reviews) {
                reviewsArr.put(
                    JSONObject()
                        .put("authorName", r.authorName)
                        .put("rating", r.rating)
                        .put("relativeTime", r.relativeTime)
                        .put("text", r.text)
                )
            }
            val weekdaysArr = JSONArray()
            for (w in d.weekdayDescriptions) weekdaysArr.put(w)
            return JSONObject()
                .put("id", d.id)
                .put("name", d.name)
                .put("category", d.category ?: JSONObject.NULL)
                .put("formattedAddress", d.formattedAddress ?: JSONObject.NULL)
                .put("phone", d.phone ?: JSONObject.NULL)
                .put("website", d.website ?: JSONObject.NULL)
                .put("isOpenNow", d.isOpenNow ?: JSONObject.NULL)
                .put("todayHours", d.todayHours ?: JSONObject.NULL)
                .put("weekdayDescriptions", weekdaysArr)
                .put("rawOpeningHours", d.rawOpeningHours ?: JSONObject.NULL)
                .put("rating", d.rating ?: JSONObject.NULL)
                .put("userRatingCount", d.userRatingCount ?: JSONObject.NULL)
                .put("reviews", reviewsArr)
                .put("lat", d.lat)
                .put("lon", d.lon)
                .put("source", d.source.name)
                .put("fetchedAtMs", d.fetchedAtMs)
        }

        fun deserializeDetails(obj: JSONObject): PlaceDetails? {
            val id = obj.optString("id", "").takeIf { it.isNotEmpty() } ?: return null
            val name = obj.optString("name", "").takeIf { it.isNotEmpty() } ?: return null
            val lat = obj.optDouble("lat", Double.NaN)
            val lon = obj.optDouble("lon", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) return null
            val weekdays = buildList {
                val arr = obj.optJSONArray("weekdayDescriptions")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "")
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }
            val reviews = buildList {
                val arr = obj.optJSONArray("reviews")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        add(
                            PlaceReview(
                                authorName = r.optString("authorName", ""),
                                rating = r.optDouble("rating", 0.0),
                                relativeTime = r.optString("relativeTime", ""),
                                text = r.optString("text", "")
                            )
                        )
                    }
                }
            }
            val src = runCatching { PlaceDetailsSource.valueOf(obj.optString("source", "")) }
                .getOrDefault(PlaceDetailsSource.LOCAL_POI)
            return PlaceDetails(
                id = id,
                name = name,
                category = obj.optString("category", "").takeIf { it.isNotEmpty() && !obj.isNull("category") },
                formattedAddress = obj.optString("formattedAddress", "").takeIf { it.isNotEmpty() && !obj.isNull("formattedAddress") },
                phone = obj.optString("phone", "").takeIf { it.isNotEmpty() && !obj.isNull("phone") },
                website = obj.optString("website", "").takeIf { it.isNotEmpty() && !obj.isNull("website") },
                isOpenNow = if (obj.has("isOpenNow") && !obj.isNull("isOpenNow")) obj.optBoolean("isOpenNow") else null,
                todayHours = obj.optString("todayHours", "").takeIf { it.isNotEmpty() && !obj.isNull("todayHours") },
                weekdayDescriptions = weekdays,
                rawOpeningHours = obj.optString("rawOpeningHours", "").takeIf { it.isNotEmpty() && !obj.isNull("rawOpeningHours") },
                rating = if (obj.has("rating") && !obj.isNull("rating")) obj.optDouble("rating") else null,
                userRatingCount = if (obj.has("userRatingCount") && !obj.isNull("userRatingCount")) obj.optInt("userRatingCount") else null,
                reviews = reviews,
                lat = lat,
                lon = lon,
                source = src,
                fetchedAtMs = obj.optLong("fetchedAtMs", 0L)
            )
        }
    }
}
