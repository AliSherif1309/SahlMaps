package com.sahl.maps.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.sahl.maps.nav.GeoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class GooglePlacesDiagnosticStatus {
    OK,
    INVALID_KEY,
    FORBIDDEN_OR_DISABLED,
    QUOTA_EXCEEDED,
    NETWORK_ERROR,
    UNKNOWN_ERROR
}

data class GooglePlacesError(
    val status: GooglePlacesDiagnosticStatus,
    val httpCode: Int?,
    val apiStatus: String?,
    val message: String
)

data class GooglePlacesKeyTestResult(
    val isOk: Boolean,
    val status: GooglePlacesDiagnosticStatus,
    val httpCode: Int?,
    val detail: String
)

class GooglePlacesApiException(
    val httpCode: Int,
    val apiStatus: String?,
    message: String
) : RuntimeException(message)

data class SearchContext(
    val userLocation: GeoPoint? = null,
    val mapCenter: GeoPoint? = null,
    val tomtomApiKey: String = "",
    val googlePlacesApiKey: String = "",
    val exactCoordTitle: String = "Pinned Location",
    val isOnline: Boolean = true,
    val isArabicUi: Boolean = false,
    val countryCode: String? = null,
    val isTypeahead: Boolean = false,
    val searchProvider: MapsPrefs.SearchProvider? = null
) {
    val biasPoint: GeoPoint?
        get() = if (
            mapCenter != null &&
            userLocation != null &&
            GeoMath.distanceMeters(userLocation, mapCenter) > 2_000.0
        ) {
            mapCenter
        } else {
            userLocation ?: mapCenter
        }
}

data class FederatedSearchUpdate(
    val results: List<PlaceResult>,
    val isLoading: Boolean,
    val exactPlace: PlaceResult? = null,
    val googleError: GooglePlacesError? = null
)

/**
 * Parallel federated search engine combining:
 * 1. Offline exact coordinate / DMS / geo: / Plus Code / Map Link resolution (#1 pinned)
 * 2. Instant Saved & Recent places matching (directly below #1)
 * 3. Parallel network engines on Dispatchers.IO:
 *    - TomTom Fuzzy Search (typeahead=true, bias, local countrySet first with 0-hit global fallback)
 *    - Photon by Komoot (free, no key, lat/lon bias, limit=10, 4s timeout)
 *    - Optional BYO Google Places API (New) (strictly OFF when key is blank)
 *    - Nominatim fallback (only if TomTom + Photon <3 hits or query looks address-like)
 * 4. Arabic normalization retry (1 automatic retry if Arabic query yields <3 hits)
 * 5. Cross-engine 100m deduplication + relevance & proximity ranking
 */
