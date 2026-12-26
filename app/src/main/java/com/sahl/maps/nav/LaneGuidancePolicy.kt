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

    fun visibilityRangeMeters(step: NavStep?, speedKmh: Int = 0): Int {
        val isHighwayExit = step?.maneuver == ManeuverKind.EXIT_LEFT ||
            step?.maneuver == ManeuverKind.EXIT_RIGHT ||
            !step?.exitNumber.isNullOrBlank()
        return if (isHighwayExit) {
            HIGHWAY_VISIBILITY_M
        } else {
            URBAN_VISIBILITY_M
        }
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
