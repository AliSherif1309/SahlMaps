package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.GeoPoint
import kotlin.math.abs

data class CameraAlertState(
    val camera: CameraPin,
    val distanceMeters: Int
)

/**
 * Directional 400m camera alert engine:
 * - Triggers only when approaching a camera within [ALERT_RADIUS_METERS] (~400m) ahead
 * - Filters out behind-vehicle and opposite-direction cameras when heading is known
 * - Enforces per-camera cooldown so alerts never spam repeatedly
 */
object CameraAlertEngine {

    const val ALERT_RADIUS_METERS = 400.0
    const val MAX_AHEAD_ANGLE_DEG = 55f
    const val MAX_OPPOSITE_DIR_ANGLE_DEG = 70f
    const val DEFAULT_COOLDOWN_MS = 90_000L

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
            val lastAlert = cooldownMap[cam.id]
            if (lastAlert != null && (nowMs - lastAlert) < cooldownMs) continue

            val dist = GeoMath.distanceMeters(currentPos, cam.point)
            if (dist > alertRadiusMeters || dist >= bestDist) continue

            if (hasReliableBearing && currentBearingDeg.isFinite()) {
                val bearingToCam = GeoMath.bearingDegrees(currentPos, cam.point)
                val aheadDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, bearingToCam))
                // Ignore cameras behind or far off to the side
                if (aheadDelta > MAX_AHEAD_ANGLE_DEG) continue

                val camHeading = cam.bearingDeg
                if (camHeading != null && camHeading.isFinite()) {
                    val dirDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, camHeading))
                    // Ignore cameras explicitly aimed at the opposite lane/direction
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
     * so the on-screen camera banner counts down smoothly (400m -> 200m -> 50m) until passed.
     * In active navigation, matches strictly against the upcoming route corridor (~35m) to avoid
     * false alarms from parallel or cross streets; in free-drive, uses a tighter ±35° cone.
     */
    fun findVisibleApproachingCamera(
        cameras: List<CameraPin>,
        currentPos: GeoPoint,
        currentBearingDeg: Float,
        hasReliableBearing: Boolean,
        speedKmh: Float,
        routePoints: List<GeoPoint>? = null,
        traversedPointIndex: Int = 0,
        alertRadiusMeters: Double = ALERT_RADIUS_METERS
    ): CameraAlertState? {
        if (cameras.isEmpty() || !currentPos.lat.isFinite() || !currentPos.lon.isFinite()) return null
        if (speedKmh.isFinite() && speedKmh < 8f) return null

        val useCorridor = routePoints != null && routePoints.size >= 2
        val endIdx = if (useCorridor) (traversedPointIndex + 40).coerceAtMost(routePoints!!.lastIndex) else 0
        val startIdx = if (useCorridor) traversedPointIndex.coerceIn(0, (routePoints!!.lastIndex - 1).coerceAtLeast(0)) else 0
        val upcomingSlice = if (useCorridor && endIdx > startIdx) routePoints!!.subList(startIdx, endIdx + 1) else null

        var bestCamera: CameraPin? = null
        var bestDist = Double.POSITIVE_INFINITY

        for (cam in cameras) {
            val dist = GeoMath.distanceMeters(currentPos, cam.point)
            if (dist > alertRadiusMeters || dist >= bestDist) continue

            if (hasReliableBearing && currentBearingDeg.isFinite()) {
                val bearingToCam = GeoMath.bearingDegrees(currentPos, cam.point)
                val aheadDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, bearingToCam))
                val maxCone = if (upcomingSlice != null) 45f else 35f
                if (aheadDelta > maxCone) continue

                val camHeading = cam.bearingDeg
                if (camHeading != null && camHeading.isFinite()) {
                    val dirDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, camHeading))
                    if (dirDelta > MAX_OPPOSITE_DIR_ANGLE_DEG) continue
                }
            }

            if (upcomingSlice != null) {
                val distToRoute = GeoMath.distanceToPolylineMeters(cam.point, upcomingSlice)
                if (distToRoute > 35.0) continue
            }

            bestDist = dist
            bestCamera = cam
        }
        return bestCamera?.let { CameraAlertState(it, bestDist.toInt()) }
    }
}
