package com.sahl.maps.ui.settings

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CloudSyncManager
import com.sahl.maps.data.GoogleTakeoutImporter
import com.sahl.maps.ui.SettingsActivity
import com.sahl.maps.ui.attachSahlPressSpring
import com.sahl.maps.ui.createSheetRoot
import com.sahl.maps.ui.dp
import com.sahl.maps.ui.roundedDrawable
import com.sahl.maps.ui.sahlOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

internal fun SettingsActivity.renderAccountSyncCard() {
    if (!isAccountSyncCardInitialized()) return
    val pal = uiPalette
    val sahlBgDark = 0xFF091E18.toInt()
    val sahlSurfaceDark = 0xFF0E2A22.toInt()
    val sahlGold = 0xFFE5BC54.toInt()
    val cardBg = if (pal.isDark) sahlSurfaceDark else pal.cardSurface
    val cardBorder = if (pal.isDark) 0x66E5BC54 else pal.hairline
    val panelBg = if (pal.isDark) sahlBgDark else pal.innerBg
    val panelBorder = if (pal.isDark) 0xFF1F3F36.toInt() else pal.hairline
    val accent = if (pal.isDark) sahlGold else pal.emerald
    val primaryBtnText = if (pal.isDark) sahlBgDark else 0xFFF4F7F5.toInt()
    val dangerColor = ContextCompat.getColor(this, R.color.sahl_traffic_red)

    accountSyncCardContainer.removeAllViews()

    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(this@renderAccountSyncCard, 16f), dp(this@renderAccountSyncCard, 14f), dp(this@renderAccountSyncCard, 16f), dp(this@renderAccountSyncCard, 14f))
    }

    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, dp(this@renderAccountSyncCard, 10f))
    }
    val iconBadge = ImageView(this).apply {
        setImageResource(R.drawable.ic_cloud)
        imageTintList = ColorStateList.valueOf(accent)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = roundedDrawable(
            fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E2A22,
            radiusDp = 16f,
            context = this@renderAccountSyncCard,
            strokeColor = panelBorder,
            strokeDp = 0.8f
        )
        val p = dp(this@renderAccountSyncCard, 7f)
        setPadding(p, p, p, p)
    }
    headerRow.addView(iconBadge, LinearLayout.LayoutParams(dp(this, 34f), dp(this, 34f)).apply {
        marginEnd = dp(this@renderAccountSyncCard, 10f)
    })
    headerRow.addView(TextView(this).apply {
        text = getString(R.string.cloud_sync_card_title)
        setTextColor(accent)
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    inner.addView(headerRow)

    val account = cloudSync.currentAccount
    tvHeroCloudPill?.let { pill ->
        if (account == null) {
            pill.text = getString(R.string.cloud_sync_card_title)
            pill.setTextColor(pal.textSecondary)
            pill.background = roundedDrawable(
                if (pal.isDark) 0x1EFFFFFF else 0x100B5D4B,
                999f,
                this,
                pal.hairline,
                0.9f
            )
        } else {
            val synced = cloudSync.isOnline() && cloudSync.syncState != CloudSyncManager.SyncState.ERROR
            val fg = if (synced) {
                if (pal.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
            } else pal.textSecondary
            val bg = if (synced) {
                if (pal.isDark) 0x241FD199 else 0x1F05664D
            } else {
                if (pal.isDark) 0x1EFFFFFF else 0x100B5D4B
            }
            pill.text = getString(
                if (synced) R.string.cloud_sync_status_synced else R.string.cloud_sync_status_offline
            )
            pill.setTextColor(fg)
            pill.background = roundedDrawable(bg, 999f, this, fg, 0.85f)
        }
    }
    if (account == null) {
        inner.addView(TextView(this).apply {
            text = getString(R.string.cloud_sync_desc)
            setTextColor(pal.textSecondary)
            textSize = 12.5f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@renderAccountSyncCard, 12f))
        })

        val signInBtn = MaterialButton(this).apply {
            text = getString(if (signingIn) R.string.cloud_sync_signing_in else R.string.cloud_sync_sign_in)
            setTextColor(primaryBtnText)
            backgroundTintList = ColorStateList.valueOf(accent)
            cornerRadius = dp(this@renderAccountSyncCard, 14f)
            isAllCaps = false
            isEnabled = !signingIn
            alpha = if (signingIn) 0.72f else 1f
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                startGoogleSignIn()
            }
        }
        inner.addView(signInBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    } else {
        val identityPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(panelBg, 14f, this@renderAccountSyncCard, panelBorder, 1f)
            setPadding(dp(this@renderAccountSyncCard, 12f), dp(this@renderAccountSyncCard, 10f), dp(this@renderAccountSyncCard, 12f), dp(this@renderAccountSyncCard, 10f))
        }

        val initial = (account.displayName.firstOrNull() ?: account.email.firstOrNull() ?: 'S')
            .uppercaseChar().toString()
        val avatarBadge = TextView(this).apply {
            text = initial
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(primaryBtnText)
            background = roundedDrawable(accent, 20f, this@renderAccountSyncCard)
        }
        identityPanel.addView(avatarBadge, LinearLayout.LayoutParams(dp(this, 38f), dp(this, 38f)).apply {
            marginEnd = dp(this@renderAccountSyncCard, 10f)
        })

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@renderAccountSyncCard).apply {
                text = account.displayName.ifBlank { account.email }
                setTextColor(pal.textPrimary)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (account.email.isNotBlank() && account.email != account.displayName) {
                addView(TextView(this@renderAccountSyncCard).apply {
                    text = account.email
                    setTextColor(pal.textSecondary)
                    textSize = 12f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@renderAccountSyncCard, 2f), 0, 0)
                })
            }
        }
        identityPanel.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@renderAccountSyncCard, 8f)
        })

        val effectiveState = if (!cloudSync.isOnline()) CloudSyncManager.SyncState.OFFLINE else cloudSync.syncState
        val (statusLabel, statusFg, statusBg, statusStroke) = when (effectiveState) {
            CloudSyncManager.SyncState.SYNCING -> listOf(
                getString(R.string.cloud_sync_status_syncing),
                accent,
                if (pal.isDark) 0x24E5BC54 else 0x1F0E2A22,
                if (pal.isDark) 0x80E5BC54.toInt() else 0x550E2A22
            )
            CloudSyncManager.SyncState.OFFLINE -> listOf(
                getString(R.string.cloud_sync_status_offline),
                pal.textSecondary,
                if (pal.isDark) 0xFF162C25.toInt() else 0x18586E66,
                panelBorder
            )
            CloudSyncManager.SyncState.ERROR -> listOf(
                getString(R.string.cloud_sync_status_error),
                dangerColor,
                if (pal.isDark) 0x28EF4444 else 0x1AEF4444,
                0x66EF4444
            )
            else -> listOf(
                getString(R.string.cloud_sync_status_synced),
                if (pal.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt(),
                if (pal.isDark) 0x241FD199 else 0x1F05664D,
                if (pal.isDark) 0x801FD199.toInt() else 0x6605664D
            )
        }
        val statusPill = TextView(this).apply {
            text = statusLabel as String
            setTextColor(statusFg as Int)
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            background = roundedDrawable(
                fillColor = statusBg as Int,
                radiusDp = 999f,
                context = this@renderAccountSyncCard,
                strokeColor = statusStroke as Int,
                strokeDp = 0.9f
            )
            setPadding(dp(this@renderAccountSyncCard, 10f), dp(this@renderAccountSyncCard, 4f), dp(this@renderAccountSyncCard, 10f), dp(this@renderAccountSyncCard, 4f))
        }
        identityPanel.addView(statusPill)
        inner.addView(identityPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@renderAccountSyncCard, 8f) })

        if (cloudSync.lastSyncAt > 0L) {
            val formatted = DateFormat.getMediumDateFormat(this).format(Date(cloudSync.lastSyncAt)) +
                " " + DateFormat.getTimeFormat(this).format(Date(cloudSync.lastSyncAt))
            inner.addView(TextView(this).apply {
                text = getString(R.string.cloud_sync_last_fmt, formatted)
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(dp(this@renderAccountSyncCard, 2f), 0, dp(this@renderAccountSyncCard, 2f), dp(this@renderAccountSyncCard, 10f))
            })
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val syncNowBtn = MaterialButton(this).apply {
            text = getString(R.string.cloud_sync_sync_now)
            setIconResource(R.drawable.ic_sync)
            iconTint = ColorStateList.valueOf(primaryBtnText)
            iconSize = dp(this@renderAccountSyncCard, 18f)
            setTextColor(primaryBtnText)
            backgroundTintList = ColorStateList.valueOf(accent)
            cornerRadius = dp(this@renderAccountSyncCard, 14f)
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                cloudSync.syncNow { changed, ok ->
                    if (isFinishing || isDestroyed) return@syncNow
                    renderAccountSyncCard()
                    (application as? SahlMapsApp)?.let { appRef -> refreshCameraStatus(appRef) }
                    val msg = when {
                        !ok && !cloudSync.isOnline() -> getString(R.string.cloud_sync_status_offline)
                        !ok -> getString(R.string.cloud_sync_failed)
                        changed -> getString(R.string.cloud_sync_done_updated)
                        else -> getString(R.string.cloud_sync_done_ok)
                    }
                    Toast.makeText(this@renderAccountSyncCard, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
        val signOutBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.cloud_sync_sign_out)
            setTextColor(dangerColor)
            strokeColor = ColorStateList.valueOf(dangerColor)
            strokeWidth = dp(this@renderAccountSyncCard, 1f)
            cornerRadius = dp(this@renderAccountSyncCard, 14f)
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                showSignOutConfirmSheet()
            }
        }
        btnRow.addView(syncNowBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@renderAccountSyncCard, 8f)
        })
        btnRow.addView(signOutBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inner.addView(btnRow)
    }

    // Hairline divider + Saved Places Google Maps Takeout Import row
    inner.addView(View(this).apply {
        setBackgroundColor(panelBorder)
    }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(this, 1f).coerceAtLeast(1)
    ).apply {
        topMargin = dp(this@renderAccountSyncCard, 14f)
        bottomMargin = dp(this@renderAccountSyncCard, 12f)
    })

    val importRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedDrawable(panelBg, 14f, this@renderAccountSyncCard, panelBorder, 1f)
        setPadding(
            dp(this@renderAccountSyncCard, 12f),
            dp(this@renderAccountSyncCard, 11f),
            dp(this@renderAccountSyncCard, 12f),
            dp(this@renderAccountSyncCard, 11f)
        )
        attachSahlPressSpring()
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            importTakeoutLauncher.launch(
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/json",
                    "text/csv",
                    "text/comma-separated-values",
                    "text/plain",
                    "application/octet-stream",
                    "*/*"
                )
            )
        }
    }
    val importIcon = ImageView(this).apply {
        setImageResource(R.drawable.ic_download)
        imageTintList = ColorStateList.valueOf(accent)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = roundedDrawable(
            fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E2A22,
            radiusDp = 16f,
            context = this@renderAccountSyncCard,
            strokeColor = panelBorder,
            strokeDp = 0.8f
        )
        val p = dp(this@renderAccountSyncCard, 7f)
        setPadding(p, p, p, p)
    }
    importRow.addView(importIcon, LinearLayout.LayoutParams(dp(this, 34f), dp(this, 34f)).apply {
        marginEnd = dp(this@renderAccountSyncCard, 10f)
    })
    val importTextCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@renderAccountSyncCard).apply {
            text = getString(R.string.takeout_import_title)
            setTextColor(pal.textPrimary)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })
        addView(TextView(this@renderAccountSyncCard).apply {
            text = getString(R.string.takeout_import_sub)
            setTextColor(pal.textSecondary)
            textSize = 11.5f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(this@renderAccountSyncCard, 2f), 0, 0)
        })
    }
    importRow.addView(importTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    inner.addView(importRow, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))

    val syncCard = MaterialCardView(this).apply {
        setCardBackgroundColor(cardBg)
        radius = dp(this@renderAccountSyncCard, 16f).toFloat()
        strokeColor = cardBorder
        strokeWidth = dp(this@renderAccountSyncCard, 1f)
        cardElevation = dp(this@renderAccountSyncCard, 2f).toFloat()
        addView(inner)
    }
    accountSyncCardContainer.addView(syncCard, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    ArabicFonts.watchRoot(accountSyncCardContainer)
}

