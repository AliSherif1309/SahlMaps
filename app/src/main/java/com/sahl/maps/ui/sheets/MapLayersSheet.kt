package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.R
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.SahlMiniMapPreviewView
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable

internal fun MainActivity.showMapLayersSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val accent = SahlDesignComponents.accentOf(pal)
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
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
            iconRes = R.drawable.ic_layers,
            title = getString(R.string.map_layers_title),
            subtitle = getString(R.string.map_layers_subtitle)
        )
    )

    val contentCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    // Live Stylized Mini-Map Theme Swatches
    val themeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, dp(this@showMapLayersSheet, 14f))
    }
    val themes = listOf(
        Triple(MapsPrefs.MapThemeMode.AUTO, SahlMapStyles.MapTheme.AUTO, getString(R.string.theme_auto)),
        Triple(MapsPrefs.MapThemeMode.DAY, SahlMapStyles.MapTheme.DAYLIGHT_CREAM, getString(R.string.theme_daylight_cream)),
        Triple(MapsPrefs.MapThemeMode.NIGHT, SahlMapStyles.MapTheme.DOHA_DUSK, getString(R.string.theme_doha_dusk))
    )
    themes.forEachIndexed { idx, (mode, previewTheme, label) ->
        val selected = app.prefs.mapThemeMode == mode
        val swatchCard = MaterialCardView(this).apply {
            radius = dp(this@showMapLayersSheet, 15f).toFloat()
            setCardBackgroundColor(if (selected) pal.emerald else pal.innerBg)
            strokeColor = if (selected) pal.gold else pal.hairline
            strokeWidth = dp(this@showMapLayersSheet, if (selected) 2f else 1f)
            cardElevation = if (selected) dp(this@showMapLayersSheet, 4f).toFloat() else 0f
            attachSahlPressSpring()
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
            setPadding(
                dp(this@showMapLayersSheet, 8f),
                dp(this@showMapLayersSheet, 8f),
                dp(this@showMapLayersSheet, 8f),
                dp(this@showMapLayersSheet, 10f)
            )
            addView(
                SahlMiniMapPreviewView(this@showMapLayersSheet, previewTheme, pal.hairline),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@showMapLayersSheet, 44f))
            )
            addView(TextView(this@showMapLayersSheet).apply {
                text = label
                setTextColor(if (selected) textDark else pal.textPrimary)
                textSize = 11.5f
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(this@showMapLayersSheet, 7f), 0, 0)
            })
        }
        swatchCard.addView(inner)
        themeRow.addView(swatchCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (idx < themes.lastIndex) marginEnd = dp(this@showMapLayersSheet, 8f)
        })
    }
    contentCol.addView(themeRow)

    fun groupCard(sectionTitle: String, rows: List<View>): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedDrawable(pal.innerBg, 16f, this@showMapLayersSheet, pal.hairline, 1f)
        setPadding(
            dp(this@showMapLayersSheet, 14f),
            dp(this@showMapLayersSheet, 12f),
            dp(this@showMapLayersSheet, 14f),
            dp(this@showMapLayersSheet, 6f)
        )
        addView(TextView(this@showMapLayersSheet).apply {
            text = sectionTitle
            setTextColor(accent)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@showMapLayersSheet, 4f))
        })
        rows.forEachIndexed { idx, row ->
            addView(row)
            if (idx < rows.lastIndex) {
                addView(buildHairlineDivider(this@showMapLayersSheet, pal, startMarginDp = 46f))
            }
        }
    }

    val overlayRows = listOf(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_traffic,
            label = getString(R.string.settings_traffic_label),
            subtitle = null,
            checked = app.navEngine.state.value.showTraffic
        ) { on ->
            if (app.navEngine.state.value.showTraffic != on) {
                app.navEngine.toggleTraffic()
                val mlMap = map
                if (mlMap != null) {
                    mlMap.getStyle { style ->
                        val toggled = com.sahl.maps.ui.MapRouteRenderer.setTrafficLayerVisible(style, on)
                        if (!toggled) {
                            applyMapStyle(force = true)
                        }
                    }
                } else {
                    applyMapStyle(force = true)
                }
                if (on) refreshIncidentsForVisibleBounds(force = true)
            }
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_warning,
            label = getString(R.string.settings_show_incidents),
            subtitle = null,
            checked = app.prefs.showTrafficIncidents
        ) { on ->
            app.prefs.showTrafficIncidents = on
            map?.getStyle { style ->
                com.sahl.maps.ui.MapRouteRenderer.setOverlayVisibility(
                    style,
                    showIncidents = on,
                    showCameras = app.prefs.showSpeedCameras
                )
            }
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_speed_camera,
            label = getString(R.string.settings_show_cameras),
            subtitle = null,
            checked = app.prefs.showSpeedCameras
        ) { on ->
            app.prefs.showSpeedCameras = on
            map?.getStyle { style ->
                com.sahl.maps.ui.MapRouteRenderer.setOverlayVisibility(
                    style,
                    showIncidents = app.prefs.showTrafficIncidents,
                    showCameras = on
                )
            }
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_star,
            label = getString(R.string.map_layers_show_favorites),
            subtitle = null,
            checked = app.prefs.showFavoritePins
        ) { on ->
            app.prefs.showFavoritePins = on
            map?.getStyle { style ->
                com.sahl.maps.ui.MapRouteRenderer.updateSavedPins(
                    style = style,
                    home = app.savedPlaces.home,
                    work = app.savedPlaces.work,
                    parkedCar = app.savedPlaces.parkedCar,
                    favorites = if (on) app.savedPlaces.getFavorites() else emptyList()
                )
            }
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_sahl_map_engine,
            label = getString(R.string.map_engine_satellite),
            subtitle = null,
            checked = app.prefs.mapBaseEngine == MapsPrefs.MapBaseEngine.SATELLITE_HYBRID
        ) { on ->
            app.prefs.mapBaseEngine = if (on) {
                MapsPrefs.MapBaseEngine.SATELLITE_HYBRID
            } else {
                MapsPrefs.MapBaseEngine.OPEN_FREE_MAP
            }
            applyMapStyle(force = true)
        }
    )
    contentCol.addView(
        groupCard(getString(R.string.map_layers_overlays_title), overlayRows),
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@showMapLayersSheet, 10f) }
    )

    val routingRows = listOf(
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_sahl_toll,
            label = getString(R.string.settings_avoid_tolls),
            subtitle = null,
            checked = app.prefs.avoidTolls
        ) { on ->
            app.prefs.avoidTolls = on
            chipPreviewAvoidTolls.isChecked = on
            app.navEngine.recalculatePreviewIfActive()
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_sahl_highway,
            label = getString(R.string.settings_avoid_highways),
            subtitle = null,
            checked = app.prefs.avoidHighways
        ) { on ->
            app.prefs.avoidHighways = on
            chipPreviewAvoidHighways.isChecked = on
            app.navEngine.recalculatePreviewIfActive()
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_sahl_ferry,
            label = getString(R.string.avoid_ferries),
            subtitle = null,
            checked = app.prefs.avoidFerries
        ) { on ->
            app.prefs.avoidFerries = on
            syncPreviewAvoidChips()
            app.navEngine.recalculatePreviewIfActive()
        },
        SahlDesignComponents.createToggleRow(
            context = this,
            pal = pal,
            iconRes = R.drawable.ic_roadwork,
            label = getString(R.string.avoid_unpaved),
            subtitle = null,
            checked = app.prefs.avoidUnpaved
        ) { on ->
            app.prefs.avoidUnpaved = on
            syncPreviewAvoidChips()
            app.navEngine.recalculatePreviewIfActive()
        }
    )
    contentCol.addView(
        groupCard(getString(R.string.map_layers_routing_title), routingRows),
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@showMapLayersSheet, 12f) }
    )

    contentCol.addView(MaterialButton(this).apply {
        text = getString(R.string.offline_manage_btn)
        setIconResource(R.drawable.ic_download)
        iconTint = ColorStateList.valueOf(accent)
        setBackgroundColor(pal.innerBg)
        setTextColor(accent)
        strokeColor = ColorStateList.valueOf(pal.hairline)
        strokeWidth = dp(this@showMapLayersSheet, 1f)
        cornerRadius = dp(this@showMapLayersSheet, 15f)
        minHeight = dp(this@showMapLayersSheet, 48f)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        attachSahlPressSpring()
        setOnClickListener {
            sheet.dismiss()
            showOfflineMapsSheet()
        }
    }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))

    root.addView(ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(contentCol)
    })

    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
}
