package com.sahl.maps.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.R
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle

/**
 * Shared Navigation Avatar & Body Color picker used both in SettingsActivity
 * and in the quick map-puck BottomSheetDialog.
 */
object NavAvatarPickerUi {

    fun buildNavAvatarPickerContent(
        context: Context,
        pal: SahlUiPalette,
        initialStyle: NavAvatarStyle,
        initialColor: NavAvatarColor,
        onSelectionChanged: (NavAvatarStyle, NavAvatarColor) -> Unit
    ): View {
        var selectedStyle = initialStyle
        var selectedColor = initialColor

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Live preview road-strip stage
        val previewStage = FrameLayout(context).apply {
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0xFF0E1714.toInt() else 0xFFE9E4D6.toInt(),
                radiusDp = 16f,
                context = context,
                strokeColor = pal.hairline,
                strokeDp = 1f
            )
        }
        // Subtle road center dashed line for realism
        val roadLane = View(context).apply {
            setBackgroundColor(if (pal.isDark) 0xFF283C34.toInt() else 0xFFD4CCB9.toInt())
        }
        previewStage.addView(roadLane, FrameLayout.LayoutParams(
            dp(context, 46f),
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER_HORIZONTAL
        ))
        val previewImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        previewStage.addView(previewImage, FrameLayout.LayoutParams(
            dp(context, 84f),
            dp(context, 84f),
            Gravity.CENTER
        ))
        root.addView(previewStage, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(context, 108f)
        ).apply { bottomMargin = dp(context, 14f) })

        val styleTitle = TextView(context).apply {
            text = context.getString(R.string.avatar_style_label)
            setTextColor(pal.textSecondary)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(context, 8f))
        }
        root.addView(styleTitle)

        val styleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val styleCards = mutableListOf<Triple<NavAvatarStyle, MaterialCardView, Pair<ImageView, TextView>>>()

        val colorTitle = TextView(context).apply {
            text = context.getString(R.string.avatar_color_label)
            setTextColor(pal.textSecondary)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(context, 14f), 0, dp(context, 8f))
        }

        val swatchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val swatchFrames = mutableListOf<Pair<NavAvatarColor, FrameLayout>>()

        fun refreshAll() {
            previewImage.setImageBitmap(NavAvatarRenderer.renderPreviewBitmap(selectedStyle, selectedColor, 160))
            styleCards.forEach { (st, card, pair) ->
                val sel = st == selectedStyle
                card.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                card.strokeColor = if (sel) pal.gold else pal.hairline
                card.strokeWidth = dp(context, if (sel) 1.8f else 1f)
                pair.first.setImageBitmap(NavAvatarRenderer.renderPreviewBitmap(st, selectedColor, 96))
                pair.second.setTextColor(if (sel) Color.parseColor("#EDEBE4") else pal.textPrimary)
                pair.second.setTypeface(pair.second.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
            }
            swatchFrames.forEach { (col, frame) ->
                val sel = col == selectedColor
                frame.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(
                        dp(context, if (sel) 2.5f else 1f).coerceAtLeast(1),
                        if (sel) pal.gold else pal.hairline
                    )
                }
            }
        }

        NavAvatarStyle.entries.forEachIndexed { idx, style ->
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val label = TextView(context).apply {
                text = context.getString(style.labelRes)
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 2
            }
            val card = MaterialCardView(context).apply {
                radius = dp(context, 14f).toFloat()
                cardElevation = 0f
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    selectedStyle = style
                    refreshAll()
                    onSelectionChanged(selectedStyle, selectedColor)
                }
            }
            card.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
                addView(icon, LinearLayout.LayoutParams(dp(context, 44f), dp(context, 44f)))
                addView(label, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 4f) })
            })
            styleCards.add(Triple(style, card, icon to label))
            styleRow.addView(card, LinearLayout.LayoutParams(dp(context, 86f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (idx < NavAvatarStyle.entries.lastIndex) marginEnd = dp(context, 8f)
            })
        }

        root.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(styleRow)
        })

        root.addView(colorTitle)

        NavAvatarColor.entries.forEachIndexed { idx, col ->
            val outer = FrameLayout(context).apply {
                val p = dp(context, 4f)
                setPadding(p, p, p, p)
                contentDescription = context.getString(col.labelRes)
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    selectedColor = col
                    refreshAll()
                    onSelectionChanged(selectedStyle, selectedColor)
                }
            }
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(col.argb)
                    setStroke(dp(context, 1f).coerceAtLeast(1), pal.hairline)
                }
            }
            outer.addView(dot, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            swatchFrames.add(col to outer)
            swatchRow.addView(outer, LinearLayout.LayoutParams(dp(context, 42f), dp(context, 42f)).apply {
                if (idx < NavAvatarColor.entries.lastIndex) marginEnd = dp(context, 12f)
            })
        }
        root.addView(swatchRow)

        refreshAll()
        return root
    }
}
