package com.sahl.maps.nav

import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.MapRouteRenderer

/**
 * Per-frame driving camera target consumed by [com.sahl.maps.ui.ChoreographerNavLoop].
 *
 * @property lookAheadMeters optional camera-anchor look-ahead override (meters ahead of the puck);
 *   `null` keeps the loop's default speed-based look-ahead.
 * @property zoomTauSec exponential damping time constant used when easing toward [zoom].
 */
data class NavCameraTarget(
    val zoom: Double,
    val pitch: Double,
    val lookAheadMeters: Double? = null,
    val zoomTauSec: Double = 0.65
)

fun interface NavCameraTargetProvider {
    fun target(
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): NavCameraTarget
}

/**
 * Android Auto maneuver-distance camera framing with hysteresis bands:
 *
 * - [Band.FAR] (next maneuver > 1.5 km): gently zooms out (and adds a touch of tilt) so the
 *   upcoming corridor and distant turn stay visible.
 * - [Band.CRUISE] (≈400 m – 1.5 km): balanced speed-adaptive cruising zoom.
 * - [Band.NEAR] (< 350 m turn, < 450 m roundabout): progressively zooms in, flattens the tilt and
 *   slides the camera anchor toward the junction so the whole intersection sits in the
 *   upper-middle viewport instead of being clipped at the top edge.
 *
 * Band edges use separate enter/exit thresholds so GPS distance noise never flips bands, and every
 * band's target is continuous at its exit edge so transitions are smooth (zero jitter).
 */
object ManeuverZoomPolicy {

    enum class Band { FAR, CRUISE, NEAR }

    const val FAR_ENTER_M = 1_500
    const val FAR_EXIT_M = 1_350
    const val FAR_RAMP_M = 500.0
    const val NEAR_ENTER_M = 350
    const val NEAR_EXIT_M = 430
    const val ROUNDABOUT_NEAR_ENTER_M = 450
    const val ROUNDABOUT_NEAR_EXIT_M = 530

    const val FAR_ZOOM_OUT = 0.8
    const val FAR_PITCH_BOOST = 2.0
    const val NEAR_ZOOM_IN = 1.15
    const val ROUNDABOUT_NEAR_ZOOM_IN = 1.35
    const val NEAR_TARGET_PITCH = 41.0
    const val ROUNDABOUT_NEAR_TARGET_PITCH = 38.0
    const val MIN_ZOOM = 14.6
    const val MAX_ZOOM = 18.6
    const val MAX_PITCH = 60.0

    const val CRUISE_ZOOM_TAU_SEC = 1.2
    const val NEAR_ZOOM_TAU_SEC = 0.7

    /** Fraction of the remaining junction distance the camera anchor slides forward by at full NEAR focus. */
    const val NEAR_ANCHOR_FRACTION = 0.42
    const val NEAR_ANCHOR_MIN_M = 12.0
    const val NEAR_ANCHOR_MAX_M = 72.0

    internal fun isJunctionManeuver(maneuver: ManeuverKind?): Boolean =
        maneuver != null && maneuver != ManeuverKind.STRAIGHT && maneuver != ManeuverKind.DEPART

    private fun nearEnter(maneuver: ManeuverKind?): Int =
        if (maneuver == ManeuverKind.ROUNDABOUT) ROUNDABOUT_NEAR_ENTER_M else NEAR_ENTER_M

    private fun nearExit(maneuver: ManeuverKind?): Int =
        if (maneuver == ManeuverKind.ROUNDABOUT) ROUNDABOUT_NEAR_EXIT_M else NEAR_EXIT_M

    private fun isValidDistance(d: Int): Boolean = d in 1 until Int.MAX_VALUE

    /**
     * Hysteresis band classification. [previous] = `null` performs a fresh classification.
     */
    fun classifyBand(previous: Band?, distanceToNextStepMeters: Int, upcomingManeuver: ManeuverKind?): Band {
        val d = distanceToNextStepMeters
        if (!isValidDistance(d)) {
            // No usable step distance (arrival / reroute gap): hold NEAR so the junction framing
            // never snaps out while passing through the maneuver point, otherwise cruise.
            return if (previous == Band.NEAR && d == 0) Band.NEAR else Band.CRUISE
        }
        val junction = isJunctionManeuver(upcomingManeuver)
        return when (previous) {
            Band.FAR -> when {
                d >= FAR_EXIT_M -> Band.FAR
                junction && d < nearEnter(upcomingManeuver) -> Band.NEAR
                else -> Band.CRUISE
            }
            Band.NEAR -> when {
                !junction -> if (d > FAR_ENTER_M) Band.FAR else Band.CRUISE
                d <= nearExit(upcomingManeuver) -> Band.NEAR
                d > FAR_ENTER_M -> Band.FAR
                else -> Band.CRUISE
            }
            Band.CRUISE, null -> when {
                d > FAR_ENTER_M -> Band.FAR
                junction && d < nearEnter(upcomingManeuver) -> Band.NEAR
                else -> Band.CRUISE
            }
        }
    }

