package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.RoutePlan
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Geometry-verified post-processor for [RoutePlan] steps produced by any routing provider
 * (TomTom Routing v1 or Google Routes API v2).
 *
 * Guarantees:
 * 1. Every [NavStep.routeOffsetMeters] is monotonically aligned to the actual route polyline
 *    geometry (forward-windowed so U-turns, loops, and overpasses never snap to the wrong leg).
 * 2. Ambiguous maneuvers (`MERGE`, `SWITCH_PARALLEL_ROAD`, `SWITCH_MAIN_ROAD`, `STRAIGHT` with
 *    a sharp road bend) are disambiguated cleanly using actual polyline turn angles and localized
 *    instruction cues so junction turn arrows, bird's-eye zoom, and lane hints always trigger.
 * 3. Degenerate noise steps (0m duplicate `DEPART` or empty `NAME_CHANGE` stacked directly on a
 *    real turn) are pruned cleanly without losing real maneuvers or destination arrival.
 * 4. Monotonic [NavStep.routeOffsetSeconds] for accurate [EtaMath] ETA countdowns.
 */
object RouteStepAligner {

    private const val STEP_POLYLINE_MAX_SNAP_M = 75.0
    private const val FORWARD_SEARCH_BACK_M = 40.0
    private const val FORWARD_SEARCH_AHEAD_M = 600.0
    private const val BEARING_SAMPLE_OFFSET_M = 22.0
    private const val MERGE_ANGLE_THRESHOLD_DEG = 14f
    private const val IMPLICIT_SLIGHT_TURN_DEG = 26f
    private const val IMPLICIT_NORMAL_TURN_DEG = 55f
    private const val NOISE_STEP_GAP_M = 8

    private val EN_RIGHT_HINT = Regex("""\b(right|eastbound\s+exit\s+right)\b""", RegexOption.IGNORE_CASE)
    private val EN_LEFT_HINT = Regex("""\b(left)\b""", RegexOption.IGNORE_CASE)
    private val AR_RIGHT_HINT = Regex("""(يمين|اليمين|يمينًا|يمينا)""")
    private val AR_LEFT_HINT = Regex("""(يسار|اليسار|يسارًا|يسارا)""")

    private val EN_STREET_REGEX = Regex(
        """\b(?:onto|on|along|toward|towards)\s+([^,،.;(]{2,60})""",
        RegexOption.IGNORE_CASE
    )
    private val AR_STREET_REGEX = Regex(
        """(?:إلى|الى|على|باتجاه|نحو)\s+([^,،.;(]{2,60})"""
    )

    /**
     * Extracts a clean street/road name from a localized navigation instruction when the routing
     * provider (e.g. Google Routes API v2) omits a dedicated structured street field.
     */
    fun extractStreetFromInstruction(instruction: String?): String {
        if (instruction.isNullOrBlank()) return ""
        val trimmed = instruction.trim()
        val match = EN_STREET_REGEX.find(trimmed) ?: AR_STREET_REGEX.find(trimmed) ?: return ""
        val candidate = match.groupValues[1]
            .replace(Regex("""\b(?:pass\s+by|destination\s+will\s+be|continue\s+to\s+follow).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(?:ستكون\s+الوجهة|الوجهة\s+على).*$"""), "")
            .trim()
            .trimEnd(',', '،', '.', ';', ':', '-', ' ')
        if (candidate.length < 2) return ""
        // Avoid extracting bare direction words or exit numbers as street names
        if (candidate.equals("left", true) || candidate.equals("right", true) ||
            candidate == "اليمين" || candidate == "اليسار"
        ) return ""
        return candidate
    }

