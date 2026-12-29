package com.sahl.maps.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles

/**
 * Shared flagship Sahl Maps UI components: sculpted squircle icon badges, unified pill-toggle rows,
 * sheet headers, hero gradients, and live mini-map / dark-contrast preview views.
 */
object SahlDesignComponents {

    /** Adaptive primary brand accent: warm Sahl Gold on Doha Dusk, Deep Emerald on Daylight Cream. */
    fun accentOf(pal: SahlUiPalette): Int = if (pal.isDark) pal.gold else pal.emerald

    /** Soft tinted fill behind squircle icon badges. */
    fun badgeFillOf(pal: SahlUiPalette, customAccent: Int? = null): Int {
        val c = customAccent ?: accentOf(pal)
        val alpha = if (pal.isDark) 0x24 else 0x16
        return (alpha shl 24) or (c and 0x00FFFFFF)
    }

    /** Soft stroke around squircle icon badges. */
    fun badgeStrokeOf(pal: SahlUiPalette, customAccent: Int? = null): Int {
        val c = customAccent ?: accentOf(pal)
        val alpha = if (pal.isDark) 0x48 else 0x2B
        return (alpha shl 24) or (c and 0x00FFFFFF)
    }

    /** Adaptive tonal circular surface for floating icon actions (Share, Simulate, Settings, Arrived). */
    fun tonalCircleDrawable(
        context: Context,
        pal: SahlUiPalette,
        customAccent: Int? = null
    ): GradientDrawable {
        val fill = if (customAccent != null) {
            badgeFillOf(pal, customAccent)
        } else if (pal.isDark) {
            0x22FFFFFF
        } else {
            0x120B5D4B
        }
        val stroke = if (customAccent != null) {
            badgeStrokeOf(pal, customAccent)
        } else if (pal.isDark) {
            0x33FFFFFF
        } else {
            0x260B5D4B
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(dp(context, 1f).coerceAtLeast(1), stroke)
        }
    }

