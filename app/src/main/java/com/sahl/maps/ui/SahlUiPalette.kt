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

        fun of(context: Context, isDark: Boolean): SahlUiPalette {
            return if (isDark) {
                SahlUiPalette(
                    isDark = true,
                    glassSurface = 0xEB0B1F19.toInt(),
                    cardSurface = 0xF20B1F19.toInt(),
                    innerBg = 0xFF071813.toInt(),
                    chipBg = 0xEB0E2A22.toInt(),
                    textPrimary = ContextCompat.getColor(context, R.color.sahl_text_dark),
                    textSecondary = ContextCompat.getColor(context, R.color.sahl_muted_dark),
                    gold = ContextCompat.getColor(context, R.color.sahl_warm_gold),
                    emerald = ContextCompat.getColor(context, R.color.sahl_deep_emerald),
                    stroke = 0x40E5BC54,
                    hairline = 0x40E5BC54,
                    divider = 0x1FFFFFFF,
                    handleColor = 0x669AB0A8,
                    rippleColor = 0x26E5BC54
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
                    hairline = ContextCompat.getColor(context, R.color.sahl_hairline_light),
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
fun createSheetRoot(context: Context, palette: SahlUiPalette): LinearLayout {
    val hPad = dp(context, 20f)
    val tPad = dp(context, 12f)
    val bPadBase = dp(context, 20f)
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = topRoundedSheetDrawable(palette.cardSurface, palette.hairline, context)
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

    return LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (rippleBg != 0) setBackgroundResource(rippleBg)
        setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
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
                background = roundedDrawable(badgeBgColor, 19f, context, badgeStrokeColor, 1f)
                val pad = dp(context, 9f)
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
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                isSingleLine = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.08f)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (subtitleText.isNotBlank()) {
                addView(TextView(context).apply {
                    text = subtitleText
                    setTextColor(palette.textSecondary)
                    textSize = 12f
                    isSingleLine = false
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(0f, 1.06f)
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
                if (rippleBg != 0) setBackgroundResource(rippleBg)
                val p = dp(context, 6f)
                setPadding(p, p, p, p)
                setOnClickListener { onSaveToggle() }
            }
            addView(starBtn, LinearLayout.LayoutParams(dp(context, 32f), dp(context, 32f)).apply {
                marginStart = dp(context, 2f)
            })
        }

        if (onEdit != null) {
            val editBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_settings)
                imageTintList = ColorStateList.valueOf(palette.textSecondary)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = context.getString(R.string.action_edit)
                if (rippleBg != 0) setBackgroundResource(rippleBg)
                val p = dp(context, 7f)
                setPadding(p, p, p, p)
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
                if (rippleBg != 0) setBackgroundResource(rippleBg)
                val p = dp(context, 6f)
                setPadding(p, p, p, p)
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
    repeat(rows) { idx ->
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(context, 10f)
            setPadding(pad, pad, pad, pad)

            val avatar = View(context).apply {
                background = roundedDrawable(pal.hairline, 19f, context)
            }
            addView(avatar, LinearLayout.LayoutParams(dp(context, 38f), dp(context, 38f)).apply {
                marginEnd = dp(context, 12f)
            })

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(View(context).apply {
                    background = roundedDrawable(pal.hairline, 7f, context)
                }, LinearLayout.LayoutParams(dp(context, 170f), dp(context, 14f)))
                addView(View(context).apply {
                    background = roundedDrawable(pal.divider, 5f, context)
                }, LinearLayout.LayoutParams(dp(context, 110f), dp(context, 10f)).apply {
                    topMargin = dp(context, 8f)
                })
            }
            addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
