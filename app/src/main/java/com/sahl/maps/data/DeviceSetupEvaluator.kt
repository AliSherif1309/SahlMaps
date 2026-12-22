package com.sahl.maps.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.sahl.maps.nav.NavigationService

/**
 * Pure, testable status evaluation for the Settings "Device Setup & Permissions" card.
 */
object DeviceSetupEvaluator {

    enum class ItemState {
        READY,
        ACTION_NEEDED
    }

    data class Snapshot(
        val gpsServicesEnabled: Boolean,
        val fineLocationGranted: Boolean,
        val backgroundLocationGranted: Boolean,
        val backgroundLocationRequired: Boolean,
        val notificationsEnabled: Boolean,
        val postNotificationsGranted: Boolean,
        val batteryOptimizationIgnored: Boolean,
        val ttsReady: Boolean
    ) {
        val gpsState: ItemState
            get() = if (gpsServicesEnabled) ItemState.READY else ItemState.ACTION_NEEDED

        val locationPermissionState: ItemState
            get() = if (fineLocationGranted && (!backgroundLocationRequired || backgroundLocationGranted)) {
                ItemState.READY
            } else {
                ItemState.ACTION_NEEDED
            }

        val needsBackgroundLocationOnly: Boolean
            get() = fineLocationGranted && backgroundLocationRequired && !backgroundLocationGranted

        val notificationsState: ItemState
            get() = if (notificationsEnabled && postNotificationsGranted) {
                ItemState.READY
            } else {
                ItemState.ACTION_NEEDED
            }

        val batteryOptimizationState: ItemState
            get() = if (batteryOptimizationIgnored) ItemState.READY else ItemState.ACTION_NEEDED

        val ttsState: ItemState
            get() = if (ttsReady) ItemState.READY else ItemState.ACTION_NEEDED

        val readyCount: Int
            get() = listOf(
                gpsState,
                locationPermissionState,
                notificationsState,
                batteryOptimizationState,
                ttsState
            ).count { it == ItemState.READY }

        val totalCount: Int
            get() = TOTAL_ITEMS

        val allReady: Boolean
            get() = readyCount == totalCount
    }

    const val TOTAL_ITEMS = 5

    fun evaluate(
        gpsServicesEnabled: Boolean,
        fineLocationGranted: Boolean,
        backgroundLocationGranted: Boolean,
        sdkInt: Int,
        notificationsEnabled: Boolean,
        postNotificationsGranted: Boolean,
        batteryOptimizationIgnored: Boolean,
        ttsReady: Boolean
    ): Snapshot {
        val bgRequired = sdkInt >= Build.VERSION_CODES.Q
        val postNotifEffective = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            postNotificationsGranted
        } else {
            true
        }
        return Snapshot(
            gpsServicesEnabled = gpsServicesEnabled,
            fineLocationGranted = fineLocationGranted,
            backgroundLocationGranted = if (bgRequired) backgroundLocationGranted else true,
            backgroundLocationRequired = bgRequired,
            notificationsEnabled = notificationsEnabled,
            postNotificationsGranted = postNotifEffective,
            batteryOptimizationIgnored = batteryOptimizationIgnored,
            ttsReady = ttsReady
        )
    }

    fun isLocationServicesEnabled(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return runCatching {
            if (LocationManagerCompat.isLocationEnabled(lm)) {
                val gps = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
                val net = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
                gps || net || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun inspectSystem(context: Context, ttsReady: Boolean): Snapshot {
        val gpsOn = isLocationServicesEnabled(context)
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val bgGranted = NavigationService.hasBackgroundLocationPermission(context)
        val notifEnabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
        val postNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryIgnored = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        return evaluate(
            gpsServicesEnabled = gpsOn,
            fineLocationGranted = fineGranted,
            backgroundLocationGranted = bgGranted,
            sdkInt = Build.VERSION.SDK_INT,
            notificationsEnabled = notifEnabled,
            postNotificationsGranted = postNotifGranted,
            batteryOptimizationIgnored = batteryIgnored,
            ttsReady = ttsReady
        )
    }
}
