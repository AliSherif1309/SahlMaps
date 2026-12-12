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
 * Slim Waze-style vertical live trip traffic bar (6dp track + gold current-position marker)
 * docked along the map edge during active navigation.
 * Bottom = start/current progress, Top = destination.
 */
class TripTrafficBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var route: RoutePlan? = null
    private var traversedIndex: Int = 0

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6618221F")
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
    private val heavyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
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

    fun update(route: RoutePlan?, traversedPointIndex: Int) {
        if (this.route === route && this.traversedIndex == traversedPointIndex) return
        this.route = route
        this.traversedIndex = traversedPointIndex
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = route ?: return
        val totalPts = (r.points.size - 1).coerceAtLeast(1)
        val dp = resources.displayMetrics.density
        val barWidth = 6f * dp
        val cx = width / 2f
        val left = cx - barWidth / 2f
        val right = cx + barWidth / 2f
        val topPad = 8f * dp
        val bottomPad = 8f * dp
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

        // Gold current-position marker dot
        val dotRadius = 5.5f * dp
        canvas.drawCircle(cx, curY, dotRadius, goldFillPaint)
        canvas.drawCircle(cx, curY, dotRadius, emeraldStrokePaint)
    }
}
