package com.sahl.maps.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.aly.typography.ArabicFonts
import com.sahl.maps.R
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.nav.HighwayExitHelper
import com.sahl.maps.nav.LaneGuidancePolicy
import kotlin.math.ceil

/**
 * Renders a crisp, high-contrast Qatar-style overhead highway gantry signboard Bitmap
 * for Android Auto's official `RoutingInfo.Builder.setJunctionImage(CarIcon)` API.
 *
 * Two-panel layout:
 * - Straight / Continue panel (Qatar highway blue `#0E4D7A`): upward vector arrow + current road name.
 * - Your Exit / Turn panel (highlighted Qatar highway green `#0B6B46` with Sahl Gold `#E5BC54`
 *   border & exit shield pill): directional exit/branch vector arrow + `EXIT 14` badge + signpost.
 *
 * Uses pure Canvas/Path vector drawing (zero emoji/Unicode chrome) and LRU caching so
 * repeated template refreshes allocate zero extra bitmaps.
 */
internal object CarJunctionSignRenderer {

    internal const val JUNCTION_SIGN_MAX_DISTANCE_M = 800

    internal const val COLOR_GANTRY_BG = 0xFF091E18.toInt()
    internal const val COLOR_GANTRY_BEAM = 0xFF1A3A30.toInt()
    internal const val COLOR_STRAIGHT_PANEL = 0xFF0E4D7A.toInt()
    internal const val COLOR_EXIT_PANEL = 0xFF0B6B46.toInt()
    internal const val COLOR_SAHL_GOLD = 0xFFE5BC54.toInt()
    internal const val COLOR_WHITE = 0xFFFFFFFF.toInt()
    internal const val COLOR_DARK_TEXT = 0xFF091E18.toInt()

    internal const val SIGN_WIDTH_PX = 480
    internal const val SIGN_HEIGHT_PX = 220

    private const val MAX_CACHE_ENTRIES = 16

    internal data class JunctionSignSpec(
        val isLeftExit: Boolean,
        val exitBadge: String,
        val exitSignpost: String,
        val straightRoadName: String,
        val isArabic: Boolean,
        val exitOrdinalBadge: String = "",
        val splitFollowUpText: String = "",
        val splitFollowUpIsLeft: Boolean? = null,
        val laneSummaryText: String = "",
        val lanes: List<LaneHint> = emptyList(),
        val optimalLaneIndices: Set<Int> = emptySet()
    )

    private val bitmapCache = object : LinkedHashMap<JunctionSignSpec, Bitmap>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<JunctionSignSpec, Bitmap>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    @Synchronized
    internal fun clearCache() {
        bitmapCache.clear()
    }

