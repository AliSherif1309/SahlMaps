package com.sahl.maps.ui

/**
 * Pure-JVM VSync-aligned frame pacing & stationary battery-sleep policy shared between Phone
 * and Android Auto ChoreographerNavLoop instances:
 * - Stopped/parked (`speed < 1.5 m/s`, ~5.4 km/h) and settled: 0 FPS idle (render on-demand only).
 * - Phone moving: VSync-aligned 60 FPS (`16ms` nominal, `14.5ms` nanos tolerance so 60Hz/120Hz
 *   displays never skip a VSync frame).
 * - Android Auto moving: VSync-aligned 30 FPS straight cruise (`33ms` nominal, `30ms` nanos
 *   tolerance — zero 3:2 pull-down judder against AA's 30/60Hz H.264 encoder), boosting cleanly
 *   to VSync-aligned 60 FPS (`16ms`) during active turns, `< 150m` maneuvers, or camera swoops.
 */
object NavFrameThrottlePolicy {
    const val PHONE_MIN_FRAME_INTERVAL_MS = 16L // 60 FPS VSync-aligned on Phone (turns/swoops)
    const val PHONE_CRUISE_FRAME_INTERVAL_MS = 33L // 30 FPS straight highway cruise on Phone (50% less GPU drain; boosts to 60 FPS on turns/swoops)
    const val CAR_MIN_FRAME_INTERVAL_MS = 33L   // 30 FPS VSync-aligned cruise on Android Auto
    const val PHONE_ACTIVE_MOTION_INTERVAL_MS = 16L // 60 FPS active motion on Phone
    const val CAR_ACTIVE_MOTION_INTERVAL_MS = 16L   // 60 FPS active turn / < 150m / swoop on AA
    const val VSYNC_TOLERANCE_60FPS_NS = 14_500_000L // 14.5 ms -> never skips 16.67ms VSync
    const val VSYNC_TOLERANCE_30FPS_NS = 30_000_000L // 30.0 ms -> never slips 33.33ms to 50ms
    const val TURN_BOOST_BEARING_RATE_DEG_PER_SEC = 4.0f
    const val TURN_BOOST_BEARING_DELTA_DEG = 2.0f
    const val TURN_BOOST_DISTANCE_TO_STEP_M = 150
    const val TURN_BOOST_HOLDOVER_MS = 350L
    const val STATIONARY_SPEED_MPS = 1.5f
    const val STATIONARY_ENTER_SPEED_MPS = 0.9f // ~3.2 km/h: enter stationary sleep
    const val STATIONARY_EXIT_SPEED_MPS = STATIONARY_SPEED_MPS // 1.5 m/s (~5.4 km/h): wake from sleep
    const val STATIONARY_SPEED_KMH = 5.4f
    const val STATIONARY_MOVE_THRESHOLD_M = 1.5
    const val STATIONARY_HEADING_THRESHOLD_DEG = 2f

    fun effectiveMinFrameIntervalMs(
        baseMinIntervalMs: Long,
        isSwooping: Boolean,
        bearingDeltaDeg: Float,
        dtSec: Float,
        distanceToNextStepMeters: Int = Int.MAX_VALUE
    ): Long {
        val safeBase = baseMinIntervalMs.coerceAtLeast(PHONE_ACTIVE_MOTION_INTERVAL_MS)
        val absDelta = if (bearingDeltaDeg.isFinite()) kotlin.math.abs(bearingDeltaDeg) else 0f
        val safeDt = if (dtSec.isFinite() && dtSec > 0.001f) dtSec else (safeBase / 1000f)
        val bearingRate = absDelta / safeDt
        val isTurning = absDelta >= TURN_BOOST_BEARING_DELTA_DEG ||
            bearingRate >= TURN_BOOST_BEARING_RATE_DEG_PER_SEC
        val isNearManeuver = distanceToNextStepMeters in 1..TURN_BOOST_DISTANCE_TO_STEP_M
        if (!isSwooping && !isTurning && !isNearManeuver) return safeBase
        return minOf(safeBase, CAR_ACTIVE_MOTION_INTERVAL_MS)
    }

    fun isStationaryWithHysteresis(speedMps: Float, wasStationary: Boolean): Boolean {
        if (!speedMps.isFinite()) return true
        return if (wasStationary) speedMps < STATIONARY_EXIT_SPEED_MPS
        else speedMps < STATIONARY_ENTER_SPEED_MPS
    }

    fun shouldIdleStopped(speedMps: Float, isSwooping: Boolean, interpFrac: Float): Boolean {
        if (isSwooping || interpFrac < 1f) return false
        return !speedMps.isFinite() || speedMps < STATIONARY_SPEED_MPS
    }

    fun shouldDispatchFrame(elapsedMsSinceLastDispatch: Long, minIntervalMs: Long): Boolean {
        if (elapsedMsSinceLastDispatch < 0L) return true
        return elapsedMsSinceLastDispatch >= minIntervalMs
    }

    /**
     * VSync-aligned nanosecond dispatch gate eliminating integer-millisecond phase truncation
     * and 3:2 pull-down judder on 60Hz/120Hz phones and Android Auto surfaces.
     */
    fun shouldDispatchFrameNanos(elapsedNanosSinceLastDispatch: Long, minIntervalMs: Long): Boolean {
        if (elapsedNanosSinceLastDispatch < 0L) return true
        val thresholdNs = when {
            minIntervalMs <= PHONE_MIN_FRAME_INTERVAL_MS -> VSYNC_TOLERANCE_60FPS_NS
            minIntervalMs <= CAR_MIN_FRAME_INTERVAL_MS -> VSYNC_TOLERANCE_30FPS_NS
            else -> (minIntervalMs * 1_000_000L - 1_500_000L).coerceAtLeast(VSYNC_TOLERANCE_60FPS_NS)
        }
        return elapsedNanosSinceLastDispatch >= thresholdNs
    }

    fun shouldSkipStationaryRedraw(
        speedKmh: Float,
        interpFrac: Float,
        distanceMovedM: Double,
        headingDeltaDeg: Float
    ): Boolean {
        if (speedKmh >= STATIONARY_SPEED_KMH) return false
        if (interpFrac < 1f) return false
        return distanceMovedM <= STATIONARY_MOVE_THRESHOLD_M &&
            kotlin.math.abs(headingDeltaDeg) <= STATIONARY_HEADING_THRESHOLD_DEG
    }

    /**
     * Resolves MapLibre Native `setMaximumFps(...)` cap to eliminate wasted 90/120 Hz GPU redraws:
     * - Digital instrument cluster: 20 FPS
     * - High-FPS preference OR active turn/swoop: 60 FPS
     * - Default cruise / explore / idle: 30 FPS
     */
    fun resolveMapMaxFps(
        highFrameRateMotion: Boolean,
        isCarSurface: Boolean,
        isCluster: Boolean = false,
        isActiveTurnOrSwoop: Boolean = false
    ): Int = when {
        isCluster -> 20
        highFrameRateMotion -> 60
        isActiveTurnOrSwoop -> 60
        else -> 30
    }
}
