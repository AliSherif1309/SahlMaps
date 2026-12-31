package com.sahl.maps.nav

import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.RoutePlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

/**
 * Lightweight, cached, non-blocking OSM `motorway_junction` route enricher.
 *
 * When a route has highway ramp/exit/fork maneuvers missing an exit number, runs ONE
 * batched Overpass query for `node["highway"="motorway_junction"]["ref"]` near those
 * maneuver points (`<= 80m`, heading-compatible) to populate missing exit numbers and
 * signpost destinations (`destination`, `destination:ref`).
 */
object OsmExitEnricher {

    const val MAX_JUNCTION_MATCH_DIST_M = 80.0
    const val ADJACENT_EXIT_QUERY_RADIUS_M = 350
    const val ADJACENT_EXIT_BEFORE_MIN_M = 35.0
    const val ADJACENT_EXIT_BEFORE_MAX_M = 350.0
    const val ADJACENT_EXIT_AFTER_MIN_M = 35.0
    const val ADJACENT_EXIT_AFTER_MAX_M = 250.0
    const val ADJACENT_EXIT_MAX_LATERAL_M = 25.0
    const val ADJACENT_EXIT_MAX_COUNT = 3
    const val MAX_BATCH_EXIT_POINTS = 20
    const val MAX_HEADING_DELTA_DEG = 60f
    const val MAX_CACHE_ROUTES = 16
    private const val CONNECT_TIMEOUT_MS = 3_500
    private const val READ_TIMEOUT_MS = 4_500

    data class JunctionTag(
        val id: Long,
        val point: GeoPoint,
        val ref: String,
        val destination: String = "",
        val destinationRef: String = "",
        val name: String = ""
    )

