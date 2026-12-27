package com.sahl.maps.nav

import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep

/**
 * Unified lane guidance resolver shared by BOTH Phone HUD (`MainActivity`) and
 * Android Auto (`CarNavModelMapper`), ensuring consistent, early, next-step-aware
 * lane prompts across both TomTom Routing and Google Routes API v2.
 */
object LaneGuidancePolicy {

    const val URBAN_VISIBILITY_M = 600
    const val HIGHWAY_VISIBILITY_M = 850
    const val HIGHWAY_SPEED_THRESHOLD_KMH = 80
    const val CHAINED_NEXT_STEP_MAX_M = 180
    const val THEN_STEP_URBAN_MAX_M = 250
    const val THEN_STEP_HIGHWAY_MAX_M = 450

    fun visibilityRangeMeters(step: NavStep?, speedKmh: Int = 0): Int {
        val isHighwayExit = step?.maneuver == ManeuverKind.EXIT_LEFT ||
            step?.maneuver == ManeuverKind.EXIT_RIGHT ||
            !step?.exitNumber.isNullOrBlank() ||
            speedKmh >= HIGHWAY_SPEED_THRESHOLD_KMH
        return if (isHighwayExit) {
            HIGHWAY_VISIBILITY_M
        } else {
            URBAN_VISIBILITY_M
        }
    }

    /**
     * Shared "Then" sub-row gating between Phone and Android Auto:
     * shows [nextStep] when it follows within 250m (urban) or 450m (highway) of [curStep].
     */
    fun shouldIncludeNextStep(curStep: NavStep, nextStep: NavStep?, speedKmh: Double): Boolean {
        if (nextStep == null) return false
        if (nextStep.maneuver == ManeuverKind.ARRIVE || nextStep.maneuver == ManeuverKind.DEPART) return false
        val gapMeters = nextStep.routeOffsetMeters - curStep.routeOffsetMeters
        val maxGap = if (speedKmh >= HIGHWAY_SPEED_THRESHOLD_KMH) THEN_STEP_HIGHWAY_MAX_M else THEN_STEP_URBAN_MAX_M
        return gapMeters in 1..maxGap
    }

    /**
     * Returns true when [arrowDir] matches the turn direction of [maneuver].
     * Callers displaying shared recommended lanes (e.g. straight+right) can highlight only the
     * matching arrows, falling back to highlighting all arrows if none in that lane match.
     */
    fun matchesManeuverDirection(arrowDir: LaneArrow, maneuver: ManeuverKind): Boolean = when (maneuver) {
        ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> arrowDir == LaneArrow.RIGHT || arrowDir == LaneArrow.SLIGHT_RIGHT
        ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT -> arrowDir == LaneArrow.SLIGHT_RIGHT || arrowDir == LaneArrow.RIGHT
        ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> arrowDir == LaneArrow.LEFT || arrowDir == LaneArrow.SLIGHT_LEFT
        ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT -> arrowDir == LaneArrow.SLIGHT_LEFT || arrowDir == LaneArrow.LEFT
        ManeuverKind.UTURN -> arrowDir == LaneArrow.UTURN
        ManeuverKind.STRAIGHT, ManeuverKind.DEPART -> arrowDir == LaneArrow.STRAIGHT
        ManeuverKind.ROUNDABOUT, ManeuverKind.ARRIVE, ManeuverKind.WAYPOINT -> true
    }

    /**
     * Resolves lane hints for the upcoming [step]:
     * 1. Returns explicit routing-provided `step.lanes` when present and within visibility range
     *    (or when [distanceToStepMeters] <= 0, e.g. turn-list / non-distance contexts).
     * 2. When the routing API omits explicit lanes (always true for Google Routes Pro SKU and
     *    common on Qatar/urban roundabouts), infers clear, physically accurate directional lane
     *    hints for turns, exits, forks, U-turns, and roundabouts (by exit number!).
     */
    fun resolveEffectiveLanes(
        step: NavStep?,
        distanceToStepMeters: Int,
        speedKmh: Int = 0,
        nextStep: NavStep? = null
    ): List<LaneHint> {
        if (step == null) return emptyList()
        val maxVis = visibilityRangeMeters(step, speedKmh)
        val showLanes = distanceToStepMeters <= 0 || distanceToStepMeters <= maxVis
        if (!showLanes) return emptyList()

        val explicit = step.lanes.filter { it.directions.isNotEmpty() }
        if (explicit.isNotEmpty()) return explicit

        if (nextStep != null && step.maneuver == ManeuverKind.STRAIGHT) {
            val gap = nextStep.routeOffsetMeters - step.routeOffsetMeters
            val nextExplicit = nextStep.lanes.filter { it.directions.isNotEmpty() }
            if (gap in 1..CHAINED_NEXT_STEP_MAX_M && nextExplicit.isNotEmpty()) {
                return nextExplicit
            }
        }

        if (distanceToStepMeters !in 1..maxVis) return emptyList()

        return when (step.maneuver) {
            ManeuverKind.EXIT_RIGHT -> listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            )
            ManeuverKind.EXIT_LEFT -> listOf(
                LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
            )
            ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> listOf(
                LaneHint(listOf(LaneArrow.LEFT), recommended = true),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.SLIGHT_RIGHT -> listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            )
            ManeuverKind.SLIGHT_LEFT -> listOf(
                LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.UTURN -> listOf(
                LaneHint(listOf(LaneArrow.UTURN), recommended = true),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.ROUNDABOUT -> inferRoundaboutLanes(step.roundaboutExitNumber)
            else -> emptyList()
        }
    }

    /**
     * Standard right-hand-traffic roundabout lane guidance:
     * - 1st exit: stay in the right lane.
     * - 2nd exit (typically straight): right/middle lane.
     * - 3rd+ exit (left / U-turn): take the inner left lane.
     */
    internal fun inferRoundaboutLanes(exitNumber: Int?): List<LaneHint> {
        val exit = exitNumber ?: return emptyList()
        return when {
            exit == 1 -> listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
            )
            exit == 2 -> listOf(
                LaneHint(listOf(LaneArrow.LEFT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = true),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = false)
            )
            exit >= 3 -> listOf(
                LaneHint(listOf(LaneArrow.LEFT), recommended = true),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = false)
            )
            else -> emptyList()
        }
    }
}
