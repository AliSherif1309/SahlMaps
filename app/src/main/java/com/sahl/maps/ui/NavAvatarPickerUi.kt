package com.sahl.maps.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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
import com.sahl.maps.data.VehiclePuckStyle

/**
 * Shared Navigation Avatar & Studio 3D Vehicle Puck picker used both in SettingsActivity
 * and in the quick map-puck BottomSheetDialog.
 */
object NavAvatarPickerUi {

    /**
     * Two-section picker: 6 High-Contrast Curated Navigation Arrows (3x2) and
     * 6 Photorealistic Transparent OEM 3D Vehicle Sprites (3x2), shared across
     * Phone and Android Auto. Every card and the top preview banner display a
     * live `#1FD199` emerald route stripe behind the sprite so the user sees exact
     * contrast before selecting.
     */
    fun buildVehiclePuckPickerContent(
        context: Context,
        pal: SahlUiPalette,
        initialPuckStyle: VehiclePuckStyle,
        initialSizeScale: Float = 1.0f,
        onSizeScaleChanged: ((Float) -> Unit)? = null,
        onPuckSelected: (VehiclePuckStyle) -> Unit
    ): View {
        var selectedPuck = initialPuckStyle
        var selectedScale = com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(initialSizeScale)
        val activeGold = Color.parseColor("#E5BC54")

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val previewStage = FrameLayout(context).apply {
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0xFF0A1B16.toInt() else 0xFFEBE5D8.toInt(),
                radiusDp = 16f,
                context = context,
                strokeColor = pal.hairline,
                strokeDp = 1f
            )
            clipToOutline = true
        }
        previewStage.addView(RoadStageBackdropView(context, pal.isDark), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val previewImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            scaleX = selectedScale
            scaleY = selectedScale
        }
        previewStage.addView(previewImage, FrameLayout.LayoutParams(
            dp(context, 84f),
            dp(context, 84f),
            Gravity.CENTER
        ))
        val previewNameBadge = TextView(context).apply {
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFF8DC"))
            background = roundedDrawable(
                fillColor = 0xCC0A261E.toInt(),
                radiusDp = 999f,
                context = context,
                strokeColor = activeGold,
                strokeDp = 1f
            )
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
        }
        previewStage.addView(previewNameBadge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(context, 8f) })
        root.addView(previewStage, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(context, 138f)
        ).apply { bottomMargin = dp(context, 12f) })

        val labelTitle = TextView(context).apply {
            text = context.getString(R.string.puck_style_label)
            setTextColor(pal.textSecondary)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(context, 6f))
        }
        root.addView(labelTitle)

        val cards = mutableListOf<Triple<VehiclePuckStyle, MaterialCardView, Pair<ImageView, TextView>>>()

        fun refreshPucks() {
            previewImage.setImageBitmap(NavAvatarRenderer.renderVehiclePuck(selectedPuck))
            previewImage.scaleX = selectedScale
            previewImage.scaleY = selectedScale
            previewNameBadge.text = context.getString(selectedPuck.labelRes)
            cards.forEach { (st, card, pair) ->
                val sel = st == selectedPuck
                card.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                card.strokeColor = if (sel) activeGold else pal.hairline
                card.strokeWidth = dp(context, if (sel) 2.2f else 1f)
                pair.first.setImageBitmap(NavAvatarRenderer.renderVehiclePuck(st))
                pair.second.setTextColor(if (sel) Color.parseColor("#FFF8DC") else pal.textPrimary)
                pair.second.setTypeface(pair.second.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        fun addSection(titleRes: Int, items: List<VehiclePuckStyle>, topMarginDp: Float) {
            val sectionHeader = TextView(context).apply {
                text = context.getString(titleRes)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(context, topMarginDp), 0, dp(context, 6f))
            }
            root.addView(sectionHeader)

            val gridContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val rows = items.chunked(3)
            rows.forEachIndexed { rowIdx, rowItems ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                rowItems.forEachIndexed { colIdx, puck ->
                    val spriteStage = FrameLayout(context).apply {
                        clipToOutline = true
                        background = roundedDrawable(
                            fillColor = if (pal.isDark) 0xFF0A1B16.toInt() else 0xFFEAE6DC.toInt(),
                            radiusDp = 10f,
                            context = context
                        )
                    }
                    spriteStage.addView(
                        RouteStripeCardBackdropView(context, pal.isDark),
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                    val icon = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    spriteStage.addView(
                        icon,
                        FrameLayout.LayoutParams(
                            dp(context, 48f),
                            dp(context, 48f),
                            Gravity.CENTER
                        )
                    )

                    val label = TextView(context).apply {
                        text = context.getString(puck.labelRes)
                        textSize = 11f
                        gravity = Gravity.CENTER
                        maxLines = 2
                        minLines = 2
                    }
                    val card = MaterialCardView(context).apply {
                        radius = dp(context, 14f).toFloat()
                        cardElevation = 0f
                        attachSahlPressSpring()
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            selectedPuck = puck
                            refreshPucks()
                            onPuckSelected(selectedPuck)
                        }
                    }
                    card.addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(context, 6f), dp(context, 8f), dp(context, 6f), dp(context, 8f))
                        addView(spriteStage, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(context, 58f)
                        ))
                        addView(label, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(context, 6f) })
                    })
                    cards.add(Triple(puck, card, icon to label))
                    row.addView(card, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx < 2) marginEnd = dp(context, 8f)
                    })
                }
                gridContainer.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx < rows.lastIndex) bottomMargin = dp(context, 8f)
                })
            }
            root.addView(gridContainer)
        }

        addSection(R.string.puck_section_arrows, VehiclePuckStyle.arrows, topMarginDp = 4f)
        addSection(R.string.puck_section_vehicles, VehiclePuckStyle.vehicles, topMarginDp = 12f)

        // Sahl-styled Puck Size Slider (70%..160%, step 10%, default 100%)
        val sliderHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 14f), 0, dp(context, 4f))
        }
        val sliderTitle = TextView(context).apply {
            text = context.getString(R.string.puck_size_label)
            setTextColor(pal.textSecondary)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val pctLabel = TextView(context).apply {
            text = context.getString(R.string.percent_int_fmt, kotlin.math.round(selectedScale * 100f).toInt())
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }
        sliderHeader.addView(sliderTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sliderHeader.addView(pctLabel)
        root.addView(sliderHeader)

        val seekBar = android.widget.SeekBar(context).apply {
            max = 9 // 70% + step * 10% -> 70..160%
            progress = kotlin.math.round((selectedScale - 0.7f) / 0.1f).toInt().coerceIn(0, 9)
            progressTintList = android.content.res.ColorStateList.valueOf(pal.gold)
            thumbTintList = android.content.res.ColorStateList.valueOf(pal.gold)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(pal.hairline)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    val stepScale = com.sahl.maps.data.MapsPrefs.clampPuckSizeScale(0.7f + p * 0.1f)
                    selectedScale = stepScale
                    pctLabel.text = context.getString(R.string.percent_int_fmt, kotlin.math.round(stepScale * 100f).toInt())
                    previewImage.scaleX = stepScale
                    previewImage.scaleY = stepScale
                    if (fromUser) {
                        onSizeScaleChanged?.invoke(stepScale)
                    }
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            })
        }
        root.addView(seekBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        refreshPucks()
        return root
    }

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

        // Live perspective road-strip stage
        val previewStage = FrameLayout(context).apply {
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0xFF0B1117.toInt() else 0xFFEBE5D8.toInt(),
                radiusDp = 16f,
                context = context,
                strokeColor = pal.hairline,
                strokeDp = 1f
            )
            clipToOutline = true
        }
        previewStage.addView(RoadStageBackdropView(context, pal.isDark), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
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
            dp(context, 114f)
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
                val targetScale = if (sel) 1.10f else 1f
                frame.animate().scaleX(targetScale).scaleY(targetScale).setDuration(150L).start()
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

    private class RoadStageBackdropView(
        context: Context,
        private val isDark: Boolean
    ) : View(context) {
        private val clipPath = Path()
        private val clipRect = RectF()
        private val roadPath = Path()
        private val routePath = Path()
        private val casingPath = Path()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val routeCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0A4D39.toInt()
            style = Paint.Style.FILL
        }
        private val routeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1FD199.toInt()
            style = Paint.Style.FILL
        }
        private val shoulderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 1.2f).toFloat()
        }
        private val centerDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 2f).toFloat()
            pathEffect = DashPathEffect(
                floatArrayOf(dp(context, 7f).toFloat(), dp(context, 6f).toFloat()),
                0f
            )
        }
        private var cachedW = -1f
        private var cachedH = -1f
        private var cachedCornerRadius = dp(context, 16f).toFloat()

        private fun ensureShaders(w: Float, h: Float) {
            if (w == cachedW && h == cachedH) return
            cachedW = w
            cachedH = h
            bgPaint.shader = RadialGradient(
                w * 0.5f, h * 0.35f, w * 0.65f,
                if (isDark) 0xFF163026.toInt() else 0xFFD9E8E0.toInt(),
                if (isDark) 0xFF0B1117.toInt() else 0xFFEBE5D8.toInt(),
                Shader.TileMode.CLAMP
            )
            val roadBottomColor = if (isDark) 0xFF1E3B2F.toInt() else 0xFFCFC7B4.toInt()
            roadPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                Color.TRANSPARENT, roadBottomColor,
                Shader.TileMode.CLAMP
            )
            val shoulderBottom = if (isDark) 0x662B8A65 else 0x551F6F50
            shoulderPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                Color.TRANSPARENT, shoulderBottom,
                Shader.TileMode.CLAMP
            )
            centerDashPaint.shader = LinearGradient(
                0f, h * 0.1f, 0f, h,
                Color.TRANSPARENT, 0x66FFFFFF,
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            ensureShaders(w, h)

            clipRect.set(0f, 0f, w, h)
            clipPath.reset()
            clipPath.addRoundRect(clipRect, cachedCornerRadius, cachedCornerRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)

            // Studio radial glow
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            // Perspective trapezoid road with horizon fade
            val topHalf = w * 0.09f
            val botHalf = w * 0.22f
            val cx = w * 0.5f
            roadPath.reset()
            roadPath.moveTo(cx - topHalf, 0f)
            roadPath.lineTo(cx + topHalf, 0f)
            roadPath.lineTo(cx + botHalf, h)
            roadPath.lineTo(cx - botHalf, h)
            roadPath.close()
            canvas.drawPath(roadPath, roadPaint)

            // Live #1FD199 emerald route stripe running down the perspective road
            val routeTopHalf = w * 0.025f
            val routeBotHalf = w * 0.068f
            routePath.reset()
            routePath.moveTo(cx - routeTopHalf, 0f)
            routePath.lineTo(cx + routeTopHalf, 0f)
            routePath.lineTo(cx + routeBotHalf, h)
            routePath.lineTo(cx - routeBotHalf, h)
            routePath.close()

            val casingPadTop = w * 0.008f
            val casingPadBot = w * 0.015f
            casingPath.reset()
            casingPath.moveTo(cx - routeTopHalf - casingPadTop, 0f)
            casingPath.lineTo(cx + routeTopHalf + casingPadTop, 0f)
            casingPath.lineTo(cx + routeBotHalf + casingPadBot, h)
            casingPath.lineTo(cx - routeBotHalf - casingPadBot, h)
            casingPath.close()
            canvas.drawPath(casingPath, routeCasingPaint)
            canvas.drawPath(routePath, routeFillPaint)

            // Shoulder lines
            canvas.drawLine(cx - topHalf, 0f, cx - botHalf, h, shoulderPaint)
            canvas.drawLine(cx + topHalf, 0f, cx + botHalf, h, shoulderPaint)

            // Subtle dashed center sheen over the #1FD199 route line
            canvas.drawLine(cx, h * 0.1f, cx, h, centerDashPaint)

            canvas.restore()
        }
    }

    /**
     * Compact road-surface card backdrop featuring a crisp live `#1FD199` emerald
     * route stripe down the center so users can judge contrast for every arrow and car.
     */
    private class RouteStripeCardBackdropView(
        context: Context,
        private val isDark: Boolean
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0A4D39.toInt()
            style = Paint.Style.FILL
        }
        private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1FD199.toInt()
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            bgPaint.color = if (isDark) 0xFF0B1F19.toInt() else 0xFFE6E1D5.toInt()
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val cx = w * 0.5f
            val roadHalf = w * 0.28f
            roadPaint.color = if (isDark) 0xFF152E25.toInt() else 0xFFD4CFC2.toInt()
            canvas.drawRect(cx - roadHalf, 0f, cx + roadHalf, h, roadPaint)

            val casingHalf = dp(context, 9.5f).toFloat()
            val stripeHalf = dp(context, 7.5f).toFloat()
            canvas.drawRect(cx - casingHalf, 0f, cx + casingHalf, h, casingPaint)
            canvas.drawRect(cx - stripeHalf, 0f, cx + stripeHalf, h, routePaint)
        }
    }
}
