package com.sahl.maps.car

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import com.aly.typography.ArabicFonts
import com.sahl.maps.R
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.SpeedAlertLevel
import com.sahl.maps.nav.SpeedHudPolicy
import com.sahl.maps.ui.HudCraftAnimator

internal enum class HudTrafficSeverity {
    CLEAR,
    MODERATE,
    HEAVY
}

internal enum class HudBorderStyle(val color: Int, val strokeWidthDp: Float) {
    DEFAULT(0xFF385F53.toInt(), 1.2f),
    MODERATE_TRAFFIC(0x99FFB300.toInt(), 1.5f),
    HEAVY_JAM(0xB3FF3B30.toInt(), 1.5f),
    OVERSPEED(0xFFFF3B30.toInt(), 2.0f)
}

internal data class HudTrafficState(
    val showTrafficTrack: Boolean,
    val showDelayRow: Boolean,
    val severity: HudTrafficSeverity,
    val delayMinutes: Int,
    val accentColor: Int,
    val borderStyle: HudBorderStyle
)

/**
 * Compact, fixed-width vertical Android Auto Cockpit HUD combining:
 * - Top (conditional): circular road speed limit sign (red ring). Hiding it never changes width.
 * - Middle (always): current speed with compact km/h label below.
 * - Bottom (nav only): conditional compact "+X min" delay badge + integrated 5dp traffic strip.
 *
 * Pre-allocates all Paint/RectF objects so draw passes perform zero allocations.
 */
