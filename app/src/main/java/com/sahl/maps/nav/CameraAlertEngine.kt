package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.GeoPoint
import kotlin.math.abs
import kotlin.math.cos

data class CameraAlertState(
    val camera: CameraPin,
    val distanceMeters: Int
) {
    val steppedDistanceMeters: Int
        get() = CameraAlertEngine.stepDistanceMeters(distanceMeters)
}

/**
 * Directional speed-adaptive camera alert engine:
 * - Triggers ahead at 600m (>= 80 km/h), 450m (50-79 km/h), or 300m (< 50 km/h)
 * - Uses forward-vector dot-product check (cone <= 40° in free-drive) and rejects cameras behind
 * - Immediately dismisses once passed (distance increasing after reaching < 40m or behind cone)
 * - Enforces per-camera cooldown for voice TTS so alerts never spam repeatedly
 */
object CameraAlertEngine {

    const val ALERT_RADIUS_METERS = 400.0
    const val LEAD_DIST_HIGH_SPEED_M = 600.0
    const val LEAD_DIST_MED_SPEED_M = 450.0
    const val LEAD_DIST_LOW_SPEED_M = 300.0
    const val PASS_ARM_DISTANCE_M = 40
    const val MAX_AHEAD_ANGLE_DEG = 55f
    const val FREE_DRIVE_CONE_DEG = 40f
    const val FREE_DRIVE_MIN_SPEED_KMH = 15f
    const val FREE_DRIVE_MAX_LATERAL_M = 35.0
    const val FREE_DRIVE_MAX_DIR_DELTA_DEG = 50f
    const val NAV_CORRIDOR_CONE_DEG = 45f
    const val NAV_CORRIDOR_CURVED_CONE_DEG = 85f
    const val MAX_OPPOSITE_DIR_ANGLE_DEG = 70f
    const val DEFAULT_COOLDOWN_MS = 90_000L

    fun isFreeDriveCoPilotSpeed(speedKmh: Int): Boolean =
        speedKmh >= FREE_DRIVE_MIN_SPEED_KMH.toInt()

    /**
     * Rounds an approaching camera's remaining distance cleanly for live Phone & Android Auto
     * countdown banners:
     * - Above 200 m: nearest 50 m (e.g. 500, 450, 400, 350, 300, 250)
     * - 10..200 m: nearest 10 m (e.g. 200, 190, 150, 100, 50, 40, 30, 20, 10)
     * - Below 10 m: exact non-negative meters
     */
    fun stepDistanceMeters(meters: Int): Int {
        val m = meters.coerceAtLeast(0)
        return when {
            m > 200 -> ((m + 25) / 50) * 50
            m >= 10 -> ((m + 5) / 10) * 10
            else -> m
        }
    }

    /**
     * Perpendicular lateral distance (meters) of a camera from the driver's forward heading ray.
     */
    fun lateralOffsetMeters(
        distanceMeters: Double,
        currentBearingDeg: Float,
        bearingToCameraDeg: Float
    ): Double {
        val deltaRad = Math.toRadians(GeoMath.shortestAngleDelta(currentBearingDeg, bearingToCameraDeg).toDouble())
        return abs(distanceMeters * kotlin.math.sin(deltaRad))
    }

    fun leadDistanceMetersForSpeed(speedKmh: Float): Double = when {
        !speedKmh.isFinite() || speedKmh < 50f -> LEAD_DIST_LOW_SPEED_M
        speedKmh < 80f -> LEAD_DIST_MED_SPEED_M
        else -> LEAD_DIST_HIGH_SPEED_M
    }

    fun isAheadDotProduct(
        currentBearingDeg: Float,
        bearingToCameraDeg: Float,
        maxConeDeg: Float
    ): Boolean {
        val deltaRad = Math.toRadians(GeoMath.shortestAngleDelta(currentBearingDeg, bearingToCameraDeg).toDouble())
        val thresholdCos = cos(Math.toRadians(maxConeDeg.toDouble()))
        return cos(deltaRad) >= thresholdCos
    }

