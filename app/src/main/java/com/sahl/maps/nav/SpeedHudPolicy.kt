package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.ui.CameraIconRenderer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SpeedAlertLevel {
    NORMAL,
    WARNING_AMBER,
    OVER_RED
}

enum class RoadClass {
    MOTORWAY,
    TRUNK,
    PRIMARY,
    SECONDARY,
    LOCAL,
    SERVICE_OR_RAMP,
    UNKNOWN;

    val isExpressway: Boolean
        get() = this == MOTORWAY || this == TRUNK

    val isServiceOrLocal: Boolean
        get() = this == SERVICE_OR_RAMP || this == LOCAL

    companion object {
        fun fromTomTomRoadUse(roadUses: Collection<String>): RoadClass {
            if (roadUses.isEmpty()) return UNKNOWN
            val norm = roadUses.map { it.trim().lowercase(Locale.ROOT) }
            return when {
                norm.any { it.contains("limitedaccess") || it.contains("motorway") || it.contains("freeway") } -> MOTORWAY
                norm.any { it.contains("arterial") || it.contains("trunk") || it.contains("expressway") } -> TRUNK
                norm.any {
                    it.contains("ramp") || it.contains("access") || it.contains("terminal") ||
                        it.contains("service") || it.contains("parking")
                } -> SERVICE_OR_RAMP
                norm.any { it.contains("local") || it.contains("rotary") } -> LOCAL
                else -> UNKNOWN
            }
        }

        fun fromOsmHighwayTag(highway: String?): RoadClass {
            val tag = highway?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (tag) {
                "motorway" -> MOTORWAY
                "trunk" -> TRUNK
                "primary" -> PRIMARY
                "secondary", "tertiary" -> SECONDARY
                "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link", "service" -> SERVICE_OR_RAMP
                "residential", "unclassified", "living_street" -> LOCAL
                else -> UNKNOWN
            }
        }
    }
}

data class RoadSpeedCandidate(
    val speedLimitKmh: Int,
    val roadClass: RoadClass,
    val distanceMeters: Double,
    val wayBearingDeg: Float? = null,
    val isBidirectional: Boolean = false,
    val isAuthoritativeTomTom: Boolean = false
)

/**
 * Pure speed smoothing, highway-aware speed-limit resolution, and speed-limit alert threshold logic
 * shared by Phone and Android Auto HUDs.
 */
object SpeedHudPolicy {

    const val OVER_LIMIT_TOLERANCE_KMH = 5
    const val SEVERE_OVER_LIMIT_KMH = 15
    const val DEFAULT_SMOOTHING_ALPHA = 0.45f
    const val STATIONARY_SNAP_KMH = 2.0f
    const val EXPRESSWAY_GUARD_SPEED_KMH = 75
    const val SIDE_STREET_GUARD_LIMIT_KMH = 60
    const val MOTORWAY_SPEED_KMH = 85
    const val MOTORWAY_LIMIT_FLOOR_KMH = 100
    const val MAX_ROAD_HEADING_DELTA_DEG = 55f
    const val MAX_CAMERA_HEADING_DELTA_DEG = 45f
    const val CAMERA_LIMIT_APPROACH_MAX_M = 650
    const val CAMERA_LIMIT_CARRYOVER_MS = 60_000L
    const val EXPRESSWAY_MATCH_MAX_DIST_M = 45.0