internal fun SettingsActivity.startGoogleSignIn() {
    if (signingIn) return
    signingIn = true
    renderAccountSyncCard()
    cloudSync.signInWithGoogle(this) { ok, errorMessage ->
        signingIn = false
        if (isFinishing || isDestroyed) return@signInWithGoogle
        renderAccountSyncCard()
        if (ok) {
            Toast.makeText(this, R.string.cloud_sync_signed_in_msg, Toast.LENGTH_SHORT).show()
        } else if (!errorMessage.isNullOrBlank()) {
            showCloudSyncMessageSheet(getString(R.string.cloud_sync_card_title), errorMessage)
        }
    }
}

internal fun SettingsActivity.showSignOutConfirmSheet() {
    val pal = uiPalette
    val dangerColor = ContextCompat.getColor(this, R.color.sahl_traffic_red)
    val sheet = BottomSheetDialog(this)
    val root = createSheetRoot(this, pal)
    root.addView(TextView(this).apply {
        text = getString(R.string.cloud_sync_sign_out_title)
        setTextColor(if (pal.isDark) pal.gold else pal.emerald)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showSignOutConfirmSheet, 8f))
    })
    root.addView(TextView(this).apply {
        text = getString(R.string.cloud_sync_sign_out_msg)
        setTextColor(pal.textPrimary)
        textSize = 14f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showSignOutConfirmSheet, 18f))
    })
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val cancelBtn = sahlOutlinedButton(getString(R.string.cancel), pal) { sheet.dismiss() }
    val confirmBtn = MaterialButton(this).apply {
        text = getString(R.string.cloud_sync_sign_out)
        setTextColor(0xFFFFFFFF.toInt())
        backgroundTintList = ColorStateList.valueOf(dangerColor)
        cornerRadius = dp(this@showSignOutConfirmSheet, 14f)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        attachSahlPressSpring()
        setOnClickListener {
            sheet.dismiss()
            cloudSync.signOut { renderAccountSyncCard() }
        }
    }
    row.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(this@showSignOutConfirmSheet, 10f)
    })
    row.addView(confirmBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    root.addView(row)
    sheet.setContentView(root)
    sheet.window?.let { ArabicFonts.watch(it) }
    sheet.show()
}

