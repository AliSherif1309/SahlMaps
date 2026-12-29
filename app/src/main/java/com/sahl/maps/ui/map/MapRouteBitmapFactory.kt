package com.sahl.maps.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.sahl.maps.nav.AlternativeRoutePolicy
import com.sahl.maps.ui.MapRouteRenderer

/**
 * Pure Android Canvas/Bitmap sprite generators and fork-gate palette helpers
 * extracted from [MapRouteRenderer].
 */
internal object MapRouteBitmapFactory {

    internal const val FORK_GATE_DAY_BG = "#F1F5F9"
    internal const val FORK_GATE_DAY_TEXT = "#334155"
    internal const val FORK_GATE_DAY_BORDER = "#687E96"
    internal const val FORK_GATE_NIGHT_BG = "#141E29"
    internal const val FORK_GATE_NIGHT_TEXT = "#D8E4F0"
    internal const val FORK_GATE_NIGHT_BORDER = "#647C96"
    internal const val FORK_GATE_FASTER_ACCENT = "#38BDF8"
    internal const val FORK_GATE_FASTER_DAY_ACCENT = "#0284C7"
    internal const val FORK_GATE_FASTER_NIGHT_BG = "#0B2233"
    internal const val FORK_GATE_FASTER_DAY_BG = "#E6F6FE"
    internal const val FORK_GATE_SAME_ACCENT = "#7DA2CE"
    internal const val FORK_GATE_SAME_DAY_ACCENT = "#5A82B0"
    internal const val FORK_GATE_SAME_NIGHT_BG = "#132132"
    internal const val FORK_GATE_SAME_DAY_BG = "#EDF4FB"

