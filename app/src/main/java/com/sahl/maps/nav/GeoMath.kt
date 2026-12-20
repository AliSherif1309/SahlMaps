package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.*

data class PolylineSnap(
    val snappedPoint: GeoPoint,
    val segmentIndex: Int,
    val distanceOffRouteMeters: Double,
    val distanceAlongRouteMeters: Double,
    val totalRouteLengthMeters: Double
) {
    val remainingDistanceMeters: Double
        get() = (totalRouteLengthMeters - distanceAlongRouteMeters).coerceAtLeast(0.0)
}

/**
 * Pure GPS fix quality filter used by NavigationService so low-accuracy or stale network
 * fixes cannot cause puck jitter when a fresh GPS fix (< 5s) is available.
 */
object GpsFilter {
    const val MAX_ACCURACY_WHEN_RECENT_GPS_M = 35f
    const val RECENT_GPS_WINDOW_MS = 5_000L

    fun shouldAccept(
        isGpsProvider: Boolean,
        accuracyMeters: Float,
        timestampMs: Long,
        lastGpsFixMs: Long
    ): Boolean {
        val hasRecentGps = lastGpsFixMs > 0L && (timestampMs - lastGpsFixMs) < RECENT_GPS_WINDOW_MS
        if (!isGpsProvider && hasRecentGps) return false
        if (hasRecentGps && accuracyMeters > MAX_ACCURACY_WHEN_RECENT_GPS_M) return false
        return true
    }
}

object GeoMath {

    private const val EARTH_RADIUS_M = 6_371_000.0
    const val LOCAL_WINDOW_BACK = 5
    const val LOCAL_WINDOW_FORWARD = 40
    const val LOCAL_FALLBACK_THRESHOLD_M = 45.0
    const val SNAP_MAX_DISTANCE_M = 18.0
    const val SNAP_MAX_BEARING_DIFF_DEG = 45.0

    fun segmentBearingDegrees(polyline: List<GeoPoint>, segmentIndex: Int): Float? {
        if (polyline.size < 2) return null
        val idx = segmentIndex.coerceIn(0, polyline.lastIndex - 1)
        val a = polyline[idx]
        val b = polyline[idx + 1]
        if (distanceMeters(a, b) < 0.5) return null
        return bearingDegrees(a, b)
    }

