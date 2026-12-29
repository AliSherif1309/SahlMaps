package com.sahl.maps.ui.sheets

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SahlDesignComponents
import com.sahl.maps.ui.SahlUiPalette
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.buildHairlineDivider
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable
import com.sahl.maps.ui.sahlOutlinedButton
import kotlinx.coroutines.launch
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun MainActivity.showOfflineMapsSheet() {
    val sheet = BottomSheetDialog(this)
    val pal = palette()
    val accent = if (pal.isDark) pal.gold else pal.emerald
    val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)

    val visibleBounds = map?.projection?.visibleRegion?.latLngBounds
    val fallbackCenter = app.navEngine.state.value.displayLocation
    val targetBounds = visibleBounds ?: LatLngBounds.Builder()
        .include(LatLng(fallbackCenter.lat + 0.12, fallbackCenter.lon + 0.12))
        .include(LatLng(fallbackCenter.lat - 0.12, fallbackCenter.lon - 0.12))
        .build()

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
            iconRes = R.drawable.ic_download,
            title = getString(R.string.offline_title)
        )
    )

    val storageSummaryView = TextView(this).apply {
        setTextColor(pal.textSecondary)
        textSize = 12.5f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        visibility = View.GONE
        setPadding(0, 0, 0, dp(this@showOfflineMapsSheet, 8f))
    }
    root.addView(storageSummaryView)

    val statusView = TextView(this).apply {
        setTextColor(pal.textSecondary)
        textSize = 12.5f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        visibility = View.GONE
        setPadding(0, 0, 0, dp(this@showOfflineMapsSheet, 6f))
    }
    val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progress = 0
        progressTintList = ColorStateList.valueOf(pal.gold)
        visibility = View.GONE
    }
    val cancelBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = getString(R.string.offline_cancel_download)
        setTextColor(ContextCompat.getColor(this@showOfflineMapsSheet, R.color.sahl_traffic_red))
        strokeColor = ColorStateList.valueOf(pal.stroke)
        cornerRadius = dp(this@showOfflineMapsSheet, 14f)
        visibility = View.GONE
        attachSahlPressSpring()
    }
    val downloadBtn = MaterialButton(this).apply {
        text = getString(R.string.offline_download_visible_btn)
        setIconResource(R.drawable.ic_download)
        iconTint = ColorStateList.valueOf(pal.gold)
        setBackgroundColor(pal.emerald)
        setTextColor(textDark)
        cornerRadius = dp(this@showOfflineMapsSheet, 14f)
        minHeight = dp(this@showOfflineMapsSheet, 48f)
        attachSahlPressSpring()
    }
    val homePlace = app.savedPlaces.home
    val downloadHomeBtn = if (homePlace != null) {
        sahlOutlinedButton(getString(R.string.offline_download_home_btn), pal) {}.apply {
            setIconResource(R.drawable.ic_home)
            iconTint = ColorStateList.valueOf(accent)
            setTextColor(accent)
            minHeight = dp(this@showOfflineMapsSheet, 46f)
        }
    } else null
    val downloadQatarBtn = sahlOutlinedButton(getString(R.string.offline_download_qatar_btn), pal) {}.apply {
        setIconResource(R.drawable.ic_download)
        iconTint = ColorStateList.valueOf(accent)
        setTextColor(accent)
        minHeight = dp(this@showOfflineMapsSheet, 46f)
    }
    val activeRoutePoints = app.navEngine.state.value.route?.points.orEmpty()
    val corridorBounds = OfflineRegionManager.buildRouteCorridorBounds(activeRoutePoints)
    val downloadCorridorBtn = if (corridorBounds != null) {
        sahlOutlinedButton(getString(R.string.offline_download_corridor_btn), pal) {}.apply {
            setIconResource(R.drawable.ic_download)
            iconTint = ColorStateList.valueOf(accent)
            setTextColor(accent)
            minHeight = dp(this@showOfflineMapsSheet, 46f)
        }
    } else null
    val listContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun setDownloadButtonsEnabled(enabled: Boolean) {
        downloadBtn.isEnabled = enabled
        downloadHomeBtn?.isEnabled = enabled
        downloadQatarBtn.isEnabled = enabled
        downloadCorridorBtn?.isEnabled = enabled
    }

    lateinit var refreshRegions: () -> Unit
    var loadedRegionNames: List<String> = emptyList()

    fun beginTrackedDownload(startHandle: (onProgress: (Int, Long) -> Unit, onComplete: (Boolean, String) -> Unit) -> OfflineRegionManager.DownloadHandle) {
        activeOfflineDownload?.cancel()
        setDownloadButtonsEnabled(false)
        statusView.visibility = View.VISIBLE
        statusView.text = getString(R.string.offline_downloading_mb_fmt, 0, 0.0)
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        cancelBtn.visibility = View.VISIBLE

        var trackedHandle: OfflineRegionManager.DownloadHandle? = null
        val handle = startHandle(
            { pct, bytes ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (trackedHandle != null && activeOfflineDownload !== trackedHandle) return@runOnUiThread
                    progressBar.progress = pct
                    statusView.text = getString(
                        R.string.offline_downloading_mb_fmt,
                        pct,
                        OfflineRegionManager.bytesToMb(bytes)
                    )
                }
            },
            { ok, msg ->
                runOnUiThread {
                    if (trackedHandle != null && activeOfflineDownload !== trackedHandle) return@runOnUiThread
                    activeOfflineDownload = null
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.visibility = View.GONE
                    cancelBtn.visibility = View.GONE
                    setDownloadButtonsEnabled(true)
                    if (ok) {
                        statusView.text = getString(R.string.offline_saved_fmt, msg)
                    } else if (msg.isNotBlank()) {
                        statusView.text = msg
                    }
                    refreshRegions()
                }
            }
        )
        trackedHandle = handle
        activeOfflineDownload = handle
    }

    refreshRegions = {
        OfflineRegionManager.listRegions(this) { regions ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                listContainer.removeAllViews()
                loadedRegionNames = regions.map { it.name }
                if (regions.isEmpty()) {
                    storageSummaryView.visibility = View.GONE
                    listContainer.addView(TextView(this).apply {
                        text = getString(R.string.offline_empty)
                        setTextColor(pal.textSecondary)
                        textSize = 13f
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPadding(0, dp(this@showOfflineMapsSheet, 8f), 0, dp(this@showOfflineMapsSheet, 4f))
                    })
                    return@runOnUiThread
                }
                val totalMb = OfflineRegionManager.bytesToMb(
                    OfflineRegionManager.totalSizeBytes(regions.map { it.sizeBytes })
                )
                storageSummaryView.text = resources.getQuantityString(
                    R.plurals.offline_total_storage_fmt,
                    regions.size,
                    totalMb,
                    regions.size
                )
                storageSummaryView.visibility = View.VISIBLE
                regions.forEachIndexed { idx, info ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(this@showOfflineMapsSheet, 10f), 0, dp(this@showOfflineMapsSheet, 10f))
                        setOnClickListener {
                            val b = info.bounds ?: return@setOnClickListener
                            sheet.dismiss()
                            jumpToBounds(b)
                        }
                    }
                    val metaCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@showOfflineMapsSheet).apply {
                            text = info.name
                            setTextColor(pal.textPrimary)
                            textSize = 14.5f
                            setTypeface(typeface, Typeface.BOLD)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        val mb = OfflineRegionManager.bytesToMb(info.sizeBytes)
                        val incompleteSuffix = if (!info.isComplete) {
                            " · ${getString(R.string.offline_region_incomplete)}"
                        } else {
                            ""
                        }
                        val sub = "${getString(R.string.offline_size_mb_fmt, mb)}$incompleteSuffix · ${getString(R.string.offline_jump_hint)}"
                        addView(TextView(this@showOfflineMapsSheet).apply {
                            text = sub
                            setTextColor(if (!info.isComplete) ContextCompat.getColor(this@showOfflineMapsSheet, R.color.sahl_traffic_amber) else pal.textSecondary)
                            textSize = 12f
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                    }
                    row.addView(metaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(this).apply {
                        text = getString(R.string.offline_update)
                        setTextColor(accent)
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(dp(this@showOfflineMapsSheet, 10f), dp(this@showOfflineMapsSheet, 6f), dp(this@showOfflineMapsSheet, 10f), dp(this@showOfflineMapsSheet, 6f))
                        setOnClickListener {
                            beginTrackedDownload { onProgress, onComplete ->
                                OfflineRegionManager.updateRegion(
                                    region = info.region,
                                    name = info.name,
                                    onProgress = onProgress,
                                    onComplete = onComplete
                                )
                            }
                        }
                    })
                    row.addView(TextView(this).apply {
                        text = getString(R.string.offline_delete)
                        setTextColor(ContextCompat.getColor(this@showOfflineMapsSheet, R.color.sahl_traffic_red))
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(dp(this@showOfflineMapsSheet, 10f), dp(this@showOfflineMapsSheet, 6f), dp(this@showOfflineMapsSheet, 4f), dp(this@showOfflineMapsSheet, 6f))
                        setOnClickListener {
                            showDeleteOfflineConfirm(info, pal) {
                                refreshRegions()
                            }
                        }
                    })
                    listContainer.addView(row)
                    if (idx < regions.lastIndex) {
                        listContainer.addView(buildHairlineDivider(this, pal))
                    }
                }
            }
        }
    }

    cancelBtn.setOnClickListener {
        val handle = activeOfflineDownload
        activeOfflineDownload = null
        cancelBtn.isEnabled = false
        val onDone = {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progressBar.visibility = View.GONE
                cancelBtn.visibility = View.GONE
                cancelBtn.isEnabled = true
                setDownloadButtonsEnabled(true)
                statusView.visibility = View.VISIBLE
                statusView.text = getString(R.string.offline_cancelled)
                refreshRegions()
            }
        }
        if (handle != null) {
            handle.cancel(onDone)
        } else {
            OfflineRegionManager.cancelActiveDownload(onDone)
        }
    }

    downloadBtn.setOnClickListener {
        val tileCount = OfflineRegionManager.estimateTileCount(targetBounds)
        if (tileCount > OfflineRegionManager.MAX_TILES_PER_REGION) {
            statusView.visibility = View.VISIBLE
            val qty = tileCount.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val msg = resources.getQuantityString(R.plurals.offline_area_too_large_fmt, qty, tileCount)
            statusView.text = msg
            Toast.makeText(
                this,
                msg,
                Toast.LENGTH_LONG
            ).show()
            return@setOnClickListener
        }

        val stamp = SimpleDateFormat("dd MMM HH:mm", Formatters.appLocale(this)).format(Date())
        val defaultName = getString(R.string.offline_default_area_fmt, stamp)
        val centerPt = GeoPoint(targetBounds.center.latitude, targetBounds.center.longitude)

        promptOfflineRegionName(defaultName, centerPt, pal) { regionName ->
            val uniqueName = OfflineRegionManager.resolveUniqueRegionName(regionName, loadedRegionNames)
            beginTrackedDownload { onProgress, onComplete ->
                OfflineRegionManager.downloadBounds(
                    context = this,
                    name = uniqueName,
                    bounds = targetBounds,
                    onProgress = onProgress,
                    onComplete = onComplete
                )
            }
        }
    }

    downloadHomeBtn?.setOnClickListener {
        val home = homePlace ?: return@setOnClickListener
        val homeBounds = OfflineRegionManager.boundsAround(home.point, 15.0)
        val tileCount = OfflineRegionManager.estimateTileCount(homeBounds)
        if (tileCount > OfflineRegionManager.MAX_TILES_PER_REGION) {
            statusView.visibility = View.VISIBLE
            val qty = tileCount.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val msg = resources.getQuantityString(R.plurals.offline_area_too_large_fmt, qty, tileCount)
            statusView.text = msg
            Toast.makeText(
                this,
                msg,
                Toast.LENGTH_LONG
            ).show()
            return@setOnClickListener
        }
        val homeName = OfflineRegionManager.resolveUniqueRegionName(
            home.name.ifBlank { getString(R.string.chip_home) },
            loadedRegionNames
        )
        beginTrackedDownload { onProgress, onComplete ->
            OfflineRegionManager.downloadBounds(
                context = this,
                name = homeName,
                bounds = homeBounds,
                onProgress = onProgress,
                onComplete = onComplete
            )
        }
    }

    downloadQatarBtn.setOnClickListener {
        val qatarBounds = OfflineRegionManager.FULL_QATAR_BOUNDS
        val qatarName = OfflineRegionManager.resolveUniqueRegionName(
            getString(R.string.offline_region_qatar),
            loadedRegionNames
        )
        beginTrackedDownload { onProgress, onComplete ->
            OfflineRegionManager.downloadBounds(
                context = this,
                name = qatarName,
                bounds = qatarBounds,
                minZoom = 8.0,
                maxZoom = 14.0,
                onProgress = onProgress,
                onComplete = onComplete
            )
        }
    }

    downloadCorridorBtn?.setOnClickListener {
        val bounds = corridorBounds ?: return@setOnClickListener
        val tileCount = OfflineRegionManager.estimateTileCount(bounds)
        if (tileCount > OfflineRegionManager.MAX_TILES_PER_REGION) {
            statusView.visibility = View.VISIBLE
            val qty = tileCount.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val msg = resources.getQuantityString(R.plurals.offline_area_too_large_fmt, qty, tileCount)
            statusView.text = msg
            Toast.makeText(
                this,
                msg,
                Toast.LENGTH_LONG
            ).show()
            return@setOnClickListener
        }
        val corridorName = OfflineRegionManager.resolveUniqueRegionName(
            getString(R.string.offline_region_corridor),
            loadedRegionNames
        )
        beginTrackedDownload { onProgress, onComplete ->
            OfflineRegionManager.downloadBounds(
                context = this,
                name = corridorName,
                bounds = bounds,
                onProgress = onProgress,
                onComplete = onComplete
            )
        }
    }

    root.addView(statusView)
    root.addView(progressBar, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(this@showOfflineMapsSheet, 8f) })
    root.addView(downloadBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    if (downloadCorridorBtn != null) {
        root.addView(downloadCorridorBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(this@showOfflineMapsSheet, 8f) })
    }
    root.addView(downloadQatarBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(this@showOfflineMapsSheet, 8f) })
    if (downloadHomeBtn != null) {
        root.addView(downloadHomeBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(this@showOfflineMapsSheet, 8f) })
    }
    root.addView(cancelBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(this@showOfflineMapsSheet, 8f) })
    root.addView(buildHairlineDivider(this, pal).apply {
        (layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
            topMargin = dp(this@showOfflineMapsSheet, 14f)
            bottomMargin = dp(this@showOfflineMapsSheet, 4f)
        }
    })
    root.addView(ScrollView(this).apply {
        addView(listContainer)
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this, 240f)))

    val downloadJob = lifecycleScope.launch {
        OfflineRegionManager.activeDownload.collect { progress ->
            if (isFinishing || isDestroyed) return@collect
            if (progress == null) return@collect
            if (!progress.isComplete && progress.errorMessage == null) {
                setDownloadButtonsEnabled(false)
                val pct = if (progress.requiredTiles > 0) {
                    ((progress.completedTiles * 100L) / progress.requiredTiles).toInt().coerceIn(0, 100)
                } else 0
                progressBar.visibility = View.VISIBLE
                progressBar.progress = pct
                cancelBtn.visibility = View.VISIBLE
                statusView.visibility = View.VISIBLE
                statusView.text = if (progress.regionName.isNotBlank()) {
                    "${progress.regionName} · $pct%"
                } else {
                    getString(R.string.offline_downloading_mb_fmt, pct, 0.0)
                }
            } else if (progress.isComplete) {
                progressBar.visibility = View.GONE
                cancelBtn.visibility = View.GONE
                setDownloadButtonsEnabled(true)
                statusView.visibility = View.VISIBLE
                statusView.text = getString(R.string.offline_saved_fmt, progress.regionName)
                refreshRegions()
            } else if (progress.errorMessage != null) {
                progressBar.visibility = View.GONE
                cancelBtn.visibility = View.GONE
                setDownloadButtonsEnabled(true)
                statusView.visibility = View.VISIBLE
                statusView.text = progress.errorMessage
            }
        }
    }
    sheet.setOnDismissListener {
        downloadJob.cancel()
    }

    ArabicFonts.watchRoot(root)
    sheet.setContentView(root)
    sheet.show()
    refreshRegions()
}

