package com.sahl.maps.car

import android.content.Context
import androidx.car.app.model.CarColor
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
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
import java.util.TimeZone

/**
 * Shared Car App Library model builders used by both [CarNavigationScreen]
 * and [SahlCarSession] (for Coolwalk dashboard & instrument cluster updates).
 */
internal object CarNavModelMapper {

    fun buildCarStep(context: Context, step: NavStep?): Step =
        buildCarStep(context.getString(R.string.car_navigate_title), step)

    internal fun buildCarStep(fallbackInstruction: String, step: NavStep?): Step {
        val maneuver = buildManeuver(step?.maneuver, step?.roundaboutExitNumber)
        val instruction = step?.instruction?.takeIf { it.isNotBlank() } ?: fallbackInstruction
        val builder = Step.Builder(instruction)
            .setManeuver(maneuver)
        if (!step?.street.isNullOrBlank()) {
            builder.setRoad(step!!.street)
        }
        step?.lanes?.forEach { hint ->
            if (hint.directions.isNotEmpty()) {
                val laneBuilder = Lane.Builder()
                hint.directions.forEach { dir ->
                    laneBuilder.addDirection(
                        LaneDirection.create(toCarLaneShape(dir), hint.recommended)
                    )
                }
                builder.addLane(laneBuilder.build())
            }
        }
        return builder.build()
    }

    fun buildManeuver(kind: ManeuverKind?, exitNum: Int?): Maneuver {
        val type = toCarManeuverType(kind)
        val mb = Maneuver.Builder(type)
        if (kind == ManeuverKind.ROUNDABOUT && exitNum != null && exitNum > 0) {
            mb.setRoundaboutExitNumber(exitNum)
        }
        return mb.build()
    }

    fun buildDestinationEstimate(st: NavState): TravelEstimate {
        val etaMs = System.currentTimeMillis() + st.remainingTimeSeconds.coerceAtLeast(0) * 1000L
        val tz = TimeZone.getDefault()
        val arrival = DateTimeWithZone.create(
            etaMs,
            tz.getOffset(etaMs) / 1000,
            tz.getDisplayName(false, TimeZone.SHORT)
        )
        val trafficColor = when {
            st.trafficDelaySeconds >= 300 -> CarColor.RED
            st.trafficDelaySeconds >= 120 -> CarColor.YELLOW
            else -> CarColor.GREEN
        }
        return TravelEstimate.Builder(toCarDistance(st.remainingDistanceMeters), arrival)
            .setRemainingTimeSeconds(st.remainingTimeSeconds.toLong().coerceAtLeast(0L))
            .setRemainingTimeColor(trafficColor)
            .build()
    }

    fun buildStepEstimate(st: NavState): TravelEstimate {
        val stepSec = (st.distanceToNextStepMeters / 12.0).toLong().coerceAtLeast(5L)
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
            Distance.create(m.toDouble(), Distance.UNIT_METERS)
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

    internal fun shouldIncludeNextStep(current: NavStep?, next: NavStep?): Boolean {
        if (current == null || next == null) return false
        if (next.maneuver == ManeuverKind.DEPART) return false
        val gapMeters = if (current.routeOffsetMeters >= 0 && next.routeOffsetMeters > current.routeOffsetMeters) {
            (next.routeOffsetMeters - current.routeOffsetMeters).toDouble()
        } else {
            com.sahl.maps.nav.GeoMath.distanceMeters(current.point, next.point)
        }
        return gapMeters in 1.0..NEXT_STEP_LOOKAHEAD_M.toDouble()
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