    fun findApproachingCamera(
        cameras: List<CameraPin>,
        currentPos: GeoPoint,
        currentBearingDeg: Float,
        hasReliableBearing: Boolean,
        cooldownMap: Map<String, Long>,
        nowMs: Long,
        alertRadiusMeters: Double = ALERT_RADIUS_METERS,
        cooldownMs: Long = DEFAULT_COOLDOWN_MS
    ): CameraAlertState? {
        if (cameras.isEmpty() || !currentPos.lat.isFinite() || !currentPos.lon.isFinite()) return null
        var bestCamera: CameraPin? = null
        var bestDist = Double.POSITIVE_INFINITY

        for (cam in cameras) {
            if (cam.type == com.sahl.maps.data.CameraType.SURVEILLANCE) continue
            val lastAlert = cooldownMap[cam.id]
            if (lastAlert != null && (nowMs - lastAlert) < cooldownMs) continue

            val dist = GeoMath.distanceMeters(currentPos, cam.point)
            if (dist > alertRadiusMeters || dist >= bestDist) continue

            if (hasReliableBearing && currentBearingDeg.isFinite()) {
                val bearingToCam = GeoMath.bearingDegrees(currentPos, cam.point)
                if (!isAheadDotProduct(currentBearingDeg, bearingToCam, MAX_AHEAD_ANGLE_DEG)) continue

                val camHeading = cam.bearingDeg
                if (camHeading != null && camHeading.isFinite()) {
                    val dirDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, camHeading))
                    if (dirDelta > MAX_OPPOSITE_DIR_ANGLE_DEG) continue
                }
            }

