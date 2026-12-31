package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class TomTomQuotaException(message: String) : IllegalStateException(message)
class TomTomAuthException(message: String) : IllegalStateException(message)

/**
 * Lightweight zero-dependency TomTom REST client for:
 * - Fuzzy place search & category search (Arabic & English)
 * - Along-route corridor POI search (Mosque, Fuel, Pharmacy, Coffee)
 * - Reverse geocoding
 * - Live traffic-aware routing with optional intermediate waypoints & alternatives
 * - Live Traffic Incidents v5 (/traffic/services/5/incidentDetails)
 */
class TomTomClient {

    data class ReverseGeocodeDetails(
        val place: PlaceResult,
        val speedLimitKmh: Int? = null,
        val countryCode: String? = null,
        val roadClass: com.sahl.maps.nav.RoadClass = com.sahl.maps.nav.RoadClass.UNKNOWN
    )

    suspend fun search(
        query: String,
        near: GeoPoint?,
        language: String,
        apiKey: String,
        autoWiden: Boolean = true,
        countrySet: String? = null
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        executeLocalFirstSearch(
            query = query,
            near = near,
            language = language,
            apiKey = apiKey,
            countrySet = countrySet,
            allowGlobalFallback = autoWiden
        ) { url ->
            parseSearchResponse(httpGet(url, connectTimeoutMs = 4_000, readTimeoutMs = 4_000))
        }
    }

    suspend fun searchCategory(
        categoryQuery: String,
        near: GeoPoint,
        language: String,
        apiKey: String,
        radiusMeters: Int = 15000
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        val encoded = URLEncoder.encode(categoryQuery.trim(), "UTF-8")
        val url = "https://api.tomtom.com/search/2/poiSearch/$encoded.json" +
            "?key=$apiKey&limit=8&lat=${near.lat}&lon=${near.lon}&radius=$radiusMeters&openingHours=nextSevenDays&language=$language"
        runCatching { parseSearchResponse(httpGet(url)) }
    }

    /**
     * Corridor POI search sampled by distance along the remaining route polyline,
     * deduplicated and annotated with accurate along-route distance and detour estimates.
     */
    suspend fun searchAlongRoute(
        categoryQuery: String,
        remainingPoints: List<GeoPoint>,
        language: String,
        apiKey: String
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        if (remainingPoints.isEmpty()) return@withContext Result.success(emptyList())

        val sampleAnchors = samplePointsAlongRouteByDistance(remainingPoints)
        val combined = LinkedHashMap<String, PlaceResult>()
        var anySuccess = false
        var lastError: Throwable? = null
        coroutineScope {
            val deferreds = sampleAnchors.map { anchor ->
                async {
                    searchCategory(categoryQuery, anchor, language, apiKey, radiusMeters = 3500)
                }
            }
            deferreds.awaitAll().forEach { res ->
                res.onSuccess { list ->
                    anySuccess = true
                    list.forEach { p -> combined.putIfAbsent(p.id, p) }
                }.onFailure { err ->
                    lastError = err
                }
            }
        }
        if (!anySuccess && lastError != null) {
            return@withContext Result.failure(lastError!!)
        }
        Result.success(
            rankAlongRouteCandidates(
                candidates = combined.values.toList(),
                routePoints = remainingPoints,
                maxDetourMeters = 3500,
                limit = 10
            )
        )
    }

    suspend fun calculateRoute(
        origin: GeoPoint,
        destination: PlaceResult,
        language: String,
        apiKey: String
    ): Result<RoutePlan> = calculateRoutes(origin, destination, language, apiKey, maxAlternatives = 0)
        .map { it.first() }

