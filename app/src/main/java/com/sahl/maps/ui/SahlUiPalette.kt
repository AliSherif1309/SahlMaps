package com.sahl.maps.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.sahl.maps.R
import com.sahl.maps.data.PlaceResult

/**
 * Adaptive luxury UI palette for SahlMaps (Doha Dusk dark glass & Daylight Cream parchment),
 * plus shared builders for rounded bottom sheets, place rows, and hairline dividers.
 */
data class SahlUiPalette(
    val isDark: Boolean,
    val glassSurface: Int,
    val cardSurface: Int,
    val innerBg: Int,
    val chipBg: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val gold: Int,
    val emerald: Int,
    val stroke: Int,
    val divider: Int,
    val handleColor: Int,
    val rippleColor: Int
) {
    companion object {
        fun of(context: Context, isDark: Boolean): SahlUiPalette {
            return if (isDark) {
                SahlUiPalette(
                    isDark = true,
                    glassSurface = ContextCompat.getColor(context, R.color.sahl_glass_dark),
                    cardSurface = ContextCompat.getColor(context, R.color.sahl_surface_dark),
                    innerBg = ContextCompat.getColor(context, R.color.sahl_bg_dark),
                    chipBg = ContextCompat.getColor(context, R.color.sahl_glass_elevated_dark),
                    textPrimary = ContextCompat.getColor(context, R.color.sahl_text_dark),
                    textSecondary = ContextCompat.getColor(context, R.color.sahl_muted_dark),
                    gold = ContextCompat.getColor(context, R.color.sahl_warm_gold),
                    emerald = ContextCompat.getColor(context, R.color.sahl_deep_emerald),
                    stroke = ContextCompat.getColor(context, R.color.sahl_stroke_gold_dark),
                    divider = ContextCompat.getColor(context, R.color.sahl_divider_dark),
                    handleColor = 0x669AB0A8,
                    rippleColor = 0x22D4A359
                )
            } else {
                SahlUiPalette(
                    isDark = false,
                    glassSurface = ContextCompat.getColor(context, R.color.sahl_glass_light),
                    cardSurface = ContextCompat.getColor(context, R.color.sahl_surface_light),
                    innerBg = ContextCompat.getColor(context, R.color.sahl_bg_light),
                    chipBg = ContextCompat.getColor(context, R.color.sahl_glass_elevated_light),
                    textPrimary = ContextCompat.getColor(context, R.color.sahl_text_light),
                    textSecondary = ContextCompat.getColor(context, R.color.sahl_muted_light),
                    gold = ContextCompat.getColor(context, R.color.sahl_warm_gold),
                    emerald = ContextCompat.getColor(context, R.color.sahl_deep_emerald),
                    stroke = ContextCompat.getColor(context, R.color.sahl_stroke_light),
                    divider = ContextCompat.getColor(context, R.color.sahl_divider_light),
                    handleColor = 0x55586E66,
                    rippleColor = 0x1F0E4D3B
                )
            }
        }
    }
}

fun dp(context: Context, value: Float): Int =
    (value * context.resources.displayMetrics.density).toInt()

fun roundedDrawable(
    fillColor: Int,
    radiusDp: Float,
    context: Context,
    strokeColor: Int? = null,
    strokeDp: Float = 1f
): GradientDrawable = GradientDrawable().apply {
    setColor(fillColor)
    cornerRadius = dp(context, radiusDp).toFloat()
    if (strokeColor != null) {
        setStroke(dp(context, strokeDp).coerceAtLeast(1), strokeColor)
    }
}

fun topRoundedSheetDrawable(
    fillColor: Int,
    strokeColor: Int,
    context: Context
): GradientDrawable {
    val r = dp(context, 24f).toFloat()
    return GradientDrawable().apply {
        setColor(fillColor)
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setStroke(dp(context, 1f).coerceAtLeast(1), strokeColor)
    }
}

/**
 * Builds a flagship 24dp top-rounded modal bottom sheet root with centered pill drag handle
 * and safe-area bottom inset padding.
 */
fun createSheetRoot(context: Context, palette: SahlUiPalette): LinearLayout {
    val hPad = dp(context, 20f)
    val tPad = dp(context, 12f)
    val bPadBase = dp(context, 20f)
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = topRoundedSheetDrawable(palette.cardSurface, palette.stroke, context)
        setPadding(hPad, tPad, hPad, bPadBase)
        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(hPad, tPad, hPad, bPadBase + bars.bottom)
            insets
        }
        val handle = View(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_drag_handle)
        }
        addView(handle, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(context, 14f)
        })
    }
}

/**
 * Builds a tactile place row with circular icon badge, bold title, muted address,
 * and an optional trailing distance pill.
 */
fun buildPlaceRow(
    context: Context,
    palette: SahlUiPalette,
    place: PlaceResult,
    distanceMeters: Int?,
    isFav: Boolean
): View {
    val rippleBg = TypedValue().also {
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    return LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (rippleBg != 0) setBackgroundResource(rippleBg)
        setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))

        val badgeBgColor = if (isFav) {
            if (palette.isDark) 0x33D4A359 else 0x26D4A359
        } else {
            if (palette.isDark) 0x330E4D3B else 0x1A0E4D3B
        }
        val badgeStrokeColor = if (isFav) 0x66D4A359 else palette.stroke
        val iconBadge = ImageView(context).apply {
            setImageResource(if (isFav) R.drawable.ic_star else R.drawable.ic_pin)
            if (!isFav) {
                imageTintList = ColorStateList.valueOf(if (palette.isDark) palette.gold else palette.emerald)
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedDrawable(badgeBgColor, 19f, context, badgeStrokeColor, 1f)
            val pad = dp(context, 9f)
            setPadding(pad, pad, pad, pad)
        }
        addView(iconBadge, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 38f)).apply {
            marginEnd = dp(context, 12f)
        })

        val textColWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = place.name
                setTextColor(palette.textPrimary)
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (place.address.isNotBlank() &&
                !place.address.trim().equals(place.name.trim(), ignoreCase = true)
            ) {
                addView(TextView(context).apply {
                    text = place.address
                    setTextColor(palette.textSecondary)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
            }
        }
        addView(textColWrap, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (distanceMeters != null && distanceMeters >= 0) {
            val pill = TextView(context).apply {
                text = Formatters.formatDistance(context, distanceMeters)
                setTextColor(if (palette.isDark) palette.gold else palette.emerald)
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                background = roundedDrawable(
                    fillColor = if (palette.isDark) 0x22D4A359 else 0x140E4D3B,
                    radiusDp = 10f,
                    context = context
                )
                setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
            }
            addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(context, 8f)
            })
        }
    }
}

fun buildHairlineDivider(
    context: Context,
    palette: SahlUiPalette,
    startMarginDp: Float = 0f
): View = View(context).apply {
    setBackgroundColor(palette.divider)
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(context, 0.75f).coerceAtLeast(1)
    ).apply {
        if (startMarginDp > 0f) marginStart = dp(context, startMarginDp)
    }
}