    /**
     * Resolves a [JunctionSignSpec] when approaching a highway exit, ramp, or fork within
     * [JUNCTION_SIGN_MAX_DISTANCE_M] (`~800 m`) and exit number or signpost/branch data is present.
     * Returns `null` once past the exit/fork or outside the approach window so Android Auto
     * clears the junction image cleanly.
     */
    internal fun resolveSpec(
        st: NavState,
        context: Context? = null
    ): JunctionSignSpec? {
        if (st.mode != NavMode.NAVIGATING || st.isRerouting) return null
        val step = st.currentStep ?: return null
        if (st.distanceToNextStepMeters !in 1..JUNCTION_SIGN_MAX_DISTANCE_M) return null
        if (step.maneuver == ManeuverKind.ROUNDABOUT ||
            step.maneuver == ManeuverKind.ARRIVE ||
            step.maneuver == ManeuverKind.DEPART
        ) {
            return null
        }

        val isArabic = context?.resources?.configuration?.locales?.get(0)?.language?.equals("ar", ignoreCase = true)
            ?: HighwayExitHelper.inferArabicFromStep(step)

        val exitBadge = HighwayExitHelper.formatPhoneBadge(step, isArabic).orEmpty()
        val exitSignpost = HighwayExitHelper.resolveStepExitSignpost(step)
        val multiExit = LaneGuidancePolicy.resolveMultiExitGuidance(
            step = step,
            nextStep = st.nextStep,
            distanceToStepMeters = st.distanceToNextStepMeters,
            speedKmh = st.speedKmh,
            isArabic = isArabic
        )

        val isExitOrFork = step.maneuver == ManeuverKind.EXIT_RIGHT ||
            step.maneuver == ManeuverKind.EXIT_LEFT ||
            step.maneuver == ManeuverKind.SLIGHT_RIGHT ||
            step.maneuver == ManeuverKind.SLIGHT_LEFT

        if (!isExitOrFork && exitBadge.isEmpty()) return null
        if (exitBadge.isEmpty() && exitSignpost.isEmpty() && !multiExit.isMultiExitComplex) return null

        val isLeftExit = step.maneuver == ManeuverKind.EXIT_LEFT ||
            step.maneuver == ManeuverKind.SLIGHT_LEFT ||
            step.maneuver == ManeuverKind.TURN_LEFT ||
            step.maneuver == ManeuverKind.SHARP_LEFT

        val prevStep = st.route?.steps?.getOrNull(st.currentStepIndex - 1)
        val defaultContinue = context?.getString(R.string.car_gantry_continue)
            ?: if (isArabic) "استمر" else "Continue"

        val straightRoad = listOfNotNull(
            step.street.trim().takeIf { it.isNotEmpty() && !it.equals(exitSignpost, ignoreCase = true) },
            prevStep?.street?.trim()?.takeIf { it.isNotEmpty() && !it.equals(exitSignpost, ignoreCase = true) },
            step.roadNumbers.firstOrNull { it.isNotBlank() && !it.equals(exitSignpost, ignoreCase = true) }?.trim(),
            prevStep?.roadNumbers?.firstOrNull { it.isNotBlank() && !it.equals(exitSignpost, ignoreCase = true) }?.trim()
        ).firstOrNull() ?: defaultContinue

        val cleanExitLabel = exitSignpost.ifBlank {
            step.street.trim().ifBlank { exitBadge.ifBlank { multiExit.exitOrdinalCue } }
        }
        val ordinalBadge = when {
            step.adjacentExitsBefore == 1 -> if (isArabic) "المخرج الثاني" else "2ND EXIT"
            step.adjacentExitsBefore == 2 -> if (isArabic) "المخرج الثالث" else "3RD EXIT"
            step.adjacentExitsBefore >= 3 -> {
                val n = step.adjacentExitsBefore + 1
                if (isArabic) "المخرج $n" else "${n}TH EXIT"
            }
            step.adjacentExitsBefore == 0 && step.adjacentExitsAfter > 0 ->
                if (isArabic) "المخرج الأول" else "1ST EXIT"
            else -> ""
        }
        val splitIsLeft = when (st.nextStep?.maneuver) {
            ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT,
            ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> true
            ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT,
            ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> false
            else -> null
        }

        return JunctionSignSpec(
            isLeftExit = isLeftExit,
            exitBadge = exitBadge,
            exitSignpost = cleanExitLabel,
            straightRoadName = straightRoad,
            isArabic = isArabic,
            exitOrdinalBadge = ordinalBadge,
            splitFollowUpText = multiExit.splitFollowUpCue,
            splitFollowUpIsLeft = splitIsLeft,
            laneSummaryText = multiExit.lanePositionCue,
            lanes = multiExit.lanes,
            optimalLaneIndices = multiExit.optimalLaneIndices
        )
    }

    internal fun shouldShowJunctionSign(st: NavState, context: Context? = null): Boolean =
        resolveSpec(st, context) != null

