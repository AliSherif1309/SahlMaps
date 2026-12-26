package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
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

/**
 * Lightweight, cached, non-blocking OSM `highway=traffic_signals` route enricher.
 *
 * Mirrors [OsmExitEnricher]:
 * - Instant zero-latency coverage from bundled red-light (`R`) cameras along the active route.
 * - One cached batched Overpass query for `node["highway"="traffic_signals"]` along the route corridor.
 * - Clusters nearby signal nodes within [CLUSTER_RADIUS_M] (40m) into ONE clean icon per
 *   intersection, snapped onto the route polyline so a 4-corner junction never renders 4 overlapping icons.
 */
object RouteTrafficSignalEnricher {

    const val CLUSTER_RADIUS_M = 40.0
    const val SPEED_BUMP_CLUSTER_RADIUS_M = 25.0
    const val MAX_ROUTE_DISTANCE_M = 35.0
    const val MAX_CAMERA_ROUTE_DISTANCE_M = 45.0
    const val CORRIDOR_SAMPLE_STEP_M = 400.0
    const val OVERPASS_SEARCH_RADIUS_M = 220
    const val MAX_CORRIDOR_SAMPLES = 24
    const val MAX_CACHE_ROUTES = 16
    private const val CONNECT_TIMEOUT_MS = 3_500
    private const val READ_TIMEOUT_MS = 4_500

    private val SPEED_BUMP_TAG_REGEX = Regex("^(bump|hump|table|cushion|rumble_strip)$", RegexOption.IGNORE_CASE)

    data class RouteInfrastructureResult(
        val signals: List<GeoPoint>,
        val speedBumps: List<GeoPoint>
    )

