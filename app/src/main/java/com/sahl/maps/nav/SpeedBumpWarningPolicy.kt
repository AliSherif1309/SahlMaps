package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Gentle, non-intrusive proximity warning policy for speed bumps (`traffic_calming` + saved bumps).
 *
 * - Warns ~120–150m ahead of an approaching bump when speed > 25 km/h.
 * - Per-bump cooldown ([BUMP_COOLDOWN_MS]) ensures each bump fires only once per pass.
 */
class SpeedBumpWarningPolicy(
    private val minDistanceMeters: Double = WARNING_MIN_DISTANCE_M,
    private val maxDistanceMeters: Double = WARNING_MAX_DISTANCE_M,
    private val minSpeedKmh: Double = MIN_SPEED_KMH,
    private val cooldownMs: Long = BUMP_COOLDOWN_MS,
    private val maxAheadBearingDeltaDeg: Double = MAX_AHEAD_BEARING_DELTA_DEG
) {

    data class BumpAlert(
        val bumpPoint: GeoPoint,
        val distanceMeters: Int,
        val shouldAnnounce: Boolean
    )

    private data class AlertRecord(val point: GeoPoint, val alertedAtMs: Long)

    private val alertedBumps = ArrayList<AlertRecord>()

    fun resetTrip() {
        alertedBumps.clear()
    }

    fun recordAnnounced(bumpPoint: GeoPoint, nowMs: Long) {
        if (!bumpPoint.lat.isFinite() || !bumpPoint.lon.isFinite()) return
        alertedBumps.removeAll { nowMs - it.alertedAtMs > cooldownMs }
        val exists = alertedBumps.any { rec ->
            GeoMath.distanceMeters(rec.point, bumpPoint) <= BUMP_KEY_RADIUS_M &&
                nowMs - rec.alertedAtMs < cooldownMs
        }
        if (!exists) {
            alertedBumps.add(AlertRecord(bumpPoint, nowMs))
        }
    }

    fun evaluate(
        userPoint: GeoPoint,
        speedKmh: Double,
        bearingDeg: Float,
        hasValidBearing: Boolean,
        bumps: List<GeoPoint>,
        nowMs: Long,
        enabled: Boolean,
        routePoints: List<GeoPoint>? = null,
        traversedPointIndex: Int = 0,
        recordCooldown: Boolean = true
    ): BumpAlert? {
        if (!enabled || bumps.isEmpty()) return null
        if (!userPoint.lat.isFinite() || !userPoint.lon.isFinite()) return null
        if (!speedKmh.isFinite() || speedKmh <= minSpeedKmh || speedKmh > MAX_SPEED_KMH) return null

        // Prune expired cooldown records
        alertedBumps.removeAll { nowMs - it.alertedAtMs > cooldownMs }

        val upcomingSlice = if (!routePoints.isNullOrEmpty() && routePoints.size >= 2) {
            val safeStart = traversedPointIndex.coerceIn(0, (routePoints.lastIndex - 1).coerceAtLeast(0))
            routePoints.subList(safeStart, routePoints.size)
        } else null

        var nearestBump: GeoPoint? = null
        var nearestDist = Double.MAX_VALUE

        for (bump in bumps) {
            if (!bump.lat.isFinite() || !bump.lon.isFinite()) continue
            val dist = GeoMath.distanceMeters(userPoint, bump)
            if (dist < minDistanceMeters || dist > maxDistanceMeters) continue
            if (upcomingSlice != null) {
                val snap = GeoMath.snapToPolyline(bump, upcomingSlice)
                if (snap.distanceOffRouteMeters > MAX_CORRIDOR_M || snap.distanceAlongRouteMeters < 1.0) continue
            } else if (hasValidBearing) {
                val bearingToBump = GeoMath.bearingDegrees(userPoint, bump)
                val delta = abs(GeoMath.shortestAngleDelta(bearingDeg, bearingToBump).toDouble())
                val lateralM = abs(dist * kotlin.math.sin(Math.toRadians(delta)))
                if (delta > FREE_DRIVE_MAX_BEARING_DELTA_DEG || lateralM > MAX_CORRIDOR_M) continue
            }
            if (dist < nearestDist) {
                nearestDist = dist
                nearestBump = bump
            }
        }

        val target = nearestBump ?: return null
        val alreadyAlerted = alertedBumps.any { rec ->
            GeoMath.distanceMeters(rec.point, target) <= BUMP_KEY_RADIUS_M &&
                nowMs - rec.alertedAtMs < cooldownMs
        }

        val shouldAnnounce = !alreadyAlerted
        if (shouldAnnounce && recordCooldown) {
            alertedBumps.add(AlertRecord(target, nowMs))
        }

        return BumpAlert(
            bumpPoint = target,
            distanceMeters = nearestDist.roundToInt(),
            shouldAnnounce = shouldAnnounce
        )
    }

    companion object {
        const val WARNING_MIN_DISTANCE_M = 15.0
        const val WARNING_MAX_DISTANCE_M = 150.0
        const val MIN_SPEED_KMH = 25.0
        const val MAX_SPEED_KMH = 85.0
        const val BUMP_COOLDOWN_MS = 90_000L
        const val BUMP_KEY_RADIUS_M = 25.0
        const val MAX_AHEAD_BEARING_DELTA_DEG = 75.0
        const val FREE_DRIVE_MAX_BEARING_DELTA_DEG = 35.0
        const val MAX_CORRIDOR_M = 20.0
    }
}