    private val routeCache = object : LinkedHashMap<String, List<JunctionTag>>(MAX_CACHE_ROUTES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<JunctionTag>>?): Boolean =
            size > MAX_CACHE_ROUTES
    }

    internal fun clearCache() {
        synchronized(routeCache) { routeCache.clear() }
    }

    internal fun isExitOrForkManeuver(maneuver: ManeuverKind): Boolean =
        maneuver == ManeuverKind.EXIT_RIGHT ||
            maneuver == ManeuverKind.EXIT_LEFT ||
            maneuver == ManeuverKind.SLIGHT_RIGHT ||
            maneuver == ManeuverKind.SLIGHT_LEFT

    /**
     * Returns indices of ramp/exit/fork maneuvers missing a highway exit number.
     */
    fun findStepsNeedingExitEnrichment(steps: List<NavStep>): List<Int> =
        steps.indices.filter { idx ->
            val step = steps[idx]
            isExitOrForkManeuver(step.maneuver) && HighwayExitHelper.resolveStepExitNumber(step).isEmpty()
        }

    /**
     * Returns indices of ALL ramp/exit/fork maneuvers (including ones that already have an exit number)
     * so adjacent neighboring exits can also be counted for multi-exit ordinal guidance.
     */
    fun findExitAndForkStepIndices(steps: List<NavStep>): List<Int> =
        steps.indices.filter { idx -> isExitOrForkManeuver(steps[idx].maneuver) }

    internal fun routeFingerprint(steps: List<NavStep>, indices: List<Int>): String =
        indices.take(MAX_BATCH_EXIT_POINTS).joinToString("|") { idx ->
            val p = steps[idx].point
            String.format(Locale.US, "%.4f,%.4f", p.lat, p.lon)
        }

    /**
     * Single batched Overpass QL query for `node["highway"="motorway_junction"]["ref"]`
     * around the given exit maneuver coordinates.
     */
    fun buildBatchedJunctionQuery(
        points: List<GeoPoint>,
        radiusMeters: Int = MAX_JUNCTION_MATCH_DIST_M.toInt()
    ): String {
        val safeRadius = radiusMeters.coerceIn(30, 120)
        val clauses = points
            .filter { it.lat.isFinite() && it.lon.isFinite() }
            .distinctBy { String.format(Locale.US, "%.4f,%.4f", it.lat, it.lon) }
            .take(MAX_BATCH_EXIT_POINTS)
            .joinToString("") { p ->
                String.format(
                    Locale.US,
                    "node[\"highway\"=\"motorway_junction\"][\"ref\"](around:%d,%.5f,%.5f);",
                    safeRadius,
                    p.lat,
                    p.lon
                )
            }
        return "[out:json][timeout:6];($clauses);out body;"
    }

    /**
     * Single batched Overpass QL query for ALL `node["highway"="motorway_junction"]` (with or
     * without `ref`) within [radiusMeters] around exit/fork points so adjacent exits are detected.
     */
    fun buildBatchedAdjacentExitQuery(
        points: List<GeoPoint>,
        radiusMeters: Int = ADJACENT_EXIT_QUERY_RADIUS_M
    ): String {
        val safeRadius = radiusMeters.coerceIn(100, 450)
        val clauses = points
            .filter { it.lat.isFinite() && it.lon.isFinite() }
            .distinctBy { String.format(Locale.US, "%.4f,%.4f", it.lat, it.lon) }
            .take(MAX_BATCH_EXIT_POINTS)
            .joinToString("") { p ->
                String.format(
                    Locale.US,
                    "node[\"highway\"=\"motorway_junction\"](around:%d,%.5f,%.5f);",
                    safeRadius,
                    p.lat,
                    p.lon
                )
            }
        return "[out:json][timeout:6];($clauses);out body;"
    }

    /**
     * Parses Overpass JSON elements into structured [JunctionTag] entries.
     */
    fun parseMotorwayJunctions(
        json: String,
        preferArabic: Boolean = false,
        includeUnnumbered: Boolean = false
    ): List<JunctionTag> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(json)
            val elements = root.optJSONArray("elements") ?: return emptyList()
            buildList {
                for (i in 0 until elements.length()) {
                    val el = elements.optJSONObject(i) ?: continue
                    if (el.optString("type") != "node") continue
                    val lat = el.optDouble("lat", Double.NaN)
                    val lon = el.optDouble("lon", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val tags = el.optJSONObject("tags") ?: continue
                    if (!tags.optString("highway").equals("motorway_junction", ignoreCase = true)) continue
                    val rawRef = tags.optString("ref").trim()
                    if (rawRef.isEmpty() && !includeUnnumbered) continue
                    val normalizedRef = if (rawRef.isEmpty()) "" else HighwayExitHelper.normalizeExitToken(rawRef).ifEmpty { rawRef }
                    val dest = if (preferArabic) {
                        tags.optString("destination:ar").trim()
                            .ifEmpty { tags.optString("destination").trim() }
                            .ifEmpty { tags.optString("destination:en").trim() }
                    } else {
                        tags.optString("destination:en").trim()
                            .ifEmpty { tags.optString("destination").trim() }
                            .ifEmpty { tags.optString("destination:ar").trim() }
                    }
                    val destRef = tags.optString("destination:ref").trim()
                    val name = if (preferArabic) {
                        tags.optString("name:ar").trim().ifEmpty { tags.optString("name").trim() }
                    } else {
                        tags.optString("name:en").trim().ifEmpty { tags.optString("name").trim() }
                    }
                    add(
                        JunctionTag(
                            id = el.optLong("id", i.toLong()),
                            point = GeoPoint(lat, lon),
                            ref = normalizedRef,
                            destination = dest,
                            destinationRef = destRef,
                            name = name
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Checks whether a candidate `motorway_junction` node is heading-compatible with the
     * approaching route segment at [stepPoint] (rejects nodes far behind or across the opposite
     * carriageway when the approaching segment bearing is known).
     */
    internal fun isJunctionHeadingCompatible(
        stepPoint: GeoPoint,
        junctionPoint: GeoPoint,
        approachBearingDeg: Float?,
        maxHeadingDeltaDeg: Float = MAX_HEADING_DELTA_DEG
    ): Boolean {
        val dist = GeoMath.distanceMeters(stepPoint, junctionPoint)
        if (!dist.isFinite() || dist > MAX_JUNCTION_MATCH_DIST_M) return false
        if (approachBearingDeg == null || !approachBearingDeg.isFinite()) return true
        // Directly on top of the maneuver point -> always accept
        if (dist <= 18.0) return true
        val bearingToJunction = GeoMath.bearingDegrees(stepPoint, junctionPoint)
        val delta = abs(GeoMath.shortestAngleDelta(approachBearingDeg, bearingToJunction))
        // Allow slightly ahead (<= maxHeadingDeltaDeg) or slightly behind along the same axis (<= 180-120)
        // Reject broadside opposite-carriageway nodes (~90° off at > 35m) and far-behind nodes
        val lateralM = dist * kotlin.math.sin(Math.toRadians(delta.toDouble())).let { abs(it) }
        return if (delta <= maxHeadingDeltaDeg) {
            true
        } else {
            dist <= 35.0 && lateralM <= 22.0
        }
    }

    /**
     * Enriches missing `exitNumber`, `signpostText`, and adjacent-exit counts
     * (`adjacentExitsBefore` / `adjacentExitsAfter`) on [route]'s exit/ramp/fork steps
     * using matched OSM `motorway_junction` tags.
     */
    fun enrichSteps(
        route: RoutePlan,
        junctions: List<JunctionTag>,
        maxDistanceMeters: Double = MAX_JUNCTION_MATCH_DIST_M
    ): RoutePlan {
        if (junctions.isEmpty() || route.steps.isEmpty()) return route
        val exitIndices = findExitAndForkStepIndices(route.steps)
        if (exitIndices.isEmpty()) return route

        val geom = if (route.points.size >= 2) GeoMath.precomputeRoute(route.points) else null
        var changed = false
        val updatedSteps = route.steps.toMutableList()

        for (idx in exitIndices) {
            val step = updatedSteps[idx]
            val stepSnap = geom?.let { g -> GeoMath.snapToPolyline(step.point, g.points) }
            val stepAlongM = if (geom != null && stepSnap != null) {
                geom.cumulativeDistances.getOrElse(stepSnap.segmentIndex) { 0.0 } +
                    GeoMath.distanceMeters(geom.points[stepSnap.segmentIndex], stepSnap.snappedPoint)
            } else {
                step.routeOffsetMeters.toDouble()
            }
            val approachBearing = geom?.let { g ->
                val snap = stepSnap ?: GeoMath.snapToPolyline(step.point, g.points)
                val bIdx = (snap.segmentIndex - 1).coerceAtLeast(0)
                g.segmentBearings.getOrNull(bIdx)?.takeIf { it.isFinite() }
                    ?: g.segmentBearings.getOrNull(snap.segmentIndex)?.takeIf { it.isFinite() }
            }

            var bestTag: JunctionTag? = null
            var bestDist = maxDistanceMeters + 0.01
            val needsExitRef = HighwayExitHelper.resolveStepExitNumber(step).isEmpty()
            for (tag in junctions) {
                val dist = GeoMath.distanceMeters(step.point, tag.point)
                if (dist > maxDistanceMeters || dist >= bestDist) continue
                if (!isJunctionHeadingCompatible(step.point, tag.point, approachBearing)) continue
                bestDist = dist
                bestTag = tag
            }

            // Count distinct heading-aligned, same-carriageway neighboring exits before/after
            val matchedId = bestTag?.id
            var exitsBefore = 0
            var exitsAfter = 0
            if (geom != null && geom.points.size >= 2) {
                val seenBeforeAlong = mutableListOf<Double>()
                val seenAfterAlong = mutableListOf<Double>()
                for (tag in junctions) {
                    if (matchedId != null && tag.id == matchedId) continue
                    val directDist = GeoMath.distanceMeters(step.point, tag.point)
                    if (!directDist.isFinite() || directDist > ADJACENT_EXIT_QUERY_RADIUS_M + 30.0) continue
                    val tagSnap = GeoMath.snapToPolyline(tag.point, geom.points)
                    if (tagSnap.distanceOffRouteMeters > ADJACENT_EXIT_MAX_LATERAL_M) continue
                    val tagAlongM = geom.cumulativeDistances.getOrElse(tagSnap.segmentIndex) { 0.0 } +
                        GeoMath.distanceMeters(geom.points[tagSnap.segmentIndex], tagSnap.snappedPoint)
                    val deltaAlong = tagAlongM - stepAlongM
                    val relAbs = abs(deltaAlong)
                    if (deltaAlong < 0.0 && relAbs in ADJACENT_EXIT_BEFORE_MIN_M..ADJACENT_EXIT_BEFORE_MAX_M) {
                        if (seenBeforeAlong.none { abs(it - tagAlongM) < 28.0 }) {
                            seenBeforeAlong.add(tagAlongM)
                        }
                    } else if (deltaAlong > 0.0 && relAbs in ADJACENT_EXIT_AFTER_MIN_M..ADJACENT_EXIT_AFTER_MAX_M) {
                        if (seenAfterAlong.none { abs(it - tagAlongM) < 28.0 }) {
                            seenAfterAlong.add(tagAlongM)
                        }
                    }
                }
                exitsBefore = seenBeforeAlong.size.coerceAtMost(ADJACENT_EXIT_MAX_COUNT)
                exitsAfter = seenAfterAlong.size.coerceAtMost(ADJACENT_EXIT_MAX_COUNT)
            }

            var newExitNum = step.exitNumber
            var newSignpost = step.signpostText
            if (needsExitRef && bestTag != null && bestTag.ref.isNotEmpty()) {
                newExitNum = HighwayExitHelper.normalizeExitToken(bestTag.ref).ifEmpty { bestTag.ref }
                if (newSignpost.isBlank()) {
                    newSignpost = buildSignpostFromJunction(bestTag)
                }
            } else if (newSignpost.isBlank() && bestTag != null) {
                val built = buildSignpostFromJunction(bestTag)
                if (built.isNotBlank()) newSignpost = built
            }

            if (newExitNum != step.exitNumber ||
                newSignpost != step.signpostText ||
                exitsBefore != step.adjacentExitsBefore ||
                exitsAfter != step.adjacentExitsAfter
            ) {
                updatedSteps[idx] = step.copy(
                    exitNumber = newExitNum,
                    signpostText = newSignpost,
                    adjacentExitsBefore = exitsBefore,
                    adjacentExitsAfter = exitsAfter
                )
                changed = true
            }
        }
        return if (changed) route.copy(steps = updatedSteps) else route
    }

    internal fun buildSignpostFromJunction(tag: JunctionTag): String {
        val parts = buildList {
            val ref = tag.destinationRef.replace(';', '/').trim()
            val dest = tag.destination.replace(";", " / ").trim()
            if (ref.isNotEmpty()) add(ref)
            if (dest.isNotEmpty()) add(dest)
            if (isEmpty() && tag.name.isNotBlank()) add(tag.name.trim())
        }
        return parts.joinToString(" · ")
    }

    /**
     * Non-blocking Overpass enrichment cached per route fingerprint.
     * Returns the enriched [RoutePlan] if any step gained an exit number/signpost, or `null`.
     */
    suspend fun enrichRouteAsync(
        route: RoutePlan,
        preferArabic: Boolean = false
    ): RoutePlan? = withContext(Dispatchers.IO) {
        val exitIndices = findExitAndForkStepIndices(route.steps)
        if (exitIndices.isEmpty()) return@withContext null

        val key = "adj|" + routeFingerprint(route.steps, exitIndices)
        val cached = synchronized(routeCache) { routeCache[key] }
        if (cached != null) {
            val enriched = enrichSteps(route, cached)
            return@withContext if (enriched !== route) enriched else null
        }

        val queryPoints = exitIndices.take(MAX_BATCH_EXIT_POINTS).map { route.steps[it].point }
        val query = buildBatchedAdjacentExitQuery(queryPoints)
        val encoded = URLEncoder.encode(query, "UTF-8")

        for (mirror in CameraStore.OVERPASS_MIRRORS.take(2)) {
            val parsed = runCatching {
                val body = httpGet("$mirror?data=$encoded")
                parseMotorwayJunctions(body, preferArabic = preferArabic, includeUnnumbered = true)
            }.getOrNull()
            if (parsed != null) {
                synchronized(routeCache) { routeCache[key] = parsed }
                val enriched = enrichSteps(route, parsed)
                return@withContext if (enriched !== route) enriched else null
            }
        }
        null
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", CameraStore.OVERPASS_USER_AGENT)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return body
        } finally {
            conn.disconnect()
        }
    }
}
