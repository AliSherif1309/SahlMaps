package com.sahl.maps.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.nav.SpeedAlertLevel
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Skips redundant [TextView.setText] writes when text is already equal so 1 Hz GPS ticks
 * never trigger unnecessary measure/layout passes on unchanged HUD labels.
 */
internal fun TextView.setTextIfChanged(next: CharSequence?) {
    val target = next ?: ""
    if (!android.text.TextUtils.equals(text, target)) {
        text = target
    }
}

/**
 * GPU-friendly micro-animations, tabular numeral configuration, and overspeed/camera pulse
 * helpers for Phone and Car HUD surfaces (Craft Pack #4 + #7).
 */
object HudCraftAnimator {

    const val TABULAR_NUMERALS_FEATURE = "tnum"

    const val COLOR_CROSSFADE_DURATION_MS = 250L
    const val OVERSPEED_PULSE_PERIOD_MS = 1100L
    const val LIMIT_SIGN_POP_START_SCALE = 0.88f
    const val LIMIT_SIGN_POP_DURATION_MS = 220L

    const val APPROACH_PROGRESS_DURATION_MS = 900L
    const val MANEUVER_STEP_ANIM_DURATION_MS = 200L
    const val ALERT_BANNER_ENTER_DURATION_MS = 220L
    const val ALERT_BANNER_EXIT_DURATION_MS = 160L
    const val CAMERA_PULSE_DISTANCE_METERS = 250
    const val CAMERA_PULSE_PERIOD_MS = 1000L

    const val CAMERA_BASE_BG = 0xE62A0E12.toInt()
    const val CAMERA_PULSE_BG = 0xF25C131C.toInt()
    const val CAMERA_BASE_STROKE = 0xFFEF4444.toInt()
    const val CAMERA_PULSE_STROKE = 0xFFFF8A80.toInt()

    private val hidingBanners = WeakHashMap<View, Boolean>()

    fun enableTabularNumerals(vararg views: TextView) {
        for (v in views) {
            v.fontFeatureSettings = TABULAR_NUMERALS_FEATURE
        }
    }

