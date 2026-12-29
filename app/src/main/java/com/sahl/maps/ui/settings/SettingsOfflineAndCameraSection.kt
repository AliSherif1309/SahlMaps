package com.sahl.maps.ui.settings

import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aly.typography.ArabicDialogBuilder
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlUiPalette
import com.sahl.maps.ui.SettingsAccordionPolicy
import com.sahl.maps.ui.SettingsActivity
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun SettingsActivity.refreshCameraStatus(app: SahlMapsApp) {
    if (!areCameraViewsInitialized()) return
    val stats = app.cameraStore.getStats()
    val nf = NumberFormat.getIntegerInstance(Formatters.appLocale(this))
    sectionEntries[SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS]?.summaryView?.text =
        getString(R.string.settings_offline_summary_fmt, nf.format(stats.totalActive))
    val importedTotal = stats.importedCount + stats.personalCount
    val lastMs = app.cameraStore.lastOsmRefreshMs()
    val updatedLabel = if (lastMs > 0L) {
        SimpleDateFormat("dd MMM yyyy", Formatters.appLocale(this)).format(Date(lastMs))
    } else {
        getString(R.string.settings_cameras_never)
    }
    val layerState = getString(
        if (app.prefs.showSpeedCameras) R.string.settings_cameras_layer_on
        else R.string.settings_cameras_layer_off
    )
    tvCameraTotal.text = getString(
        R.string.settings_cameras_summary_total_fmt,
        nf.format(stats.totalActive)
    )
    tvCameraStatus.text = buildString {
        append(
            getString(
                R.string.settings_cameras_summary_breakdown_fmt,
                nf.format(stats.builtInCount),
                nf.format(importedTotal)
            )
        )
        append("\n")
        append(getString(R.string.settings_cameras_summary_meta_fmt, layerState, updatedLabel))
    }
}

internal fun SettingsActivity.showManageCamerasDialog(app: SahlMapsApp, pal: SahlUiPalette) {
    val list = app.cameraStore.getCustomCameras()
    if (list.isEmpty()) {
        Toast.makeText(this, R.string.settings_cameras_empty, Toast.LENGTH_SHORT).show()
        return
    }
    val labels = list.map { cam: CameraPin ->
        val typeName = when (cam.type) {
            CameraType.SPEED -> getString(R.string.camera_speed)
            CameraType.SEATBELT_PHONE -> getString(R.string.camera_seatbelt_phone)
            CameraType.RED_LIGHT -> getString(R.string.camera_red_light)
            CameraType.AVERAGE_SPEED -> getString(R.string.camera_average_speed)
            CameraType.SURVEILLANCE -> getString(R.string.camera_surveillance)
        }
        val coords = String.format(Locale.US, "%.4f, %.4f", cam.lat, cam.lon)
        if (cam.label.isNotBlank()) "$typeName · ${cam.label} ($coords)" else "$typeName ($coords)"
    }.toTypedArray()

    val dialog = ArabicDialogBuilder(this)
        .setTitle(R.string.settings_cameras_manage)
        .setItems(labels) { _, which ->
            val selected = list[which]
            val confirm = ArabicDialogBuilder(this)
                .setTitle(R.string.settings_cameras_delete_title)
                .setMessage(labels[which])
                .setPositiveButton(R.string.offline_delete) { _, _ ->
                    app.cameraStore.deleteCustomCamera(selected.id)
                    refreshCameraStatus(app)
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
            confirm.setOnShowListener {
                confirm.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
                val accent = if (pal.isDark) pal.gold else pal.emerald
                confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
                confirm.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            }
            confirm.show()
        }
        .setNegativeButton(R.string.cancel, null)
        .create()
    dialog.setOnShowListener {
        dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
        val accent = if (pal.isDark) pal.gold else pal.emerald
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
        dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
    }
    dialog.show()
}

internal fun SettingsActivity.promptOfflineName(
    defaultName: String,
    pal: SahlUiPalette,
    onConfirm: (String) -> Unit
) {
    val input = EditText(this).apply {
        setText(defaultName)
        setSelection(defaultName.length)
        hint = getString(R.string.offline_name_hint)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        background = roundedDrawable(pal.innerBg, 12f, this@promptOfflineName, pal.stroke, 1f)
        setPadding(dp(this@promptOfflineName, 14f), dp(this@promptOfflineName, 12f), dp(this@promptOfflineName, 14f), dp(this@promptOfflineName, 12f))
        setSingleLine()
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(this@promptOfflineName, 20f), dp(this@promptOfflineName, 12f), dp(this@promptOfflineName, 20f), dp(this@promptOfflineName, 4f))
        addView(input)
    }
    val dialog = ArabicDialogBuilder(this)
        .setTitle(R.string.offline_name_dialog_title)
        .setView(container)
        .setPositiveButton(R.string.offline_download_action) { _, _ ->
            onConfirm(input.text.toString().trim().ifBlank { defaultName })
        }
        .setNegativeButton(R.string.cancel, null)
        .create()
    dialog.setOnShowListener {
        dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
        val accent = if (pal.isDark) pal.gold else pal.emerald
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
        dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
    }
    dialog.show()
}

