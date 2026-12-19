package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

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
        val countryCode: String? = null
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
     * Corridor POI search sampled along the remaining route polyline, deduplicated and
     * sorted by proximity to the route so mid-trip stops require minimal detour.
     */
    suspend fun searchAlongRoute(
        categoryQuery: String,
        remainingPoints: List<GeoPoint>,
        language: String,
        apiKey: String
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        if (remainingPoints.isEmpty()) return@withContext Result.success(emptyList())

        val sampleIndices = when {
            remainingPoints.size <= 2 -> listOf(0)
            else -> listOf(
                (remainingPoints.size * 0.25).toInt(),
                (remainingPoints.size * 0.55).toInt(),
                (remainingPoints.size * 0.80).toInt()
            ).distinct()
        }

        val combined = LinkedHashMap<String, PlaceResult>()
        for (idx in sampleIndices) {
            val anchor = remainingPoints[idx.coerceIn(0, remainingPoints.lastIndex)]
            searchCategory(categoryQuery, anchor, language, apiKey, radiusMeters = 3500).onSuccess { list ->
                list.forEach { p -> combined.putIfAbsent(p.id, p) }
            }
        }
        val sorted = combined.values
            .map { p -> p to GeoMath.distanceToPolylineMeters(p.point, remainingPoints) }
            .filter { (_, detourDist) -> detourDist <= 2500.0 }
            .sortedBy { it.second }
            .map { (p, detourDist) -> p.copy(distanceMeters = detourDist) }
            .take(8)
        Result.success(sorted)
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
            travelMode = travelMode,
            maxAlternatives = if (waypoints.isNotEmpty()) 0 else maxAlternatives
        )
        runCatching { parseRoutesResponse(httpGet(url), destination) }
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
        val bbox = "$minLon,$minLat,$maxLon,$maxLat"
        val fields = URLEncoder.encode(
            "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,delay,roadNumbers,events{description}}}}",
            "UTF-8"
        )
        val url = "https://api.tomtom.com/traffic/services/5/incidentDetails" +
            "?key=$apiKey&bbox=$bbox&fields=$fields&language=$language"
        runCatching { parseIncidentsResponse(httpGet(url)) }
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
        apiKey: String
    ): Result<ReverseGeocodeDetails> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.success(
                ReverseGeocodeDetails(
                    place = PlaceResult(
                        id = "pin:$lat,$lon",
                        name = "${"%.5f".format(lat)}, ${"%.5f".format(lon)}",
                        address = "",
                        point = GeoPoint(lat, lon)
                    )
                )
            )
        }
        val url = "https://api.tomtom.com/search/2/reverseGeocode/$lat,$lon.json" +
            "?key=$apiKey&language=$language&returnSpeedLimit=true"
        runCatching { parseReverseGeocodeDetails(httpGet(url, connectTimeoutMs = 4_000, readTimeoutMs = 5_000), lat, lon) }
    }

    private fun httpGet(
        urlString: String,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000
    ): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("TomTom HTTP $code: ${body.take(160)}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    companion object {

        fun buildRouteUrl(
            origin: GeoPoint,
            destination: GeoPoint,
            waypoints: List<GeoPoint> = emptyList(),
            language: String,
            apiKey: String,
            avoidTolls: Boolean = false,
            avoidHighways: Boolean = false,
            avoidFerries: Boolean = false,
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
                }
            } else ""
            val altParam = if (maxAlternatives > 0 && waypoints.isEmpty()) {
                "&maxAlternatives=${maxAlternatives.coerceAtMost(2)}"
            } else ""
            val trafficParam = if (isCar) "traffic=true" else "traffic=false"
            val sectionParams = if (isCar) "&sectionType=traffic&sectionType=speedLimit" else ""
            val modeParam = when (travelMode) {
                TravelMode.CAR -> ""
                TravelMode.WALK -> "&travelMode=pedestrian"
                TravelMode.BICYCLE -> "&travelMode=bicycle"
            }
            val headingParam = if (isCar) {
                vehicleHeadingDeg?.let { "&vehicleHeading=${((it % 360) + 360) % 360}" }.orEmpty()
            } else ""
            return "https://api.tomtom.com/routing/1/calculateRoute/$coords/json" +
                "?key=$apiKey&$trafficParam&routeType=fastest&instructionsType=text" +
                "$sectionParams&language=$language$avoidParams$altParam$modeParam$headingParam"
        }

        fun parseIncidentsResponse(json: String): List<TrafficIncident> {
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

                    add(
                        TrafficIncident(
                            id = id,
                            kind = kind,
                            point = pt,
                            description = desc.ifBlank { kind.name.lowercase().replaceFirstChar { it.uppercase() } },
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
                "?key=$apiKey&limit=$limit&typeahead=true&openingHours=nextSevenDays&language=$language$nearParams$countryParam"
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

        fun parseReverseGeocodeDetails(json: String, lat: Double, lon: Double): ReverseGeocodeDetails {
            val root = JSONObject(json)
            val addresses = root.optJSONArray("addresses")
            val first = if (addresses != null && addresses.length() > 0) addresses.getJSONObject(0) else null
            val addr = first?.optJSONObject("address")
            val freeform = addr?.optString("freeformAddress").orEmpty()
            val street = addr?.optString("streetNameAndNumber")?.takeIf { it.isNotBlank() }
                ?: addr?.optString("streetName")?.takeIf { it.isNotBlank() }
                ?: addr?.optString("municipalitySubdivision")?.takeIf { it.isNotBlank() }
            val name = street ?: freeform.ifBlank { "${"%.5f".format(lat)}, ${"%.5f".format(lon)}" }
            val speedLimitKmh = parseSpeedLimitKmh(addr?.optString("speedLimit"))
                ?: parseSpeedLimitKmh(first?.optString("speedLimit"))
            val countryCode = addr?.optString("countryCode")?.trim()?.uppercase(java.util.Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
            return ReverseGeocodeDetails(
                place = PlaceResult(
                    id = "pin:$lat,$lon",
                    name = name,
                    address = freeform,
                    point = GeoPoint(lat, lon)
                ),
                speedLimitKmh = speedLimitKmh,
                countryCode = countryCode
            )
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
                        ?: freeform.ifBlank { "${"%.4f".format(lat)}, ${"%.4f".format(lon)}" }
                    val category = poi?.optJSONArray("categories")?.optString(0)?.takeIf { it.isNotBlank() }
                    val dist = if (item.has("dist")) item.optDouble("dist") else null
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

        fun parseRouteResponse(json: String, destination: PlaceResult): RoutePlan =
            parseRoutesResponse(json, destination).first()

        fun parseRoutesResponse(json: String, destination: PlaceResult): List<RoutePlan> {
            val root = JSONObject(json)
            val routes = root.optJSONArray("routes")
                ?: throw IllegalStateException("No routes in response")
            if (routes.length() == 0) throw IllegalStateException("Empty routes array")

            return buildList {
                for (r in 0 until routes.length()) {
                    add(parseSingleRoute(routes.getJSONObject(r), destination))
                }
            }
        }

        private fun parseSingleRoute(route: JSONObject, destination: PlaceResult): RoutePlan {
            val summary = route.getJSONObject("summary")
            val lengthMeters = summary.optInt("lengthInMeters", 0)
            val travelTimeSeconds = summary.optInt("travelTimeInSeconds", 0)
            val trafficDelaySeconds = summary.optInt("trafficDelayInSeconds", 0)

            val points = mutableListOf<GeoPoint>()
            val legs = route.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    val legPoints = legs.getJSONObject(l).optJSONArray("points") ?: continue
                    for (p in 0 until legPoints.length()) {
                        val pt = legPoints.getJSONObject(p)
                        points.add(GeoPoint(pt.getDouble("latitude"), pt.getDouble("longitude")))
                    }
                }
            }

            val steps = mutableListOf<NavStep>()
            val guidance = route.optJSONObject("guidance")
            val instructions = guidance?.optJSONArray("instructions")
            if (instructions != null) {
                for (i in 0 until instructions.length()) {
                    val ins = instructions.getJSONObject(i)
                    val ptObj = ins.optJSONObject("point") ?: continue
                    val pt = GeoPoint(ptObj.getDouble("latitude"), ptObj.getDouble("longitude"))
                    val message = ins.optString("message").ifBlank {
                        ins.optString("maneuver", "Continue")
                    }
                    val street = ins.optString("street", "")
                    val exitNum = if (ins.has("roundaboutExitNumber")) ins.optInt("roundaboutExitNumber") else null
                    val maneuver = mapManeuver(ins.optString("maneuver", ""))
                    val parsedLanes = parseLanes(ins.optJSONArray("lanes"))
                    // Only show lanes the provider actually sent; never guess them.
                    val lanes = parsedLanes
                    steps.add(
                        NavStep(
                            point = pt,
                            routeOffsetMeters = ins.optInt("routeOffsetInMeters", 0),
                            maneuver = maneuver,
                            instruction = message,
                            street = street,
                            roundaboutExitNumber = exitNum,
                            lanes = lanes,
                            routeOffsetSeconds = if (ins.has("travelTimeInSeconds")) ins.optInt("travelTimeInSeconds", -1) else -1
                        )
                    )
                }
            }

            val trafficSections = mutableListOf<TrafficSection>()
            val speedLimitSections = mutableListOf<SpeedLimitSection>()
            val sections = route.optJSONArray("sections")
            if (sections != null) {
                for (s in 0 until sections.length()) {
                    val sec = sections.getJSONObject(s)
                    val type = sec.optString("sectionType")
                    if (type.equals("TRAFFIC", ignoreCase = true)) {
                        val mag = sec.optInt("magnitudeOfDelay", 0)
                        val level = mapTrafficLevel(mag)
                        trafficSections.add(
                            TrafficSection(
                                startPointIndex = sec.optInt("startPointIndex", 0),
                                endPointIndex = sec.optInt("endPointIndex", 0),
                                level = level,
                                delaySeconds = sec.optInt("delayInSeconds", 0)
                            )
                        )
                    } else if (type.equals("SPEED_LIMIT", ignoreCase = true)) {
                        val maxSpeed = sec.optInt("maxSpeedLimitInKmh", 0)
                        if (maxSpeed > 0) {
                            speedLimitSections.add(
                                SpeedLimitSection(
                                    startPointIndex = sec.optInt("startPointIndex", 0),
                                    endPointIndex = sec.optInt("endPointIndex", 0),
                                    maxSpeedKmh = maxSpeed
                                )
                            )
                        }
                    }
                }
            }

            return RoutePlan(
                destination = destination,
                points = points,
                steps = steps,
                trafficSections = trafficSections,
                lengthMeters = lengthMeters,
                travelTimeSeconds = travelTimeSeconds,
                trafficDelaySeconds = trafficDelaySeconds,
                speedLimitSections = speedLimitSections
            )
        }

        fun mapTrafficLevel(magnitudeOfDelay: Int): CongestionLevel = when {
            magnitudeOfDelay >= 3 -> CongestionLevel.HEAVY
            magnitudeOfDelay == 2 -> CongestionLevel.SLOW
            magnitudeOfDelay == 1 -> CongestionLevel.MODERATE
            else -> CongestionLevel.CLEAR
        }

        fun mapManeuver(raw: String): ManeuverKind = when (raw.uppercase()) {
            "TURN_LEFT" -> ManeuverKind.TURN_LEFT
            "TURN_RIGHT" -> ManeuverKind.TURN_RIGHT
            "BEAR_LEFT", "KEEP_LEFT" -> ManeuverKind.SLIGHT_LEFT
            "BEAR_RIGHT", "KEEP_RIGHT" -> ManeuverKind.SLIGHT_RIGHT
            "SHARP_LEFT" -> ManeuverKind.SHARP_LEFT
            "SHARP_RIGHT" -> ManeuverKind.SHARP_RIGHT
            "MAKE_UTURN" -> ManeuverKind.UTURN
            "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT", "ROUNDABOUT_STRAIGHT", "ROUNDABOUT_BACK" -> ManeuverKind.ROUNDABOUT
            "TAKE_EXIT", "MOTORWAY_EXIT_RIGHT" -> ManeuverKind.EXIT_RIGHT
            "MOTORWAY_EXIT_LEFT" -> ManeuverKind.EXIT_LEFT
            "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT" -> ManeuverKind.ARRIVE
            "DEPART" -> ManeuverKind.DEPART
            else -> ManeuverKind.STRAIGHT
        }

        private fun parseLanes(arr: org.json.JSONArray?): List<LaneHint> {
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
                        add(LaneHint(directions = dirs, recommended = obj.optBoolean("recommended", false)))
                    }
                }
            }
        }

        private fun mapLaneArrow(raw: String): LaneArrow? = when (raw.uppercase()) {
            "STRAIGHT", "GO_STRAIGHT" -> LaneArrow.STRAIGHT
            "LEFT", "TURN_LEFT" -> LaneArrow.LEFT
            "RIGHT", "TURN_RIGHT" -> LaneArrow.RIGHT
            "SLIGHT_LEFT", "BEAR_LEFT", "KEEP_LEFT" -> LaneArrow.SLIGHT_LEFT
            "SLIGHT_RIGHT", "BEAR_RIGHT", "KEEP_RIGHT" -> LaneArrow.SLIGHT_RIGHT
            "UTURN", "U_TURN", "U_TURN_LEFT", "U_TURN_RIGHT" -> LaneArrow.UTURN
            else -> null
        }
    }
}
