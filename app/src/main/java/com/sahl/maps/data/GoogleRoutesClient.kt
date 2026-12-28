package com.sahl.maps.data

import kotlinx.coroutines.CancellationException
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

class GoogleRoutesQuotaException(message: String, val httpCode: Int = 429, val apiStatus: String? = null) : IllegalStateException(message)
class GoogleRoutesAuthException(message: String, val httpCode: Int = 403, val apiStatus: String? = null) : IllegalStateException(message)
class GoogleRoutesBadRequestException(message: String, val httpCode: Int = 400, val apiStatus: String? = null) : IllegalStateException(message)
class GoogleRoutesLocalCapException(val dailyCount: Int, val dailyCap: Int, message: String = "Local Google Routes safety cap reached ($dailyCount/$dailyCap)") : IllegalStateException(message)

/**
 * Lightweight zero-dependency client for Google Routes API v2 (`computeRoutes`).
 *
 * Uses a strict `X-Goog-FieldMask` scoped to the Compute Routes Pro SKU (5,000 free calls/mo)
 * with `TRAFFIC_AWARE` routingPreference and never requests Enterprise-tier fields.
 */
class GoogleRoutesClient(
    private val androidPackageName: String? = defaultAndroidPackageName,
    private val androidCertSha1: String? = defaultAndroidCertSha1,
    private val dailyCap: Int = DEFAULT_DAILY_CAP
) {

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
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GoogleRoutesAuthException("Missing Google Maps API key"))
        }
        val currentCount = checkAndIncrementDailyCounter(dailyCap)
        if (currentCount == null) {
            return@withContext Result.failure(
                GoogleRoutesLocalCapException(dailyCount = dailyRequestCount, dailyCap = dailyCap)
            )
        }
        // Note: Google Routes v2 routeModifiers does not expose an avoidUnpaved flag;
        // parameter accepted for signature parity with TomTomClient.
        @Suppress("UNUSED_VARIABLE")
        val _unusedAvoidUnpaved = avoidUnpaved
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
        }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun httpPost(
        urlString: String,
        jsonBody: String,
        apiKey: String,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 8_000
    ): String {
        val headers = buildMap {
            put("Content-Type", "application/json; charset=UTF-8")
            put("Accept", "application/json")
            put("X-Goog-Api-Key", apiKey)
            put("X-Goog-FieldMask", PRO_TIER_FIELD_MASK)
            if (!androidPackageName.isNullOrBlank()) {
                put("X-Android-Package", androidPackageName)
            }
            if (!androidCertSha1.isNullOrBlank()) {
                put("X-Android-Cert", androidCertSha1)
            }
        }
        return try {
            val res = SahlHttpClient.request(
                url = urlString,
                method = "POST",
                headers = headers,
                body = jsonBody,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                maxRetries = 1
            )
            if (res.code !in 200..299) {
                throw classifyHttpError(res.code, res.body)
            }
            res.body
        } catch (e: SocketTimeoutException) {
            throw IllegalStateException("Google Routes API timed out", e)
        }
    }

    companion object {
        const val DEFAULT_DAILY_CAP = 500
        private val dailyCounterLock = Any()
        @Volatile private var dailyCounterDay: Long = 0L
        @Volatile private var dailyRequestCount: Int = 0

        private fun checkAndIncrementDailyCounter(cap: Int): Int? {
            if (cap <= 0) return 0
            val today = System.currentTimeMillis() / 86_400_000L
            synchronized(dailyCounterLock) {
                if (today != dailyCounterDay) {
                    dailyCounterDay = today
                    dailyRequestCount = 0
                }
                if (dailyRequestCount >= cap) {
                    return null
                }
                dailyRequestCount++
                return dailyRequestCount
            }
        }

        fun resetDailyCounter() {
            synchronized(dailyCounterLock) {
                dailyCounterDay = 0L
                dailyRequestCount = 0
            }
        }

        fun getDailyRequestCount(): Int = synchronized(dailyCounterLock) { dailyRequestCount }

        @Volatile private var defaultAndroidPackageName: String? = null
        @Volatile private var defaultAndroidCertSha1: String? = null

        fun configureAndroidIdentity(packageName: String?, certSha1: String?) {
            defaultAndroidPackageName = packageName?.takeIf { it.isNotBlank() }
            defaultAndroidCertSha1 = certSha1?.takeIf { it.isNotBlank() }
        }

        const val COMPUTE_ROUTES_URL = "https://routes.googleapis.com/directions/v2:computeRoutes"

        /**
         * Strict Pro-tier field mask. Do NOT add Enterprise fields (e.g. tollInfo, extra polyline details).
         */
        const val PRO_TIER_FIELD_MASK =
            "routes.duration,routes.staticDuration,routes.distanceMeters," +
                "routes.polyline.encodedPolyline,routes.legs.steps," +
                "routes.routeLabels,routes.travelAdvisory.speedReadingIntervals"

        /**
         * Accurately classifies Google Routes API HTTP errors by HTTP status code and JSON error.status:
         * - HTTP 429 or RESOURCE_EXHAUSTED -> [GoogleRoutesQuotaException]
         * - HTTP 401/403 or PERMISSION_DENIED/UNAUTHENTICATED -> [GoogleRoutesAuthException]
         * - HTTP 400 or INVALID_ARGUMENT -> [GoogleRoutesBadRequestException]
         * - Other errors -> [IllegalStateException]
         */
        fun classifyHttpError(code: Int, errorBody: String): Throwable {
            val (apiStatus, apiMessage) = runCatching {
                val root = JSONObject(errorBody)
                val err = root.optJSONObject("error")
                val st = err?.optString("status", "")?.trim()?.takeIf { it.isNotEmpty() }
                val msg = err?.optString("message", "")?.trim()?.takeIf { it.isNotEmpty() }
                st to msg
            }.getOrDefault(null to null)
            val detail = listOfNotNull("HTTP $code", apiStatus, apiMessage).joinToString(" · ")
            return when {
                code == 429 || apiStatus.equals("RESOURCE_EXHAUSTED", ignoreCase = true) ->
                    GoogleRoutesQuotaException("Google Routes API quota reached ($detail)", httpCode = code, apiStatus = apiStatus)
                code == 401 || code == 403 || apiStatus.equals("PERMISSION_DENIED", ignoreCase = true) || apiStatus.equals("UNAUTHENTICATED", ignoreCase = true) ->
                    GoogleRoutesAuthException("Google Routes API unauthorized ($detail)", httpCode = code, apiStatus = apiStatus)
                code == 400 || apiStatus.equals("INVALID_ARGUMENT", ignoreCase = true) ->
                    GoogleRoutesBadRequestException("Google Routes API bad request ($detail)", httpCode = code, apiStatus = apiStatus)
                else -> IllegalStateException("Google Routes API error ($detail)")
            }
        }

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
                    put("extraComputations", JSONArray().put("TRAFFIC_ON_POLYLINE"))
                    put("routeModifiers", JSONObject().apply {
                        put("avoidTolls", avoidTolls)
                        put("avoidHighways", avoidHighways)
                        put("avoidFerries", avoidFerries)
                    })
                }
                put("computeAlternativeRoutes", computeAlternatives && waypoints.isEmpty())
                // Verified: HIGH_QUALITY is compatible with TRAFFIC_AWARE + TRAFFIC_ON_POLYLINE and stays in Compute Routes Pro SKU.
                put("polylineQuality", "HIGH_QUALITY")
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

        fun mapManeuver(raw: String?): ManeuverKind = mapManeuver(raw, instruction = null)

        fun mapManeuver(raw: String?, instruction: String?): ManeuverKind = when (raw?.uppercase()) {
            "DEPART" -> ManeuverKind.DEPART
            "STRAIGHT", "NAME_CHANGE" -> ManeuverKind.STRAIGHT
            "TURN_SLIGHT_LEFT", "FORK_LEFT", "KEEP_LEFT", "MERGE_LEFT" -> ManeuverKind.SLIGHT_LEFT
            "TURN_SLIGHT_RIGHT", "FORK_RIGHT", "KEEP_RIGHT", "MERGE_RIGHT" -> ManeuverKind.SLIGHT_RIGHT
            "MERGE" -> when (com.sahl.maps.nav.RouteStepAligner.inferDirectionSign(instruction)) {
                1 -> ManeuverKind.SLIGHT_RIGHT
                -1 -> ManeuverKind.SLIGHT_LEFT
                else -> ManeuverKind.STRAIGHT
            }
            "TURN_LEFT" -> ManeuverKind.TURN_LEFT
            "TURN_RIGHT" -> ManeuverKind.TURN_RIGHT
            "TURN_SHARP_LEFT" -> ManeuverKind.SHARP_LEFT
            "TURN_SHARP_RIGHT" -> ManeuverKind.SHARP_RIGHT
            "UTURN_LEFT", "UTURN_RIGHT" -> ManeuverKind.UTURN
            "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT" -> ManeuverKind.ROUNDABOUT
            "RAMP_LEFT", "OFF_RAMP_LEFT", "ON_RAMP_LEFT" -> ManeuverKind.EXIT_LEFT
            "RAMP_RIGHT", "OFF_RAMP_RIGHT", "ON_RAMP_RIGHT" -> ManeuverKind.EXIT_RIGHT
            "ARRIVE" -> ManeuverKind.ARRIVE
            else -> ManeuverKind.STRAIGHT
        }

        private fun mapSpeedLevel(speed: String?): CongestionLevel = when (speed?.uppercase()) {
            "TRAFFIC_JAM" -> CongestionLevel.HEAVY
            "SLOW" -> CongestionLevel.SLOW
            "NORMAL" -> CongestionLevel.CLEAR
            else -> CongestionLevel.CLEAR
        }

        private val BLOCK_HTML_TAG_REGEX =
            Regex("""<\s*/?\s*(?:div|p|br|li|tr|h[1-6])\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val ANY_HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val NUMERIC_HTML_ENTITY_REGEX = Regex("""&#(\d+);""")
        private val HEX_HTML_ENTITY_REGEX = Regex("""&#x([0-9a-fA-F]+);""")
        private val ARABIC_CHAR_REGEX = Regex("""[\u0600-\u06FF]""")

        /**
         * Cleans HTML navigation instructions from Google Routes API:
         * replaces block-level tags (`<div>`, `</div>`, `<br>`, etc.) with `", "` (or `"، "` for Arabic)
         * before stripping inline tags and decoding HTML entities (`&amp;`, `&nbsp;`, etc.) so adjacent
         * sentences never concatenate (e.g. `"Salwa RdDestination will be..."`).
         */
        internal fun cleanHtmlInstruction(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val hasArabic = ARABIC_CHAR_REGEX.containsMatchIn(raw)
            val sep = if (hasArabic) "، " else ", "
            var text = raw.replace(BLOCK_HTML_TAG_REGEX, sep)
            text = text.replace(ANY_HTML_TAG_REGEX, "")
            text = decodeHtmlEntities(text)
            text = text.replace('\u00A0', ' ')
                .replace(Regex("""\r?\n+"""), sep)
                .replace(Regex("""[ \t]+"""), " ")
                .replace(Regex("""\s*([,،])\s*"""), sep)
                .replace(Regex("""(?:[,،]\s*){2,}"""), sep)
                .replace(Regex("""([.!?؟])\s*[,،]\s*"""), "$1 ")
                .trim()
                .trimStart(',', '،', ' ')
                .trimEnd(',', '،', ' ')
            return text
        }

        private fun decodeHtmlEntities(input: String): String {
            if (!input.contains('&')) return input
            var out = input
                .replace("&nbsp;", " ", ignoreCase = true)
                .replace("&amp;", "&", ignoreCase = true)
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true)
                .replace("&lt;", "<", ignoreCase = true)
                .replace("&gt;", ">", ignoreCase = true)
            out = NUMERIC_HTML_ENTITY_REGEX.replace(out) { match ->
                val cp = match.groupValues[1].toIntOrNull()
                if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
            }
            out = HEX_HTML_ENTITY_REGEX.replace(out) { match ->
                val cp = match.groupValues[1].toIntOrNull(16)
                if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
            }
            return out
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

                // Traffic speed reading intervals (route-level travelAdvisory preferred; leg-level fallback)
                val trafficSections = mutableListOf<TrafficSection>()
                val lastIdx = points.lastIndex
                fun appendSpeedIntervals(intervals: JSONArray?) {
                    if (intervals == null) return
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
                val routeIntervals = r.optJSONObject("travelAdvisory")?.optJSONArray("speedReadingIntervals")
                if (routeIntervals != null && routeIntervals.length() > 0) {
                    appendSpeedIntervals(routeIntervals)
                } else {
                    val advisoryLegs = r.optJSONArray("legs")
                    if (advisoryLegs != null) {
                        for (li in 0 until advisoryLegs.length()) {
                            val legIntervals = advisoryLegs.optJSONObject(li)
                                ?.optJSONObject("travelAdvisory")
                                ?.optJSONArray("speedReadingIntervals")
                            appendSpeedIntervals(legIntervals)
                        }
                    }
                }

                // Steps across legs
                val steps = mutableListOf<NavStep>()
                val parsedLegs = mutableListOf<RouteLeg>()
                val legs = r.optJSONArray("legs")
                val trafficTimeScale = if (staticDurationSec > 0 && durationSec > 0) {
                    durationSec.toDouble() / staticDurationSec.toDouble()
                } else {
                    1.0
                }
                var offsetMeters = 0
                var offsetSeconds = 0
                var lastLegEndIdx = 0
                if (legs != null) {
                    for (li in 0 until legs.length()) {
                        val leg = legs.optJSONObject(li) ?: continue
                        val legSteps = leg.optJSONArray("steps")
                        var legDistAccum = 0
                        var legDurAccum = 0
                        if (legSteps != null) {
                            for (si in 0 until legSteps.length()) {
                                val s = legSteps.optJSONObject(si) ?: continue
                                val navInstr = s.optJSONObject("navigationInstruction")
                                val rawManeuver = navInstr?.optString("maneuver")
                                val instruction = cleanHtmlInstruction(navInstr?.optString("instructions"))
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
                                val mappedKind = mapManeuver(rawManeuver, instruction)
                                // Google Routes v2 frequently omits maneuver or emits STRAIGHT on steps[0]
                                // ("Head north on ..."). Mark as DEPART so navigation never stalls on step 0.
                                val maneuverKind = if (
                                    li == 0 && si == 0 &&
                                    (rawManeuver.isNullOrBlank() ||
                                        rawManeuver.equals("DEPART", ignoreCase = true) ||
                                        rawManeuver.equals("STRAIGHT", ignoreCase = true))
                                ) {
                                    ManeuverKind.DEPART
                                } else {
                                    mappedKind
                                }
                                val exitNum = if (maneuverKind == ManeuverKind.ROUNDABOUT) {
                                    com.sahl.maps.nav.RoundaboutExitHelper.extractExitNumber(instruction)
                                } else null
                                val highwayExit = com.sahl.maps.nav.HighwayExitHelper.extractFromInstruction(
                                    instruction = instruction,
                                    maneuver = maneuverKind
                                )
                                val signpostText = com.sahl.maps.nav.HighwayExitHelper.extractSignpostFromInstruction(
                                    instruction = instruction,
                                    maneuver = maneuverKind
                                )
                                val parsedLanes = parseStepLanes(s.optJSONArray("lanes") ?: navInstr?.optJSONArray("lanes"))
                                val extractedStreet = com.sahl.maps.nav.RouteStepAligner.extractStreetFromInstruction(instruction)
                                val scaledOffsetSec = kotlin.math.round(offsetSeconds * trafficTimeScale).toInt()
                                    .coerceIn(0, durationSec.coerceAtLeast(offsetSeconds))
                                steps.add(
                                    NavStep(
                                        point = stepPt,
                                        routeOffsetMeters = offsetMeters,
                                        maneuver = maneuverKind,
                                        instruction = instruction,
                                        street = extractedStreet,
                                        roundaboutExitNumber = exitNum,
                                        lanes = parsedLanes,
                                        routeOffsetSeconds = scaledOffsetSec,
                                        signpostText = signpostText,
                                        exitNumber = highwayExit
                                    )
                                )
                                offsetMeters += stepDist
                                offsetSeconds += stepDur
                                legDistAccum += stepDist
                                legDurAccum += stepDur
                            }
                        }
                        val legDistance = leg.optInt("distanceMeters", legDistAccum).coerceAtLeast(0)
                        val legDurationRaw = parseDurationSeconds(leg.optString("duration"))
                        val legDuration = if (legDurationRaw > 0) legDurationRaw else {
                            kotlin.math.round(legDurAccum * trafficTimeScale).toInt().coerceAtLeast(0)
                        }
                        val legEndPt = legSteps?.let { ls ->
                            if (ls.length() > 0) {
                                ls.optJSONObject(ls.length() - 1)
                                    ?.optJSONObject("endLocation")
                                    ?.optJSONObject("latLng")
                                    ?.let { GeoPoint(it.optDouble("latitude", Double.NaN), it.optDouble("longitude", Double.NaN)) }
                                    ?.takeIf { it.lat.isFinite() && it.lon.isFinite() }
                            } else null
                        }
                        val legEndIdx = if (li == legs.length() - 1) {
                            points.lastIndex
                        } else if (legEndPt != null) {
                            var best = lastLegEndIdx
                            var bestDist = Double.MAX_VALUE
                            for (pi in lastLegEndIdx..points.lastIndex) {
                                val d = com.sahl.maps.nav.GeoMath.distanceMeters(points[pi], legEndPt)
                                if (d < bestDist) {
                                    bestDist = d
                                    best = pi
                                }
                            }
                            best
                        } else {
                            if (lengthMeters > 0) {
                                ((offsetMeters.toDouble() / lengthMeters.toDouble()) * points.lastIndex)
                                    .toInt()
                                    .coerceIn(lastLegEndIdx, points.lastIndex)
                            } else lastLegEndIdx
                        }
                        lastLegEndIdx = legEndIdx
                        parsedLegs.add(
                            RouteLeg(
                                distanceMeters = legDistance,
                                durationSeconds = legDuration,
                                endPointIndex = legEndIdx
                            )
                        )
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

                val rawPlan = RoutePlan(
                    destination = destination,
                    points = points,
                    steps = steps,
                    trafficSections = trafficSections,
                    lengthMeters = lengthMeters,
                    travelTimeSeconds = durationSec,
                    trafficDelaySeconds = trafficDelaySec,
                    legs = parsedLegs
                )
                parsed.add(
                    isDefault to com.sahl.maps.nav.RouteStepAligner.alignRoutePlan(rawPlan)
                )
            }

            if (parsed.isEmpty()) throw IllegalStateException("Google Routes returned no valid routes")
            val ordered = parsed.sortedByDescending { it.first }.map { it.second }
            return ordered.take((1 + maxAlternatives).coerceAtLeast(1))
        }
    }
}