            bestDist = dist
            bestCamera = cam
        }

        return bestCamera?.let { CameraAlertState(it, bestDist.toInt()) }
    }

    /**
     * Visual HUD tracking: returns the closest approaching camera with NO cooldown suppression
     * so the on-screen camera banner counts down smoothly until passed.
     * In active navigation, matches strictly against the upcoming route corridor (~35m) ahead
     * of [traversedPointIndex]; in free-drive, uses a forward-vector cone <= 40°.
     */
    const val RED_LIGHT_MAX_ACCURACY_M = 28f
    const val RED_LIGHT_MAX_CORRIDOR_M = 20.0
    const val RED_LIGHT_HIGH_SPEED_KMH = 70f
    const val RED_LIGHT_TURN_NEAR_CAMERA_M = 120.0

    /**
     * Slices [routePoints] forward from [startIdx] by accumulated polyline distance (meters)
     * rather than a fixed vertex count so dense curved interchanges (5–10m vertex spacing)
     * still cover the full speed-adaptive camera lead distance (up to 600m+).
     */
    internal fun sliceUpcomingRouteByDistance(
        routePoints: List<GeoPoint>,
        startIdx: Int,
        minForwardMeters: Double
    ): List<GeoPoint>? {
        if (routePoints.size < 2) return null
        val safeStart = startIdx.coerceIn(0, (routePoints.lastIndex - 1).coerceAtLeast(0))
        val targetMeters = minForwardMeters.coerceAtLeast(50.0)
        var accMeters = 0.0
        var endIdx = safeStart + 1
        while (endIdx < routePoints.lastIndex) {
            accMeters += GeoMath.distanceMeters(routePoints[endIdx - 1], routePoints[endIdx])
            if (accMeters >= targetMeters) break
            endIdx++
        }
        return if (endIdx > safeStart) routePoints.subList(safeStart, endIdx + 1) else null
    }

    fun findVisibleApproachingCamera(
        cameras: List<CameraPin>,
        currentPos: GeoPoint,
        currentBearingDeg: Float,
        hasReliableBearing: Boolean,
        speedKmh: Float,
        routePoints: List<GeoPoint>? = null,
        traversedPointIndex: Int = 0,
        alertRadiusMeters: Double = leadDistanceMetersForSpeed(speedKmh),
        activeCameraId: String? = null,
        activeCameraMinDistMeters: Int? = null,
        accuracyMeters: Float = 0f,
        upcomingTurnPoints: List<GeoPoint>? = null
    ): CameraAlertState? {
        if (cameras.isEmpty() || !currentPos.lat.isFinite() || !currentPos.lon.isFinite()) return null
        if (activeCameraId == null && speedKmh.isFinite() && speedKmh < 8f) return null

        val useCorridor = routePoints != null && routePoints.size >= 2
        val startIdx = if (useCorridor) traversedPointIndex.coerceIn(0, (routePoints!!.lastIndex - 1).coerceAtLeast(0)) else 0
        val corridorForwardM = maxOf(alertRadiusMeters * 1.25, alertRadiusMeters + 100.0)
        val upcomingSlice = if (useCorridor) {
            sliceUpcomingRouteByDistance(routePoints!!, startIdx, corridorForwardM)
        } else null

        var bestCamera: CameraPin? = null
        var bestDist = Double.POSITIVE_INFINITY

        for (cam in cameras) {
            if (cam.type == com.sahl.maps.data.CameraType.SURVEILLANCE) continue
            val isRedLight = cam.type == com.sahl.maps.data.CameraType.RED_LIGHT
            // Suppress false RED_LIGHT alerts in tunnels/underpasses (degraded GPS accuracy)
            if (isRedLight && accuracyMeters > RED_LIGHT_MAX_ACCURACY_M) continue

            val dist = GeoMath.distanceMeters(currentPos, cam.point)
            if (dist > alertRadiusMeters || dist >= bestDist) continue

            // Dismiss immediately if vehicle reached < 40m of this camera and distance is now increasing
            if (activeCameraId != null && cam.id == activeCameraId &&
                activeCameraMinDistMeters != null &&
                activeCameraMinDistMeters < PASS_ARM_DISTANCE_M &&
                dist.toInt() > activeCameraMinDistMeters
            ) {
                continue
            }

            // In active navigation, snap against the upcoming route slice FIRST so cameras around
            // sweeping highway bends/interchanges (> 45° from current heading) are still detected!
            var localRouteBearing: Float? = null
            if (upcomingSlice != null) {
                val camSnap = GeoMath.snapToPolyline(cam.point, upcomingSlice)
                val maxCorridor = if (isRedLight) RED_LIGHT_MAX_CORRIDOR_M else 35.0
                if (camSnap.distanceOffRouteMeters > maxCorridor) continue
                if (camSnap.distanceAlongRouteMeters < 1.0) continue

                // Suppress false RED_LIGHT alerts when passing under/over at highway speed with no nearby turn
                if (isRedLight && speedKmh.isFinite() && speedKmh > RED_LIGHT_HIGH_SPEED_KMH &&
                    upcomingTurnPoints != null &&
                    upcomingTurnPoints.none { GeoMath.distanceMeters(it, cam.point) <= RED_LIGHT_TURN_NEAR_CAMERA_M }
                ) {
                    continue
                }
                val segIdx = camSnap.segmentIndex.coerceIn(0, (upcomingSlice.size - 2).coerceAtLeast(0))
                if (upcomingSlice.size >= 2) {
                    localRouteBearing = GeoMath.bearingDegrees(upcomingSlice[segIdx], upcomingSlice[segIdx + 1])
                }
            }

            if (hasReliableBearing && currentBearingDeg.isFinite()) {
                val bearingToCam = GeoMath.bearingDegrees(currentPos, cam.point)
                // On a snapped active-nav route corridor, allow up to 85° so curved highway ramps
                // & sweeping bends detect cameras ahead while still rejecting anything behind.
                val maxCone = if (upcomingSlice != null) NAV_CORRIDOR_CURVED_CONE_DEG else FREE_DRIVE_CONE_DEG
                if (!isAheadDotProduct(currentBearingDeg, bearingToCam, maxCone)) continue

                // In free-drive, enforce tight lateral corridor (<= 35m) to suppress parallel/service-road cameras
                if (upcomingSlice == null) {
                    val lateral = lateralOffsetMeters(dist, currentBearingDeg, bearingToCam)
                    if (lateral > FREE_DRIVE_MAX_LATERAL_M) continue
                }

                val camHeading = cam.bearingDeg
                if (camHeading != null && camHeading.isFinite()) {
                    val refHeading = localRouteBearing ?: currentBearingDeg
                    val maxDirDelta = if (upcomingSlice != null) MAX_OPPOSITE_DIR_ANGLE_DEG else FREE_DRIVE_MAX_DIR_DELTA_DEG
                    val dirDelta = abs(GeoMath.shortestAngleDelta(refHeading, camHeading))
                    if (dirDelta > maxDirDelta) continue
                }
            }

            bestDist = dist
            bestCamera = cam
        }
        return bestCamera?.let { CameraAlertState(it, bestDist.toInt()) }
    }
}
