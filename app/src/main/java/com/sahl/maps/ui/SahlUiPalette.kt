package com.sahl.maps.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
import com.google.android.material.button.MaterialButton
import com.sahl.maps.R
import com.sahl.maps.data.PlaceCategory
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
    val hairline: Int,
    val divider: Int,
    val handleColor: Int,
    val rippleColor: Int,
    val etaPrimary: Int = if (isDark) COLOR_ETA_NIGHT else COLOR_ETA_DAY,
    val trafficModText: Int = if (isDark) COLOR_TRAFFIC_MOD_NIGHT else COLOR_TRAFFIC_MOD_DAY,
    val speedCardBg: Int = if (isDark) glassSurface else COLOR_SPEED_CARD_BG_DAY,
    val speedCardBorder: Int = if (isDark) hairline else COLOR_SPEED_CARD_BORDER_DAY,
    val speedCardRedBg: Int = if (isDark) COLOR_SPEED_CARD_RED_BG_NIGHT else COLOR_SPEED_CARD_RED_BG_DAY,
    val speedCardRedText: Int = if (isDark) COLOR_SPEED_RED_TEXT_NIGHT else COLOR_SPEED_RED_TEXT_DAY,
    val speedCardRedBorder: Int = COLOR_SPEED_RED_BORDER,
    val speedCardAmberText: Int = if (isDark) COLOR_TRAFFIC_MOD_NIGHT else COLOR_TRAFFIC_MOD_DAY,
    val speedCardUnitText: Int = if (isDark) textSecondary else COLOR_SPEED_UNIT_DAY
) {
    companion object {
        const val COLOR_ETA_DAY = 0xFF05664D.toInt()
        const val COLOR_ETA_NIGHT = 0xFF1FD199.toInt()
        const val COLOR_TRAFFIC_MOD_DAY = 0xFFB45309.toInt()
        const val COLOR_TRAFFIC_MOD_NIGHT = 0xFFF59E0B.toInt()
        const val COLOR_SPEED_CARD_BG_DAY = 0xF7FFFFFF.toInt()
        const val COLOR_SPEED_CARD_BORDER_DAY = 0x38053328.toInt()
        const val COLOR_SPEED_CARD_RED_BG_DAY = 0xF7FEF2F2.toInt()
        const val COLOR_SPEED_CARD_RED_BG_NIGHT = 0xEB350C10.toInt()
        const val COLOR_SPEED_RED_TEXT_DAY = 0xFFB91C1C.toInt()
        const val COLOR_SPEED_RED_TEXT_NIGHT = 0xFFFEE2E2.toInt()
        const val COLOR_SPEED_RED_BORDER = 0xFFEF4444.toInt()
        const val COLOR_SPEED_UNIT_DAY = 0xFF007A5E.toInt()
        const val COLOR_GLASS_DARK = 0xF20B1B16.toInt()

        data class TrafficBadgeStyle(
            val textColor: Int,
            val fillColor: Int,
            val strokeColor: Int
        )

        /**
         * High-contrast pill colors for CLEAR, MODERATE, and HEAVY traffic badges
         * over both dark obsidian (`#F20B1B16`) and light cream (`#F2FFFFFF`) bottom cards.
         */
        fun resolveTrafficBadgeStyle(
            severity: Formatters.TrafficEtaSeverity,
            isDark: Boolean
        ): TrafficBadgeStyle = when (severity) {
            Formatters.TrafficEtaSeverity.HEAVY -> if (isDark) {
                TrafficBadgeStyle(
                    textColor = 0xFFFCA5A5.toInt(),
                    fillColor = 0x38EF4444,
                    strokeColor = 0x80F87171.toInt()
                )
            } else {
                TrafficBadgeStyle(
                    textColor = 0xFF991B1B.toInt(),
                    fillColor = 0x22DC2626,
                    strokeColor = 0x55DC2626
                )
            }
            Formatters.TrafficEtaSeverity.MODERATE -> if (isDark) {
                TrafficBadgeStyle(
                    textColor = 0xFFFCD34D.toInt(),
                    fillColor = 0x33F59E0B,
                    strokeColor = 0x80FBBF24.toInt()
                )
            } else {
                TrafficBadgeStyle(
                    textColor = 0xFF92400E.toInt(),
                    fillColor = 0x22D97706,
                    strokeColor = 0x55B45309
                )
            }
            Formatters.TrafficEtaSeverity.CLEAR -> if (isDark) {
                TrafficBadgeStyle(
                    textColor = 0xFF6EE7B7.toInt(),
                    fillColor = 0x3310B981,
                    strokeColor = 0x8034D399.toInt()
                )
            } else {
                TrafficBadgeStyle(
                    textColor = 0xFF065F46.toInt(),
                    fillColor = 0x20059669,
                    strokeColor = 0x55059669
                )
            }
        }

        /**
         * Configures map-theme preview swatch labels to wrap cleanly up to 2 centered lines
         * without awkward single-line ellipsis clipping ("Qatar Desert ...").
         */
        fun configureThemePreviewLabel(labelView: TextView) {
            labelView.gravity = Gravity.CENTER_HORIZONTAL
            labelView.textAlignment = View.TEXT_ALIGNMENT_CENTER
            labelView.setSingleLine(false)
            labelView.maxLines = 2
            labelView.ellipsize = TextUtils.TruncateAt.END
        }

        fun of(context: Context, isDark: Boolean): SahlUiPalette {
            return if (isDark) {
                SahlUiPalette(
                    isDark = true,
                    glassSurface = COLOR_GLASS_DARK,
                    cardSurface = 0xFF18221F.toInt(),
                    innerBg = 0xFF0F1715.toInt(),
                    chipBg = 0xFF1E2925.toInt(),
                    textPrimary = ContextCompat.getColor(context, R.color.sahl_text_dark),
                    textSecondary = ContextCompat.getColor(context, R.color.sahl_muted_dark),
                    gold = ContextCompat.getColor(context, R.color.sahl_warm_gold),
                    emerald = 0xFF1E8A70.toInt(),
                    stroke = 0xFF2A3531.toInt(),
                    hairline = 0xFF2A3531.toInt(),
                    divider = 0xFF2A3531.toInt(),
                    handleColor = 0x44FFFFFF,
                    rippleColor = 0x261E8A70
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
                    gold = 0xFFD4AF37.toInt(),
                    emerald = 0xFF0B5D4B.toInt(),
                    stroke = ContextCompat.getColor(context, R.color.sahl_stroke_light),
                    hairline = ContextCompat.getColor(context, R.color.sahl_hairline_light),
                    divider = ContextCompat.getColor(context, R.color.sahl_divider_light),
                    handleColor = 0x331B2A26,
                    rippleColor = 0x160B5D4B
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

fun emeraldGradientDrawable(
    radiusDp: Float,
    context: Context,
    strokeColor: Int? = null,
    strokeDp: Float = 1f
): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TL_BR,
    intArrayOf(0xFF2B8A65.toInt(), 0xFF14593F.toInt())
).apply {
    cornerRadius = dp(context, radiusDp).toFloat()
    if (strokeColor != null) {
        setStroke(dp(context, strokeDp).coerceAtLeast(1), strokeColor)
    }
}

fun glassSurfaceDrawable(
    fillColor: Int,
    strokeColor: Int,
    radiusDp: Float,
    context: Context,
    strokeDp: Float = 1f
): Drawable {
    val r = dp(context, radiusDp).toFloat()
    val isDarkFill = Color.red(fillColor) < 70 && Color.green(fillColor) < 70 && Color.blue(fillColor) < 70
    val topHighlight = if (isDarkFill) 0x24FFFFFF else 0xD9FFFFFF.toInt()
    val baseLayer = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = r
        setStroke(dp(context, strokeDp).coerceAtLeast(1), strokeColor)
    }
    val rimLayer = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = (r - dp(context, 0.75f)).coerceAtLeast(0f)
        setStroke(dp(context, 1f).coerceAtLeast(1), topHighlight)
    }
    return LayerDrawable(arrayOf(baseLayer, rimLayer)).apply {
        setLayerInset(1, dp(context, 0.75f), dp(context, 0.75f), dp(context, 0.75f), dp(context, 2f))
    }
}

fun topRoundedSheetDrawable(
    fillColor: Int,
    strokeColor: Int,
    context: Context,
    radiusDp: Float = 28f
): Drawable {
    val r = dp(context, radiusDp).toFloat()
    val radii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    val isDarkFill = Color.red(fillColor) < 60 && Color.green(fillColor) < 60 && Color.blue(fillColor) < 60
    val highlightStroke = if (isDarkFill) 0x22FFFFFF else 0xCCFFFFFF.toInt()
    val highlightLayer = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadii = radii
        setStroke(dp(context, 1.5f).coerceAtLeast(1), highlightStroke)
    }
    val baseLayer = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadii = radii
        setStroke(dp(context, 1f).coerceAtLeast(1), strokeColor)
    }
    return LayerDrawable(arrayOf(baseLayer, highlightLayer)).apply {
        setLayerInset(1, 0, dp(context, 1f), 0, 0)
    }
}