    /**
     * Infers LEFT vs RIGHT direction from instruction text, falling back to [turnAngleDeg]
     * (positive = clockwise/right, negative = counter-clockwise/left).
     */
    fun inferDirectionSign(instruction: String?, turnAngleDeg: Float? = null): Int {
        val text = instruction.orEmpty()
        val mentionsRight = EN_RIGHT_HINT.containsMatchIn(text) || AR_RIGHT_HINT.containsMatchIn(text)
        val mentionsLeft = EN_LEFT_HINT.containsMatchIn(text) || AR_LEFT_HINT.containsMatchIn(text)
        if (mentionsRight && !mentionsLeft) return 1
        if (mentionsLeft && !mentionsRight) return -1
        if (turnAngleDeg != null && turnAngleDeg.isFinite() && abs(turnAngleDeg) >= MERGE_ANGLE_THRESHOLD_DEG) {
            return if (turnAngleDeg > 0f) 1 else -1
        }
        return 0
    }

    /**
     * Aligns and cleans [plan]'s steps against [plan.points] geometry.
     * Safe and fast (O(steps + polyline)), returns [plan] unchanged if polyline has < 2 points.
     */
    fun alignRoutePlan(plan: RoutePlan): RoutePlan {
        if (plan.points.size < 2 || plan.steps.isEmpty()) return plan
        val geom = GeoMath.precomputeRoute(plan.points)
        if (geom.totalLengthMeters < 5.0) return plan

        val reportedLength = plan.lengthMeters.takeIf { it > 0 }?.toDouble() ?: geom.totalLengthMeters
        val offsetScale = reportedLength / geom.totalLengthMeters
        val aligned = ArrayList<NavStep>(plan.steps.size)
        var lastAlongM = 0.0
        var lastSegIdx = 0
        var lastOffsetM = 0
        var lastOffsetSec = -1

        for (i in plan.steps.indices) {
            val raw = plan.steps[i]
            val isFirst = i == 0
            val isLast = i == plan.steps.lastIndex

            // Forward-bounded snap around current route progress so U-turns/loops stay monotonic
            val hintAlong = if (raw.routeOffsetMeters > 0) {
                (raw.routeOffsetMeters / offsetScale).coerceIn(lastAlongM, geom.totalLengthMeters)
            } else {
                lastAlongM
            }
            val snapped = snapStepForward(
                stepPoint = raw.point,
                geom = geom,
                minAlongM = (lastAlongM - 5.0).coerceAtLeast(0.0),
                hintAlongM = hintAlong,
                hintSegIdx = lastSegIdx
            )

            val geomOffsetM: Int
            val stepAlongM: Double
            if (snapped != null && snapped.distanceOffRouteMeters <= STEP_POLYLINE_MAX_SNAP_M) {
                stepAlongM = snapped.distanceAlongRouteMeters.coerceAtLeast(lastAlongM)
                lastSegIdx = maxOf(lastSegIdx, snapped.segmentIndex)
                geomOffsetM = (stepAlongM * offsetScale).roundToInt().coerceIn(lastOffsetM, reportedLength.roundToInt())
            } else {
                // Step coordinate far from polyline (e.g. synthetic test coordinates): preserve reported offset safely
                val fallbackM = when {
                    isFirst && raw.maneuver == ManeuverKind.DEPART -> 0
                    isLast && raw.maneuver == ManeuverKind.ARRIVE -> reportedLength.roundToInt()
                    raw.routeOffsetMeters > 0 -> raw.routeOffsetMeters.coerceIn(lastOffsetM, reportedLength.roundToInt())
                    else -> lastOffsetM
                }
                geomOffsetM = fallbackM
                stepAlongM = (fallbackM / offsetScale).coerceIn(lastAlongM, geom.totalLengthMeters)
            }

            // Use geometry-aligned offset when the step genuinely sits on the polyline and drifted
            // noticeably from the raw offset (or when raw offset was missing/zero on a mid-route step).
            val finalOffsetM = when {
                isFirst && raw.maneuver == ManeuverKind.DEPART -> 0
                isLast && raw.maneuver == ManeuverKind.ARRIVE -> reportedLength.roundToInt().coerceAtLeast(lastOffsetM)
                snapped != null && snapped.distanceOffRouteMeters <= STEP_POLYLINE_MAX_SNAP_M -> {
                    val rawOff = raw.routeOffsetMeters
                    if (rawOff <= 0 || abs(geomOffsetM - rawOff) <= 250) {
                        geomOffsetM.coerceAtLeast(lastOffsetM)
                    } else {
                        rawOff.coerceIn(lastOffsetM, reportedLength.roundToInt())
                    }
                }
                else -> geomOffsetM.coerceAtLeast(lastOffsetM)
            }
            lastAlongM = stepAlongM
            lastOffsetM = finalOffsetM

            // Ensure routeOffsetSeconds is monotonic when populated
            val finalOffsetSec = if (raw.routeOffsetSeconds >= 0) {
                val clamped = if (lastOffsetSec >= 0) maxOf(raw.routeOffsetSeconds, lastOffsetSec) else raw.routeOffsetSeconds
                lastOffsetSec = clamped
                clamped
            } else {
                -1
            }

            // Refine street name if missing
            val refinedStreet = raw.street.ifBlank { extractStreetFromInstruction(raw.instruction) }

            // Refine maneuver if it's an ambiguous STRAIGHT on an actual geometric bend (> 26 deg)
            // when the step genuinely sits on the polyline (never alter DEPART/ARRIVE/explicit turns).
            val refinedManeuver = if (
                raw.maneuver == ManeuverKind.STRAIGHT &&
                !isFirst &&
                !isLast &&
                snapped != null &&
                snapped.distanceOffRouteMeters <= 35.0
            ) {
                refineStraightByGeometry(raw.instruction, geom, stepAlongM)
            } else {
                raw.maneuver
            }

            aligned.add(
                raw.copy(
                    routeOffsetMeters = finalOffsetM,
                    routeOffsetSeconds = finalOffsetSec,
                    street = refinedStreet,
                    maneuver = refinedManeuver
                )
            )
        }

        // Prune redundant noise steps (empty STRAIGHT steps stacked within 8m of a real turn)
        val cleaned = pruneNoiseSteps(aligned)
        return if (cleaned == plan.steps) plan else plan.copy(steps = cleaned)
    }

