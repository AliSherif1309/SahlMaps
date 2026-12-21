package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.sahl.maps.R
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable

internal fun MainActivity.showMapLayersSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val root = createSheetRoot(this, pal)

    root.addView(TextView(this).apply {
        text = getString(R.string.map_layers_title)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showMapLayersSheet, 14f))
    })

    val themeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, dp(this@showMapLayersSheet, 14f))
    }
    val themes = listOf(
        Triple(com.sahl.maps.data.MapsPrefs.MapThemeMode.AUTO, getString(R.string.theme_auto), intArrayOf(0xFF091E18.toInt(), 0xFFF2F5F3.toInt())),
        Triple(com.sahl.maps.data.MapsPrefs.MapThemeMode.DAY, getString(R.string.theme_daylight_cream), intArrayOf(0xFFF2F5F3.toInt(), 0xFF007A5E.toInt())),
        Triple(com.sahl.maps.data.MapsPrefs.MapThemeMode.NIGHT, getString(R.string.theme_doha_dusk), intArrayOf(0xFF091E18.toInt(), 0xFF1FD199.toInt()))
    )
    themes.forEachIndexed { idx, (mode, label, colors) ->
        val selected = app.prefs.mapThemeMode == mode
        val swatchCard = MaterialCardView(this).apply {
            radius = dp(this@showMapLayersSheet, 14f).toFloat()
            setCardBackgroundColor(if (selected) pal.emerald else pal.innerBg)
            strokeColor = if (selected) pal.gold else pal.stroke
            strokeWidth = dp(this@showMapLayersSheet, if (selected) 2f else 1f)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                app.prefs.mapThemeMode = mode
                applyMapStyle(force = true)
                sheet.dismiss()
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(this@showMapLayersSheet, 8f), dp(this@showMapLayersSheet, 10f), dp(this@showMapLayersSheet, 8f), dp(this@showMapLayersSheet, 10f))
            val previewStrip = LinearLayout(this@showMapLayersSheet).apply {
                orientation = LinearLayout.HORIZONTAL
                clipToOutline = true
                background = roundedDrawable(colors[0], 8f, this@showMapLayersSheet, pal.gold, 1f)
                addView(View(this@showMapLayersSheet).apply { setBackgroundColor(colors[0]) }, LinearLayout.LayoutParams(0, dp(this@showMapLayersSheet, 24f), 1f))
                addView(View(this@showMapLayersSheet).apply { setBackgroundColor(colors[1]) }, LinearLayout.LayoutParams(0, dp(this@showMapLayersSheet, 24f), 1f))
            }
            addView(previewStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@showMapLayersSheet, 24f)))
            addView(TextView(this@showMapLayersSheet).apply {
                text = label
                setTextColor(if (selected) ContextCompat.getColor(this@showMapLayersSheet, R.color.sahl_text_dark) else pal.textPrimary)
                textSize = 11.5f
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, dp(this@showMapLayersSheet, 6f), 0, 0)
            })
        }
        swatchCard.addView(inner)
        themeRow.addView(swatchCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (idx < themes.lastIndex) marginEnd = dp(this@showMapLayersSheet, 8f)
        })
    }
    root.addView(themeRow)
    root.addView(buildHairlineDivider(this, pal))

    fun layerToggle(label: String, checked: Boolean, onToggle: (Boolean) -> Unit): MaterialSwitch =
        MaterialSwitch(this).apply {
            text = label
            setTextColor(pal.textPrimary)
            isChecked = checked
            minHeight = dp(this@showMapLayersSheet, 48f)
            setOnCheckedChangeListener { _, v -> onToggle(v) }
        }

    root.addView(layerToggle(getString(R.string.settings_traffic_label), app.navEngine.state.value.showTraffic) { on ->
        if (app.navEngine.state.value.showTraffic != on) {
            app.navEngine.toggleTraffic()
            applyMapStyle(force = true)
            if (on) refreshIncidentsForVisibleBounds(force = true)
        }
    })
    root.addView(layerToggle(getString(R.string.settings_show_incidents), app.prefs.showTrafficIncidents) { on ->
        app.prefs.showTrafficIncidents = on
        map?.getStyle { style ->
            com.sahl.maps.ui.MapRouteRenderer.setOverlayVisibility(
                style,
                showIncidents = on,
                showCameras = app.prefs.showSpeedCameras
            )
        }
    })
    root.addView(layerToggle(getString(R.string.settings_show_cameras), app.prefs.showSpeedCameras) { on ->
        app.prefs.showSpeedCameras = on
        map?.getStyle { style ->
            com.sahl.maps.ui.MapRouteRenderer.setOverlayVisibility(
                style,
                showIncidents = app.prefs.showTrafficIncidents,
                showCameras = on
            )
        }
    })
    root.addView(layerToggle(getString(R.string.settings_avoid_tolls), app.prefs.avoidTolls) { on ->
        app.prefs.avoidTolls = on
        chipPreviewAvoidTolls.isChecked = on
        app.navEngine.recalculatePreviewIfActive()
    })
    root.addView(layerToggle(getString(R.string.settings_avoid_highways), app.prefs.avoidHighways) { on ->
        app.prefs.avoidHighways = on
        chipPreviewAvoidHighways.isChecked = on
        app.navEngine.recalculatePreviewIfActive()
    })

    root.addView(buildHairlineDivider(this, pal))
    root.addView(MaterialButton(this).apply {
        text = getString(R.string.offline_manage_btn)
        setIconResource(R.drawable.ic_download)
        iconTint = ColorStateList.valueOf(pal.gold)
        setBackgroundColor(pal.innerBg)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        strokeColor = ColorStateList.valueOf(pal.stroke)
        strokeWidth = dp(this@showMapLayersSheet, 1f)
        cornerRadius = dp(this@showMapLayersSheet, 14f)
        minHeight = dp(this@showMapLayersSheet, 46f)
        setOnClickListener {
            sheet.dismiss()
            showOfflineMapsSheet()
        }
    }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(this@showMapLayersSheet, 12f) })

    sheet.setContentView(root)
    sheet.show()
}
