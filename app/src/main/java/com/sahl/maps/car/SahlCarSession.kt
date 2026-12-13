package com.sahl.maps.car

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Trip
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SahlCarSession : Session() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mapRenderer: CarMapSurfaceRenderer? = null
    private var navManager: NavigationManager? = null
    private var isCarNavStarted = false
    private var lastTripKey: CarTemplateDeduplicator.Key? = null
    private var passiveListener: LocationListener? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as SahlMapsApp
        val renderer = CarMapSurfaceRenderer(carContext, app)
        mapRenderer = renderer

        val nm = carContext.getCarService(NavigationManager::class.java)
        navManager = nm
        nm.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                app.navEngine.stopNavigation()
            }

            override fun onAutoDriveEnabled() {
                // Allow car head-unit auto-drive / simulator testing cleanly
            }
        })

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                startPassiveCarLocation(app)
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        syncNavigationManager(st)
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                stopPassiveCarLocation(app)
                if (isCarNavStarted) {
                    runCatching { navManager?.navigationEnded() }
                    isCarNavStarted = false
                }
                app.navEngine.saveParkedCarHere()
                renderer.release()
                mapRenderer = null
                scope.cancel()
            }
        })

        handleCarIntent(app, intent)
        return CarNavigationScreen(carContext, app, renderer)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val app = carContext.applicationContext as SahlMapsApp
        handleCarIntent(app, intent)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        mapRenderer?.refreshStyle()
    }

    private fun handleCarIntent(app: SahlMapsApp, intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme.equals("geo", ignoreCase = true)) {
            app.navEngine.navigateToGeoUri(uri, autoStart = true)
        }
    }

    private fun syncNavigationManager(st: NavState) {
        val nm = navManager ?: return
        if (st.mode == NavMode.NAVIGATING && st.route != null) {
            if (!isCarNavStarted) {
                runCatching { nm.navigationStarted() }
                isCarNavStarted = true
                lastTripKey = null
            }
            val key = CarTemplateDeduplicator.keyFor(st)
            if (key != lastTripKey) {
                lastTripKey = key
                runCatching { nm.updateTrip(buildCarTrip(st)) }
            }
        } else if (isCarNavStarted) {
            runCatching { nm.navigationEnded() }
            isCarNavStarted = false
            lastTripKey = null
        }
    }

    private fun buildCarTrip(st: NavState): Trip {
        val route = st.route!!
        val dest = Destination.Builder()
            .setName(route.destination.name.ifBlank { carContext.getString(com.sahl.maps.R.string.car_navigate_title) })
            .apply {
                if (route.destination.address.isNotBlank()) setAddress(route.destination.address)
            }
            .build()

        val step = CarNavModelMapper.buildCarStep(carContext, st.currentStep)
        val tripBuilder = Trip.Builder()
            .setLoading(st.isRerouting)
            .addDestination(dest, CarNavModelMapper.buildDestinationEstimate(st))

        if (!st.isRerouting) {
            tripBuilder.addStep(step, CarNavModelMapper.buildStepEstimate(st))
            st.currentStep?.street?.takeIf { it.isNotBlank() }?.let { road ->
                tripBuilder.setCurrentRoad(road)
            }
        }
        return tripBuilder.build()
    }

    private fun startPassiveCarLocation(app: SahlMapsApp) {
        val granted = ContextCompat.checkSelfPermission(
            carContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return

        val lm = carContext.getSystemService(LocationManager::class.java) ?: return
        val listener = LocationListener { loc: Location ->
            if (app.navEngine.state.value.mode != NavMode.NAVIGATING) {
                app.navEngine.onLocationUpdate(
                    point = GeoPoint(loc.latitude, loc.longitude),
                    bearingDeg = if (loc.hasBearing()) loc.bearing else 0f,
                    speedMps = if (loc.hasSpeed()) loc.speed else 0f,
                    accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else 15f
                )
            }
        }
        passiveListener = listener
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2500L, 5f, listener)
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 10f, listener)
            }
        }
    }

    private fun stopPassiveCarLocation(app: SahlMapsApp) {
        val listener = passiveListener ?: return
        passiveListener = null
        val lm = carContext.getSystemService(LocationManager::class.java) ?: return
        runCatching { lm.removeUpdates(listener) }
    }
}