internal class CarSpeedHudView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity.coerceAtLeast(1f)

    private val unitLabel: String = runCatching {
        context.getString(R.string.speed_unit)
    }.getOrDefault("km/h")

    private val boldTypeface: Typeface = runCatching {
        ArabicFonts.boldTypeface()
    }.getOrDefault(Typeface.DEFAULT_BOLD)

    private val mediumTypeface: Typeface = runCatching {
        ArabicFonts.mediumTypeface()
    }.getOrDefault(Typeface.SANS_SERIF)

    private var speedKmh: Int = 0
    private var speedLimitKmh: Int? = null
    private var alertLevel: SpeedAlertLevel = SpeedAlertLevel.NORMAL
    private var isDarkTheme: Boolean = true
    private var isNavigating: Boolean = false
    private var route: RoutePlan? = null
    private var traversedIndex: Int = 0
    private var cumDist: DoubleArray = DoubleArray(0)
    private var totalDistM: Double = 1.0
    private var trafficState: HudTrafficState = evaluateTrafficHud(
        speedAlertLevel = SpeedAlertLevel.NORMAL,
        isNavigating = false,
        route = null,
        traversedPointIndex = 0
    )

    private var paletteInitialized: Boolean = false
    private var renderedBgColor: Int = COLOR_BG_GLASS
    private var renderedSpeedTextColor: Int = COLOR_TEXT_PRIMARY
    private var renderedUnitTextColor: Int = COLOR_GOLD
    private var renderedBorderColor: Int = HudBorderStyle.DEFAULT.color
    private var colorCrossfadeAnimator: ValueAnimator? = null
    private var overspeedPulseAnimator: ValueAnimator? = null
    private var overspeedPulsePhase: Float = 0f
    private var limitSignPopAnimator: ValueAnimator? = null
    private var hostActive: Boolean = true
    private var limitSignScale: Float = 1f

    fun setHostActive(active: Boolean) {
        if (this.hostActive == active) return
        this.hostActive = active
        updateOverspeedPulseState()
    }

    internal val isOverspeedPulseRunning: Boolean
        get() = overspeedPulseAnimator?.isRunning == true

    internal val speedTextFontFeatureSettings: String?
        get() = speedTextPaint.fontFeatureSettings

    internal val currentLimitSignScale: Float
        get() = limitSignScale

    fun setDarkTheme(isDark: Boolean) {
        if (this.isDarkTheme == isDark) return
        this.isDarkTheme = isDark
        applyPalette(animate = true)
        invalidate()
    }

    private val cardRect = RectF()
    private val trackRect = RectF()

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_SHADOW
        style = Paint.Style.FILL
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_BG_GLASS
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudBorderStyle.DEFAULT.color
        style = Paint.Style.STROKE
        strokeWidth = dp(HudBorderStyle.DEFAULT.strokeWidthDp)
    }
    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = boldTypeface
        textSize = dp(32f)
        fontFeatureSettings = HudCraftAnimator.TABULAR_NUMERALS_FEATURE
    }
    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GOLD
        textAlign = Paint.Align.CENTER
        typeface = mediumTypeface
        textSize = dp(11f)
    }
    private val limitFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val limitRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_LIMIT_RING
        style = Paint.Style.STROKE
        strokeWidth = dp(4.5f)
    }
    private val limitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_LIMIT_TEXT
        textAlign = Paint.Align.CENTER
        typeface = boldTypeface
        textSize = dp(19f)
        fontFeatureSettings = HudCraftAnimator.TABULAR_NUMERALS_FEATURE
    }
    private val delayDotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFB300
        style = Paint.Style.FILL
    }
    private val delayDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_MOD
        style = Paint.Style.FILL
    }
    private val delayTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_MOD
        textAlign = Paint.Align.LEFT
        typeface = boldTypeface
        textSize = sp(11f)
        fontFeatureSettings = HudCraftAnimator.TABULAR_NUMERALS_FEATURE
    }
    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRACK_TRAVERSED
        style = Paint.Style.FILL
    }
    private val trackClearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_CLEAR
        style = Paint.Style.FILL
    }
    private val trackModPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_MOD
        style = Paint.Style.FILL
    }
    private val trackHeavyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_HEAVY
        style = Paint.Style.FILL
    }
    private val trackSeverePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TRAFFIC_SEVERE
        style = Paint.Style.FILL
    }
    private val progressDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GOLD
        style = Paint.Style.FILL
    }
    private val progressDotStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_BG_GLASS
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val shadowPadPx = dp(2f)
    private val fixedWidthPx = dp(FIXED_WIDTH_DP)
    private val topPadPx = dp(8f)
    private val bottomPadPx = dp(8f)
    private val signDiameterPx = dp(54f)
    private val signGapBottomPx = dp(6f)
    private val speedRowHeightPx = dp(54f)
    private val delayTopMarginPx = dp(5f)
    private val delayRowHeightPx = dp(16f)
    private val trackTopMarginPx = dp(6f)
    private val trackHeightPx = dp(6f)
    private val trackBottomPadPx = dp(8f)
    private val trackInsetHPx = dp(9f)

    fun update(
        speedKmh: Int,
        speedLimitKmh: Int?,
        route: RoutePlan? = this.route,
        traversedPointIndex: Int = this.traversedIndex,
        isNavigating: Boolean = this.isNavigating
    ) {
        val safeSpeed = speedKmh.coerceAtLeast(0)
        val safeLimit = speedLimitKmh?.takeIf { it > 0 }
        val nextLevel = SpeedHudPolicy.alertLevel(safeSpeed, safeLimit)
        val routeChanged = this.route !== route
        val nextTraffic = evaluateTrafficHud(nextLevel, isNavigating, route, traversedPointIndex)

        val limitPresenceChanged = (this.speedLimitKmh == null) != (safeLimit == null)
        val heightLayoutChanged =
            this.trafficState.showDelayRow != nextTraffic.showDelayRow ||
                this.trafficState.showTrafficTrack != nextTraffic.showTrafficTrack

        if (!routeChanged &&
            this.speedKmh == safeSpeed &&
            this.speedLimitKmh == safeLimit &&
            this.alertLevel == nextLevel &&
            this.isNavigating == isNavigating &&
            this.traversedIndex == traversedPointIndex &&
            this.trafficState == nextTraffic
        ) {
            return
        }

        if (routeChanged) {
            this.route = route
            val pts = route?.points.orEmpty()
            if (pts.size >= 2) {
                val arr = DoubleArray(pts.size)
                for (i in 0 until pts.lastIndex) {
                    arr[i + 1] = arr[i] + GeoMath.distanceMeters(pts[i], pts[i + 1])
                }
                cumDist = arr
                totalDistM = arr.last().coerceAtLeast(1.0)
            } else {
                cumDist = DoubleArray(0)
                totalDistM = 1.0
            }
        }

        val previousLimit = this.speedLimitKmh
        this.speedKmh = safeSpeed
        this.speedLimitKmh = safeLimit
        this.alertLevel = nextLevel
        this.isNavigating = isNavigating
        this.traversedIndex = traversedPointIndex
        this.trafficState = nextTraffic

        applyPalette(animate = paletteInitialized)
        updateOverspeedPulseState()
        if (safeLimit != null && safeLimit != previousLimit) {
            triggerLimitSignPop()
        } else if (safeLimit == null) {
            limitSignPopAnimator?.cancel()
            limitSignPopAnimator = null
            limitSignScale = 1f
        }

        if (limitPresenceChanged || heightLayoutChanged) {
            requestLayout()
        }
        invalidate()
    }

    private fun applyPalette(animate: Boolean) {
        val targetBg: Int
        val targetSpeedText: Int
        val targetUnitText: Int
        when (alertLevel) {
            SpeedAlertLevel.OVER_RED -> {
                targetBg = COLOR_RED_BG
                targetSpeedText = COLOR_RED_TEXT
                targetUnitText = COLOR_TRAFFIC_HEAVY
            }
            SpeedAlertLevel.WARNING_AMBER -> {
                targetBg = if (isDarkTheme) COLOR_BG_GLASS else COLOR_LIGHT_BG
                targetSpeedText = if (isDarkTheme) COLOR_AMBER_TEXT else COLOR_AMBER_TEXT_LIGHT
                targetUnitText = if (isDarkTheme) COLOR_TRAFFIC_MOD else COLOR_TRAFFIC_MOD_LIGHT
            }
            SpeedAlertLevel.NORMAL -> {
                targetBg = if (isDarkTheme) COLOR_BG_GLASS else COLOR_LIGHT_BG
                targetSpeedText = if (isDarkTheme) COLOR_TEXT_PRIMARY else COLOR_LIGHT_TEXT
                targetUnitText = if (isDarkTheme) COLOR_GOLD else COLOR_LIGHT_UNIT
            }
        }

        val border = trafficState.borderStyle
        val targetBorder = when {
            !isDarkTheme && border == HudBorderStyle.DEFAULT -> COLOR_LIGHT_BORDER
            !isDarkTheme && border == HudBorderStyle.MODERATE_TRAFFIC -> COLOR_TRAFFIC_MOD_LIGHT
            else -> border.color
        }
        borderPaint.strokeWidth = dp(border.strokeWidthDp)

        val colorsChanged = !paletteInitialized ||
            renderedBgColor != targetBg ||
            renderedSpeedTextColor != targetSpeedText ||
            renderedUnitTextColor != targetUnitText ||
            renderedBorderColor != targetBorder

        if (!paletteInitialized || !animate) {
            colorCrossfadeAnimator?.cancel()
            colorCrossfadeAnimator = null
            applyRenderedColors(targetBg, targetSpeedText, targetUnitText, targetBorder)
            paletteInitialized = true
        } else if (colorsChanged) {
            val fromBg = renderedBgColor
            val fromSpeed = renderedSpeedTextColor
            val fromUnit = renderedUnitTextColor
            val fromBorder = renderedBorderColor
            colorCrossfadeAnimator?.cancel()
            colorCrossfadeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = HudCraftAnimator.COLOR_CROSSFADE_DURATION_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    applyRenderedColors(
                        bg = HudCraftAnimator.blendArgb(fromBg, targetBg, f),
                        speedText = HudCraftAnimator.blendArgb(fromSpeed, targetSpeedText, f),
                        unitText = HudCraftAnimator.blendArgb(fromUnit, targetUnitText, f),
                        border = HudCraftAnimator.blendArgb(fromBorder, targetBorder, f)
                    )
                    invalidate()
                }
                start()
            }
        }

        val accent = if (!isDarkTheme && trafficState.severity == HudTrafficSeverity.MODERATE) {
            COLOR_TRAFFIC_MOD_LIGHT
        } else if (!isDarkTheme && trafficState.severity == HudTrafficSeverity.CLEAR) {
            COLOR_LIGHT_UNIT
        } else {
            trafficState.accentColor
        }
        delayDotPaint.color = accent
        delayTextPaint.color = accent
        delayDotHaloPaint.color = Color.argb(0x55, Color.red(accent), Color.green(accent), Color.blue(accent))
        trackBgPaint.color = if (isDarkTheme) COLOR_TRACK_TRAVERSED else COLOR_TRACK_TRAVERSED_LIGHT
    }

    private fun applyRenderedColors(bg: Int, speedText: Int, unitText: Int, border: Int) {
        renderedBgColor = bg
        renderedSpeedTextColor = speedText
        renderedUnitTextColor = unitText
        renderedBorderColor = border
        bgPaint.color = bg
        speedTextPaint.color = speedText
        unitTextPaint.color = unitText
        borderPaint.color = border
        progressDotStrokePaint.color = bg
    }

    private fun updateOverspeedPulseState() {
        if (alertLevel == SpeedAlertLevel.OVER_RED && visibility == View.VISIBLE && hostActive) {
            if (overspeedPulseAnimator?.isRunning == true) return
            overspeedPulseAnimator?.cancel()
            overspeedPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = HudCraftAnimator.OVERSPEED_PULSE_PERIOD_MS
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    overspeedPulsePhase = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            stopOverspeedPulse()
        }
    }

    private fun stopOverspeedPulse() {
        overspeedPulseAnimator?.cancel()
        overspeedPulseAnimator = null
        overspeedPulsePhase = 0f
        borderPaint.color = renderedBorderColor
        borderPaint.strokeWidth = dp(trafficState.borderStyle.strokeWidthDp)
    }

    private fun triggerLimitSignPop() {
        limitSignPopAnimator?.cancel()
        limitSignScale = HudCraftAnimator.LIMIT_SIGN_POP_START_SCALE
        limitSignPopAnimator = ValueAnimator.ofFloat(HudCraftAnimator.LIMIT_SIGN_POP_START_SCALE, 1f).apply {
            duration = HudCraftAnimator.LIMIT_SIGN_POP_DURATION_MS
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { anim ->
                limitSignScale = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateOverspeedPulseState()
    }

    override fun onDetachedFromWindow() {
        stopOverspeedPulse()
        colorCrossfadeAnimator?.cancel()
        colorCrossfadeAnimator = null
        limitSignPopAnimator?.cancel()
        limitSignPopAnimator = null
        limitSignScale = 1f
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            stopOverspeedPulse()
        } else {
            updateOverspeedPulseState()
        }
    }

    private fun fracForIndex(idx: Int, totalPts: Int): Float {
        if (cumDist.isNotEmpty()) {
            val safe = idx.coerceIn(0, cumDist.lastIndex)
            return (cumDist[safe] / totalDistM).toFloat().coerceIn(0f, 1f)
        }
        return (idx.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hasLimit = speedLimitKmh != null
        var contentH = topPadPx
        if (hasLimit) {
            contentH += signDiameterPx + signGapBottomPx
        }
        contentH += speedRowHeightPx
        if (trafficState.showDelayRow) {
            contentH += delayTopMarginPx + delayRowHeightPx
        }
        if (trafficState.showTrafficTrack) {
            contentH += trackTopMarginPx + trackHeightPx + trackBottomPadPx
        } else {
            contentH += bottomPadPx
        }
        setMeasuredDimension(
            fixedWidthPx.toInt(),
            (contentH + shadowPadPx * 2f).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (alertLevel == SpeedAlertLevel.OVER_RED && isOverspeedPulseRunning) {
            val wave = HudCraftAnimator.sinusoidalPulse01(overspeedPulsePhase)
            borderPaint.color = HudCraftAnimator.pulseColorAlpha(renderedBorderColor, overspeedPulsePhase, minFraction = 0.45f)
            borderPaint.strokeWidth = dp(trafficState.borderStyle.strokeWidthDp + 0.6f * wave)
        } else {
            borderPaint.color = renderedBorderColor
            borderPaint.strokeWidth = dp(trafficState.borderStyle.strokeWidthDp)
        }

        val strokeHalf = borderPaint.strokeWidth / 2f
        val corner = dp(16f)
        val centerX = w / 2f

        // Subtle drop shadow + dark emerald glass fill + priority border
        cardRect.set(shadowPadPx, shadowPadPx, w - shadowPadPx, h - shadowPadPx)
        canvas.drawRoundRect(cardRect, corner, corner, shadowPaint)

        cardRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf)
        canvas.drawRoundRect(cardRect, corner, corner, bgPaint)
        canvas.drawRoundRect(cardRect, corner, corner, borderPaint)

        var cursorY = shadowPadPx + topPadPx

        // Top (conditional): circular road speed limit sign
        val limit = speedLimitKmh
        if (limit != null) {
            val radius = signDiameterPx / 2f
            val signCy = cursorY + radius
            drawLimitSign(canvas, centerX, signCy, radius, limit)
            cursorY += signDiameterPx + signGapBottomPx
        }

        // Middle (always): current speed + compact km/h label below
        val speedBaselineY = cursorY + dp(34f)
        val unitBaselineY = cursorY + dp(49f)
        canvas.drawText(speedKmh.toString(), centerX, speedBaselineY, speedTextPaint)
        canvas.drawText(unitLabel, centerX, unitBaselineY, unitTextPaint)
        cursorY += speedRowHeightPx

        // Bottom (nav only, conditional): compact glowing status dot + "+X min"
        if (trafficState.showDelayRow) {
            cursorY += delayTopMarginPx
            val rowCy = cursorY + delayRowHeightPx / 2f
            val dotRadius = dp(2.5f) // 5dp dot
            val delayText = runCatching {
                context.getString(R.string.route_slower_fmt, trafficState.delayMinutes.coerceAtLeast(1))
            }.getOrDefault("+${trafficState.delayMinutes.coerceAtLeast(1)} min")
            val textW = delayTextPaint.measureText(delayText)
            val groupGap = dp(3.5f)
            val groupW = dotRadius * 2f + groupGap + textW
            val startX = (w - groupW) / 2f

            val dotCx = startX + dotRadius
            canvas.drawCircle(dotCx, rowCy, dp(4f), delayDotHaloPaint)
            canvas.drawCircle(dotCx, rowCy, dotRadius, delayDotPaint)

            val fm = delayTextPaint.fontMetrics
            val textY = rowCy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(delayText, dotCx + dotRadius + groupGap, textY, delayTextPaint)
            cursorY += delayRowHeightPx
        }

        // Bottom (nav only): inset 5dp rounded capsule traffic track
        if (trafficState.showTrafficTrack) {
            cursorY += trackTopMarginPx
            val r = route
            val left = trackInsetHPx + shadowPadPx
            val right = (w - trackInsetHPx - shadowPadPx).coerceAtLeast(left + 1f)
            val top = cursorY
            val bottom = top + trackHeightPx
            val radius = trackHeightPx / 2f
            val trackW = right - left

            trackRect.set(left, top, right, bottom)
            canvas.drawRoundRect(trackRect, radius, radius, trackBgPaint)

            if (r != null) {
                val totalPts = (r.points.size - 1).coerceAtLeast(1)
                val progress = fracForIndex(traversedIndex, totalPts)
                val curX = (left + progress * trackW).coerceIn(left, right)

                if (curX < right) {
                    trackRect.set(curX, top, right, bottom)
                    canvas.drawRoundRect(trackRect, radius, radius, trackClearPaint)
                }

                for (sec in r.trafficSections) {
                    val sIdx = sec.startPointIndex.coerceAtLeast(traversedIndex)
                    val eIdx = sec.endPointIndex.coerceAtLeast(sIdx)
                    if (eIdx <= sIdx) continue
                    val paint = when (sec.level) {
                        CongestionLevel.MODERATE, CongestionLevel.SLOW -> trackModPaint
                        CongestionLevel.HEAVY -> if (sec.delaySeconds >= 300) trackSeverePaint else trackHeavyPaint
                        CongestionLevel.CLEAR -> continue
                    }
                    val xL = (left + fracForIndex(sIdx, totalPts) * trackW).coerceIn(left, right)
                    val xR = (left + fracForIndex(eIdx, totalPts) * trackW).coerceIn(left, right)
                    if (xR > xL) {
                        trackRect.set(xL, top, xR, bottom)
                        canvas.drawRoundRect(trackRect, radius, radius, paint)
                    }
                }

                val cy = top + trackHeightPx / 2f
                val markerRadius = dp(3.5f) // 7dp warm-gold dot
                canvas.drawCircle(curX, cy, markerRadius, progressDotPaint)
                canvas.drawCircle(curX, cy, markerRadius, progressDotStrokePaint)
            }
        }
    }

    private fun drawLimitSign(canvas: Canvas, cx: Float, cy: Float, radius: Float, limit: Int) {
        val scaled = limitSignScale != 1f
        if (scaled) {
            canvas.save()
            canvas.scale(limitSignScale, limitSignScale, cx, cy)
        }
        canvas.drawCircle(cx, cy, radius, limitFillPaint)
        canvas.drawCircle(cx, cy, radius - limitRingPaint.strokeWidth / 2f, limitRingPaint)
        limitTextPaint.textSize = if (limit >= 100) dp(16.5f) else dp(19f)
        val fm = limitTextPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(limit.toString(), cx, textY, limitTextPaint)
        if (scaled) {
            canvas.restore()
        }
    }

    internal companion object {
        const val FIXED_WIDTH_DP = 80f

        const val COLOR_SHADOW = 0x66000000
        const val COLOR_BG_GLASS = 0xF00B221C.toInt()
        const val COLOR_GOLD = 0xFFF2C95A.toInt()
        const val COLOR_TEXT_PRIMARY = 0xFFFFFFFF.toInt()

        const val COLOR_LIGHT_BG = 0xFCFAF7F1.toInt()
        const val COLOR_LIGHT_BORDER = 0xFF0A3D30.toInt()
        const val COLOR_LIGHT_TEXT = 0xFF081914.toInt()
        const val COLOR_LIGHT_UNIT = 0xFF006B52.toInt()

        const val COLOR_AMBER_TEXT = 0xFFFEF3C7.toInt()
        const val COLOR_AMBER_TEXT_LIGHT = 0xFF92400E.toInt()
        const val COLOR_TRAFFIC_MOD_LIGHT = 0xFFB45309.toInt()
        const val COLOR_RED_BG = 0xEB350C10.toInt()
        const val COLOR_RED_TEXT = 0xFFFEE2E2.toInt()

        const val COLOR_TRAFFIC_CLEAR = 0xFF1FD199.toInt()
        const val COLOR_TRAFFIC_MOD = 0xFFFFB300.toInt()
        const val COLOR_TRAFFIC_HEAVY = 0xFFFF3B30.toInt()
        const val COLOR_TRAFFIC_SEVERE = 0xFFD50000.toInt()
        const val COLOR_TRACK_TRAVERSED = 0x449AB0A8.toInt()
        const val COLOR_TRACK_TRAVERSED_LIGHT = 0x441E3A32.toInt()

        const val COLOR_LIMIT_RING = 0xFFD92D20.toInt()
        const val COLOR_LIMIT_TEXT = 0xFF0F172A.toInt()

        fun evaluateTrafficHud(
            speedAlertLevel: SpeedAlertLevel,
            isNavigating: Boolean,
            route: RoutePlan?,
            traversedPointIndex: Int
        ): HudTrafficState {
            if (!isNavigating || route == null) {
                val border = if (speedAlertLevel == SpeedAlertLevel.OVER_RED) {
                    HudBorderStyle.OVERSPEED
                } else {
                    HudBorderStyle.DEFAULT
                }
                return HudTrafficState(
                    showTrafficTrack = false,
                    showDelayRow = false,
                    severity = HudTrafficSeverity.CLEAR,
                    delayMinutes = 0,
                    accentColor = COLOR_TRAFFIC_CLEAR,
                    borderStyle = border
                )
            }

            var hasHeavyAhead = false
            var hasModerateAhead = false
            var upcomingDelaySec = 0
            for (sec in route.trafficSections) {
                if (sec.endPointIndex <= traversedPointIndex) continue
                when (sec.level) {
                    CongestionLevel.HEAVY -> {
                        hasHeavyAhead = true
                        upcomingDelaySec += sec.delaySeconds.coerceAtLeast(0)
                    }
                    CongestionLevel.MODERATE, CongestionLevel.SLOW -> {
                        hasModerateAhead = true
                        upcomingDelaySec += sec.delaySeconds.coerceAtLeast(0)
                    }
                    CongestionLevel.CLEAR -> Unit
                }
            }
            val effectiveDelaySec = maxOf(upcomingDelaySec, route.trafficDelaySeconds.coerceAtLeast(0))
            val delayMinutes = (effectiveDelaySec / 60).coerceAtLeast(0)
            val severity = when {
                hasHeavyAhead || effectiveDelaySec >= 300 -> HudTrafficSeverity.HEAVY
                hasModerateAhead && effectiveDelaySec >= 60 -> HudTrafficSeverity.MODERATE
                effectiveDelaySec >= 60 -> HudTrafficSeverity.MODERATE
                else -> HudTrafficSeverity.CLEAR
            }
            val showDelayRow = effectiveDelaySec >= 60 || hasHeavyAhead
            val accentColor = when (severity) {
                HudTrafficSeverity.HEAVY -> COLOR_TRAFFIC_HEAVY
                HudTrafficSeverity.MODERATE -> COLOR_TRAFFIC_MOD
                HudTrafficSeverity.CLEAR -> COLOR_TRAFFIC_CLEAR
            }
            val borderStyle = when {
                speedAlertLevel == SpeedAlertLevel.OVER_RED -> HudBorderStyle.OVERSPEED
                severity == HudTrafficSeverity.HEAVY -> HudBorderStyle.HEAVY_JAM
                severity == HudTrafficSeverity.MODERATE -> HudBorderStyle.MODERATE_TRAFFIC
                else -> HudBorderStyle.DEFAULT
            }
            return HudTrafficState(
                showTrafficTrack = true,
                showDelayRow = showDelayRow,
                severity = severity,
                delayMinutes = delayMinutes,
                accentColor = accentColor,
                borderStyle = borderStyle
            )
        }

        fun formatDelayLabel(delayMinutes: Int, isArabic: Boolean): String {
            val mins = delayMinutes.coerceAtLeast(1)
            return if (isArabic) "+$mins د" else "+$mins min"
        }
    }
}
