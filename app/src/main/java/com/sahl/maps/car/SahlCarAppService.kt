package com.sahl.maps.car

import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.core.app.ServiceCompat

import com.sahl.maps.R
import com.sahl.maps.nav.NavigationService

class SahlCarAppService : CarAppService() {

    private var isOwnForeground: Boolean = false

    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.sahl_car_hosts_allowlist)
                .build()
        }
    }

    override fun onCreateSession(): Session {
        return SahlCarSession(
            isCluster = false,
            onRequestCarForegroundFallback = { promoteCarForegroundFallbackIfNeeded() },
            onReleaseCarForegroundFallback = { demoteCarForegroundFallback() }
        )
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session {
        val isCluster = sessionInfo.displayType == SessionInfo.DISPLAY_TYPE_CLUSTER
        return if (isCluster) {
            SahlCarSession(isCluster = true)
        } else {
            SahlCarSession(
                isCluster = false,
                onRequestCarForegroundFallback = { promoteCarForegroundFallbackIfNeeded() },
                onReleaseCarForegroundFallback = { demoteCarForegroundFallback() }
            )
        }
    }

    internal fun promoteCarForegroundFallbackIfNeeded(): Boolean {
        if (NavigationService.serviceRunning) {
            demoteCarForegroundFallback()
            return false
        }
        if (isOwnForeground) return true
        val canStart = NavigationService.canStartForegroundLocation(this)
        if (!shouldPromoteCarForegroundFallback(
                navigationServiceRunning = NavigationService.serviceRunning,
                canStartLocation = canStart,
                isCluster = false
            )
        ) {
            return false
        }
        val notif = NavigationService.buildCarFallbackNotification(this)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, CAR_FALLBACK_NOTIF_ID, notif, fgType)
            isOwnForeground = true
            carForegroundActive = true
            NavigationService.onCarFallbackForegroundStarted()
            true
        } catch (e: SecurityException) {
            isOwnForeground = false
            carForegroundActive = false
            Log.w("SahlCarAppService", "Car fallback FGS SecurityException: ${e.message}")
            false
        } catch (e: IllegalStateException) {
            isOwnForeground = false
            carForegroundActive = false
            Log.w("SahlCarAppService", "Car fallback FGS IllegalStateException: ${e.message}")
            false
        } catch (e: RuntimeException) {
            isOwnForeground = false
            carForegroundActive = false
            Log.w("SahlCarAppService", "Car fallback FGS RuntimeException: ${e.message}")
            false
        }
    }

    internal fun demoteCarForegroundFallback() {
        if (!isOwnForeground) {
            carForegroundActive = false
            return
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        isOwnForeground = false
        carForegroundActive = false
    }

    override fun onDestroy() {
        demoteCarForegroundFallback()
        super.onDestroy()
    }

    companion object {
        internal const val CAR_FALLBACK_NOTIF_ID = 4202

        @Volatile
        var carForegroundActive: Boolean = false
            private set

        internal fun shouldPromoteCarForegroundFallback(
            navigationServiceRunning: Boolean,
            canStartLocation: Boolean,
            isCluster: Boolean
        ): Boolean = !isCluster && !navigationServiceRunning && canStartLocation
    }
}