    /** Subtle luxury hero gradient card background. */
    fun heroCardBackground(context: Context, pal: SahlUiPalette): GradientDrawable {
        val colors = if (pal.isDark) {
            intArrayOf(0xFF133A2E.toInt(), 0xFF0C241D.toInt(), 0xFF0A1915.toInt())
        } else {
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFF4EFE2.toInt())
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(context, 20f).toFloat()
            setStroke(
                dp(context, 1.2f).coerceAtLeast(1),
                if (pal.isDark) 0x66E2C25B else 0x4D0B5D4B
            )
        }
    }

    /** Sculpted Sahl squircle icon badge (`36dp` default, `11dp` corner radius). */
    fun createIconBadge(
        context: Context,
        pal: SahlUiPalette,
        @DrawableRes iconRes: Int,
        sizeDp: Float = 36f,
        iconPadDp: Float = 8f,
        tintOverride: Int? = null,
        applyTint: Boolean = true
    ): ImageView {
        val tint = tintOverride ?: accentOf(pal)
        return ImageView(context).apply {
            setImageResource(iconRes)
            if (applyTint) {
                imageTintList = ColorStateList.valueOf(tint)
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedDrawable(
                fillColor = badgeFillOf(pal, tintOverride),
                radiusDp = sizeDp * 0.32f,
                context = context,
                strokeColor = badgeStrokeOf(pal, tintOverride),
                strokeDp = 0.9f
            )
            val p = dp(context, iconPadDp)
            setPadding(p, p, p, p)
        }
    }

    /** Unified bottom-sheet header with leading Sahl squircle icon badge, title, and optional subtitle. */
    fun createSheetHeader(
        context: Context,
        pal: SahlUiPalette,
        @DrawableRes iconRes: Int,
        title: String,
        subtitle: String? = null,
        accentOverride: Int? = null
    ): LinearLayout {
        val accent = accentOverride ?: accentOf(pal)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 14f))

            addView(
                createIconBadge(context, pal, iconRes, sizeDp = 40f, iconPadDp = 9f, tintOverride = accent),
                LinearLayout.LayoutParams(dp(context, 40f), dp(context, 40f)).apply {
                    marginEnd = dp(context, 12f)
                }
            )
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title
                    setTextColor(accent)
                    textSize = 18f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!subtitle.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = subtitle
                        setTextColor(pal.textSecondary)
                        textSize = 12.5f
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPadding(0, dp(context, 2f), 0, 0)
                    })
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /**
     * Unified tactile Sahl toggle row with leading squircle icon badge, bold label,
     * optional subtitle, and canonical animated [SahlPillToggle].
     */
    fun createToggleRow(
        context: Context,
        pal: SahlUiPalette,
        @DrawableRes iconRes: Int,
        label: String,
        subtitle: String?,
        checked: Boolean,
        iconTintOverride: Int? = null,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 54f)
            setPadding(0, dp(context, 7f), 0, dp(context, 7f))
        }
        val badge = createIconBadge(
            context = context,
            pal = pal,
            iconRes = iconRes,
            sizeDp = 34f,
            iconPadDp = 7.5f,
            tintOverride = iconTintOverride
        )
        row.addView(badge, LinearLayout.LayoutParams(dp(context, 34f), dp(context, 34f)).apply {
            marginEnd = dp(context, 12f)
        })

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                setTextColor(pal.textPrimary)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(context, 1.5f), 0, 0)
                })
            }
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(context, 10f)
        })

        val toggle = SahlPillToggle(
            context = context,
            isDark = pal.isDark,
            initialChecked = checked,
            onToggle = onChange
        ).apply {
            contentDescription = label
        }
        row.addView(toggle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        row.setOnClickListener { toggle.performClick() }
        return row
    }

    /** Compact status pill badge (e.g. "5/5 Ready", "Doha Dusk", "Synced"). */
    fun createStatusPill(
        context: Context,
        label: String,
        fgColor: Int,
        bgColor: Int,
        strokeColor: Int
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(fgColor)
        textSize = 11f
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        fontFeatureSettings = "tnum"
        background = roundedDrawable(bgColor, 999f, context, strokeColor, 0.9f)
        setPadding(dp(context, 9f), dp(context, 4f), dp(context, 9f), dp(context, 4f))
    }
}

/**
 * Stylized live mini-map theme preview shared across SettingsActivity and MapLayersSheet.
 * Renders land, parks, Gulf coastal water, arterial roads, active emerald route, and gold puck dot.
 */