    /**
     * Returns true only when [snap] is within [maxDistanceMeters] (default 18m)
     * AND (when [hasValidBearing] is true) [actualBearingDeg] is within [maxBearingDiffDeg]
     * (default 45 deg) of the snapped route segment's bearing.
     */
    fun isSnapAligned(
        snap: PolylineSnap,
        polyline: List<GeoPoint>,
        actualBearingDeg: Float,
        hasValidBearing: Boolean,
        maxDistanceMeters: Double = SNAP_MAX_DISTANCE_M,
        maxBearingDiffDeg: Double = SNAP_MAX_BEARING_DIFF_DEG
    ): Boolean {
        if (snap.distanceOffRouteMeters > maxDistanceMeters) return false
        if (!hasValidBearing || !actualBearingDeg.isFinite()) return true
        val segBearing = segmentBearingDegrees(polyline, snap.segmentIndex) ?: return true
        return abs(shortestAngleDelta(actualBearingDeg, segBearing)) <= maxBearingDiffDeg
    }

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /**
     * Shortest signed angle delta in [-180, 180] from [fromDeg] to [toDeg] for smooth bearing interpolation.
     */
    fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
        var delta = (toDeg - fromDeg) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return delta
    }

    /**
     * Speed-adaptive navigation camera: city (~16.8 zoom / 48 deg tilt) -> highway (~15.0 zoom / 55 deg tilt).
     */
    fun speedAdaptiveCamera(speedKmh: Int): Pair<Double, Double> {
        val t = ((speedKmh - 30).toDouble() / 80.0).coerceIn(0.0, 1.0)
        val zoom = 16.8 - (1.8 * t)
        val tilt = 48.0 + (7.0 * t)
        return zoom to tilt
    }

    /**
     * Projects [point] onto [polyline].
     * When [hintSegmentIndex] is provided, searches a forward-biased local window
     * `[hint - 5, hint + 40]` first and only falls back to a full-route scan if
     * off-route distance exceeds 45m — preventing backward/return-leg jumps on U-turns
     * and cloverleaf interchanges.
     */
    fun snapToPolyline(
        point: GeoPoint,
        polyline: List<GeoPoint>,
        hintSegmentIndex: Int? = null
    ): PolylineSnap {
        if (polyline.isEmpty()) {
            return PolylineSnap(point, 0, Double.MAX_VALUE, 0.0, 0.0)
        }
        if (polyline.size == 1) {
            return PolylineSnap(polyline[0], 0, distanceMeters(point, polyline[0]), 0.0, 0.0)
        }

        val segCount = polyline.size - 1
        val cumDist = DoubleArray(polyline.size)
        for (i in 0 until segCount) {
            cumDist[i + 1] = cumDist[i] + distanceMeters(polyline[i], polyline[i + 1])
        }
        val totalLen = cumDist[segCount]

        if (hintSegmentIndex != null) {
            val clampedHint = hintSegmentIndex.coerceIn(0, segCount - 1)
            val startSeg = (clampedHint - LOCAL_WINDOW_BACK).coerceAtLeast(0)
            val endSeg = (clampedHint + LOCAL_WINDOW_FORWARD).coerceAtMost(segCount - 1)
            val localSnap = scanRange(point, polyline, cumDist, totalLen, startSeg, endSeg)
            if (localSnap.distanceOffRouteMeters <= LOCAL_FALLBACK_THRESHOLD_M) {
                return localSnap
            }
        }

        return scanRange(point, polyline, cumDist, totalLen, 0, segCount - 1)
    }

    private fun scanRange(
        point: GeoPoint,
        polyline: List<GeoPoint>,
        cumDist: DoubleArray,
        totalLen: Double,
        startSeg: Int,
        endSeg: Int
    ): PolylineSnap {
        var bestDist = Double.MAX_VALUE
        var bestPoint = polyline[startSeg]
        var bestSegIdx = startSeg
        var bestAlong = cumDist[startSeg]

        val cosLat = cos(Math.toRadians(point.lat))
        val px = point.lon * cosLat
        val py = point.lat

        for (i in startSeg..endSeg) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val segLen = cumDist[i + 1] - cumDist[i]

            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
            val d = distanceMeters(point, proj)

            if (d < bestDist) {
                bestDist = d
                bestPoint = proj
                bestSegIdx = i
                bestAlong = cumDist[i] + segLen * t
            }
        }

        return PolylineSnap(
            snappedPoint = bestPoint,
            segmentIndex = bestSegIdx,
            distanceOffRouteMeters = bestDist,
            distanceAlongRouteMeters = bestAlong,
            totalRouteLengthMeters = totalLen
        )
    }

    /**
     * Slices [polyline] strictly from the exact forward-snapped coordinate [snappedPoint]
     * on [segmentIndex] to the end of the route, eliminating any stale tail behind the vehicle.
     */
    fun remainingRoutePoints(
        polyline: List<GeoPoint>,
        snappedPoint: GeoPoint,
        segmentIndex: Int
    ): List<GeoPoint> {
        if (polyline.isEmpty()) return emptyList()
        if (polyline.size == 1) return listOf(polyline[0])
        val safeSeg = segmentIndex.coerceIn(0, polyline.lastIndex - 1)
        val nextIdx = safeSeg + 1
        val nextPt = polyline[nextIdx]
        val skipNext = distanceMeters(snappedPoint, nextPt) < 0.5 && nextIdx < polyline.lastIndex
        val startIdx = if (skipNext) nextIdx + 1 else nextIdx
        val result = ArrayList<GeoPoint>(polyline.size - startIdx + 1)
        result.add(snappedPoint)
        for (i in startIdx..polyline.lastIndex) {
            result.add(polyline[i])
        }
        return result
    }

    /**
     * Convenience overload that snaps [point] onto [polyline] (forward-biased by [hintSegmentIndex])
     * and returns the remaining polyline starting strictly at the projected coordinate.
     */
    fun remainingRoutePoints(
        polyline: List<GeoPoint>,
        point: GeoPoint,
        hintSegmentIndex: Int? = null
    ): List<GeoPoint> {
        if (polyline.size < 2) return polyline
        val snap = snapToPolyline(point, polyline, hintSegmentIndex)
        return remainingRoutePoints(polyline, snap.snappedPoint, snap.segmentIndex)
    }

    /**
     * Minimum distance in meters from [point] to any segment in [polyline].
     */
    fun distanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double =
        snapToPolyline(point, polyline).distanceOffRouteMeters

    /**
     * Detects the closest traffic incident within [maxOffRouteMeters] (default 80m) of the
     * remaining route polyline and within [maxAheadMeters] (default 1500m) ahead of the user.
     */
    fun findUpcomingIncident(
        incidents: List<com.sahl.maps.data.TrafficIncident>,
        routePoints: List<GeoPoint>,
        traversedPointIndex: Int,
        maxOffRouteMeters: Double = 80.0,
        maxAheadMeters: Double = 1500.0
    ): com.sahl.maps.data.TrafficIncident? {
        if (incidents.isEmpty() || routePoints.size < 2) return null
        val startIdx = traversedPointIndex.coerceIn(0, routePoints.lastIndex - 1)
        val remaining = routePoints.subList(startIdx, routePoints.size)
        var best: com.sahl.maps.data.TrafficIncident? = null
        var bestAhead = Double.MAX_VALUE
        for (inc in incidents) {
            val snap = snapToPolyline(inc.point, remaining)
            if (snap.distanceOffRouteMeters <= maxOffRouteMeters &&
                snap.distanceAlongRouteMeters in 1.0..maxAheadMeters &&
                snap.distanceAlongRouteMeters < bestAhead
            ) {
                bestAhead = snap.distanceAlongRouteMeters
                best = inc
            }
        }
        return best
    }

    /**
     * Projects [origin] forward by [distanceMeters] along [bearingDeg] (spherical Earth),
     * used for 3D navigation camera look-ahead so the car sits in the lower third of the viewport.
     */
    fun projectPoint(origin: GeoPoint, bearingDeg: Double, distanceMeters: Double): GeoPoint {
        if (!origin.lat.isFinite() || !origin.lon.isFinite() ||
            !bearingDeg.isFinite() || !distanceMeters.isFinite() || distanceMeters <= 0.0
        ) return origin
        val angDist = distanceMeters / EARTH_RADIUS_M
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.lat)
        val lon1 = Math.toRadians(origin.lon)

        val sinLat2 = (sin(lat1) * cos(angDist) + cos(lat1) * sin(angDist) * cos(brng)).coerceIn(-1.0, 1.0)
        val lat2 = asin(sinLat2)
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angDist) * cos(lat1),
            cos(angDist) - sin(lat1) * sin(lat2)
        )
        return GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    /**
     * Finds the nearest active Waze-style [RoadReport] within [corridorMeters] of the remaining route
     * and within [lookaheadMeters] ahead of the driver, returning the report and distance in meters.
     */
    fun findUpcomingReport(
        reports: List<com.sahl.maps.data.RoadReport>,
        routePoints: List<GeoPoint>,
        traversedPointIndex: Int,
        lookaheadMeters: Double = 850.0,
        corridorMeters: Double = 90.0
    ): Pair<com.sahl.maps.data.RoadReport, Int>? {
        if (reports.isEmpty() || routePoints.size < 2) return null
        val startIdx = traversedPointIndex.coerceIn(0, routePoints.lastIndex - 1)
        val remaining = routePoints.subList(startIdx, routePoints.size)
        var best: com.sahl.maps.data.RoadReport? = null
        var bestAhead = Double.MAX_VALUE
        for (rep in reports) {
            val snap = snapToPolyline(rep.point, remaining)
            if (snap.distanceOffRouteMeters <= corridorMeters &&
                snap.distanceAlongRouteMeters in 1.0..lookaheadMeters &&
                snap.distanceAlongRouteMeters < bestAhead
            ) {
                bestAhead = snap.distanceAlongRouteMeters
                best = rep
            }
        }
        return best?.let { it to bestAhead.roundToInt() }
    }
}