internal fun SettingsActivity.showCloudSyncMessageSheet(title: String, message: String) {
    val pal = uiPalette
    val accent = if (pal.isDark) pal.gold else pal.emerald
    val btnText = if (pal.isDark) 0xFF091E18.toInt() else 0xFFF4F7F5.toInt()
    val sheet = BottomSheetDialog(this)
    val root = createSheetRoot(this, pal)
    root.addView(TextView(this).apply {
        text = title
        setTextColor(accent)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showCloudSyncMessageSheet, 8f))
    })
    root.addView(TextView(this).apply {
        text = message
        setTextColor(pal.textPrimary)
        textSize = 14f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@showCloudSyncMessageSheet, 18f))
    })
    val okBtn = MaterialButton(this).apply {
        text = getString(R.string.cloud_sync_ok)
        setTextColor(btnText)
        backgroundTintList = ColorStateList.valueOf(accent)
        cornerRadius = dp(this@showCloudSyncMessageSheet, 14f)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        attachSahlPressSpring()
        setOnClickListener { sheet.dismiss() }
    }
    root.addView(okBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    sheet.setContentView(root)
    sheet.window?.let { ArabicFonts.watch(it) }
    sheet.show()
}

internal fun SettingsActivity.startGoogleTakeoutImport(uri: android.net.Uri) {
    val app = application as SahlMapsApp
    val pal = uiPalette
    val accent = if (pal.isDark) 0xFFE5BC54.toInt() else pal.emerald
    val btnText = if (pal.isDark) 0xFF091E18.toInt() else 0xFFF4F7F5.toInt()
    val fileName = resolveDocumentDisplayName(uri)

    takeoutImportJob?.cancel()

    val sheet = BottomSheetDialog(this)
    sheet.setCancelable(false)
    val root = createSheetRoot(this, pal)

    val titleView = TextView(this).apply {
        text = getString(R.string.takeout_import_title)
        setTextColor(accent)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, 0, 0, dp(this@startGoogleTakeoutImport, 10f))
    }
    val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
        progressTintList = ColorStateList.valueOf(accent)
        indeterminateTintList = ColorStateList.valueOf(accent)
    }
    val statusText = TextView(this).apply {
        text = getString(R.string.takeout_import_reading)
        setTextColor(pal.textPrimary)
        textSize = 14f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding(0, dp(this@startGoogleTakeoutImport, 10f), 0, dp(this@startGoogleTakeoutImport, 6f))
    }
    val detailText = TextView(this).apply {
        setTextColor(pal.textSecondary)
        textSize = 12.5f
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        visibility = View.GONE
        setPadding(0, 0, 0, dp(this@startGoogleTakeoutImport, 14f))
    }
    val actionBtn = MaterialButton(this).apply {
        text = getString(R.string.cancel)
        setTextColor(pal.textPrimary)
        backgroundTintList = ColorStateList.valueOf(if (pal.isDark) 0xFF0E2A22.toInt() else pal.innerBg)
        strokeColor = ColorStateList.valueOf(pal.hairline)
        strokeWidth = dp(this@startGoogleTakeoutImport, 1f)
        cornerRadius = dp(this@startGoogleTakeoutImport, 14f)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        attachSahlPressSpring()
        setOnClickListener {
            takeoutImportJob?.cancel()
            sheet.dismiss()
        }
    }

    root.addView(titleView)
    root.addView(progressBar, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ))
    root.addView(statusText)
    root.addView(detailText)
    root.addView(actionBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = dp(this@startGoogleTakeoutImport, 10f)
    })

    sheet.setContentView(root)
    sheet.window?.let { ArabicFonts.watch(it) }
    sheet.show()

    fun showFinalSheetState(summary: String, detail: String? = null) {
        progressBar.visibility = View.GONE
        statusText.text = summary
        if (!detail.isNullOrBlank()) {
            detailText.text = detail
            detailText.visibility = View.VISIBLE
        }
        sheet.setCancelable(true)
        actionBtn.text = getString(R.string.cloud_sync_ok)
        actionBtn.setTextColor(btnText)
        actionBtn.backgroundTintList = ColorStateList.valueOf(accent)
        actionBtn.strokeWidth = 0
        actionBtn.setOnClickListener { sheet.dismiss() }
    }

    val biasPoint = app.navEngine.state.value.displayLocation
    takeoutImportJob = lifecycleScope.launch {
        val result = runCatching {
            val bytes = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Unable to read selected file.")
            }
            GoogleTakeoutImporter.importFromBytesWithAndroidResolvers(
                context = this@startGoogleTakeoutImport,
                bytes = bytes,
                fileName = fileName,
                savedPlacesStore = app.savedPlaces,
                prefs = app.prefs,
                biasPoint = biasPoint,
                onProgress = { current, total ->
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed && sheet.isShowing) {
                            progressBar.isIndeterminate = false
                            progressBar.max = total.coerceAtLeast(1)
                            progressBar.progress = current.coerceIn(0, total)
                            statusText.text = getString(R.string.takeout_import_resolving_fmt, current, total)
                        }
                    }
                }
            )
        }
        if (isFinishing || isDestroyed) return@launch
        result.onSuccess { report ->
            if (report.importedCount > 0) {
                cloudSync.onLocalWrite()
                if (cloudSync.isSignedIn && cloudSync.isOnline()) {
                    cloudSync.syncNow()
                }
            }
            val summary = when {
                report.importedCount == 0 && report.skippedDuplicates == 0 && report.unresolvedCount == 0 ->
                    getString(R.string.takeout_import_nothing_found)
                report.unresolvedCount > 0 ->
                    resources.getQuantityString(
                        R.plurals.takeout_import_summary_unresolved_fmt,
                        report.skippedDuplicates,
                        report.importedCount,
                        report.skippedDuplicates,
                        report.unresolvedCount
                    )
                else ->
                    resources.getQuantityString(
                        R.plurals.takeout_import_summary_fmt,
                        report.skippedDuplicates,
                        report.importedCount,
                        report.skippedDuplicates
                    )
            }
            val detail = report.categoriesImported
                .takeIf { it.isNotEmpty() }
                ?.sortedWith(String.CASE_INSENSITIVE_ORDER)
                ?.joinToString(" · ")
                ?.let { getString(R.string.takeout_import_categories_fmt, it) }
            showFinalSheetState(summary, detail)
            renderAccountSyncCard()
        }.onFailure { err ->
            if (err is CancellationException) {
                Toast.makeText(this@startGoogleTakeoutImport, R.string.takeout_import_cancelled, Toast.LENGTH_SHORT).show()
            } else {
                val reason = err.localizedMessage?.take(140).orEmpty().ifBlank { "Read error" }
                showFinalSheetState(getString(R.string.takeout_import_failed_fmt, reason))
            }
        }
    }
}
