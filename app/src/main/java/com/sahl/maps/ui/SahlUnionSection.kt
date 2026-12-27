package com.sahl.maps.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.sahl.maps.R

/**
 * Sahl Union card discovering installed Sahl family apps via com.sahl.action.UNION_APP.
 */
object SahlUnionSection {

    private const val ACTION_UNION = "com.sahl.action.UNION_APP"
    private const val META_SHORT_LABEL = "com.sahl.union.short_label"
    private const val META_ORDER = "com.sahl.union.order"
    private const val META_BADGE = "com.sahl.union.badge_icon"

    data class UnionApp(
        val packageName: String,
        val label: String,
        val order: Int,
        val icon: Drawable?,
        val isBadgeGlyph: Boolean
    )

    fun discover(context: Context): List<UnionApp> {
        val pm = context.packageManager
        val self = context.packageName
        val intent = Intent(ACTION_UNION)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.GET_META_DATA)
        }
        return matches
            .filter { it.activityInfo.exported && it.activityInfo.packageName != self }
            .distinctBy { it.activityInfo.packageName }
            .map { info ->
                val act = info.activityInfo
                val pkg = act.packageName
                val meta = act.metaData
                val order = meta?.getInt(META_ORDER, 100) ?: 100
                val labelRes = meta?.getInt(META_SHORT_LABEL, 0) ?: 0
                val label = if (labelRes != 0) {
                    runCatching { context.createPackageContext(pkg, 0).getString(labelRes) }.getOrNull()
                } else null
                val finalLabel = label?.takeIf { it.isNotBlank() }
                    ?: info.loadLabel(pm).toString().ifBlank { pkg }
                val badgeRes = meta?.getInt(META_BADGE, 0) ?: 0
                val badge = if (badgeRes != 0) runCatching { pm.getDrawable(pkg, badgeRes, act.applicationInfo) }.getOrNull() else null
                val appIcon = badge ?: runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                UnionApp(pkg, finalLabel, order, appIcon, badge != null)
            }
            .sortedWith(compareBy<UnionApp> { it.order }.thenBy { it.label })
    }

    fun buildCard(context: Context, palette: SahlUiPalette? = null): View? {
        val apps = discover(context)
        if (apps.isEmpty()) return null

        val dp = { v: Float -> (v * context.resources.displayMetrics.density).toInt() }
        val isDark = palette?.isDark ?: ((context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES)
        val emerald = ContextCompat.getColor(context, R.color.sahl_deep_emerald)
        val gold = if (isDark) ContextCompat.getColor(context, R.color.sahl_warm_gold) else Color.parseColor("#0B5D4B")
        val surface = palette?.cardSurface ?: if (isDark) ContextCompat.getColor(context, R.color.sahl_surface_dark) else Color.parseColor("#FFFFFF")
        val textCol = palette?.textPrimary ?: if (isDark) ContextCompat.getColor(context, R.color.sahl_text_dark) else Color.parseColor("#182622")
        val strokeCol = if (isDark) 0x48E2C25B else (palette?.hairline ?: 0x330B5D4B)

        fun rounded(color: Int, radiusDp: Float, strokeColor: Int? = null) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1.2f), strokeColor)
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 18f, strokeCol)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))

            addView(TextView(context).apply {
                text = context.getString(R.string.sahl_union_title)
                setTextColor(gold)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, dp(10f))
            })

            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            apps.forEach { app ->
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(4f), dp(4f), dp(4f), dp(4f))

                    // Single crisp rounded frame: launcher icons already carry their own frame,
                    // so the icon is only clipped (never wrapped in a second gold/emerald box).
                    val icon = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        clipToOutline = true
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(view: View, outline: android.graphics.Outline) {
                                outline.setRoundRect(0, 0, view.width, view.height, dp(13f).toFloat())
                            }
                        }
                        if (app.icon != null) {
                            setImageDrawable(app.icon)
                            if (app.isBadgeGlyph) {
                                background = rounded(emerald, 13f)
                                setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                                imageTintList = ColorStateList.valueOf(Color.WHITE)
                            }
                        } else {
                            background = rounded(emerald, 13f)
                            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                            setImageResource(R.drawable.ic_notification_small)
                        }
                    }
                    addView(icon, LinearLayout.LayoutParams(dp(52f), dp(52f)))
                    addView(TextView(context).apply {
                        text = app.label
                        setTextColor(textCol)
                        textSize = 11f
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(4f), 0, 0)
                    }, LinearLayout.LayoutParams(dp(72f), LinearLayout.LayoutParams.WRAP_CONTENT))
                    setOnClickListener {
                        context.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }
                row.addView(tile)
            }

            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }
    }
}
