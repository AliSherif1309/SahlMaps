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
    val zoomTauSec: Double = 0.65,
    val pitchTauSec: Double = 0.55,
    val zoomDeadband: Double = MapRouteRenderer.AUTO_ZOOM_DEADBAND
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
    const val NEAR_ZOOM_IN = 0.75
    const val ROUNDABOUT_NEAR_ZOOM_IN = 0.95
    const val APPROACH_BIRDSEYE_START_M = 240
    const val APPROACH_BIRDSEYE_RAMP_START_M = 210
    const val APPROACH_BIRDSEYE_FULL_M = 110
    const val APPROACH_BIRDSEYE_MIN_ZOOM = 16.8
    const val APPROACH_BIRDSEYE_MAX_ZOOM = 17.4
    const val POST_TURN_HOLD_M = 25.0
    const val POST_TURN_TRIGGER_MAX_M = 55
    const val POST_TURN_MAX_HOLD_MS = 6_000L
    const val NEAR_TARGET_PITCH = 24.0
    const val ROUNDABOUT_NEAR_TARGET_PITCH = 22.0
    const val MIN_ZOOM = 14.6
    const val MAX_ZOOM = 18.6
    const val MAX_PITCH = 60.0

    const val CRUISE_ZOOM_TAU_SEC = 1.2
    const val NEAR_ZOOM_TAU_SEC = 1.05
    const val CRUISE_PITCH_TAU_SEC = 1.0
    const val NEAR_PITCH_TAU_SEC = 0.9

    /** Smooth ~1.2s ease duration when transitioning between FAR / CRUISE / NEAR bands. */
    const val BAND_TRANSITION_DURATION_MS = 1_200L
    const val BAND_TRANSITION_TRACK_TAU_SEC = 0.25

    /** Minimum fraction of safe viewport height the puck must stay above the AA media/dock bar (~20%). */
    const val MIN_PUCK_BOTTOM_FRACTION = 0.20
    const val PERSPECTIVE_LOWER_HALF_FACTOR = 1.25
    private const val EARTH_METERS_PER_512DP_AT_ZOOM0 = 78_271.516964

    data class ViewportSafeBottomSpec(
        val maxPuckOffsetPx: Double,
        val density: Float,
        val latitudeDeg: Double = 25.0
    )

    /**
     * Conservative vertical pixels-per-meter behind the camera center (lower half of a tilted
     * 512dp-tile MapLibre viewport), used to keep the puck strictly inside the safe bottom margin.
     */
    fun verticalPixelsPerMeterBehindCenter(
        zoom: Double,
        pitchDeg: Double,
        latitudeDeg: Double,
        density: Float
    ): Double {
        if (!zoom.isFinite() || !pitchDeg.isFinite() || !density.isFinite() || density <= 0f) return 0.0
        val safeLat = (latitudeDeg.takeIf { it.isFinite() } ?: 25.0).coerceIn(-85.0, 85.0)
        val cosLat = kotlin.math.cos(Math.toRadians(safeLat)).coerceAtLeast(0.1)
        val metersPerDp = (EARTH_METERS_PER_512DP_AT_ZOOM0 * cosLat) / Math.pow(2.0, zoom)
        if (!metersPerDp.isFinite() || metersPerDp <= 1e-6) return 0.0
        val safePitch = pitchDeg.coerceIn(0.0, 75.0)
        val cosPitch = kotlin.math.cos(Math.toRadians(safePitch)).coerceAtLeast(0.35)
        return (density.toDouble() / metersPerDp) * cosPitch * PERSPECTIVE_LOWER_HALF_FACTOR
    }

    /**
     * Clamps forward camera look-ahead so the projected navigation puck NEVER drops below
     * [maxPuckOffsetPx] beneath the camera center (preserving >= 30% safe viewport height
     * above the Android Auto media/dock bar even during tight NEAR maneuver zoom-in).
     */
    fun clampLookAheadForSafeBottom(
        desiredLookAheadMeters: Double,
        zoom: Double,
        pitchDeg: Double,
        latitudeDeg: Double,
        maxPuckOffsetPx: Double,
        density: Float
    ): Double {
        val safeDesired = desiredLookAheadMeters.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        if (!maxPuckOffsetPx.isFinite() || maxPuckOffsetPx <= 0.0) return 0.0
        val pxPerMeter = verticalPixelsPerMeterBehindCenter(zoom, pitchDeg, latitudeDeg, density)
        if (pxPerMeter <= 1e-6) return safeDesired
        val maxSafeMeters = (maxPuckOffsetPx / pxPerMeter).coerceAtLeast(0.0)
        return minOf(safeDesired, maxSafeMeters)
    }

    /** Fraction of the remaining junction distance the camera anchor slides forward by at full NEAR focus. */
    const val NEAR_ANCHOR_FRACTION = 0.42
    const val NEAR_ANCHOR_MIN_M = 12.0
    const val NEAR_ANCHOR_MAX_M = 95.0

    /** Distance threshold (< 500 m) inside which Android Auto actively frames upcoming turns in view. */
    const val TURN_IN_VIEW_MAX_M = 500
    const val TURN_APPROACH_PITCH_FLOOR = 47.0
    const val TURN_APPROACH_ZOOM_CAP = 16.45
    const val ARRIVAL_APPROACH_START_M = 150
    const val ARRIVAL_APPROACH_ZOOM = 17.7
    const val ARRIVAL_APPROACH_PITCH = 32.0
    const val ARRIVAL_APPROACH_LOOK_AHEAD_M = 18.0

    internal fun isJunctionManeuver(maneuver: ManeuverKind?): Boolean =
        maneuver != null &&
            maneuver != ManeuverKind.STRAIGHT &&
            maneuver != ManeuverKind.DEPART &&
            maneuver != ManeuverKind.ARRIVE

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

    /**
     * Bird's-eye approach-turn focus `0..1`:
     * - `> 240m`: `0.0` (normal 3D cruise tilt/zoom)
     * - `240m -> 110m`: smooth predictable ramp `0.0 -> 1.0` (top-down ~22–24° pitch, 16.8–17.4 zoom)
     * - `<= 110m`: holds `1.0` cleanly through the intersection
     */
    internal fun birdseyeFocus(distanceToNextStepMeters: Int): Double {
        val d = distanceToNextStepMeters.coerceAtLeast(0)
        return when {
            d > APPROACH_BIRDSEYE_START_M -> 0.0
            d > APPROACH_BIRDSEYE_FULL_M -> {
                val span = (APPROACH_BIRDSEYE_START_M - APPROACH_BIRDSEYE_FULL_M).toDouble()
                smoothstep((APPROACH_BIRDSEYE_START_M - d) / span)
            }
            else -> 1.0
        }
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
                    zoomTauSec = CRUISE_ZOOM_TAU_SEC,
                    pitchTauSec = CRUISE_PITCH_TAU_SEC
                )
            }
            Band.CRUISE -> {
                if (upcomingManeuver == ManeuverKind.ARRIVE && distanceToNextStepMeters in 1..ARRIVAL_APPROACH_START_M) {
                    val arriveW = smoothstep(
                        (ARRIVAL_APPROACH_START_M - distanceToNextStepMeters).toDouble() / ARRIVAL_APPROACH_START_M.toDouble()
                    )
                    val targetZoom = (baseZoom + (ARRIVAL_APPROACH_ZOOM - baseZoom) * arriveW)
                        .coerceIn(MIN_ZOOM, MAX_ZOOM)
                    val targetPitch = (basePitch + (ARRIVAL_APPROACH_PITCH - basePitch) * arriveW)
                        .coerceAtMost(MAX_PITCH)
                    val defaultLook = defaultLookAheadMeters(safeSpeed)
                    val targetLook = defaultLook + (ARRIVAL_APPROACH_LOOK_AHEAD_M - defaultLook) * arriveW
                    NavCameraTarget(
                        zoom = targetZoom,
                        pitch = targetPitch,
                        lookAheadMeters = targetLook,
                        zoomTauSec = NEAR_ZOOM_TAU_SEC,
                        pitchTauSec = NEAR_PITCH_TAU_SEC
                    )
                } else if (isJunctionManeuver(upcomingManeuver) && distanceToNextStepMeters in 1..TURN_IN_VIEW_MAX_M) {
                    // Within < 500 m of an upcoming turn, gently flatten tilt, bound zoom, and slide
                    // camera look-ahead forward so the turn corner sits comfortably inside the visible
                    // upper-center of the Android Auto viewport instead of clipping at the top edge.
                    val enter = nearEnter(upcomingManeuver)
                    val span = (TURN_IN_VIEW_MAX_M - enter).toDouble().coerceAtLeast(1.0)
                    val approachW = smoothstep((TURN_IN_VIEW_MAX_M - distanceToNextStepMeters) / span)
                    val framedZoom = if (baseZoom > TURN_APPROACH_ZOOM_CAP) {
                        baseZoom + (TURN_APPROACH_ZOOM_CAP - baseZoom) * (approachW * 0.65)
                    } else {
                        baseZoom
                    }
                    val framedPitch = if (basePitch > TURN_APPROACH_PITCH_FLOOR) {
                        basePitch + (TURN_APPROACH_PITCH_FLOOR - basePitch) * (approachW * 0.75)
                    } else {
                        basePitch
                    }
                    val defaultLook = defaultLookAheadMeters(safeSpeed)
                    val desiredAnchor = (distanceToNextStepMeters * NEAR_ANCHOR_FRACTION)
                        .coerceIn(defaultLook, NEAR_ANCHOR_MAX_M)
                    val framedLookAhead = defaultLook + (desiredAnchor - defaultLook) * approachW
                    NavCameraTarget(
                        zoom = framedZoom.coerceIn(MIN_ZOOM, MAX_ZOOM),
                        pitch = framedPitch.coerceAtMost(MAX_PITCH),
                        lookAheadMeters = framedLookAhead,
                        zoomTauSec = CRUISE_ZOOM_TAU_SEC,
                        pitchTauSec = CRUISE_PITCH_TAU_SEC
                    )
                } else {
                    NavCameraTarget(
                        zoom = baseZoom.coerceIn(MIN_ZOOM, MAX_ZOOM),
                        pitch = basePitch.coerceAtMost(MAX_PITCH),
                        lookAheadMeters = null,
                        zoomTauSec = CRUISE_ZOOM_TAU_SEC,
                        pitchTauSec = CRUISE_PITCH_TAU_SEC
                    )
                }
            }
            Band.NEAR -> {
                val isRoundabout = upcomingManeuver == ManeuverKind.ROUNDABOUT
                val enter = nearEnter(upcomingManeuver)
                val focus = nearFocus(distanceToNextStepMeters, upcomingManeuver)
                val birdsEye = birdseyeFocus(distanceToNextStepMeters)
                val zoomIn = if (isRoundabout) ROUNDABOUT_NEAR_ZOOM_IN else NEAR_ZOOM_IN
                val nearPitch = if (isRoundabout) ROUNDABOUT_NEAR_TARGET_PITCH else NEAR_TARGET_PITCH
                // Strictly C0-continuous with Band.CRUISE exit values at d = nearEnter(maneuver)
                val cruiseExitZoom = if (baseZoom > TURN_APPROACH_ZOOM_CAP) {
                    baseZoom + (TURN_APPROACH_ZOOM_CAP - baseZoom) * 0.65
                } else {
                    baseZoom
                }
                val cruiseExitPitch = if (basePitch > TURN_APPROACH_PITCH_FLOOR) {
                    basePitch + (TURN_APPROACH_PITCH_FLOOR - basePitch) * 0.75
                } else {
                    basePitch
                }
                val targetNearPitch = minOf(cruiseExitPitch, nearPitch)
                val effectivePitchFocus = maxOf(birdsEye, focus * 0.25)
                val pitch = cruiseExitPitch + (targetNearPitch - cruiseExitPitch) * effectivePitchFocus
                val birdsEyeZoomTarget = maxOf(
                    cruiseExitZoom,
                    (baseZoom + zoomIn).coerceIn(APPROACH_BIRDSEYE_MIN_ZOOM, APPROACH_BIRDSEYE_MAX_ZOOM)
                )
                val preApproachZoom = cruiseExitZoom +
                    (maxOf(cruiseExitZoom, baseZoom + 0.45) - cruiseExitZoom) * focus
                val zoom = (preApproachZoom + (birdsEyeZoomTarget - preApproachZoom) * birdsEye)
                    .coerceIn(MIN_ZOOM, MAX_ZOOM)
                val defaultLook = defaultLookAheadMeters(safeSpeed)
                val cruiseExitLook = (enter * NEAR_ANCHOR_FRACTION)
                    .coerceIn(defaultLook, NEAR_ANCHOR_MAX_M)
                val anchor = (distanceToNextStepMeters.coerceAtLeast(0) * NEAR_ANCHOR_FRACTION)
                    .coerceIn(NEAR_ANCHOR_MIN_M, NEAR_ANCHOR_MAX_M)
                val lookAhead = cruiseExitLook + (anchor - cruiseExitLook) * maxOf(focus, birdsEye)
                NavCameraTarget(
                    zoom = zoom,
                    pitch = pitch,
                    lookAheadMeters = lookAhead,
                    zoomTauSec = NEAR_ZOOM_TAU_SEC,
                    pitchTauSec = NEAR_PITCH_TAU_SEC
                )
            }
        }
    }

    private fun defaultClockMs(): Long = runCatching {
        android.os.SystemClock.elapsedRealtime()
    }.getOrElse {
        System.nanoTime() / 1_000_000L
    }

    /**
     * Stateful per-surface controller that:
     * - Maintains hysteresis band classification between frames
     * - Smoothly eases zoom & tilt transitions across FAR / CRUISE / NEAR band changes over ~1.2s
     * - Enforces the Android Auto safe-bottom look-ahead clamp so the puck never sinks below 30%
     */
    class Controller(
        private val clockMs: () -> Long = { defaultClockMs() }
    ) : NavCameraTargetProvider {
        var band: Band? = null
            private set

        @Volatile
        private var viewportSpec: ViewportSafeBottomSpec? = null
        private var lastEmittedZoom: Double? = null
        private var lastEmittedPitch: Double? = null
        private var lastEmittedLookAhead: Double? = null
        private var transitionStartMs: Long = 0L
        private var transitionFromZoom: Double = 0.0
        private var transitionFromPitch: Double = 0.0
        private var transitionFromLookAhead: Double = 0.0
        private var transitionActive: Boolean = false
        private var lastJunctionDistanceM: Int? = null
        private var postTurnHoldRemainingM: Double = 0.0
        private var postTurnHoldStartedMs: Long = 0L
        private var postTurnHoldZoom: Double = 0.0
        private var postTurnHoldPitch: Double = 0.0
        private var lastTargetAtMs: Long = 0L

        fun updateViewport(maxPuckOffsetPx: Double, density: Float, latitudeDeg: Double? = null) {
            if (!maxPuckOffsetPx.isFinite() || !density.isFinite() || density <= 0f) return
            val lat = latitudeDeg?.takeIf { it.isFinite() } ?: viewportSpec?.latitudeDeg ?: 25.0
            viewportSpec = ViewportSafeBottomSpec(
                maxPuckOffsetPx = maxPuckOffsetPx.coerceAtLeast(0.0),
                density = density,
                latitudeDeg = lat
            )
        }

        fun updateLatitude(latitudeDeg: Double) {
            if (!latitudeDeg.isFinite()) return
            val cur = viewportSpec ?: return
            viewportSpec = cur.copy(latitudeDeg = latitudeDeg)
        }

        fun reset() {
            band = null
            lastEmittedZoom = null
            lastEmittedPitch = null
            lastEmittedLookAhead = null
            transitionStartMs = 0L
            transitionFromLookAhead = 0.0
            transitionActive = false
            lastJunctionDistanceM = null
            postTurnHoldRemainingM = 0.0
            postTurnHoldStartedMs = 0L
            lastTargetAtMs = 0L
        }

        fun targetAt(
            speedKmh: Float,
            distanceToNextStepMeters: Int,
            upcomingManeuver: ManeuverKind?,
            nowMs: Long
        ): NavCameraTarget {
            val dtSec = if (lastTargetAtMs > 0L) ((nowMs - lastTargetAtMs).coerceAtLeast(0L) / 1000.0).coerceAtMost(2.0) else 0.0
            lastTargetAtMs = nowMs

            val prev = band
            val next = classifyBand(prev, distanceToNextStepMeters, upcomingManeuver)
            band = next
            val raw = target(next, speedKmh, distanceToNextStepMeters, upcomingManeuver)

            val isJunction = isJunctionManeuver(upcomingManeuver)
            val prevJunctionDist = lastJunctionDistanceM
            val stepAdvancedAfterTurn = prev == Band.NEAR &&
                prevJunctionDist != null &&
                prevJunctionDist <= POST_TURN_TRIGGER_MAX_M &&
                (!isJunction || distanceToNextStepMeters > prevJunctionDist + 40)
            if (stepAdvancedAfterTurn && lastEmittedPitch != null && lastEmittedPitch!! <= 32.0) {
                postTurnHoldRemainingM = POST_TURN_HOLD_M
                postTurnHoldStartedMs = nowMs
                postTurnHoldZoom = lastEmittedZoom ?: raw.zoom
                postTurnHoldPitch = lastEmittedPitch ?: raw.pitch
                transitionActive = false
            }
            lastJunctionDistanceM = if (isJunction && distanceToNextStepMeters in 0..APPROACH_BIRDSEYE_START_M) {
                distanceToNextStepMeters
            } else {
                null
            }

            if (postTurnHoldRemainingM > 0.0) {
                val safeSpeedMps = ((speedKmh.takeIf { it.isFinite() } ?: 0f).coerceAtLeast(0f) / 3.6).coerceAtLeast(2.0)
                postTurnHoldRemainingM = (postTurnHoldRemainingM - safeSpeedMps * dtSec).coerceAtLeast(0.0)
                val holdTimedOut = (nowMs - postTurnHoldStartedMs).coerceAtLeast(0L) >= POST_TURN_MAX_HOLD_MS
                if (postTurnHoldRemainingM > 0.0 && !holdTimedOut && !(isJunction && distanceToNextStepMeters in 1..APPROACH_BIRDSEYE_FULL_M)) {
                    lastEmittedZoom = postTurnHoldZoom
                    lastEmittedPitch = postTurnHoldPitch
                    val spec = viewportSpec
                    val finalLookAhead = if (spec != null) {
                        val desiredLook = raw.lookAheadMeters ?: defaultLookAheadMeters(speedKmh)
                        clampLookAheadForSafeBottom(
                            desiredLookAheadMeters = desiredLook,
                            zoom = postTurnHoldZoom,
                            pitchDeg = postTurnHoldPitch,
                            latitudeDeg = spec.latitudeDeg,
                            maxPuckOffsetPx = spec.maxPuckOffsetPx,
                            density = spec.density
                        )
                    } else {
                        raw.lookAheadMeters
                    }
                    return NavCameraTarget(
                        zoom = postTurnHoldZoom,
                        pitch = postTurnHoldPitch,
                        lookAheadMeters = finalLookAhead,
                        zoomTauSec = NEAR_ZOOM_TAU_SEC,
                        pitchTauSec = NEAR_PITCH_TAU_SEC,
                        zoomDeadband = 0.0
                    )
                } else {
                    postTurnHoldRemainingM = 0.0
                    transitionFromZoom = postTurnHoldZoom
                    transitionFromPitch = postTurnHoldPitch
                    transitionFromLookAhead = lastEmittedLookAhead ?: (raw.lookAheadMeters ?: defaultLookAheadMeters(speedKmh))
                    transitionStartMs = nowMs
                    transitionActive = true
                }
            }

            val rawDesiredLook = raw.lookAheadMeters ?: defaultLookAheadMeters(speedKmh)
            if (prev != null && next != prev) {
                transitionFromZoom = lastEmittedZoom ?: raw.zoom
                transitionFromPitch = lastEmittedPitch ?: raw.pitch
                transitionFromLookAhead = lastEmittedLookAhead ?: rawDesiredLook
                transitionStartMs = nowMs
                transitionActive = true
            }

            val outZoom: Double
            val outPitch: Double
            val outLookAhead: Double?
            val outZoomTau: Double
            val outPitchTau: Double
            val outDeadband: Double
            if (transitionActive) {
                val elapsed = (nowMs - transitionStartMs).coerceAtLeast(0L)
                if (elapsed < BAND_TRANSITION_DURATION_MS) {
                    val ease = smoothstep(elapsed.toDouble() / BAND_TRANSITION_DURATION_MS.toDouble())
                    outZoom = (transitionFromZoom + (raw.zoom - transitionFromZoom) * ease)
                        .coerceIn(MIN_ZOOM, MAX_ZOOM)
                    outPitch = (transitionFromPitch + (raw.pitch - transitionFromPitch) * ease)
                        .coerceAtMost(MAX_PITCH)
                    outLookAhead = transitionFromLookAhead + (rawDesiredLook - transitionFromLookAhead) * ease
                    outZoomTau = BAND_TRANSITION_TRACK_TAU_SEC
                    outPitchTau = BAND_TRANSITION_TRACK_TAU_SEC
                    outDeadband = 0.0
                } else {
                    transitionActive = false
                    outZoom = raw.zoom
                    outPitch = raw.pitch
                    outLookAhead = raw.lookAheadMeters
                    outZoomTau = raw.zoomTauSec
                    outPitchTau = raw.pitchTauSec
                    outDeadband = raw.zoomDeadband
                }
            } else {
                outZoom = raw.zoom
                outPitch = raw.pitch
                outLookAhead = raw.lookAheadMeters
                outZoomTau = raw.zoomTauSec
                outPitchTau = raw.pitchTauSec
                outDeadband = raw.zoomDeadband
            }

            lastEmittedZoom = outZoom
            lastEmittedPitch = outPitch
            lastEmittedLookAhead = outLookAhead ?: defaultLookAheadMeters(speedKmh)

            val spec = viewportSpec
            val finalLookAhead = if (spec != null) {
                val desiredLook = outLookAhead ?: defaultLookAheadMeters(speedKmh)
                clampLookAheadForSafeBottom(
                    desiredLookAheadMeters = desiredLook,
                    zoom = outZoom,
                    pitchDeg = outPitch,
                    latitudeDeg = spec.latitudeDeg,
                    maxPuckOffsetPx = spec.maxPuckOffsetPx,
                    density = spec.density
                )
            } else {
                outLookAhead
            }

            return NavCameraTarget(
                zoom = outZoom,
                pitch = outPitch,
                lookAheadMeters = finalLookAhead,
                zoomTauSec = outZoomTau,
                pitchTauSec = outPitchTau,
                zoomDeadband = outDeadband
            )
        }

        override fun target(
            speedKmh: Float,
            distanceToNextStepMeters: Int,
            upcomingManeuver: ManeuverKind?
        ): NavCameraTarget = targetAt(
            speedKmh = speedKmh,
            distanceToNextStepMeters = distanceToNextStepMeters,
            upcomingManeuver = upcomingManeuver,
            nowMs = clockMs()
        )
    }
}
