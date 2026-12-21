package com.sahl.maps.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.DisplayMetrics
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint

/**
 * Renders a crisp LTR lane-guidance strip bitmap for Android Auto's `Step.Builder.setLanesImage`.
 * Recommended lanes glow in Sahl warm white/gold; non-recommended lanes sit muted in slate grey.
 * Required by Car App Library 1.7.0 whenever `Step.addLane(...)` is called.
 */
internal object CarLaneGuidanceRenderer {

    private const val LANE_WIDTH_PX = 52
    private const val STRIP_HEIGHT_PX = 68

    fun buildLanesIcon(lanes: List<LaneHint>): CarIcon? {
        val valid = lanes.filter { it.directions.isNotEmpty() }.take(8)
        if (valid.isEmpty()) return null
        val bmp = buildLanesBitmap(valid)
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    internal fun buildLanesBitmap(lanes: List<LaneHint>): Bitmap {
        val width = (lanes.size * LANE_WIDTH_PX).coerceAtLeast(LANE_WIDTH_PX)
        val bmp = Bitmap.createBitmap(width, STRIP_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        bmp.density = DisplayMetrics.DENSITY_XHIGH
        val canvas = Canvas(bmp)

        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(75, 255, 255, 255)
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }
        val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFFF")
            strokeWidth = 5.5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val activeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5BC54")
            style = Paint.Style.FILL
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 220, 232, 228)
            strokeWidth = 4.5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val mutedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 220, 232, 228)
            style = Paint.Style.FILL
        }

        lanes.forEachIndexed { idx, hint ->
            val left = idx * LANE_WIDTH_PX.toFloat()
            val cx = left + LANE_WIDTH_PX / 2f
            if (idx > 0) {
                canvas.drawLine(left, 10f, left, STRIP_HEIGHT_PX - 10f, dividerPaint)
            }
            val stroke = if (hint.recommended) activePaint else mutedPaint
            val fill = if (hint.recommended) activeFill else mutedFill
            for (dir in hint.directions.distinct()) {
                drawArrow(canvas, cx, STRIP_HEIGHT_PX - 10f, dir, stroke, fill)
            }
        }
        return bmp
    }

    private fun drawArrow(
        canvas: Canvas,
        cx: Float,
        baseY: Float,
        dir: LaneArrow,
        stroke: Paint,
        fill: Paint
    ) {
        val stemPath = Path()
        val headPath = Path()
        when (dir) {
            LaneArrow.STRAIGHT -> {
                stemPath.moveTo(cx, baseY)
                stemPath.lineTo(cx, 18f)
                headPath.moveTo(cx, 8f)
                headPath.lineTo(cx - 9f, 22f)
                headPath.lineTo(cx + 9f, 22f)
                headPath.close()
            }
            LaneArrow.RIGHT -> {
                stemPath.moveTo(cx - 4f, baseY)
                stemPath.lineTo(cx - 4f, 32f)
                stemPath.quadTo(cx - 4f, 24f, cx + 10f, 24f)
                headPath.moveTo(cx + 19f, 24f)
                headPath.lineTo(cx + 7f, 16f)
                headPath.lineTo(cx + 7f, 32f)
                headPath.close()
            }
            LaneArrow.LEFT -> {
                stemPath.moveTo(cx + 4f, baseY)
                stemPath.lineTo(cx + 4f, 32f)
                stemPath.quadTo(cx + 4f, 24f, cx - 10f, 24f)
                headPath.moveTo(cx - 19f, 24f)
                headPath.lineTo(cx - 7f, 16f)
                headPath.lineTo(cx - 7f, 32f)
                headPath.close()
            }
            LaneArrow.SLIGHT_RIGHT -> {
                stemPath.moveTo(cx - 4f, baseY)
                stemPath.lineTo(cx - 4f, 38f)
                stemPath.lineTo(cx + 9f, 20f)
                headPath.moveTo(cx + 15f, 11f)
                headPath.lineTo(cx + 1f, 16f)
                headPath.lineTo(cx + 12f, 25f)
                headPath.close()
            }
            LaneArrow.SLIGHT_LEFT -> {
                stemPath.moveTo(cx + 4f, baseY)
                stemPath.lineTo(cx + 4f, 38f)
                stemPath.lineTo(cx - 9f, 20f)
                headPath.moveTo(cx - 15f, 11f)
                headPath.lineTo(cx - 1f, 16f)
                headPath.lineTo(cx - 12f, 25f)
                headPath.close()
            }
            LaneArrow.UTURN -> {
                stemPath.moveTo(cx + 7f, baseY)
                stemPath.lineTo(cx + 7f, 26f)
                stemPath.quadTo(cx + 7f, 13f, cx - 3f, 13f)
                stemPath.quadTo(cx - 13f, 13f, cx - 13f, 26f)
                stemPath.lineTo(cx - 13f, 38f)
                headPath.moveTo(cx - 13f, 47f)
                headPath.lineTo(cx - 21f, 35f)
                headPath.lineTo(cx - 5f, 35f)
                headPath.close()
            }
        }
        canvas.drawPath(stemPath, stroke)
        canvas.drawPath(headPath, fill)
    }
}
