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

    const val DARK_RGB: Int = 0x071813
    const val DAY_RGB: Int = 0xE9F0EE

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
     * Exact sky/background-matched vertical gradient stops (`TOP_BOTTOM`) with eased atmospheric falloff.
     * Every stop shares the exact RGB `#071813` (dark) or `#E9F0EE` (day).
     */
    fun gradientColors(isDark: Boolean): IntArray {
        val rgb = if (isDark) DARK_RGB else DAY_RGB
        return intArrayOf(
            (0xEB shl 24) or rgb,
            (0x96 shl 24) or rgb,
            (0x36 shl 24) or rgb,
            rgb // 0x00 alpha at bottom edge
        )
    }

    fun createDrawable(isDark: Boolean): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, gradientColors(isDark))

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
        val target = alphaForTilt(tiltDegrees)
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
