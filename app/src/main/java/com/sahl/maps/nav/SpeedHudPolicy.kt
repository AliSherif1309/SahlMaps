package com.sahl.maps.nav

import kotlin.math.max
import kotlin.math.roundToInt

enum class SpeedAlertLevel {
    NORMAL,
    WARNING_AMBER,
    OVER_RED
}

/**
 * Pure speed smoothing and speed-limit alert threshold logic shared by Phone and Android Auto HUDs.
 */
object SpeedHudPolicy {

    const val OVER_LIMIT_TOLERANCE_KMH = 5
    const val SEVERE_OVER_LIMIT_KMH = 15
    const val DEFAULT_SMOOTHING_ALPHA = 0.45f
    const val STATIONARY_SNAP_KMH = 2.0f

    /**
     * Converts raw GPS speed (m/s) to km/h and applies an exponential moving average (EMA).
     * Snaps tiny GPS drift (< 2 km/h) cleanly to 0 km/h.
     */
    fun smoothSpeedKmh(
        previousKmh: Float?,
        rawSpeedMps: Float,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA
    ): Float {
        val rawKmh = if (rawSpeedMps.isFinite() && rawSpeedMps > 0f) rawSpeedMps * 3.6f else 0f
        if (rawKmh < STATIONARY_SNAP_KMH && (previousKmh == null || previousKmh < 5f)) {
            return 0f
        }
        if (previousKmh == null || !previousKmh.isFinite()) {
            return max(0f, rawKmh)
        }
        val clampedAlpha = alpha.coerceIn(0.05f, 1.0f)
        val blended = previousKmh + clampedAlpha * (rawKmh - previousKmh)
        return if (blended < STATIONARY_SNAP_KMH && rawKmh < STATIONARY_SNAP_KMH) 0f else max(0f, blended)
    }

    fun smoothedDisplayKmh(
        previousKmh: Float?,
        rawSpeedMps: Float,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA
    ): Int = smoothSpeedKmh(previousKmh, rawSpeedMps, alpha).roundToInt().coerceAtLeast(0)

    /**
     * Returns true strictly when [currentSpeedKmh] exceeds [speedLimitKmh] + [toleranceKmh] (default +5 km/h).
     */
    fun isOverSpeedLimit(
        currentSpeedKmh: Int,
        speedLimitKmh: Int?,
        toleranceKmh: Int = OVER_LIMIT_TOLERANCE_KMH
    ): Boolean {
        val limit = speedLimitKmh ?: return false
        if (limit <= 0) return false
        return currentSpeedKmh > limit + toleranceKmh
    }

    /**
     * Classifies speeding severity:
     * - NORMAL: at or below limit + 5 km/h (or no limit known)
     * - WARNING_AMBER: limit + 6 .. limit + 15 km/h
     * - OVER_RED: > limit + 15 km/h
     */
    fun alertLevel(
        currentSpeedKmh: Int,
        speedLimitKmh: Int?,
        toleranceKmh: Int = OVER_LIMIT_TOLERANCE_KMH,
        severeOffsetKmh: Int = SEVERE_OVER_LIMIT_KMH
    ): SpeedAlertLevel {
        val limit = speedLimitKmh ?: return SpeedAlertLevel.NORMAL
        if (limit <= 0) return SpeedAlertLevel.NORMAL
        return when {
            currentSpeedKmh > limit + severeOffsetKmh -> SpeedAlertLevel.OVER_RED
            currentSpeedKmh > limit + toleranceKmh -> SpeedAlertLevel.WARNING_AMBER
            else -> SpeedAlertLevel.NORMAL
        }
    }
}