    @Synchronized
    internal fun buildSignBitmap(spec: JunctionSignSpec): Bitmap {
        val cached = bitmapCache[spec]
        if (cached != null && !cached.isRecycled) {
            return cached
        }

        val bmp = Bitmap.createBitmap(SIGN_WIDTH_PX, SIGN_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        bmp.density = DisplayMetrics.DENSITY_XHIGH
        val canvas = Canvas(bmp)

        // Gantry backdrop + subtle overhead beam bars
        canvas.drawColor(COLOR_GANTRY_BG)
        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_GANTRY_BEAM
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, SIGN_WIDTH_PX.toFloat(), 10f, beamPaint)
        canvas.drawRect(0f, SIGN_HEIGHT_PX - 8f, SIGN_WIDTH_PX.toFloat(), SIGN_HEIGHT_PX.toFloat(), beamPaint)

        val padOuter = 12f
        val panelTop = 14f
        val panelBottom = if (spec.lanes.isNotEmpty()) SIGN_HEIGHT_PX - 22f else SIGN_HEIGHT_PX - 12f
        val panelGap = 12f
        val usableWidth = SIGN_WIDTH_PX - padOuter * 2f - panelGap
        val straightWidth = usableWidth * 0.44f
        val exitWidth = usableWidth - straightWidth

        val straightRect: RectF
        val exitRect: RectF
        if (spec.isLeftExit) {
            exitRect = RectF(padOuter, panelTop, padOuter + exitWidth, panelBottom)
            straightRect = RectF(exitRect.right + panelGap, panelTop, SIGN_WIDTH_PX - padOuter, panelBottom)
        } else {
            straightRect = RectF(padOuter, panelTop, padOuter + straightWidth, panelBottom)
            exitRect = RectF(straightRect.right + panelGap, panelTop, SIGN_WIDTH_PX - padOuter, panelBottom)
        }

        drawStraightPanel(canvas, straightRect, spec.straightRoadName)
        drawExitPanel(canvas, exitRect, spec)
        if (spec.lanes.isNotEmpty()) {
            drawLaneAlignmentTicks(canvas, padOuter, SIGN_WIDTH_PX - padOuter, panelBottom + 4f, spec)
        }

        bitmapCache[spec] = bmp
        return bmp
    }

    fun buildJunctionIcon(st: NavState, context: Context? = null): CarIcon? {
        val spec = resolveSpec(st, context) ?: return null
        return runCatching {
            val bmp = buildSignBitmap(spec)
            CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
        }.getOrNull()
    }

    private fun drawStraightPanel(canvas: Canvas, rect: RectF, roadName: String) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_STRAIGHT_PANEL
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawRoundRect(rect, 14f, 14f, fillPaint)
        canvas.drawRoundRect(rect, 14f, 14f, borderPaint)

        // Road name in upper section
        val textAreaTop = rect.top + 18f
        val textAreaBottom = rect.bottom - 72f
        drawWrappedCenteredText(
            canvas = canvas,
            text = roadName,
            centerX = rect.centerX(),
            topY = textAreaTop,
            bottomY = textAreaBottom,
            maxWidth = rect.width() - 22f,
            maxTextSize = 23f,
            minTextSize = 16f,
            textColor = COLOR_WHITE
        )