    /** Default speed-based camera look-ahead (meters) shared with the phone/car nav loop. */
    fun defaultLookAheadMeters(speedKmh: Float): Double {
        val s = (speedKmh.takeIf { it.isFinite() } ?: 0f).coerceAtLeast(0f)
        return (18.0 + s * 0.35).coerceIn(18.0, 56.0)
    }

    private fun smoothstep(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    /** Continuous NEAR focus `0..1` (0 at the band exit edge, 1 at the junction). */
    internal fun nearFocus(distanceToNextStepMeters: Int, upcomingManeuver: ManeuverKind?): Double {
        val enter = nearEnter(upcomingManeuver).toDouble()
        val d = distanceToNextStepMeters.coerceAtLeast(0).toDouble()
        return smoothstep((enter - d) / enter)
    }

    /** Continuous FAR weight `0..1` (0 at the band exit edge, ramps to 1 over [FAR_RAMP_M]). */
    internal fun farWeight(distanceToNextStepMeters: Int): Double {
        val d = distanceToNextStepMeters.toDouble()
        return smoothstep((d - FAR_EXIT_M) / FAR_RAMP_M)
    }

    /** Pure camera target for [band]; base zoom/pitch follow [MapRouteRenderer.navAdaptiveCamera]. */
    fun target(
        band: Band,
        speedKmh: Float,
        distanceToNextStepMeters: Int,
        upcomingManeuver: ManeuverKind?
    ): NavCameraTarget {
        val safeSpeed = speedKmh.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        val (baseZoom, basePitch) = MapRouteRenderer.navAdaptiveCamera(safeSpeed)
        return when (band) {
            Band.FAR -> {
                val w = farWeight(distanceToNextStepMeters)
                NavCameraTarget(
                    zoom = (baseZoom - FAR_ZOOM_OUT * w).coerceIn(MIN_ZOOM, MAX_ZOOM),
                    pitch = (basePitch + FAR_PITCH_BOOST * w).coerceAtMost(MAX_PITCH),
                    lookAheadMeters = null,
                    zoomTauSec = CRUISE_ZOOM_TAU_SEC
                )
            }
            Band.CRUISE -> NavCameraTarget(
                zoom = baseZoom.coerceIn(MIN_ZOOM, MAX_ZOOM),
                pitch = basePitch.coerceAtMost(MAX_PITCH),
                lookAheadMeters = null,
                zoomTauSec = CRUISE_ZOOM_TAU_SEC
            )
            Band.NEAR -> {
                val isRoundabout = upcomingManeuver == ManeuverKind.ROUNDABOUT
                val focus = nearFocus(distanceToNextStepMeters, upcomingManeuver)
                val zoomIn = if (isRoundabout) ROUNDABOUT_NEAR_ZOOM_IN else NEAR_ZOOM_IN
                val nearPitch = if (isRoundabout) ROUNDABOUT_NEAR_TARGET_PITCH else NEAR_TARGET_PITCH
                val pitch = if (basePitch > nearPitch) basePitch + (nearPitch - basePitch) * focus else basePitch
                val defaultLook = defaultLookAheadMeters(safeSpeed)
                val anchor = (distanceToNextStepMeters.coerceAtLeast(0) * NEAR_ANCHOR_FRACTION)
                    .coerceIn(NEAR_ANCHOR_MIN_M, NEAR_ANCHOR_MAX_M)
                NavCameraTarget(
                    zoom = (baseZoom + zoomIn * focus).coerceIn(MIN_ZOOM, MAX_ZOOM),
                    pitch = pitch,
                    lookAheadMeters = defaultLook + (anchor - defaultLook) * focus,
                    zoomTauSec = NEAR_ZOOM_TAU_SEC
                )
            }
        }
    }

    /**
     * Stateful per-surface controller that keeps the hysteresis band between frames.
     */
    class Controller : NavCameraTargetProvider {
        var band: Band? = null
            private set

        fun reset() {
            band = null
        }

        override fun target(
            speedKmh: Float,
            distanceToNextStepMeters: Int,
            upcomingManeuver: ManeuverKind?
        ): NavCameraTarget {
            val next = classifyBand(band, distanceToNextStepMeters, upcomingManeuver)
            band = next
            return target(next, speedKmh, distanceToNextStepMeters, upcomingManeuver)
        }
    }
}
