package com.sahl.maps.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SahlCarSession(private val isCluster: Boolean = false) : Session() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mapRenderer: CarMapSurfaceRenderer? = null
    private var navManager: NavigationManager? = null
    private var isCarNavStarted = false
    private var observerRegistered = false
    private var lastTripKey: CarTemplateDeduplicator.Key? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as SahlMapsApp
        // Guard against Session.onCreateScreen re-entry leaking previous renderer/observers
        mapRenderer?.release()
        val renderer = CarMapSurfaceRenderer(carContext, app)
        mapRenderer = renderer

        val nm = carContext.getCarService(NavigationManager::class.java)
        navManager = nm
        if (!isCluster) {
            nm.setNavigationManagerCallback(object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    app.navEngine.stopNavigation()
                }

                override fun onAutoDriveEnabled() {
                    app.navEngine.startSimulatedDrive()
                }
            })
        }

        if (!observerRegistered) {
            observerRegistered = true
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    if (!isCluster) {
                        com.sahl.maps.nav.NavigationService.onCarSessionConnected(carContext)
                    }
                    scope.launch {
                        app.navEngine.state.collectLatest { st ->
                            syncNavigationManager(st)
                        }
                    }
                }

                override fun onStart(owner: LifecycleOwner) {
                    mapRenderer?.setHostVisible(true)
                }

                override fun onStop(owner: LifecycleOwner) {
                    mapRenderer?.setHostVisible(false)
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    if (isCarNavStarted) {
                        runCatching { navManager?.navigationEnded() }
                        isCarNavStarted = false
                    }
                    if (!isCluster) {
                        val st = app.navEngine.state.value
                        if (app.prefs.autoSaveParkingOnCarDisconnect && st.hasLocationFix && !st.isSimulating) {
                            app.navEngine.saveParkedCarHere()
                        }
                        com.sahl.maps.nav.NavigationService.onCarSessionDisconnected(
                            carContext,
                            st.mode
                        )
                    }
                    mapRenderer?.release()
                    mapRenderer = null
                    scope.cancel()
                }
            })
        }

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
        if (st.mode == NavMode.NAVIGATING) {
            if (!isCarNavStarted) {
                runCatching { nm.navigationStarted() }
                    .onFailure { android.util.Log.w("SahlCarSession", "navigationStarted failed", it) }
                isCarNavStarted = true
                lastTripKey = null
            }
            if (st.route != null) {
                val key = CarTemplateDeduplicator.keyFor(st)
                if (key != lastTripKey) {
                    lastTripKey = key
                    runCatching { nm.updateTrip(buildCarTrip(st)) }
                        .onFailure { android.util.Log.w("SahlCarSession", "updateTrip failed", it) }
                }
            }
        } else if (isCarNavStarted) {
            runCatching { nm.navigationEnded() }
                .onFailure { android.util.Log.w("SahlCarSession", "navigationEnded failed", it) }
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
        st.waypoints.forEach { wp ->
            val wpDest = Destination.Builder()
                .setName(wp.name.ifBlank { carContext.getString(com.sahl.maps.R.string.car_navigate_title) })
                .build()
            tripBuilder.addDestination(wpDest, CarNavModelMapper.buildDestinationEstimate(st))
        }
        tripBuilder.addDestination(dest, CarNavModelMapper.buildDestinationEstimate(st))

        if (!st.isRerouting) {
            tripBuilder.addStep(step, CarNavModelMapper.buildStepEstimate(st))
            st.currentStep?.street?.takeIf { it.isNotBlank() }?.let { road ->
                tripBuilder.setCurrentRoad(road)
            }
        }
        return tripBuilder.build()
    }
}