internal fun MainActivity.promptOfflineRegionName(
    defaultName: String,
    centerPoint: GeoPoint,
    pal: SahlUiPalette,
    onConfirm: (String) -> Unit
) {
    val input = EditText(this).apply {
        setText(defaultName)
        setSelection(defaultName.length)
        hint = getString(R.string.offline_name_hint)
        setTextColor(pal.textPrimary)
        setHintTextColor(pal.textSecondary)
        background = roundedDrawable(pal.innerBg, 12f, this@promptOfflineRegionName, pal.stroke, 1f)
        setPadding(dp(this@promptOfflineRegionName, 14f), dp(this@promptOfflineRegionName, 12f), dp(this@promptOfflineRegionName, 14f), dp(this@promptOfflineRegionName, 12f))
        setSingleLine()
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }
    var userEdited = false
    input.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (count > 0 || before > 0) userEdited = true
        }
        override fun afterTextChanged(s: Editable?) = Unit
    })

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(this@promptOfflineRegionName, 20f), dp(this@promptOfflineRegionName, 12f), dp(this@promptOfflineRegionName, 20f), dp(this@promptOfflineRegionName, 4f))
        addView(input)
    }

    val dialog = ArabicDialogBuilder(this)
        .setTitle(R.string.offline_name_dialog_title)
        .setView(container)
        .setPositiveButton(R.string.offline_download_action) { _, _ ->
            val chosen = input.text.toString().trim().ifBlank { defaultName }
            onConfirm(chosen)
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

    if (isNetworkOnline && app.prefs.tomtomApiKey.isNotBlank()) {
        lifecycleScope.launch {
            val place = app.navEngine.reverseGeocode(centerPoint.lat, centerPoint.lon).getOrNull()
            val city = place?.name?.trim().orEmpty()
            if (dialog.isShowing && !userEdited && city.isNotBlank()) {
                input.setText(city)
                input.setSelection(city.length)
                userEdited = false
            }
        }
    }
}

internal fun MainActivity.showDeleteOfflineConfirm(
    info: OfflineRegionManager.RegionInfo,
    pal: SahlUiPalette,
    onDeleted: () -> Unit
) {
    val dialog = ArabicDialogBuilder(this)
        .setTitle(R.string.offline_delete_title)
        .setMessage(getString(R.string.offline_delete_confirm_fmt, info.name))
        .setPositiveButton(R.string.offline_delete) { _, _ ->
            OfflineRegionManager.deleteRegion(
                region = info.region,
                onError = { err ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                getString(R.string.offline_delete_failed_fmt, err),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            ) {
                onDeleted()
            }
        }
        .setNegativeButton(R.string.cancel, null)
        .create()

    dialog.setOnShowListener {
        dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
        val accent = if (pal.isDark) pal.gold else pal.emerald
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(ContextCompat.getColor(this, R.color.sahl_traffic_red))
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
        dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(pal.textPrimary)
    }
    dialog.show()
}