class FederatedSearchEngine(
    private val localPlacesProvider: () -> List<PlaceResult>,
    private val tomTomProvider: suspend (query: String, near: GeoPoint?, language: String, apiKey: String) -> List<PlaceResult>,
    private val photonProvider: suspend (query: String, near: GeoPoint?) -> List<PlaceResult>,
    private val nominatimProvider: suspend (query: String, near: GeoPoint?) -> List<PlaceResult>,
    private val googlePlacesProvider: suspend (query: String, near: GeoPoint?, language: String, apiKey: String) -> List<PlaceResult>,
    private val reverseGeocodeProvider: suspend (lat: Double, lon: Double, language: String, apiKey: String) -> PlaceResult?,
    private val linkResolver: suspend (rawText: String, refPoint: GeoPoint?) -> LinkResolution? = { text, ref ->
        SearchLinkResolver.resolve(text, ref)
    },
    private val bluePlateProvider: suspend (query: QatarBluePlateQuery, isArabic: Boolean) -> PlaceResult? = { q, isAr ->
        QatarInwaniClient.lookup(q)?.let { QatarInwaniClient.formatBluePlatePlace(it, isAr) }
    },
    private val tomTomLocalProvider: (suspend (query: String, near: GeoPoint?, language: String, apiKey: String, countrySet: String?) -> List<PlaceResult>)? = null,
    private val nominatimLocalProvider: (suspend (query: String, near: GeoPoint?, countryCode: String?) -> List<PlaceResult>)? = null,
    private val defaultSearchProvider: () -> MapsPrefs.SearchProvider = { MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK },
    private val localSearchProvider: ((query: String) -> List<PlaceResult>)? = null,
    private val googleAutocompleteProvider: (suspend (query: String, near: GeoPoint?, origin: GeoPoint?, language: String, apiKey: String, sessionToken: String, countryCode: String?) -> List<PlaceResult>)? = null,
    private val googlePlaceDetailsProvider: (suspend (placeId: String, language: String, apiKey: String, sessionToken: String) -> PlaceResult?)? = null,
    private val sessionTokenGenerator: () -> String = { UUID.randomUUID().toString() }
) {

    @Volatile private var currentSessionToken: String? = null
    @Volatile private var googlePlacesCooldownUntilMs: Long = 0L
    @Volatile private var lastCooldownApiKey: String = ""
    @Volatile private var observedGlobalCooldownGeneration: Long = globalCooldownGeneration.get()
    @Volatile var lastGooglePlacesError: GooglePlacesError? = null
        private set

    @Synchronized
    fun getOrCreateSessionToken(): String {
        val existing = currentSessionToken
        if (!existing.isNullOrBlank()) return existing
        val created = sessionTokenGenerator()
        currentSessionToken = created
        return created
    }

    @Synchronized
    fun rotateSessionToken(): String {
        val created = sessionTokenGenerator()
        currentSessionToken = created
        return created
    }

    @Synchronized
    fun clearSessionToken() {
        currentSessionToken = null
    }

    internal fun peekSessionToken(): String? = currentSessionToken

    fun resetGooglePlacesCooldown() {
        googlePlacesCooldownUntilMs = 0L
        lastCooldownApiKey = ""
        lastGooglePlacesError = null
        observedGlobalCooldownGeneration = globalCooldownGeneration.get()
    }

    suspend fun resolvePlaceDetails(
        place: PlaceResult,
        context: SearchContext
    ): PlaceResult? = withContext(Dispatchers.IO) {
        if (!place.needsCoordinatesLookup) return@withContext place
        val placeId = place.googlePlaceId?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val detailsProvider = googlePlaceDetailsProvider ?: return@withContext null
        val apiKey = context.googlePlacesApiKey.trim()
        if (apiKey.isBlank()) return@withContext null

        val lang = if (SearchCoordinateHelper.containsArabic(place.name) || context.isArabicUi) "ar" else "en"
        val token = getOrCreateSessionToken()
        return@withContext try {
            val resolved = detailsProvider(placeId, lang, apiKey, token)
            if (resolved != null) {
                val computedDist = resolved.distanceMeters
                    ?: place.distanceMeters
                    ?: context.userLocation?.let { GeoMath.distanceMeters(it, resolved.point) }
                resolved.copy(
                    distanceMeters = computedDist,
                    category = resolved.category ?: place.category,
                    googlePlaceId = resolved.googlePlaceId ?: placeId,
                    needsCoordinatesLookup = false
                )
            } else {
                null
            }
        } catch (e: GooglePlacesApiException) {
            recordGoogleError(e, apiKey)
            null
        } finally {
            // Complete the Places API (New) billing session after Place Details resolves.
            clearSessionToken()
        }
    }

    private fun recordGoogleError(e: GooglePlacesApiException, apiKey: String): GooglePlacesError {
        val status = classifyGooglePlacesError(e.httpCode, e.apiStatus, e.message)
        val err = GooglePlacesError(
            status = status,
            httpCode = e.httpCode,
            apiStatus = e.apiStatus,
            message = e.message ?: "Google Places HTTP ${e.httpCode}"
        )
        lastGooglePlacesError = err
        if (status == GooglePlacesDiagnosticStatus.INVALID_KEY ||
            status == GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED ||
            status == GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED
        ) {
            googlePlacesCooldownUntilMs = System.currentTimeMillis() + GOOGLE_ERROR_COOLDOWN_MS
            lastCooldownApiKey = apiKey
        }
        return err
    }

    private fun syncCooldownState(apiKey: String) {
        val globalGen = globalCooldownGeneration.get()
        if (globalGen != observedGlobalCooldownGeneration) {
            resetGooglePlacesCooldown()
            return
        }
        if (lastCooldownApiKey.isNotEmpty() && lastCooldownApiKey != apiKey) {
            resetGooglePlacesCooldown()
        }
    }

    suspend fun search(
        rawQuery: String,
        context: SearchContext,
        onPartialUpdate: (suspend (FederatedSearchUpdate) -> Unit)? = null
    ): FederatedSearchUpdate {
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            return FederatedSearchUpdate(results = emptyList(), isLoading = false, exactPlace = null)
        }

        val biasPoint = context.biasPoint
        val localMatches = localSearchProvider?.invoke(query)?.takeIf { it.isNotEmpty() }
            ?: matchLocalPlaces(query, localPlacesProvider())

        // 1. Offline exact coordinate / DMS / geo: / Plus Code
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query, biasPoint)
        if (exactPoint != null) {
            val initialExact = SearchCoordinateHelper.buildExactCoordPlace(exactPoint, context.exactCoordTitle)
            val instantList = buildFinalList(initialExact, localMatches, emptyList(), query, biasPoint)
            onPartialUpdate?.invoke(
                FederatedSearchUpdate(results = instantList, isLoading = context.isOnline, exactPlace = initialExact)
            )
            if (!context.isOnline) {
                return FederatedSearchUpdate(results = instantList, isLoading = false, exactPlace = initialExact)
            }
            val areaLabel = if (context.tomtomApiKey.isNotBlank()) {
                val lang = scriptLanguage(query)
                runCatching {
                    reverseGeocodeProvider(exactPoint.lat, exactPoint.lon, lang, context.tomtomApiKey)
                }.getOrNull()?.let { geo ->
                    geo.address.takeIf { it.isNotBlank() } ?: geo.name
                }
            } else {
                null
            }
            val enrichedExact = SearchCoordinateHelper.buildExactCoordPlace(
                point = exactPoint,
                title = context.exactCoordTitle,
                enrichedArea = areaLabel
            )
            val finalList = buildFinalList(enrichedExact, localMatches, emptyList(), query, biasPoint)
            return FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = enrichedExact)
        }

        // 2. Map link resolution (Google Maps / Apple Maps / short links)
        if (SearchLinkResolver.looksLikeMapLink(query)) {
            val directLinkRes = SearchLinkResolver.extractMapUrl(query)?.let { SearchLinkResolver.extractFromUrl(it) }
            if (directLinkRes is LinkResolution.ExactCoordinate) {
                val title = directLinkRes.label ?: context.exactCoordTitle
                val pinned = SearchCoordinateHelper.buildExactCoordPlace(directLinkRes.point, title)
                val list = buildFinalList(pinned, localMatches, emptyList(), query, biasPoint)
                return FederatedSearchUpdate(results = list, isLoading = false, exactPlace = pinned)
            }

            if (localMatches.isNotEmpty() || context.isOnline) {
                onPartialUpdate?.invoke(
                    FederatedSearchUpdate(results = localMatches, isLoading = context.isOnline, exactPlace = null)
                )
            }
            if (!context.isOnline) {
                return FederatedSearchUpdate(results = localMatches, isLoading = false, exactPlace = null)
            }

            when (val resolved = runCatching { linkResolver(query, biasPoint) }.getOrNull()) {
                is LinkResolution.ExactCoordinate -> {
                    val title = resolved.label ?: context.exactCoordTitle
                    val pinned = SearchCoordinateHelper.buildExactCoordPlace(resolved.point, title)
                    val list = buildFinalList(pinned, localMatches, emptyList(), query, biasPoint)
                    return FederatedSearchUpdate(results = list, isLoading = false, exactPlace = pinned)
                }
                is LinkResolution.FallbackQuery -> {
                    return executeNetworkSearch(resolved.query, context, localMatches, onPartialUpdate)
                }
                null -> {
                    return FederatedSearchUpdate(results = localMatches, isLoading = false, exactPlace = null)
                }
            }
        }

        // 3. Qatar Blue Plate (Inwani) official CGIS lookup + parallel fallback
        val bluePlateQuery = QatarAddressParser.parse(query)
        if (bluePlateQuery != null) {
            if (localMatches.isNotEmpty()) {
                onPartialUpdate?.invoke(
                    FederatedSearchUpdate(results = localMatches, isLoading = context.isOnline, exactPlace = null)
                )
            }
            if (!context.isOnline) {
                return FederatedSearchUpdate(results = localMatches, isLoading = false, exactPlace = null)
            }
            return executeBluePlateSearch(bluePlateQuery, query, context, localMatches)
        }

        // 4. Normal text search: emit Saved & Recent matches immediately while network runs
        if (localMatches.isNotEmpty()) {
            onPartialUpdate?.invoke(
                FederatedSearchUpdate(results = localMatches, isLoading = context.isOnline, exactPlace = null)
            )
        }
        if (!context.isOnline) {
            return FederatedSearchUpdate(results = localMatches, isLoading = false, exactPlace = null)
        }

        return executeNetworkSearch(query, context, localMatches, onPartialUpdate)
    }

    private suspend fun executeBluePlateSearch(
        bluePlateQuery: QatarBluePlateQuery,
        rawQuery: String,
        context: SearchContext,
        localMatches: List<PlaceResult>
    ): FederatedSearchUpdate = coroutineScope {
        val isArabic = SearchCoordinateHelper.containsArabic(rawQuery) || context.isArabicUi
        val cgisDeferred = async(Dispatchers.IO) {
            runCatching { bluePlateProvider(bluePlateQuery, isArabic) }.getOrNull()
        }
        val fallbackQuery = bluePlateQuery.toFallbackSearchQuery()
        val fallbackDeferred = async {
            executeNetworkSearch(fallbackQuery, context, emptyList(), onPartialUpdate = null)
        }

        val cgisPlace = cgisDeferred.await()
        val fallbackUpdate = fallbackDeferred.await()
        val finalList = buildFinalList(
            exactPlace = cgisPlace,
            localMatches = localMatches,
            remoteResults = fallbackUpdate.results,
            query = fallbackQuery,
            biasPoint = context.biasPoint
        )
        FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = cgisPlace)
    }

    private suspend fun executeNetworkSearch(
        query: String,
        context: SearchContext,
        localMatches: List<PlaceResult>,
        onPartialUpdate: (suspend (FederatedSearchUpdate) -> Unit)?
    ): FederatedSearchUpdate = coroutineScope {
        val provider = context.searchProvider ?: defaultSearchProvider()
        val biasPoint = context.biasPoint
        val lang = scriptLanguage(query)

        when (provider) {
            MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK -> {
                var googleError: GooglePlacesError? = null
                if (context.googlePlacesApiKey.isNotBlank()) {
                    val (googleHits, err) = queryGooglePlacesWithStatus(query, biasPoint, lang, context)
                    googleError = err
                    if (googleHits.isNotEmpty()) {
                        val finalList = buildFinalList(
                            exactPlace = null,
                            localMatches = localMatches,
                            remoteResults = googleHits,
                            query = query,
                            biasPoint = biasPoint,
                            preserveRemoteOrder = true
                        )
                        return@coroutineScope FederatedSearchUpdate(
                            results = finalList,
                            isLoading = false,
                            exactPlace = null,
                            googleError = null
                        )
                    }
                }
                // Automatic fallback: TomTom -> Free/Open OSM
                val tomTomHits = queryTomTom(query, biasPoint, lang, context)
                if (tomTomHits.isNotEmpty()) {
                    val finalList = buildFinalList(
                        exactPlace = null,
                        localMatches = localMatches,
                        remoteResults = tomTomHits,
                        query = query,
                        biasPoint = biasPoint
                    )
                    return@coroutineScope FederatedSearchUpdate(
                        results = finalList,
                        isLoading = false,
                        exactPlace = null,
                        googleError = googleError
                    )
                }
                val freeHits = queryFreeOsm(query, biasPoint, context)
                val finalList = buildFinalList(
                    exactPlace = null,
                    localMatches = localMatches,
                    remoteResults = freeHits,
                    query = query,
                    biasPoint = biasPoint
                )
                FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = null, googleError = googleError)
            }

            MapsPrefs.SearchProvider.TOMTOM_SEARCH -> {
                val tomTomHits = queryTomTom(query, biasPoint, lang, context)
                if (tomTomHits.isNotEmpty()) {
                    val finalList = buildFinalList(
                        exactPlace = null,
                        localMatches = localMatches,
                        remoteResults = tomTomHits,
                        query = query,
                        biasPoint = biasPoint
                    )
                    return@coroutineScope FederatedSearchUpdate(
                        results = finalList,
                        isLoading = false,
                        exactPlace = null
                    )
                }
                // Fallback to free OSM providers when TomTom fails, is missing a key, or returns empty
                val freeHits = queryFreeOsm(query, biasPoint, context)
                val finalList = buildFinalList(
                    exactPlace = null,
                    localMatches = localMatches,
                    remoteResults = freeHits,
                    query = query,
                    biasPoint = biasPoint
                )
                FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = null)
            }

            MapsPrefs.SearchProvider.FREE_OSM -> {
                val freeHits = queryFreeOsm(query, biasPoint, context)
                val finalList = buildFinalList(
                    exactPlace = null,
                    localMatches = localMatches,
                    remoteResults = freeHits,
                    query = query,
                    biasPoint = biasPoint
                )
                FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = null)
            }

            MapsPrefs.SearchProvider.ALL_COMBINED -> {
                executeAllCombinedNetworkSearch(query, context, localMatches, onPartialUpdate)
            }
        }
    }

    private suspend fun queryGooglePlacesWithStatus(
        query: String,
        biasPoint: GeoPoint?,
        lang: String,
        context: SearchContext
    ): Pair<List<PlaceResult>, GooglePlacesError?> = withContext(Dispatchers.IO) {
        val apiKey = context.googlePlacesApiKey.trim()
        if (apiKey.isBlank()) return@withContext emptyList<PlaceResult>() to null
        syncCooldownState(apiKey)
        val now = System.currentTimeMillis()
        if (now < googlePlacesCooldownUntilMs) {
            return@withContext emptyList<PlaceResult>() to lastGooglePlacesError
        }
        try {
            val autocomplete = googleAutocompleteProvider
            val res = if (context.isTypeahead && autocomplete != null) {
                val token = getOrCreateSessionToken()
                autocomplete(
                    query,
                    biasPoint,
                    context.userLocation,
                    lang,
                    apiKey,
                    token,
                    context.countryCode
                )
            } else {
                googlePlacesProvider(query, biasPoint, lang, apiKey).map { p ->
                    if (p.distanceMeters == null && context.userLocation != null && !p.needsCoordinatesLookup) {
                        p.copy(distanceMeters = GeoMath.distanceMeters(context.userLocation, p.point))
                    } else {
                        p
                    }
                }
            }
            googlePlacesCooldownUntilMs = 0L
            lastCooldownApiKey = ""
            lastGooglePlacesError = null
            res to null
        } catch (e: GooglePlacesApiException) {
            val err = recordGoogleError(e, apiKey)
            emptyList<PlaceResult>() to err
        } catch (_: Exception) {
            emptyList<PlaceResult>() to null
        }
    }

    private suspend fun queryTomTom(
        query: String,
        biasPoint: GeoPoint?,
        lang: String,
        context: SearchContext
    ): List<PlaceResult> = withContext(Dispatchers.IO) {
        if (context.tomtomApiKey.isBlank()) return@withContext emptyList()
        val primary = runCatching {
            tomTomLocalProvider?.invoke(query, biasPoint, lang, context.tomtomApiKey, context.countryCode)
                ?: tomTomProvider(query, biasPoint, lang, context.tomtomApiKey)
        }.getOrDefault(emptyList())
        if (primary.isNotEmpty() || !SearchCoordinateHelper.containsArabic(query)) {
            return@withContext primary
        }
        val normalizedQuery = SearchCoordinateHelper.normalizeArabic(query).trim()
        if (normalizedQuery.isEmpty() || normalizedQuery == query) {
            return@withContext primary
        }
        runCatching {
            tomTomLocalProvider?.invoke(normalizedQuery, biasPoint, lang, context.tomtomApiKey, context.countryCode)
                ?: tomTomProvider(normalizedQuery, biasPoint, lang, context.tomtomApiKey)
        }.getOrDefault(emptyList())
    }

    private suspend fun queryFreeOsm(
        query: String,
        biasPoint: GeoPoint?,
        context: SearchContext
    ): List<PlaceResult> = coroutineScope {
        val photonDeferred = async(Dispatchers.IO) {
            runCatching { photonProvider(query, biasPoint) }.getOrDefault(emptyList())
        }
        val nominatimDeferred = async(Dispatchers.IO) {
            if (context.isTypeahead) emptyList()
            else runCatching {
                nominatimLocalProvider?.invoke(query, biasPoint, context.countryCode)
                    ?: nominatimProvider(query, biasPoint)
            }.getOrDefault(emptyList())
        }

        val photonHits = photonDeferred.await()
        val nominatimHits = if (context.isTypeahead && photonHits.isEmpty()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    nominatimLocalProvider?.invoke(query, biasPoint, context.countryCode)
                        ?: nominatimProvider(query, biasPoint)
                }.getOrDefault(emptyList())
            }
        } else {
            nominatimDeferred.await()
        }

        val combined = ArrayList<PlaceResult>(photonHits.size + nominatimHits.size).apply {
            addAll(photonHits)
            addAll(nominatimHits)
        }

        val dedupedCount = SearchCoordinateHelper.deduplicatePlaces(combined).size
        val extraNormalized = if (dedupedCount < 3 && SearchCoordinateHelper.containsArabic(query)) {
            val normalizedQuery = SearchCoordinateHelper.normalizeArabic(query).trim()
            if (normalizedQuery.isNotEmpty() && normalizedQuery != query) {
                withContext(Dispatchers.IO) {
                    runCatching { photonProvider(normalizedQuery, biasPoint) }.getOrDefault(emptyList())
                }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        combined + extraNormalized
    }

    private suspend fun executeAllCombinedNetworkSearch(
        query: String,
        context: SearchContext,
        localMatches: List<PlaceResult>,
        onPartialUpdate: (suspend (FederatedSearchUpdate) -> Unit)?
    ): FederatedSearchUpdate = coroutineScope {
        val biasPoint = context.biasPoint
        val lang = scriptLanguage(query)

        val tomTomDeferred = async(Dispatchers.IO) {
            if (context.tomtomApiKey.isBlank()) emptyList()
            else runCatching {
                tomTomLocalProvider?.invoke(query, biasPoint, lang, context.tomtomApiKey, context.countryCode)
                    ?: tomTomProvider(query, biasPoint, lang, context.tomtomApiKey)
            }.getOrDefault(emptyList())
        }
        val photonDeferred = async(Dispatchers.IO) {
            runCatching { photonProvider(query, biasPoint) }.getOrDefault(emptyList())
        }
        val googleDeferred = async(Dispatchers.IO) {
            if (context.googlePlacesApiKey.isBlank()) emptyList<PlaceResult>() to null
            else queryGooglePlacesWithStatus(query, biasPoint, lang, context)
        }

        val nominatimDeferred = async(Dispatchers.IO) {
            if (context.isTypeahead) emptyList()
            else runCatching {
                nominatimLocalProvider?.invoke(query, biasPoint, context.countryCode)
                    ?: nominatimProvider(query, biasPoint)
            }.getOrDefault(emptyList())
        }

        val tomTomHits = tomTomDeferred.await()
        if (onPartialUpdate != null && (tomTomHits.isNotEmpty() || localMatches.isNotEmpty())) {
            val partialList = buildFinalList(
                exactPlace = null,
                localMatches = localMatches,
                remoteResults = tomTomHits,
                query = query,
                biasPoint = biasPoint
            )
            onPartialUpdate(FederatedSearchUpdate(results = partialList, isLoading = true, exactPlace = null))
        }
        val photonHits = photonDeferred.await()
        val nominatimHits = nominatimDeferred.await()

        val (googleHits, googleError) = googleDeferred.await()
        val combinedPrimary = ArrayList<PlaceResult>(
            tomTomHits.size + photonHits.size + nominatimHits.size + googleHits.size
        ).apply {
            addAll(tomTomHits)
            addAll(photonHits)
            addAll(nominatimHits)
            addAll(googleHits)
        }

        // 1 automatic normalized retry if an Arabic query yields <3 remote hits
        val dedupedPrimaryCount = SearchCoordinateHelper.deduplicatePlaces(combinedPrimary).size
        val extraNormalizedHits = if (
            dedupedPrimaryCount < 3 &&
            SearchCoordinateHelper.containsArabic(query)
        ) {
            val normalizedQuery = SearchCoordinateHelper.normalizeArabic(query).trim()
            if (normalizedQuery.isNotEmpty() && normalizedQuery != query) {
                val retryTomTom = async(Dispatchers.IO) {
                    if (context.tomtomApiKey.isBlank()) emptyList()
                    else runCatching { tomTomProvider(normalizedQuery, biasPoint, lang, context.tomtomApiKey) }.getOrDefault(emptyList())
                }
                val retryPhoton = async(Dispatchers.IO) {
                    runCatching { photonProvider(normalizedQuery, biasPoint) }.getOrDefault(emptyList())
                }
                retryTomTom.await() + retryPhoton.await()
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        val finalList = buildFinalList(
            exactPlace = null,
            localMatches = localMatches,
            remoteResults = combinedPrimary + extraNormalizedHits,
            query = query,
            biasPoint = biasPoint
        )
        FederatedSearchUpdate(results = finalList, isLoading = false, exactPlace = null, googleError = googleError)
    }

    private fun buildFinalList(
        exactPlace: PlaceResult?,
        localMatches: List<PlaceResult>,
        remoteResults: List<PlaceResult>,
        query: String,
        biasPoint: GeoPoint?,
        preserveRemoteOrder: Boolean = false
    ): List<PlaceResult> {
        val dedupedRemote = SearchCoordinateHelper.deduplicatePlaces(remoteResults)
        val rankedRemote = if (preserveRemoteOrder) {
            dedupedRemote
        } else {
            rankRemoteResults(dedupedRemote, query, biasPoint)
        }

        val merged = ArrayList<PlaceResult>(
            (if (exactPlace != null) 1 else 0) + localMatches.size + rankedRemote.size
        )
        if (exactPlace != null) {
            merged.add(exactPlace)
        }
        val seenIds = HashSet<String>()
        if (exactPlace != null && exactPlace.id.isNotBlank()) seenIds.add(exactPlace.id)

        for (local in localMatches) {
            val sanitized = SearchCoordinateHelper.sanitizeSubtitle(local)
            if (sanitized.id.isBlank() || seenIds.add(sanitized.id)) {
                merged.add(sanitized)
            }
        }

        for (remote in rankedRemote) {
            if (remote.id.isNotBlank() && !seenIds.add(remote.id)) continue
            val normRemote = SearchCoordinateHelper.normalizePlaceName(remote.name)
            val dupWithLocal = !remote.needsCoordinatesLookup && localMatches.any { local ->
                !local.needsCoordinatesLookup &&
                    SearchCoordinateHelper.normalizePlaceName(local.name) == normRemote &&
                    GeoMath.distanceMeters(local.point, remote.point) <= SearchCoordinateHelper.DEFAULT_DEDUP_RADIUS_METERS
            }
            if (!dupWithLocal) {
                merged.add(remote)
            }
        }
        return merged
    }

    companion object {
        private const val NETWORK_TIMEOUT_MS = 4_000
        private const val GOOGLE_ERROR_COOLDOWN_MS = 60_000L
        private const val USER_AGENT = "SahlMaps/1.86 (Android)"
        private val globalCooldownGeneration = AtomicLong(0L)

        const val GOOGLE_AUTOCOMPLETE_FIELD_MASK =
            "suggestions.placePrediction.placeId,suggestions.placePrediction.text,suggestions.placePrediction.structuredFormat,suggestions.placePrediction.distanceMeters,suggestions.placePrediction.types"
        const val GOOGLE_PLACE_DETAILS_FIELD_MASK =
            "id,displayName,shortFormattedAddress,formattedAddress,location,primaryTypeDisplayName"
        const val GOOGLE_TEXT_SEARCH_FIELD_MASK =
            "places.id,places.displayName,places.shortFormattedAddress,places.formattedAddress,places.location,places.primaryTypeDisplayName"

        private val GENERIC_PLACE_TYPES = setOf(
            "point_of_interest",
            "establishment",
            "geocode",
            "premise",
            "street_address",
            "route",
            "political",
            "locality",
            "sublocality",
            "sublocality_level_1",
            "administrative_area_level_1",
            "administrative_area_level_2",
            "country"
        )

        fun resetGlobalGooglePlacesCooldown() {
            globalCooldownGeneration.incrementAndGet()
        }

        fun classifyGooglePlacesError(
            httpCode: Int?,
            apiStatus: String?,
            message: String? = null
        ): GooglePlacesDiagnosticStatus {
            val statusUpper = apiStatus?.uppercase(Locale.ROOT).orEmpty()
            val msgLower = message?.lowercase(Locale.ROOT).orEmpty()
            return when {
                httpCode == 401 || statusUpper == "UNAUTHENTICATED" -> GooglePlacesDiagnosticStatus.INVALID_KEY
                httpCode == 429 || statusUpper == "RESOURCE_EXHAUSTED" || statusUpper == "OVER_QUERY_LIMIT" -> GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED
                httpCode == 403 || statusUpper == "PERMISSION_DENIED" || statusUpper == "REQUEST_DENIED" -> GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED
                msgLower.contains("api key not valid") -> GooglePlacesDiagnosticStatus.INVALID_KEY
                else -> GooglePlacesDiagnosticStatus.UNKNOWN_ERROR
            }
        }

        fun scriptLanguage(query: String): String =
            if (SearchCoordinateHelper.containsArabic(query)) "ar" else "en-US"

        fun looksAddressLike(query: String): Boolean {
            val trimmed = query.trim()
            if (trimmed.contains(',')) return true
            if (Regex("""\d""").containsMatchIn(trimmed)) return true
            val lower = trimmed.lowercase(Locale.ROOT)
            val keywords = listOf(
                "street", "st ", "road", "rd ", "avenue", "ave", "blvd", "zone", "building", "villa",
                "شارع", "طريق", "حي", "منطقة", "مبنى", "فيلا", "عمارة", "دوار"
            )
            return keywords.any { lower.contains(it) }
        }

        fun matchLocalPlaces(query: String, savedAndRecent: List<PlaceResult>): List<PlaceResult> {
            val normQuery = SearchCoordinateHelper.normalizePlaceName(query)
            if (normQuery.length < 2) return emptyList()
            val tokens = normQuery.split(' ').filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return emptyList()

            val seenIds = HashSet<String>()
            return savedAndRecent.mapNotNull { place ->
                if (place.id.isNotBlank() && !seenIds.add(place.id)) return@mapNotNull null
                val normName = SearchCoordinateHelper.normalizePlaceName(place.name)
                val normAddr = SearchCoordinateHelper.normalizePlaceName(place.address)
                val normCustom = SearchCoordinateHelper.normalizePlaceName(place.customName.orEmpty())
                val normNote = SearchCoordinateHelper.normalizePlaceName(place.note.orEmpty())
                val normCat = SearchCoordinateHelper.normalizePlaceName(place.favoriteCategory.orEmpty())
                val combined = "$normName $normAddr $normCustom $normNote $normCat"
                val matches = normName.contains(normQuery) ||
                    normAddr.contains(normQuery) ||
                    normCustom.contains(normQuery) ||
                    normNote.contains(normQuery) ||
                    normCat.contains(normQuery) ||
                    tokens.all { combined.contains(it) }
                if (matches) {
                    val score = scoreTextMatch(normQuery, tokens, normName, normAddr)
                    place to score
                } else {
                    null
                }
            }
                .sortedByDescending { it.second }
                .map { SearchCoordinateHelper.sanitizeSubtitle(it.first) }
                .take(4)
        }

        fun rankRemoteResults(
            places: List<PlaceResult>,
            query: String,
            biasPoint: GeoPoint?
        ): List<PlaceResult> {
            if (places.size <= 1) return places
            val normQuery = SearchCoordinateHelper.normalizePlaceName(query)
            val tokens = normQuery.split(' ').filter { it.isNotEmpty() }

            return places.sortedByDescending { place ->
                val normName = SearchCoordinateHelper.normalizePlaceName(place.name)
                val normAddr = SearchCoordinateHelper.normalizePlaceName(place.address)
                val textScore = scoreTextMatch(normQuery, tokens, normName, normAddr)

                val proximityBonus = if (biasPoint != null) {
                    val distKm = (place.distanceMeters ?: GeoMath.distanceMeters(biasPoint, place.point)) / 1000.0
                    // Smooth decay: nearby gets up to +35, distant major cities still keep high textScore
                    35.0 / (1.0 + distKm / 25.0)
                } else {
                    0.0
                }
                textScore + proximityBonus
            }
        }

        private fun scoreTextMatch(
            normQuery: String,
            tokens: List<String>,
            normName: String,
            normAddr: String
        ): Double {
            var score = when {
                normName == normQuery -> 140.0
                normName.startsWith(normQuery) -> 95.0
                normName.contains(normQuery) -> 80.0
                tokens.isNotEmpty() && tokens.all { normName.contains(it) } -> 68.0
                tokens.isNotEmpty() && tokens.all { normName.contains(it) || normAddr.contains(it) } -> 52.0
                else -> {
                    val hits = tokens.count { normName.contains(it) || normAddr.contains(it) }
                    if (tokens.isEmpty()) 20.0 else (hits.toDouble() / tokens.size) * 40.0
                }
            }
            val numTokens = tokens.filter { t -> t.any { it.isDigit() } }
            if (numTokens.isNotEmpty()) {
                val matchedNums = numTokens.count { n -> normName.contains(n) || normAddr.contains(n) }
                if (matchedNums == numTokens.size) {
                    score += 55.0
                } else if (matchedNums > 0) {
                    score += 20.0
                } else {
                    score -= 20.0
                }
            }
            if (normAddr.isNotEmpty()) score += 4.0
            return score
        }

        fun create(
            context: Context,
            tomTomClient: TomTomClient,
            savedPlaces: SavedPlacesStore
        ): FederatedSearchEngine {
            val appContext = context.applicationContext
            val packageName = appContext.packageName
            val certSha1 = readSigningCertSha1(appContext, packageName)
            val prefs = MapsPrefs(appContext)

            return FederatedSearchEngine(
                localPlacesProvider = {
                    buildList {
                        savedPlaces.home?.let { add(it) }
                        savedPlaces.work?.let { add(it) }
                        addAll(savedPlaces.getFavorites())
                        addAll(savedPlaces.getRecents())
                    }
                },
                tomTomProvider = { query, near, lang, apiKey ->
                    tomTomClient.search(query, near, lang, apiKey).getOrDefault(emptyList())
                },
                photonProvider = { query, near ->
                    fetchPhoton(query, near)
                },
                nominatimProvider = { query, near ->
                    fetchNominatim(query, near)
                },
                googlePlacesProvider = { query, near, lang, apiKey ->
                    fetchGooglePlacesNew(query, near, lang, apiKey, packageName, certSha1)
                },
                reverseGeocodeProvider = { lat, lon, lang, apiKey ->
                    tomTomClient.reverseGeocode(lat, lon, lang, apiKey).getOrNull()
                },
                tomTomLocalProvider = { query, near, lang, apiKey, countrySet ->
                    tomTomClient.search(query, near, lang, apiKey, countrySet = countrySet).getOrDefault(emptyList())
                },
                nominatimLocalProvider = { query, near, countryCode ->
                    fetchNominatim(query, near, countryCode)
                },
                defaultSearchProvider = { prefs.searchProvider },
                localSearchProvider = { query ->
                    savedPlaces.searchPlaces(query, limit = 8)
                        .map { SearchCoordinateHelper.sanitizeSubtitle(it) }
                        .take(4)
                },
                googleAutocompleteProvider = { query, near, origin, lang, apiKey, sessionToken, countryCode ->
                    fetchGoogleAutocompleteNew(query, near, origin, lang, apiKey, sessionToken, countryCode, packageName, certSha1)
                },
                googlePlaceDetailsProvider = { placeId, lang, apiKey, sessionToken ->
                    fetchGooglePlaceDetailsNew(placeId, lang, apiKey, sessionToken, packageName, certSha1)
                }
            )
        }

        internal fun parsePhotonResponse(json: String): List<PlaceResult> {
            val root = JSONObject(json)
            val features = root.optJSONArray("features") ?: return emptyList()
            return buildList {
                for (i in 0 until features.length()) {
                    val feat = features.optJSONObject(i) ?: continue
                    val geom = feat.optJSONObject("geometry") ?: continue
                    val coords = geom.optJSONArray("coordinates") ?: continue
                    if (coords.length() < 2) continue
                    val lon = coords.optDouble(0, Double.NaN)
                    val lat = coords.optDouble(1, Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue

                    val props = feat.optJSONObject("properties") ?: JSONObject()
                    val name = props.optString("name").trim().ifBlank {
                        listOfNotNull(
                            props.optString("street").takeIf { it.isNotBlank() },
                            props.optString("housenumber").takeIf { it.isNotBlank() }
                        ).joinToString(" ").ifBlank {
                            props.optString("city").takeIf { it.isNotBlank() }
                                ?: props.optString("country").takeIf { it.isNotBlank() }
                                ?: "${"%.4f".format(Locale.US, lat)}, ${"%.4f".format(Locale.US, lon)}"
                        }
                    }

                    val addrParts = listOfNotNull(
                        props.optString("street").takeIf { it.isNotBlank() },
                        props.optString("district").takeIf { it.isNotBlank() }
                            ?: props.optString("suburb").takeIf { it.isNotBlank() },
                        props.optString("city").takeIf { it.isNotBlank() }
                            ?: props.optString("state").takeIf { it.isNotBlank() },
                        props.optString("country").takeIf { it.isNotBlank() }
                    ).distinct()

                    val address = addrParts.joinToString(", ")
                    val osmId = props.optString("osm_id").ifBlank { "$i" }
                    val category = props.optString("osm_value").takeIf { it.isNotBlank() }
                        ?: props.optString("osm_key").takeIf { it.isNotBlank() }

                    add(
                        SearchCoordinateHelper.sanitizeSubtitle(
                            PlaceResult(
                                id = "photon:$osmId:${"%.5f".format(Locale.US, lat)},${"%.5f".format(Locale.US, lon)}",
                                name = name,
                                address = address,
                                point = GeoPoint(lat, lon),
                                category = category
                            )
                        )
                    )
                }
            }
        }

        internal fun parseNominatimResponse(json: String): List<PlaceResult> {
            val arr = JSONArray(json)
            return buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val lat = item.optString("lat").toDoubleOrNull() ?: continue
                    val lon = item.optString("lon").toDoubleOrNull() ?: continue
                    if (!lat.isFinite() || !lon.isFinite()) continue

                    val displayName = item.optString("display_name").trim()
                    val shortName = item.optString("name").trim().ifBlank {
                        displayName.substringBefore(',').trim()
                            .ifBlank { "${"%.4f".format(Locale.US, lat)}, ${"%.4f".format(Locale.US, lon)}" }
                    }
                    val addr = item.optJSONObject("address")
                    val cleanAddress = if (addr != null) {
                        listOfNotNull(
                            addr.optString("road").takeIf { it.isNotBlank() },
                            addr.optString("suburb").takeIf { it.isNotBlank() }
                                ?: addr.optString("neighbourhood").takeIf { it.isNotBlank() },
                            addr.optString("city").takeIf { it.isNotBlank() }
                                ?: addr.optString("town").takeIf { it.isNotBlank() }
                                ?: addr.optString("state").takeIf { it.isNotBlank() },
                            addr.optString("country").takeIf { it.isNotBlank() }
                        ).distinct().joinToString(", ").ifBlank { displayName }
                    } else {
                        displayName
                    }

                    val placeId = item.optString("place_id").ifBlank { "$i" }
                    val category = item.optString("type").takeIf { it.isNotBlank() }
                    add(
                        SearchCoordinateHelper.sanitizeSubtitle(
                            PlaceResult(
                                id = "nom:$placeId",
                                name = shortName,
                                address = cleanAddress,
                                point = GeoPoint(lat, lon),
                                category = category
                            )
                        )
                    )
                }
            }
        }

        internal fun parseGooglePlacesHttpResponse(httpCode: Int, body: String): List<PlaceResult> {
            val parsedRoot = runCatching { JSONObject(body) }.getOrNull()
            val errorObj = parsedRoot?.optJSONObject("error")
            val errorStatus = errorObj?.optString("status")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("status")?.takeIf { it.isNotBlank() }
            val errorMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("error_message")?.takeIf { it.isNotBlank() }

            if (httpCode !in 200..299) {
                throw GooglePlacesApiException(
                    httpCode = httpCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places HTTP $httpCode"
                )
            }
            if (errorObj != null) {
                val errCode = errorObj.optInt("code", httpCode)
                throw GooglePlacesApiException(
                    httpCode = errCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places error: ${errorStatus ?: errCode}"
                )
            }
            val topStatus = parsedRoot?.optString("status")?.trim().orEmpty()
            if (topStatus.isNotEmpty() &&
                !topStatus.equals("OK", ignoreCase = true) &&
                !topStatus.equals("ZERO_RESULTS", ignoreCase = true)
            ) {
                throw GooglePlacesApiException(
                    httpCode = httpCode,
                    apiStatus = topStatus,
                    message = errorMsg ?: "Google Places status: $topStatus"
                )
            }
            return parseGooglePlacesResponse(body)
        }

        internal fun parseGooglePlacesResponse(json: String): List<PlaceResult> {
            val root = JSONObject(json)
            val places = root.optJSONArray("places") ?: return emptyList()
            return buildList {
                for (i in 0 until places.length()) {
                    val item = places.optJSONObject(i) ?: continue
                    val loc = item.optJSONObject("location") ?: continue
                    val lat = loc.optDouble("latitude", Double.NaN)
                    val lon = loc.optDouble("longitude", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue

                    val displayNameObj = item.optJSONObject("displayName")
                    val name = displayNameObj?.optString("text")?.trim().orEmpty()
                        .ifBlank { "${"%.4f".format(Locale.US, lat)}, ${"%.4f".format(Locale.US, lon)}" }
                    val address = item.optString("formattedAddress").trim()
                        .ifBlank { item.optString("shortFormattedAddress").trim() }
                    val googlePlaceId = item.optString("id").trim().takeIf { it.isNotBlank() }
                    val resultId = if (googlePlaceId != null) {
                        "gplaces:$googlePlaceId"
                    } else {
                        "gplaces:${"%.5f".format(Locale.US, lat)},${"%.5f".format(Locale.US, lon)}:$i"
                    }
                    val category = item.optJSONObject("primaryTypeDisplayName")
                        ?.optString("text")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }

                    add(
                        SearchCoordinateHelper.sanitizeSubtitle(
                            PlaceResult(
                                id = resultId,
                                name = name,
                                address = address,
                                point = GeoPoint(lat, lon),
                                category = category,
                                googlePlaceId = googlePlaceId,
                                needsCoordinatesLookup = false
                            )
                        )
                    )
                }
            }
        }

        private suspend fun fetchPhoton(query: String, near: GeoPoint?): List<PlaceResult> = withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val bias = near?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
            val url = "https://photon.komoot.io/api/?q=$encoded&limit=10$bias"
            parsePhotonResponse(httpGetJson(url))
        }

        internal fun buildNominatimQuery(query: String, near: GeoPoint?, countryCode: String?): String {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val iso = countryCode?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 }
            val countryParam = if (iso != null) "&countrycodes=$iso" else ""
            val viewbox = near?.let {
                val delta = 0.45
                "&viewbox=${it.lon - delta},${it.lat + delta},${it.lon + delta},${it.lat - delta}"
            }.orEmpty()
            return "format=json&addressdetails=1&limit=5$countryParam&q=$encoded$viewbox"
        }

        private suspend fun fetchNominatim(query: String, near: GeoPoint?, countryCode: String? = null): List<PlaceResult> = withContext(Dispatchers.IO) {
            val base = "https://nominatim." + "openstreetmap.org/search?"
            parseNominatimResponse(httpGetJson(base + buildNominatimQuery(query, near, countryCode)))
        }

        internal suspend fun searchGooglePlacesText(
            context: Context,
            query: String,
            near: GeoPoint?,
            language: String,
            apiKey: String
        ): List<PlaceResult> {
            val appContext = context.applicationContext
            val packageName = appContext.packageName
            val certSha1 = readSigningCertSha1(appContext, packageName)
            return fetchGooglePlacesNew(query, near, language, apiKey, packageName, certSha1)
        }

        private suspend fun fetchGooglePlacesNew(
            query: String,
            near: GeoPoint?,
            language: String,
            apiKey: String,
            packageName: String,
            certSha1: String?
        ): List<PlaceResult> = withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) return@withContext emptyList()
            val body = JSONObject().apply {
                put("textQuery", query.trim())
                put("languageCode", if (language.startsWith("ar")) "ar" else "en")
                put("maxResultCount", 8)
                if (near != null) {
                    put("locationBias", JSONObject().apply {
                        put("circle", JSONObject().apply {
                            put("center", JSONObject().apply {
                                put("latitude", near.lat)
                                put("longitude", near.lon)
                            })
                            put("radius", 50_000.0)
                        })
                    })
                }
            }.toString()

            val headers = buildMap {
                put("Content-Type", "application/json; charset=UTF-8")
                put("Accept", "application/json")
                put("X-Goog-Api-Key", apiKey)
                put("X-Goog-FieldMask", GOOGLE_TEXT_SEARCH_FIELD_MASK)
                put("X-Android-Package", packageName)
                if (!certSha1.isNullOrBlank()) {
                    put("X-Android-Cert", certSha1)
                }
            }
            val res = SahlHttpClient.request(
                url = "https://places.googleapis.com/v1/places:searchText",
                method = "POST",
                headers = headers,
                body = body,
                connectTimeoutMs = NETWORK_TIMEOUT_MS,
                readTimeoutMs = NETWORK_TIMEOUT_MS,
                maxRetries = 1
            )
            parseGooglePlacesHttpResponse(res.code, res.body)
        }

        internal fun buildGoogleAutocompleteRequestBody(
            query: String,
            biasPoint: GeoPoint?,
            origin: GeoPoint?,
            language: String,
            sessionToken: String,
            countryCode: String? = null
        ): JSONObject = JSONObject().apply {
            put("input", query.trim())
            put("sessionToken", sessionToken)
            put("languageCode", if (language.startsWith("ar")) "ar" else "en")
            val iso = countryCode?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 }
            if (iso != null) {
                // regionCode biases formatting/results without restricting global searches.
                put("regionCode", iso)
            }
            if (biasPoint != null) {
                put("locationBias", JSONObject().apply {
                    put("circle", JSONObject().apply {
                        put("center", JSONObject().apply {
                            put("latitude", biasPoint.lat)
                            put("longitude", biasPoint.lon)
                        })
                        put("radius", 50_000.0)
                    })
                })
            }
            if (origin != null) {
                put("origin", JSONObject().apply {
                    put("latitude", origin.lat)
                    put("longitude", origin.lon)
                })
            }
        }

        internal fun buildGoogleAutocompleteHeaders(
            apiKey: String,
            packageName: String,
            certSha1: String?,
            fieldMask: String = GOOGLE_AUTOCOMPLETE_FIELD_MASK
        ): Map<String, String> = buildMap {
            put("Content-Type", "application/json; charset=UTF-8")
            put("Accept", "application/json")
            put("X-Goog-Api-Key", apiKey)
            put("X-Goog-FieldMask", fieldMask)
            put("X-Android-Package", packageName)
            if (!certSha1.isNullOrBlank()) {
                put("X-Android-Cert", certSha1)
            }
        }

        internal fun parseGoogleAutocompleteHttpResponse(httpCode: Int, body: String): List<PlaceResult> {
            val parsedRoot = runCatching { JSONObject(body) }.getOrNull()
            val errorObj = parsedRoot?.optJSONObject("error")
            val errorStatus = errorObj?.optString("status")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("status")?.takeIf { it.isNotBlank() }
            val errorMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("error_message")?.takeIf { it.isNotBlank() }

            if (httpCode !in 200..299) {
                throw GooglePlacesApiException(
                    httpCode = httpCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places HTTP $httpCode"
                )
            }
            if (errorObj != null) {
                val errCode = errorObj.optInt("code", httpCode)
                throw GooglePlacesApiException(
                    httpCode = errCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places error: ${errorStatus ?: errCode}"
                )
            }
            return parseGoogleAutocompleteResponse(body)
        }

        internal fun parseGoogleAutocompleteResponse(json: String): List<PlaceResult> {
            val root = JSONObject(json)
            val suggestions = root.optJSONArray("suggestions") ?: return emptyList()
            return buildList {
                for (i in 0 until suggestions.length()) {
                    val suggestion = suggestions.optJSONObject(i) ?: continue
                    val pred = suggestion.optJSONObject("placePrediction") ?: continue
                    val placeId = pred.optString("placeId").trim()
                    if (placeId.isEmpty()) continue

                    val structured = pred.optJSONObject("structuredFormat")
                    val mainText = structured?.optJSONObject("mainText")?.optString("text")?.trim().orEmpty()
                    val secondaryText = structured?.optJSONObject("secondaryText")?.optString("text")?.trim().orEmpty()
                    val fullText = pred.optJSONObject("text")?.optString("text")?.trim().orEmpty()

                    val name = mainText.ifBlank {
                        fullText.substringBefore(',').trim().ifBlank { fullText }
                    }
                    if (name.isBlank()) continue

                    val address = secondaryText.ifBlank {
                        if (fullText.isNotBlank() && !fullText.equals(name, ignoreCase = true)) {
                            fullText.removePrefix(name).trimStart(',', ' ', '-', '،').trim()
                        } else {
                            ""
                        }
                    }

                    val distanceMeters = if (pred.has("distanceMeters") && !pred.isNull("distanceMeters")) {
                        pred.optDouble("distanceMeters", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
                    } else {
                        null
                    }

                    val typesArr = pred.optJSONArray("types")
                    val category = extractReadablePlaceType(typesArr)

                    add(
                        SearchCoordinateHelper.sanitizeSubtitle(
                            PlaceResult(
                                id = "gplaces:$placeId",
                                name = name,
                                address = address,
                                point = GeoPoint(0.0, 0.0),
                                distanceMeters = distanceMeters,
                                category = category,
                                googlePlaceId = placeId,
                                needsCoordinatesLookup = true
                            )
                        )
                    )
                }
            }
        }

        private fun extractReadablePlaceType(types: JSONArray?): String? {
            if (types == null) return null
            for (i in 0 until types.length()) {
                val raw = types.optString(i).trim().lowercase(Locale.ROOT)
                if (raw.isEmpty() || raw in GENERIC_PLACE_TYPES) continue
                return raw.replace('_', ' ')
                    .split(' ')
                    .filter { it.isNotEmpty() }
                    .joinToString(" ") { word ->
                        word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString() }
                    }
            }
            return null
        }

        internal fun buildGooglePlaceDetailsUrl(
            placeId: String,
            language: String,
            sessionToken: String
        ): String {
            val encodedId = URLEncoder.encode(placeId.trim(), "UTF-8")
            val encodedToken = URLEncoder.encode(sessionToken, "UTF-8")
            val lang = if (language.startsWith("ar")) "ar" else "en"
            return "https://places.googleapis.com/v1/places/$encodedId?languageCode=$lang&sessionToken=$encodedToken"
        }

        internal fun buildGooglePlaceDetailsHeaders(
            apiKey: String,
            packageName: String,
            certSha1: String?
        ): Map<String, String> = buildMap {
            put("Accept", "application/json")
            put("X-Goog-Api-Key", apiKey)
            put("X-Goog-FieldMask", GOOGLE_PLACE_DETAILS_FIELD_MASK)
            put("X-Android-Package", packageName)
            if (!certSha1.isNullOrBlank()) {
                put("X-Android-Cert", certSha1)
            }
        }

        internal fun parseGooglePlaceDetailsHttpResponse(httpCode: Int, body: String): PlaceResult? {
            val parsedRoot = runCatching { JSONObject(body) }.getOrNull()
            val errorObj = parsedRoot?.optJSONObject("error")
            val errorStatus = errorObj?.optString("status")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("status")?.takeIf { it.isNotBlank() }
            val errorMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: parsedRoot?.optString("error_message")?.takeIf { it.isNotBlank() }

            if (httpCode !in 200..299) {
                throw GooglePlacesApiException(
                    httpCode = httpCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places HTTP $httpCode"
                )
            }
            if (errorObj != null) {
                val errCode = errorObj.optInt("code", httpCode)
                throw GooglePlacesApiException(
                    httpCode = errCode,
                    apiStatus = errorStatus,
                    message = errorMsg ?: "Google Places error: ${errorStatus ?: errCode}"
                )
            }
            return parseGooglePlaceDetailsResponse(body)
        }

        internal fun parseGooglePlaceDetailsResponse(json: String): PlaceResult? {
            val item = JSONObject(json)
            val loc = item.optJSONObject("location") ?: return null
            val lat = loc.optDouble("latitude", Double.NaN)
            val lon = loc.optDouble("longitude", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) return null

            val googlePlaceId = item.optString("id").trim().takeIf { it.isNotBlank() }
            val name = item.optJSONObject("displayName")?.optString("text")?.trim().orEmpty()
                .ifBlank { "${"%.4f".format(Locale.US, lat)}, ${"%.4f".format(Locale.US, lon)}" }
            val address = item.optString("formattedAddress").trim()
                .ifBlank { item.optString("shortFormattedAddress").trim() }
            val category = item.optJSONObject("primaryTypeDisplayName")
                ?.optString("text")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val resultId = if (googlePlaceId != null) {
                "gplaces:$googlePlaceId"
            } else {
                "gplaces:${"%.5f".format(Locale.US, lat)},${"%.5f".format(Locale.US, lon)}"
            }
            return SearchCoordinateHelper.sanitizeSubtitle(
                PlaceResult(
                    id = resultId,
                    name = name,
                    address = address,
                    point = GeoPoint(lat, lon),
                    category = category,
                    googlePlaceId = googlePlaceId,
                    needsCoordinatesLookup = false
                )
            )
        }

        private suspend fun fetchGoogleAutocompleteNew(
            query: String,
            near: GeoPoint?,
            origin: GeoPoint?,
            language: String,
            apiKey: String,
            sessionToken: String,
            countryCode: String?,
            packageName: String,
            certSha1: String?
        ): List<PlaceResult> = withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) return@withContext emptyList()
            val body = buildGoogleAutocompleteRequestBody(query, near, origin, language, sessionToken, countryCode).toString()
            val headers = buildGoogleAutocompleteHeaders(apiKey, packageName, certSha1)
            val res = SahlHttpClient.request(
                url = "https://places.googleapis.com/v1/places:autocomplete",
                method = "POST",
                headers = headers,
                body = body,
                connectTimeoutMs = NETWORK_TIMEOUT_MS,
                readTimeoutMs = NETWORK_TIMEOUT_MS,
                maxRetries = 1
            )
            parseGoogleAutocompleteHttpResponse(res.code, res.body)
        }

        private suspend fun fetchGooglePlaceDetailsNew(
            placeId: String,
            language: String,
            apiKey: String,
            sessionToken: String,
            packageName: String,
            certSha1: String?
        ): PlaceResult? = withContext(Dispatchers.IO) {
            if (apiKey.isBlank() || placeId.isBlank()) return@withContext null
            val url = buildGooglePlaceDetailsUrl(placeId, language, sessionToken)
            val headers = buildGooglePlaceDetailsHeaders(apiKey, packageName, certSha1)
            val res = SahlHttpClient.request(
                url = url,
                method = "GET",
                headers = headers,
                connectTimeoutMs = NETWORK_TIMEOUT_MS,
                readTimeoutMs = NETWORK_TIMEOUT_MS,
                maxRetries = 1
            )
            parseGooglePlaceDetailsHttpResponse(res.code, res.body)
        }

        suspend fun testGooglePlacesKey(
            context: Context,
            apiKey: String
        ): GooglePlacesKeyTestResult = withContext(Dispatchers.IO) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                return@withContext GooglePlacesKeyTestResult(
                    isOk = false,
                    status = GooglePlacesDiagnosticStatus.INVALID_KEY,
                    httpCode = null,
                    detail = "Key is empty"
                )
            }
            resetGlobalGooglePlacesCooldown()
            val appContext = context.applicationContext
            val packageName = appContext.packageName
            val certSha1 = readSigningCertSha1(appContext, packageName)
            val body = JSONObject().apply {
                put("input", "Doha")
                put("languageCode", "en")
            }.toString()
            val headers = buildGoogleAutocompleteHeaders(
                apiKey = trimmed,
                packageName = packageName,
                certSha1 = certSha1,
                fieldMask = "suggestions.placePrediction.placeId"
            )
            return@withContext try {
                val res = SahlHttpClient.request(
                    url = "https://places.googleapis.com/v1/places:autocomplete",
                    method = "POST",
                    headers = headers,
                    body = body,
                    connectTimeoutMs = NETWORK_TIMEOUT_MS,
                    readTimeoutMs = NETWORK_TIMEOUT_MS,
                    maxRetries = 0
                )
                parseGoogleAutocompleteHttpResponse(res.code, res.body)
                GooglePlacesKeyTestResult(
                    isOk = true,
                    status = GooglePlacesDiagnosticStatus.OK,
                    httpCode = res.code,
                    detail = "Connected"
                )
            } catch (e: GooglePlacesApiException) {
                val classified = classifyGooglePlacesError(e.httpCode, e.apiStatus, e.message)
                GooglePlacesKeyTestResult(
                    isOk = false,
                    status = classified,
                    httpCode = e.httpCode,
                    detail = e.message ?: "HTTP ${e.httpCode}"
                )
            } catch (e: Exception) {
                GooglePlacesKeyTestResult(
                    isOk = false,
                    status = GooglePlacesDiagnosticStatus.NETWORK_ERROR,
                    httpCode = null,
                    detail = e.message ?: "Network error"
                )
            }
        }

        private suspend fun httpGetJson(urlString: String): String {
            val res = SahlHttpClient.request(
                url = urlString,
                method = "GET",
                headers = mapOf(
                    "Accept" to "application/json",
                    "User-Agent" to USER_AGENT
                ),
                connectTimeoutMs = NETWORK_TIMEOUT_MS,
                readTimeoutMs = NETWORK_TIMEOUT_MS,
                maxRetries = 1
            )
            if (res.code !in 200..299) {
                throw IllegalStateException("HTTP ${res.code}")
            }
            return res.body
        }

        @Suppress("DEPRECATION")
        internal fun readSigningCertSha1(context: Context, packageName: String): String? = runCatching {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo ?: return@runCatching null
                if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
            } else {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val certBytes = signatures?.firstOrNull()?.toByteArray() ?: return@runCatching null
            val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
            digest.joinToString("") { "%02X".format(it) }
        }.getOrNull()
    }
}
