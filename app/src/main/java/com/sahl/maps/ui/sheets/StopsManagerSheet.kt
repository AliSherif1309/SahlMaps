package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.sahl.maps.R
import com.sahl.maps.data.NavState
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable
import com.sahl.maps.ui.sahlOutlinedButton

internal fun MainActivity.showStopsManagerSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val accent = SahlDesignComponents.accentOf(pal)
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
    val redColor = ContextCompat.getColor(this, R.color.sahl_traffic_red)

    val root = createSheetRoot(this, pal)
    val basePadLeft = root.paddingLeft
    val basePadTop = root.paddingTop
    val basePadRight = root.paddingRight
    val basePadBottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        v.setPadding(
            basePadLeft + bars.left,
            basePadTop,
            basePadRight + bars.right,
            basePadBottom + bars.bottom
        )
        insets
    }

    root.addView(
        SahlDesignComponents.createSheetHeader(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_add_stop,
            title = getString(R.string.stops_manager_title)
        )
    )

    val listCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val clearBtn = sahlOutlinedButton(getString(R.string.stops_manager_clear_all), pal) {}.apply {
        setTextColor(redColor)
        strokeColor = ColorStateList.valueOf(pal.hairline)
        minHeight = dp(this@showStopsManagerSheet, 46f)
    }

    fun renderStops(st: NavState) {
        listCol.removeAllViews()
        val route = st.route
        val waypoints = route?.waypoints.orEmpty()
        val legs = route?.legs.orEmpty()

        clearBtn.visibility = if (waypoints.isNotEmpty()) View.VISIBLE else View.GONE

        if (waypoints.isEmpty()) {
            listCol.addView(TextView(this).apply {
                text = getString(R.string.stops_manager_empty)
                setTextColor(pal.textSecondary)
                textSize = 13.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(
                    dp(this@showStopsManagerSheet, 4f),
                    dp(this@showStopsManagerSheet, 8f),
                    dp(this@showStopsManagerSheet, 4f),
                    dp(this@showStopsManagerSheet, 10f)
                )
            })
        } else {
            waypoints.forEachIndexed { idx, wp ->
                val leg = legs.getOrNull(idx)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedDrawable(pal.innerBg, 14f, this@showStopsManagerSheet, pal.hairline, 1f)
                    setPadding(
                        dp(this@showStopsManagerSheet, 10f),
                        dp(this@showStopsManagerSheet, 10f),
                        dp(this@showStopsManagerSheet, 6f),
                        dp(this@showStopsManagerSheet, 10f)
                    )
                }

                // Numbered stop badge
                val badge = TextView(this).apply {
                    text = getString(R.string.stop_number_fmt, idx + 1)
                    gravity = Gravity.CENTER
                    setTextColor(if (pal.isDark) 0xFF091E18.toInt() else textDark)
                    textSize = 12.5f
                    setTypeface(typeface, Typeface.BOLD)
                    background = roundedDrawable(
                        fillColor = if (pal.isDark) pal.gold else pal.emerald,
                        radiusDp = 999f,
                        context = this@showStopsManagerSheet
                    )
                }
                row.addView(badge, LinearLayout.LayoutParams(
                    dp(this@showStopsManagerSheet, 26f),
                    dp(this@showStopsManagerSheet, 26f)
                ).apply { marginEnd = dp(this@showStopsManagerSheet, 10f) })

                val meta = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@showStopsManagerSheet).apply {
                        text = wp.displayTitle
                        setTextColor(pal.textPrimary)
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    val legText = if (leg != null && leg.distanceMeters > 0) {
                        val d = Formatters.formatDistance(this@showStopsManagerSheet, leg.distanceMeters)
                        val t = Formatters.formatDuration(this@showStopsManagerSheet, leg.durationSeconds)
                        "$t · $d"
                    } else {
                        wp.address.takeIf { it.isNotBlank() }.orEmpty()
                    }
                    if (legText.isNotBlank()) {
                        addView(TextView(this@showStopsManagerSheet).apply {
                            text = legText
                            setTextColor(pal.textSecondary)
                            textSize = 12f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            setPadding(0, dp(this@showStopsManagerSheet, 2f), 0, 0)
                        })
                    }
                }
                row.addView(meta, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

                // Move Up
                val btnUp = ImageButton(this).apply {
                    setImageResource(R.drawable.ic_chevron_down)
                    rotation = 180f
                    imageTintList = ColorStateList.valueOf(if (idx > 0) pal.textPrimary else pal.textSecondary)
                    alpha = if (idx > 0) 1f else 0.35f
                    isEnabled = idx > 0
                    background = null
                    contentDescription = getString(R.string.stops_manager_title)
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        app.navEngine.reorderWaypoints(idx, idx - 1)
                        renderStops(app.navEngine.state.value)
                    }
                }
                // Move Down
                val btnDown = ImageButton(this).apply {
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = ColorStateList.valueOf(if (idx < waypoints.lastIndex) pal.textPrimary else pal.textSecondary)
                    alpha = if (idx < waypoints.lastIndex) 1f else 0.35f
                    isEnabled = idx < waypoints.lastIndex
                    background = null
                    contentDescription = getString(R.string.stops_manager_title)
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        app.navEngine.reorderWaypoints(idx, idx + 1)
                        renderStops(app.navEngine.state.value)
                    }
                }
                // Remove Stop
                val btnRemove = ImageButton(this).apply {
                    setImageResource(R.drawable.ic_close)
                    imageTintList = ColorStateList.valueOf(redColor)
                    background = null
                    contentDescription = getString(R.string.offline_delete)
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        app.navEngine.removeWaypoint(idx)
                        renderStops(app.navEngine.state.value)
                    }
                }

                val btnSize = dp(this, 36f)
                row.addView(btnUp, LinearLayout.LayoutParams(btnSize, btnSize))
                row.addView(btnDown, LinearLayout.LayoutParams(btnSize, btnSize))
                row.addView(btnRemove, LinearLayout.LayoutParams(btnSize, btnSize))

                listCol.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(this@showStopsManagerSheet, 8f) })
            }
        }

        // Final destination row
        val dest = route?.destination
        if (dest != null) {
            if (waypoints.isNotEmpty()) {
                listCol.addView(buildHairlineDivider(this, pal).apply {
                    (layoutParams as? LinearLayout.LayoutParams)?.apply {
                        topMargin = dp(this@showStopsManagerSheet, 2f)
                        bottomMargin = dp(this@showStopsManagerSheet, 8f)
                    }
                })
            }
            val finalLeg = if (legs.isNotEmpty() && legs.size > waypoints.size) legs.lastOrNull() else null
            val destRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0x260B5D4B else 0x140B5D4B,
                    radiusDp = 14f,
                    context = this@showStopsManagerSheet,
                    strokeColor = pal.gold,
                    strokeDp = 1f
                )
                setPadding(
                    dp(this@showStopsManagerSheet, 10f),
                    dp(this@showStopsManagerSheet, 10f),
                    dp(this@showStopsManagerSheet, 12f),
                    dp(this@showStopsManagerSheet, 10f)
                )
                addView(ImageView(this@showStopsManagerSheet).apply {
                    setImageResource(R.drawable.ic_maneuver_arrive)
                    imageTintList = ColorStateList.valueOf(pal.gold)
                }, LinearLayout.LayoutParams(dp(this@showStopsManagerSheet, 24f), dp(this@showStopsManagerSheet, 24f)).apply {
                    marginEnd = dp(this@showStopsManagerSheet, 10f)
                })
                addView(LinearLayout(this@showStopsManagerSheet).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@showStopsManagerSheet).apply {
                        text = dest.displayTitle
                        setTextColor(pal.textPrimary)
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    val subText = if (finalLeg != null && finalLeg.distanceMeters > 0) {
                        val d = Formatters.formatDistance(this@showStopsManagerSheet, finalLeg.distanceMeters)
                        val t = Formatters.formatDuration(this@showStopsManagerSheet, finalLeg.durationSeconds)
                        "${getString(R.string.stops_final_dest_badge)} · $t · $d"
                    } else {
                        getString(R.string.stops_final_dest_badge)
                    }
                    addView(TextView(this@showStopsManagerSheet).apply {
                        text = subText
                        setTextColor(accent)
                        textSize = 11.5f
                        setTypeface(typeface, Typeface.BOLD)
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPadding(0, dp(this@showStopsManagerSheet, 2f), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            listCol.addView(destRow)
        }
    }

    val maxListH = minOf(dp(this, 320f), (resources.displayMetrics.heightPixels * 0.48f).toInt())
    root.addView(ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(listCol)
    }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = dp(this@showStopsManagerSheet, 12f)
    }.also {
        // Cap height only softly via measure; ScrollView handles overflow cleanly
        if (app.navEngine.state.value.route?.waypoints.orEmpty().size >= 4) {
            it.height = maxListH
        }
    })

    val btnAdd = MaterialButton(this).apply {
        text = getString(R.string.stops_manager_add_btn)
        setIconResource(R.drawable.ic_add_stop)
        iconTint = ColorStateList.valueOf(pal.gold)
        setBackgroundColor(pal.emerald)
        setTextColor(textDark)
        cornerRadius = dp(this@showStopsManagerSheet, 14f)
        minHeight = dp(this@showStopsManagerSheet, 48f)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        attachSahlPressSpring()
        setOnClickListener {
            sheet.dismiss()
            showAddStopSheet(initialCategory = null)
        }
    }
    root.addView(btnAdd, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))

    clearBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        app.navEngine.clearWaypoints()
        sheet.dismiss()
    }
    root.addView(clearBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(this@showStopsManagerSheet, 8f) })

    renderStops(app.navEngine.state.value)
    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}