/**
 * Builds a flagship 28dp top-rounded modal bottom sheet root with centered pill drag handle
 * and safe-area bottom inset padding.
 */
fun createSheetRoot(
    context: Context,
    palette: SahlUiPalette,
    horizontalPaddingDp: Int = 20
): LinearLayout {
    val hPad = dp(context, horizontalPaddingDp.toFloat())
    val tPad = dp(context, 12f)
    val bPadBase = dp(context, 20f)
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = topRoundedSheetDrawable(palette.cardSurface, palette.hairline, context)
        setPadding(hPad, tPad, hPad, bPadBase)
        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            val topBars = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            val loc = IntArray(2)
            v.getLocationInWindow(loc)
            val extraTop = if (loc[1] < topBars.top) (topBars.top - loc[1]).coerceAtLeast(0) else 0
            v.setPadding(hPad + bars.left, tPad + extraTop, hPad + bars.right, bPadBase + bars.bottom)
            insets
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                ViewCompat.requestApplyInsets(v)
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        val handle = View(context).apply {
            background = roundedDrawable(palette.handleColor, 99f, context)
        }
        addView(handle, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(context, 14f)
        })
    }
}

fun placeCategoryIconRes(category: PlaceCategory): Int = when (category) {
    PlaceCategory.FAVORITES -> R.drawable.ic_star
    PlaceCategory.WORK -> R.drawable.ic_work
    PlaceCategory.FOOD -> R.drawable.ic_coffee
    PlaceCategory.FAMILY -> R.drawable.ic_home
    PlaceCategory.TRAVEL -> R.drawable.ic_pin
    PlaceCategory.SERVICES -> R.drawable.ic_pharmacy
}