@android.annotation.SuppressLint("ViewConstructor")
class SahlMiniMapPreviewView(
    context: Context,
    private val theme: SahlMapStyles.MapTheme,
    private val strokeCol: Int
) : View(context) {
    private val clipPath = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = strokeCol
        strokeWidth = dp(context, 1f).toFloat()
    }

    private fun drawMapHalf(canvas: Canvas, w: Float, h: Float, isDark: Boolean) {
        val dayPal = SahlMapStyles.dayDesertPalette()
        val darkPal = SahlMapStyles.darkPaletteFor(MapsPrefs.DarkMapContrast.BALANCED)
        fillPaint.color = Color.parseColor(if (isDark) darkPal.land else dayPal.land)
        canvas.drawRect(0f, 0f, w, h, fillPaint)

        // Park block & Gulf water accent
        fillPaint.color = Color.parseColor(if (isDark) darkPal.park else dayPal.park)
        canvas.drawRect(0f, 0f, w * 0.36f, h * 0.44f, fillPaint)
        fillPaint.color = Color.parseColor(if (isDark) darkPal.water else dayPal.water)
        canvas.drawRect(w * 0.66f, h * 0.50f, w, h, fillPaint)

        roadPaint.color = Color.parseColor(if (isDark) darkPal.roadMotorway else dayPal.roadCasing)
        roadPaint.strokeWidth = dp(context, 3.2f).toFloat()
        canvas.drawLine(-w * 0.05f, h * 0.78f, w * 1.05f, h * 0.22f, roadPaint)

        if (!isDark) {
            roadPaint.color = Color.parseColor(dayPal.roadPrimary)
            roadPaint.strokeWidth = dp(context, 1.8f).toFloat()
            canvas.drawLine(-w * 0.05f, h * 0.78f, w * 1.05f, h * 0.22f, roadPaint)
        }

        roadPaint.color = Color.parseColor(if (isDark) darkPal.roadSecondary else dayPal.roadCasingMinor)
        roadPaint.strokeWidth = dp(context, 1.8f).toFloat()
        canvas.drawLine(w * 0.15f, -h * 0.05f, w * 0.85f, h * 1.05f, roadPaint)

        roadPaint.color = if (isDark) 0xFF1FD199.toInt() else 0xFF007A5E.toInt()
        roadPaint.strokeWidth = dp(context, 2.6f).toFloat()
        canvas.drawLine(w * 0.22f, h * 0.08f, w * 0.56f, h * 0.92f, roadPaint)

        // Sahl Gold navigation puck dot along route
        fillPaint.color = 0xFFE2C25B.toInt()
        canvas.drawCircle(w * 0.42f, h * 0.56f, dp(context, 2.8f).toFloat(), fillPaint)
    }

    private val clipRect = RectF()
    private val borderRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = dp(context, 9f).toFloat()
        clipRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(clipRect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        when (theme) {
            SahlMapStyles.MapTheme.DOHA_DUSK -> drawMapHalf(canvas, w, h, true)
            SahlMapStyles.MapTheme.DAYLIGHT_CREAM -> drawMapHalf(canvas, w, h, false)
            SahlMapStyles.MapTheme.AUTO -> {
                canvas.save()
                canvas.clipRect(0f, 0f, w * 0.5f, h)
                drawMapHalf(canvas, w, h, true)
                canvas.restore()

                canvas.save()
                canvas.clipRect(w * 0.5f, 0f, w, h)
                drawMapHalf(canvas, w, h, false)
                canvas.restore()

                // Crisp vertical split seam
                roadPaint.color = 0x80E2C25B.toInt()
                roadPaint.strokeWidth = dp(context, 1f).toFloat()
                canvas.drawLine(w * 0.5f, 0f, w * 0.5f, h, roadPaint)
            }
        }

        canvas.restore()
        borderRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        canvas.drawRoundRect(borderRect, r, r, borderPaint)
    }
}

/**
 * Live dark-mode road contrast preview card shared across SettingsActivity and MapLayersSheet.
 */
@android.annotation.SuppressLint("ViewConstructor")
class SahlDarkContrastPreviewView(
    context: Context,
    private val palette: SahlMapStyles.MapPalette,
    private val strokeCol: Int
) : View(context) {
    private val clipPath = Path()
    private val clipRect = RectF()
    private val borderRect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = strokeCol
        strokeWidth = dp(context, 1f).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = dp(context, 9f).toFloat()
        clipRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(clipRect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        fillPaint.color = Color.parseColor(palette.land)
        canvas.drawRect(0f, 0f, w, h, fillPaint)

        fillPaint.color = Color.parseColor(palette.park)
        canvas.drawRect(0f, 0f, w * 0.34f, h * 0.46f, fillPaint)
        fillPaint.color = Color.parseColor(palette.water)
        canvas.drawRect(w * 0.66f, h * 0.50f, w, h, fillPaint)

        roadPaint.color = Color.parseColor(palette.roadSecondary)
        roadPaint.strokeWidth = dp(context, 2.0f).toFloat()
        canvas.drawLine(w * 0.14f, -h * 0.05f, w * 0.82f, h * 1.05f, roadPaint)

        roadPaint.color = Color.parseColor(palette.roadMotorway)
        roadPaint.strokeWidth = dp(context, 3.2f).toFloat()
        canvas.drawLine(-w * 0.05f, h * 0.78f, w * 1.05f, h * 0.20f, roadPaint)

        roadPaint.color = 0xFF1FD199.toInt()
        roadPaint.strokeWidth = dp(context, 2.3f).toFloat()
        canvas.drawLine(w * 0.24f, h * 0.06f, w * 0.56f, h * 0.94f, roadPaint)

        canvas.restore()
        borderRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        canvas.drawRoundRect(borderRect, r, r, borderPaint)
    }
}
