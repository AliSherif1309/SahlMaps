package com.sahl.maps.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.util.DisplayMetrics
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarIconSpan
import androidx.core.graphics.drawable.IconCompat
import com.aly.typography.ArabicFonts
import kotlin.math.ceil

/**
 * Renders a crisp, high-visibility Sahl Gold (`#E5BC54`) rounded-pill Bitmap shield
 * (`EXIT 14` / `مخرج 14`) wrapped in an official [CarIconSpan] for Android Auto's
 * `Step.Builder.setCue(...)` (`CarTextConstraints.TEXT_AND_ICON`).
 *
 * Never uses `ForegroundCarColorSpan` (which is disallowed by `TEXT_AND_ICON`), and wraps
 * span creation in a defensive `runCatching` with clean plain-text fallback so it can
 * never throw on any head unit or Car App Library API level.
 */
internal object CarExitShieldRenderer {

    internal const val COLOR_SHIELD_FILL = 0xFFE5BC54.toInt()
    internal const val COLOR_SHIELD_TEXT = 0xFF091E18.toInt()
    internal const val COLOR_SHIELD_BORDER = 0xFF091E18.toInt()

    private const val SHIELD_HEIGHT_PX = 44
    private const val HORIZONTAL_PAD_PX = 16f
    private const val CORNER_RADIUS_PX = 12f
    private const val TEXT_SIZE_PX = 24f
    private const val MAX_CACHE_ENTRIES = 24

    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    @Synchronized
    internal fun clearCache() {
        bitmapCache.clear()
    }

    private fun boldTypeface(): Typeface =
        runCatching { ArabicFonts.boldTypeface() }.getOrNull() ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    @Synchronized
    internal fun buildShieldBitmap(label: String): Bitmap {
        val clean = label.trim().ifEmpty { "EXIT" }
        val cached = bitmapCache[clean]
        if (cached != null && !cached.isRecycled) {
            return cached
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SHIELD_TEXT
            textSize = TEXT_SIZE_PX
            typeface = boldTypeface()
            textAlign = Paint.Align.CENTER
        }
        val textWidth = textPaint.measureText(clean)
        val width = ceil(textWidth + HORIZONTAL_PAD_PX * 2f).toInt().coerceIn(72, 260)
        val height = SHIELD_HEIGHT_PX

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.density = DisplayMetrics.DENSITY_XHIGH
        val canvas = Canvas(bmp)

        val rect = RectF(1.5f, 1.5f, width - 1.5f, height - 1.5f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SHIELD_FILL
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SHIELD_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, CORNER_RADIUS_PX, CORNER_RADIUS_PX, fillPaint)
        canvas.drawRoundRect(rect, CORNER_RADIUS_PX, CORNER_RADIUS_PX, borderPaint)

        val fm = textPaint.fontMetrics
        val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(clean, width / 2f, baseline, textPaint)

        bitmapCache[clean] = bmp
        return bmp
    }

    fun buildShieldIcon(label: String): CarIcon {
        val bmp = buildShieldBitmap(label)
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    /**
     * Builds a crash-proof cue `CharSequence` starting with a [CarIconSpan] gold exit shield
     * followed by the road/destination signpost (e.g. `[EXIT 14] Al Wakrah / Mesaimeer`).
     * Falls back cleanly to plain text (`EXIT 14 · Al Wakrah / Mesaimeer`) if bitmap/icon
     * construction fails on any environment.
     */
    fun buildExitCue(badgeText: String, signpostText: String): CharSequence {
        val cleanBadge = badgeText.trim()
        val cleanSignpost = signpostText.trim()
        val plainFallback = if (cleanSignpost.isNotEmpty()) {
            "$cleanBadge · $cleanSignpost"
        } else {
            cleanBadge
        }
        if (cleanBadge.isEmpty()) return cleanSignpost

        return runCatching {
            val icon = buildShieldIcon(cleanBadge)
            val span = CarIconSpan.create(icon, CarIconSpan.ALIGN_CENTER)
            val raw = if (cleanSignpost.isNotEmpty()) {
                "$cleanBadge $cleanSignpost"
            } else {
                cleanBadge
            }
            SpannableString(raw).apply {
                setSpan(span, 0, cleanBadge.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }.getOrElse { plainFallback }
    }
}