    /**
     * Selects the best road-matched speed limit candidate enforcing:
     * 1. Heading alignment (rejects cross-streets and opposite carriageways > 55° off heading).
     * 2. Highway-class preference (when travelling at motorway speed >= 85 km/h, prefers
     *    matching `MOTORWAY`/`TRUNK` ways over parallel `SERVICE_OR_RAMP`/`LOCAL` ways).
     * 3. Authoritative TomTom preference over stale OSM `maxspeed` when both match the road.
     */
    fun selectBestRoadSpeedLimit(
        candidates: List<RoadSpeedCandidate>,
        vehicleSpeedKmh: Int,
        vehicleBearingDeg: Float,
        hasValidBearing: Boolean
    ): RoadSpeedCandidate? {
        val valid = candidates.filter { it.speedLimitKmh in 20..160 && it.distanceMeters.isFinite() }
        if (valid.isEmpty()) return null

        val headingFiltered = if (hasValidBearing && vehicleBearingDeg.isFinite()) {
            valid.filter { cand ->
                val wb = cand.wayBearingDeg
                if (wb == null || !wb.isFinite()) {
                    true
                } else {
                    val rawDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, wb))
                    val effectiveDelta = if (cand.isBidirectional) min(rawDelta, 180f - rawDelta) else rawDelta
                    effectiveDelta <= MAX_ROAD_HEADING_DELTA_DEG
                }
            }
        } else {
            valid
        }
        if (headingFiltered.isEmpty()) return null

        val atExpresswaySpeed = vehicleSpeedKmh > EXPRESSWAY_GUARD_SPEED_KMH
        val pool = if (atExpresswaySpeed) {
            val expressways = headingFiltered.filter {
                it.roadClass.isExpressway && it.distanceMeters <= EXPRESSWAY_MATCH_MAX_DIST_M
            }
            if (expressways.isNotEmpty()) {
                expressways
            } else {
                // Reject adjacent <= 60 km/h side streets if a non-service road candidate exists
                val nonSideStreet = headingFiltered.filter {
                    !(it.speedLimitKmh <= SIDE_STREET_GUARD_LIMIT_KMH && it.roadClass.isServiceOrLocal)
                }
                if (nonSideStreet.isNotEmpty()) nonSideStreet else headingFiltered
            }
        } else {
            headingFiltered
        }

        return pool.minByOrNull { cand ->
            var score = cand.distanceMeters.coerceAtLeast(0.0)
            if (hasValidBearing && vehicleBearingDeg.isFinite() && cand.wayBearingDeg != null && cand.wayBearingDeg.isFinite()) {
                val rawDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, cand.wayBearingDeg))
                val effectiveDelta = if (cand.isBidirectional) min(rawDelta, 180f - rawDelta) else rawDelta
                score += (effectiveDelta / 10.0) * 6.0
            }
            if (atExpresswaySpeed) {
                score += when (cand.roadClass) {
                    RoadClass.MOTORWAY -> -40.0
                    RoadClass.TRUNK -> -25.0
                    RoadClass.PRIMARY -> -5.0
                    RoadClass.SERVICE_OR_RAMP -> 65.0
                    RoadClass.LOCAL -> 55.0
                    else -> 0.0
                }
                if (cand.speedLimitKmh <= SIDE_STREET_GUARD_LIMIT_KMH && !cand.roadClass.isExpressway) {
                    score += 35.0
                }
            }
            if (cand.isAuthoritativeTomTom) {
                score -= 15.0
            }
            score
        }
    }

    /**
     * Extracts a valid speed limit (km/h) from an approaching speed / average-speed camera ONLY
     * when its heading aligns with the driver's direction (<= 45°) and it lies within approach range.
     */
    fun extractAlignedCameraSpeedLimit(
        camera: CameraPin?,
        distanceMeters: Int?,
        vehicleBearingDeg: Float,
        hasValidBearing: Boolean
    ): Int? {
        if (camera == null) return null
        if (camera.type != CameraType.SPEED && camera.type != CameraType.AVERAGE_SPEED) return null
        if (distanceMeters != null && (distanceMeters < 0 || distanceMeters > CAMERA_LIMIT_APPROACH_MAX_M)) {
            return null
        }
        val limit = CameraIconRenderer.extractSpeedLimitKmh(camera.label) ?: return null
        val camBearing = camera.bearingDeg
        if (hasValidBearing && vehicleBearingDeg.isFinite() && camBearing != null && camBearing.isFinite()) {
            val delta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, camBearing))
            if (delta > MAX_CAMERA_HEADING_DELTA_DEG) return null
        }
        return limit
    }

    /**
     * Reconciles live speed limit sources during navigation and free-drive:
     * - Protects expressway limits from being overridden by stale OSM `maxspeed` or adjacent
     *   lower-speed service roads / ramps when travelling at motorway speed.
     * - Lets an approaching (or recently confirmed) same-heading motorway speed camera (e.g. 120 km/h
     *   on Doha G-Ring Road) upgrade a stale lower limit (e.g. 100 km/h).
     * - Prioritizes authoritative TomTom routing speed-limit sections over stale OSM data.
     */
    fun resolveEffectiveSpeedLimit(
        tomtomRouteLimitKmh: Int?,
        approachingCameraLimitKmh: Int?,
        recentCameraConfirmedLimitKmh: Int? = null,
        reverseGeocodeLimitKmh: Int? = null,
        reverseGeocodeRoadClass: RoadClass = RoadClass.UNKNOWN,
        osmMaxSpeedKmh: Int? = null,
        osmRoadClass: RoadClass = RoadClass.UNKNOWN,
        currentSpeedKmh: Int = 0,
        previousLimitKmh: Int? = null
    ): Int? {
        val routeLimit = tomtomRouteLimitKmh?.takeIf { it in 20..160 }
        val camLimit = approachingCameraLimitKmh?.takeIf { it in 20..160 }
        val carriedCamLimit = recentCameraConfirmedLimitKmh?.takeIf { it in 20..160 }
        val revLimit = reverseGeocodeLimitKmh?.takeIf { it in 20..160 }
        val osmLimit = osmMaxSpeedKmh?.takeIf { it in 20..160 }
        val prevLimit = previousLimitKmh?.takeIf { it in 20..160 }

        val aboveExpresswayGuardSpeed = currentSpeedKmh > EXPRESSWAY_GUARD_SPEED_KMH
        val onExpressway = currentSpeedKmh >= MOTORWAY_SPEED_KMH ||
            (aboveExpresswayGuardSpeed && (
                (prevLimit != null && prevLimit >= 80) ||
                    (routeLimit != null && routeLimit >= 80) ||
                    reverseGeocodeRoadClass.isExpressway ||
                    osmRoadClass.isExpressway
                )) ||
            (routeLimit != null && routeLimit >= 80) ||
            (camLimit != null && camLimit >= MOTORWAY_LIMIT_FLOOR_KMH)

        if (onExpressway) {
            // Same-heading motorway camera (e.g. 120 km/h on G-Ring) upgrades stale 100 km/h limits
            val activeMotorwayCam = camLimit?.takeIf { it >= MOTORWAY_LIMIT_FLOOR_KMH }
                ?: carriedCamLimit?.takeIf { it >= MOTORWAY_LIMIT_FLOOR_KMH && currentSpeedKmh >= EXPRESSWAY_GUARD_SPEED_KMH }
            if (activeMotorwayCam != null) {
                return if (routeLimit != null && routeLimit >= activeMotorwayCam) routeLimit else activeMotorwayCam
            }
            if (routeLimit != null) {
                // Guard against momentary side-street drop on an expressway at > 75 km/h
                if (aboveExpresswayGuardSpeed &&
                    routeLimit <= SIDE_STREET_GUARD_LIMIT_KMH &&
                    prevLimit != null && prevLimit >= 80
                ) {
                    return prevLimit
                }
                return routeLimit
            }

            if (revLimit != null) {
                val isSuspectSideStreetDrop = aboveExpresswayGuardSpeed &&
                    revLimit <= SIDE_STREET_GUARD_LIMIT_KMH &&
                    !reverseGeocodeRoadClass.isExpressway &&
                    (reverseGeocodeRoadClass.isServiceOrLocal ||
                        reverseGeocodeRoadClass == RoadClass.SECONDARY ||
                        reverseGeocodeRoadClass == RoadClass.UNKNOWN ||
                        (prevLimit != null && prevLimit >= 80))
                val isSuspectServiceOverride = reverseGeocodeRoadClass.isServiceOrLocal &&
                    ((prevLimit != null && prevLimit >= MOTORWAY_LIMIT_FLOOR_KMH && revLimit < prevLimit) ||
                        (aboveExpresswayGuardSpeed && revLimit <= SIDE_STREET_GUARD_LIMIT_KMH))
                if (!isSuspectSideStreetDrop && !isSuspectServiceOverride) {
                    return revLimit
                }
                if (prevLimit != null && prevLimit >= 80) return prevLimit
            }

            if (osmLimit != null && !osmRoadClass.isServiceOrLocal) {
                val isSuspectOsmSideStreet = aboveExpresswayGuardSpeed &&
                    osmLimit <= SIDE_STREET_GUARD_LIMIT_KMH &&
                    !osmRoadClass.isExpressway &&
                    (prevLimit != null && prevLimit >= 80)
                if (isSuspectOsmSideStreet) {
                    return prevLimit
                }
                if (prevLimit != null && prevLimit >= MOTORWAY_LIMIT_FLOOR_KMH && osmLimit < prevLimit &&
                    currentSpeedKmh >= MOTORWAY_SPEED_KMH
                ) {
                    return prevLimit
                }
                return osmLimit
            }

            return prevLimit ?: revLimit?.takeUnless {
                aboveExpresswayGuardSpeed && it <= SIDE_STREET_GUARD_LIMIT_KMH && !reverseGeocodeRoadClass.isExpressway
            }
        }

        // Non-expressway driving: TomTom routing > approaching same-heading camera > TomTom reverse geocode > OSM > previous
        return routeLimit ?: camLimit ?: revLimit ?: osmLimit ?: prevLimit
    }

    /**
     * Converts raw GPS speed (m/s) to km/h and applies an exponential moving average (EMA).
     * Snaps tiny GPS drift (< 2 km/h) cleanly to 0 km/h.
     */
    fun smoothSpeedKmh(
        previousKmh: Float?,
        rawSpeedMps: Float,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA
    ): Float {
        val rawKmh = if (rawSpeedMps.isFinite() && rawSpeedMps > 0f) rawSpeedMps * 3.6f else 0f
        if (rawKmh < STATIONARY_SNAP_KMH && (previousKmh == null || previousKmh < 5f)) {
            return 0f
        }
        if (previousKmh == null || !previousKmh.isFinite()) {
            return max(0f, rawKmh)
        }
        val clampedAlpha = alpha.coerceIn(0.05f, 1.0f)
        val blended = previousKmh + clampedAlpha * (rawKmh - previousKmh)
        return if (blended < STATIONARY_SNAP_KMH && rawKmh < STATIONARY_SNAP_KMH) 0f else max(0f, blended)
    }

    fun smoothedDisplayKmh(
        previousKmh: Float?,
        rawSpeedMps: Float,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA
    ): Int = smoothSpeedKmh(previousKmh, rawSpeedMps, alpha).roundToInt().coerceAtLeast(0)

    /**
     * Returns true strictly when [currentSpeedKmh] exceeds [speedLimitKmh] + [toleranceKmh] (default +5 km/h).
     */
    fun isOverSpeedLimit(
        currentSpeedKmh: Int,
        speedLimitKmh: Int?,
        toleranceKmh: Int = OVER_LIMIT_TOLERANCE_KMH
    ): Boolean {
        val limit = speedLimitKmh ?: return false
        if (limit <= 0) return false
        return currentSpeedKmh > limit + toleranceKmh
    }

    /**
     * Classifies speeding severity:
     * - NORMAL: at or below limit + 5 km/h (or no limit known)
     * - WARNING_AMBER: limit + 6 .. limit + 15 km/h
     * - OVER_RED: > limit + 15 km/h
     */
    fun alertLevel(
        currentSpeedKmh: Int,
        speedLimitKmh: Int?,
        toleranceKmh: Int = OVER_LIMIT_TOLERANCE_KMH,
        severeOffsetKmh: Int = SEVERE_OVER_LIMIT_KMH
    ): SpeedAlertLevel {
        val limit = speedLimitKmh ?: return SpeedAlertLevel.NORMAL
        if (limit <= 0) return SpeedAlertLevel.NORMAL
        return when {
            currentSpeedKmh > limit + severeOffsetKmh -> SpeedAlertLevel.OVER_RED
            currentSpeedKmh > limit + toleranceKmh -> SpeedAlertLevel.WARNING_AMBER
            else -> SpeedAlertLevel.NORMAL
        }
    }
}
