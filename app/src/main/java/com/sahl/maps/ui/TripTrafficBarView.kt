package com.sahl.maps.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.RoutePlan

/**
 * Slim Waze-style vertical live trip traffic bar inside a frosted pill container
 * docked along the map edge during active navigation.
 * Bottom = start/current progress, Top = destination.
 */
class TripTrafficBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var route: RoutePlan? = null
    private var cumDist: DoubleArray = DoubleArray(0)
    private var totalDistM: Double = 1.0
    private var traversedIndex: Int = 0
    private var isDarkTheme: Boolean = true
    private var isHorizontal: Boolean = false

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC141F1C")
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#254A3E")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * resources.displayMetrics.density
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * resources.displayMetrics.density
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#559AB0A8")
        style = Paint.Style.FILL
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1FD199")
        style = Paint.Style.FILL
    }
    private val modPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB300")
        style = Paint.Style.FILL
    }
    private val slowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB300")
        style = Paint.Style.FILL
    }
    private val heavyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF3B30")
        style = Paint.Style.FILL
    }
    private val severePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D50000")
        style = Paint.Style.FILL
    }
    private val goldHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4BD4A359")
        style = Paint.Style.FILL
    }
    private val goldFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D4A359")
        style = Paint.Style.FILL
    }
    private val emeraldStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0E4D3B")
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }

    private val rect = RectF()

    fun setHorizontal(horizontal: Boolean) {
        if (this.isHorizontal == horizontal) return
        this.isHorizontal = horizontal
        invalidate()
    }

    fun setDarkTheme(isDark: Boolean) {
        if (this.isDarkTheme == isDark) return
        this.isDarkTheme = isDark
        pillBgPaint.color = Color.parseColor(if (isDark) "#D90A1B16" else "#F0FAF7F0")
        pillStrokePaint.color = Color.parseColor(if (isDark) "#254A3E" else "#330E4D3B")
        innerRimPaint.color = Color.parseColor(if (isDark) "#24FFFFFF" else "#B8FFFFFF")
        trackPaint.color = Color.parseColor(if (isDark) "#559AB0A8" else "#441E3A32")
        invalidate()
    }

    fun update(route: RoutePlan?, traversedPointIndex: Int) {
        if (this.route === route && this.traversedIndex == traversedPointIndex) return
        if (this.route !== route) {
            this.route = route
            val pts = route?.points.orEmpty()
            if (pts.size >= 2) {
                val arr = DoubleArray(pts.size)
                for (i in 0 until pts.lastIndex) {
                    arr[i + 1] = arr[i] + com.sahl.maps.nav.GeoMath.distanceMeters(pts[i], pts[i + 1])
                }
                cumDist = arr
                totalDistM = arr.last().coerceAtLeast(1.0)
            } else {
                cumDist = DoubleArray(0)
                totalDistM = 1.0
            }
        }
        this.traversedIndex = traversedPointIndex
        invalidate()
    }

    private fun fracForIndex(idx: Int, totalPts: Int): Float {
        if (cumDist.isNotEmpty()) {
            val safe = idx.coerceIn(0, cumDist.lastIndex)
            return (cumDist[safe] / totalDistM).toFloat().coerceIn(0f, 1f)
        }
        return (idx.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val r = route ?: return
        val totalPts = (r.points.size - 1).coerceAtLeast(1)
        val dp = resources.displayMetrics.density

        if (isHorizontal) {
            drawHorizontal(canvas, r, totalPts, dp)
            return
        }

        // Frosted pill backdrop
        val pillInset = 1f * dp
        rect.set(pillInset, pillInset, width - pillInset, height - pillInset)
        val pillRadius = (width - 2f * pillInset) / 2f
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillBgPaint)
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillStrokePaint)
        val rimInset = pillInset + 1.2f * dp
        rect.set(rimInset, rimInset, width - rimInset, height - rimInset)
        canvas.drawRoundRect(rect, (pillRadius - 1.2f * dp).coerceAtLeast(0f), (pillRadius - 1.2f * dp).coerceAtLeast(0f), innerRimPaint)

        val barWidth = 6f * dp
        val cx = width / 2f
        val left = cx - barWidth / 2f
        val right = cx + barWidth / 2f
        val topPad = 12f * dp
        val bottomPad = 12f * dp
        val trackHeight = (height - topPad - bottomPad).coerceAtLeast(1f)
        val radius = barWidth / 2f

        // Background track (already traversed dimmed)
        rect.set(left, topPad, right, height - bottomPad)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        // Distance-proportional progress fraction [0..1] from bottom (start) to top (destination)
        val progress = fracForIndex(traversedIndex, totalPts)
        val curY = (height - bottomPad) - progress * trackHeight

        // Draw remaining route base in emerald green (from curY up to topPad)
        if (curY > topPad) {
            rect.set(left, topPad, right, curY)
            canvas.drawRoundRect(rect, radius, radius, clearPaint)
        }

        // Overlay TomTom traffic congestion sections ahead of current position
        for (sec in r.trafficSections) {
            val sIdx = sec.startPointIndex.coerceAtLeast(traversedIndex)
            val eIdx = sec.endPointIndex.coerceAtLeast(sIdx)
            if (eIdx <= sIdx) continue
            val paint = when (sec.level) {
                CongestionLevel.MODERATE -> modPaint
                CongestionLevel.SLOW -> slowPaint
                CongestionLevel.HEAVY -> if (sec.delaySeconds >= 300) severePaint else heavyPaint
                CongestionLevel.CLEAR -> continue
            }
            val startFrac = fracForIndex(sIdx, totalPts)
            val endFrac = fracForIndex(eIdx, totalPts)
            val yBottom = ((height - bottomPad) - startFrac * trackHeight).coerceIn(topPad, height - bottomPad)
            val yTop = ((height - bottomPad) - endFrac * trackHeight).coerceIn(topPad, height - bottomPad)
            if (yBottom > yTop) {
                rect.set(left, yTop, right, yBottom)
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
        }

        // Destination target halo + dot at top
        canvas.drawCircle(cx, topPad, 5.4f * dp, goldHaloPaint)
        canvas.drawCircle(cx, topPad, 3.3f * dp, goldFillPaint)

        // Soft glowing gold halo + current-position marker dot
        val dotRadius = 5.5f * dp
        canvas.drawCircle(cx, curY, 8.5f * dp, goldHaloPaint)
        canvas.drawCircle(cx, curY, dotRadius, goldFillPaint)
        canvas.drawCircle(cx, curY, dotRadius, emeraldStrokePaint)
    }

    private fun drawHorizontal(canvas: Canvas, r: RoutePlan, totalPts: Int, dp: Float) {
        val pillInset = 0.8f * dp
        rect.set(pillInset, pillInset, width - pillInset, height - pillInset)
        val pillRadius = (height - 2f * pillInset) / 2f
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillBgPaint)
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillStrokePaint)
        val rimInset = pillInset + 1.2f * dp
        rect.set(rimInset, rimInset, width - rimInset, height - rimInset)
        canvas.drawRoundRect(rect, (pillRadius - 1.2f * dp).coerceAtLeast(0f), (pillRadius - 1.2f * dp).coerceAtLeast(0f), innerRimPaint)

        val barHeight = 5.5f * dp
        val cy = height / 2f
        val top = cy - barHeight / 2f
        val bottom = cy + barHeight / 2f
        val leftPad = 10f * dp
        val rightPad = 10f * dp
        val trackWidth = (width - leftPad - rightPad).coerceAtLeast(1f)
        val radius = barHeight / 2f

        // Background track (already traversed dimmed)
        rect.set(leftPad, top, width - rightPad, bottom)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        // Distance-proportional progress fraction [0..1] from left (start) to right (destination)
        val progress = fracForIndex(traversedIndex, totalPts)
        val curX = leftPad + progress * trackWidth

        // Remaining route base in vivid emerald (curX to right end)
        if (curX < width - rightPad) {
            rect.set(curX, top, width - rightPad, bottom)
            canvas.drawRoundRect(rect, radius, radius, clearPaint)
        }

        // Overlay TomTom traffic congestion sections ahead of current position
        for (sec in r.trafficSections) {
            val sIdx = sec.startPointIndex.coerceAtLeast(traversedIndex)
            val eIdx = sec.endPointIndex.coerceAtLeast(sIdx)
            if (eIdx <= sIdx) continue
            val paint = when (sec.level) {
                CongestionLevel.MODERATE -> modPaint
                CongestionLevel.SLOW -> slowPaint
                CongestionLevel.HEAVY -> if (sec.delaySeconds >= 300) severePaint else heavyPaint
                CongestionLevel.CLEAR -> continue
            }
            val startFrac = fracForIndex(sIdx, totalPts)
            val endFrac = fracForIndex(eIdx, totalPts)
            val xLeft = (leftPad + startFrac * trackWidth).coerceIn(leftPad, width - rightPad)
            val xRight = (leftPad + endFrac * trackWidth).coerceIn(leftPad, width - rightPad)
            if (xRight > xLeft) {
                rect.set(xLeft, top, xRight, bottom)
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
        }

        // Destination dot on the right
        canvas.drawCircle(width - rightPad, cy, 2.8f * dp, goldFillPaint)

        // Current-position glowing gold dot
        val dotRadius = 4.6f * dp
        canvas.drawCircle(curX, cy, 6.8f * dp, goldHaloPaint)
        canvas.drawCircle(curX, cy, dotRadius, goldFillPaint)
        canvas.drawCircle(curX, cy, dotRadius, emeraldStrokePaint)
    }
}