    /**
     * Pure ARGB channel interpolation (zero allocations).
     */
    fun blendArgb(startColor: Int, endColor: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(startColor) + (Color.alpha(endColor) - Color.alpha(startColor)) * f).roundToInt()
        val r = (Color.red(startColor) + (Color.red(endColor) - Color.red(startColor)) * f).roundToInt()
        val g = (Color.green(startColor) + (Color.green(endColor) - Color.green(startColor)) * f).roundToInt()
        val b = (Color.blue(startColor) + (Color.blue(endColor) - Color.blue(startColor)) * f).roundToInt()
        return Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }

    /**
     * Smooth sinusoidal breath curve in [0f, 1f]: 0 at phase 0/1, 1 at phase 0.5.
     */
    fun sinusoidalPulse01(phase01: Float): Float {
        val p = phase01.coerceIn(0f, 1f)
        return (0.5 - 0.5 * cos(2.0 * PI * p)).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Modulates a border/ring color alpha sinusoidally between [minFraction] and 1.0 of its alpha.
     */
    fun pulseColorAlpha(color: Int, phase01: Float, minFraction: Float = 0.45f): Int {
        val clampedMin = minFraction.coerceIn(0f, 1f)
        val factor = clampedMin + (1f - clampedMin) * sinusoidalPulse01(phase01)
        val baseAlpha = Color.alpha(color)
        val breathedAlpha = (baseAlpha * factor).roundToInt().coerceIn(0, 255)
        return Color.argb(breathedAlpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    /**
     * RTL-aware pivotX for GPU scaleX turn-approach progress bar.
     */
    fun computeApproachPivotX(widthPx: Float, isRtl: Boolean): Float =
        if (isRtl) widthPx.coerceAtLeast(0f) else 0f

    /**
     * Computes target scaleX in [0.05f, 1f] for remaining maneuver distance within [maxRangeMeters].
     */
    fun computeApproachScaleX(distanceMeters: Int, maxRangeMeters: Int = 300): Float {
        if (maxRangeMeters <= 0) return 1f
        return (1f - distanceMeters.toFloat() / maxRangeMeters.toFloat()).coerceIn(0.05f, 1f)
    }

    /**
     * Returns true strictly when an enforcement camera is < 250m ahead and driver is overspeeding.
     */
    fun shouldPulseCameraAlert(distanceMeters: Int?, alertLevel: SpeedAlertLevel): Boolean {
        if (distanceMeters == null || distanceMeters <= 0 || distanceMeters >= CAMERA_PULSE_DISTANCE_METERS) {
            return false
        }
        return alertLevel != SpeedAlertLevel.NORMAL
    }

    /**
     * Applies GPU-only scaleX ObjectAnimator (900ms, RTL-aware pivotX) with zero layoutParams relayouts.
     */
    fun animateApproachProgress(
        progressView: View,
        targetScaleX: Float,
        widthPx: Float,
        isRtl: Boolean,
        previousAnimator: ObjectAnimator?,
        snapInitial: Boolean = false
    ): ObjectAnimator? {
        val clampedTarget = targetScaleX.coerceIn(0f, 1f)
        progressView.pivotX = computeApproachPivotX(widthPx, isRtl)
        progressView.pivotY = progressView.height / 2f
        if (snapInitial) {
            previousAnimator?.cancel()
            progressView.scaleX = clampedTarget
            return null
        }
        if (abs(progressView.scaleX - clampedTarget) < 0.002f && previousAnimator?.isRunning != true) {
            return previousAnimator
        }
        previousAnimator?.cancel()
        return ObjectAnimator.ofFloat(progressView, View.SCALE_X, progressView.scaleX, clampedTarget).apply {
            duration = APPROACH_PROGRESS_DURATION_MS
            interpolator = LinearInterpolator()
            start()
        }
    }

    /**
     * Subtle speed-limit sign scale pop (0.88 -> 1.0) when a new limit appears.
     */
    fun animateSpeedLimitPop(view: View) {
        view.animate().cancel()
        view.scaleX = LIMIT_SIGN_POP_START_SCALE
        view.scaleY = LIMIT_SIGN_POP_START_SCALE
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(LIMIT_SIGN_POP_DURATION_MS)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()
    }

    /**
     * Crisp ~200ms crossfade + subtle upward slide on maneuver step advance.
     */
    fun animateManeuverStepAdvance(contentView: View, slideOffsetPx: Float) {
        contentView.animate().cancel()
        contentView.alpha = 0.25f
        contentView.translationY = slideOffsetPx
        contentView.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(MANEUVER_STEP_ANIM_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .withLayer()
            .start()
    }

    /**
     * Smooth slide-down fade-in for alert banners; idempotent across 1 Hz GPS updates.
     */
    fun setAlertBannerVisible(view: View, visible: Boolean, slideOffsetPx: Float) {
        if (visible) {
            val wasHiding = hidingBanners.remove(view) == true
            if (view.visibility != View.VISIBLE || wasHiding) {
                view.animate().cancel()
                view.visibility = View.VISIBLE
                if (!wasHiding) {
                    view.alpha = 0f
                    view.translationY = -slideOffsetPx
                }
                view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(ALERT_BANNER_ENTER_DURATION_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .withLayer()
                    .withEndAction(null)
                    .start()
            }
        } else {
            if (view.visibility != View.VISIBLE) {
                hidingBanners.remove(view)
                return
            }
            if (!view.isLaidOut) {
                hidingBanners.remove(view)
                view.animate().cancel()
                view.visibility = View.GONE
                view.alpha = 1f
                view.translationY = 0f
                return
            }
            if (hidingBanners[view] == true) return
            hidingBanners[view] = true
            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .translationY(-slideOffsetPx)
                .setDuration(ALERT_BANNER_EXIT_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .withLayer()
                .withEndAction {
                    hidingBanners.remove(view)
                    view.visibility = View.GONE
                    view.alpha = 1f
                    view.translationY = 0f
                }
                .start()
        }
    }
}

/**
 * Manages Phone speedCard 250ms color crossfade, gentle sinusoidal OVER_RED border breath
 * (zero idle cost when NORMAL), and speed-limit sign scale pop (0.88 -> 1.0).
 */
internal class PhoneSpeedCardController(
    private val speedCard: MaterialCardView,
    private val tvSpeed: TextView,
    private val tvSpeedLimit: TextView,
    private val tvSpeedUnit: TextView,
    private val baseStrokeWidthPx: Int,
    private val pulseMaxStrokeWidthPx: Int
) {
    private var initialized = false
    private var currentBgColor: Int = 0
    private var currentStrokeColor: Int = 0
    private var currentTextColor: Int = 0
    private var lastAlertLevel: SpeedAlertLevel = SpeedAlertLevel.NORMAL
    private var lastLimitKmh: Int? = null
    private var crossfadeAnimator: ValueAnimator? = null
    private var overspeedPulseAnimator: ValueAnimator? = null

    val isOverspeedPulseRunning: Boolean
        get() = overspeedPulseAnimator?.isRunning == true

    fun update(
        alertLevel: SpeedAlertLevel,
        speedLimitKmh: Int?,
        pal: SahlUiPalette,
        visible: Boolean,
        animate: Boolean
    ) {
        if (!visible) {
            stopPulse()
            crossfadeAnimator?.cancel()
            crossfadeAnimator = null
            lastLimitKmh = null
            return
        }

        val targetBg = when (alertLevel) {
            SpeedAlertLevel.OVER_RED -> pal.speedCardRedBg
            SpeedAlertLevel.WARNING_AMBER, SpeedAlertLevel.NORMAL -> pal.speedCardBg
        }
        val targetStroke = when (alertLevel) {
            SpeedAlertLevel.OVER_RED -> pal.speedCardRedBorder
            SpeedAlertLevel.WARNING_AMBER -> pal.speedCardAmberText
            SpeedAlertLevel.NORMAL -> pal.speedCardBorder
        }
        val targetText = when (alertLevel) {
            SpeedAlertLevel.OVER_RED -> pal.speedCardRedText
            SpeedAlertLevel.WARNING_AMBER -> pal.speedCardAmberText
            SpeedAlertLevel.NORMAL -> pal.textPrimary
        }

        tvSpeedUnit.setTextColor(
            when (alertLevel) {
                SpeedAlertLevel.OVER_RED -> pal.speedCardRedBorder
                SpeedAlertLevel.WARNING_AMBER -> pal.speedCardAmberText
                SpeedAlertLevel.NORMAL -> pal.speedCardUnitText
            }
        )

        val colorsChanged = !initialized ||
            currentBgColor != targetBg ||
            currentStrokeColor != targetStroke ||
            currentTextColor != targetText

        if (!initialized || !animate) {
            crossfadeAnimator?.cancel()
            crossfadeAnimator = null
            applyColors(targetBg, targetStroke, targetText)
            initialized = true
        } else if (colorsChanged) {
            val fromBg = currentBgColor
            val fromStroke = currentStrokeColor
            val fromText = currentTextColor
            crossfadeAnimator?.cancel()
            crossfadeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = HudCraftAnimator.COLOR_CROSSFADE_DURATION_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    val bg = HudCraftAnimator.blendArgb(fromBg, targetBg, f)
                    val stroke = HudCraftAnimator.blendArgb(fromStroke, targetStroke, f)
                    val text = HudCraftAnimator.blendArgb(fromText, targetText, f)
                    applyColors(bg, stroke, text)
                }
                start()
            }
        }

        if (alertLevel == SpeedAlertLevel.OVER_RED) {
            startPulse(targetStroke)
        } else {
            stopPulse()
            speedCard.strokeWidth = baseStrokeWidthPx
            if (!animate || !colorsChanged) {
                speedCard.strokeColor = targetStroke
            }
        }

        val safeLimit = speedLimitKmh?.takeIf { it > 0 }
        if (safeLimit != null) {
            val isNewLimit = safeLimit != lastLimitKmh
            tvSpeedLimit.visibility = View.VISIBLE
            tvSpeedLimit.text = safeLimit.toString()
            if (isNewLimit && animate) {
                HudCraftAnimator.animateSpeedLimitPop(tvSpeedLimit)
            }
        } else {
            tvSpeedLimit.animate().cancel()
            tvSpeedLimit.scaleX = 1f
            tvSpeedLimit.scaleY = 1f
            tvSpeedLimit.visibility = View.GONE
        }

        lastLimitKmh = safeLimit
        lastAlertLevel = alertLevel
    }

    private fun applyColors(bg: Int, stroke: Int, text: Int) {
        currentBgColor = bg
        currentStrokeColor = stroke
        currentTextColor = text
        speedCard.setCardBackgroundColor(bg)
        if (!isOverspeedPulseRunning) {
            speedCard.strokeColor = stroke
        }
        tvSpeed.setTextColor(text)
    }

    private fun startPulse(baseStrokeColor: Int) {
        if (overspeedPulseAnimator?.isRunning == true) return
        overspeedPulseAnimator?.cancel()
        overspeedPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HudCraftAnimator.OVERSPEED_PULSE_PERIOD_MS
            repeatCount = 3
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val phase = anim.animatedValue as Float
                val wave = HudCraftAnimator.sinusoidalPulse01(phase)
                speedCard.strokeColor = HudCraftAnimator.pulseColorAlpha(baseStrokeColor, phase, minFraction = 0.45f)
                speedCard.strokeWidth =
                    (baseStrokeWidthPx + (pulseMaxStrokeWidthPx - baseStrokeWidthPx) * wave).roundToInt()
            }
            start()
        }
    }

    fun stopPulse() {
        overspeedPulseAnimator?.cancel()
        overspeedPulseAnimator = null
        speedCard.strokeWidth = baseStrokeWidthPx
        if (initialized) {
            speedCard.strokeColor = currentStrokeColor
        }
    }

    fun cancelAll() {
        stopPulse()
        crossfadeAnimator?.cancel()
        crossfadeAnimator = null
        tvSpeedLimit.animate().cancel()
    }
}

/**
 * Manages subtle crimson pulse on phone cameraAlertCard when < 250m and overspeeding.
 * Stops cleanly with zero idle cost otherwise.
 */
internal class CameraAlertPulseController(
    private val cameraAlertCard: MaterialCardView
) {
    private var pulseAnimator: ValueAnimator? = null

    val isPulsing: Boolean
        get() = pulseAnimator?.isRunning == true

    fun setPulsing(active: Boolean) {
        if (active) {
            if (pulseAnimator?.isRunning == true) return
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = HudCraftAnimator.CAMERA_PULSE_PERIOD_MS
                repeatCount = 3
                repeatMode = ValueAnimator.RESTART
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    val wave = HudCraftAnimator.sinusoidalPulse01(anim.animatedValue as Float)
                    cameraAlertCard.setCardBackgroundColor(
                        HudCraftAnimator.blendArgb(
                            HudCraftAnimator.CAMERA_BASE_BG,
                            HudCraftAnimator.CAMERA_PULSE_BG,
                            wave
                        )
                    )
                    cameraAlertCard.strokeColor = HudCraftAnimator.blendArgb(
                        HudCraftAnimator.CAMERA_BASE_STROKE,
                        HudCraftAnimator.CAMERA_PULSE_STROKE,
                        wave
                    )
                }
                start()
            }
        } else {
            stop()
        }
    }

    fun stop() {
        if (pulseAnimator != null) {
            pulseAnimator?.cancel()
            pulseAnimator = null
            cameraAlertCard.setCardBackgroundColor(HudCraftAnimator.CAMERA_BASE_BG)
            cameraAlertCard.strokeColor = HudCraftAnimator.CAMERA_BASE_STROKE
        }
    }
}