fun placeCategoryLabelRes(category: PlaceCategory): Int = when (category) {
    PlaceCategory.FAVORITES -> R.string.cat_favorites
    PlaceCategory.WORK -> R.string.cat_work
    PlaceCategory.FOOD -> R.string.cat_food
    PlaceCategory.FAMILY -> R.string.cat_family
    PlaceCategory.TRAVEL -> R.string.cat_travel
    PlaceCategory.SERVICES -> R.string.cat_services
}

/**
 * Builds a tactile place row with circular icon badge, bold title (custom nickname when set),
 * muted address/note/timestamp subtitle, optional trailing 1-tap quick-route distance pill,
 * optional 1-tap Star/Save toggle, optional Edit button, and optional Remove button.
 */
fun buildPlaceRow(
    context: Context,
    palette: SahlUiPalette,
    place: PlaceResult,
    distanceMeters: Int?,
    isFav: Boolean,
    onQuickRoute: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    timestampLabel: String? = null,
    categoryIconRes: Int? = null,
    categoryLabel: String? = null,
    onSaveToggle: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null
): View {
    val rippleBg = TypedValue().also {
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId
    val borderlessRippleBg = TypedValue().also {
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
    }.resourceId

    return LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (rippleBg != 0) setBackgroundResource(rippleBg)
        setPadding(dp(context, 10f), dp(context, 12f), dp(context, 10f), dp(context, 12f))
        attachSahlPressSpring()

        val isExactCoord = !isFav && com.sahl.maps.data.SearchCoordinateHelper.isExactCoordPlace(place)
        val isBluePlate = !isFav && com.sahl.maps.data.QatarInwaniClient.isBluePlatePlace(place)
        if (isBluePlate) {
            val numbers = Regex("\\d+").findAll(place.name).map { it.value }.toList()
            val plateCode = when {
                numbers.size >= 2 -> {
                    val lower = place.name.lowercase()
                    val prefix = if (lower.contains("building") || lower.contains("bldg") || lower.contains("مبنى")) "B" else "Z"
                    "$prefix${numbers[0]}·${numbers[1]}"
                }
                else -> null
            }
            val bluePlateBg = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF0E56A7.toInt(), 0xFF0A3D7A.toInt())
            ).apply {
                cornerRadius = dp(context, 10f).toFloat()
                setStroke(dp(context, 1f).coerceAtLeast(1), 0x55FFFFFF)
            }
            val plateBadge = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = bluePlateBg
                setPadding(dp(context, 2f), dp(context, 2f), dp(context, 2f), dp(context, 2f))
                addView(TextView(context).apply {
                    text = context.getString(R.string.qatar_badge)
                    setTextColor(0xD9FFFFFF.toInt())
                    textSize = 7.5f
                    setTypeface(typeface, Typeface.BOLD)
                    val isAr = context.resources.configuration.locales.get(0)?.language?.equals("ar", true) == true
                    if (!isAr) letterSpacing = 0.08f
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                })
                if (plateCode != null) {
                    addView(TextView(context).apply {
                        text = plateCode
                        setTextColor(0xFFFFFFFF.toInt())
                        textSize = 10f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                        gravity = Gravity.CENTER
                        includeFontPadding = false
                    })
                } else {
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_blue_plate)
                        imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }, LinearLayout.LayoutParams(dp(context, 18f), dp(context, 18f)))
                }
            }
            addView(plateBadge, LinearLayout.LayoutParams(dp(context, 42f), dp(context, 42f)).apply {
                marginEnd = dp(context, 12f)
            })
        } else {
            val badgeBgColor = when {
                isFav -> if (palette.isDark) 0x33D4A359 else 0x26D4A359
                isExactCoord -> if (palette.isDark) 0x33D4A359 else 0x20D4A359
                else -> if (palette.isDark) 0x290E4D3B else 0x140E4D3B
            }
            val badgeStrokeColor = when {
                isFav || isExactCoord -> 0x66D4A359
                else -> palette.hairline
            }
            val resolvedIcon = when {
                categoryIconRes != null -> categoryIconRes
                isFav -> placeCategoryIconRes(place.savedCategory)
                else -> R.drawable.ic_pin
            }
            val iconBadge = ImageView(context).apply {
                setImageResource(resolvedIcon)
                if (!(isFav && resolvedIcon == R.drawable.ic_star)) {
                    imageTintList = ColorStateList.valueOf(if (palette.isDark) palette.gold else palette.emerald)
                }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = roundedDrawable(badgeBgColor, 12f, context, badgeStrokeColor, 1f)
                val pad = dp(context, 8.5f)
                setPadding(pad, pad, pad, pad)
            }
            addView(iconBadge, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 38f)).apply {
                marginEnd = dp(context, 12f)
            })
        }

        val titleText = place.displayTitle
        val subtitleParts = buildList {
            if (!categoryLabel.isNullOrBlank()) add(categoryLabel)
            if (!timestampLabel.isNullOrBlank()) add(timestampLabel)
            val baseAddr = when {
                !place.customName.isNullOrBlank() && place.name.isNotBlank() && place.name != titleText ->
                    place.name
                place.address.isNotBlank() && !place.address.trim().equals(titleText.trim(), ignoreCase = true) ->
                    place.address
                else -> null
            }
            if (baseAddr != null) add(baseAddr)
            if (!place.note.isNullOrBlank()) add(place.note)
        }
        val subtitleText = subtitleParts.joinToString(" · ")

        val textColWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 2f), 0, dp(context, 2f))
            addView(TextView(context).apply {
                text = titleText
                setTextColor(palette.textPrimary)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                isSingleLine = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.12f)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (subtitleText.isNotBlank()) {
                addView(TextView(context).apply {
                    text = subtitleText
                    setTextColor(palette.textSecondary)
                    textSize = 12.5f
                    isSingleLine = false
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(0f, 1.08f)
                    setPadding(0, dp(context, 2f), 0, 0)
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
                fontFeatureSettings = "tnum"
                setTypeface(typeface, Typeface.BOLD)
                background = roundedDrawable(
                    fillColor = if (palette.isDark) 0x22D4A359 else 0x140E4D3B,
                    radiusDp = 12f,
                    context = context,
                    strokeColor = if (palette.isDark) 0x44D4A359 else 0x260E4D3B,
                    strokeDp = 1f
                )
                setPadding(dp(context, 9f), dp(context, 5f), dp(context, 9f), dp(context, 5f))
                if (onQuickRoute != null) {
                    attachSahlPressSpring()
                    setOnClickListener { onQuickRoute() }
                }
            }
            addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(context, 6f)
            })
        }

        if (onSaveToggle != null) {
            val starBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_star)
                imageTintList = ColorStateList.valueOf(
                    if (isFav) palette.gold else palette.textSecondary
                )
                alpha = if (isFav) 1.0f else 0.72f
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = context.getString(R.string.action_save_favorite)
                if (borderlessRippleBg != 0) setBackgroundResource(borderlessRippleBg)
                val p = dp(context, 6f)
                setPadding(p, p, p, p)
                attachSahlPressSpring()
                setOnClickListener { onSaveToggle() }
            }
            addView(starBtn, LinearLayout.LayoutParams(dp(context, 32f), dp(context, 32f)).apply {
                marginStart = dp(context, 2f)
            })
        }

        if (onEdit != null) {
            val editBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_sahl_edit)
                imageTintList = ColorStateList.valueOf(palette.textSecondary)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = context.getString(R.string.action_edit)
                if (borderlessRippleBg != 0) setBackgroundResource(borderlessRippleBg)
                val p = dp(context, 7f)
                setPadding(p, p, p, p)
                attachSahlPressSpring()
                setOnClickListener { onEdit() }
            }
            addView(editBtn, LinearLayout.LayoutParams(dp(context, 32f), dp(context, 32f)).apply {
                marginStart = dp(context, 2f)
            })
        }

        if (onRemove != null) {
            val removeBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(palette.textSecondary)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = context.getString(R.string.clear_search)
                if (borderlessRippleBg != 0) setBackgroundResource(borderlessRippleBg)
                val p = dp(context, 6f)
                setPadding(p, p, p, p)
                attachSahlPressSpring()
                setOnClickListener { onRemove() }
            }
            addView(removeBtn, LinearLayout.LayoutParams(dp(context, 32f), dp(context, 32f)).apply {
                marginStart = dp(context, 2f)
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

fun Context.sahlOutlinedButton(
    text: String,
    pal: SahlUiPalette,
    onClick: () -> Unit
): MaterialButton = MaterialButton(this).apply {
    this.text = text
    setBackgroundColor(pal.innerBg)
    setTextColor(pal.textPrimary)
    strokeColor = ColorStateList.valueOf(pal.hairline)
    strokeWidth = dp(this@sahlOutlinedButton, 1f)
    cornerRadius = dp(this@sahlOutlinedButton, 14f)
    attachSahlPressSpring()
    setOnClickListener { onClick() }
}

fun buildSearchSkeletonView(
    context: Context,
    pal: SahlUiPalette,
    rows: Int = 4
): Pair<View, ValueAnimator> {
    val container = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        alpha = 0.65f
    }
    val titleWidths = floatArrayOf(185f, 140f, 160f, 125f)
    val subWidths = floatArrayOf(128f, 96f, 114f, 88f)
    repeat(rows) { idx ->
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = dp(context, 10f)
            val padV = dp(context, 12f)
            setPadding(padH, padV, padH, padV)

            val avatar = View(context).apply {
                background = roundedDrawable(pal.hairline, 12f, context)
            }
            addView(avatar, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 38f)).apply {
                marginEnd = dp(context, 12f)
            })

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(View(context).apply {
                    background = roundedDrawable(pal.hairline, 7f, context)
                }, LinearLayout.LayoutParams(dp(context, titleWidths[idx % titleWidths.size]), dp(context, 14f)))
                addView(View(context).apply {
                    background = roundedDrawable(pal.divider, 5f, context)
                }, LinearLayout.LayoutParams(dp(context, subWidths[idx % subWidths.size]), dp(context, 10f)).apply {
                    topMargin = dp(context, 8f)
                })
            }
            addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            addView(View(context).apply {
                background = roundedDrawable(pal.divider, 12f, context)
            }, LinearLayout.LayoutParams(dp(context, 48f), dp(context, 22f)).apply {
                marginStart = dp(context, 8f)
            })
        }
        container.addView(row)
        if (idx < rows - 1) {
            container.addView(buildHairlineDivider(context, pal, startMarginDp = 60f))
        }
    }
    val animator = ValueAnimator.ofFloat(0.35f, 0.9f).apply {
        duration = 900L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { container.alpha = it.animatedValue as Float }
        start()
    }
    return container to animator
}

