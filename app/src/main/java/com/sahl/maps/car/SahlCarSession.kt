package com.sahl.maps.car

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.CarSensors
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
import com.sahl.maps.nav.GpsFixDedupe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

class SahlCarSession(
    private val isCluster: Boolean = false,
    private val onRequestCarForegroundFallback: (() -> Boolean)? = null,
    private val onReleaseCarForegroundFallback: (() -> Unit)? = null
) : Session() {

    private val sessionId: String = UUID.randomUUID().toString()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mapRenderer: CarMapSurfaceRenderer? = null
    private var navManager: NavigationManager? = null
    private var isCarNavStarted = false
    private var observerRegistered = false
    private var lastTripKey: CarTemplateDeduplicator.Key? = null
    private var lastTripUpdateElapsedMs: Long = 0L
    private var pendingTripState: NavState? = null
    private var pendingTripKey: CarTemplateDeduplicator.Key? = null
    private var deferredTripUpdateRunnable: Runnable? = null
    private var lastObservedNavMode: NavMode = NavMode.EXPLORE
    private var backupLocationManager: LocationManager? = null
    private var backupLocationListener: LocationListener? = null
    private var backupNetworkListener: LocationListener? = null
    private var backupCarSensors: CarSensors? = null
    private var backupCarLocationListener: OnCarDataAvailableListener<CarHardwareLocation>? = null
    private var backupGpsTimeoutJob: Job? = null
    private var backupPrimaryProvider: String? = null
    private var sessionLivenessJob: Job? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as SahlMapsApp
        // Guard against Session.onCreateScreen re-entry leaking previous renderer/observers
        mapRenderer?.release()
        resetSessionTrackingForReentry()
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
                        if (com.sahl.maps.nav.NavigationService.hasLocationPermission(carContext)) {
                            val lm = carContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                            if (lm != null && !app.navEngine.state.value.hasLocationFix) {
                                seedFreshestLastKnownLocation(lm, app)
                            }
                            registerCarHardwareLocationListener(app)
                        }
                        scope.launch {
                            app.navEngine.state.collectLatest { st ->
                                val enteredNavigating = st.mode == NavMode.NAVIGATING && lastObservedNavMode != NavMode.NAVIGATING
                                lastObservedNavMode = st.mode
                                if (enteredNavigating && !com.sahl.maps.nav.NavigationService.serviceRunning) {
                                    maybeRegisterBackupCarGps(app)
                                    runCatching {
                                        com.sahl.maps.nav.NavigationService.onCarSessionConnected(carContext, sessionId)
                                    }
                                }
                                if (com.sahl.maps.nav.NavigationService.serviceRunning) {
                                    onReleaseCarForegroundFallback?.invoke()
                                }
                                if (!shouldKeepBackupCarGpsActive(
                                        serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning,
                                        hasLocationFix = st.hasLocationFix,
                                        msSinceLastFix = app.navEngine.msSinceLastLiveFix()
                                    )
                                ) {
                                    unregisterBackupLocationManager()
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
                        val started = runCatching {
                            com.sahl.maps.nav.NavigationService.onCarSessionConnected(carContext, sessionId)
                        }.getOrDefault(false)
                        if (!started) {
                            onRequestCarForegroundFallback?.invoke()
                        } else if (com.sahl.maps.nav.NavigationService.serviceRunning) {
                            onReleaseCarForegroundFallback?.invoke()
                        }
                        scope.launch {
                            delay(700L)
                            if (com.sahl.maps.nav.NavigationService.serviceRunning) {
                                onReleaseCarForegroundFallback?.invoke()
                            } else {
                                onRequestCarForegroundFallback?.invoke()
                            }
                        }
                        maybeRegisterBackupCarGps(app)
                        startSessionLivenessWatchdog(app)
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    mapRenderer?.setHostVisible(false)
                    if (!isCluster) {
                        sessionLivenessJob?.cancel()
                        sessionLivenessJob = null
                        unregisterBackupLocationManager()
                        unregisterCarHardwareLocationListener()
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    cancelDeferredTripUpdate()
                    sessionLivenessJob?.cancel()
                    sessionLivenessJob = null
                    if (isCarNavStarted) {
                        runCatching { navManager?.navigationEnded() }
                        isCarNavStarted = false
                    }
                    if (!isCluster) {
                        unregisterBackupLocationManager()
                        unregisterCarHardwareLocationListener()
                        onReleaseCarForegroundFallback?.invoke()
                        val st = app.navEngine.state.value
                        if (app.prefs.autoSaveParkingOnCarDisconnect && st.hasLocationFix && !st.isSimulating) {
                            app.navEngine.saveParkedCarHere()
                        }
                        runCatching {
                            com.sahl.maps.nav.NavigationService.onCarSessionDisconnected(
                                carContext,
                                sessionId,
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

    internal fun resetSessionTrackingForReentry() {
        cancelDeferredTripUpdate()
        isCarNavStarted = false
        lastTripKey = null
        lastTripUpdateElapsedMs = 0L
        lastObservedNavMode = NavMode.EXPLORE
    }

    private fun startSessionLivenessWatchdog(app: SahlMapsApp) {
        sessionLivenessJob?.cancel()
        sessionLivenessJob = scope.launch {
            while (isActive) {
                delay(SESSION_LIVENESS_INTERVAL_MS)
                val st = app.navEngine.state.value
                if (shouldTriggerMidDriveRecovery(
                        serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning,
                        isNavigating = st.mode == NavMode.NAVIGATING,
                        hasLocationFix = st.hasLocationFix,
                        msSinceLastLiveFix = app.navEngine.msSinceLastLiveFix(),
                        backupGpsActive = backupLocationListener != null
                    )
                ) {
                    val started = runCatching {
                        com.sahl.maps.nav.NavigationService.onCarSessionConnected(
                            carContext,
                            sessionId,
                            forceProviderSwitch = true,
                            notifyOnFailure = false
                        )
                    }.getOrDefault(false)
                    if (!started && !com.sahl.maps.nav.NavigationService.serviceRunning) {
                        onRequestCarForegroundFallback?.invoke()
                    }
                    maybeRegisterBackupCarGps(app)
                }
            }
        }
    }

    private fun maybeRegisterBackupCarGps(app: SahlMapsApp) {
        if (backupLocationListener != null) return
        if (!com.sahl.maps.nav.NavigationService.hasLocationPermission(carContext)) return
        val needBackup = shouldUseBackupCarGps(
            serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning,
            hasLocationFix = app.navEngine.state.value.hasLocationFix,
            msSinceLastFix = app.navEngine.msSinceLastLiveFix()
        )
        if (needBackup) {
            registerBackupCarGps(app)
        }
    }

    private fun submitBackupLocation(app: SahlMapsApp, location: Location) {
        // Android Auto's hardware stream is a fallback source, not a trusted source:
        // reject malformed, stale, or future-dated fixes before they reach NavigationEngine.
        if (!isUsableBackupCarLocation(location, android.os.SystemClock.elapsedRealtimeNanos())) return
        val hasBearing = location.hasBearing() && location.bearing.isFinite()
        val bearing = if (hasBearing) location.bearing else Float.NaN
        val speedMps = if (location.hasSpeed() && location.speed.isFinite()) location.speed else -1f
        val accuracy = if (location.hasAccuracy() && location.accuracy.isFinite()) location.accuracy else 60f
        val isHighAccuracyProvider = LocationManager.GPS_PROVIDER == location.provider ||
            (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                LocationManager.FUSED_PROVIDER == location.provider)
        if (isHighAccuracyProvider && accuracy <= com.sahl.maps.nav.GpsFilter.MAX_ACCURACY_WHEN_RECENT_GPS_M) {
            unregisterBackupNetworkListener()
        }
        app.navEngine.submitLocationUpdate(
            point = GeoPoint(location.latitude, location.longitude),
            bearingDeg = bearing,
            speedMps = speedMps,
            accuracyMeters = accuracy,
            hasBearing = hasBearing,
            fixElapsedNanos = location.elapsedRealtimeNanos
        )
        if (!shouldKeepBackupCarGpsActive(
                serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning,
                hasLocationFix = app.navEngine.state.value.hasLocationFix,
                msSinceLastFix = app.navEngine.msSinceLastLiveFix()
            )
        ) {
            unregisterBackupLocationManager()
        }
    }

    private fun registerCarHardwareLocationListener(app: SahlMapsApp) {
        if (backupCarLocationListener != null) return
        runCatching {
            val hardwareManager = carContext.getCarService(CarHardwareManager::class.java)
            val sensors = hardwareManager.carSensors
            val carListener = OnCarDataAvailableListener<CarHardwareLocation> { carLoc ->
                val loc = extractCarHardwareLocation(carLoc) ?: return@OnCarDataAvailableListener
                submitBackupLocation(app, loc)
            }
            sensors.addCarHardwareLocationListener(
                CarSensors.UPDATE_RATE_FASTEST,
                ContextCompat.getMainExecutor(carContext),
                carListener
            )
            backupCarSensors = sensors
            backupCarLocationListener = carListener
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerBackupCarGps(app: SahlMapsApp) {
        if (backupLocationListener != null) return

        if (!com.sahl.maps.nav.NavigationService.serviceRunning) {
            onRequestCarForegroundFallback?.invoke()
        }

        // 0. Register Android Auto CarHardwareManager / CarSensors live location listener directly
        //    from the foreground AA host (idempotent, independent of LocationManager backup).
        registerCarHardwareLocationListener(app)

        val lm = carContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null) {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    submitBackupLocation(app, location)
                }
            }
            backupLocationManager = lm
            backupLocationListener = listener

            // 1. Immediately seed the freshest valid last-known fix so the car snaps right away on cold start.
            if (!app.navEngine.state.value.hasLocationFix) {
                seedFreshestLastKnownLocation(lm, app)
            }

            // 2. Register ONE LocationManager provider (GPS_PROVIDER if enabled, else FUSED_PROVIDER on
            //    API 31+, else NETWORK_PROVIDER) alongside CarHardwareLocation to save battery.
            //    The watchdog switches to the alternate provider only if fixes go stale.
            val gpsEnabled = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
            val fusedEnabled = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
            val networkEnabled = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
            val primaryProvider = when {
                gpsEnabled -> LocationManager.GPS_PROVIDER
                fusedEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S -> LocationManager.FUSED_PROVIDER
                networkEnabled -> LocationManager.NETWORK_PROVIDER
                else -> null
            }
            backupPrimaryProvider = primaryProvider
            if (primaryProvider != null) {
                requestBackupProvider(lm, primaryProvider, listener)
            }
            if (app.navEngine.msSinceLastLiveFix() > BACKUP_GPS_STALE_FIX_MS &&
                primaryProvider != LocationManager.NETWORK_PROVIDER &&
                networkEnabled
            ) {
                val netListener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        submitBackupLocation(app, location)
                    }
                }
                backupNetworkListener = netListener
                runCatching {
                    lm.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        2500L,
                        10f,
                        netListener,
                        Looper.getMainLooper()
                    )
                }
            }
        }

        if (backupLocationListener == null) return

        // 3. Watchdog: keep backup GPS alive until NavigationService is running with a fresh live fix,
        //    retry starting NavigationService rapidly on cold start (1.5s, 4s, then every 8s),
        //    and switch to the alternate provider if stalled.
        backupGpsTimeoutJob?.cancel()
        backupGpsTimeoutJob = scope.launch {
            var retryAttempt = 0
            while (isActive && backupLocationListener != null) {
                delay(nextBackupGpsRetryDelayMs(retryAttempt++))
                val serviceRunning = com.sahl.maps.nav.NavigationService.serviceRunning
                if (serviceRunning) {
                    onReleaseCarForegroundFallback?.invoke()
                } else {
                    onRequestCarForegroundFallback?.invoke()
                }
                val hasFix = app.navEngine.state.value.hasLocationFix
                val staleMs = app.navEngine.msSinceLastLiveFix()
                if (!shouldKeepBackupCarGpsActive(serviceRunning, hasFix, staleMs)) {
                    unregisterBackupLocationManager()
                    break
                }
                if (!serviceRunning) {
                    runCatching {
                        com.sahl.maps.nav.NavigationService.onCarSessionConnected(
                            carContext,
                            sessionId,
                            forceProviderSwitch = false,
                            notifyOnFailure = false
                        )
                    }
                }
                if (staleMs > BACKUP_GPS_STALE_FIX_MS) {
                    val activeLm = backupLocationManager
                    val activeListener = backupLocationListener
                    if (activeLm != null && activeListener != null) {
                        val altProvider = when {
                            backupPrimaryProvider == LocationManager.GPS_PROVIDER &&
                                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                                runCatching { activeLm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false) ->
                                LocationManager.FUSED_PROVIDER
                            runCatching { activeLm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                                LocationManager.GPS_PROVIDER
                            else -> null
                        }
                        if (altProvider != null) {
                            runCatching { activeLm.removeUpdates(activeListener) }
                            backupPrimaryProvider = altProvider
                            requestBackupProvider(activeLm, altProvider, activeListener)
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedFreshestLastKnownLocation(lm: LocationManager, app: SahlMapsApp) {
        val candidates = buildList {
            add(LocationManager.GPS_PROVIDER)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
        }
        val nowElapsedNanos = android.os.SystemClock.elapsedRealtimeNanos()
        val maxAgeNanos = BACKUP_GPS_MAX_SEED_AGE_MS * 1_000_000L
        val freshest = candidates.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.filter { loc ->
            isUsableBackupCarLocation(
                location = loc,
                nowElapsedNanos = nowElapsedNanos,
                maxAgeMs = BACKUP_GPS_MAX_SEED_AGE_MS
            ) && (nowElapsedNanos - loc.elapsedRealtimeNanos) <= maxAgeNanos
        }.maxByOrNull { it.elapsedRealtimeNanos } ?: return

        val hasBearing = freshest.hasBearing() && freshest.bearing.isFinite()
        val bearing = if (hasBearing) freshest.bearing else Float.NaN
        val speedMps = if (freshest.hasSpeed() && freshest.speed.isFinite()) freshest.speed else -1f
        val accuracy = if (freshest.hasAccuracy() && freshest.accuracy.isFinite()) freshest.accuracy else 60f
        app.navEngine.submitLocationUpdate(
            point = GeoPoint(freshest.latitude, freshest.longitude),
            bearingDeg = bearing,
            speedMps = speedMps,
            accuracyMeters = accuracy,
            hasBearing = hasBearing,
            fixElapsedNanos = freshest.elapsedRealtimeNanos,
            isSeededLastKnown = true
        )
    }

    @SuppressLint("MissingPermission")
    private fun requestBackupProvider(lm: LocationManager, provider: String, listener: LocationListener) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val req = runCatching {
                android.location.LocationRequest.Builder(1000L)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(1000L)
                    .setMaxUpdateDelayMillis(0L)
                    .setMinUpdateDistanceMeters(0f)
                    .build()
            }.getOrNull()
            if (req != null) {
                val ok = runCatching {
                    lm.requestLocationUpdates(
                        provider,
                        req,
                        ContextCompat.getMainExecutor(carContext),
                        listener
                    )
                    true
                }.getOrDefault(false)
                if (ok) return
            }
        }
        runCatching {
            lm.requestLocationUpdates(
                provider,
                1000L,
                0f,
                listener,
                Looper.getMainLooper()
            )
        }
    }

    private fun unregisterBackupNetworkListener() {
        val netListener = backupNetworkListener ?: return
        backupNetworkListener = null
        runCatching { backupLocationManager?.removeUpdates(netListener) }
    }

    private fun unregisterBackupLocationManager() {
        backupGpsTimeoutJob?.cancel()
        backupGpsTimeoutJob = null
        unregisterBackupNetworkListener()
        val lm = backupLocationManager
        val listener = backupLocationListener
        if (lm != null && listener != null) {
            runCatching { lm.removeUpdates(listener) }
        }
        backupLocationListener = null
        backupLocationManager = null
        backupPrimaryProvider = null
    }

    private fun unregisterCarHardwareLocationListener() {
        val sensors = backupCarSensors
        val carListener = backupCarLocationListener
        if (sensors != null && carListener != null) {
            runCatching { sensors.removeCarHardwareLocationListener(carListener) }
        }
        backupCarLocationListener = null
        backupCarSensors = null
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

    internal interface TripDispatcher {
        fun navigationStarted()
        fun updateTrip(trip: Trip)
        fun navigationEnded()
    }

    internal var tripClockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    internal var tripDispatcherForTest: TripDispatcher? = null

    private fun activeTripDispatcher(): TripDispatcher? {
        tripDispatcherForTest?.let { return it }
        val nm = navManager ?: return null
        return object : TripDispatcher {
            override fun navigationStarted() {
                runCatching { nm.navigationStarted() }
                    .onFailure { android.util.Log.w("SahlCarSession", "navigationStarted failed", it) }
            }

            override fun updateTrip(trip: Trip) {
                runCatching { nm.updateTrip(trip) }
                    .onFailure { android.util.Log.w("SahlCarSession", "updateTrip failed", it) }
            }

            override fun navigationEnded() {
                runCatching { nm.navigationEnded() }
                    .onFailure { android.util.Log.w("SahlCarSession", "navigationEnded failed", it) }
            }
        }
    }

    private fun cancelDeferredTripUpdate() {
        deferredTripUpdateRunnable?.let { mainHandler.removeCallbacks(it) }
        deferredTripUpdateRunnable = null
        pendingTripState = null
        pendingTripKey = null
    }

    internal fun attachCarContextForTest(ctx: CarContext) {
        val field = Session::class.java.getDeclaredField("mCarContext")
        field.isAccessible = true
        field.set(this, ctx)
    }

    internal fun syncNavigationManager(st: NavState) {
        if (isCluster) return
        val dispatcher = activeTripDispatcher() ?: return
        if (st.mode == NavMode.NAVIGATING) {
            if (!isCarNavStarted) {
                dispatcher.navigationStarted()
                isCarNavStarted = true
                lastTripKey = null
                lastTripUpdateElapsedMs = 0L
                cancelDeferredTripUpdate()
            }
            if (st.route != null) {
                val key = CarTemplateDeduplicator.keyFor(st)
                if (key == lastTripKey) {
                    cancelDeferredTripUpdate()
                    return
                }
                val nowElapsed = tripClockMs()
                val elapsed = nowElapsed - lastTripUpdateElapsedMs
                if (shouldDispatchTripImmediately(lastTripKey, key) || elapsed >= TRIP_UPDATE_THROTTLE_MS) {
                    cancelDeferredTripUpdate()
                    lastTripKey = key
                    lastTripUpdateElapsedMs = nowElapsed
                    dispatcher.updateTrip(buildCarTrip(st))
                } else {
                    pendingTripState = st
                    pendingTripKey = key
                    if (deferredTripUpdateRunnable == null) {
                        val delayMs = (TRIP_UPDATE_THROTTLE_MS - elapsed).coerceIn(50L, TRIP_UPDATE_THROTTLE_MS)
                        val r = Runnable {
                            deferredTripUpdateRunnable = null
                            val pState = pendingTripState
                            val pKey = pendingTripKey
                            pendingTripState = null
                            pendingTripKey = null
                            if (pState != null && pKey != null && isCarNavStarted && pState.mode == NavMode.NAVIGATING && pState.route != null) {
                                lastTripKey = pKey
                                lastTripUpdateElapsedMs = tripClockMs()
                                activeTripDispatcher()?.updateTrip(buildCarTrip(pState))
                            }
                        }
                        deferredTripUpdateRunnable = r
                        mainHandler.postDelayed(r, delayMs)
                    }
                }
            } else {
                cancelDeferredTripUpdate()
            }
        } else {
            cancelDeferredTripUpdate()
            if (isCarNavStarted) {
                dispatcher.navigationEnded()
                isCarNavStarted = false
                lastTripKey = null
                lastTripUpdateElapsedMs = 0L
            }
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
            nextStep = st.nextStep,
            intermediateRoundaboutAhead = st.intermediateRoundaboutAhead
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
        internal const val TRIP_UPDATE_THROTTLE_MS = 1_000L
        internal const val BACKUP_GPS_STALE_FIX_MS = 8_000L
        internal const val BACKUP_GPS_WATCHDOG_INTERVAL_MS = 8_000L
        internal const val BACKUP_GPS_FAST_RETRY_1_MS = 1_500L
        internal const val BACKUP_GPS_FAST_RETRY_2_MS = 4_000L
        internal const val BACKUP_GPS_MAX_SEED_AGE_MS = 24 * 60 * 60_000L
        internal const val BACKUP_GPS_MAX_DURATION_MS = 15_000L
        internal const val SESSION_LIVENESS_INTERVAL_MS = 10_000L
        internal const val MID_DRIVE_STALL_NAV_MS = 10_000L
        internal const val MID_DRIVE_STALL_FREE_DRIVE_MS = 25_000L

        /**
         * Detects mid-drive GPS stalls on Android Auto so the session re-elevates
         * [NavigationService] and activates backup head-unit GPS even after the first fix.
         */
        internal fun shouldTriggerMidDriveRecovery(
            serviceRunning: Boolean,
            isNavigating: Boolean,
            hasLocationFix: Boolean,
            msSinceLastLiveFix: Long,
            backupGpsActive: Boolean
        ): Boolean {
            if (backupGpsActive) return false
            if (!serviceRunning || !hasLocationFix) return true
            return if (isNavigating) {
                msSinceLastLiveFix > MID_DRIVE_STALL_NAV_MS
            } else {
                msSinceLastLiveFix > MID_DRIVE_STALL_FREE_DRIVE_MS
            }
        }

        /**
         * Returns `true` when a trip update must be dispatched to Android Auto's
         * [NavigationManager] immediately without waiting for the 1 s throttle window
         * (first update, route replacement, step transition, or rerouting state flip).
         */
        internal fun shouldDispatchTripImmediately(
            prevKey: CarTemplateDeduplicator.Key?,
            nextKey: CarTemplateDeduplicator.Key
        ): Boolean = prevKey == null ||
            nextKey.routeId != prevKey.routeId ||
            nextKey.stepIndex != prevKey.stepIndex ||
            nextKey.isRerouting != prevKey.isRerouting

        /** Fast retry backoff for cold-start [NavigationService] elevation: 1.5s, 4s, then 8s. */
        internal fun nextBackupGpsRetryDelayMs(attempt: Int): Long = when (attempt) {
            0 -> BACKUP_GPS_FAST_RETRY_1_MS
            1 -> BACKUP_GPS_FAST_RETRY_2_MS
            else -> BACKUP_GPS_WATCHDOG_INTERVAL_MS
        }

        /**
         * Validates an Android Auto backup fix before it is submitted to the navigation engine.
         *
         * Location timestamps use elapsed-realtime, not wall-clock time. A zero timestamp is
         * tolerated for platform implementations that omit it; non-zero timestamps must not be
         * from the future or older than [maxAgeMs]. Coordinates and supplied accuracy must be valid.
         */
        internal fun isUsableBackupCarLocation(
            location: Location?,
            nowElapsedNanos: Long,
            maxAgeMs: Long = BACKUP_GPS_STALE_FIX_MS * 2
        ): Boolean {
            location ?: return false
            if (!location.latitude.isFinite() || !location.longitude.isFinite()) return false
            if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return false
            if (location.hasAccuracy() && (!location.accuracy.isFinite() || location.accuracy < 0f)) return false
            val fixElapsedNanos = location.elapsedRealtimeNanos
            if (fixElapsedNanos > 0L) {
                val ageNanos = nowElapsedNanos - fixElapsedNanos
                if (ageNanos < 0L || ageNanos > maxAgeMs.coerceAtLeast(0L) * 1_000_000L) return false
            }
            return true
        }

        /**
         * Safely extracts a [Location] from Android Auto's [CarHardwareLocation] stream,
         * returning `null` when unavailable, unimplemented, or unknown.
         */
        internal fun extractCarHardwareLocation(carLoc: CarHardwareLocation?): Location? {
            val carValue = carLoc?.location ?: return null
            if (carValue.status != CarValue.STATUS_SUCCESS) return null
            return carValue.value
        }

        /**
         * Returns `true` while the Android Auto backup GPS listener should remain active:
         * whenever [NavigationService] is not running, no fix exists yet, or the last fix is stale.
         */
        internal fun shouldKeepBackupCarGpsActive(
            serviceRunning: Boolean,
            hasLocationFix: Boolean,
            msSinceLastFix: Long
        ): Boolean {
            if (!serviceRunning) return true
            if (!hasLocationFix) return true
            return msSinceLastFix > BACKUP_GPS_STALE_FIX_MS
        }

        /**
         * Backup AA GPS listener is strictly a fallback when [NavigationService] is not running
         * yet or has not delivered a recent fix. Once [NavigationService] is running with a fresh
         * fix, avoid holding duplicate 1Hz GPS+FUSED listeners.
         */
        internal fun shouldUseBackupCarGps(
            serviceRunning: Boolean,
            hasLocationFix: Boolean,
            msSinceLastFix: Long
        ): Boolean = shouldKeepBackupCarGpsActive(serviceRunning, hasLocationFix, msSinceLastFix)
    }
}
