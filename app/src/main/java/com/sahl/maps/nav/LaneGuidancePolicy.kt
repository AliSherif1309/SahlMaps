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
    const val CHAINED_NEXT_STEP_HIGHWAY_MAX_M = 350
    const val THEN_STEP_URBAN_MAX_M = 250
    const val THEN_STEP_HIGHWAY_MAX_M = 450

    data class MultiExitGuidance(
        val lanes: List<LaneHint>,
        val optimalLaneIndices: Set<Int>,
        val lanePositionCue: String,
        val exitOrdinalCue: String,
        val splitFollowUpCue: String,
        val isMultiExitComplex: Boolean
    )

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
            val isNextExitOrFork = nextStep.maneuver == ManeuverKind.EXIT_RIGHT ||
                nextStep.maneuver == ManeuverKind.EXIT_LEFT ||
                nextStep.maneuver == ManeuverKind.SLIGHT_RIGHT ||
                nextStep.maneuver == ManeuverKind.SLIGHT_LEFT
            val maxLookahead = if (isNextExitOrFork || speedKmh >= HIGHWAY_SPEED_THRESHOLD_KMH) {
                CHAINED_NEXT_STEP_HIGHWAY_MAX_M
            } else {
                CHAINED_NEXT_STEP_MAX_M
            }
            val nextExplicit = nextStep.lanes.filter { it.directions.isNotEmpty() }
            if (gap in 1..maxLookahead && nextExplicit.isNotEmpty()) {
                return nextExplicit
            }
        }

        if (distanceToStepMeters !in 1..maxVis) return emptyList()

        return when (step.maneuver) {
            ManeuverKind.EXIT_RIGHT -> {
                val followUpSplit = nextStep != null && shouldIncludeNextStep(step, nextStep, speedKmh.toDouble())
                val splitLeft = followUpSplit && isLeftDirection(nextStep!!.maneuver)
                if (followUpSplit && nextStep!!.maneuver != ManeuverKind.STRAIGHT) {
                    listOf(
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(if (splitLeft) LaneArrow.SLIGHT_LEFT else LaneArrow.SLIGHT_RIGHT), recommended = true),
                        LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
                    )
                } else {
                    listOf(
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
                    )
                }
            }
            ManeuverKind.EXIT_LEFT -> {
                val followUpSplit = nextStep != null && shouldIncludeNextStep(step, nextStep, speedKmh.toDouble())
                val splitRight = followUpSplit && isRightDirection(nextStep!!.maneuver)
                if (followUpSplit && nextStep!!.maneuver != ManeuverKind.STRAIGHT) {
                    listOf(
                        LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                        LaneHint(listOf(if (splitRight) LaneArrow.SLIGHT_RIGHT else LaneArrow.SLIGHT_LEFT), recommended = true),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
                    )
                } else {
                    listOf(
                        LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                        LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
                    )
                }
            }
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

    private fun isLeftDirection(m: ManeuverKind): Boolean =
        m == ManeuverKind.TURN_LEFT ||
            m == ManeuverKind.SHARP_LEFT ||
            m == ManeuverKind.SLIGHT_LEFT ||
            m == ManeuverKind.EXIT_LEFT ||
            m == ManeuverKind.UTURN

    private fun isRightDirection(m: ManeuverKind): Boolean =
        m == ManeuverKind.TURN_RIGHT ||
            m == ManeuverKind.SHARP_RIGHT ||
            m == ManeuverKind.SLIGHT_RIGHT ||
            m == ManeuverKind.EXIT_RIGHT

    private fun isExitOrFork(m: ManeuverKind): Boolean =
        m == ManeuverKind.EXIT_RIGHT ||
            m == ManeuverKind.EXIT_LEFT ||
            m == ManeuverKind.SLIGHT_RIGHT ||
            m == ManeuverKind.SLIGHT_LEFT

    /**
     * Resolves full multi-exit & optimal-lane guidance so adjacent exits and immediate ramp
     * splits are unmistakable on both Phone and Android Auto.
     */
    fun resolveMultiExitGuidance(
        step: NavStep?,
        nextStep: NavStep?,
        distanceToStepMeters: Int,
        speedKmh: Int = 0,
        isArabic: Boolean = false
    ): MultiExitGuidance {
        if (step == null) {
            return MultiExitGuidance(emptyList(), emptySet(), "", "", "", false)
        }
        val lanes = resolveEffectiveLanes(step, distanceToStepMeters, speedKmh, nextStep)
        val recIndices = lanes.indices.filter { lanes[it].recommended }
        val closeFollowUp = nextStep != null && shouldIncludeNextStep(step, nextStep, speedKmh.toDouble())

        val optimalLaneIndices: Set<Int> = when {
            recIndices.size >= 2 && closeFollowUp && isLeftDirection(nextStep!!.maneuver) -> setOf(recIndices.first())
            recIndices.size >= 2 && closeFollowUp && isRightDirection(nextStep!!.maneuver) -> setOf(recIndices.last())
            else -> recIndices.toSet()
        }

        val exitOrdinalCue = if (step.maneuver != ManeuverKind.ROUNDABOUT) {
            when {
                step.adjacentExitsBefore == 1 -> if (isArabic) "خذ المخرج الثاني" else "Take 2nd exit"
                step.adjacentExitsBefore == 2 -> if (isArabic) "خذ المخرج الثالث" else "Take 3rd exit"
                step.adjacentExitsBefore >= 3 -> {
                    val n = step.adjacentExitsBefore + 1
                    if (isArabic) "خذ المخرج رقم $n" else "Take ${n}th exit"
                }
                step.adjacentExitsBefore == 0 && step.adjacentExitsAfter > 0 ->
                    if (isArabic) "خذ المخرج الأول" else "Take 1st exit"
                else -> ""
            }
        } else ""

        val splitFollowUpCue = if (isExitOrFork(step.maneuver) && closeFollowUp) {
            val base = when (nextStep!!.maneuver) {
                ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT ->
                    if (isArabic) "ثم الزم اليسار" else "Then keep left"
                ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT ->
                    if (isArabic) "ثم الزم اليمين" else "Then keep right"
                ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT ->
                    if (isArabic) "ثم انعطف يسارًا" else "Then turn left"
                ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT ->
                    if (isArabic) "ثم انعطف يمينًا" else "Then turn right"
                else -> ""
            }
            if (base.isNotEmpty()) {
                val target = HighwayExitHelper.resolveStepExitSignpost(nextStep)
                    .ifBlank { nextStep.street.trim() }
                    .takeIf { it.isNotEmpty() && it.length <= 24 }
                if (target != null) {
                    if (isArabic) "$base نحو $target" else "$base toward $target"
                } else base
            } else ""
        } else ""

        val isMultiExitComplex = exitOrdinalCue.isNotEmpty() || splitFollowUpCue.isNotEmpty()
        val lanePositionCue = computeLanePositionCue(
            lanes = lanes,
            recIndices = recIndices,
            optimalIndices = optimalLaneIndices,
            adjacentExitsBefore = step.adjacentExitsBefore,
            isMultiExitComplex = isMultiExitComplex,
            isArabic = isArabic
        )

        return MultiExitGuidance(
            lanes = lanes,
            optimalLaneIndices = optimalLaneIndices,
            lanePositionCue = lanePositionCue,
            exitOrdinalCue = exitOrdinalCue,
            splitFollowUpCue = splitFollowUpCue,
            isMultiExitComplex = isMultiExitComplex
        )
    }

    private fun computeLanePositionCue(
        lanes: List<LaneHint>,
        recIndices: List<Int>,
        optimalIndices: Set<Int>,
        adjacentExitsBefore: Int,
        isMultiExitComplex: Boolean,
        isArabic: Boolean
    ): String {
        val total = lanes.size
        if (total < 2 || optimalIndices.isEmpty() || optimalIndices.size == total) return ""
        val first = optimalIndices.minOrNull() ?: return ""
        val last = optimalIndices.maxOrNull() ?: return ""
        val count = optimalIndices.size
        val narrowedFromMultiple = recIndices.size >= 2 && count == 1

        if (count == 1) {
            if (narrowedFromMultiple && first == recIndices.first() && last < total - 1 && recIndices.last() == total - 1) {
                return if (isArabic) "المسار الأيمن الداخلي" else "Inner right lane"
            }
            if (narrowedFromMultiple && first == recIndices.last() && first > 0 && recIndices.first() == 0) {
                return if (isArabic) "المسار الأيسر الداخلي" else "Inner left lane"
            }
            return when {
                first == total - 1 -> {
                    if (total >= 3 && (adjacentExitsBefore > 0 || isMultiExitComplex)) {
                        if (isArabic) "أقصى اليمين" else "Far-right lane"
                    } else {
                        if (isArabic) "المسار الأيمن" else "Right lane"
                    }
                }
                first == 0 -> {
                    if (total >= 3 && (adjacentExitsBefore > 0 || isMultiExitComplex)) {
                        if (isArabic) "أقصى اليسار" else "Far-left lane"
                    } else {
                        if (isArabic) "المسار الأيسر" else "Left lane"
                    }
                }
                else -> if (isArabic) "المسار الأوسط" else "Middle lane"
            }
        }
        if (count == 2) {
            return when {
                last == total - 1 -> if (isArabic) "المسارين الأيمنين" else "2 right lanes"
                first == 0 -> if (isArabic) "المسارين الأيسرين" else "2 left lanes"
                else -> if (isArabic) "المسارين الأوسطين" else "2 middle lanes"
            }
        }
        return when {
            last == total - 1 -> if (isArabic) "$count مسارات يمينًا" else "$count right lanes"
            first == 0 -> if (isArabic) "$count مسارات يسارًا" else "$count left lanes"
            else -> ""
        }
    }
}
