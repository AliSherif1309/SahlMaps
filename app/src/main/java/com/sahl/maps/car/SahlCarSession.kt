package com.sahl.maps.car

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.nav.GpsFixDedupe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SahlCarSession(private val isCluster: Boolean = false) : Session() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mapRenderer: CarMapSurfaceRenderer? = null
    private var navManager: NavigationManager? = null
    private var isCarNavStarted = false
    private var observerRegistered = false
    private var lastTripKey: CarTemplateDeduplicator.Key? = null
    private var backupLocationManager: LocationManager? = null
    private var backupLocationListener: LocationListener? = null
    private var backupGpsTimeoutJob: Job? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as SahlMapsApp
        // Guard against Session.onCreateScreen re-entry leaking previous renderer/observers
        mapRenderer?.release()
        val renderer = CarMapSurfaceRenderer(carContext, app, isCluster = isCluster)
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
                        com.sahl.maps.nav.NavigationService.clearBackgroundLocationBlockedIfGranted(carContext)
                        runCatching {
                            com.sahl.maps.nav.NavigationService.onCarSessionConnected(carContext)
                        }
                        maybeRegisterBackupCarGps(app)
                        scope.launch {
                            app.navEngine.state.collectLatest { st ->
                                if (st.hasLocationFix && com.sahl.maps.nav.NavigationService.serviceRunning) {
                                    unregisterBackupCarGps()
                                }
                                syncNavigationManager(st)
                            }
                        }
                    }
                }

                override fun onStart(owner: LifecycleOwner) {
                    mapRenderer?.setHostVisible(true)
                    if (!isCluster) {
                        com.sahl.maps.nav.NavigationService.clearBackgroundLocationBlockedIfGranted(carContext)
                        runCatching {
                            com.sahl.maps.nav.NavigationService.onCarSessionConnected(carContext)
                        }
                        maybeRegisterBackupCarGps(app)
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    mapRenderer?.setHostVisible(false)
                    if (!isCluster) {
                        unregisterBackupCarGps()
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    if (isCarNavStarted) {
                        runCatching { navManager?.navigationEnded() }
                        isCarNavStarted = false
                    }
                    if (!isCluster) {
                        unregisterBackupCarGps()
                        val st = app.navEngine.state.value
                        if (app.prefs.autoSaveParkingOnCarDisconnect && st.hasLocationFix && !st.isSimulating) {
                            app.navEngine.saveParkedCarHere()
                        }
                        runCatching {
                            com.sahl.maps.nav.NavigationService.onCarSessionDisconnected(
                                carContext,
                                st.mode
                            )
                        }
                    }
                    mapRenderer?.release()
                    mapRenderer = null
                    scope.cancel()
                }
            })
        }

        handleCarIntent(app, intent)
        return if (isCluster) {
            CarClusterScreen(carContext, app)
        } else {
            CarNavigationScreen(carContext, app, renderer)
        }
    }

    private fun maybeRegisterBackupCarGps(app: SahlMapsApp) {
        if (backupLocationListener != null) return
        if (!com.sahl.maps.nav.NavigationService.hasLocationPermission(carContext)) return
        val needBackup = shouldUseBackupCarGps(
            serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning,
            hasLocationFix = app.navEngine.state.value.hasLocationFix,
            msSinceLastFix = app.navEngine.msSinceLastFix()
        )
        if (needBackup) {
            registerBackupCarGps(app)
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerBackupCarGps(app: SahlMapsApp) {
        if (backupLocationListener != null) return
        val lm = carContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val hasBearing = location.hasBearing() && location.bearing.isFinite()
                val bearing = if (hasBearing) location.bearing else Float.NaN
                val speedMps = if (location.hasSpeed() && location.speed.isFinite()) location.speed else -1f
                val accuracy = if (location.hasAccuracy() && location.accuracy.isFinite()) location.accuracy else 60f
                app.navEngine.submitLocationUpdate(
                    point = GeoPoint(location.latitude, location.longitude),
                    bearingDeg = bearing,
                    speedMps = speedMps,
                    accuracyMeters = accuracy,
                    hasBearing = hasBearing,
                    fixElapsedNanos = location.elapsedRealtimeNanos
                )
                if (com.sahl.maps.nav.NavigationService.serviceRunning) {
                    unregisterBackupCarGps()
                }
            }
        }
        backupLocationManager = lm
        backupLocationListener = listener
        val fusedEnabled = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
        val primaryProvider = if (fusedEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            LocationManager.FUSED_PROVIDER
        } else {
            LocationManager.GPS_PROVIDER
        }
        runCatching {
            lm.requestLocationUpdates(
                primaryProvider,
                1000L,
                0f,
                listener,
                Looper.getMainLooper()
            )
        }
        backupGpsTimeoutJob?.cancel()
        backupGpsTimeoutJob = scope.launch {
            delay(BACKUP_GPS_MAX_DURATION_MS)
            if (com.sahl.maps.nav.NavigationService.serviceRunning) {
                unregisterBackupCarGps()
            }
        }
    }

    private fun unregisterBackupCarGps() {
        backupGpsTimeoutJob?.cancel()
        backupGpsTimeoutJob = null
        val lm = backupLocationManager
        val listener = backupLocationListener
        if (lm != null && listener != null) {
            runCatching { lm.removeUpdates(listener) }
        }
        backupLocationListener = null
        backupLocationManager = null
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

    private var lastTripUpdateElapsedMs: Long = 0L

    private fun syncNavigationManager(st: NavState) {
        if (isCluster) return
        val nm = navManager ?: return
        if (st.mode == NavMode.NAVIGATING) {
            if (!isCarNavStarted) {
                runCatching { nm.navigationStarted() }
                    .onFailure { android.util.Log.w("SahlCarSession", "navigationStarted failed", it) }
                isCarNavStarted = true
                lastTripKey = null
                lastTripUpdateElapsedMs = 0L
            }
            if (st.route != null) {
                val key = CarTemplateDeduplicator.keyFor(st)
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                val isStepOrRerouteChange = lastTripKey == null ||
                    key.stepIndex != lastTripKey?.stepIndex ||
                    key.isRerouting != lastTripKey?.isRerouting
                if (key != lastTripKey && (isStepOrRerouteChange || nowElapsed - lastTripUpdateElapsedMs >= 1_000L)) {
                    lastTripKey = key
                    lastTripUpdateElapsedMs = nowElapsed
                    runCatching { nm.updateTrip(buildCarTrip(st)) }
                        .onFailure { android.util.Log.w("SahlCarSession", "updateTrip failed", it) }
                }
            }
        } else if (isCarNavStarted) {
            runCatching { nm.navigationEnded() }
                .onFailure { android.util.Log.w("SahlCarSession", "navigationEnded failed", it) }
            isCarNavStarted = false
            lastTripKey = null
            lastTripUpdateElapsedMs = 0L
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

        val step = CarNavModelMapper.buildCarStep(
            fallbackInstruction = carContext.getString(com.sahl.maps.R.string.car_navigate_title),
            step = st.currentStep,
            context = carContext,
            distanceToStepMeters = st.distanceToNextStepMeters,
            speedKmh = st.speedKmh,
            nextStep = st.nextStep
        )
        val tripBuilder = Trip.Builder()
            .setLoading(st.isRerouting)
        val finalEstimate = CarNavModelMapper.buildDestinationEstimate(st)
        val finalRemDistM = st.remainingDistanceMeters.coerceAtLeast(0)
        val finalRemSec = st.remainingTimeSeconds.coerceAtLeast(0).toLong()
        val nowMs = System.currentTimeMillis()
        val tz = java.util.TimeZone.getDefault()

        val traversedM = (route.lengthMeters - finalRemDistM).coerceIn(0, route.lengthMeters.coerceAtLeast(0))
        val traversedS = (route.travelTimeSeconds - finalRemSec.toInt()).coerceIn(0, route.travelTimeSeconds.coerceAtLeast(0))
        var lastWpDistM = 0
        var lastWpEtaSec = 0L

        st.waypoints.forEachIndexed { i, wp ->
            val wpDest = Destination.Builder()
                .setName(wp.name.ifBlank { carContext.getString(com.sahl.maps.R.string.car_navigate_title) })
                .build()

            val (rawWpDistM, rawWpEtaSec) = if (route.legs.size > i) {
                var cumLegDist = 0
                var cumLegSec = 0L
                for (legIdx in 0..i) {
                    cumLegDist += route.legs[legIdx].distanceMeters.coerceAtLeast(0)
                    cumLegSec += route.legs[legIdx].durationSeconds.coerceAtLeast(0).toLong()
                }
                val remLegDist = (cumLegDist - traversedM).coerceAtLeast(0)
                val remLegSec = (cumLegSec - traversedS).coerceAtLeast(0L)
                remLegDist to remLegSec
            } else {
                // Fallback only when route.legs is empty (e.g. test mock without legs)
                val straightDistM = com.sahl.maps.nav.GeoMath.distanceMeters(st.displayLocation, wp.point)
                    .takeIf { it.isFinite() && it >= 0.0 }?.toInt() ?: 0
                val wpSpeedMps = (st.speedKmh / 3.6).coerceIn(8.0, 34.0)
                val straightEtaSec = (straightDistM / wpSpeedMps).toLong().coerceAtLeast(5L)
                straightDistM to straightEtaSec
            }

            // Guarantee monotonic non-decreasing order bounded by final destination
            val wpDistMeters = rawWpDistM.coerceIn(lastWpDistM, finalRemDistM)
            val wpEtaSec = rawWpEtaSec.coerceIn(lastWpEtaSec, finalRemSec)
            lastWpDistM = wpDistMeters
            lastWpEtaSec = wpEtaSec

            val wpEtaMs = nowMs + wpEtaSec * 1000L
            val wpArrival = androidx.car.app.model.DateTimeWithZone.create(
                wpEtaMs,
                tz.getOffset(wpEtaMs) / 1000,
                tz.getDisplayName(false, java.util.TimeZone.SHORT)
            )
            val wpEstimate = androidx.car.app.navigation.model.TravelEstimate.Builder(
                CarNavModelMapper.toCarDistance(wpDistMeters),
                wpArrival
            )
                .setRemainingTimeSeconds(wpEtaSec)
                .build()
            tripBuilder.addDestination(wpDest, wpEstimate)
        }
        tripBuilder.addDestination(dest, finalEstimate)

        if (!st.isRerouting) {
            tripBuilder.addStep(step, CarNavModelMapper.buildStepEstimate(st))
            st.currentStep?.street?.takeIf { it.isNotBlank() }?.let { road ->
                tripBuilder.setCurrentRoad(road)
            }
        }
        return tripBuilder.build()
    }

    companion object {
        internal const val BACKUP_GPS_STALE_FIX_MS = 8_000L
        internal const val BACKUP_GPS_MAX_DURATION_MS = 15_000L

        /**
         * Backup AA GPS listener is strictly a short bootstrap fallback when [NavigationService]
         * is not running yet or has not delivered a recent fix. Once [NavigationService] is running
         * with a fresh fix, avoid holding duplicate 1Hz GPS+FUSED listeners.
         */
        internal fun shouldUseBackupCarGps(
            serviceRunning: Boolean,
            hasLocationFix: Boolean,
            msSinceLastFix: Long
        ): Boolean {
            if (!serviceRunning) return true
            if (!hasLocationFix) return true
            return msSinceLastFix > BACKUP_GPS_STALE_FIX_MS
        }
    }
}
