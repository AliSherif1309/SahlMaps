package com.sahl.maps.nav

import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.DestinationSide
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TrafficSection
import java.net.URLDecoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure route geometry, step progression, arrival detection, off-route hysteresis,
 * tunnel dead-reckoning, traffic refresh, and alternative merging policies extracted
 * from [NavigationEngine].
 */
internal object NavRoutePolicy {

    private const val TUNNEL_DR_STEADY_DURATION_MS = 30_000L
    private const val TUNNEL_DR_DECAY_RATE_PER_SEC = 0.035

    private val EN_SIDE_RIGHT_TEXT_REGEX = Regex("""(?i)\bon\s+(?:the|your)\s+right\b""")
    private val EN_SIDE_LEFT_TEXT_REGEX = Regex("""(?i)\bon\s+(?:the|your)\s+left\b""")
    private val AR_SIDE_RIGHT_TEXT_REGEX = Regex("""على\s+(?:اليمين|يمينك)""")
    private val AR_SIDE_LEFT_TEXT_REGEX = Regex("""على\s+(?:اليسار|يسارك)""")

    fun parseGeoSsp(rawSsp: String): NavigationEngine.ParsedGeoTarget? {
        val ssp = SearchCoordinateHelper.normalizeDigitsAndSeparators(rawSsp.trim())
        if (ssp.isEmpty()) return null
        val coordsPart = ssp.substringBefore("?")
        val queryPart = if (ssp.contains("?")) ssp.substringAfter("?") else ""
        val params = queryPart.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else {
                val k = pair.substring(0, idx).trim().lowercase(Locale.ROOT)
                val v = runCatching {
                    URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                }.getOrDefault(pair.substring(idx + 1))
                k to v
            }
        }.toMap()
        val qVal = params["q"]?.let { SearchCoordinateHelper.normalizeDigitsAndSeparators(it).trim() }.orEmpty()

