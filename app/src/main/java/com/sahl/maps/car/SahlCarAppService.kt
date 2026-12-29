package com.sahl.maps.car

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator

import com.sahl.maps.R

class SahlCarAppService : CarAppService() {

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
        return SahlCarSession(isCluster = false)
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session {
        val isCluster = sessionInfo.displayType == SessionInfo.DISPLAY_TYPE_CLUSTER
        return SahlCarSession(isCluster = isCluster)
    }
}