fun buildSearchEmptyStateView(
    context: Context,
    pal: SahlUiPalette,
    message: String
): View = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(dp(context, 16f), dp(context, 28f), dp(context, 16f), dp(context, 24f))

    val badge = ImageView(context).apply {
        setImageResource(R.drawable.ic_search)
        imageTintList = ColorStateList.valueOf(pal.textSecondary)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = roundedDrawable(pal.innerBg, 28f, context, pal.hairline, 1f)
        val p = dp(context, 14f)
        setPadding(p, p, p, p)
    }
    addView(badge, LinearLayout.LayoutParams(dp(context, 56f), dp(context, 56f)))

    addView(TextView(context).apply {
        text = message
        setTextColor(pal.textSecondary)
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(0, dp(context, 12f), 0, 0)
    })
}

/**
 * Canonical SahlOS animated pill toggle (`48dp × 28dp`) matching `SahlAdhan`'s `SahlPillToggle`.
 * - ON track: `#1E8A70` (dark) / `#0B5D4B` (light) with `1.3dp` gold border (`#E2C25B` / `#D4AF37`, alpha 180)
 * - OFF track: `#2B3A35` (dark) / `#D5DCD9` (light), no border
 * - Thumb: `#FFFFFF` circle (`21dp`), `170ms` DecelerateInterpolator, RTL-mirrored automatically.
 */