        val latLon = coordsPart.split(",").mapNotNull { s -> s.trim().toDoubleOrNull() }
        if (latLon.size >= 2) {
            val lat = latLon[0]
            val lon = latLon[1]
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
                (lat != 0.0 || lon != 0.0)
            ) {
                val label = extractGeoQueryLabel(qVal)
                return NavigationEngine.ParsedGeoTarget.Coordinates(GeoPoint(lat, lon), label)
            }
        }
        if (qVal.isNotBlank()) {
            val qCoords = qVal.substringBefore("(").split(",").mapNotNull { s -> s.trim().toDoubleOrNull() }
            if (qCoords.size >= 2 && qCoords[0] in -90.0..90.0 && qCoords[1] in -180.0..180.0 &&
                (qCoords[0] != 0.0 || qCoords[1] != 0.0)
            ) {
                val label = qVal.substringAfter("(", "").substringBefore(")").trim().ifBlank { null }
                return NavigationEngine.ParsedGeoTarget.Coordinates(GeoPoint(qCoords[0], qCoords[1]), label)
            }
            return NavigationEngine.ParsedGeoTarget.Query(qVal)
        }
        return null
    }

    private fun extractGeoQueryLabel(qVal: String): String? {
        if (qVal.isBlank()) return null
        val parenStart = qVal.indexOf('(')
        val parenEnd = qVal.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            return qVal.substring(parenStart + 1, parenEnd).trim().ifBlank { null }
        }
        if (SearchCoordinateHelper.parseCoordinates(qVal) != null) return null
        return qVal.trim().ifBlank { null }
    }

    fun routeDivergesFrom(
        candidate: List<GeoPoint>,
        current: List<GeoPoint>,
        traversedIndex: Int,
        minSeparationMeters: Double = 120.0
    ): Boolean {
        if (candidate.size < 2 || current.size < 2) return false
        val rem = current.subList(traversedIndex.coerceIn(0, current.lastIndex - 1), current.size)
        val samples = 12
        for (i in 1 until samples) {
            val idx = ((candidate.size - 1) * i / samples).coerceIn(0, candidate.lastIndex)
            val dist = GeoMath.distanceToPolylineMeters(candidate[idx], rem)
            if (dist >= minSeparationMeters) return true
        }
        return false
    }

    fun incomingBearingBeforeStep(
        geom: PrecomputedRouteGeometry,
        step: NavStep,
        hintSegIdx: Int
    ): Float? {
        if (geom.points.size < 2) return null
        val snap = GeoMath.snapToPolyline(step.point, geom.points, hintSegmentIndex = hintSegIdx)
        val preIdx = (snap.segmentIndex - 1).coerceAtLeast(0)
        return geom.segmentBearings.getOrNull(preIdx)?.takeIf { it.isFinite() }
            ?: geom.segmentBearings.getOrNull(snap.segmentIndex)?.takeIf { it.isFinite() }
    }

    fun outgoingBearingAfterStep(
        geom: PrecomputedRouteGeometry,
        step: NavStep,
        hintSegIdx: Int
    ): Float? {
        if (geom.points.size < 2) return null
        val snap = GeoMath.snapToPolyline(step.point, geom.points, hintSegmentIndex = hintSegIdx)
        val segCount = geom.points.size - 1
        val vIdx = snap.segmentIndex.coerceIn(0, segCount - 1)
        val nearEnd = (geom.cumulativeDistances[vIdx + 1] - snap.distanceAlongRouteMeters) <= 3.0
        val outIdx = if (nearEnd && vIdx < segCount - 1) vIdx + 1 else (vIdx + 1).coerceAtMost(segCount - 1)
        return geom.segmentBearings.getOrNull(outIdx)?.takeIf { it.isFinite() }
    }

    fun shouldAdvanceStep(
        step: NavStep,
        stepIndex: Int,
        scaledAlongMeters: Double,
        snappedPos: GeoPoint,
        vehicleBearingDeg: Float,
        hasValidBearing: Boolean,
        incomingBearingDeg: Float?,
        outgoingBearingDeg: Float?,
        allowProximityAdvance: Boolean = true,
        nextStep: NavStep? = null
    ): Boolean {
        val passedDepart = stepIndex == 0 &&
            (step.maneuver == ManeuverKind.DEPART ||
                (step.routeOffsetMeters == 0 && step.maneuver == ManeuverKind.STRAIGHT)) &&
            scaledAlongMeters > 20.0
        if (passedDepart) return true

        // For roundabouts, retain the ROUNDABOUT step through the arc until exiting past exitOffset + 10m
        // (bounded by nextStep.routeOffsetMeters) or outgoing heading aligns past the arc.
        if (step.maneuver == ManeuverKind.ROUNDABOUT && step.routeOffsetMeters > 0) {
            val estExitOffset = if (nextStep != null && nextStep.routeOffsetMeters > step.routeOffsetMeters) {
                minOf(nextStep.routeOffsetMeters.toDouble(), step.routeOffsetMeters + 85.0)
            } else {
                step.routeOffsetMeters + 50.0
            }
            if (scaledAlongMeters >= estExitOffset + 10.0) return true
            if (scaledAlongMeters < step.routeOffsetMeters + 10.0) return false
            if (hasValidBearing && vehicleBearingDeg.isFinite() &&
                outgoingBearingDeg != null && outgoingBearingDeg.isFinite() &&
                abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, outgoingBearingDeg)) <=
                NavigationEngine.POST_TURN_LOCK_BEARING_TOL_DEG &&
                scaledAlongMeters >= estExitOffset - 15.0
            ) {
                return true
            }
            return false
        }

        val passedByOffset = step.routeOffsetMeters > 0 &&
            scaledAlongMeters >= (step.routeOffsetMeters + NavigationEngine.STEP_ADVANCE_AFTER_M)
        if (passedByOffset) return true

        if (!allowProximityAdvance) return false
        if (step.maneuver == ManeuverKind.ARRIVE) return false

        val reachedManeuverOffset = step.routeOffsetMeters <= 0 || scaledAlongMeters >= (step.routeOffsetMeters - 3.0)
        if (!reachedManeuverOffset) return false

        val distToStepPt = GeoMath.distanceMeters(snappedPos, step.point)
        if (distToStepPt > NavigationEngine.STEP_PROXIMITY_ADVANCE_M) return false

        val isNonTurning = step.maneuver == ManeuverKind.STRAIGHT || step.maneuver == ManeuverKind.DEPART
        if (isNonTurning) return true

        if (hasValidBearing && vehicleBearingDeg.isFinite() && outgoingBearingDeg != null && outgoingBearingDeg.isFinite()) {
            val outDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, outgoingBearingDeg))
            if (outDelta <= NavigationEngine.POST_TURN_LOCK_BEARING_TOL_DEG) {
                if (incomingBearingDeg != null && incomingBearingDeg.isFinite()) {
                    val turnAngle = abs(GeoMath.shortestAngleDelta(incomingBearingDeg, outgoingBearingDeg))
                    if (turnAngle >= 25f) {
                        val inDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, incomingBearingDeg))
                        return outDelta < inDelta
                    }
                }
                return true
            }
        }
        return false
    }

    fun isBlockingArrivalManeuver(maneuver: ManeuverKind): Boolean = when (maneuver) {
        ManeuverKind.UTURN,
        ManeuverKind.ROUNDABOUT,
        ManeuverKind.TURN_LEFT,
        ManeuverKind.TURN_RIGHT,
        ManeuverKind.SHARP_LEFT,
        ManeuverKind.SHARP_RIGHT,
        ManeuverKind.EXIT_LEFT,
        ManeuverKind.EXIT_RIGHT -> true
        ManeuverKind.STRAIGHT,
        ManeuverKind.SLIGHT_LEFT,
        ManeuverKind.SLIGHT_RIGHT,
        ManeuverKind.DEPART,
        ManeuverKind.ARRIVE,
        ManeuverKind.WAYPOINT -> false
    }

    fun finalLegBearingDeg(routePoints: List<GeoPoint>): Float? {
        if (routePoints.size < 2) return null
        val end = routePoints.last()
        for (i in routePoints.lastIndex - 1 downTo 0) {
            val p = routePoints[i]
            if (GeoMath.distanceMeters(p, end) >= 12.0) {
                return GeoMath.bearingDegrees(p, end).toFloat()
            }
        }
        val prev = routePoints[routePoints.lastIndex - 1]
        return if (GeoMath.distanceMeters(prev, end) >= 1.0) {
            GeoMath.bearingDegrees(prev, end).toFloat()
        } else null
    }

    fun shouldTriggerArrival(
        remainingRouteMeters: Double,
        steps: List<NavStep>,
        currentStepIndex: Int,
        vehicleHeadingDeg: Float,
        hasValidBearing: Boolean,
        speedMps: Float,
        finalLegBearingDeg: Float?
    ): Boolean {
        if (!remainingRouteMeters.isFinite() || remainingRouteMeters > NavigationEngine.ARRIVAL_REMAINING_ROUTE_MAX_M) {
            return false
        }
        if (steps.isNotEmpty()) {
            val startIdx = currentStepIndex.coerceIn(0, steps.lastIndex)
            for (i in startIdx..steps.lastIndex) {
                if (isBlockingArrivalManeuver(steps[i].maneuver)) {
                    return false
                }
            }
        }
        if (speedMps.isFinite() &&
            speedMps >= NavigationEngine.ARRIVAL_OPPOSITE_HEADING_MIN_SPEED_MPS &&
            hasValidBearing &&
            vehicleHeadingDeg.isFinite() &&
            finalLegBearingDeg != null &&
            finalLegBearingDeg.isFinite()
        ) {
            val delta = abs(GeoMath.shortestAngleDelta(vehicleHeadingDeg, finalLegBearingDeg))
            if (delta > NavigationEngine.ARRIVAL_OPPOSITE_HEADING_MAX_DEG) {
                return false
            }
        }
        return true
    }

    fun evaluateArrivedDriveAway(
        currentPoint: GeoPoint,
        arrivedDestination: GeoPoint?,
        speedKmh: Int,
        nowMs: Long,
        driveAwaySinceMs: Long
    ): Pair<Boolean, Long> {
        if (arrivedDestination == null) return false to 0L
        val distM = GeoMath.distanceMeters(currentPoint, arrivedDestination)
        if (distM > NavigationEngine.ARRIVED_DRIVE_AWAY_DIST_M &&
            speedKmh >= NavigationEngine.ARRIVED_DRIVE_AWAY_MIN_SPEED_KMH
        ) {
            val since = if (driveAwaySinceMs > 0L) driveAwaySinceMs else nowMs
            val elapsed = (nowMs - since).coerceAtLeast(0L)
            return (elapsed >= NavigationEngine.ARRIVED_DRIVE_AWAY_HOLD_MS) to since
        }
        return false to 0L
    }

    fun isInsideRoundaboutZone(
        point: GeoPoint,
        activeStep: NavStep?,
        prevStep: NavStep?,
        distanceToNextStepMeters: Int,
        steps: List<NavStep>
    ): Boolean {
        if (activeStep?.maneuver == ManeuverKind.ROUNDABOUT) {
            val activeIdx = steps.indexOf(activeStep)
            val nextStep = if (activeIdx >= 0) steps.getOrNull(activeIdx + 1) else null
            val entryOffset = activeStep.routeOffsetMeters
            val exitSpan = if (nextStep != null && entryOffset > 0 && nextStep.routeOffsetMeters > entryOffset) {
                (nextStep.routeOffsetMeters - entryOffset).coerceAtMost(95)
            } else 55
            if (distanceToNextStepMeters in -exitSpan - 25..NavigationEngine.ROUNDABOUT_GUARD_RADIUS_M.toInt()) return true
            if (GeoMath.distanceMeters(point, activeStep.point) <= NavigationEngine.ROUNDABOUT_GUARD_RADIUS_M + 25.0) return true
        }
        if (prevStep?.maneuver == ManeuverKind.ROUNDABOUT &&
            GeoMath.distanceMeters(point, prevStep.point) <= NavigationEngine.ROUNDABOUT_GUARD_RADIUS_M
        ) {
            return true
        }
        for (s in steps) {
            if (s.maneuver == ManeuverKind.ROUNDABOUT &&
                GeoMath.distanceMeters(point, s.point) <= 50.0
            ) {
                return true
            }
        }
        return false
    }

    fun shouldTriggerImmediateOffRoute(
        distOffRouteMeters: Double,
        hasValidBearing: Boolean,
        bearingDeg: Float,
        segBearingDeg: Float?
    ): Boolean {
        if (!hasValidBearing || segBearingDeg == null || !bearingDeg.isFinite() || !segBearingDeg.isFinite()) {
            return false
        }
        if (distOffRouteMeters <= NavigationEngine.IMMEDIATE_OFF_ROUTE_DIST_M) return false
        return abs(GeoMath.shortestAngleDelta(bearingDeg, segBearingDeg)) >
            NavigationEngine.IMMEDIATE_OFF_ROUTE_HEADING_DEG
    }

    fun computeSimulatedSpeedKmh(
        baseCruiseKmh: Int,
        distanceToNextTurnMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): Float {
        val cruise = baseCruiseKmh.coerceAtLeast(NavigationEngine.SIM_TURN_CORNER_SPEED_KMH.toInt()).toFloat()
        val isTurn = upcomingManeuver != null &&
            upcomingManeuver != ManeuverKind.STRAIGHT &&
            upcomingManeuver != ManeuverKind.DEPART &&
            upcomingManeuver != ManeuverKind.ARRIVE
        if (!isTurn || distanceToNextTurnMeters !in 0..NavigationEngine.SIM_TURN_DECEL_START_M) return cruise
        if (distanceToNextTurnMeters <= NavigationEngine.SIM_TURN_CORNER_HOLD_M) {
            return NavigationEngine.SIM_TURN_CORNER_SPEED_KMH
        }
        val frac = ((distanceToNextTurnMeters - NavigationEngine.SIM_TURN_CORNER_HOLD_M).toFloat() /
            (NavigationEngine.SIM_TURN_DECEL_START_M - NavigationEngine.SIM_TURN_CORNER_HOLD_M).toFloat())
            .coerceIn(0f, 1f)
        val smooth = frac * frac * (3f - 2f * frac)
        return NavigationEngine.SIM_TURN_CORNER_SPEED_KMH +
            (cruise - NavigationEngine.SIM_TURN_CORNER_SPEED_KMH) * smooth
    }

    fun shouldTriggerOffRouteReroute(
        distOffRouteMeters: Double,
        offRouteLimitMeters: Double = NavigationEngine.OFF_ROUTE_THRESHOLD_M,
        hasValidBearing: Boolean,
        bearingDeg: Float,
        segBearingDeg: Float?,
        consecutiveOffRouteFixes: Int,
        offRouteSustainedMs: Long = 0L,
        consecutiveWrongWayFixes: Int = 0,
        inRoundaboutZone: Boolean = false
    ): Boolean {
        if (!distOffRouteMeters.isFinite() || distOffRouteMeters < 0.0) return false
        if (inRoundaboutZone) {
            val rbLimit = maxOf(offRouteLimitMeters, NavigationEngine.ROUNDABOUT_OFF_ROUTE_THRESHOLD_M)
            return distOffRouteMeters > rbLimit &&
                consecutiveOffRouteFixes >= NavigationEngine.ROUNDABOUT_OFF_ROUTE_CONSECUTIVE_FIXES &&
                offRouteSustainedMs >= NavigationEngine.REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS
        }
        if (consecutiveWrongWayFixes >= NavigationEngine.ROUNDABOUT_OFF_ROUTE_CONSECUTIVE_FIXES) return true

        // Sustained off-route debounce (>= 3s): a single GPS or roundabout glitch never burns a route call.
        if (offRouteSustainedMs < NavigationEngine.REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS) return false

        val headingDeltaDeg: Float? = if (
            hasValidBearing && segBearingDeg != null && bearingDeg.isFinite() && segBearingDeg.isFinite()
        ) {
            abs(GeoMath.shortestAngleDelta(bearingDeg, segBearingDeg))
        } else {
            null
        }

        // Genuine turn away from the active route (already confirmed >= 3s sustained)
        if (headingDeltaDeg != null &&
            ((headingDeltaDeg > NavigationEngine.GENUINE_TURN_HEADING_DIV_DEG &&
                distOffRouteMeters > NavigationEngine.GENUINE_TURN_OFF_ROUTE_DIST_M) ||
                (headingDeltaDeg > NavigationEngine.IMMEDIATE_OFF_ROUTE_HEADING_DEG &&
                    distOffRouteMeters > NavigationEngine.IMMEDIATE_OFF_ROUTE_DIST_M))
        ) {
            return true
        }

        // Severe off-route (> 60m) with >= 3s sustained confirmation
        if (distOffRouteMeters > NavigationEngine.SEVERE_OFF_ROUTE_DIST_M) {
            return consecutiveOffRouteFixes >= NavigationEngine.OFF_ROUTE_CONSECUTIVE_FIXES
        }

        // Parallel service-road / stacked-highway hysteresis zone (25-55m and heading <= 35 deg)
        if (distOffRouteMeters in NavigationEngine.PARALLEL_OFF_ROUTE_MIN_M..NavigationEngine.PARALLEL_OFF_ROUTE_MAX_M &&
            headingDeltaDeg != null &&
            headingDeltaDeg <= NavigationEngine.PARALLEL_HEADING_ALIGN_DEG
        ) {
            if (distOffRouteMeters <= offRouteLimitMeters &&
                consecutiveOffRouteFixes < NavigationEngine.PARALLEL_CONSECUTIVE_FIXES
            ) {
                return false
            }
            return offRouteSustainedMs >= NavigationEngine.PARALLEL_HOLD_DURATION_MS &&
                consecutiveOffRouteFixes >= NavigationEngine.PARALLEL_CONSECUTIVE_FIXES
        }

        return distOffRouteMeters > offRouteLimitMeters &&
            consecutiveOffRouteFixes >= NavigationEngine.OFF_ROUTE_CONSECUTIVE_FIXES
    }

    fun extrapolateTunnelPosition(
        activeRoute: RoutePlan?,
        geom: PrecomputedRouteGeometry? = null,
        baseAlongMeters: Double,
        lastValidSpeedKmh: Float,
        elapsedGapMs: Long,
        fallbackBearingDeg: Float = 0f
    ): NavigationEngine.TunnelExtrapolation? {
        if (activeRoute == null || activeRoute.points.size < 2) return null
        if (!lastValidSpeedKmh.isFinite() || lastValidSpeedKmh < NavigationEngine.TUNNEL_DR_MIN_SPEED_KMH) return null
        if (!baseAlongMeters.isFinite() || baseAlongMeters < 0.0) return null
        if (elapsedGapMs <= NavigationEngine.TUNNEL_DR_ACTIVATION_GAP_MS ||
            elapsedGapMs > NavigationEngine.TUNNEL_DR_MAX_DURATION_MS
        ) return null

        val routeGeom = geom ?: GeoMath.precomputeRoute(activeRoute.points)
        if (routeGeom.points.size < 2 || routeGeom.totalLengthMeters <= 1.0) return null

        val activeDtSec = (elapsedGapMs - NavigationEngine.TUNNEL_DR_ACTIVATION_GAP_MS) / 1000.0
        val steadySec = (TUNNEL_DR_STEADY_DURATION_MS / 1000.0)
        val v0Mps = lastValidSpeedKmh / 3.6
        val (deltaMeters, decay) = if (activeDtSec <= steadySec) {
            (v0Mps * activeDtSec) to 1.0
        } else {
            val decayDt = activeDtSec - steadySec
            val d = exp(-TUNNEL_DR_DECAY_RATE_PER_SEC * decayDt)
            val steadyDist = v0Mps * steadySec
            val decayDist = (v0Mps / TUNNEL_DR_DECAY_RATE_PER_SEC) * (1.0 - d)
            (steadyDist + decayDist) to d
        }
        val maxSafeAlong = (routeGeom.totalLengthMeters - NavigationEngine.ARRIVAL_THRESHOLD_M - 5.0)
            .coerceAtLeast(baseAlongMeters.coerceAtMost(routeGeom.totalLengthMeters))
        val targetAlong = (baseAlongMeters + deltaMeters).coerceIn(0.0, maxSafeAlong)

        val (point, segIdx) = GeoMath.pointAtDistanceAlongRoute(routeGeom, targetAlong) ?: return null
        val segBearing = routeGeom.segmentBearings.getOrNull(segIdx)?.takeIf { it.isFinite() }
            ?: if (fallbackBearingDeg.isFinite()) fallbackBearingDeg else 0f
        val decayedKmh = (lastValidSpeedKmh * decay).roundToInt().coerceAtLeast(0)
        val remaining = (routeGeom.totalLengthMeters - targetAlong).coerceAtLeast(0.0)
        return NavigationEngine.TunnelExtrapolation(
            point = point,
            segmentIndex = segIdx,
            bearingDeg = ((segBearing % 360f) + 360f) % 360f,
            distanceAlongRouteMeters = targetAlong,
            remainingDistanceMeters = remaining,
            decayedSpeedKmh = decayedKmh,
            elapsedGapMs = elapsedGapMs
        )
    }

    fun computeDestinationSide(
        routePoints: List<GeoPoint>,
        destination: GeoPoint,
        minLateralOffsetMeters: Double = NavigationEngine.ARRIVAL_SIDE_MIN_LATERAL_M,
        finalStep: NavStep? = null
    ): DestinationSide {
        if (finalStep?.arrivalSideHint != null && finalStep.arrivalSideHint != DestinationSide.AHEAD) {
            return finalStep.arrivalSideHint
        }
        val instr = finalStep?.instruction.orEmpty()
        if (instr.isNotBlank()) {
            when {
                EN_SIDE_RIGHT_TEXT_REGEX.containsMatchIn(instr) || AR_SIDE_RIGHT_TEXT_REGEX.containsMatchIn(instr) ->
                    return DestinationSide.RIGHT
                EN_SIDE_LEFT_TEXT_REGEX.containsMatchIn(instr) || AR_SIDE_LEFT_TEXT_REGEX.containsMatchIn(instr) ->
                    return DestinationSide.LEFT
            }
        }
        if (routePoints.size < 2) return DestinationSide.AHEAD
        if (!destination.lat.isFinite() || !destination.lon.isFinite()) return DestinationSide.AHEAD
        val endPt = routePoints.last()
        if (!endPt.lat.isFinite() || !endPt.lon.isFinite()) return DestinationSide.AHEAD

        // Walk backward to find a non-degenerate final approach segment (>= 3m)
        var startPt: GeoPoint? = null
        for (i in routePoints.lastIndex - 1 downTo 0) {
            val cand = routePoints[i]
            if (!cand.lat.isFinite() || !cand.lon.isFinite()) continue
            if (GeoMath.distanceMeters(cand, endPt) >= 3.0) {
                startPt = cand
                break
            }
        }
        if (startPt == null) {
            val first = routePoints.first()
            if (!first.lat.isFinite() || !first.lon.isFinite() || GeoMath.distanceMeters(first, endPt) < 0.5) {
                return DestinationSide.AHEAD
            }
            startPt = first
        }

        val cosLat = cos(Math.toRadians(endPt.lat))
        if (!cosLat.isFinite() || abs(cosLat) < 1e-6) return DestinationSide.AHEAD
        val metersPerDegLat = 111_195.0
        val metersPerDegLon = metersPerDegLat * cosLat

        val vx = (endPt.lon - startPt.lon) * metersPerDegLon
        val vy = (endPt.lat - startPt.lat) * metersPerDegLat
        val lenV = hypot(vx, vy)
        if (lenV < 0.5) return DestinationSide.AHEAD

        val wx = (destination.lon - startPt.lon) * metersPerDegLon
        val wy = (destination.lat - startPt.lat) * metersPerDegLat
        // 2D cross product (East=+X, North=+Y): positive = LEFT of travel vector, negative = RIGHT
        val signedLateralMeters = (vx * wy - vy * wx) / lenV
        return when {
            signedLateralMeters >= minLateralOffsetMeters -> DestinationSide.LEFT
            signedLateralMeters <= -minLateralOffsetMeters -> DestinationSide.RIGHT
            else -> DestinationSide.AHEAD
        }
    }

    fun hasUsableRoutingKey(
        requestedEngine: MapsPrefs.RoutingEngine,
        tomtomApiKey: String,
        googleApiKey: String
    ): Boolean = tomtomApiKey.isNotBlank() ||
        (requestedEngine == MapsPrefs.RoutingEngine.GOOGLE_ROUTES && googleApiKey.isNotBlank())

    fun refreshActiveRouteTraffic(
        activeRoute: RoutePlan,
        polledPlans: List<RoutePlan>,
        traversedPointIndex: Int,
        corridorToleranceMeters: Double = 85.0
    ): RoutePlan {
        val activePts = activeRoute.points
        if (activePts.size < 2 || polledPlans.isEmpty()) return activeRoute
        val safeTraversed = traversedPointIndex.coerceIn(0, activePts.lastIndex)
        val matching = polledPlans.firstOrNull { cand ->
            cand.points.size >= 2 && !routeDivergesFrom(cand.points, activePts, safeTraversed)
        } ?: return activeRoute

        val remainingActive = activePts.subList(safeTraversed, activePts.size)
        if (remainingActive.size < 2) return activeRoute

        val projected = ArrayList<TrafficSection>(matching.trafficSections.size)
        var searchHint = 0
        for (sec in matching.trafficSections) {
            if (sec.level == CongestionLevel.CLEAR) continue
            val sRaw = sec.startPointIndex.coerceIn(0, matching.points.lastIndex)
            val eRaw = sec.endPointIndex.coerceIn(sRaw, matching.points.lastIndex)
            if (eRaw <= sRaw) continue

            val startGeo = matching.points[sRaw]
            val endGeo = matching.points[eRaw]
            val startSnap = GeoMath.snapToPolyline(startGeo, remainingActive, searchHint)
            if (startSnap.distanceOffRouteMeters > corridorToleranceMeters) continue
            val endSnap = GeoMath.snapToPolyline(endGeo, remainingActive, startSnap.segmentIndex)
            if (endSnap.distanceOffRouteMeters > corridorToleranceMeters) continue

            val localStart = startSnap.segmentIndex.coerceIn(0, remainingActive.lastIndex - 1)
            val endVertexOffset = if (endSnap.segmentIndex < remainingActive.lastIndex) {
                val distToA = GeoMath.distanceMeters(endSnap.snappedPoint, remainingActive[endSnap.segmentIndex])
                val distToB = GeoMath.distanceMeters(endSnap.snappedPoint, remainingActive[endSnap.segmentIndex + 1])
                if (distToB <= distToA) endSnap.segmentIndex + 1 else endSnap.segmentIndex
            } else {
                remainingActive.lastIndex
            }
            val localEnd = max(localStart + 1, endVertexOffset).coerceAtMost(remainingActive.lastIndex)
            if (localEnd <= localStart) continue
            searchHint = localStart

            projected.add(
                TrafficSection(
                    startPointIndex = safeTraversed + localStart,
                    endPointIndex = safeTraversed + localEnd,
                    level = sec.level,
                    delaySeconds = sec.delaySeconds
                )
            )
        }
        projected.sortBy { it.startPointIndex }

        val delayChanged = matching.trafficDelaySeconds != activeRoute.trafficDelaySeconds
        val sectionsChanged = projected != activeRoute.trafficSections
        if (!delayChanged && !sectionsChanged) return activeRoute

        return activeRoute.copy(
            trafficSections = projected,
            trafficDelaySeconds = matching.trafficDelaySeconds
        )
    }

    fun mergeLiveAlternatives(
        activeRoute: RoutePlan,
        divergingCandidates: List<RoutePlan>,
        maxAlternatives: Int = 2,
        existingAlternatives: List<RoutePlan> = emptyList(),
        existingSelectedIndex: Int = 0,
        traversedPointIndex: Int = 0
    ): Pair<List<RoutePlan>, Int> {
        val safeMax = maxAlternatives.coerceAtLeast(0)
        val merged = ArrayList<RoutePlan>(safeMax)
        for (cand in divergingCandidates) {
            if (merged.size >= safeMax) break
            if (cand.points.size >= 2) merged.add(cand)
        }
        if (merged.size < safeMax && existingAlternatives.isNotEmpty()) {
            for (i in existingAlternatives.indices) {
                if (merged.size >= safeMax) break
                if (i == existingSelectedIndex) continue
                val prev = existingAlternatives[i]
                if (prev.points.size < 2) continue
                if (prev === activeRoute) continue
                val stillDiverges = routeDivergesFrom(
                    candidate = prev.points,
                    current = activeRoute.points,
                    traversedIndex = traversedPointIndex,
                    minSeparationMeters = AlternativeRoutePolicy.FORK_DIVERGENCE_THRESHOLD_M
                )
                if (!stillDiverges) continue
                val duplicateOfFresh = merged.any { fresh ->
                    !routeDivergesFrom(prev.points, fresh.points, 0, minSeparationMeters = 45.0)
                }
                if (!duplicateOfFresh) merged.add(prev)
            }
        }
        return (listOf(activeRoute) + merged) to 0
    }

    fun computeFixAgeSec(fixElapsedNanos: Long, nowElapsedNanos: Long): Double {
        if (fixElapsedNanos <= 0L || nowElapsedNanos <= 0L) return 0.0
        val ageSec = (nowElapsedNanos - fixElapsedNanos) / 1_000_000_000.0
        return ageSec.coerceIn(0.0, NavigationEngine.MAX_FIX_AGE_SEC)
    }

    fun computeForwardExtrapolationMeters(
        speedMps: Float,
        prevSpeedMps: Float? = null,
        ageSec: Double,
        dtExtraSec: Double = 0.0,
        distToNextTurnMeters: Double? = null
    ): Double {
        if (!speedMps.isFinite() || speedMps < NavigationEngine.DR_MIN_SPEED_MPS) return 0.0
        val safeAge = if (ageSec.isFinite()) ageSec.coerceAtLeast(0.0) else 0.0
        val safeExtra = if (dtExtraSec.isFinite()) dtExtraSec.coerceAtLeast(0.0) else 0.0
        val leadSec = (safeAge + safeExtra).coerceIn(0.0, NavigationEngine.DR_MAX_LEAD_SEC)
        if (leadSec <= 0.0) return 0.0

        var brakingFactor = 1.0
        if (prevSpeedMps != null && prevSpeedMps.isFinite()) {
            val deltaV = speedMps - prevSpeedMps
            if (deltaV < -1.0f) {
                val decel = (-deltaV - 1.0f).toDouble()
                brakingFactor = (1.0 - decel / 3.0).coerceIn(0.0, 1.0)
            }
        }
        if (brakingFactor <= 0.0) return 0.0

        var meters = (speedMps.toDouble() * leadSec * brakingFactor)
            .coerceIn(0.0, NavigationEngine.DR_MAX_LEAD_METERS)
        if (distToNextTurnMeters != null && distToNextTurnMeters.isFinite()) {
            if (distToNextTurnMeters <= NavigationEngine.DR_TURN_STOP_MARGIN_M) return 0.0
            val maxBeforeTurn = (distToNextTurnMeters - NavigationEngine.DR_TURN_STOP_MARGIN_M).coerceAtLeast(0.0)
            if (meters > maxBeforeTurn) meters = maxBeforeTurn
        }
        return meters
    }

    fun findPostTurnLockSnap(
        point: GeoPoint,
        geom: PrecomputedRouteGeometry,
        activeStep: NavStep?,
        currentBearingDeg: Float,
        hasValidBearing: Boolean,
        speedMps: Float,
        hintSegmentIndex: Int? = null
    ): PolylineSnap? {
        if (activeStep == null || !hasValidBearing || !currentBearingDeg.isFinite()) return null
        if (!speedMps.isFinite() || speedMps < NavigationEngine.DR_MIN_SPEED_MPS) return null
        if (activeStep.maneuver == ManeuverKind.STRAIGHT ||
            activeStep.maneuver == ManeuverKind.DEPART ||
            activeStep.maneuver == ManeuverKind.ARRIVE ||
            activeStep.maneuver == ManeuverKind.WAYPOINT ||
            activeStep.maneuver == ManeuverKind.ROUNDABOUT
        ) return null
        if (geom.points.size < 2) return null

        val distToVertex = GeoMath.distanceMeters(point, activeStep.point)
        if (distToVertex > NavigationEngine.POST_TURN_LOCK_MAX_DIST_M) return null

        val vertexSnap = GeoMath.snapToPolyline(activeStep.point, geom.points, hintSegmentIndex = hintSegmentIndex)
        val segCount = geom.points.size - 1
        val vIdx = vertexSnap.segmentIndex.coerceIn(0, segCount - 1)
        val vSegEnd = geom.cumulativeDistances[vIdx + 1]
        val nearEndOfVIdx = (vSegEnd - vertexSnap.distanceAlongRouteMeters) <= 2.0
        val postStartIdx = if (nearEndOfVIdx && vIdx < segCount - 1) vIdx + 1 else vIdx
        val preIdx = if (postStartIdx > 0) postStartIdx - 1 else -1
        val preBearing = if (preIdx >= 0) geom.segmentBearings.getOrNull(preIdx)?.takeIf { it.isFinite() } else null
        if (postStartIdx == preIdx || (nearEndOfVIdx && vIdx >= segCount - 1)) return null

        val endIdx = (postStartIdx + 4).coerceAtMost(segCount - 1)
        val cosLat = cos(Math.toRadians(point.lat))
        for (segIdx in postStartIdx..endIdx) {
            val segBearing = geom.segmentBearings.getOrNull(segIdx)?.takeIf { it.isFinite() } ?: continue
            val bearingDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, segBearing))
            if (bearingDelta > NavigationEngine.POST_TURN_LOCK_BEARING_TOL_DEG) continue
            if (preBearing != null) {
                val turnAngle = abs(GeoMath.shortestAngleDelta(preBearing, segBearing))
                if (turnAngle >= 25f) {
                    val preDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, preBearing))
                    if (bearingDelta >= preDelta) continue
                } else {
                    continue
                }
            }

            val a = geom.points[segIdx]
            val b = geom.points[segIdx + 1]
            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val px = point.lon * cosLat
            val py = point.lat
            val t = if (lenSq > 0.0) (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
            val offDist = GeoMath.distanceMeters(point, proj)
            if (offDist > NavigationEngine.POST_TURN_LOCK_MAX_DIST_M) continue
            val segLen = geom.cumulativeDistances[segIdx + 1] - geom.cumulativeDistances[segIdx]
            val along = geom.cumulativeDistances[segIdx] + segLen * t
            return PolylineSnap(
                snappedPoint = proj,
                segmentIndex = segIdx,
                distanceOffRouteMeters = offDist,
                distanceAlongRouteMeters = along,
                totalRouteLengthMeters = geom.totalLengthMeters
            )
        }
        return null
    }

    fun advanceTraversedIndexMonotonic(
        currentIndex: Int,
        snappedIndex: Int,
        snapAligned: Boolean,
        isOnRoute: Boolean,
        currentAlongMeters: Double,
        snappedAlongMeters: Double,
        maxBackwardResetMeters: Double = NavigationEngine.MAX_BACKWARD_PROGRESS_RESET_M
    ): Int {
        if (!snapAligned || !isOnRoute) return currentIndex
        if (snappedIndex >= currentIndex) return snappedIndex
        if (currentAlongMeters >= 0.0 && (currentAlongMeters - snappedAlongMeters) > maxBackwardResetMeters) {
            return snappedIndex
        }
        return currentIndex
    }

    fun resolveEffectiveBearing(
        safeBearing: Float,
        currentBearing: Float,
        hasValidBearing: Boolean,
        speedKmh: Int,
        snapAligned: Boolean,
        segBearing: Float?
    ): Float = when {
        snapAligned && segBearing != null && segBearing.isFinite() -> ((segBearing % 360f) + 360f) % 360f
        hasValidBearing -> safeBearing
        speedKmh < 5 -> currentBearing
        else -> currentBearing
    }

    fun pickFasterRouteCandidate(
        currentRemainingSec: Int,
        candidates: List<RoutePlan>,
        minSavingsSec: Int = NavigationEngine.FASTER_ROUTE_MIN_SAVINGS_SEC
    ): Pair<RoutePlan, Int>? {
        val best = candidates
            .filter { it.points.size >= 2 && it.travelTimeSeconds > 0 }
            .minByOrNull { it.travelTimeSeconds }
            ?: return null
        val savedSec = currentRemainingSec - best.travelTimeSeconds
        return if (savedSec >= minSavingsSec) best to savedSec else null
    }
}
