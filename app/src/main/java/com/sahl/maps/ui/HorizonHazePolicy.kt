package com.sahl.maps.ui

import android.graphics.drawable.GradientDrawable
import android.view.View
import kotlin.math.abs

/**
 * Shared tilt-reactive 3D horizon atmospheric haze policy for Phone and Android Auto.
 *
 * Keeps the top map edge completely clear (alpha = 0, invisible) in flat 2D views (0°..20°),
 * then smoothly fades in a sky/background-matched vertical gradient scrim across 20°..58° tilt
 * so distant 3D tiles and buildings dissolve cleanly into the horizon behind top HUD chrome.
 */
object HorizonHazePolicy {

    const val DARK_RGB: Int = 0x121D1A
    const val DAY_RGB: Int = 0xD6C4A0

    /** Android Auto Night haze matches the raised-contrast charcoal-slate car land (`#172220`). */
    const val CAR_NIGHT_RGB: Int = 0x172220

    /** Android Auto Night keeps only a subtle, clean horizon haze (peak alpha). */
    const val CAR_NIGHT_MAX_ALPHA: Float = 0.55f

    const val TILT_START_DEG: Double = 20.0
    const val TILT_FULL_DEG: Double = 58.0

    private const val ALPHA_EPSILON: Float = 0.002f

    /**
     * Maps live MapLibre camera tilt (degrees) to a smooth continuous scrim alpha in `[0f, 1f]`.
     * - `<= 20°` (including `0°` flat 2D): `0f`
     * - `20°..58°`: smoothstep ramp
     * - `>= 58°`: `1f`
     */
    fun alphaForTilt(tiltDegrees: Double): Float {
        if (!tiltDegrees.isFinite() || tiltDegrees <= TILT_START_DEG) return 0f
        if (tiltDegrees >= TILT_FULL_DEG) return 1f
        val t = ((tiltDegrees - TILT_START_DEG) / (TILT_FULL_DEG - TILT_START_DEG)).coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }

    /**
     * Surface-aware haze alpha:
     * - Android Auto Day: always `0f` (no milky fog band at the top of sunlit head units).
     * - Android Auto Night: subtle haze capped at [CAR_NIGHT_MAX_ALPHA].
     * - Phone: unchanged [alphaForTilt].
     */
    fun alphaFor(tiltDegrees: Double, isDark: Boolean, isCarSurface: Boolean): Float {
        if (!isCarSurface) return alphaForTilt(tiltDegrees)
        if (!isDark) return 0f
        return alphaForTilt(tiltDegrees) * CAR_NIGHT_MAX_ALPHA
    }

    /**
     * Exact sky/background-matched vertical gradient stops (`TOP_BOTTOM`) with eased atmospheric falloff.
     * Every stop shares the exact RGB `#071813` (dark) or `#E9F0EE` (day); Android Auto Night uses
     * [CAR_NIGHT_RGB] so the haze blends into the raised-contrast car land colour.
     */
    fun gradientColors(isDark: Boolean, isCarSurface: Boolean = false): IntArray {
        val rgb = when {
            isDark && isCarSurface -> CAR_NIGHT_RGB
            isDark -> DARK_RGB
            else -> DAY_RGB
        }
        return intArrayOf(
            (0xEB shl 24) or rgb,
            (0x96 shl 24) or rgb,
            (0x36 shl 24) or rgb,
            rgb // 0x00 alpha at bottom edge
        )
    }

    fun createDrawable(isDark: Boolean, isCarSurface: Boolean = false): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, gradientColors(isDark, isCarSurface))

    /**
     * Computes a proportional horizon haze band height for Android Auto head-unit surfaces of varying aspect ratios.
     */
    fun computeCarHazeHeightPx(surfaceHeightPx: Int, density: Float): Int {
        if (surfaceHeightPx <= 0 || !density.isFinite() || density <= 0f) return 0
        val minPx = (72f * density).toInt().coerceAtLeast(1)
        val maxPx = (160f * density).toInt().coerceAtLeast(minPx)
        return (surfaceHeightPx * 0.24f).toInt().coerceIn(minPx, maxPx)
    }

    /**
     * Applies continuous tilt-reactive alpha directly to [view] without layout churn.
     * Uses [View.INVISIBLE] when alpha reaches 0 so 2D views incur zero overdraw.
     */
    fun applyTilt(view: View, tiltDegrees: Double) {
        applyAlpha(view, alphaForTilt(tiltDegrees))
    }

    /** Surface-aware variant of [applyTilt]; see [alphaFor]. */
    fun applyTilt(view: View, tiltDegrees: Double, isDark: Boolean, isCarSurface: Boolean) {
        applyAlpha(view, alphaFor(tiltDegrees, isDark, isCarSurface))
    }

    private fun applyAlpha(view: View, target: Float) {
        if (target <= ALPHA_EPSILON) {
            if (view.alpha != 0f) view.alpha = 0f
            if (view.visibility != View.INVISIBLE) view.visibility = View.INVISIBLE
        } else {
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            if (abs(view.alpha - target) > ALPHA_EPSILON) {
                view.alpha = target
            }
        }
    }
}
