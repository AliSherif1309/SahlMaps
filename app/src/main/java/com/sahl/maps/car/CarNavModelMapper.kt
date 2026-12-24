package com.sahl.maps.car

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.navigation.model.Lane
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import com.sahl.maps.R
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.ui.Formatters
import java.util.TimeZone

/**
 * Shared Car App Library model builders used by both [CarNavigationScreen]
 * and [SahlCarSession] (for Coolwalk dashboard & instrument cluster updates).
 */
internal object CarNavModelMapper {

    fun buildCarStep(context: Context, step: NavStep?): Step =
        buildCarStep(context.getString(R.string.car_navigate_title), step, context = context)

    internal const val LANE_GUIDANCE_VISIBILITY_M = 600

    /**
     * Resolves lane guidance for an Android Auto [Step]:
     * - Returns routing-provided lanes when present and within [LANE_GUIDANCE_VISIBILITY_M] (600 m),
     *   or when [distanceToStepMeters] is unspecified (`<= 0`).
     * - When the routing API omits lanes on an approaching turn or highway exit (`1..600 m`),
     *   safely infers crisp lane hints for clear directional turn/exit maneuvers.
     */
    internal fun resolveEffectiveLanes(
        step: NavStep?,
        distanceToStepMeters: Int
    ): List<com.sahl.maps.data.LaneHint> {
        if (step == null) return emptyList()
        val showLanes = distanceToStepMeters <= 0 || distanceToStepMeters <= LANE_GUIDANCE_VISIBILITY_M
        if (!showLanes) return emptyList()

        val explicit = step.lanes.filter { it.directions.isNotEmpty() }
        if (explicit.isNotEmpty()) return explicit

        if (distanceToStepMeters !in 1..LANE_GUIDANCE_VISIBILITY_M) return emptyList()
        return when (step.maneuver) {
            ManeuverKind.EXIT_RIGHT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            )
            ManeuverKind.EXIT_LEFT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
            )
            ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.LEFT), recommended = true),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.SLIGHT_RIGHT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            )
            ManeuverKind.SLIGHT_LEFT -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.SLIGHT_LEFT), recommended = true),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            ManeuverKind.UTURN -> listOf(
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.UTURN), recommended = true),
                com.sahl.maps.data.LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false)
            )
            else -> emptyList()
        }
    }

    internal fun buildCarStep(
        fallbackInstruction: String,
        step: NavStep?,
        context: Context? = null,
        distanceToStepMeters: Int = -1
    ): Step {
        val maneuver = buildManeuver(step?.maneuver, step?.roundaboutExitNumber, context)
        val instruction = step?.instruction?.takeIf { it.isNotBlank() } ?: fallbackInstruction
        val builder = Step.Builder(instruction)
            .setManeuver(maneuver)

        val isArabic = context?.resources?.configuration?.locales?.get(0)?.language?.equals("ar", ignoreCase = true)
            ?: com.sahl.maps.nav.HighwayExitHelper.inferArabicFromStep(step)
        val exitBadge = com.sahl.maps.nav.HighwayExitHelper.formatPhoneBadge(step, isArabic)
        val exitSignpost = com.sahl.maps.nav.HighwayExitHelper.resolveStepExitSignpost(step)

        val roadName = step?.street?.takeIf { it.isNotBlank() }
            ?: exitSignpost.takeIf { it.isNotBlank() }
        if (!roadName.isNullOrBlank()) {
            builder.setRoad(roadName)
        }

        if (!exitBadge.isNullOrBlank()) {
            val plainFallback = com.sahl.maps.nav.HighwayExitHelper.formatExitCueFallback(step, isArabic) ?: exitBadge
            val cueApplied = runCatching {
                val cue = CarExitShieldRenderer.buildExitCue(exitBadge, exitSignpost)
                builder.setCue(cue)
            }.isSuccess
            if (!cueApplied) {
                runCatching { builder.setCue(plainFallback) }
            }
        }

        // STRICT Car App Library Invariant: build both Lane list and LanesImage icon atomically
        // BEFORE mutating Step.Builder so addLane(...) and setLanesImage(...) are ALWAYS paired
        // or BOTH omitted safely on any error.
        val validLanes = resolveEffectiveLanes(step, distanceToStepMeters)
        if (validLanes.isNotEmpty()) {
            val laneBundle = runCatching {
                val lanesIcon = CarLaneGuidanceRenderer.buildLanesIcon(validLanes) ?: return@runCatching null
                val carLanes = validLanes.map { hint ->
                    val laneBuilder = Lane.Builder()
                    hint.directions.forEach { dir ->
                        laneBuilder.addDirection(
                            LaneDirection.create(toCarLaneShape(dir), hint.recommended)
                        )
                    }
                    laneBuilder.build()
                }
                if (carLanes.isEmpty()) null else (carLanes to lanesIcon)
            }.getOrNull()
            if (laneBundle != null) {
                val (carLanes, lanesIcon) = laneBundle
                carLanes.forEach { builder.addLane(it) }
                builder.setLanesImage(lanesIcon)
            }
        }
        return builder.build()
    }

    fun buildManeuver(
        kind: ManeuverKind?,
        exitNum: Int?,
        context: Context? = null,
        isClockwise: Boolean = false
    ): Maneuver {
        val hasExit = exitNum != null && exitNum > 0
        // Car App Library throws IllegalArgumentException if TYPE_ROUNDABOUT_ENTER_AND_EXIT_* lacks exit number
        val type = if (kind == ManeuverKind.ROUNDABOUT) {
            when {
                hasExit && isClockwise -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
                hasExit -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                isClockwise -> Maneuver.TYPE_ROUNDABOUT_ENTER_CW
                else -> Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
            }
        } else {
            toCarManeuverType(kind)
        }
        val mb = Maneuver.Builder(type)
        if (kind == ManeuverKind.ROUNDABOUT && hasExit) {
            mb.setRoundaboutExitNumber(exitNum!!)
        }
        if (context != null) {
            runCatching {
                mb.setIcon(CarIconCache.get(context, Formatters.maneuverIconRes(kind)))
            }
        }
        return mb.build()
    }

    fun buildDestinationEstimate(
        st: NavState,
        tripText: String? = null,
        context: Context? = null
    ): TravelEstimate {
        val etaMs = System.currentTimeMillis() + st.remainingTimeSeconds.coerceAtLeast(0) * 1000L
        val tz = TimeZone.getDefault()
        val arrival = DateTimeWithZone.create(
            etaMs,
            tz.getOffset(etaMs) / 1000,
            tz.getDisplayName(false, TimeZone.SHORT)
        )
        val severity = Formatters.trafficEtaSeverity(
            delaySeconds = st.trafficDelaySeconds,
            route = st.route,
            traversedPointIndex = st.traversedPointIndex
        )
        val trafficColor = when (severity) {
            Formatters.TrafficEtaSeverity.HEAVY -> CarColor.RED
            Formatters.TrafficEtaSeverity.MODERATE -> CarColor.YELLOW
            Formatters.TrafficEtaSeverity.CLEAR -> CarColor.GREEN
        }
        val resolvedTripText = buildDestinationTripText(st, tripText, context, severity)
        return TravelEstimate.Builder(toCarDistance(st.remainingDistanceMeters), arrival)
            .setRemainingTimeSeconds(st.remainingTimeSeconds.toLong().coerceAtLeast(0L))
            .setRemainingTimeColor(trafficColor)
            .setRemainingDistanceColor(CarColor.PRIMARY)
            .apply {
                if (resolvedTripText != null) {
                    setTripText(resolvedTripText)
                }
            }
            .build()
    }

    internal fun buildDestinationTripText(
        st: NavState,
        prayerHint: String?,
        context: Context?,
        severity: Formatters.TrafficEtaSeverity
    ): CarText? {
        val delayToken = if (context != null) {
            Formatters.formatShortTrafficDelay(context, st.trafficDelaySeconds)
        } else null
        val cleanHint = prayerHint?.trim()?.takeIf { it.isNotEmpty() }
        if (delayToken == null) {
            return cleanHint?.let { CarText.create(it) }
        }
        val fullText = if (cleanHint != null) "$delayToken · $cleanHint" else delayToken
        val delayColor = if (severity == Formatters.TrafficEtaSeverity.HEAVY) CarColor.RED else CarColor.YELLOW
        val spannable = SpannableString(fullText).apply {
            setSpan(
                ForegroundCarColorSpan.create(delayColor),
                0,
                delayToken.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return CarText.create(spannable)
    }

    fun buildStepEstimate(st: NavState): TravelEstimate {
        val route = st.route
        val curStep = st.currentStep
        val stepSec = if (route != null && curStep != null && curStep.routeOffsetSeconds > 0 && route.travelTimeSeconds > 0) {
            val elapsedSec = (route.travelTimeSeconds - st.remainingTimeSeconds).coerceAtLeast(0)
            (curStep.routeOffsetSeconds - elapsedSec).toLong().coerceAtLeast(5L)
        } else {
            val speedMps = (st.speedKmh / 3.6).coerceIn(8.0, 34.0)
            (st.distanceToNextStepMeters / speedMps).toLong().coerceAtLeast(5L)
        }
        val etaMs = System.currentTimeMillis() + stepSec * 1000L
        val tz = TimeZone.getDefault()
        val arrival = DateTimeWithZone.create(
            etaMs,
            tz.getOffset(etaMs) / 1000,
            tz.getDisplayName(false, TimeZone.SHORT)
        )
        return TravelEstimate.Builder(toCarDistance(st.distanceToNextStepMeters), arrival)
            .setRemainingTimeSeconds(stepSec)
            .build()
    }

    fun toCarDistance(meters: Int): Distance {
        val m = meters.coerceAtLeast(0)
        return if (m < 1000) {
            val rounded = when {
                m >= 200 -> ((m + 25) / 50) * 50
                m >= 20 -> ((m + 5) / 10) * 10
                else -> m
            }
            Distance.create(rounded.toDouble(), Distance.UNIT_METERS)
        } else {
            Distance.create(m / 1000.0, Distance.UNIT_KILOMETERS_P1)
        }
    }

    private fun toCarLaneShape(arrow: LaneArrow): Int = when (arrow) {
        LaneArrow.STRAIGHT -> LaneDirection.SHAPE_STRAIGHT
        LaneArrow.LEFT -> LaneDirection.SHAPE_NORMAL_LEFT
        LaneArrow.RIGHT -> LaneDirection.SHAPE_NORMAL_RIGHT
        LaneArrow.SLIGHT_LEFT -> LaneDirection.SHAPE_SLIGHT_LEFT
        LaneArrow.SLIGHT_RIGHT -> LaneDirection.SHAPE_SLIGHT_RIGHT
        LaneArrow.UTURN -> LaneDirection.SHAPE_U_TURN_LEFT
    }

    internal const val NEXT_STEP_LOOKAHEAD_M = 250

    internal fun shouldIncludeNextStep(
        current: NavStep?,
        next: NavStep?,
        speedKmh: Int = 0
    ): Boolean {
        if (current == null || next == null) return false
        if (next.maneuver == ManeuverKind.DEPART) return false
        val lookahead = if (speedKmh >= 80) 450.0 else NEXT_STEP_LOOKAHEAD_M.toDouble()
        val gapMeters = if (current.routeOffsetMeters >= 0 && next.routeOffsetMeters > current.routeOffsetMeters) {
            (next.routeOffsetMeters - current.routeOffsetMeters).toDouble()
        } else {
            com.sahl.maps.nav.GeoMath.distanceMeters(current.point, next.point)
        }
        return gapMeters in 1.0..lookahead
    }

    internal fun toCarManeuverType(kind: ManeuverKind?): Int = when (kind) {
        ManeuverKind.TURN_LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
        ManeuverKind.TURN_RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        ManeuverKind.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        ManeuverKind.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        ManeuverKind.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
        ManeuverKind.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
        ManeuverKind.UTURN -> Maneuver.TYPE_U_TURN_LEFT
        ManeuverKind.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        ManeuverKind.EXIT_RIGHT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
        ManeuverKind.EXIT_LEFT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT
        ManeuverKind.ARRIVE -> Maneuver.TYPE_DESTINATION
        ManeuverKind.DEPART -> Maneuver.TYPE_DEPART
        else -> Maneuver.TYPE_STRAIGHT
    }
}