@android.annotation.SuppressLint("ViewConstructor")
class SahlPillToggle(
    context: Context,
    private val isDark: Boolean,
    initialChecked: Boolean,
    private val onToggle: (Boolean) -> Unit
) : View(context) {
    var isChecked: Boolean = initialChecked
        private set

    private var progress: Float = if (initialChecked) 1f else 0f
    private var animator: ValueAnimator? = null

    private val trackPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = dp(context, 1.3f).toFloat().coerceAtLeast(1.3f)
    }
    private val thumbPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val rect = android.graphics.RectF()

    private val onFill = if (isDark) 0xFF1E8A70.toInt() else 0xFF0B5D4B.toInt()
    private val offFill = if (isDark) 0xFF2B3A35.toInt() else 0xFFD5DCD9.toInt()
    private val onStroke = Color.argb(
        180,
        if (isDark) 0xE2 else 0xD4,
        if (isDark) 0xC2 else 0xAF,
        if (isDark) 0x5B else 0x37
    )

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            setChecked(!isChecked, animate = true)
            performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            onToggle(isChecked)
        }
    }

    fun setChecked(checked: Boolean, animate: Boolean = true) {
        if (isChecked == checked && !animate) return
        isChecked = checked
        animator?.cancel()
        val target = if (checked) 1f else 0f
        if (animate) {
            animator = ValueAnimator.ofFloat(progress, target).apply {
                duration = 170L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            progress = target
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dp(context, 48f)
        val h = dp(context, 28f)
        setMeasuredDimension(
            resolveSize(w, widthMeasureSpec),
            resolveSize(h, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val inset = dp(context, 1f).toFloat()
        rect.set(inset, inset, width - inset, height - inset)
        val radius = rect.height() / 2f

        trackPaint.color = blendArgb(offFill, onFill, progress)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        if (progress > 0.01f) {
            strokePaint.color = Color.argb(
                (Color.alpha(onStroke) * progress).toInt().coerceIn(0, 255),
                Color.red(onStroke),
                Color.green(onStroke),
                Color.blue(onStroke)
            )
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }

        val thumbDiameter = (height - dp(context, 7f)).toFloat().coerceAtLeast(dp(context, 18f).toFloat())
        val thumbRadius = thumbDiameter / 2f
        val pad = (height - thumbDiameter) / 2f
        val minCx = pad + thumbRadius
        val maxCx = width - pad - thumbRadius
        val visualT = if (layoutDirection == LAYOUT_DIRECTION_RTL) 1f - progress else progress
        val cx = minCx + (maxCx - minCx) * visualT
        canvas.drawCircle(cx, height / 2f, thumbRadius, thumbPaint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isChecked
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun blendArgb(c0: Int, c1: Int, t: Float): Int {
        val inv = 1f - t
        val a = (Color.alpha(c0) * inv + Color.alpha(c1) * t).toInt().coerceIn(0, 255)
        val r = (Color.red(c0) * inv + Color.red(c1) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(c0) * inv + Color.green(c1) * t).toInt().coerceIn(0, 255)
        val b = (Color.blue(c0) * inv + Color.blue(c1) * t).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}
