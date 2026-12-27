package com.sahl.maps.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.DisplayMetrics
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.nav.LaneGuidancePolicy

/**
 * Renders a crisp LTR lane-guidance strip bitmap for Android Auto's `Step.Builder.setLanesImage`.
 * Recommended lanes sit on a clean rounded emerald/gold pill highlight; non-recommended lanes
 * sit muted in slate grey. Bitmaps are cached by canonical lane signature to eliminate redraws
 * across 1 Hz navigation ticks.
 * Required by Car App Library 1.7.0 whenever `Step.addLane(...)` is called.
 */
internal object CarLaneGuidanceRenderer {

    private const val LANE_WIDTH_PX = 52
    private const val STRIP_HEIGHT_PX = 68
    private const val MAX_CACHE_ENTRIES = 24

    internal const val COLOR_RECOMMENDED_PILL_FILL = 0x4D10B981
    internal const val COLOR_RECOMMENDED_PILL_STROKE = 0xB3E5BC54.toInt()
    internal const val COLOR_RECOMMENDED_ARROW_STEM = 0xFFFFFFFF.toInt()
    internal const val COLOR_RECOMMENDED_ARROW_HEAD = 0xFFE5BC54.toInt()
    internal const val COLOR_MUTED_LANE = 0xFF6A7F78.toInt()

    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    internal fun computeLaneSignature(
        lanes: List<LaneHint>,
        maneuver: ManeuverKind? = null
    ): String {
        val sb = StringBuilder(lanes.size * 12 + 4)
        if (maneuver != null) {
            sb.append('m').append(maneuver.ordinal).append('#')
        }
        lanes.forEachIndexed { idx, hint ->
            if (idx > 0) sb.append('|')
            sb.append(if (hint.recommended) 'R' else 'M')
            sb.append(':')
            val dirs = hint.directions.distinct().sortedBy { it.ordinal }
            dirs.forEachIndexed { dIdx, dir ->
                if (dIdx > 0) sb.append(',')
                sb.append(dir.ordinal)
            }
        }
        return sb.toString()
    }

    @Synchronized
    internal fun clearCache() {
        bitmapCache.clear()
    }

    @Synchronized
    internal fun cacheSize(): Int = bitmapCache.size

    fun buildLanesIcon(lanes: List<LaneHint>, maneuver: ManeuverKind? = null): CarIcon? {
        val valid = lanes.filter { it.directions.isNotEmpty() }.take(8)
        if (valid.isEmpty()) return null
        val bmp = buildLanesBitmap(valid, maneuver)
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    @Synchronized
    internal fun buildLanesBitmap(lanes: List<LaneHint>, maneuver: ManeuverKind? = null): Bitmap {
        val signature = computeLaneSignature(lanes, maneuver)
        val cached = bitmapCache[signature]
        if (cached != null && !cached.isRecycled) {
            return cached
        }

        val width = (lanes.size * LANE_WIDTH_PX).coerceAtLeast(LANE_WIDTH_PX)
        val bmp = Bitmap.createBitmap(width, STRIP_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        bmp.density = DisplayMetrics.DENSITY_XHIGH
        val canvas = Canvas(bmp)
        drawLanes(canvas, lanes, maneuver)

        bitmapCache[signature] = bmp
        return bmp
    }

    internal fun drawLanes(canvas: Canvas, lanes: List<LaneHint>, maneuver: ManeuverKind? = null) {
        val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_RECOMMENDED_PILL_FILL
            style = Paint.Style.FILL
        }
        val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_RECOMMENDED_PILL_STROKE
            strokeWidth = 1.6f
            style = Paint.Style.STROKE
        }
        val pillRect = RectF()
        val pillRadius = 12f

        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(75, 255, 255, 255)
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }
        val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_RECOMMENDED_ARROW_STEM
            strokeWidth = 5.5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val activeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_RECOMMENDED_ARROW_HEAD
            style = Paint.Style.FILL
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_MUTED_LANE
            strokeWidth = 4.5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val mutedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_MUTED_LANE
            style = Paint.Style.FILL
        }

        lanes.forEachIndexed { idx, hint ->
            val left = idx * LANE_WIDTH_PX.toFloat()
            val cx = left + LANE_WIDTH_PX / 2f
            if (idx > 0) {
                canvas.drawLine(left, 10f, left, STRIP_HEIGHT_PX - 10f, dividerPaint)
            }
            if (hint.recommended) {
                pillRect.set(left + 4f, 4f, left + LANE_WIDTH_PX - 4f, STRIP_HEIGHT_PX - 4f)
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillFillPaint)
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillStrokePaint)
            }
            val distinctDirs = hint.directions.distinct()
            val anyMatchesManeuver = hint.recommended &&
                maneuver != null &&
                distinctDirs.any { LaneGuidancePolicy.matchesManeuverDirection(it, maneuver) }
            for (dir in distinctDirs) {
                val emphasize = hint.recommended &&
                    (!anyMatchesManeuver || LaneGuidancePolicy.matchesManeuverDirection(dir, maneuver!!))
                val stroke = if (emphasize) activePaint else mutedPaint
                val fill = if (emphasize) activeFill else mutedFill
                drawArrow(canvas, cx, STRIP_HEIGHT_PX - 10f, dir, stroke, fill)
            }
        }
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
