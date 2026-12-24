package com.sahl.maps.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.nav.GeoMath

/**
 * Wide, high-legibility horizontal route traffic progress bar rendered directly on the
 * Android Auto map Surface, positioned safely just above the bottom-left ETA card.
 *
 * Pre-allocates all Paint/RectF objects so draw passes perform zero allocations.
 */
internal class CarRouteTrafficBarView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(v: Float): Float = v * density

    private var isDarkTheme: Boolean = true
    private var isNavigating: Boolean = false
    private var route: RoutePlan? = null
    private var traversedIndex: Int = 0
    private var cumDist: DoubleArray = DoubleArray(0)
    private var totalDistM: Double = 1.0

    private val cardRect = RectF()
    private val trackRect = RectF()

    private val shadowPadPx = dp(2f)
    private val fixedWidthPx = dp(FIXED_WIDTH_DP)
    private val fixedHeightPx = dp(FIXED_HEIGHT_DP)
    private val trackInsetHPx = dp(12f)
    private val trackHeightPx = dp(7f)

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_SHADOW
        style = Paint.Style.FILL
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_BG_GLASS
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudBorderStyle.DEFAULT.color
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }
    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_TRACK_TRAVERSED
        style = Paint.Style.FILL
    }
    private val trackClearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_TRAFFIC_CLEAR
        style = Paint.Style.FILL
    }
    private val trackModPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_TRAFFIC_MOD
        style = Paint.Style.FILL
    }
    private val trackHeavyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_TRAFFIC_HEAVY
        style = Paint.Style.FILL
    }
    private val trackSeverePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_TRAFFIC_SEVERE
        style = Paint.Style.FILL
    }
    private val progressDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_GOLD
        style = Paint.Style.FILL
    }
    private val progressDotStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CarSpeedHudView.COLOR_BG_GLASS
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }

    fun setDarkTheme(isDark: Boolean) {
        if (this.isDarkTheme == isDark) return
        this.isDarkTheme = isDark
        applyThemeColors()
        invalidate()
    }

    private fun applyThemeColors() {
        val bg = if (isDarkTheme) CarSpeedHudView.COLOR_BG_GLASS else CarSpeedHudView.COLOR_LIGHT_BG
        bgPaint.color = bg
        borderPaint.color = if (isDarkTheme) HudBorderStyle.DEFAULT.color else CarSpeedHudView.COLOR_LIGHT_BORDER
        trackBgPaint.color = if (isDarkTheme) {
            CarSpeedHudView.COLOR_TRACK_TRAVERSED
        } else {
            CarSpeedHudView.COLOR_TRACK_TRAVERSED_LIGHT
        }
        progressDotStrokePaint.color = bg
    }

    fun update(
        route: RoutePlan?,
        traversedPointIndex: Int,
        isNavigating: Boolean
    ) {
        val routeChanged = this.route !== route
        if (!routeChanged &&
            this.traversedIndex == traversedPointIndex &&
            this.isNavigating == isNavigating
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
        this.traversedIndex = traversedPointIndex
        this.isNavigating = isNavigating
        invalidate()
    }

    internal val hasActiveRoute: Boolean
        get() = isNavigating && route != null && route!!.points.size >= 2

    private fun fracForIndex(idx: Int, totalPts: Int): Float {
        if (cumDist.isNotEmpty()) {
            val safe = idx.coerceIn(0, cumDist.lastIndex)
            return (cumDist[safe] / totalDistM).toFloat().coerceIn(0f, 1f)
        }
        return (idx.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            fixedWidthPx.toInt(),
            (fixedHeightPx + shadowPadPx * 2f).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = route ?: return
        if (!isNavigating) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val strokeHalf = borderPaint.strokeWidth / 2f
        val corner = (h - shadowPadPx * 2f) / 2f

        cardRect.set(shadowPadPx, shadowPadPx, w - shadowPadPx, h - shadowPadPx)
        canvas.drawRoundRect(cardRect, corner, corner, shadowPaint)

        cardRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf)
        canvas.drawRoundRect(cardRect, corner, corner, bgPaint)
        canvas.drawRoundRect(cardRect, corner, corner, borderPaint)

        val left = trackInsetHPx + shadowPadPx
        val right = (w - trackInsetHPx - shadowPadPx).coerceAtLeast(left + 1f)
        val cy = h / 2f
        val top = cy - trackHeightPx / 2f
        val bottom = cy + trackHeightPx / 2f
        val radius = trackHeightPx / 2f
        val trackW = right - left

        trackRect.set(left, top, right, bottom)
        canvas.drawRoundRect(trackRect, radius, radius, trackBgPaint)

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

        val markerRadius = dp(4.5f)
        canvas.drawCircle(curX, cy, markerRadius, progressDotPaint)
        canvas.drawCircle(curX, cy, markerRadius, progressDotStrokePaint)
    }

    internal companion object {
        const val FIXED_WIDTH_DP = 176f
        const val FIXED_HEIGHT_DP = 24f
    }
}
