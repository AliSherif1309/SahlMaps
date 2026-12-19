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
    private var traversedIndex: Int = 0
    private var isDarkTheme: Boolean = true

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC141F1C")
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4DD4A359")
        style = Paint.Style.STROKE
        strokeWidth = 1f * resources.displayMetrics.density
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#559AB0A8")
        style = Paint.Style.FILL
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }
    private val modPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val slowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F97316")
        style = Paint.Style.FILL
    }
    private val heavyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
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

    fun setDarkTheme(isDark: Boolean) {
        if (this.isDarkTheme == isDark) return
        this.isDarkTheme = isDark
        pillBgPaint.color = Color.parseColor(if (isDark) "#CC141F1C" else "#E6FAF7F0")
        pillStrokePaint.color = Color.parseColor(if (isDark) "#4DD4A359" else "#330E4D3B")
        invalidate()
    }

    fun update(route: RoutePlan?, traversedPointIndex: Int) {
        if (this.route === route && this.traversedIndex == traversedPointIndex) return
        this.route = route
        this.traversedIndex = traversedPointIndex
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val r = route ?: return
        val totalPts = (r.points.size - 1).coerceAtLeast(1)
        val dp = resources.displayMetrics.density

        // Frosted pill backdrop
        val pillInset = 1f * dp
        rect.set(pillInset, pillInset, width - pillInset, height - pillInset)
        val pillRadius = (width - 2f * pillInset) / 2f
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillBgPaint)
        canvas.drawRoundRect(rect, pillRadius, pillRadius, pillStrokePaint)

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

        // Progress fraction [0..1] from bottom (start) to top (destination)
        val progress = (traversedIndex.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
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
                CongestionLevel.HEAVY -> heavyPaint
                CongestionLevel.CLEAR -> continue
            }
            val startFrac = (sIdx.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
            val endFrac = (eIdx.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
            val yBottom = (height - bottomPad) - startFrac * trackHeight
            val yTop = (height - bottomPad) - endFrac * trackHeight
            rect.set(left, yTop, right, yBottom)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }

        // Destination target dot at top
        canvas.drawCircle(cx, topPad, 3.2f * dp, goldFillPaint)

        // Soft glowing gold halo + current-position marker dot
        val dotRadius = 5.5f * dp
        canvas.drawCircle(cx, curY, 8.5f * dp, goldHaloPaint)
        canvas.drawCircle(cx, curY, dotRadius, goldFillPaint)
        canvas.drawCircle(cx, curY, dotRadius, emeraldStrokePaint)
    }
}