internal fun SettingsActivity.refreshOfflineList(textCol: Int, mutedCol: Int) {
    OfflineRegionManager.listRegions(this) { regions ->
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            offlineListContainer.removeAllViews()
            loadedOfflineRegionNames = regions.map { it.name }
            if (regions.isEmpty()) {
                offlineListContainer.addView(TextView(this).apply {
                    text = getString(R.string.offline_empty)
                    setTextColor(mutedCol)
                    textSize = 12f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                return@runOnUiThread
            }
            regions.forEachIndexed { idx, info ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(this@refreshOfflineList, 8f), 0, dp(this@refreshOfflineList, 8f))
                    setOnClickListener {
                        val b = info.bounds ?: return@setOnClickListener
                        startActivity(Intent(this@refreshOfflineList, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(
                                MainActivity.EXTRA_JUMP_BOUNDS,
                                doubleArrayOf(b.latitudeNorth, b.latitudeSouth, b.longitudeEast, b.longitudeWest)
                            )
                        })
                        finish()
                    }
                    addView(LinearLayout(this@refreshOfflineList).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@refreshOfflineList).apply {
                            text = info.name
                            setTextColor(textCol)
                            textSize = 13.5f
                            setTypeface(typeface, Typeface.BOLD)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        val mb = OfflineRegionManager.bytesToMb(info.sizeBytes)
                        val subText = if (!info.isComplete) {
                            "${getString(R.string.offline_size_mb_fmt, mb)} · ${getString(R.string.offline_region_incomplete)}"
                        } else {
                            getString(R.string.offline_size_mb_fmt, mb)
                        }
                        addView(TextView(this@refreshOfflineList).apply {
                            text = subText
                            setTextColor(
                                if (!info.isComplete) {
                                    ContextCompat.getColor(this@refreshOfflineList, R.color.sahl_traffic_amber)
                                } else {
                                    mutedCol
                                }
                            )
                            textSize = 11.5f
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(this@refreshOfflineList).apply {
                        text = getString(R.string.offline_delete)
                        setTextColor(ContextCompat.getColor(this@refreshOfflineList, R.color.sahl_traffic_red))
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(dp(this@refreshOfflineList, 10f), dp(this@refreshOfflineList, 4f), 0, dp(this@refreshOfflineList, 4f))
                        setOnClickListener {
                            val dialog = ArabicDialogBuilder(this@refreshOfflineList)
                                .setTitle(R.string.offline_delete_title)
                                .setMessage(getString(R.string.offline_delete_confirm_fmt, info.name))
                                .setPositiveButton(R.string.offline_delete) { _, _ ->
                                    OfflineRegionManager.deleteRegion(
                                        region = info.region,
                                        onError = { err ->
                                            runOnUiThread {
                                                if (!isFinishing && !isDestroyed) {
                                                    Toast.makeText(
                                                        this@refreshOfflineList,
                                                        getString(R.string.offline_delete_failed_fmt, err),
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            }
                                        }
                                    ) {
                                        refreshOfflineList(textCol, mutedCol)
                                    }
                                }
                                .setNegativeButton(R.string.cancel, null)
                                .create()
                            dialog.setOnShowListener {
                                dialog.window?.setBackgroundDrawable(
                                    roundedDrawable(uiPalette.cardSurface, 20f, this@refreshOfflineList, uiPalette.stroke, 1f)
                                )
                                val accent = if (uiPalette.isDark) uiPalette.gold else uiPalette.emerald
                                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                                    ?.setTextColor(ContextCompat.getColor(this@refreshOfflineList, R.color.sahl_traffic_red))
                                dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                                    ?.setTextColor(uiPalette.textSecondary)
                                dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
                                dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(uiPalette.textPrimary)
                            }
                            dialog.show()
                        }
                    })
                }
                offlineListContainer.addView(row)
                if (idx < regions.lastIndex) {
                    offlineListContainer.addView(buildHairlineDivider(this, uiPalette))
                }
            }
        }
    }
}
