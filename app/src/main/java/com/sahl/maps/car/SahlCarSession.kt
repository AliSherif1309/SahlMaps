package com.sahl.maps.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.SahlMapsApp

class SahlCarSession : Session() {

    private var mapRenderer: CarMapSurfaceRenderer? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as SahlMapsApp
        val renderer = CarMapSurfaceRenderer(carContext, app)
        mapRenderer = renderer

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                app.navEngine.saveParkedCarHere()
                renderer.release()
                mapRenderer = null
            }
        })

        return CarNavigationScreen(carContext, app, renderer)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        mapRenderer?.refreshStyle()
    }
}
