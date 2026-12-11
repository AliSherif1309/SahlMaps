package com.sahl.maps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight zero-dependency TomTom REST client for:
 * - Fuzzy place search (Arabic & English)
 * - Category search (Mosque, Fuel, etc.)
 * - Live traffic-aware routing with alternative routes, avoid tolls/highways,
 *   speed limit sections, maneuver instructions & congestion sections
 */
class TomTomClient {

    suspend fun search(
        query: String,
        near: GeoPoint?,
        language: String,
        apiKey: String
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val nearParams = near?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
        val url = "https://api.tomtom.com/search/2/search/$encoded.json" +
            "?key=$apiKey&limit=8&typeahead=true&language=$language$nearParams"
        runCatching { parseSearchResponse(httpGet(url)) }
    }

    suspend fun searchCategory(
        categoryQuery: String,
        near: GeoPoint,
        language: String,
        apiKey: String
    ): Result<List<PlaceResult>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        val encoded = URLEncoder.encode(categoryQuery.trim(), "UTF-8")
        val url = "https://api.tomtom.com/search/2/poiSearch/$encoded.json" +
            "?key=$apiKey&limit=8&lat=${near.lat}&lon=${near.lon}&radius=15000&language=$language"
        runCatching { parseSearchResponse(httpGet(url)) }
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
        maxAlternatives: Int = 2
    ): Result<List<RoutePlan>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(IllegalStateException("Missing TomTom API key"))
        val coords = "${origin.lat},${origin.lon}:${destination.point.lat},${destination.point.lon}"
        val avoidParams = buildString {
            if (avoidTolls) append("&avoid=tollRoads")
            if (avoidHighways) append("&avoid=motorways")
        }
        val altParam = if (maxAlternatives > 0) "&maxAlternatives=${maxAlternatives.coerceAtMost(2)}" else ""
        val url = "https://api.tomtom.com/routing/1/calculateRoute/$coords/json" +
            "?key=$apiKey&traffic=true&routeType=fastest&instructionsType=text" +
            "&sectionType=traffic&sectionType=speedLimit&language=$language$avoidParams$altParam"
        runCatching { parseRoutesResponse(httpGet(url), destination) }
    }

    suspend fun reverseGeocode(
        lat: Double,
        lon: Double,
        language: String,
        apiKey: String
    ): Result<PlaceResult> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.success(
                PlaceResult(
                    id = "pin:$lat,$lon",
                    name = "${"%.5f".format(lat)}, ${"%.5f".format(lon)}",
                    address = "",
                    point = GeoPoint(lat, lon)
                )
            )
        }
        val url = "https://api.tomtom.com/search/2/reverseGeocode/$lat,$lon.json" +
            "?key=$apiKey&language=$language"
        runCatching { parseReverseGeocodeResponse(httpGet(url), lat, lon) }
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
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

        fun parseReverseGeocodeResponse(json: String, lat: Double, lon: Double): PlaceResult {
            val root = JSONObject(json)
            val addresses = root.optJSONArray("addresses")
            val first = if (addresses != null && addresses.length() > 0) addresses.getJSONObject(0) else null
            val addr = first?.optJSONObject("address")
            val freeform = addr?.optString("freeformAddress").orEmpty()
            val street = addr?.optString("streetNameAndNumber")?.takeIf { it.isNotBlank() }
                ?: addr?.optString("streetName")?.takeIf { it.isNotBlank() }
                ?: addr?.optString("municipalitySubdivision")?.takeIf { it.isNotBlank() }
            val name = street ?: freeform.ifBlank { "${"%.5f".format(lat)}, ${"%.5f".format(lon)}" }
            return PlaceResult(
                id = "pin:$lat,$lon",
                name = name,
                address = freeform,
                point = GeoPoint(lat, lon)
            )
        }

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

                    add(
                        PlaceResult(
                            id = item.optString("id", "$lat,$lon"),
                            name = name,
                            address = freeform,
                            point = GeoPoint(lat, lon),
                            distanceMeters = dist,
                            category = category
                        )
                    )
                }
            }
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
                    steps.add(
                        NavStep(
                            point = pt,
                            routeOffsetMeters = ins.optInt("routeOffsetInMeters", 0),
                            maneuver = mapManeuver(ins.optString("maneuver", "")),
                            instruction = message,
                            street = street,
                            roundaboutExitNumber = exitNum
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
                        val level = when {
                            mag >= 3 -> CongestionLevel.HEAVY
                            mag >= 1 -> CongestionLevel.MODERATE
                            else -> CongestionLevel.CLEAR
                        }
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
    }
}