    suspend fun calculateRoutes(
        origin: GeoPoint,
        destination: PlaceResult,
        language: String,
        apiKey: String,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        avoidUnpaved: Boolean = false,
        travelMode: TravelMode = TravelMode.CAR,
        maxAlternatives: Int = 2,
        waypoints: List<GeoPoint> = emptyList(),
        vehicleHeadingDeg: Int? = null
    ): Result<List<RoutePlan>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        val url = buildRouteUrl(
            origin = origin,
            destination = destination.point,
            waypoints = waypoints,
            vehicleHeadingDeg = vehicleHeadingDeg,
            language = language,
            apiKey = apiKey,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            avoidFerries = avoidFerries,
            avoidUnpaved = avoidUnpaved,
            travelMode = travelMode,
            maxAlternatives = if (waypoints.isNotEmpty()) 0 else maxAlternatives
        )
        val isAr = language.startsWith("ar", ignoreCase = true)
        runCatching { parseRoutesResponse(httpGet(url), destination, isArabic = isAr) }
            .onFailure { if (it is CancellationException) throw it }
    }

    suspend fun fetchTrafficIncidents(
        minLon: Double,
        minLat: Double,
        maxLon: Double,
        maxLat: Double,
        language: String,
        apiKey: String
    ): Result<List<TrafficIncident>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.success(emptyList())
        val centerLat = (minLat + maxLat) * 0.5
        val centerLon = (minLon + maxLon) * 0.5
        val halfLat = ((maxLat - minLat) * 0.5).coerceIn(0.005, 0.375)
        val halfLon = ((maxLon - minLon) * 0.5).coerceIn(0.005, 0.375)
        val cMinLon = (centerLon - halfLon).coerceIn(-180.0, 180.0)
        val cMaxLon = (centerLon + halfLon).coerceIn(-180.0, 180.0)
        val cMinLat = (centerLat - halfLat).coerceIn(-90.0, 90.0)
        val cMaxLat = (centerLat + halfLat).coerceIn(-90.0, 90.0)
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", cMinLon, cMinLat, cMaxLon, cMaxLat)
        val fields = URLEncoder.encode(
            "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,delay,roadNumbers,events{description}}}}",
            "UTF-8"
        )
        val url = "https://api.tomtom.com/traffic/services/5/incidentDetails" +
            "?key=$apiKey&bbox=$bbox&fields=$fields&language=$language"
        val isAr = language.startsWith("ar", ignoreCase = true)
        runCatching { parseIncidentsResponse(httpGet(url), isArabic = isAr) }
    }

    suspend fun reverseGeocode(
        lat: Double,
        lon: Double,
        language: String,
        apiKey: String
    ): Result<PlaceResult> = reverseGeocodeDetails(lat, lon, language, apiKey).map { it.place }

    suspend fun reverseGeocodeDetails(
        lat: Double,
        lon: Double,
        language: String,
        apiKey: String,
        headingDeg: Int? = null,
        vehicleSpeedKmh: Int = 0
    ): Result<ReverseGeocodeDetails> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.success(
                ReverseGeocodeDetails(
                    place = PlaceResult(
                        id = "pin:$lat,$lon",
                        name = "${String.format(Locale.US, "%.5f", lat)}, ${String.format(Locale.US, "%.5f", lon)}",
                        address = "",
                        point = GeoPoint(lat, lon)
                    )
                )
            )
        }
        val url = buildReverseGeocodeUrl(lat, lon, language, apiKey, headingDeg = headingDeg)
        runCatching {
            parseReverseGeocodeDetails(
                json = httpGet(url, connectTimeoutMs = 4_000, readTimeoutMs = 5_000),
                lat = lat,
                lon = lon,
                vehicleSpeedKmh = vehicleSpeedKmh
            )
        }
    }

    private suspend fun httpGet(
        urlString: String,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000
    ): String {
        val res = SahlHttpClient.request(
            url = urlString,
            method = "GET",
            headers = mapOf("Accept" to "application/json"),
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            maxRetries = 1
        )
        if (res.code !in 200..299) {
            throw when (res.code) {
                401, 403 -> TomTomAuthException("TomTom API key rejected or unauthorized (HTTP ${res.code})")
                429 -> TomTomQuotaException("Daily TomTom API quota reached (HTTP 429)")
                else -> IllegalStateException("TomTom service error (HTTP ${res.code})")
            }
        }
        return res.body
    }

    companion object {

        internal fun samplePointsAlongRouteByDistance(
            routePoints: List<GeoPoint>,
            maxSamples: Int = 5
        ): List<GeoPoint> {
            if (routePoints.isEmpty()) return emptyList()
            if (routePoints.size == 1) return listOf(routePoints.first())
            val geom = GeoMath.precomputeRoute(routePoints)
            val totalM = geom.totalLengthMeters
            if (totalM <= 2_000.0) {
                return listOf(routePoints[routePoints.size / 2])
            }
            val startM = 1_500.0
            val remainingM = (totalM - startM).coerceAtLeast(0.0)
            val intervalM = maxOf(6_500.0, remainingM / (maxSamples - 1).coerceAtLeast(1))
            val anchors = ArrayList<GeoPoint>(maxSamples)
            var d = startM
            while (d < totalM && anchors.size < maxSamples) {
                GeoMath.pointAtDistanceAlongRoute(geom, d)?.first?.let { anchors.add(it) }
                d += intervalM
            }
            if (anchors.isEmpty()) {
                anchors.add(routePoints[routePoints.size / 2])
            }
            return anchors
        }

        internal fun rankAlongRouteCandidates(
            candidates: List<PlaceResult>,
            routePoints: List<GeoPoint>,
            maxDetourMeters: Int = 3500,
            limit: Int = 10
        ): List<PlaceResult> {
            if (candidates.isEmpty() || routePoints.size < 2) return candidates.take(limit)
            return candidates.mapNotNull { place ->
                val snap = GeoMath.snapToPolyline(place.point, routePoints)
                val offRouteM = snap.distanceOffRouteMeters
                if (offRouteM > maxDetourMeters) return@mapNotNull null
                val alongM = kotlin.math.round(snap.distanceAlongRouteMeters).toInt().coerceAtLeast(0)
                val (detourM, detourSec) = if (offRouteM <= 80.0) {
                    0 to 0
                } else {
                    val estDetourM = kotlin.math.round(2.0 * offRouteM * 1.25).toInt()
                    val urbanSpeedMps = 40.0 / 3.6
                    val estDetourSec = kotlin.math.round(estDetourM / urbanSpeedMps + 45.0).toInt().coerceAtLeast(60)
                    estDetourM to estDetourSec
                }
                val enriched = place.copy(
                    distanceMeters = alongM.toDouble(),
                    alongRouteMeters = alongM,
                    detourMeters = detourM,
                    detourSeconds = detourSec
                )
                // Prefer low detour while keeping reasonably soon along-route stops near the top.
                val rankScore = detourM * 2.0 + alongM * 0.15
                enriched to rankScore
            }
                .sortedBy { it.second }
                .map { it.first }
                .take(limit)
        }

        fun buildRouteUrl(
            origin: GeoPoint,
            destination: GeoPoint,
            waypoints: List<GeoPoint> = emptyList(),
            language: String,
            apiKey: String,
            avoidTolls: Boolean = false,
            avoidHighways: Boolean = false,
            avoidFerries: Boolean = false,
            avoidUnpaved: Boolean = false,
            travelMode: TravelMode = TravelMode.CAR,
            maxAlternatives: Int = 2,
            vehicleHeadingDeg: Int? = null
        ): String {
            val allStops = buildList {
                add(origin)
                addAll(waypoints)
                add(destination)
            }
            val coords = allStops.joinToString(":") { "${it.lat},${it.lon}" }
            val isCar = travelMode == TravelMode.CAR
            val avoidParams = if (isCar) {
                buildString {
                    if (avoidTolls) append("&avoid=tollRoads")
                    if (avoidHighways) append("&avoid=motorways")
                    if (avoidFerries) append("&avoid=ferries")
                    if (avoidUnpaved) append("&avoid=unpavedRoads")
                }
            } else ""
            val altParam = if (maxAlternatives > 0 && waypoints.isEmpty()) {
                "&maxAlternatives=${maxAlternatives.coerceAtMost(2)}"
            } else ""
            val trafficParam = if (isCar) "traffic=true&departAt=now" else "traffic=false"
            val sectionParams = if (isCar) "&sectionType=traffic&sectionType=speedLimit&sectionType=lanes&computeTravelTimeFor=all" else ""
            val modeParam = when (travelMode) {
                TravelMode.CAR -> ""
                TravelMode.WALK -> "&travelMode=pedestrian"
                TravelMode.BICYCLE -> "&travelMode=bicycle"
            }
            val headingParam = if (isCar) {
                vehicleHeadingDeg?.let { "&vehicleHeading=${((it % 360) + 360) % 360}" }.orEmpty()
            } else ""
            return "https://api.tomtom.com/routing/1/calculateRoute/$coords/json" +
                "?key=$apiKey&$trafficParam&routeType=fastest&routeRepresentation=polyline&instructionsType=text" +
                "$sectionParams&language=$language$avoidParams$altParam$modeParam$headingParam"
        }

        fun parseIncidentsResponse(json: String, isArabic: Boolean = false): List<TrafficIncident> {
            val root = JSONObject(json)
            val arr = root.optJSONArray("incidents") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val geom = item.optJSONObject("geometry") ?: continue
                    val coords = geom.optJSONArray("coordinates") ?: continue
                    val geomType = geom.optString("type")
                    val pt = when (geomType) {
                        "Point" -> {
                            val lon = coords.optDouble(0, Double.NaN)
                            val lat = coords.optDouble(1, Double.NaN)
                            if (lat.isNaN() || lon.isNaN()) null else GeoPoint(lat, lon)
                        }
                        "LineString" -> {
                            val first = coords.optJSONArray(0)
                            val lon = first?.optDouble(0, Double.NaN) ?: Double.NaN
                            val lat = first?.optDouble(1, Double.NaN) ?: Double.NaN
                            if (lat.isNaN() || lon.isNaN()) null else GeoPoint(lat, lon)
                        }
                        else -> null
                    } ?: continue

                    val props = item.optJSONObject("properties") ?: continue
                    val id = props.optString("id").ifBlank { "inc_${i}_${pt.lat}_${pt.lon}" }
                    val iconCat = props.optInt("iconCategory", 0)
                    val kind = when (iconCat) {
                        1 -> IncidentKind.ACCIDENT
                        6 -> IncidentKind.JAM
                        7, 8 -> IncidentKind.CLOSURE
                        9 -> IncidentKind.ROADWORK
                        else -> IncidentKind.OTHER
                    }
                    val delay = props.optInt("delay", 0).coerceAtLeast(0)
                    val roadNumbers = props.optJSONArray("roadNumbers")
                    val roadName = if (roadNumbers != null && roadNumbers.length() > 0) {
                        roadNumbers.optString(0, "")
                    } else ""
                    val events = props.optJSONArray("events")
                    val desc = if (events != null && events.length() > 0) {
                        events.optJSONObject(0)?.optString("description").orEmpty()
                    } else ""

                    val fallbackDesc = if (isArabic) {
                        when (kind) {
                            IncidentKind.ACCIDENT -> "حادث مروري"
                            IncidentKind.JAM -> "ازدحام مروري"
                            IncidentKind.CLOSURE -> "إغلاق طريق"
                            IncidentKind.ROADWORK -> "أعمال طريق"
                            IncidentKind.OTHER -> "تنبيه مروري"
                        }
                    } else {
                        when (kind) {
                            IncidentKind.ACCIDENT -> "Accident"
                            IncidentKind.JAM -> "Traffic jam"
                            IncidentKind.CLOSURE -> "Road closed"
                            IncidentKind.ROADWORK -> "Roadwork"
                            IncidentKind.OTHER -> "Traffic alert"
                        }
                    }
                    add(
                        TrafficIncident(
                            id = id,
                            kind = kind,
                            point = pt,
                            description = desc.ifBlank { fallbackDesc },
                            delaySeconds = delay,
                            roadName = roadName
                        )
                    )
                }
            }
        }

        fun buildSearchUrl(
            query: String,
            near: GeoPoint?,
            language: String,
            apiKey: String,
            countrySet: String? = null,
            limit: Int = 10
        ): String {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val nearParams = near?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
            val cleanCountry = countrySet?.trim()?.uppercase(java.util.Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
            val countryParam = cleanCountry?.let { "&countrySet=$it" }.orEmpty()
            return "https://api.tomtom.com/search/2/search/$encoded.json" +
                "?key=$apiKey&limit=$limit&typeahead=true&idxSet=POI,PAD,Addr,Str,Geo&openingHours=nextSevenDays&language=$language$nearParams$countryParam"
        }

        /**
         * Executes local-country-biased TomTom Fuzzy Search first (passing both `lat`/`lon`
         * and `countrySet=<ISO>`). Falls back to global search (still passing `lat`/`lon`)
         * ONLY if the local search returns 0 results. Ranks nearby results first.
         */
        suspend fun executeLocalFirstSearch(
            query: String,
            near: GeoPoint?,
            language: String,
            apiKey: String,
            countrySet: String?,
            allowGlobalFallback: Boolean = true,
            fetcher: suspend (url: String) -> List<PlaceResult>
        ): Result<List<PlaceResult>> {
            val cleanCountry = countrySet?.trim()?.uppercase(java.util.Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
            val localUrl = buildSearchUrl(query, near, language, apiKey, countrySet = cleanCountry)
            val localRes = runCatching { fetcher(localUrl) }
            val localList = localRes.getOrNull()
            if (localList != null && localList.isNotEmpty()) {
                return Result.success(rankNearbyFirst(localList, near))
            }
            if (allowGlobalFallback && cleanCountry != null) {
                val globalUrl = buildSearchUrl(query, near, language, apiKey, countrySet = null)
                val globalRes = runCatching { fetcher(globalUrl) }
                val globalList = globalRes.getOrNull()
                if (globalList != null) {
                    return Result.success(rankNearbyFirst(globalList, near))
                }
            }
            return localRes.map { rankNearbyFirst(it, near) }
        }

        fun rankNearbyFirst(places: List<PlaceResult>, near: GeoPoint?): List<PlaceResult> {
            val deduped = SearchCoordinateHelper.deduplicatePlaces(places)
            if (near == null || deduped.size <= 1) return deduped
            return deduped
                .map { p ->
                    val d = p.distanceMeters ?: GeoMath.distanceMeters(near, p.point)
                    p.copy(distanceMeters = d)
                }
                .sortedBy { it.distanceMeters ?: Double.MAX_VALUE }
        }

        fun parseSpeedLimitKmh(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim().uppercase(java.util.Locale.ROOT)
            val numMatch = Regex("""(\d+(?:\.\d+)?)""").find(cleaned) ?: return null
            val value = numMatch.groupValues[1].toDoubleOrNull() ?: return null
            if (!value.isFinite() || value <= 0.0) return null
            val kmh = if (cleaned.contains("MPH")) value * 1.60934 else value
            return kotlin.math.round(kmh).toInt().takeIf { it in 5..200 }
        }

        fun buildReverseGeocodeUrl(
            lat: Double,
            lon: Double,
            language: String,
            apiKey: String,
            headingDeg: Int? = null
        ): String {
            val headingParam = headingDeg?.let { "&heading=${((it % 360) + 360) % 360}" }.orEmpty()
            return "https://api.tomtom.com/search/2/reverseGeocode/$lat,$lon.json" +
                "?key=$apiKey&language=$language&returnSpeedLimit=true&returnRoadUse=true$headingParam"
        }

        fun parseReverseGeocodeDetails(
            json: String,
            lat: Double,
            lon: Double,
            vehicleSpeedKmh: Int = 0
        ): ReverseGeocodeDetails {
            val root = JSONObject(json)
            val addresses = root.optJSONArray("addresses")
            val parsedEntries = buildList {
                if (addresses != null) {
                    for (i in 0 until addresses.length()) {
                        val item = addresses.optJSONObject(i) ?: continue
                        val addr = item.optJSONObject("address")
                        val freeform = addr?.optString("freeformAddress").orEmpty()
                        val street = addr?.optString("streetNameAndNumber")?.takeIf { it.isNotBlank() }
                            ?: addr?.optString("streetName")?.takeIf { it.isNotBlank() }
                            ?: addr?.optString("municipalitySubdivision")?.takeIf { it.isNotBlank() }
                        val name = street ?: freeform.ifBlank {
                            "${String.format(Locale.US, "%.5f", lat)}, ${String.format(Locale.US, "%.5f", lon)}"
                        }
                        val speedLimitKmh = parseSpeedLimitKmh(addr?.optString("speedLimit"))
                            ?: parseSpeedLimitKmh(item.optString("speedLimit"))
        val safeSpeedLimitKmh = com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(
            speedLimitKmh, lat, lon
        )
                        val countryCode = addr?.optString("countryCode")?.trim()?.uppercase(java.util.Locale.ROOT)
                            ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
                        val roadUseArr = item.optJSONArray("roadUse") ?: addr?.optJSONArray("roadUse")
                        val roadUses = buildList {
                            if (roadUseArr != null) {
                                for (r in 0 until roadUseArr.length()) {
                                    roadUseArr.optString(r)?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }
                        }
                        val roadClass = com.sahl.maps.nav.RoadClass.fromTomTomRoadUse(roadUses)
                        add(
                            ReverseGeocodeDetails(
                                place = PlaceResult(
                                    id = "pin:$lat,$lon",
                                    name = name,
                                    address = freeform,
                                    point = GeoPoint(lat, lon)
                                ),
                                speedLimitKmh = safeSpeedLimitKmh,
                                countryCode = countryCode,
                                roadClass = roadClass
                            )
                        )
                    }
                }
            }
            if (parsedEntries.isEmpty()) {
                return ReverseGeocodeDetails(
                    place = PlaceResult(
                        id = "pin:$lat,$lon",
                        name = "${String.format(Locale.US, "%.5f", lat)}, ${String.format(Locale.US, "%.5f", lon)}",
                        address = "",
                        point = GeoPoint(lat, lon)
                    )
                )
            }
            if (parsedEntries.size > 1 && vehicleSpeedKmh > com.sahl.maps.nav.SpeedHudPolicy.EXPRESSWAY_GUARD_SPEED_KMH) {
                parsedEntries.firstOrNull { it.roadClass.isExpressway && it.speedLimitKmh != null }?.let { return it }
                parsedEntries.firstOrNull { !it.roadClass.isServiceOrLocal && it.speedLimitKmh != null }?.let { return it }
            }
            return parsedEntries.first()
        }

        fun parseReverseGeocodeResponse(json: String, lat: Double, lon: Double): PlaceResult =
            parseReverseGeocodeDetails(json, lat, lon).place

        fun parseSearchResponse(json: String): List<PlaceResult> {
            val root = JSONObject(json)
            val results = root.optJSONArray("results") ?: return emptyList()
            return buildList {
                for (i in 0 until results.length()) {
                    val item = results.getJSONObject(i)
                    val pos = item.optJSONObject("position") ?: continue
                    val lat = pos.optDouble("lat", Double.NaN)
                    val lon = pos.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) continue

                    val poi = item.optJSONObject("poi")
                    val addr = item.optJSONObject("address")
                    val freeform = addr?.optString("freeformAddress").orEmpty()
                    val name = poi?.optString("name")?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("municipalitySubdivision")?.takeIf { it.isNotBlank() }
                        ?: freeform.ifBlank { "${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lon)}" }
                    val category = poi?.optJSONArray("categories")?.optString(0)?.takeIf { it.isNotBlank() }
                    val dist = if (item.has("dist")) item.optDouble("dist").takeIf { !it.isNaN() && it >= 0.0 } else null
                    val phone = poi?.optString("phone")?.trim()?.takeIf { it.isNotBlank() }
                    val website = poi?.optString("url")?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                        if (raw.startsWith("http://", ignoreCase = true) ||
                            raw.startsWith("https://", ignoreCase = true)
                        ) raw else "https://$raw"
                    }
                    val brand = poi?.optJSONArray("brands")
                        ?.optJSONObject(0)
                        ?.optString("name")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    val openingHours = parseOpeningHours(poi)

                    add(
                        PlaceResult(
                            id = item.optString("id", "$lat,$lon"),
                            name = name,
                            address = freeform,
                            point = GeoPoint(lat, lon),
                            distanceMeters = dist,
                            category = category,
                            phone = phone,
                            website = website,
                            openingHours = openingHours,
                            brand = brand
                        )
                    )
                }
            }
        }

        private fun parseOpeningHours(
            poi: JSONObject?,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): List<OpeningRange> {
            val ranges = poi?.optJSONObject("openingHours")?.optJSONArray("timeRanges") ?: return emptyList()
            return buildList {
                for (i in 0 until ranges.length()) {
                    val rangeObj = ranges.optJSONObject(i) ?: continue
                    val parsed = runCatching {
                        val startMillis = parseTomTomDateTime(rangeObj.optJSONObject("startTime"), zoneId)
                        val endMillis = parseTomTomDateTime(rangeObj.optJSONObject("endTime"), zoneId)
                        if (startMillis != null && endMillis != null && endMillis >= startMillis) {
                            OpeningRange(startMillis, endMillis)
                        } else null
                    }.getOrNull()
                    if (parsed != null) add(parsed)
                }
            }
        }

        private fun parseTomTomDateTime(obj: JSONObject?, zoneId: ZoneId): Long? {
            if (obj == null) return null
            val dateStr = obj.optString("date").trim()
            if (dateStr.isEmpty()) return null
            val hour = obj.optInt("hour", -1)
            val minute = obj.optInt("minute", -1)
            if (hour !in 0..23 || minute !in 0..59) return null
            val date = LocalDate.parse(dateStr)
            val time = LocalTime.of(hour, minute)
            return ZonedDateTime.of(date, time, zoneId).toInstant().toEpochMilli()
        }

        fun parseRouteResponse(json: String, destination: PlaceResult, isArabic: Boolean = false): RoutePlan =
            parseRoutesResponse(json, destination, isArabic = isArabic).first()

        fun parseRoutesResponse(json: String, destination: PlaceResult, isArabic: Boolean = false): List<RoutePlan> {
            val root = JSONObject(json)
            val routes = root.optJSONArray("routes")
                ?: throw IllegalStateException("No routes in response")
            if (routes.length() == 0) throw IllegalStateException("Empty routes array")

            return buildList {
                for (r in 0 until routes.length()) {
                    add(parseSingleRoute(routes.getJSONObject(r), destination, isArabic = isArabic))
                }
            }
        }

        private fun parseSingleRoute(route: JSONObject, destination: PlaceResult, isArabic: Boolean = false): RoutePlan {
            val summary = route.getJSONObject("summary")
            val lengthMeters = summary.optInt("lengthInMeters", 0)
            val travelTimeSeconds = summary.optInt("travelTimeInSeconds", 0)
            val rawTrafficDelay = summary.optInt("trafficDelayInSeconds", 0).coerceAtLeast(0)
            val noTrafficSec = summary.optInt("noTrafficTravelTimeInSeconds", 0).coerceAtLeast(0)
            val trafficDelaySeconds = if (rawTrafficDelay > 0) {
                rawTrafficDelay
            } else if (noTrafficSec > 0 && travelTimeSeconds > noTrafficSec) {
                travelTimeSeconds - noTrafficSec
            } else {
                0
            }

            val points = mutableListOf<GeoPoint>()
            val indexRemap = ArrayList<Int>()
            val parsedLegs = mutableListOf<RouteLeg>()
            val legs = route.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    val legObj = legs.getJSONObject(l)
                    val legPoints = legObj.optJSONArray("points")
                    if (legPoints != null) {
                        for (p in 0 until legPoints.length()) {
                            val pt = legPoints.getJSONObject(p)
                            val gp = GeoPoint(pt.getDouble("latitude"), pt.getDouble("longitude"))
                            val last = points.lastOrNull()
                            if (last != null && GeoMath.distanceMeters(last, gp) < 0.25) {
                                indexRemap.add(points.lastIndex)
                            } else {
                                points.add(gp)
                                indexRemap.add(points.lastIndex)
                            }
                        }
                    }
                    val legSummary = legObj.optJSONObject("summary")
                    val legDist = legSummary?.optInt("lengthInMeters", 0)?.coerceAtLeast(0) ?: 0
                    val legDur = legSummary?.optInt("travelTimeInSeconds", 0)?.coerceAtLeast(0) ?: 0
                    parsedLegs.add(
                        RouteLeg(
                            distanceMeters = legDist,
                            durationSeconds = legDur,
                            endPointIndex = points.lastIndex.coerceAtLeast(-1)
                        )
                    )
                }
            }
            fun remapIdx(rawIdx: Int): Int =
                if (indexRemap.isEmpty()) 0 else indexRemap[rawIdx.coerceIn(0, indexRemap.lastIndex)]

            val steps = mutableListOf<NavStep>()
            val guidance = route.optJSONObject("guidance")
            val instructions = guidance?.optJSONArray("instructions")
            if (instructions != null) {
                for (i in 0 until instructions.length()) {
                    val ins = instructions.getJSONObject(i)
                    val ptObj = ins.optJSONObject("point") ?: continue
                    val pt = GeoPoint(ptObj.getDouble("latitude"), ptObj.getDouble("longitude"))
                    val rawManeuver = ins.optString("maneuver", "")
                    val message = ins.optString("message").trim().ifBlank {
                        humanizeManeuver(rawManeuver, isArabic = isArabic)
                    }
                    val street = ins.optString("street", "")
                    val turnAngleDeg = if (ins.has("turnAngleInDecimalDegrees")) {
                        ins.optDouble("turnAngleInDecimalDegrees", Double.NaN)
                            .takeIf { it.isFinite() }?.toFloat()
                    } else null
                    val maneuver = mapManeuver(rawManeuver, turnAngleDeg = turnAngleDeg, instruction = message)
                    val rawExitNum = if (ins.has("roundaboutExitNumber")) {
                        ins.optInt("roundaboutExitNumber").takeIf { it > 0 }
                    } else null
                    val exitNum = rawExitNum ?: if (maneuver == ManeuverKind.ROUNDABOUT) {
                        com.sahl.maps.nav.RoundaboutExitHelper.extractExitNumber(message)
                    } else null
                    val parsedLanes = parseLanes(ins.optJSONArray("lanes"))
                    val roadNumbersArr = ins.optJSONArray("roadNumbers")
                    val roadNumbers = if (roadNumbersArr != null) {
                        buildList {
                            for (r in 0 until roadNumbersArr.length()) {
                                roadNumbersArr.optString(r).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                            }
                        }
                    } else emptyList()
                    val rawSignpost = ins.optString("signpostText", "").trim()
                    val rawHighwayExit = ins.optString("exitNumber", "").trim()
                    val exitNumber = com.sahl.maps.nav.HighwayExitHelper.resolveExitNumber(
                        explicitExitNumber = rawHighwayExit,
                        signpostText = rawSignpost,
                        instruction = message,
                        roadNumbers = roadNumbers,
                        maneuver = maneuver
                    )
                    val signpostText = com.sahl.maps.nav.HighwayExitHelper.resolveExitSignpost(
                        explicitSignpostText = rawSignpost,
                        street = street,
                        roadNumbers = roadNumbers,
                        instruction = message,
                        maneuver = maneuver
                    )
                    val arrivalSideHint = when (rawManeuver.uppercase(java.util.Locale.ROOT)) {
                        "ARRIVE_LEFT", "WAYPOINT_LEFT" -> DestinationSide.LEFT
                        "ARRIVE_RIGHT", "WAYPOINT_RIGHT" -> DestinationSide.RIGHT
                        else -> null
                    }
                    steps.add(
                        NavStep(
                            point = pt,
                            routeOffsetMeters = ins.optInt("routeOffsetInMeters", 0),
                            maneuver = maneuver,
                            instruction = message,
                            street = street,
                            roundaboutExitNumber = exitNum,
                            lanes = parsedLanes,
                            routeOffsetSeconds = if (ins.has("routeOffsetInSeconds")) ins.optInt("routeOffsetInSeconds", -1)
                            else if (ins.has("travelTimeInSeconds")) ins.optInt("travelTimeInSeconds", -1) else -1,
                            roadNumbers = roadNumbers,
                            signpostText = signpostText,
                            exitNumber = exitNumber,
                            arrivalSideHint = arrivalSideHint
                        )
                    )
                }
            }

            val cumulativeDist = DoubleArray(points.size)
            for (pi in 1 until points.size) {
                cumulativeDist[pi] = cumulativeDist[pi - 1] + GeoMath.distanceMeters(points[pi - 1], points[pi])
            }
            val geomLen = cumulativeDist.lastOrNull()?.takeIf { it > 1.0 } ?: lengthMeters.toDouble().coerceAtLeast(1.0)
            val laneOffsetScale = if (lengthMeters > 0) lengthMeters.toDouble() / geomLen else 1.0

            val trafficSections = mutableListOf<TrafficSection>()
            val speedLimitSections = mutableListOf<SpeedLimitSection>()
            val sections = route.optJSONArray("sections")
            if (sections != null) {
                for (s in 0 until sections.length()) {
                    val sec = sections.getJSONObject(s)
                    val type = sec.optString("sectionType")
                    val rawStart = sec.optInt("startPointIndex", 0)
                    val rawEnd = sec.optInt("endPointIndex", 0)
                    val sIdx = remapIdx(rawStart)
                    var eIdx = remapIdx(rawEnd)
                    if (eIdx <= sIdx && rawEnd > rawStart && points.size >= 2 && sIdx < points.lastIndex) {
                        eIdx = sIdx + 1
                    }
                    if (type.equals("TRAFFIC", ignoreCase = true)) {
                        val mag = sec.optInt("magnitudeOfDelay", 0)
                        val secDelay = sec.optInt("delayInSeconds", 0).coerceAtLeast(0)
                        val simpleCat = sec.optString("simpleCategory", "")
                        val level = mapTrafficLevel(
                            magnitudeOfDelay = mag,
                            delaySeconds = secDelay,
                            simpleCategory = simpleCat,
                            routeTrafficDelaySeconds = trafficDelaySeconds
                        )
                        if (level != CongestionLevel.CLEAR && eIdx > sIdx) {
                            trafficSections.add(
                                TrafficSection(
                                    startPointIndex = sIdx,
                                    endPointIndex = eIdx,
                                    level = level,
                                    delaySeconds = if (secDelay > 0) secDelay else 0
                                )
                            )
                        }
                    } else if (type.equals("SPEED_LIMIT", ignoreCase = true)) {
                        val rawMaxSpeed = sec.optInt("maxSpeedLimitInKmh", 0)
                        val pt = points.getOrNull(sIdx.coerceIn(0, (points.size - 1).coerceAtLeast(0)))
                        val maxSpeed = if (pt != null) {
                            com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(rawMaxSpeed, pt.lat, pt.lon)
                        } else {
                            rawMaxSpeed.takeIf { it in 20..160 }
                        }
                        if (maxSpeed != null && maxSpeed > 0) {
                            speedLimitSections.add(
                                SpeedLimitSection(
                                    startPointIndex = sIdx,
                                    endPointIndex = eIdx,
                                    maxSpeedKmh = maxSpeed
                                )
                            )
                        }
                    } else if (type.equals("LANES", ignoreCase = true) && steps.isNotEmpty() && points.isNotEmpty()) {
                        val laneHints = parseLanes(sec.optJSONArray("lanes"))
                        if (laneHints.isNotEmpty()) {
                            val clampedEnd = eIdx.coerceIn(0, points.lastIndex)
                            val endPt = points[clampedEnd]
                            val endAlongM = cumulativeDist[clampedEnd] * laneOffsetScale
                            var bestStepIdx = -1
                            var bestScore = Double.MAX_VALUE
                            for (si in steps.indices) {
                                val st = steps[si]
                                val euclid = GeoMath.distanceMeters(endPt, st.point)
                                if (euclid > 120.0) continue
                                val alongDiff = if (st.routeOffsetMeters > 0) {
                                    kotlin.math.abs(st.routeOffsetMeters - endAlongM)
                                } else euclid
                                if (alongDiff > 160.0) continue
                                val junctionBonus = if (st.maneuver == ManeuverKind.STRAIGHT || st.maneuver == ManeuverKind.DEPART) 25.0 else 0.0
                                val score = alongDiff * 0.7 + euclid * 0.3 + junctionBonus
                                if (score < bestScore) {
                                    bestScore = score
                                    bestStepIdx = si
                                }
                            }
                            if (bestStepIdx < 0) {
                                // Secondary wider window strictly for highway exit/fork maneuvers
                                for (si in steps.indices) {
                                    val st = steps[si]
                                    val isExitOrFork = st.maneuver == ManeuverKind.EXIT_RIGHT ||
                                        st.maneuver == ManeuverKind.EXIT_LEFT ||
                                        st.maneuver == ManeuverKind.SLIGHT_RIGHT ||
                                        st.maneuver == ManeuverKind.SLIGHT_LEFT
                                    if (!isExitOrFork) continue
                                    val euclid = GeoMath.distanceMeters(endPt, st.point)
                                    if (euclid > 180.0) continue
                                    val alongDiff = if (st.routeOffsetMeters > 0) {
                                        kotlin.math.abs(st.routeOffsetMeters - endAlongM)
                                    } else euclid
                                    if (alongDiff > 220.0) continue
                                    val score = alongDiff * 0.7 + euclid * 0.3
                                    if (score < bestScore) {
                                        bestScore = score
                                        bestStepIdx = si
                                    }
                                }
                            }
                            if (bestStepIdx >= 0 && steps[bestStepIdx].lanes.isEmpty()) {
                                steps[bestStepIdx] = steps[bestStepIdx].copy(lanes = laneHints)
                            }
                        }
                    }
                }
            }

            val rawPlan = RoutePlan(
                destination = destination,
                points = points,
                steps = steps,
                trafficSections = trafficSections,
                lengthMeters = lengthMeters,
                travelTimeSeconds = travelTimeSeconds,
                trafficDelaySeconds = trafficDelaySeconds,
                speedLimitSections = speedLimitSections,
                legs = parsedLegs
            )
            return com.sahl.maps.nav.RouteStepAligner.alignRoutePlan(rawPlan)
        }

        fun mapTrafficLevel(
            magnitudeOfDelay: Int,
            delaySeconds: Int = 0,
            simpleCategory: String = "",
            routeTrafficDelaySeconds: Int = 0
        ): CongestionLevel = when {
            magnitudeOfDelay >= 3 -> CongestionLevel.HEAVY
            simpleCategory.equals("ROAD_CLOSED", ignoreCase = true) -> CongestionLevel.HEAVY
            magnitudeOfDelay == 2 -> if (delaySeconds >= 240) CongestionLevel.HEAVY else CongestionLevel.SLOW
            magnitudeOfDelay == 1 -> when {
                delaySeconds >= 240 -> CongestionLevel.HEAVY
                delaySeconds >= 90 -> CongestionLevel.SLOW
                else -> CongestionLevel.MODERATE
            }
            delaySeconds >= 180 -> CongestionLevel.HEAVY
            delaySeconds >= 45 -> CongestionLevel.SLOW
            delaySeconds > 0 -> CongestionLevel.MODERATE
            simpleCategory.equals("JAM", ignoreCase = true) -> CongestionLevel.SLOW
            routeTrafficDelaySeconds >= 180 -> CongestionLevel.SLOW
            routeTrafficDelaySeconds > 0 -> CongestionLevel.MODERATE
            else -> CongestionLevel.CLEAR
        }

        /**
         * Converts raw TomTom maneuver enum tokens (e.g. `TURN_RIGHT`, `MAKE_UTURN`,
         * `MOTORWAY_EXIT_RIGHT`) into natural spoken instructions so TTS never reads raw enum names.
         */
        internal fun humanizeManeuver(raw: String?, isArabic: Boolean = false): String {
            val key = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return when (key) {
                "TURN_LEFT" -> if (isArabic) "انعطف يسارًا" else "Turn left"
                "TURN_RIGHT" -> if (isArabic) "انعطف يمينًا" else "Turn right"
                "SLIGHT_LEFT", "BEAR_LEFT" -> if (isArabic) "انعطف قليلًا إلى اليسار" else "Turn slight left"
                "SLIGHT_RIGHT", "BEAR_RIGHT" -> if (isArabic) "انعطف قليلًا إلى اليمين" else "Turn slight right"
                "KEEP_LEFT", "FORK_LEFT", "MERGE_LEFT_LANE" -> if (isArabic) "الزم اليسار" else "Keep left"
                "KEEP_RIGHT", "FORK_RIGHT", "MERGE_RIGHT_LANE" -> if (isArabic) "الزم اليمين" else "Keep right"
                "SHARP_LEFT" -> if (isArabic) "انعطف بحدة إلى اليسار" else "Turn sharp left"
                "SHARP_RIGHT" -> if (isArabic) "انعطف بحدة إلى اليمين" else "Turn sharp right"
                "MAKE_UTURN", "TRY_MAKE_UTURN", "UTURN_LEFT", "UTURN_RIGHT" ->
                    if (isArabic) "استدر للخلف" else "Make a U-turn"
                "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT", "ROUNDABOUT_STRAIGHT",
                "ROUNDABOUT_BACK", "ROUNDABOUT_CROSS", "EXIT_ROUNDABOUT" ->
                    if (isArabic) "عند الدوار" else "At the roundabout"
                "TAKE_EXIT", "MOTORWAY_EXIT_RIGHT", "EXIT_MOTORWAY_RIGHT", "RAMP_RIGHT", "OFF_RAMP_RIGHT" ->
                    if (isArabic) "اسلك المخرج إلى اليمين" else "Take the exit on the right"
                "MOTORWAY_EXIT_LEFT", "EXIT_MOTORWAY_LEFT", "RAMP_LEFT", "OFF_RAMP_LEFT" ->
                    if (isArabic) "اسلك المخرج إلى اليسار" else "Take the exit on the left"
                "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT" ->
                    if (isArabic) "لقد وصلت إلى وجهتك" else "You have arrived"
                "WAYPOINT_REACHED", "WAYPOINT_LEFT", "WAYPOINT_RIGHT" ->
                    if (isArabic) "وصلت إلى المحطة" else "You have reached your stop"
                "DEPART" -> if (isArabic) "ابدأ القيادة" else "Start driving"
                "STRAIGHT", "FOLLOW", "ENTER_MOTORWAY", "ENTER_HIGHWAY",
                "SWITCH_PARALLEL_ROAD", "SWITCH_MAIN_ROAD", "" ->
                    if (isArabic) "واصل السير مستقيمًا" else "Continue straight"
                else -> {
                    if (isArabic) {
                        "واصل السير"
                    } else {
                        key.replace('_', ' ').lowercase(Locale.ROOT)
                            .replaceFirstChar { it.titlecase(Locale.ROOT) }
                    }
                }
            }
        }

        fun mapManeuver(raw: String): ManeuverKind = mapManeuver(raw, turnAngleDeg = null, instruction = null)

        fun mapManeuver(
            raw: String,
            turnAngleDeg: Float? = null,
            instruction: String? = null
        ): ManeuverKind = when (raw.uppercase(Locale.ROOT)) {
            "TURN_LEFT" -> ManeuverKind.TURN_LEFT
            "TURN_RIGHT" -> ManeuverKind.TURN_RIGHT
            "SLIGHT_LEFT", "BEAR_LEFT", "KEEP_LEFT", "FORK_LEFT", "MERGE_LEFT_LANE" -> ManeuverKind.SLIGHT_LEFT
            "SLIGHT_RIGHT", "BEAR_RIGHT", "KEEP_RIGHT", "FORK_RIGHT", "MERGE_RIGHT_LANE" -> ManeuverKind.SLIGHT_RIGHT
            "SHARP_LEFT" -> ManeuverKind.SHARP_LEFT
            "SHARP_RIGHT" -> ManeuverKind.SHARP_RIGHT
            "MAKE_UTURN", "TRY_MAKE_UTURN" -> ManeuverKind.UTURN
            "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT", "ROUNDABOUT_STRAIGHT", "ROUNDABOUT_BACK",
            "ROUNDABOUT_CROSS", "EXIT_ROUNDABOUT" -> ManeuverKind.ROUNDABOUT
            "TAKE_EXIT", "MOTORWAY_EXIT_RIGHT", "EXIT_MOTORWAY_RIGHT", "RAMP_RIGHT", "OFF_RAMP_RIGHT" -> ManeuverKind.EXIT_RIGHT
            "MOTORWAY_EXIT_LEFT", "EXIT_MOTORWAY_LEFT", "RAMP_LEFT", "OFF_RAMP_LEFT" -> ManeuverKind.EXIT_LEFT
            "SWITCH_PARALLEL_ROAD" -> when (com.sahl.maps.nav.RouteStepAligner.inferDirectionSign(instruction, turnAngleDeg)) {
                -1 -> ManeuverKind.EXIT_LEFT
                else -> ManeuverKind.EXIT_RIGHT
            }
            "SWITCH_MAIN_ROAD", "ENTER_MOTORWAY", "ENTER_FREEWAY", "ENTER_HIGHWAY", "ENTRANCE_RAMP" ->
                when (com.sahl.maps.nav.RouteStepAligner.inferDirectionSign(instruction, turnAngleDeg)) {
                    1 -> ManeuverKind.SLIGHT_RIGHT
                    -1 -> ManeuverKind.SLIGHT_LEFT
                    else -> ManeuverKind.STRAIGHT
                }
            "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT" -> ManeuverKind.ARRIVE
            "WAYPOINT_REACHED", "WAYPOINT_LEFT", "WAYPOINT_RIGHT" -> ManeuverKind.WAYPOINT
            "DEPART" -> ManeuverKind.DEPART
            else -> ManeuverKind.STRAIGHT
        }

        internal fun parseLanes(arr: org.json.JSONArray?): List<LaneHint> {
            if (arr == null || arr.length() == 0) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val dirsJson = obj.optJSONArray("directions") ?: continue
                    val dirs = buildList {
                        for (d in 0 until dirsJson.length()) {
                            mapLaneArrow(dirsJson.optString(d))?.let { add(it) }
                        }
                    }
                    if (dirs.isNotEmpty()) {
                        val follow = obj.optString("follow", "").trim().uppercase(Locale.ROOT)
                        val isRecommended = (follow.isNotEmpty() && follow != "NONE") ||
                            obj.optBoolean("recommended", false)
                        add(LaneHint(directions = dirs, recommended = isRecommended))
                    }
                }
            }
        }

        private fun mapLaneArrow(raw: String): LaneArrow? = when (raw.uppercase()) {
            "STRAIGHT", "GO_STRAIGHT", "STRAIGHT_ON" -> LaneArrow.STRAIGHT
            "LEFT", "TURN_LEFT", "SHARP_LEFT" -> LaneArrow.LEFT
            "RIGHT", "TURN_RIGHT", "SHARP_RIGHT" -> LaneArrow.RIGHT
            "SLIGHT_LEFT", "BEAR_LEFT", "KEEP_LEFT" -> LaneArrow.SLIGHT_LEFT
            "SLIGHT_RIGHT", "BEAR_RIGHT", "KEEP_RIGHT" -> LaneArrow.SLIGHT_RIGHT
            "UTURN", "U_TURN", "U_TURN_LEFT", "U_TURN_RIGHT" -> LaneArrow.UTURN
            else -> null
        }
    }
}
