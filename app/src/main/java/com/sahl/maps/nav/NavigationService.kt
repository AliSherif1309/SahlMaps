package com.sahl.maps.nav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class NavigationService : Service(), LocationListener {

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var locationManager: LocationManager? = null
    private var lastGpsFixMs: Long = 0L
    private var lastCallbackElapsedMs: Long = 0L
    private var hasPriorValidFix: Boolean = false
    private var hasPriorHighAccuracyFix: Boolean = false
    private val gpsThrottle = GpsThrottle()
    private var isForegroundStarted = false
    private var lastNotifKey: String? = null
    private var lastNotifStepKey: String? = null
    private var lastNotifDispatchElapsedMs: Long = 0L
    private var lastAcceptedPoint: GeoPoint? = null
    private var lastAcceptedTimeMs: Long = 0L
    private var networkBootstrapActive = false
    private var useFallbackProvider = false
    private var lastFallbackSwitchElapsedMs: Long = 0L
    private var activeHighAccuracyProvider: String? = null
    private var pocketStationarySinceElapsedMs: Long = -1L
    private var pocketAnchorPoint: GeoPoint? = null
    private var heldWakeLock: WakeLockHandle? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        if (!canStartForegroundLocation(this)) {
            if (!_backgroundLocationBlocked.value) {
                postLocationErrorNotification(this)
            }
            stopSelf()
            return
        }
        val initialIsNav = (application as? SahlMapsApp)?.navEngine?.state?.value?.mode == com.sahl.maps.data.NavMode.NAVIGATING
        val initialTitle = getString(if (initialIsNav) R.string.notif_nav_title else R.string.notif_car_active_title)
        val initialSub = if (initialIsNav) "" else getString(R.string.notif_car_active_subtitle)
        val initialNotif = buildNotification(
            initialTitle,
            initialSub,
            ManeuverKind.STRAIGHT,
            muted = false,
            includeNavActions = initialIsNav
        )
        val initialFallback = buildPlainNotification(initialTitle, initialSub, muted = false, includeNavActions = initialIsNav)
        if (!promoteToForeground(initialNotif, initialFallback)) {
            if (!_backgroundLocationBlocked.value) {
                postLocationErrorNotification(this)
            }
            stopSelf()
            return
        }
        val engine = (application as? SahlMapsApp)?.navEngine
        if (engine != null && !shouldStayRunning(carSessionActive, engine.state.value.mode)) {
            stopForegroundAndSelf()
            return
        }
        serviceRunning = true
        lastCallbackElapsedMs = SystemClock.elapsedRealtime()
        syncCarWakeLock()
        gpsThrottle.resetToMoving()
        seedLastKnownLocation()
        startLocationUpdates(gpsThrottle.current)

        if (engine == null) return
        // Lightweight watchdog:
        // 1) Auto-stop abandoned pocket navigation when AA is disconnected, Phone UI is closed,
        //    and the device remains stationary for POCKET_AUTO_STOP_MS (10 min).
        // 2) Re-register location listener on genuine stalls — NEVER tear down GNSS every 4s
        //    when legitimately stationary/parked under GpsThrottle.STATIONARY (5m minDistance).
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(WATCHDOG_INTERVAL_MS)
                val st = engine.state.value
                val isNav = st.mode == com.sahl.maps.data.NavMode.NAVIGATING
                val nowElapsed = SystemClock.elapsedRealtime()

                if (!carSessionActive && !phoneUiForeground && isNav && !st.isSimulating) {
                    val curPos = st.displayLocation
                    val noRecentFix = (nowElapsed - lastCallbackElapsedMs) > POCKET_STALE_FIX_RESET_MS
                    val movedEnough = !noRecentFix && (pocketAnchorPoint?.let {
                        GeoMath.distanceMeters(it, curPos) >= POCKET_MOVE_RESET_METERS
                    } ?: false)
                    val effectivelyMoving = !noRecentFix && st.speedKmh >= GpsThrottle.MOVING_THRESHOLD_KMH.toInt()
                    if (effectivelyMoving || movedEnough) {
                        pocketStationarySinceElapsedMs = -1L
                        pocketAnchorPoint = curPos
                    } else {
                        if (pocketStationarySinceElapsedMs < 0L) {
                            pocketStationarySinceElapsedMs = nowElapsed
                            pocketAnchorPoint = curPos
                        }
                        val stationaryMs = (nowElapsed - pocketStationarySinceElapsedMs).coerceAtLeast(0L)
                        if (shouldAutoStopPocketNavigation(
                                isCarSessionActive = carSessionActive,
                                isPhoneUiForeground = phoneUiForeground,
                                isNavigating = isNav,
                                isSimulating = st.isSimulating,
                                stationaryInPocketMs = stationaryMs
                            )
                        ) {
                            engine.stopNavigation()
                            stopForegroundAndSelf()
                            return@launch
                        }
                    }
                } else {
                    pocketStationarySinceElapsedMs = -1L
                    pocketAnchorPoint = null
                }

                if (!carSessionActive && !isNav) {
                    stopForegroundAndSelf()
                    return@launch
                }
                syncCarWakeLock()
                val staleMs = nowElapsed - lastCallbackElapsedMs
                if (shouldWatchdogReregisterLocation(
                        isCarSessionActive = carSessionActive,
                        isNavigating = isNav,
                        currentProfile = gpsThrottle.current,
                        staleMs = staleMs,
                        hasPriorValidFix = hasPriorHighAccuracyFix
                    )
                ) {
                    val lm = locationManager ?: getSystemService(LocationManager::class.java)
                    val hasFused = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        lm != null && runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                    val hasGps = lm != null &&
                        runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
                    useFallbackProvider = nextFallbackStateAfterStall(
                        currentlyUsingFallback = useFallbackProvider,
                        fusedEnabled = hasFused,
                        gpsEnabled = hasGps
                    )
                    lastFallbackSwitchElapsedMs = nowElapsed
                    lastCallbackElapsedMs = nowElapsed
                    runCatching { startLocationUpdates(gpsThrottle.current) }
                } else if (shouldRecoverPrimaryProvider(
                        currentlyUsingFallback = useFallbackProvider,
                        elapsedSinceFallbackSwitchMs = (nowElapsed - lastFallbackSwitchElapsedMs).coerceAtLeast(0L),
                        staleMs = staleMs,
                        isCarSessionActive = carSessionActive
                    )
                ) {
                    val lm = locationManager ?: getSystemService(LocationManager::class.java)
                    val hasFused = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        lm != null && runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                    if (hasFused) {
                        useFallbackProvider = false
                        lastFallbackSwitchElapsedMs = nowElapsed
                        lastCallbackElapsedMs = nowElapsed
                        runCatching { startLocationUpdates(gpsThrottle.current) }
                    }
                }
            }
        }
        scope.launch {
            engine.state.collectLatest { st ->
                runCatching {
                    val isNav = st.mode == com.sahl.maps.data.NavMode.NAVIGATING && st.route != null
                    val title: String
                    val sub: String
                    val maneuver: ManeuverKind?
                    val stepKey: String
                    if (isNav) {
                        val step = st.currentStep
                        val stepText = Formatters.formatStepInstruction(this@NavigationService, step)
                            .ifBlank { getString(R.string.notif_nav_title) }
                        val qDist = quantizeNotificationDistanceMeters(st.distanceToNextStepMeters)
                        title = if (qDist > 0) {
                            "${Formatters.formatDistance(this@NavigationService, qDist)} · $stepText"
                        } else stepText
                        val eta = Formatters.formatDuration(this@NavigationService, st.remainingTimeSeconds)
                        sub = st.route?.destination?.name?.let { "$it · $eta" }.orEmpty()
                        maneuver = step?.maneuver
                        stepKey = "nav|${st.routeId}|${st.currentStepIndex}|${maneuver?.name}|${st.voiceMuted}"
                    } else {
                        title = getString(R.string.notif_car_active_title)
                        sub = getString(R.string.notif_car_active_subtitle)
                        maneuver = ManeuverKind.STRAIGHT
                        stepKey = "free|${st.voiceMuted}"
                    }
                    val notifKey = "$isNav|$title|$sub|${maneuver?.name}|${st.voiceMuted}"
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val elapsedSinceNotify = (nowElapsed - lastNotifDispatchElapsedMs).coerceAtLeast(0L)
                    if (!shouldDispatchNotificationUpdate(
                            prevStepKey = lastNotifStepKey,
                            nextStepKey = stepKey,
                            prevFullKey = lastNotifKey,
                            nextFullKey = notifKey,
                            elapsedSinceLastNotifyMs = elapsedSinceNotify,
                            isCarActiveAndPhoneBg = carSessionActive && !phoneUiForeground
                        )
                    ) {
                        return@runCatching
                    }
                    lastNotifStepKey = stepKey
                    lastNotifKey = notifKey
                    lastNotifDispatchElapsedMs = nowElapsed
                    val nm = getSystemService(NotificationManager::class.java) ?: return@runCatching
                    val notif = buildNotification(title, sub, maneuver, muted = st.voiceMuted, includeNavActions = isNav)
                    runCatching {
                        nm.notify(NOTIF_ID, notif)
                    }.onFailure {
                        runCatching {
                            nm.notify(NOTIF_ID, buildPlainNotification(title, sub, muted = st.voiceMuted, includeNavActions = isNav))
                        }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureActiveScope()
        val engine = (application as? SahlMapsApp)?.navEngine
        when (intent?.action) {
            ACTION_CAR_CONNECTED -> {
                val sid = intent.getStringExtra(EXTRA_SESSION_ID) ?: DEFAULT_SESSION_ID
                val forceSwitch = intent.getBooleanExtra(EXTRA_FORCE_PROVIDER_SWITCH, false)
                activeCarSessionIds.add(sid)
                activeMainCarSessions.set(activeCarSessionIds.size)
                _carSessionActiveFlow.value = activeCarSessionIds.isNotEmpty()
                syncCarWakeLock()
                val nowElapsed = SystemClock.elapsedRealtime()
                val elapsedSinceFix = (nowElapsed - lastCallbackElapsedMs).coerceAtLeast(0L)
                if ((forceSwitch || elapsedSinceFix > WATCHDOG_STALE_MS) && activeHighAccuracyProvider != null) {
                    val lm = locationManager ?: getSystemService(LocationManager::class.java)
                    val hasFused = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        lm != null && runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                    val hasGps = lm != null &&
                        runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
                    useFallbackProvider = nextFallbackStateAfterStall(
                        currentlyUsingFallback = useFallbackProvider,
                        fusedEnabled = hasFused,
                        gpsEnabled = hasGps
                    )
                    lastFallbackSwitchElapsedMs = nowElapsed
                    lastCallbackElapsedMs = nowElapsed
                }
                val staleOrMissing = !isForegroundStarted ||
                    activeHighAccuracyProvider == null ||
                    forceSwitch ||
                    elapsedSinceFix > WATCHDOG_STALE_MS
                if (staleOrMissing) {
                    gpsThrottle.resetToMoving()
                    startLocationUpdates(gpsThrottle.current)
                }
            }
            ACTION_CAR_DISCONNECTED -> {
                val sid = intent.getStringExtra(EXTRA_SESSION_ID) ?: DEFAULT_SESSION_ID
                activeCarSessionIds.remove(sid)
                activeMainCarSessions.set(activeCarSessionIds.size)
                _carSessionActiveFlow.value = activeCarSessionIds.isNotEmpty()
                syncCarWakeLock()
                if (!shouldStayRunning(carSessionActive, engine?.state?.value?.mode)) {
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_STOP, ACTION_END_NAV -> {
                engine?.stopNavigation()
                if (!shouldStayRunning(carSessionActive, engine?.state?.value?.mode)) {
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
                // Keep foreground service & live free-drive GPS active for Android Auto
                startLocationUpdates(gpsThrottle.current)
            }
            ACTION_TOGGLE_MUTE -> {
                engine?.toggleVoiceMute()
            }
            else -> {
                // Re-ensure 1Hz GPS listener is active when starting a 2nd/3rd route after End
                if (shouldStayRunning(carSessionActive, engine?.state?.value?.mode)) {
                    gpsThrottle.resetToMoving()
                    startLocationUpdates(gpsThrottle.current)
                }
            }
        }
        if (!isForegroundStarted) {
            if (!canStartForegroundLocation(this)) {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            val isNav = engine?.state?.value?.mode == com.sahl.maps.data.NavMode.NAVIGATING
            val title = getString(if (isNav) R.string.notif_nav_title else R.string.notif_car_active_title)
            val sub = if (isNav) "" else getString(R.string.notif_car_active_subtitle)
            val muted = engine?.state?.value?.voiceMuted ?: false
            val notif = buildNotification(title, sub, ManeuverKind.STRAIGHT, muted = muted, includeNavActions = isNav)
            val fallback = buildPlainNotification(title, sub, muted = muted, includeNavActions = isNav)
            if (!promoteToForeground(notif, fallback)) {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
        }
        if ((engine != null || intent == null) && !shouldStayRunning(carSessionActive, engine?.state?.value?.mode)) {
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun ensureActiveScope(): CoroutineScope {
        if (!scope.isActive) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
        return scope
    }

    @SuppressLint("WakelockTimeout")
    private fun syncCarWakeLock() {
        if (shouldHoldCarWakeLock(carSessionActive, phoneUiForeground)) {
            if (heldWakeLock?.isHeld != true) {
                val pm = getSystemService(android.os.PowerManager::class.java)
                val wl = pm?.let {
                    runCatching {
                        it.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SahlMaps:AutoNavWakeLock").apply {
                            setReferenceCounted(false)
                            acquire(CAR_WAKELOCK_TIMEOUT_MS)
                        }
                    }.getOrNull()
                }
                if (wl != null) {
                    val handle = object : WakeLockHandle {
                        override val isHeld: Boolean get() = wl.isHeld
                        override fun release() {
                            runCatching { wl.release() }
                        }
                    }
                    heldWakeLock = handle
                    activeWakeLockHandle = handle
                }
            }
        } else {
            releaseWakeLockSafely(heldWakeLock)
            heldWakeLock = null
            activeWakeLockHandle = null
        }
    }

    private fun stopForegroundAndSelf() {
        isForegroundStarted = false
        serviceRunning = false
        releaseWakeLockSafely(heldWakeLock)
        heldWakeLock = null
        activeWakeLockHandle = null
        runCatching { locationManager?.removeUpdates(this) }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        isForegroundStarted = false
        serviceRunning = false
        releaseWakeLockSafely(heldWakeLock)
        heldWakeLock = null
        activeWakeLockHandle = null
        runCatching { locationManager?.removeUpdates(this) }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(
        notification: Notification,
        fallbackNotification: Notification? = null
    ): Boolean {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgType)
            isForegroundStarted = true
            _backgroundLocationBlocked.value = false
            Log.i("NavigationService", "Promoted to location FGS")
            true
        } catch (_: SecurityException) {
            isForegroundStarted = false
            _backgroundLocationBlocked.value = true
            false
        } catch (_: IllegalStateException) {
            isForegroundStarted = false
            _backgroundLocationBlocked.value = !hasBackgroundLocationPermission(this)
            false
        } catch (_: RuntimeException) {
            if (fallbackNotification != null) {
                try {
                    ServiceCompat.startForeground(this, NOTIF_ID, fallbackNotification, fgType)
                    isForegroundStarted = true
                    _backgroundLocationBlocked.value = false
                    Log.i("NavigationService", "Promoted to location FGS")
                    true
                } catch (_: SecurityException) {
                    isForegroundStarted = false
                    _backgroundLocationBlocked.value = true
                    false
                } catch (_: Exception) {
                    isForegroundStarted = false
                    false
                }
            } else {
                isForegroundStarted = false
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocation() {
        if (!hasLocationPermission(this)) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        val nowElapsed = SystemClock.elapsedRealtimeNanos()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        val candidates = providers.mapNotNull { p ->
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()
        }.filter { loc ->
            loc.latitude.isFinite() && loc.longitude.isFinite() &&
                (nowElapsed - loc.elapsedRealtimeNanos) in 0L..(LAST_KNOWN_SEED_MAX_AGE_MS * 1_000_000L) &&
                (!loc.hasAccuracy() || loc.accuracy <= GpsFilter.MAX_ACCURACY_FALLBACK_M)
        }
        val recent = candidates.filter { (nowElapsed - it.elapsedRealtimeNanos) <= 10 * 60_000_000_000L }
        val best = recent.minByOrNull { if (it.hasAccuracy()) it.accuracy else 60f }
            ?: candidates.maxByOrNull { it.elapsedRealtimeNanos }
            ?: return
        // Do NOT set hasPriorValidFix = true from a seeded last-known fix so NETWORK_PROVIDER
        // bootstrap and the 4s cold-start stall watchdog remain active until a live fix arrives.
        val engine = (application as? SahlMapsApp)?.navEngine ?: return
        engine.submitLocationUpdate(
            point = GeoPoint(best.latitude, best.longitude),
            bearingDeg = if (best.hasBearing() && best.bearing.isFinite()) best.bearing else 0f,
            hasBearing = best.hasBearing() && best.bearing.isFinite(),
            speedMps = if (best.hasSpeed() && best.speed.isFinite()) best.speed else -1f,
            accuracyMeters = if (best.hasAccuracy() && best.accuracy.isFinite()) best.accuracy else 60f,
            fixElapsedNanos = best.elapsedRealtimeNanos,
            isSeededLastKnown = true
        )
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(profile: GpsThrottle.Profile) {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        runCatching { lm.removeUpdates(this) }
        networkBootstrapActive = false
        activeHighAccuracyProvider = null
        val isNavigating = (application as? SahlMapsApp)?.navEngine?.state?.value?.mode ==
            com.sahl.maps.data.NavMode.NAVIGATING
        // Relax GNSS during sustained active-nav stops (red lights / jams > 15s) to 2.5s / 3m,
        // snapping back instantly to 1s / 0m the moment movement resumes.
        val isNavStationary = isNavigating && profile == GpsThrottle.STATIONARY
        val minTime = when {
            isNavStationary -> GpsThrottle.NAV_STATIONARY.minTimeMs
            isNavigating -> 1000L
            carSessionActive && (!hasPriorHighAccuracyFix || profile == GpsThrottle.MOVING) -> 1000L
            else -> profile.minTimeMs
        }
        val minDist = when {
            isNavStationary -> GpsThrottle.NAV_STATIONARY.minDistanceM
            isNavigating -> 0f
            carSessionActive && (!hasPriorHighAccuracyFix || profile == GpsThrottle.MOVING) -> 0f
            else -> profile.minDistanceM
        }
        val looper = Looper.getMainLooper()

        // Single active primary high-accuracy provider (FUSED_PROVIDER on API 31+ when available,
        // else GPS_PROVIDER). ALWAYS pass an explicit QUALITY_HIGH_ACCURACY LocationRequest on API 31+
        // for both active nav and Android Auto free-drive so the OS never downgrades to cell/Wi-Fi only.
        val navReq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION.SDK_INT,
                hasFinePermission = hasFine,
                isNavigating = isNavigating,
                isCarSessionActive = carSessionActive
            )
        ) {
            runCatching {
                android.location.LocationRequest.Builder(minTime)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(minTime)
                    .setMaxUpdateDelayMillis(0L)
                    .setMinUpdateDistanceMeters(minDist)
                    .build()
            }.getOrNull()
        } else null
        val mainExec = ContextCompat.getMainExecutor(this)

        val fusedEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && hasFine &&
            runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
        val gpsEnabled = hasFine &&
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)

        val chosenProvider = resolveActiveHighAccuracyProvider(
            sdkInt = Build.VERSION.SDK_INT,
            hasFinePermission = hasFine,
            fusedEnabled = fusedEnabled,
            gpsEnabled = gpsEnabled,
            useFallbackProvider = useFallbackProvider,
            preferDirectGps = carSessionActive
        )

        fun registerSingleProvider(provider: String): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && navReq != null) {
                lm.requestLocationUpdates(provider, navReq, mainExec, this)
            } else {
                lm.requestLocationUpdates(provider, minTime, minDist, this, looper)
            }
            activeHighAccuracyProvider = provider
            true
        }.onFailure {
            Log.w("NavigationService", "$provider registration failed: ${it.message}")
        }.getOrDefault(false)

        var registeredPrimary = chosenProvider?.let { registerSingleProvider(it) } ?: false
        if (!registeredPrimary && hasFine) {
            val backup = when {
                chosenProvider == LocationManager.FUSED_PROVIDER && gpsEnabled -> LocationManager.GPS_PROVIDER
                chosenProvider == LocationManager.GPS_PROVIDER && fusedEnabled -> LocationManager.FUSED_PROVIDER
                else -> null
            }
            if (backup != null) {
                registeredPrimary = registerSingleProvider(backup)
            }
        }

        if (!registeredPrimary || !hasPriorHighAccuracyFix) {
            runCatching {
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    val netTime = if (registeredPrimary) 2500L else minTime
                    val netDist = if (registeredPrimary) 10f else minDist
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, netTime, netDist, this, looper)
                    if (registeredPrimary) networkBootstrapActive = true
                }
            }.onFailure {
                Log.w("NavigationService", "NETWORK_PROVIDER registration failed: ${it.message}")
            }
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && provider == LocationManager.FUSED_PROVIDER) {
            useFallbackProvider = false
        }
        startLocationUpdates(gpsThrottle.current)
    }

    override fun onProviderDisabled(provider: String) {
        // Keep listener registered so onProviderEnabled() automatically recovers GPS when toggled back on.
    }

    override fun onLocationChanged(location: Location) {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        val nowElapsedNanos = SystemClock.elapsedRealtimeNanos()
        val now = System.currentTimeMillis()
        val isGps = LocationManager.GPS_PROVIDER == location.provider ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER == location.provider)
        val accuracy = if (location.hasAccuracy() && location.accuracy.isFinite()) location.accuracy else 60f

        if (!GpsFilter.shouldAcceptServiceFix(
                fixElapsedNanos = location.elapsedRealtimeNanos,
                nowElapsedNanos = nowElapsedNanos,
                isGpsProvider = isGps,
                accuracyMeters = accuracy,
                timestampMs = now,
                lastGpsFixMs = lastGpsFixMs,
                hasPriorFix = hasPriorValidFix
            )
        ) {
            return
        }
        // Only accepted, fresh fixes prove that the active provider is healthy.
        // Do not let a coarse NETWORK_PROVIDER fix mask a stalled high-accuracy provider on AA.
        if (isGps && accuracy <= GpsFilter.MAX_ACCURACY_WHEN_RECENT_GPS_M) {
            lastCallbackElapsedMs = SystemClock.elapsedRealtime()
            lastGpsFixMs = now
            hasPriorValidFix = true
            hasPriorHighAccuracyFix = true
            if (networkBootstrapActive) {
                startLocationUpdates(gpsThrottle.current)
            }
        } else {
            hasPriorValidFix = true
            if (!carSessionActive || hasPriorHighAccuracyFix) {
                lastCallbackElapsedMs = SystemClock.elapsedRealtime()
            }
        }

        val engine = (application as? SahlMapsApp)?.navEngine ?: return
        val isNavigating = engine.state.value.mode == com.sahl.maps.data.NavMode.NAVIGATING
        val hasSpeed = location.hasSpeed() && location.speed.isFinite()
        val hasBearing = location.hasBearing() && location.bearing.isFinite()
        val curPoint = GeoPoint(location.latitude, location.longitude)
        val reportedKmh = if (hasSpeed) (location.speed * 3.6f).coerceAtLeast(0f) else 0f
        var effectiveKmh = reportedKmh
        val prevPt = lastAcceptedPoint
        val prevTimeMs = lastAcceptedTimeMs
        if (prevPt != null && prevTimeMs > 0L && (!hasSpeed || location.speed < 1.4f)) {
            val dtSec = ((now - prevTimeMs) / 1000.0).coerceAtLeast(0.5)
            val movedM = GeoMath.distanceMeters(prevPt, curPoint)
            if (movedM >= 12.0) {
                val impliedKmh = ((movedM / dtSec) * 3.6).toFloat()
                if (impliedKmh >= GpsThrottle.MOVING_THRESHOLD_KMH || movedM >= 25.0) {
                    effectiveKmh = maxOf(reportedKmh, impliedKmh, GpsThrottle.MOVING_THRESHOLD_KMH)
                }
            }
        }
        lastAcceptedPoint = curPoint
        lastAcceptedTimeMs = now
        if ((!carSessionActive || hasPriorHighAccuracyFix) && (hasSpeed || effectiveKmh >= GpsThrottle.MOVING_THRESHOLD_KMH)) {
            gpsThrottle.onSpeedSample(effectiveKmh, now)?.let { startLocationUpdates(it) }
        }

        engine.submitLocationUpdate(
            point = curPoint,
            bearingDeg = if (hasBearing) location.bearing else 0f,
            hasBearing = hasBearing,
            speedMps = if (hasSpeed) location.speed else -1f,
            accuracyMeters = accuracy,
            fixElapsedNanos = location.elapsedRealtimeNanos
        )
    }

    private fun createNavRemoteViews(
        title: String,
        text: String,
        maneuver: ManeuverKind?
    ): RemoteViews = RemoteViews(packageName, R.layout.notif_sahl_nav).apply {
        setImageViewResource(R.id.notifManeuverIcon, Formatters.maneuverIconRes(maneuver))
        setTextViewText(R.id.notifTitle, title)
        setTextViewText(R.id.notifSubtitle, text)
    }

    private fun buildBaseNotificationBuilder(
        title: String,
        text: String,
        muted: Boolean,
        includeNavActions: Boolean = true
    ): NotificationCompat.Builder {
        val openIntent = runCatching {
            PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }.getOrNull()
        val muteIntent = if (includeNavActions) runCatching {
            PendingIntent.getService(
                this, 1,
                Intent(this, NavigationService::class.java).setAction(ACTION_TOGGLE_MUTE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }.getOrNull() else null
        val endIntent = if (includeNavActions) runCatching {
            PendingIntent.getService(
                this, 2,
                Intent(this, NavigationService::class.java).setAction(ACTION_END_NAV),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }.getOrNull() else null

        val muteLabel = getString(if (muted) R.string.notif_unmute else R.string.notif_mute)
        val muteIcon = if (muted) R.drawable.ic_voice_off else R.drawable.ic_voice

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_small)
            .setColor(GOLD)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (openIntent != null) setContentIntent(openIntent)
                if (muteIntent != null) addAction(muteIcon, muteLabel, muteIntent)
                if (endIntent != null) addAction(R.drawable.ic_close, getString(R.string.end_navigation), endIntent)
            }
    }

    internal fun buildPlainNotification(
        title: String,
        text: String,
        muted: Boolean,
        includeNavActions: Boolean = true
    ): Notification = buildBaseNotificationBuilder(title, text, muted, includeNavActions).build()

    internal fun buildNotification(
        title: String,
        text: String,
        maneuver: ManeuverKind?,
        muted: Boolean,
        includeNavActions: Boolean = true
    ): Notification = runCatching {
        val compactViews = createNavRemoteViews(title, text, maneuver)
        val expandedViews = createNavRemoteViews(title, text, maneuver)
        buildBaseNotificationBuilder(title, text, muted, includeNavActions)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compactViews)
            .setCustomBigContentView(expandedViews)
            .build()
    }.getOrElse {
        buildPlainNotification(title, text, muted, includeNavActions)
    }

    companion object {
        private const val GOLD = 0xFFF5C84C.toInt()
        private const val EMERALD = 0xFF0B5D4B.toInt()
        private const val CHANNEL_ID = "sahl_maps_nav"
        private const val NOTIF_ID = 4201
        private const val ACTION_STOP = "com.sahl.maps.STOP_NAV"
        private const val ACTION_TOGGLE_MUTE = "com.sahl.maps.TOGGLE_MUTE"
        private const val ACTION_END_NAV = "com.sahl.maps.END_NAV"
        private const val ACTION_CAR_CONNECTED = "com.sahl.maps.CAR_CONNECTED"
        private const val ACTION_CAR_DISCONNECTED = "com.sahl.maps.CAR_DISCONNECTED"
        private const val EXTRA_SESSION_ID = "com.sahl.maps.EXTRA_SESSION_ID"
        private const val EXTRA_FORCE_PROVIDER_SWITCH = "com.sahl.maps.EXTRA_FORCE_PROVIDER_SWITCH"
        private const val EXTRA_SILENT_RETRY = "com.sahl.maps.EXTRA_SILENT_RETRY"
        private const val DEFAULT_SESSION_ID = "default"
        private const val CAR_WAKELOCK_TIMEOUT_MS = 2 * 60 * 60_000L
        internal const val LAST_KNOWN_SEED_MAX_AGE_MS = 24 * 60 * 60_000L
        private const val NOTIF_MIN_INTERVAL_PHONE_FG_MS = 5_000L
        private const val NOTIF_MIN_INTERVAL_CAR_BG_MS = 12_000L
        private const val WATCHDOG_INTERVAL_MS = 4_000L

        /**
         * Returns true when we should build an explicit API 31+ `QUALITY_HIGH_ACCURACY`
         * `LocationRequest` (covers active nav, active-nav stops, AND Android Auto free-drive).
         */
        internal fun shouldUseHighAccuracyLocationRequest(
            sdkInt: Int,
            hasFinePermission: Boolean,
            isNavigating: Boolean,
            isCarSessionActive: Boolean
        ): Boolean = sdkInt >= Build.VERSION_CODES.S && hasFinePermission && (isNavigating || isCarSessionActive)

        /** Quantizes distance strings in the ongoing notification to avoid 1 Hz RemoteViews IPC churn. */
        internal fun quantizeNotificationDistanceMeters(meters: Int): Int {
            val m = meters.coerceAtLeast(0)
            return when {
                m >= 1000 -> (m / 100) * 100
                m >= 500 -> (m / 100) * 100
                m >= 100 -> (m / 50) * 50
                m >= 20 -> (m / 20) * 20
                else -> m
            }
        }

        /** Gates `NotificationManager.notify()` IPC while preserving instant step/mode/mute transitions. */
        internal fun shouldDispatchNotificationUpdate(
            prevStepKey: String?,
            nextStepKey: String,
            prevFullKey: String?,
            nextFullKey: String,
            elapsedSinceLastNotifyMs: Long,
            isCarActiveAndPhoneBg: Boolean
        ): Boolean {
            if (nextFullKey == prevFullKey) return false
            if (prevStepKey == null || nextStepKey != prevStepKey) return true
            val minIntervalMs = if (isCarActiveAndPhoneBg) NOTIF_MIN_INTERVAL_CAR_BG_MS else NOTIF_MIN_INTERVAL_PHONE_FG_MS
            return elapsedSinceLastNotifyMs >= minIntervalMs
        }
        internal const val WATCHDOG_STALE_MS = 4_000L
        internal const val WATCHDOG_FREE_DRIVE_MOVING_STALE_MS = 20_000L
        internal const val PRIMARY_RECOVERY_PROBE_MS = 60_000L
        internal const val POCKET_AUTO_STOP_MS = 10 * 60 * 1_000L
        private const val POCKET_STALE_FIX_RESET_MS = 60_000L
        internal const val POCKET_MOVE_RESET_METERS = 30.0

        /**
         * Single-provider selector preventing simultaneous `GPS_PROVIDER` + `FUSED_PROVIDER`
         * double-beat bursts while keeping automatic fallback on a 4s stall.
         */
        @android.annotation.SuppressLint("InlinedApi")
        internal fun resolveActiveHighAccuracyProvider(
            sdkInt: Int,
            hasFinePermission: Boolean,
            fusedEnabled: Boolean,
            gpsEnabled: Boolean,
            useFallbackProvider: Boolean,
            preferDirectGps: Boolean = false
        ): String? {
            if (!hasFinePermission) return null
            val supportsFused = sdkInt >= Build.VERSION_CODES.S
            if (preferDirectGps && gpsEnabled) {
                return if (useFallbackProvider && supportsFused && fusedEnabled) {
                    LocationManager.FUSED_PROVIDER
                } else {
                    LocationManager.GPS_PROVIDER
                }
            }
            if (supportsFused && fusedEnabled && gpsEnabled) {
                return if (useFallbackProvider) {
                    LocationManager.GPS_PROVIDER
                } else {
                    LocationManager.FUSED_PROVIDER
                }
            }
            if (supportsFused && fusedEnabled) return LocationManager.FUSED_PROVIDER
            if (gpsEnabled) return LocationManager.GPS_PROVIDER
            return null
        }

        /**
         * Toggles primary <-> fallback when the 4s watchdog detects a provider stall and both
         * providers are enabled.
         */
        internal fun nextFallbackStateAfterStall(
            currentlyUsingFallback: Boolean,
            fusedEnabled: Boolean,
            gpsEnabled: Boolean
        ): Boolean {
            if (!fusedEnabled || !gpsEnabled) return false
            return !currentlyUsingFallback
        }

        /**
         * Returns true when the service is on fallback (`GPS_PROVIDER`) and fixes are flowing
         * cleanly long enough to probe returning to the primary (`FUSED_PROVIDER`).
         */
        internal fun shouldRecoverPrimaryProvider(
            currentlyUsingFallback: Boolean,
            elapsedSinceFallbackSwitchMs: Long,
            staleMs: Long,
            recoveryIntervalMs: Long = PRIMARY_RECOVERY_PROBE_MS,
            isCarSessionActive: Boolean = false
        ): Boolean {
            if (isCarSessionActive) return false
            if (!currentlyUsingFallback) return false
            if (staleMs > WATCHDOG_STALE_MS) return false
            return elapsedSinceFallbackSwitchMs >= recoveryIntervalMs
        }

        private val activeMainCarSessions = AtomicInteger(0)
        private val activeCarSessionIds = ConcurrentHashMap.newKeySet<String>()

        private val _carSessionActiveFlow = MutableStateFlow(false)
        val carSessionActiveFlow: StateFlow<Boolean> = _carSessionActiveFlow.asStateFlow()

        private val _backgroundLocationBlocked = MutableStateFlow(false)
        val backgroundLocationBlockedFlow: StateFlow<Boolean> = _backgroundLocationBlocked.asStateFlow()

        val carSessionActive: Boolean
            get() = activeCarSessionIds.isNotEmpty() || activeMainCarSessions.get() > 0

        @Volatile
        var phoneUiForeground: Boolean = false
            private set

        fun setPhoneUiForeground(foreground: Boolean) {
            phoneUiForeground = foreground
            if (foreground) {
                releaseWakeLockSafely(activeWakeLockHandle)
                activeWakeLockHandle = null
            }
        }

        internal fun shouldHoldCarWakeLock(
            isCarSessionActive: Boolean,
            isPhoneUiForeground: Boolean
        ): Boolean = isCarSessionActive && !isPhoneUiForeground

        @Volatile
        var serviceRunning: Boolean = false
            private set

        /** Minimal wrapper around [android.os.PowerManager.WakeLock] for clean, testable release. */
        internal interface WakeLockHandle {
            val isHeld: Boolean
            fun release()
        }

        internal fun shouldReleaseWakeLockOnDisconnect(
            isCarSessionActive: Boolean,
            isPhoneUiForeground: Boolean
        ): Boolean = !isCarSessionActive && !isPhoneUiForeground

        internal fun releaseWakeLockSafely(wakeLock: WakeLockHandle?): Boolean {
            if (wakeLock == null || !wakeLock.isHeld) return false
            return runCatching {
                wakeLock.release()
                true
            }.getOrDefault(false)
        }

        internal fun releaseWakeLockOnDisconnectIfNeeded(
            wakeLock: WakeLockHandle?,
            isCarSessionActive: Boolean,
            isPhoneUiForeground: Boolean
        ): Boolean {
            if (!shouldReleaseWakeLockOnDisconnect(isCarSessionActive, isPhoneUiForeground)) return false
            return releaseWakeLockSafely(wakeLock)
        }

        @Volatile
        internal var activeWakeLockHandle: WakeLockHandle? = null

        /**
         * Watchdog re-registration policy:
         * - During active turn-by-turn navigation (`minDistanceM = 0f`), 1Hz fixes are expected so
         *   a >4s silence indicates a real provider stall (e.g., MagicOS FUSED stall).
         * - In free-drive with [GpsThrottle.STATIONARY] (`minDistanceM >= 5f`), silence while
         *   parked or stopped at a red light is expected — never tear down and re-register GNSS.
         * - In free-drive with [GpsThrottle.MOVING] (`minDistanceM > 0f`), wait [WATCHDOG_FREE_DRIVE_MOVING_STALE_MS]
         *   before resetting so brief traffic-light stops do not thrash GNSS.
         */
        internal fun shouldWatchdogReregisterLocation(
            isCarSessionActive: Boolean,
            isNavigating: Boolean,
            currentProfile: GpsThrottle.Profile,
            staleMs: Long,
            hasPriorValidFix: Boolean = true
        ): Boolean {
            if (!isCarSessionActive && !isNavigating) return false
            if (isCarSessionActive && !hasPriorValidFix) return staleMs > WATCHDOG_STALE_MS
            if (isNavigating) return staleMs > WATCHDOG_STALE_MS
            if (currentProfile.minDistanceM >= GpsThrottle.STATIONARY.minDistanceM) return false
            val thresholdMs = if (currentProfile.minDistanceM > 0f) {
                WATCHDOG_FREE_DRIVE_MOVING_STALE_MS
            } else {
                WATCHDOG_STALE_MS
            }
            return staleMs > thresholdMs
        }

        /**
         * Returns true when active navigation was left running in the user's pocket (AA disconnected
         * and Phone UI not visible) and the device has been stationary for at least [timeoutMs].
         */
        internal fun shouldAutoStopPocketNavigation(
            isCarSessionActive: Boolean,
            isPhoneUiForeground: Boolean,
            isNavigating: Boolean,
            isSimulating: Boolean,
            stationaryInPocketMs: Long,
            timeoutMs: Long = POCKET_AUTO_STOP_MS
        ): Boolean {
            if (isCarSessionActive || isPhoneUiForeground || !isNavigating || isSimulating) return false
            return stationaryInPocketMs >= timeoutMs
        }

        /**
         * Service stays alive whenever Android Auto is connected (even in free-drive/cruising)
         * OR active turn-by-turn navigation is running.
         */
        fun shouldStayRunning(isCarSessionActive: Boolean, mode: com.sahl.maps.data.NavMode?): Boolean {
            return isCarSessionActive || mode == com.sahl.maps.data.NavMode.NAVIGATING
        }

        fun onCarSessionConnected(context: Context): Boolean =
            onCarSessionConnected(context, DEFAULT_SESSION_ID, forceProviderSwitch = false, notifyOnFailure = true)

        fun onCarSessionConnected(
            context: Context,
            sessionId: String,
            forceProviderSwitch: Boolean = false,
            notifyOnFailure: Boolean = true
        ): Boolean {
            if (!canStartForegroundLocation(context)) {
                if (notifyOnFailure) postLocationErrorNotification(context)
                return false
            }
            activeCarSessionIds.add(sessionId)
            activeMainCarSessions.set(activeCarSessionIds.size)
            _carSessionActiveFlow.value = activeCarSessionIds.isNotEmpty()
            return try {
                val intent = Intent(context, NavigationService::class.java)
                    .setAction(ACTION_CAR_CONNECTED)
                    .putExtra(EXTRA_SESSION_ID, sessionId)
                    .putExtra(EXTRA_FORCE_PROVIDER_SWITCH, forceProviderSwitch)
                    .putExtra(EXTRA_SILENT_RETRY, !notifyOnFailure)
                ContextCompat.startForegroundService(context, intent)
                _backgroundLocationBlocked.value = false
                true
            } catch (_: SecurityException) {
                _backgroundLocationBlocked.value = true
                if (notifyOnFailure) postLocationErrorNotification(context)
                false
            } catch (_: IllegalStateException) {
                _backgroundLocationBlocked.value = !hasBackgroundLocationPermission(context)
                if (notifyOnFailure) postLocationErrorNotification(context)
                false
            } catch (_: RuntimeException) {
                _backgroundLocationBlocked.value = !hasBackgroundLocationPermission(context)
                if (notifyOnFailure) postLocationErrorNotification(context)
                false
            }
        }

        /**
         * Called when the phone app enters foreground or permission is granted so a waiting
         * Android Auto session resumes live GPS and foreground service automatically.
         */
        fun resumeIfCarSessionPending(context: Context): Boolean {
            if (!carSessionActive) return false
            if (serviceRunning && !_backgroundLocationBlocked.value) return true
            if (!canStartForegroundLocation(context)) return false
            return onCarSessionConnected(context)
        }

        fun clearBackgroundLocationBlockedIfGranted(context: Context) {
            if (hasBackgroundLocationPermission(context)) {
                _backgroundLocationBlocked.value = false
            }
        }

        fun onCarSessionDisconnected(context: Context, currentMode: com.sahl.maps.data.NavMode? = null) =
            onCarSessionDisconnected(context, DEFAULT_SESSION_ID, currentMode)

        fun onCarSessionDisconnected(
            context: Context,
            sessionId: String,
            currentMode: com.sahl.maps.data.NavMode? = null
        ) {
            activeCarSessionIds.remove(sessionId)
            activeMainCarSessions.set(activeCarSessionIds.size)
            val remaining = activeCarSessionIds.isNotEmpty() || activeMainCarSessions.get() > 0
            _carSessionActiveFlow.value = remaining
            if (releaseWakeLockOnDisconnectIfNeeded(
                    wakeLock = activeWakeLockHandle,
                    isCarSessionActive = remaining,
                    isPhoneUiForeground = phoneUiForeground
                )
            ) {
                activeWakeLockHandle = null
            }
            if (!shouldStayRunning(remaining, currentMode)) {
                _backgroundLocationBlocked.value = false
                stop(context)
            }
        }

        fun stopIfIdle(context: Context, currentMode: com.sahl.maps.data.NavMode? = null) {
            if (!shouldStayRunning(carSessionActive, currentMode)) {
                stop(context)
            }
        }

        fun hasLocationPermission(context: Context): Boolean {
            val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            return hasFine || hasCoarse
        }

        fun hasBackgroundLocationPermission(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
            return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }

        fun canStartForegroundLocation(context: Context): Boolean {
            if (!hasLocationPermission(context)) return false
            val lm = context.getSystemService(LocationManager::class.java) ?: return false
            return runCatching {
                val locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    lm.isLocationEnabled
                } else {
                    false
                }
                val fusedEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)
                } else {
                    false
                }
                locationEnabled ||
                    fusedEnabled ||
                    lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }.getOrDefault(false)
        }

        private fun ensureChannel(context: Context) {
            runCatching {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notif_channel_nav),
                    NotificationManager.IMPORTANCE_LOW
                )
                context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
            }
        }

        internal fun buildCarFallbackNotification(context: Context): Notification {
            ensureChannel(context)
            val openIntent = runCatching {
                PendingIntent.getActivity(
                    context, 0,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }.getOrNull()
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_small)
                .setColor(GOLD)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentTitle(context.getString(R.string.notif_car_active_title))
                .setContentText(context.getString(R.string.notif_car_active_subtitle))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .apply {
                    if (openIntent != null) setContentIntent(openIntent)
                }
                .build()
        }

        internal fun onCarFallbackForegroundStarted() {
            _backgroundLocationBlocked.value = false
        }

        private fun buildErrorNotification(context: Context): Notification {
            val openIntent = runCatching {
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }.getOrNull()
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_small)
                .setColor(EMERALD)
                .setContentTitle(context.getString(R.string.notif_loc_error_title))
                .setContentText(context.getString(R.string.notif_loc_error_text))
                .setAutoCancel(true)
                .setOngoing(false)
                .apply {
                    if (openIntent != null) setContentIntent(openIntent)
                }
                .build()
        }

        private fun postLocationErrorNotification(context: Context) {
            ensureChannel(context)
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIF_ID, buildErrorNotification(context))
            }
        }

        fun start(context: Context): Boolean {
            if (!canStartForegroundLocation(context)) {
                postLocationErrorNotification(context)
                return false
            }
            return try {
                ContextCompat.startForegroundService(context, Intent(context, NavigationService::class.java))
                _backgroundLocationBlocked.value = false
                true
            } catch (_: SecurityException) {
                _backgroundLocationBlocked.value = true
                postLocationErrorNotification(context)
                false
            } catch (_: IllegalStateException) {
                _backgroundLocationBlocked.value = !hasBackgroundLocationPermission(context)
                postLocationErrorNotification(context)
                false
            } catch (_: RuntimeException) {
                postLocationErrorNotification(context)
                false
            }
        }

        fun stop(context: Context) {
            serviceRunning = false
            runCatching {
                context.stopService(Intent(context, NavigationService::class.java))
            }
        }
    }
}
