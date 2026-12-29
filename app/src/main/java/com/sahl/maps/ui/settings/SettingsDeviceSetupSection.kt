package com.sahl.maps.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.DeviceSetupEvaluator
import com.sahl.maps.nav.NavigationService
import com.sahl.maps.ui.SettingsAccordionPolicy
import com.sahl.maps.ui.SettingsActivity
import com.sahl.maps.ui.roundedDrawable

internal fun SettingsActivity.applySetupStatusPill(pill: TextView, state: DeviceSetupEvaluator.ItemState) {
    val isReady = state == DeviceSetupEvaluator.ItemState.READY
    val readyAccent = if (uiPalette.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
    val readyFill = if (uiPalette.isDark) 0x241FD199 else 0x1F05664D
    val readyStroke = if (uiPalette.isDark) 0x801FD199.toInt() else 0x6605664D
    val enableBg = 0xFFE5BC54.toInt()
    val enableText = 0xFF091E18.toInt()
    if (isReady) {
        pill.text = getString(R.string.settings_setup_status_ready)
        pill.setTextColor(readyAccent)
        pill.background = roundedDrawable(
            fillColor = readyFill,
            radiusDp = 999f,
            context = this,
            strokeColor = readyStroke,
            strokeDp = 1f
        )
    } else {
        pill.text = getString(R.string.settings_setup_status_enable)
        pill.setTextColor(enableText)
        pill.background = roundedDrawable(
            fillColor = enableBg,
            radiusDp = 999f,
            context = this,
            strokeColor = 0x40091E18,
            strokeDp = 0.8f
        )
    }
}

internal fun SettingsActivity.refreshDeviceSetupCard() {
    val app = application as? SahlMapsApp ?: return
    val snap = DeviceSetupEvaluator.inspectSystem(
        context = this,
        ttsReady = app.navEngine.isVoiceGuidanceReady()
    )
    lastSetupSnapshot = snap

    tvSetupSummary?.let { summary ->
        val summaryText = resources.getQuantityString(
            R.plurals.settings_setup_summary_ready_fmt,
            snap.readyCount,
            snap.readyCount,
            snap.totalCount
        )
        summary.text = summaryText
        val readyColor = if (uiPalette.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
        val warnColor = if (uiPalette.isDark) 0xFFE5BC54.toInt() else 0xFFB45309.toInt()
        val color = if (snap.allReady) readyColor else warnColor
        val bg = if (snap.allReady) {
            if (uiPalette.isDark) 0x241FD199 else 0x1F05664D
        } else {
            if (uiPalette.isDark) 0x24E5BC54 else 0x1FB45309
        }
        summary.setTextColor(color)
        summary.background = roundedDrawable(bg, 999f, this, color, 0.8f)

        tvHeroSetupPill?.let { pill ->
            pill.text = summaryText
            pill.setTextColor(color)
            pill.background = roundedDrawable(bg, 999f, this, color, 0.9f)
        }
        tvTopBarReadyBadge?.let { badge ->
            badge.text = summaryText
            badge.setTextColor(color)
            badge.background = roundedDrawable(bg, 999f, this, color, 0.9f)
            badge.visibility = View.VISIBLE
        }
        sectionEntries[SettingsAccordionPolicy.Section.SETUP]?.summaryView?.text = summaryText
    }

    setupGpsRow?.let { row ->
        row.subtitle.text = getString(
            if (snap.gpsServicesEnabled) R.string.setup_gps_sub_ready else R.string.setup_gps_sub_needed
        )
        applySetupStatusPill(row.statusPill, snap.gpsState)
    }

    setupLocPermRow?.let { row ->
        row.subtitle.text = getString(
            when {
                snap.locationPermissionState == DeviceSetupEvaluator.ItemState.READY -> R.string.setup_loc_perm_sub_ready
                snap.needsBackgroundLocationOnly -> R.string.setup_loc_perm_sub_bg_needed
                else -> R.string.setup_loc_perm_sub_needed
            }
        )
        applySetupStatusPill(row.statusPill, snap.locationPermissionState)
    }

    setupNotifRow?.let { row ->
        row.subtitle.text = getString(
            if (snap.notificationsState == DeviceSetupEvaluator.ItemState.READY) {
                R.string.setup_notif_sub_ready
            } else {
                R.string.setup_notif_sub_needed
            }
        )
        applySetupStatusPill(row.statusPill, snap.notificationsState)
    }

    setupBatteryRow?.let { row ->
        row.subtitle.text = getString(
            if (snap.batteryOptimizationIgnored) R.string.setup_battery_sub_ready else R.string.setup_battery_sub_needed
        )
        applySetupStatusPill(row.statusPill, snap.batteryOptimizationState)
    }

    setupTtsRow?.let { row ->
        row.subtitle.text = getString(
            if (snap.ttsReady) R.string.setup_tts_sub_ready else R.string.setup_tts_sub_needed
        )
        applySetupStatusPill(row.statusPill, snap.ttsState)
    }

    if (snap.locationPermissionState == DeviceSetupEvaluator.ItemState.READY) {
        NavigationService.clearBackgroundLocationBlockedIfGranted(this)
        NavigationService.resumeIfCarSessionPending(this)
    }
}

internal fun SettingsActivity.openAppDetailsSettings() {
    runCatching {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }
}

internal fun SettingsActivity.handleLocationPermissionTap() {
    val snap = lastSetupSnapshot ?: return
    if (!snap.fineLocationGranted) {
        val canRequest = !fineLocationRequestedOnce ||
            shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
        if (canRequest) {
            fineLocationRequestedOnce = true
            fineLocationPermLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } else {
            openAppDetailsSettings()
        }
    } else {
        openAppDetailsSettings()
    }
}

internal fun SettingsActivity.handleNotificationsTap() {
    val snap = lastSetupSnapshot ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !snap.postNotificationsGranted) {
        val canRequest = !notificationRequestedOnce ||
            shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        if (canRequest) {
            notificationRequestedOnce = true
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
    }
    val opened = runCatching {
        startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
        )
    }.isSuccess
    if (!opened) openAppDetailsSettings()
}

internal fun SettingsActivity.openBatteryOptimizationSettings() {
    val opened = runCatching {
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }.isSuccess
    if (!opened) openAppDetailsSettings()
}

internal fun SettingsActivity.openAndroidTtsSettings() {
    val openedTts = runCatching {
        startActivity(Intent("com.android.settings.TTS_SETTINGS"))
    }.isSuccess
    if (openedTts) return
    val openedInstall = runCatching {
        startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
    }.isSuccess
    if (openedInstall) return
    runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

internal fun SettingsActivity.handleVoiceTtsTap(app: SahlMapsApp) {
    if (app.navEngine.isVoiceGuidanceReady()) {
        app.navEngine.speakTestPrompt(getString(R.string.setup_tts_test_spoken))
        Toast.makeText(this, R.string.setup_tts_testing_toast, Toast.LENGTH_SHORT).show()
    } else {
        openAndroidTtsSettings()
    }
}