    fun createTurnArrowHeadBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val head = Path().apply {
            moveTo(48f, 10f)
            lineTo(84f, 76f)
            lineTo(48f, 61f)
            lineTo(12f, 76f)
            close()
        }
        val shadow = Path(head).apply { offset(0f, 3.5f) }
        canvas.drawPath(shadow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#05241C")
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
        canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFFF")
            style = Paint.Style.FILL
        })
        return bmp
    }

    fun resolveForkGatePalette(
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone =
            if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): MapRouteRenderer.ForkGatePalette = when {
        isSelected -> MapRouteRenderer.ForkGatePalette(
            bgHex = "#0E2A22",
            textHex = "#F8F5EE",
            borderHex = MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR,
            arrowHex = MapRouteRenderer.NIGHT_ROUTE_CLEAR_COLOR
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.FASTER && isDark -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_FASTER_NIGHT_BG,
            textHex = "#E0F7FF",
            borderHex = FORK_GATE_FASTER_ACCENT,
            arrowHex = FORK_GATE_FASTER_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_FASTER_DAY_BG,
            textHex = "#073552",
            borderHex = FORK_GATE_FASTER_DAY_ACCENT,
            arrowHex = FORK_GATE_FASTER_DAY_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA && isDark -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_SAME_NIGHT_BG,
            textHex = "#E2EEF9",
            borderHex = FORK_GATE_SAME_ACCENT,
            arrowHex = FORK_GATE_SAME_ACCENT
        )
        deltaTone == AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_SAME_DAY_BG,
            textHex = "#1E3A5F",
            borderHex = FORK_GATE_SAME_DAY_ACCENT,
            arrowHex = FORK_GATE_SAME_DAY_ACCENT
        )
        isDark -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_NIGHT_BG,
            textHex = FORK_GATE_NIGHT_TEXT,
            borderHex = FORK_GATE_NIGHT_BORDER,
            arrowHex = FORK_GATE_NIGHT_BORDER
        )
        else -> MapRouteRenderer.ForkGatePalette(
            bgHex = FORK_GATE_DAY_BG,
            textHex = FORK_GATE_DAY_TEXT,
            borderHex = FORK_GATE_DAY_BORDER,
            arrowHex = FORK_GATE_DAY_BORDER
        )
    }

    fun createForkDotBitmap(
        isFaster: Boolean,
        isDark: Boolean,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone =
            if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap {
        val size = 56
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f

        val coreHex = MapRouteRenderer.resolveAltRouteLineColor(deltaTone, isDark)
        val glowRgb = Color.parseColor(coreHex) and 0x00FFFFFF
        val casingHex = when (deltaTone) {
            AlternativeRoutePolicy.AltRouteDeltaTone.FASTER -> "#082940"
            AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA -> "#162A42"
            AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER ->
                if (isDark) MapRouteRenderer.NIGHT_ALT_ROUTE_CASING_COLOR else MapRouteRenderer.DAY_ALT_ROUTE_CASING_COLOR
        }

        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx,
                cy,
                25f,
                intArrayOf((0xB8 shl 24) or glowRgb, (0x44 shl 24) or glowRgb, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, 25f, glowPaint)

        canvas.drawCircle(cx, cy, 12.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(casingHex)
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, 8.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(coreHex)
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx - 2.0f, cy - 2.0f, 2.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFDF7")
            alpha = 215
            style = Paint.Style.FILL
        })
        return bmp
    }

    fun createForkGatePillBitmap(
        label: String,
        isSelected: Boolean,
        isDark: Boolean,
        isFaster: Boolean = false,
        branchSide: AlternativeRoutePolicy.ForkBranchSide? = null,
        deltaTone: AlternativeRoutePolicy.AltRouteDeltaTone =
            if (isFaster) AlternativeRoutePolicy.AltRouteDeltaTone.FASTER else AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER
    ): Bitmap {
        val palette = resolveForkGatePalette(isSelected = isSelected, isDark = isDark, isFaster = isFaster, deltaTone = deltaTone)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 34f
            typeface = runCatching { com.aly.typography.ArabicFonts.boldTypeface() }
                .getOrDefault(Typeface.create(Typeface.DEFAULT, Typeface.BOLD))
            color = Color.parseColor(palette.textHex)
        }
        val textWidth = textPaint.measureText(label)
        val showArrow = !isSelected && branchSide != null
        val arrowBoxW = if (showArrow) 24f else 0f
        val arrowGap = if (showArrow) 8f else 0f
        val hPad = 20f
        val vPad = 13f
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val contentW = textWidth + arrowBoxW + arrowGap
        val w = (contentW + hPad * 2f + 10f).toInt().coerceAtLeast(86)
        val h = (textHeight + vPad * 2f + 10f).toInt().coerceAtLeast(58)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(5f, 3f, w - 5f, h - 7f)
        val radius = 15f

        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 3f, rect.right, rect.bottom + 3f),
            radius,
            radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x62000000
                style = Paint.Style.FILL
            }
        )
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(palette.bgHex)
            style = Paint.Style.FILL
        })
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(palette.borderHex)
            style = Paint.Style.STROKE
            strokeWidth = 4.4f
        })

        val contentStartX = rect.centerX() - contentW / 2f
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        val arrowOnRight = showArrow && branchSide == AlternativeRoutePolicy.ForkBranchSide.RIGHT
        val textX = if (showArrow && !arrowOnRight) contentStartX + arrowBoxW + arrowGap else contentStartX
        canvas.drawText(label, textX, baseline, textPaint)

        if (showArrow && branchSide != null) {
            val arrowCenterX = if (arrowOnRight) {
                textX + textWidth + arrowGap + arrowBoxW / 2f
            } else {
                contentStartX + arrowBoxW / 2f
            }
            drawForkGateArrow(
                canvas = canvas,
                cx = arrowCenterX,
                cy = rect.centerY(),
                side = branchSide,
                colorInt = Color.parseColor(palette.arrowHex)
            )
        }
        return bmp
    }

    private fun drawForkGateArrow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: AlternativeRoutePolicy.ForkBranchSide,
        colorInt: Int
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.FILL
        }
        val shaft = Path()
        val head = Path()
        when (side) {
            AlternativeRoutePolicy.ForkBranchSide.RIGHT -> {
                shaft.moveTo(cx - 7.5f, cy + 7.5f)
                shaft.lineTo(cx + 5.0f, cy - 5.0f)
                head.moveTo(cx + 9.0f, cy - 9.0f)
                head.lineTo(cx - 1.5f, cy - 7.5f)
                head.lineTo(cx + 7.5f, cy + 1.5f)
                head.close()
            }
            AlternativeRoutePolicy.ForkBranchSide.LEFT -> {
                shaft.moveTo(cx + 7.5f, cy + 7.5f)
                shaft.lineTo(cx - 5.0f, cy - 5.0f)
                head.moveTo(cx - 9.0f, cy - 9.0f)
                head.lineTo(cx + 1.5f, cy - 7.5f)
                head.lineTo(cx - 7.5f, cy + 1.5f)
                head.close()
            }
            AlternativeRoutePolicy.ForkBranchSide.AHEAD -> {
                shaft.moveTo(cx, cy + 8.5f)
                shaft.lineTo(cx, cy - 3.5f)
                head.moveTo(cx, cy - 10.0f)
                head.lineTo(cx - 7.0f, cy - 1.0f)
                head.lineTo(cx + 7.0f, cy - 1.0f)
                head.close()
            }
        }
        canvas.drawPath(shaft, strokePaint)
        canvas.drawPath(head, fillPaint)
    }

    fun createRouteChevronBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val chevron = Path().apply {
            moveTo(20f, 15f)
            lineTo(44f, 32f)
            lineTo(20f, 49f)
        }
        val dropShadow = Path(chevron).apply { offset(0f, 1.5f) }
        canvas.drawPath(dropShadow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3D031510
            style = Paint.Style.STROKE
            strokeWidth = 10.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        })
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x7305241C
            style = Paint.Style.STROKE
            strokeWidth = 9.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        })
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xA6FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 6.0f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        })
        return bmp
    }

    /**
     * Soft radial dark-emerald contact shadow beneath the 3D car puck so white vehicles
     * separate cleanly with tactile depth over the bright emerald route ribbon.
     */
    fun createPuckGroundingShadowBitmap(): Bitmap {
        val size = 144
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f + 4f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                size * 0.44f,
                intArrayOf(0xB3031510.toInt(), 0x66041F18, 0x22041F18, 0x00041F18),
                floatArrayOf(0f, 0.46f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.scale(0.84f, 1.0f, cx, cy)
        canvas.drawCircle(cx, cy, size * 0.44f, paint)
        canvas.restore()
        return bmp
    }

    fun createIncidentBadgeBitmap(bgHex: String, glyph: String): Bitmap {
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x44000000
            style = Paint.Style.FILL
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(bgHex)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8F6F0")
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 31f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawCircle(cx, cy + 2f, 26f, shadowPaint)
        canvas.drawCircle(cx, cy, 25f, bgPaint)
        canvas.drawCircle(cx, cy, 25f, borderPaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(glyph, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        return bmp
    }

    fun renderHeadingConeBitmap(): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val path = Path().apply {
            moveTo(64f, 124f)
            lineTo(18f, 10f)
            lineTo(110f, 10f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                64f, 124f, 64f, 10f,
                intArrayOf(0x662B8A65, 0x222B8A65, 0x002B8A65),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(path, paint)
        return bmp
    }

    fun createTrafficSignalBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val badgeRect = RectF(10f, 6f, size - 10f, size - 6f)

        canvas.drawRoundRect(RectF(10f, 8f, size - 10f, size - 4f), 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawRoundRect(badgeRect, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF20A221B.toInt()
            style = Paint.Style.FILL
        })
        canvas.drawRoundRect(badgeRect, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCE5BC54.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        })

        val housingRect = RectF(cx - 10f, 13f, cx + 10f, size - 13f)
        canvas.drawRoundRect(housingRect, 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF040E0B.toInt()
            style = Paint.Style.FILL
        })

        val ledRadius = 4.6f
        val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        ledPaint.color = 0xFFEF4444.toInt()
        canvas.drawCircle(cx, cy - 11.5f, ledRadius, ledPaint)
        ledPaint.color = 0xFFF59E0B.toInt()
        canvas.drawCircle(cx, cy, ledRadius, ledPaint)
        ledPaint.color = 0xFF22C55E.toInt()
        canvas.drawCircle(cx, cy + 11.5f, ledRadius, ledPaint)
        return bmp
    }

    fun createDestinationPinBitmap(): Bitmap {
        val w = 128
        val h = 160
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val headCy = 52f
        val headR = 42f
        val tipY = h - 6f

        val pinPath = Path().apply {
            moveTo(cx, tipY)
            cubicTo(cx - 8f, tipY - 26f, cx - headR - 3f, headCy + 26f, cx - headR, headCy)
            arcTo(RectF(cx - headR, headCy - headR, cx + headR, headCy + headR), 180f, 180f, false)
            cubicTo(cx + headR + 3f, headCy + 26f, cx + 8f, tipY - 26f, cx, tipY)
            close()
        }

        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx - headR, headCy - headR, cx + headR, tipY,
                intArrayOf(0xFFF7DF94.toInt(), 0xFFE5BC54.toInt(), 0xFFB7892E.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(pinPath, bodyPaint)

        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            color = 0x80FFF9E6.toInt()
        }
        val hiRect = RectF(cx - headR + 8f, headCy - headR + 8f, cx + headR - 8f, headCy + headR - 8f)
        canvas.drawArc(hiRect, 200f, 75f, false, highlightPaint)

        canvas.drawPath(pinPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeJoin = Paint.Join.ROUND
            color = 0xFF071A14.toInt()
        })

        val innerR = 26f
        canvas.drawCircle(cx, headCy, innerR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF071A14.toInt()
        })
        canvas.drawCircle(cx, headCy, innerR - 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = 0xCCF5DC92.toInt()
        })

        val poleX = cx - 10f
        val poleTop = headCy - 13f
        val poleBottom = headCy + 14f
        canvas.drawLine(poleX, poleTop, poleX, poleBottom, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            strokeCap = Paint.Cap.ROUND
            color = 0xFFE5BC54.toInt()
        })

        val flagLeft = poleX + 2.5f
        val flagTop = poleTop + 1f
        val cellW = 7f
        val cellH = 6.5f
        val lightCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8F7F2.toInt(); style = Paint.Style.FILL }
        val darkCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF143C31.toInt(); style = Paint.Style.FILL }
        for (row in 0 until 2) {
            for (col in 0 until 3) {
                val l = flagLeft + col * cellW
                val t = flagTop + row * cellH
                canvas.drawRect(l, t, l + cellW, t + cellH, if ((row + col) % 2 == 0) lightCellPaint else darkCellPaint)
            }
        }
        canvas.drawRect(flagLeft, flagTop, flagLeft + 3 * cellW, flagTop + 2 * cellH, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0xFFE5BC54.toInt()
        })
        return bmp
    }

    fun createSpeedBumpBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val badgeRect = RectF(6f, 6f, size - 6f, size - 6f)

        canvas.drawRoundRect(RectF(6f, 8f, size - 6f, size - 4f), 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawRoundRect(badgeRect, 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2261909.toInt()
            style = Paint.Style.FILL
        })
        canvas.drawRoundRect(badgeRect, 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFA726.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
        })

        val roadY = cy + 10f
        canvas.drawLine(14f, roadY, size - 14f, roadY, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFD54F.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.6f
            strokeCap = Paint.Cap.ROUND
        })

        val humpPath = Path().apply {
            moveTo(15f, roadY - 2f)
            cubicTo(22f, roadY - 2f, 24f, cy - 12f, cx, cy - 12f)
            cubicTo(size - 24f, cy - 12f, size - 22f, roadY - 2f, size - 15f, roadY - 2f)
            close()
        }
        canvas.drawPath(humpPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFA726.toInt()
            style = Paint.Style.FILL
        })

        val highlightPath = Path().apply {
            moveTo(22f, cy - 2f)
            quadTo(cx, cy - 10f, size - 22f, cy - 2f)
        }
        canvas.drawPath(highlightPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFF8E1.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
        })
        return bmp
    }

    fun createFavoritePinBitmap(): Bitmap {
        val size = 76
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val r = size * 0.40f
        canvas.drawCircle(cx, cy + 2f, r + 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, r + 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5BC54")
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, r - 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D2B22")
            style = Paint.Style.FILL
        })
        val starPath = Path()
        val outerR = r * 0.56f
        val innerR = r * 0.25f
        for (i in 0 until 10) {
            val angle = Math.toRadians(-90.0 + i * 36.0)
            val rad = if (i % 2 == 0) outerR else innerR
            val x = cx + (kotlin.math.cos(angle) * rad).toFloat()
            val y = cy + (kotlin.math.sin(angle) * rad).toFloat()
            if (i == 0) starPath.moveTo(x, y) else starPath.lineTo(x, y)
        }
        starPath.close()
        canvas.drawPath(starPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5D68B")
            style = Paint.Style.FILL
        })
        return bmp
    }

    fun createWaypointBadgeBitmap(index: Int): Bitmap {
        val clamped = index.coerceIn(1, 9)
        val size = 80
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val r = size * 0.39f
        canvas.drawCircle(cx, cy + 2.5f, r + 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, r + 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5BC54")
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, r - 3.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D2B22")
            style = Paint.Style.FILL
        })
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5D68B")
            textAlign = Paint.Align.CENTER
            textSize = size * 0.44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val fm = textPaint.fontMetrics
        canvas.drawText(clamped.toString(), cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        return bmp
    }
}