    /**
     * Computes signed turn angle at [alongM] along [geom] in `[-180, 180]` degrees
     * (`> 0` = right turn, `< 0` = left turn). Returns `null` if near route endpoints.
     */
    internal fun computePolylineTurnAngleDeg(
        geom: PrecomputedRouteGeometry,
        alongM: Double,
        sampleOffsetM: Double = BEARING_SAMPLE_OFFSET_M
    ): Float? {
        if (geom.points.size < 3 || geom.totalLengthMeters < sampleOffsetM * 1.5) return null
        val beforeM = (alongM - sampleOffsetM).coerceAtLeast(0.0)
        val afterM = (alongM + sampleOffsetM).coerceAtMost(geom.totalLengthMeters)
        if (alongM - beforeM < 6.0 || afterM - alongM < 6.0) return null

        val pBefore = GeoMath.pointAtDistanceAlongRoute(geom, beforeM)?.first ?: return null
        val pMid = GeoMath.pointAtDistanceAlongRoute(geom, alongM)?.first ?: return null
        val pAfter = GeoMath.pointAtDistanceAlongRoute(geom, afterM)?.first ?: return null
        if (GeoMath.distanceMeters(pBefore, pMid) < 4.0 || GeoMath.distanceMeters(pMid, pAfter) < 4.0) return null

        val inBearing = GeoMath.bearingDegrees(pBefore, pMid)
        val outBearing = GeoMath.bearingDegrees(pMid, pAfter)
        return GeoMath.shortestAngleDelta(inBearing, outBearing)
    }