/**
 * Lightweight astronomical prayer-time estimator (Umm al-Qura / Qatar angle convention)
 * so Sahl Maps can show "Arrives 18 min before Maghrib" offline without extra permissions.
 */
object PrayerEtaHelper {

    enum class Prayer { FAJR, DHUHR, ASR, MAGHRIB, ISHA }

    data class PrayerArrivalHint(
        val prayer: Prayer,
        val minutesBeforePrayer: Int
    )

    fun computeHint(
        location: GeoPoint,
        etaMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): PrayerArrivalHint? {
        if (!location.lat.isFinite() || !location.lon.isFinite()) return null
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = etaMillis }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val tzHours = timeZone.getOffset(etaMillis) / 3_600_000.0
        val arrivalHour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0

        val b = Math.toRadians((360.0 / 365.0) * (dayOfYear - 81))
        val eotMinutes = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val decl = Math.toRadians(23.44 * sin(Math.toRadians((360.0 / 365.0) * (284 + dayOfYear))))
        val latRad = Math.toRadians(location.lat)

        val solarNoon = 12.0 + tzHours - (location.lon / 15.0) - (eotMinutes / 60.0)

        fun hourAngle(altitudeDeg: Double): Double? {
            val cosH = (sin(Math.toRadians(altitudeDeg)) - sin(latRad) * sin(decl)) /
                (cos(latRad) * cos(decl))
            if (!cosH.isFinite() || cosH < -1.0 || cosH > 1.0) return null
            return Math.toDegrees(acos(cosH)) / 15.0
        }

        val fajrH = hourAngle(-18.5)?.let { solarNoon - it }
        val dhuhrH = solarNoon + 2.0 / 60.0
        val asrAlt = Math.toDegrees(atan(1.0 / (1.0 + tan(abs(latRad - decl)))))
        val asrH = hourAngle(asrAlt)?.let { solarNoon + it }
        val maghribH = hourAngle(-0.833)?.let { solarNoon + it }
        val ishaH = maghribH?.plus(1.5) // Umm al-Qura 90 min after Maghrib

        val schedule = listOfNotNull(
            fajrH?.let { Prayer.FAJR to it },
            Prayer.DHUHR to dhuhrH,
            asrH?.let { Prayer.ASR to it },
            maghribH?.let { Prayer.MAGHRIB to it },
            ishaH?.let { Prayer.ISHA to it }
        )

        val upcoming = schedule
            .filter { (_, h) -> h.isFinite() }
            .map { (p, h) -> p to ((h - arrivalHour) * 60.0).roundToInt() }
            .firstOrNull { (_, diffMin) -> diffMin in 5..60 }
            ?: return null

        return PrayerArrivalHint(upcoming.first, upcoming.second)
    }
}