        // Upward vector arrow in lower section
        drawUpArrow(canvas, rect.centerX(), rect.bottom - 36f, size = 24f, color = COLOR_WHITE)
    }

    private fun boldTypeface(): Typeface =
        runCatching { ArabicFonts.boldTypeface() }.getOrNull() ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    private fun drawExitPanel(canvas: Canvas, rect: RectF, spec: JunctionSignSpec) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_EXIT_PANEL
            style = Paint.Style.FILL
        }
        val goldBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SAHL_GOLD
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, 14f, 14f, fillPaint)
        canvas.drawRoundRect(rect, 14f, 14f, goldBorderPaint)

        var contentTop = rect.top + 10f
        val hasBadge = spec.exitBadge.isNotBlank()
        val hasOrdinal = spec.exitOrdinalBadge.isNotBlank()
        if (hasBadge || hasOrdinal) {
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_DARK_TEXT
                textSize = if (hasBadge && hasOrdinal) 16f else 19f
                typeface = boldTypeface()
                textAlign = Paint.Align.CENTER
            }
            val pillH = 30f
            val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_SAHL_GOLD
                style = Paint.Style.FILL
            }
            val ordinalFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFB020.toInt()
                style = Paint.Style.FILL
            }
            val fm = badgePaint.fontMetrics
            if (hasBadge && hasOrdinal) {
                val bW = ceil(badgePaint.measureText(spec.exitBadge) + 20f).coerceAtLeast(66f)
                val oW = ceil(badgePaint.measureText(spec.exitOrdinalBadge) + 20f).coerceAtLeast(72f)
                val gap = 8f
                val totalW = (bW + gap + oW).coerceAtMost(rect.width() - 20f)
                val scale = totalW / (bW + gap + oW)
                val sbW = bW * scale
                val soW = oW * scale
                val startX = rect.centerX() - totalW / 2f
                val bRect = RectF(startX, contentTop, startX + sbW, contentTop + pillH)
                val oRect = RectF(bRect.right + gap * scale, contentTop, bRect.right + gap * scale + soW, contentTop + pillH)
                canvas.drawRoundRect(bRect, 8f, 8f, pillFill)
                canvas.drawRoundRect(oRect, 8f, 8f, ordinalFill)
                val baseline = bRect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText(spec.exitBadge, bRect.centerX(), baseline, badgePaint)
                canvas.drawText(spec.exitOrdinalBadge, oRect.centerX(), baseline, badgePaint)
            } else {
                val label = if (hasBadge) spec.exitBadge else spec.exitOrdinalBadge
                val pillW = ceil(badgePaint.measureText(label) + 28f).coerceIn(88f, rect.width() - 24f)
                val pillRect = RectF(
                    rect.centerX() - pillW / 2f,
                    contentTop,
                    rect.centerX() + pillW / 2f,
                    contentTop + pillH
                )
                canvas.drawRoundRect(pillRect, 9f, 9f, if (hasBadge) pillFill else ordinalFill)
                val baseline = pillRect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText(label, pillRect.centerX(), baseline, badgePaint)
            }
            contentTop += pillH + 6f
        } else {
            contentTop += 4f
        }

        val hasSplitRibbon = spec.splitFollowUpText.isNotBlank()
        val ribbonH = if (hasSplitRibbon) 26f else 0f
        // Exit destination / signpost text in middle section
        val textAreaBottom = rect.bottom - (if (hasSplitRibbon) 56f + ribbonH else 60f)
        drawWrappedCenteredText(
            canvas = canvas,
            text = spec.exitSignpost,
            centerX = rect.centerX(),
            topY = contentTop,
            bottomY = textAreaBottom.coerceAtLeast(contentTop + 18f),
            maxWidth = rect.width() - 24f,
            maxTextSize = 22f,
            minTextSize = 15f,
            textColor = COLOR_WHITE
        )

        // Directional exit vector arrow in lower section
        drawExitArrow(
            canvas = canvas,
            centerX = rect.centerX(),
            centerY = rect.bottom - (if (hasSplitRibbon) 32f + ribbonH else 32f),
            isLeft = spec.isLeftExit,
            color = COLOR_SAHL_GOLD
        )

        if (hasSplitRibbon) {
            val ribbonRect = RectF(rect.left + 8f, rect.bottom - ribbonH - 6f, rect.right - 8f, rect.bottom - 6f)
            val ribbonBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF063D29.toInt()
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(ribbonRect, 7f, 7f, ribbonBg)
            val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_SAHL_GOLD
                textSize = 14.5f
                typeface = boldTypeface()
                textAlign = Paint.Align.CENTER
            }
            val dirPrefix = when (spec.splitFollowUpIsLeft) {
                true -> if (spec.isArabic) "" else "<- "
                false -> if (spec.isArabic) "" else "-> "
                null -> ""
            }
            val label = ellipsizeToWidth("$dirPrefix${spec.splitFollowUpText}", ribbonPaint, ribbonRect.width() - 14f)
            val fm = ribbonPaint.fontMetrics
            val baseline = ribbonRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, ribbonRect.centerX(), baseline, ribbonPaint)
        }
    }

    private fun drawLaneAlignmentTicks(
        canvas: Canvas,
        leftX: Float,
        rightX: Float,
        topY: Float,
        spec: JunctionSignSpec
    ) {
        val count = spec.lanes.size.coerceIn(1, 8)
        val totalW = rightX - leftX
        val cellW = (totalW * 0.56f) / count
        val startX = if (spec.isLeftExit) leftX else rightX - cellW * count
        val optimalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SAHL_GOLD
            style = Paint.Style.FILL
        }
        val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF10B981.toInt()
            style = Paint.Style.FILL
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3E5A52.toInt()
            style = Paint.Style.FILL
        }
        val recCount = spec.lanes.count { it.recommended }
        val hasStrictOptimal = spec.optimalLaneIndices.isNotEmpty() && spec.optimalLaneIndices.size < recCount
        spec.lanes.take(count).forEachIndexed { idx, hint ->
            val lx = startX + idx * cellW + 3f
            val rx = startX + (idx + 1) * cellW - 3f
            val paint = when {
                hint.recommended && (!hasStrictOptimal || idx in spec.optimalLaneIndices) -> optimalPaint
                hint.recommended -> secondaryPaint
                else -> mutedPaint
            }
            canvas.drawRoundRect(lx, topY, rx, topY + 9f, 4f, 4f, paint)
        }
        if (spec.laneSummaryText.isNotBlank()) {
            val summaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_WHITE
                textSize = 12f
                typeface = boldTypeface()
                textAlign = if (spec.isLeftExit) Paint.Align.RIGHT else Paint.Align.LEFT
            }
            val sx = if (spec.isLeftExit) rightX - 6f else leftX + 6f
            canvas.drawText(ellipsizeToWidth(spec.laneSummaryText, summaryPaint, totalW * 0.40f), sx, topY + 9f, summaryPaint)
        }
    }

    private fun drawUpArrow(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        val topY = cy - size
        val botY = cy + size * 0.85f
        canvas.drawLine(cx, botY, cx, topY + 11f, shaftPaint)

        val head = Path().apply {
            moveTo(cx, topY)
            lineTo(cx - 14f, topY + 18f)
            lineTo(cx + 14f, topY + 18f)
            close()
        }
        canvas.drawPath(head, headPaint)
    }

    private fun drawExitArrow(canvas: Canvas, centerX: Float, centerY: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 7.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }

        val startX = centerX - dir * 14f
        val startY = centerY + 19f
        val bendX = centerX - dir * 10f
        val bendY = centerY + 3f
        val tipX = centerX + dir * 18f
        val tipY = centerY - 19f

        val shaft = Path().apply {
            moveTo(startX, startY)
            lineTo(bendX, bendY)
            lineTo(tipX - dir * 7f, tipY + 6f)
        }
        canvas.drawPath(shaft, shaftPaint)

        val head = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX - dir * 20f, tipY + 3f)
            lineTo(tipX - dir * 5f, tipY + 19f)
            close()
        }
        canvas.drawPath(head, headPaint)
    }

    private fun drawWrappedCenteredText(
        canvas: Canvas,
        text: String,
        centerX: Float,
        topY: Float,
        bottomY: Float,
        maxWidth: Float,
        maxTextSize: Float,
        minTextSize: Float,
        textColor: Int
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = boldTypeface()
            textAlign = Paint.Align.CENTER
        }

        var size = maxTextSize
        var lines = wrapTwoLines(clean, paint.apply { textSize = size }, maxWidth)
        while (size > minTextSize && lines.any { paint.measureText(it) > maxWidth }) {
            size -= 1.5f
            paint.textSize = size
            lines = wrapTwoLines(clean, paint, maxWidth)
        }
        // Final graceful ellipsis only if single unbreakable token still exceeds maxWidth at minTextSize
        val finalLines = lines.map { line -> ellipsizeToWidth(line, paint, maxWidth) }

        val fm = paint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.08f
        val totalH = lineH * finalLines.size
        val centerAreaY = (topY + bottomY) / 2f
        var baseline = centerAreaY - totalH / 2f - fm.ascent
        for (line in finalLines) {
            canvas.drawText(line, centerX, baseline, paint)
            baseline += lineH
        }
    }

    private fun wrapTwoLines(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val words = text.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.size <= 1) return listOf(text)

        val line1 = StringBuilder()
        var splitIdx = words.size
        for (i in words.indices) {
            val candidate = if (line1.isEmpty()) words[i] else "$line1 ${words[i]}"
            if (paint.measureText(candidate) <= maxWidth || line1.isEmpty()) {
                if (line1.isNotEmpty()) line1.append(' ')
                line1.append(words[i])
            } else {
                splitIdx = i
                break
            }
        }
        if (splitIdx >= words.size) return listOf(line1.toString())
        val line2 = words.subList(splitIdx, words.size).joinToString(" ")
        return listOf(line1.toString(), line2)
    }

    private fun ellipsizeToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end).trimEnd() + ellipsis) > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }
}