    private val routeCache = object : LinkedHashMap<String, RouteInfrastructureResult>(MAX_CACHE_ROUTES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RouteInfrastructureResult>?): Boolean =
            size > MAX_CACHE_ROUTES
    }

    internal fun clearCache() {
        synchronized(routeCache) { routeCache.clear() }
    }

    internal fun routeFingerprint(points: List<GeoPoint>): String {
        if (points.isEmpty()) return ""
        val first = points.first()
        val mid = points[points.size / 2]
        val last = points.last()
        return String.format(
            Locale.US,
            "%d|%.4f,%.4f|%.4f,%.4f|%.4f,%.4f",
            points.size,
            first.lat, first.lon,
            mid.lat, mid.lon,
            last.lat, last.lon
        )
    }

    /**
     * Extracts bundled red-light (`CameraType.RED_LIGHT`) junctions along [routePoints]
     * as instant zero-latency traffic signal coverage.
     */
    fun extractRedLightCameraSignals(
        routePoints: List<GeoPoint>,
        cameras: List<CameraPin>,
        maxRouteDistanceM: Double = MAX_CAMERA_ROUTE_DISTANCE_M
    ): List<GeoPoint> {
        if (routePoints.size < 2 || cameras.isEmpty()) return emptyList()
        val matches = ArrayList<GeoPoint>()
        for (cam in cameras) {
            if (cam.type != CameraType.RED_LIGHT) continue
            val snap = GeoMath.snapToPolyline(cam.point, routePoints)
            if (snap.distanceOffRouteMeters <= maxRouteDistanceM) {
                matches.add(snap.snappedPoint)
            }
        }
        return clusterTrafficSignals(matches, routePoints, CLUSTER_RADIUS_M, maxRouteDistanceM)
    }

    /**
     * Filters [candidates] to nodes within [maxRouteDistanceM] of [routePoints], then clusters
     * all nodes within [clusterRadiusM] (default 40m) into a single centroid snapped cleanly
     * onto the route junction.
     */
    fun clusterTrafficSignals(
        candidates: List<GeoPoint>,
        routePoints: List<GeoPoint>,
        clusterRadiusM: Double = CLUSTER_RADIUS_M,
        maxRouteDistanceM: Double = MAX_ROUTE_DISTANCE_M
    ): List<GeoPoint> {
        if (candidates.isEmpty() || routePoints.size < 2) return emptyList()

        val onRoute = ArrayList<GeoPoint>()
        for (pt in candidates) {
            if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
            val snap = GeoMath.snapToPolyline(pt, routePoints)
            if (snap.distanceOffRouteMeters <= maxRouteDistanceM) {
                onRoute.add(snap.snappedPoint)
            }
        }
        if (onRoute.isEmpty()) return emptyList()

        val visited = BooleanArray(onRoute.size)
        val clustered = ArrayList<GeoPoint>()
        for (i in onRoute.indices) {
            if (visited[i]) continue
            visited[i] = true
            val members = ArrayList<GeoPoint>()
            members.add(onRoute[i])

            // Expand single-linkage neighborhood within clusterRadiusM so all 4 corners of an
            // intersection collapse into one clean icon.
            var idx = 0
            while (idx < members.size) {
                val cur = members[idx++]
                for (j in onRoute.indices) {
                    if (visited[j]) continue
                    if (GeoMath.distanceMeters(cur, onRoute[j]) <= clusterRadiusM) {
                        visited[j] = true
                        members.add(onRoute[j])
                    }
                }
            }

            var sumLat = 0.0
            var sumLon = 0.0
            for (m in members) {
                sumLat += m.lat
                sumLon += m.lon
            }
            val centroid = GeoPoint(sumLat / members.size, sumLon / members.size)
            val snappedCentroid = GeoMath.snapToPolyline(centroid, routePoints).snappedPoint
            clustered.add(snappedCentroid)
        }
        return clustered
    }

    internal fun sampleRouteCorridorPoints(
        routePoints: List<GeoPoint>,
        stepMeters: Double = CORRIDOR_SAMPLE_STEP_M,
        maxSamples: Int = MAX_CORRIDOR_SAMPLES
    ): List<GeoPoint> {
        if (routePoints.size < 2) return routePoints
        val sampled = ArrayList<GeoPoint>()
        sampled.add(routePoints.first())
        var accum = 0.0
        for (i in 0 until routePoints.lastIndex) {
            accum += GeoMath.distanceMeters(routePoints[i], routePoints[i + 1])
            if (accum >= stepMeters) {
                sampled.add(routePoints[i + 1])
                accum = 0.0
            }
        }
        if (GeoMath.distanceMeters(sampled.last(), routePoints.last()) > 50.0) {
            sampled.add(routePoints.last())
        }
        if (sampled.size <= maxSamples) return sampled
        val stride = (sampled.size - 1).toDouble() / (maxSamples - 1).coerceAtLeast(1)
        return List(maxSamples) { k ->
            sampled[(k * stride).toInt().coerceIn(0, sampled.lastIndex)]
        }
    }

    /**
     * Builds ONE batched Overpass QL query for `node["highway"="traffic_signals"]` along [routePoints].
     */
    fun buildBatchedTrafficSignalQuery(
        routePoints: List<GeoPoint>,
        radiusMeters: Int = OVERPASS_SEARCH_RADIUS_M
    ): String {
        val safeRadius = radiusMeters.coerceIn(50, 350)
        val samples = sampleRouteCorridorPoints(routePoints)
        val clauses = samples
            .filter { it.lat.isFinite() && it.lon.isFinite() }
            .distinctBy { String.format(Locale.US, "%.4f,%.4f", it.lat, it.lon) }
            .take(MAX_CORRIDOR_SAMPLES)
            .joinToString("") { p ->
                String.format(
                    Locale.US,
                    "node[\"highway\"=\"traffic_signals\"](around:%d,%.5f,%.5f);" +
                        "node[\"traffic_calming\"~\"^(bump|hump|table|cushion|rumble_strip)$\"](around:%d,%.5f,%.5f);",
                    safeRadius,
                    p.lat,
                    p.lon,
                    safeRadius,
                    p.lat,
                    p.lon
                )
            }
        return "[out:json][timeout:6];($clauses);out body;"
    }

    /**
     * Parses Overpass JSON response elements with `highway=traffic_signals` into coordinates.
     */
    fun parseTrafficSignalNodes(json: String): List<GeoPoint> {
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
                    val tags = el.optJSONObject("tags")
                    if (tags != null && !tags.optString("highway").equals("traffic_signals", ignoreCase = true)) {
                        continue
                    }
                    add(GeoPoint(lat, lon))
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Parses Overpass JSON response elements with `traffic_calming` matching bump/hump/table/cushion/rumble_strip.
     */
    fun parseTrafficCalmingNodes(json: String): List<GeoPoint> {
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
                    val calming = tags.optString("traffic_calming")
                    if (!SPEED_BUMP_TAG_REGEX.matches(calming)) continue
                    add(GeoPoint(lat, lon))
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Clusters nearby speed-bump nodes within [clusterRadiusM] (default 25m) so double-mapped
     * crossings collapse into one clean icon along the route.
     */
    fun clusterSpeedBumps(
        candidates: List<GeoPoint>,
        routePoints: List<GeoPoint>,
        clusterRadiusM: Double = SPEED_BUMP_CLUSTER_RADIUS_M,
        maxRouteDistanceM: Double = MAX_ROUTE_DISTANCE_M
    ): List<GeoPoint> = clusterTrafficSignals(candidates, routePoints, clusterRadiusM, maxRouteDistanceM)

    /**
     * Merges Overpass speed bumps with user-saved personal bumps, deduplicating any pair within
     * [clusterRadiusM] (default 25m) while preserving exact coordinates of user-saved bumps first.
     */
    fun mergeBumps(
        overpassBumps: List<GeoPoint>,
        savedBumps: List<GeoPoint>,
        clusterRadiusM: Double = SPEED_BUMP_CLUSTER_RADIUS_M
    ): List<GeoPoint> {
        if (overpassBumps.isEmpty() && savedBumps.isEmpty()) return emptyList()
        val merged = ArrayList<GeoPoint>(savedBumps.size + overpassBumps.size)
        for (pt in savedBumps) {
            if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
            if (merged.none { GeoMath.distanceMeters(it, pt) <= clusterRadiusM }) {
                merged.add(pt)
            }
        }
        for (pt in overpassBumps) {
            if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
            if (merged.none { GeoMath.distanceMeters(it, pt) <= clusterRadiusM }) {
                merged.add(pt)
            }
        }
        return merged
    }

    /**
     * Fetches and caches clustered traffic signals AND speed bumps along [route] in ONE single
     * batched Overpass query (zero extra network calls). Never throws.
     */
    suspend fun fetchInfrastructureForRouteAsync(
        route: RoutePlan,
        bundledCameras: List<CameraPin> = emptyList()
    ): RouteInfrastructureResult {
        val pts = route.points
        if (pts.size < 2) return RouteInfrastructureResult(emptyList(), emptyList())
        val key = routeFingerprint(pts)
        val cached = synchronized(routeCache) { routeCache[key] }
        if (cached != null) return cached

        val redLightFallback = extractRedLightCameraSignals(pts, bundledCameras)
        val query = buildBatchedTrafficSignalQuery(pts)
        val rawBody = withContext(Dispatchers.IO) {
            fetchOverpassBody(query)
        }
        val osmSignals = if (rawBody != null) parseTrafficSignalNodes(rawBody) else emptyList()
        val osmBumps = if (rawBody != null) parseTrafficCalmingNodes(rawBody) else emptyList()
        val combinedSignals = ArrayList<GeoPoint>(osmSignals.size + redLightFallback.size).apply {
            addAll(osmSignals)
            addAll(redLightFallback)
        }
        val result = RouteInfrastructureResult(
            signals = clusterTrafficSignals(combinedSignals, pts, CLUSTER_RADIUS_M, MAX_ROUTE_DISTANCE_M),
            speedBumps = clusterSpeedBumps(osmBumps, pts, SPEED_BUMP_CLUSTER_RADIUS_M, MAX_ROUTE_DISTANCE_M)
        )
        // Never cache empty results from failed Overpass network fetches.
        if (rawBody != null) {
            synchronized(routeCache) { routeCache[key] = result }
        }
        return result
    }

    /**
     * Fetches and caches clustered traffic signal junctions along [route] (merging OSM Overpass
     * nodes with any bundled red-light camera junctions). Never throws.
     */
    suspend fun fetchSignalsForRouteAsync(
        route: RoutePlan,
        bundledCameras: List<CameraPin> = emptyList()
    ): List<GeoPoint> = fetchInfrastructureForRouteAsync(route, bundledCameras).signals

    private fun fetchOverpassBody(query: String): String? {
        val mirrors = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )
        val encoded = "data=" + URLEncoder.encode(query, "UTF-8")
        for (mirror in mirrors) {
            val result = runCatching {
                val conn = (URL(mirror).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    setRequestProperty("User-Agent", "SahlMaps-Android/1.0")
                }
                try {
                    conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode in 200..299) {
                        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }
}