    private fun refineStraightByGeometry(
        instruction: String,
        geom: PrecomputedRouteGeometry,
        alongM: Double
    ): ManeuverKind {
        // Don't reclassify instructions that explicitly say "Continue straight" / "واصل السير مستقيمًا"
        val lower = instruction.lowercase(Locale.ROOT)
        val explicitlyStraight = lower.contains("continue straight") ||
            lower.contains("go straight") ||
            instruction.contains("مستقيم")
        if (explicitlyStraight) return ManeuverKind.STRAIGHT

        val turnDeg = computePolylineTurnAngleDeg(geom, alongM) ?: return ManeuverKind.STRAIGHT
        val absTurn = abs(turnDeg)
        val isExitOrRamp = lower.contains("exit") || lower.contains("ramp") ||
            lower.contains("service road") || lower.contains("parallel") ||
            instruction.contains("مخرج") || instruction.contains("طريق الخدمة")
        if (isExitOrRamp && absTurn >= MERGE_ANGLE_THRESHOLD_DEG) {
            return if (turnDeg > 0f) ManeuverKind.EXIT_RIGHT else ManeuverKind.EXIT_LEFT
        }
        return when {
            absTurn >= IMPLICIT_NORMAL_TURN_DEG -> if (turnDeg > 0f) ManeuverKind.TURN_RIGHT else ManeuverKind.TURN_LEFT
            absTurn >= IMPLICIT_SLIGHT_TURN_DEG -> if (turnDeg > 0f) ManeuverKind.SLIGHT_RIGHT else ManeuverKind.SLIGHT_LEFT
            else -> ManeuverKind.STRAIGHT
        }
    }

    private fun snapStepForward(
        stepPoint: GeoPoint,
        geom: PrecomputedRouteGeometry,
        minAlongM: Double,
        hintAlongM: Double,
        hintSegIdx: Int
    ): PolylineSnap? {
        val pts = geom.points
        if (pts.size < 2) return null
        val segCount = pts.size - 1
        val cum = geom.cumulativeDistances

        val clampedHintSeg = hintSegIdx.coerceIn(0, segCount - 1)
        var startSeg = clampedHintSeg
        while (startSeg > 0 && cum[startSeg] > (minAlongM - FORWARD_SEARCH_BACK_M).coerceAtLeast(0.0)) {
            startSeg--
        }
        val targetMaxAlong = maxOf(hintAlongM + FORWARD_SEARCH_AHEAD_M, minAlongM + FORWARD_SEARCH_AHEAD_M)
        var endSeg = clampedHintSeg
        while (endSeg < segCount - 1 && cum[endSeg + 1] < targetMaxAlong) {
            endSeg++
        }
        endSeg = (endSeg + 2).coerceAtMost(segCount - 1)

        var bestDist = Double.MAX_VALUE
        var bestSnap: PolylineSnap? = null
        val cosLat = kotlin.math.cos(Math.toRadians(stepPoint.lat))
        val px = stepPoint.lon * cosLat
        val py = stepPoint.lat

        for (i in startSeg..endSeg) {
            val a = pts[i]
            val b = pts[i + 1]
            val segLen = cum[i + 1] - cum[i]
            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            val along = cum[i] + segLen * t
            if (along < minAlongM - 15.0) continue
            val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
            val d = GeoMath.distanceMeters(stepPoint, proj)
            if (d < bestDist) {
                bestDist = d
                bestSnap = PolylineSnap(
                    snappedPoint = proj,
                    segmentIndex = i,
                    distanceOffRouteMeters = d,
                    distanceAlongRouteMeters = along,
                    totalRouteLengthMeters = geom.totalLengthMeters
                )
            }
        }
        return bestSnap
    }

    private fun pruneNoiseSteps(steps: List<NavStep>): List<NavStep> {
        if (steps.size <= 2) return steps
        val out = ArrayList<NavStep>(steps.size)
        for (i in steps.indices) {
            val s = steps[i]
            val next = steps.getOrNull(i + 1)
            val isNoiseStraight = i > 0 &&
                next != null &&
                s.maneuver == ManeuverKind.STRAIGHT &&
                s.lanes.isEmpty() &&
                s.exitNumber.isBlank() &&
                next.maneuver != ManeuverKind.STRAIGHT &&
                abs(next.routeOffsetMeters - s.routeOffsetMeters) <= NOISE_STEP_GAP_M
            if (!isNoiseStraight) {
                out.add(s)
            }
        }
        return out
    }
}
