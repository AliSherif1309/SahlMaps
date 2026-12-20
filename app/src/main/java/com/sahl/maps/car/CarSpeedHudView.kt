package com.sahl.maps.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.aly.typography.ArabicFonts
import com.sahl.maps.R
import com.sahl.maps.nav.SpeedAlertLevel
import com.sahl.maps.nav.SpeedHudPolicy

/**
 * Crisp, high-contrast Sahl-styled Speed (km/h) + Road Speed Limit HUD badge rendered
 * inside Android Auto's unobstructed `stableArea` on the Car VirtualDisplay.
 *
 * Pre-allocates all Paint/RectF objects so draw passes perform zero allocations.
 */
internal class CarSpeedHudView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(v: Float): Float = v * density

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

    fun setDarkTheme(isDark: Boolean) {
        if (this.isDarkTheme == isDark) return
        this.isDarkTheme = isDark
        if (alertLevel == SpeedAlertLevel.NORMAL) {
            bgPaint.color = if (isDark) COLOR_BG_OUTER else COLOR_LIGHT_BG_OUTER
            innerPaint.color = if (isDark) COLOR_BG_INNER else COLOR_LIGHT_BG_INNER
            borderPaint.color = if (isDark) COLOR_GOLD else COLOR_LIGHT_BORDER
            speedTextPaint.color = if (isDark) COLOR_TEXT_PRIMARY else COLOR_LIGHT_TEXT
            unitTextPaint.color = if (isDark) COLOR_GOLD else COLOR_LIGHT_UNIT
            invalidate()
        }
    }

    private val cardRect = RectF()
    private val innerRect = RectF()

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_SHADOW
        style = Paint.Style.FILL
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_BG_OUTER
        style = Paint.Style.FILL
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_BG_INNER
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GOLD
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = boldTypeface
        textSize = dp(28f)
    }
    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GOLD
        textAlign = Paint.Align.CENTER
        typeface = mediumTypeface
        textSize = dp(10.5f)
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
        textSize = dp(18f)
    }

    private val speedBoxWidthPx = dp(74f)
    private val signDiameterPx = dp(52f)
    private val gapPx = dp(10f)
    private val padHPx = dp(10f)
    private val padVPx = dp(8f)
    private val hudHeightPx = dp(68f)

    fun update(speedKmh: Int, speedLimitKmh: Int?) {
        val safeSpeed = speedKmh.coerceAtLeast(0)
        val safeLimit = speedLimitKmh?.takeIf { it > 0 }
        val nextLevel = SpeedHudPolicy.alertLevel(safeSpeed, safeLimit)
        val limitPresenceChanged = (this.speedLimitKmh == null) != (safeLimit == null)
        if (this.speedKmh == safeSpeed && this.speedLimitKmh == safeLimit && this.alertLevel == nextLevel) {
            return
        }
        this.speedKmh = safeSpeed
        this.speedLimitKmh = safeLimit
        this.alertLevel = nextLevel

        when (nextLevel) {
            SpeedAlertLevel.NORMAL -> {
                bgPaint.color = if (isDarkTheme) COLOR_BG_OUTER else COLOR_LIGHT_BG_OUTER
                innerPaint.color = if (isDarkTheme) COLOR_BG_INNER else COLOR_LIGHT_BG_INNER
                borderPaint.color = if (isDarkTheme) COLOR_GOLD else COLOR_LIGHT_BORDER
                speedTextPaint.color = if (isDarkTheme) COLOR_TEXT_PRIMARY else COLOR_LIGHT_TEXT
                unitTextPaint.color = if (isDarkTheme) COLOR_GOLD else COLOR_LIGHT_UNIT
            }
            SpeedAlertLevel.WARNING_AMBER -> {
                bgPaint.color = COLOR_AMBER_BG
                innerPaint.color = COLOR_AMBER_INNER
                borderPaint.color = COLOR_AMBER_ACCENT
                speedTextPaint.color = COLOR_AMBER_TEXT
                unitTextPaint.color = COLOR_AMBER_ACCENT
            }
            SpeedAlertLevel.OVER_RED -> {
                bgPaint.color = COLOR_RED_BG
                innerPaint.color = COLOR_RED_INNER
                borderPaint.color = COLOR_RED_ACCENT
                speedTextPaint.color = COLOR_RED_TEXT
                unitTextPaint.color = COLOR_RED_ACCENT
            }
        }
        if (limitPresenceChanged) {
            requestLayout()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hasLimit = speedLimitKmh != null
        val contentW = if (hasLimit) {
            padHPx * 2f + speedBoxWidthPx + gapPx + signDiameterPx
        } else {
            padHPx * 2f + speedBoxWidthPx
        }
        setMeasuredDimension(
            (contentW + dp(4f)).toInt(),
            (hudHeightPx + dp(4f)).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val strokeHalf = borderPaint.strokeWidth / 2f
        val corner = dp(18f)

        cardRect.set(dp(2f), dp(2f), w - dp(2f), h - dp(2f))
        canvas.drawRoundRect(cardRect, corner, corner, shadowPaint)

        cardRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf)
        canvas.drawRoundRect(cardRect, corner, corner, bgPaint)

        innerRect.set(
            cardRect.left + dp(3f),
            cardRect.top + dp(3f),
            cardRect.right - dp(3f),
            cardRect.bottom - dp(3f)
        )
        canvas.drawRoundRect(innerRect, corner - dp(3f), corner - dp(3f), innerPaint)
        canvas.drawRoundRect(cardRect, corner, corner, borderPaint)

        val speedCenterX = padHPx + speedBoxWidthPx / 2f
        val speedBaselineY = h * 0.54f
        canvas.drawText(speedKmh.toString(), speedCenterX, speedBaselineY, speedTextPaint)
        canvas.drawText(unitLabel, speedCenterX, h - padVPx - dp(3f), unitTextPaint)

        val limit = speedLimitKmh
        if (limit != null) {
            val radius = signDiameterPx / 2f
            val cx = padHPx + speedBoxWidthPx + gapPx + radius
            val cy = h / 2f
            drawLimitSign(canvas, cx, cy, radius, limit)
        }
    }

    private val limitCaptionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_LIMIT_TEXT
        textAlign = Paint.Align.CENTER
        typeface = boldTypeface
        textSize = dp(7.5f)
    }

    private fun drawLimitSign(canvas: Canvas, cx: Float, cy: Float, radius: Float, limit: Int) {
        canvas.drawCircle(cx, cy, radius, limitFillPaint)
        canvas.drawCircle(cx, cy, radius - limitRingPaint.strokeWidth / 2f, limitRingPaint)
        val fm = limitTextPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(limit.toString(), cx, textY, limitTextPaint)
    }

    private companion object {
        const val COLOR_SHADOW = 0x55000000
        const val COLOR_BG_OUTER = 0xEB091E18.toInt()
        const val COLOR_BG_INNER = 0xF00E2A22.toInt()
        const val COLOR_GOLD = 0xFFE5BC54.toInt()
        const val COLOR_TEXT_PRIMARY = 0xFFF7FBF9.toInt()

        const val COLOR_LIGHT_BG_OUTER = 0xF2FAF7F0.toInt()
        const val COLOR_LIGHT_BG_INNER = 0xF5FFFFFF.toInt()
        const val COLOR_LIGHT_BORDER = 0xFF0E4D3B.toInt()
        const val COLOR_LIGHT_TEXT = 0xFF0F2620.toInt()
        const val COLOR_LIGHT_UNIT = 0xFF0E6B53.toInt()

        const val COLOR_AMBER_BG = 0xEB2B1D06.toInt()
        const val COLOR_AMBER_INNER = 0xF03A2708.toInt()
        const val COLOR_AMBER_ACCENT = 0xFFF59E0B.toInt()
        const val COLOR_AMBER_TEXT = 0xFFFEF3C7.toInt()

        const val COLOR_RED_BG = 0xEB350C10.toInt()
        const val COLOR_RED_INNER = 0xF0481117.toInt()
        const val COLOR_RED_ACCENT = 0xFFEF4444.toInt()
        const val COLOR_RED_TEXT = 0xFFFEE2E2.toInt()

        const val COLOR_LIMIT_RING = 0xFFD92D20.toInt()
        const val COLOR_LIMIT_TEXT = 0xFF0F172A.toInt()
    }
}
