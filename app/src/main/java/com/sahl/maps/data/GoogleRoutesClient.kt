package com.sahl.maps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

class GoogleRoutesQuotaException(message: String) : IllegalStateException(message)
class GoogleRoutesAuthException(message: String) : IllegalStateException(message)

/**
 * Lightweight zero-dependency client for Google Routes API v2 (`computeRoutes`).
 *
 * Uses a strict `X-Goog-FieldMask` scoped to the Compute Routes Pro SKU (5,000 free calls/mo)
 * with `TRAFFIC_AWARE` routingPreference and never requests Enterprise-tier fields.
 */
class GoogleRoutesClient {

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
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GoogleRoutesAuthException("Missing Google Maps API key"))
        }
        val body = buildRequestJson(
            origin = origin,
            destination = destination.point,
            language = language,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            avoidFerries = avoidFerries,
            travelMode = travelMode,
            computeAlternatives = waypoints.isEmpty() && maxAlternatives > 0,
            waypoints = waypoints,
            vehicleHeadingDeg = vehicleHeadingDeg
        )
        runCatching {
            val response = httpPost(COMPUTE_ROUTES_URL, body, apiKey)
            parseRoutesResponse(response, destination, maxAlternatives)
        }
    }

    private fun httpPost(
        urlString: String,
        jsonBody: String,
        apiKey: String,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 8_000
    ): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Goog-Api-Key", apiKey)
            setRequestProperty("X-Goog-FieldMask", PRO_TIER_FIELD_MASK)
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) {
                throw when (code) {
                    401, 403 -> GoogleRoutesAuthException("Google Routes API unauthorized (HTTP $code)")
                    429 -> GoogleRoutesQuotaException("Google Routes API quota reached (HTTP 429)")
                    else -> IllegalStateException("Google Routes API error (HTTP $code)")
                }
            }
            return body
        } catch (e: SocketTimeoutException) {
            throw IllegalStateException("Google Routes API timed out", e)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val COMPUTE_ROUTES_URL = "https://routes.googleapis.com/directions/v2:computeRoutes"

        /**
         * Strict Pro-tier field mask. Do NOT add Enterprise fields (e.g. tollInfo, extra polyline details).
         */
        const val PRO_TIER_FIELD_MASK =
            "routes.duration,routes.staticDuration,routes.distanceMeters," +
                "routes.polyline.encodedPolyline,routes.legs.steps," +
                "routes.routeLabels,routes.travelAdvisory.speedReadingIntervals"

        fun normalizeLanguageCode(language: String): String =
            if (language.startsWith("ar", ignoreCase = true)) "ar" else "en"

        fun buildRequestJson(
            origin: GeoPoint,
            destination: GeoPoint,
            language: String,
            avoidTolls: Boolean = false,
            avoidHighways: Boolean = false,
            avoidFerries: Boolean = false,
            travelMode: TravelMode = TravelMode.CAR,
            computeAlternatives: Boolean = true,
            waypoints: List<GeoPoint> = emptyList(),
            vehicleHeadingDeg: Int? = null
        ): String {
            val modeStr = when (travelMode) {
                TravelMode.CAR -> "DRIVE"
                TravelMode.WALK -> "WALK"
                TravelMode.BICYCLE -> "BICYCLE"
            }
            return JSONObject().apply {
                put("origin", buildWaypointJson(origin, if (travelMode == TravelMode.CAR) vehicleHeadingDeg else null))
                put("destination", buildWaypointJson(destination, null))
                if (waypoints.isNotEmpty()) {
                    put("intermediates", JSONArray().apply {
                        waypoints.forEach { put(buildWaypointJson(it, null)) }
                    })
                }
                put("travelMode", modeStr)
                if (travelMode == TravelMode.CAR) {
                    put("routingPreference", "TRAFFIC_AWARE")
                    put("routeModifiers", JSONObject().apply {
                        put("avoidTolls", avoidTolls)
                        put("avoidHighways", avoidHighways)
                        put("avoidFerries", avoidFerries)
                    })
                }
                put("computeAlternativeRoutes", computeAlternatives && waypoints.isEmpty())
                put("languageCode", normalizeLanguageCode(language))
                put("units", "METRIC")
            }.toString()
        }

        private fun buildWaypointJson(point: GeoPoint, headingDeg: Int?): JSONObject =
            JSONObject().apply {
                put("location", JSONObject().apply {
                    put("latLng", JSONObject().apply {
                        put("latitude", point.lat)
                        put("longitude", point.lon)
                    })
                    if (headingDeg != null) {
                        val normalized = ((headingDeg % 360) + 360) % 360
                        put("heading", normalized)
                    }
                })
            }

        fun parseDurationSeconds(raw: String?): Int {
            if (raw.isNullOrBlank()) return 0
            val cleaned = raw.trim().removeSuffix("s")
            return cleaned.toDoubleOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
        }

        fun decodePolyline(encoded: String): List<GeoPoint> {
            val poly = ArrayList<GeoPoint>()
            var index = 0
            val len = encoded.length
            var lat = 0
            var lng = 0
            while (index < len) {
                var b: Int
                var shift = 0
                var result = 0
                do {
                    if (index >= len) return poly
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20)
                val dlat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
                lat += dlat

                shift = 0
                result = 0
                do {
                    if (index >= len) return poly
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20)
                val dlng = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
                lng += dlng

                poly.add(GeoPoint(lat / 1e5, lng / 1e5))
            }
            return poly
        }

        fun mapManeuver(raw: String?): ManeuverKind = when (raw?.uppercase()) {
            "DEPART" -> ManeuverKind.DEPART
            "STRAIGHT", "NAME_CHANGE" -> ManeuverKind.STRAIGHT
            "TURN_SLIGHT_LEFT", "FORK_LEFT", "MERGE" -> ManeuverKind.SLIGHT_LEFT
            "TURN_SLIGHT_RIGHT", "FORK_RIGHT" -> ManeuverKind.SLIGHT_RIGHT
            "TURN_LEFT" -> ManeuverKind.TURN_LEFT
            "TURN_RIGHT" -> ManeuverKind.TURN_RIGHT
            "TURN_SHARP_LEFT" -> ManeuverKind.SHARP_LEFT
            "TURN_SHARP_RIGHT" -> ManeuverKind.SHARP_RIGHT
            "UTURN_LEFT", "UTURN_RIGHT" -> ManeuverKind.UTURN
            "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT" -> ManeuverKind.ROUNDABOUT
            "RAMP_LEFT", "OFF_RAMP_LEFT" -> ManeuverKind.EXIT_LEFT
            "RAMP_RIGHT", "OFF_RAMP_RIGHT" -> ManeuverKind.EXIT_RIGHT
            "ARRIVE" -> ManeuverKind.ARRIVE
            else -> ManeuverKind.STRAIGHT
        }

        private fun mapSpeedLevel(speed: String?): CongestionLevel = when (speed?.uppercase()) {
            "TRAFFIC_JAM" -> CongestionLevel.HEAVY
            "SLOW" -> CongestionLevel.SLOW
            "NORMAL" -> CongestionLevel.CLEAR
            else -> CongestionLevel.CLEAR
        }

        internal fun parseStepLanes(arr: JSONArray?): List<LaneHint> =
            TomTomClient.parseLanes(arr)

        fun parseRoutesResponse(
            jsonString: String,
            destination: PlaceResult,
            maxAlternatives: Int = 2
        ): List<RoutePlan> {
            val root = JSONObject(jsonString)
            val routes = root.optJSONArray("routes") ?: return emptyList()
            val parsed = mutableListOf<Pair<Boolean, RoutePlan>>()

            for (i in 0 until routes.length()) {
                val r = routes.optJSONObject(i) ?: continue
                val encoded = r.optJSONObject("polyline")?.optString("encodedPolyline").orEmpty()
                val points = decodePolyline(encoded)
                if (points.size < 2) continue

                val lengthMeters = r.optInt("distanceMeters", 0).coerceAtLeast(0)
                val durationSec = parseDurationSeconds(r.optString("duration"))
                val staticDurationSec = parseDurationSeconds(r.optString("staticDuration"))
                val trafficDelaySec = if (staticDurationSec > 0 && durationSec > staticDurationSec) {
                    durationSec - staticDurationSec
                } else {
                    0
                }

                val labels = r.optJSONArray("routeLabels")
                var isDefault = false
                if (labels != null) {
                    for (li in 0 until labels.length()) {
                        if (labels.optString(li) == "DEFAULT_ROUTE") isDefault = true
                    }
                }

                // Traffic speed reading intervals
                val trafficSections = mutableListOf<TrafficSection>()
                val intervals = r.optJSONObject("travelAdvisory")?.optJSONArray("speedReadingIntervals")
                if (intervals != null) {
                    val lastIdx = points.lastIndex
                    for (ti in 0 until intervals.length()) {
                        val iv = intervals.optJSONObject(ti) ?: continue
                        val startIdx = iv.optInt("startPolylinePointIndex", 0).coerceIn(0, lastIdx)
                        val endIdx = iv.optInt("endPolylinePointIndex", startIdx).coerceIn(startIdx, lastIdx)
                        val level = mapSpeedLevel(iv.optString("speed"))
                        if (level != CongestionLevel.CLEAR && endIdx > startIdx) {
                            val ratio = (endIdx - startIdx).toDouble() / lastIdx.coerceAtLeast(1).toDouble()
                            trafficSections.add(
                                TrafficSection(
                                    startPointIndex = startIdx,
                                    endPointIndex = endIdx,
                                    level = level,
                                    delaySeconds = (trafficDelaySec * ratio).toInt()
                                )
                            )
                        }
                    }
                }

                // Steps across legs
                val steps = mutableListOf<NavStep>()
                val legs = r.optJSONArray("legs")
                var offsetMeters = 0
                var offsetSeconds = 0
                if (legs != null) {
                    for (li in 0 until legs.length()) {
                        val leg = legs.optJSONObject(li) ?: continue
                        val legSteps = leg.optJSONArray("steps") ?: continue
                        for (si in 0 until legSteps.length()) {
                            val s = legSteps.optJSONObject(si) ?: continue
                            val navInstr = s.optJSONObject("navigationInstruction")
                            val rawManeuver = navInstr?.optString("maneuver")
                            val instruction = navInstr?.optString("instructions")
                                ?.replace(Regex("<[^>]+>"), "")
                                ?.trim()
                                .orEmpty()
                            val startLoc = s.optJSONObject("startLocation")?.optJSONObject("latLng")
                            val stepPt = if (startLoc != null) {
                                GeoPoint(
                                    startLoc.optDouble("latitude", points.first().lat),
                                    startLoc.optDouble("longitude", points.first().lon)
                                )
                            } else {
                                points.first()
                            }
                            val stepDist = s.optInt("distanceMeters", 0).coerceAtLeast(0)
                            val stepDur = parseDurationSeconds(s.optString("staticDuration"))
                            val maneuverKind = mapManeuver(rawManeuver)
                            val exitNum = if (maneuverKind == ManeuverKind.ROUNDABOUT) {
                                com.sahl.maps.nav.RoundaboutExitHelper.extractExitNumber(instruction)
                            } else null
                            val parsedLanes = parseStepLanes(s.optJSONArray("lanes") ?: navInstr?.optJSONArray("lanes"))
                            steps.add(
                                NavStep(
                                    point = stepPt,
                                    routeOffsetMeters = offsetMeters,
                                    maneuver = maneuverKind,
                                    instruction = instruction,
                                    street = "",
                                    roundaboutExitNumber = exitNum,
                                    lanes = parsedLanes,
                                    routeOffsetSeconds = offsetSeconds
                                )
                            )
                            offsetMeters += stepDist
                            offsetSeconds += stepDur
                        }
                    }
                }
                if (steps.isEmpty() || steps.last().maneuver != ManeuverKind.ARRIVE) {
                    steps.add(
                        NavStep(
                            point = points.last(),
                            routeOffsetMeters = lengthMeters,
                            maneuver = ManeuverKind.ARRIVE,
                            instruction = destination.displayTitle,
                            routeOffsetSeconds = durationSec
                        )
                    )
                }

                parsed.add(
                    isDefault to RoutePlan(
                        destination = destination,
                        points = points,
                        steps = steps,
                        trafficSections = trafficSections,
                        lengthMeters = lengthMeters,
                        travelTimeSeconds = durationSec,
                        trafficDelaySeconds = trafficDelaySec
                    )
                )
            }

            if (parsed.isEmpty()) throw IllegalStateException("Google Routes returned no valid routes")
            val ordered = parsed.sortedByDescending { it.first }.map { it.second }
            return ordered.take((1 + maxAlternatives).coerceAtLeast(1))
        }
    }
}
