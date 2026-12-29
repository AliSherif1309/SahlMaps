package com.sahl.maps.car

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.nav.CameraAlertEngine
import com.sahl.maps.nav.IncidentAlertDeduplicator
import com.sahl.maps.nav.NavAlertPriorityQueue
import com.sahl.maps.nav.TrafficAheadPolicy
import com.sahl.maps.ui.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Primary Android Auto screen using [NavigationTemplate]:
 * - Deduplicated template invalidation (zero GPS-jitter stutter)
 * - Deep Emerald maneuver banner with live turn-by-turn steps + Lane Guidance
 * - Waze-style Alert banners (Faster Route, Road Reports, Traffic Incidents) on API >= 5
 * - Live traffic-colored ETA & Coolwalk integration
 * - Car-safe ActionStrip (max 4) & MapActionStrip (PAN, Zoom+, Zoom-, Recenter)
 */
class CarNavigationScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val mapRenderer: CarMapSurfaceRenderer
) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var collectScope: CoroutineScope? = null
    private var currentState: NavState = app.navEngine.state.value
    private var lastTemplateKey: CarTemplateDeduplicator.Key? = null
    private var lastInvalidatedCameraDistBucket: Int? = null
    private var lastCameraInvalidateMs: Long = 0L
    private var lastPushedPreviewRouteId: Long = -1L
    internal var lastShownAlertSig: String? = null
    internal var lastShownAlertId: Int? = null
    internal var lastShownCameraId: String? = null
    internal var lastCameraAlertUpdateMs: Long = 0L
    private var deferredInvalidateRunnable: Runnable? = null
    private var pendingTemplateKey: CarTemplateDeduplicator.Key? = null
    private var pendingCameraDistBucket: Int? = null
    private val alertDeduplicator = IncidentAlertDeduplicator()
    private var carDhikrVisible = false
    private var lastShownError: String? = null
    private var lastBgLocBlocked: Boolean = false

    private fun safeInvalidate() {
        val runInvalidate = {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                invalidate()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runInvalidate()
        } else {
            mainHandler.post(runInvalidate)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = s
                s.launch {
                    com.sahl.maps.nav.NavigationService.backgroundLocationBlockedFlow.collectLatest { blocked ->
                        if (blocked != lastBgLocBlocked) {
                            lastBgLocBlocked = blocked
                            safeInvalidate()
                        }
                    }
                }
                s.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
                        if (st.mode != NavMode.NAVIGATING) app.gentleRemembrancePolicy.onNavigationEnded()
                        val heavyAhead = st.route?.trafficSections?.any { section ->
                            section.endPointIndex > st.traversedPointIndex &&
                                section.level == com.sahl.maps.data.CongestionLevel.HEAVY
                        } == true
                        val nextDhikrVisible = app.gentleRemembrancePolicy.updateDhikr(
                            activeNavigation = st.mode == NavMode.NAVIGATING && app.prefs.gentleRemembranceEnabled,
                            isSimulating = st.isSimulating,
                            speedKmh = st.speedKmh,
                            confirmedHeavyTraffic = heavyAhead,
                            nowMs = SystemClock.elapsedRealtime()
                        )
                        if (nextDhikrVisible != carDhikrVisible) {
                            carDhikrVisible = nextDhikrVisible
                            safeInvalidate()
                        }
                        // Guard against stack explosion when selecting alternative routes on CarRoutePreviewScreen
                        if (st.mode == NavMode.PREVIEW &&
                            st.alternatives.size > 1 &&
                            st.routeId != lastPushedPreviewRouteId &&
                            screenManager.top !is CarRoutePreviewScreen
                        ) {
                            lastPushedPreviewRouteId = st.routeId
                            screenManager.push(CarRoutePreviewScreen(carContext, app))
                        } else if (st.mode != NavMode.PREVIEW) {
                            lastPushedPreviewRouteId = -1L
                        }
                        if (!st.errorMessage.isNullOrBlank() && st.errorMessage != lastShownError) {
                            lastShownError = st.errorMessage
                            CarToast.makeText(carContext, st.errorMessage, CarToast.LENGTH_LONG).show()
                        } else if (st.errorMessage.isNullOrBlank()) {
                            lastShownError = null
                        }
                        syncActiveAlert(st)
                        val fullKey = CarTemplateDeduplicator.keyFor(st)
                        val nonCamKey = fullKey.copy(upcomingCameraDistBucket = null)
                        val nowElapsedMs = SystemClock.elapsedRealtime()
                        val nonCamChanged = nonCamKey != lastTemplateKey ||
                            (st.mode == NavMode.NAVIGATING && lastTemplateKey == null)
                        val prevKey = lastTemplateKey
                        val urgentChange = isUrgentTemplateChange(prevKey, nonCamKey)
                        val camStepDue = shouldInvalidateForCameraCountdown(
                            prevBucket = lastInvalidatedCameraDistBucket,
                            nextBucket = fullKey.upcomingCameraDistBucket,
                            nowElapsedMs = nowElapsedMs,
                            lastInvalidateElapsedMs = lastCameraInvalidateMs
                        )
                        val elapsedSinceLast = nowElapsedMs - lastCameraInvalidateMs
                        if ((nonCamChanged && (urgentChange || elapsedSinceLast >= 1_000L)) || camStepDue) {
                            cancelDeferredInvalidate()
                            lastTemplateKey = nonCamKey
                            lastCameraInvalidateMs = nowElapsedMs
                            if (fullKey.upcomingCameraDistBucket != lastInvalidatedCameraDistBucket) {
                                lastInvalidatedCameraDistBucket = fullKey.upcomingCameraDistBucket
                            }
                            safeInvalidate()
                        } else if (nonCamChanged || fullKey.upcomingCameraDistBucket != lastInvalidatedCameraDistBucket) {
                            pendingTemplateKey = nonCamKey
                            pendingCameraDistBucket = fullKey.upcomingCameraDistBucket
                            if (deferredInvalidateRunnable == null) {
                                val delayMs = (1_000L - elapsedSinceLast).coerceIn(50L, 1_000L)
                                val r = Runnable {
                                    deferredInvalidateRunnable = null
                                    val pKey = pendingTemplateKey
                                    val pCam = pendingCameraDistBucket
                                    pendingTemplateKey = null
                                    pendingCameraDistBucket = null
                                    if (pKey != null) {
                                        lastTemplateKey = pKey
                                        lastCameraInvalidateMs = SystemClock.elapsedRealtime()
                                        if (pCam != lastInvalidatedCameraDistBucket) {
                                            lastInvalidatedCameraDistBucket = pCam
                                        }
                                        safeInvalidate()
                                    }
                                }
                                deferredInvalidateRunnable = r
                                mainHandler.postDelayed(r, delayMs)
                            }
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                cancelDeferredInvalidate()
                collectScope?.cancel()
                collectScope = null
                dismissActiveAlert()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                cancelDeferredInvalidate()
                collectScope?.cancel()
                collectScope = null
                dismissActiveAlert()
            }
        })
    }

    private fun cancelDeferredInvalidate() {
        deferredInvalidateRunnable?.let { mainHandler.removeCallbacks(it) }
        deferredInvalidateRunnable = null
        pendingTemplateKey = null
        pendingCameraDistBucket = null
    }

    private fun dismissActiveAlert() {
        if (carContext.carAppApiLevel < 5) return
        lastShownAlertId?.let { id ->
            runCatching { carContext.getCarService(AppManager::class.java).dismissAlert(id) }
        }
        lastShownAlertId = null
        lastShownAlertSig = null
        lastShownCameraId = null
        lastCameraAlertUpdateMs = 0L
    }

    private fun buildMapActionStrip(st: NavState): ActionStrip {
        val showOverviewToggle = (st.mode == NavMode.NAVIGATING || st.mode == NavMode.PREVIEW) && st.route != null
        val isOverview = showOverviewToggle && mapRenderer.isOverviewModeActive
        val fourthIcon = if (showOverviewToggle && !isOverview) R.drawable.ic_overview else R.drawable.ic_recenter
        return ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_zoom_in))
                    .setOnClickListener { mapRenderer.zoomBy(1.0) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_zoom_out))
                    .setOnClickListener { mapRenderer.zoomBy(-1.0) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, fourthIcon))
                    .setOnClickListener {
                        if (showOverviewToggle) {
                            mapRenderer.toggleOverviewMode()
                            safeInvalidate()
                        } else {
                            mapRenderer.recenter()
                        }
                    }
                    .build()
            )
            .build()
    }

    override fun onGetTemplate(): Template {
        val st = currentState
        val actionStrip = buildMainActionStrip(st)

        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(CarIconCache.EMERALD_BG)
            .setActionStrip(actionStrip)

        // Car App API 2 guards for setMapActionStrip / Action.PAN / setPanModeListener
        if (carContext.carAppApiLevel >= 2) {
            builder.setMapActionStrip(buildMapActionStrip(st))
            builder.setPanModeListener { inPanMode -> mapRenderer.setPanMode(inPanMode) }
        }

        if (st.mode == NavMode.NAVIGATING || st.mode == NavMode.PREVIEW) {
            val fallbackCue = st.currentStep?.street?.takeIf { it.isNotBlank() }
                ?: carContext.getString(R.string.car_navigate_title)
            builder.setNavigationInfo(
                buildRoutingInfo(st, fallbackCue, carContext)
            )
            val prayerHint = if (carContext.carAppApiLevel >= 5 && app.prefs.prayerEtaEnabled && st.route != null) {
                Formatters.formatPrayerHint(carContext, st.route.destination.point, st.remainingTimeSeconds)
            } else null
            val tripHintText = listOf(
                prayerHint,
                if (app.prefs.gentleRemembranceEnabled && carDhikrVisible) carContext.getString(R.string.remembrance_dhikr) else null
            ).filterNot { it.isNullOrBlank() }.joinToString(" · ")
            val tripHint = tripHintText.takeIf { it.isNotBlank() }
            val estimateCtx = if (carContext.carAppApiLevel >= 5) carContext else null
            builder.setDestinationTravelEstimate(
                CarNavModelMapper.buildDestinationEstimate(st, tripText = tripHint, context = estimateCtx)
            )
        } else if (st.mode == NavMode.ARRIVED) {
            val arrival = buildArrivalCardContent(carContext, st, app.savedPlaces)
            val msgInfo = MessageInfo.Builder(arrival.title)
                .apply {
                    if (arrival.text.isNotBlank()) setText(arrival.text)
                    setImage(CarIconCache.get(carContext, R.drawable.ic_maneuver_arrive))
                }
                .build()
            builder.setNavigationInfo(msgInfo)
        } else if (com.sahl.maps.nav.NavigationService.backgroundLocationBlockedFlow.value &&
            !com.sahl.maps.nav.NavigationService.hasBackgroundLocationPermission(carContext)
        ) {
            val msgInfo = MessageInfo.Builder(carContext.getString(R.string.bg_loc_banner_title))
                .setText(carContext.getString(R.string.aa_bg_loc_needed_msg))
                .setImage(CarIconCache.get(carContext, R.drawable.ic_warning))
                .build()
            builder.setNavigationInfo(msgInfo)
        } else {
            buildExploreShortcutMessage(st)?.let { msgInfo ->
                builder.setNavigationInfo(msgInfo)
            }
        }

        return builder.build()
    }

    private fun syncActiveAlert(st: NavState) {
        if (carContext.carAppApiLevel < 5) return
        val appMgr = carContext.getCarService(AppManager::class.java)
        val allowAlert = st.mode == NavMode.NAVIGATING ||
            (st.mode == NavMode.EXPLORE && (st.upcomingCamera != null || st.upcomingSpeedBump != null))
        if (!allowAlert) {
            lastShownAlertId?.let { id -> runCatching { appMgr.dismissAlert(id) } }
            lastShownAlertId = null
            lastShownAlertSig = null
            lastShownCameraId = null
            lastCameraAlertUpdateMs = 0L
            if (st.mode == NavMode.EXPLORE || st.mode == NavMode.ARRIVED) {
                alertDeduplicator.resetTrip()
            }
            return
        }

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val jamAhead = if (st.mode == NavMode.NAVIGATING) {
            TrafficAheadPolicy.findJamAhead(st.route, st.traversedPointIndex)
        } else null
        val activeSlot = NavAlertPriorityQueue.selectActiveSlot(
            hasCamera = st.upcomingCamera != null,
            hasReport = st.upcomingReport != null && st.mode == NavMode.NAVIGATING,
            hasIncident = st.upcomingIncident != null && st.mode == NavMode.NAVIGATING,
            hasFasterRoute = st.fasterRoute != null && st.mode == NavMode.NAVIGATING,
            hasSpeedBump = st.upcomingSpeedBump != null && app.prefs.speedBumpsEnabled,
            hasJamAhead = jamAhead != null && st.mode == NavMode.NAVIGATING
        )
        var isCameraUpdate = false
        val (sig, alert) = when (activeSlot) {
            NavAlertPriorityQueue.AlertSlot.CAMERA -> {
                val cam = st.upcomingCamera!!
                val steppedDist = CameraAlertEngine.stepDistanceMeters(st.distanceToUpcomingCameraMeters ?: 0)
                val sig = cameraAlertSignature(cam.id, steppedDist)
                if (shouldUpdateCameraAlert(
                        cameraId = cam.id,
                        steppedDistanceMeters = steppedDist,
                        lastShownSig = lastShownAlertSig,
                        lastShownCameraId = lastShownCameraId,
                        nowElapsedMs = nowElapsedMs,
                        lastUpdateElapsedMs = lastCameraAlertUpdateMs
                    )
                ) {
                    isCameraUpdate = true
                    sig to runCatching { buildActiveAlert(st) }.getOrNull()
                } else {
                    (lastShownAlertSig ?: sig) to null
                }
            }
            NavAlertPriorityQueue.AlertSlot.REPORT -> {
                val rep = st.upcomingReport!!
                val sig = "rep:${st.routeId}:${rep.id}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowReport(rep.id, rep.point.lat, rep.point.lon, rep.kind.name, st.routeId)) {
                    sig to runCatching { buildActiveAlert(st) }.getOrNull()
                } else {
                    null to null
                }
            }
            NavAlertPriorityQueue.AlertSlot.INCIDENT -> {
                val inc = st.upcomingIncident!!
                val sig = "inc:${st.routeId}:${inc.id}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowIncident(inc.id, inc.point.lat, inc.point.lon, inc.kind.name, st.routeId)) {
                    sig to runCatching { buildActiveAlert(st) }.getOrNull()
                } else {
                    null to null
                }
            }
            NavAlertPriorityQueue.AlertSlot.FASTER_ROUTE -> {
                val faster = st.fasterRoute!!
                "faster:${st.routeId}:${faster.savedSeconds}" to buildActiveAlert(st)
            }
            NavAlertPriorityQueue.AlertSlot.SPEED_BUMP -> {
                val bump = st.upcomingSpeedBump!!
                val dist = st.distanceToUpcomingSpeedBumpMeters ?: 0
                val keyLat = (bump.lat * 10000).toInt()
                val keyLon = (bump.lon * 10000).toInt()
                val sig = "bump:$keyLat,$keyLon"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowReport(sig, bump.lat, bump.lon, "SPEED_BUMP", st.routeId)) {
                    sig to runCatching { buildSpeedBumpAlert(dist) }.getOrNull()
                } else {
                    null to null
                }
            }
            NavAlertPriorityQueue.AlertSlot.JAM_AHEAD -> {
                val jam = jamAhead!!
                val jamPt = st.route?.points?.getOrNull(jam.startPointIndex)
                val sig = "jam:${st.routeId}:${jam.startPointIndex}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowJam(
                        routeId = st.routeId,
                        startPointIndex = jam.startPointIndex,
                        lat = jamPt?.lat ?: Double.NaN,
                        lon = jamPt?.lon ?: Double.NaN
                    )
                ) {
                    sig to runCatching { buildJamAlert(jam) }.getOrNull()
                } else {
                    null to null
                }
            }
            else -> null to null
        }

        if (sig == null) {
            lastShownAlertId?.let { id -> runCatching { appMgr.dismissAlert(id) } }
            lastShownAlertId = null
            lastShownAlertSig = null
            lastShownCameraId = null
            lastCameraAlertUpdateMs = 0L
        } else if (alert != null && sig != lastShownAlertSig) {
            lastShownAlertSig = sig
            lastShownAlertId = alert.id
            if (isCameraUpdate && st.upcomingCamera != null) {
                lastShownCameraId = st.upcomingCamera.id
                lastCameraAlertUpdateMs = nowElapsedMs
            } else if (!isCameraUpdate) {
                lastShownCameraId = null
                lastCameraAlertUpdateMs = 0L
            }
            runCatching { appMgr.showAlert(alert) }
        }
    }

    private fun buildMainActionStrip(st: NavState): ActionStrip {
        val builder = ActionStrip.Builder()
        when (st.mode) {
            NavMode.NAVIGATING -> {
                val (voiceIconRes, voiceTint) = when (st.voiceMode) {
                    MapsPrefs.VoiceMode.ALL -> R.drawable.ic_voice to CarColor.DEFAULT
                    MapsPrefs.VoiceMode.ALERTS_ONLY -> R.drawable.ic_voice to CarColor.YELLOW
                    MapsPrefs.VoiceMode.MUTED -> R.drawable.ic_voice_off to CarColor.DEFAULT
                }
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, voiceIconRes, voiceTint))
                        .setOnClickListener {
                            val next = app.navEngine.cycleVoiceMode()
                            val labelRes = when (next) {
                                MapsPrefs.VoiceMode.ALL -> R.string.voice_mode_all
                                MapsPrefs.VoiceMode.ALERTS_ONLY -> R.string.voice_mode_alerts_only
                                MapsPrefs.VoiceMode.MUTED -> R.string.voice_mode_muted
                            }
                            CarToast.makeText(carContext, labelRes, CarToast.LENGTH_SHORT).show()
                        }
                        .build()
                )
                // Always keep Report Hazard accessible during active navigation (never displaced by alt-routes)
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_report))
                        .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
                        .build()
                )
                if (shouldShowAltRouteActionInNav(st)) {
                    builder.addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.car_routes_action))
                            .setOnClickListener { app.navEngine.cycleAlternativeRoute() }
                            .build()
                    )
                } else if (shouldShowMosqueOnRouteAction(st)) {
                    builder.addAction(
                        Action.Builder()
                            .setIcon(CarIconCache.get(carContext, R.drawable.ic_mosque))
                            .setTitle(carContext.getString(R.string.mosque_on_route_action))
                            .setOnClickListener { handleOneTapMosqueOnRoute() }
                            .build()
                    )
                } else {
                    builder.addAction(
                        Action.Builder()
                            .setIcon(CarIconCache.get(carContext, R.drawable.ic_add_stop))
                            .setOnClickListener {
                                screenManager.push(CarQuickStopsScreen(carContext, app, asWaypoint = true))
                            }
                            .build()
                    )
                }
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_close))
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
            }
            NavMode.PREVIEW -> {
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_search))
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext, app)) }
                        .build()
                )
                if (st.alternatives.size > 1) {
                    builder.addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.car_routes_action))
                            .setOnClickListener { screenManager.push(CarRoutePreviewScreen(carContext, app)) }
                            .build()
                    )
                } else {
                    builder.addAction(
                        Action.Builder()
                            .setIcon(CarIconCache.get(carContext, R.drawable.ic_traffic))
                            .setOnClickListener { toggleTrafficWithToast() }
                            .build()
                    )
                }
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_close))
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.start_navigation))
                        .setOnClickListener {
                            if (app.prefs.gentleRemembranceEnabled) {
                                CarToast.makeText(
                                    carContext,
                                    carContext.getString(R.string.remembrance_travel_dua),
                                    CarToast.LENGTH_LONG
                                ).show()
                            }
                            app.navEngine.startNavigation()
                        }
                        .build()
                )
            }
            NavMode.ARRIVED -> {
                val dest = st.route?.destination
                // Put Done/Close FIRST with title+icon so Android Auto NEVER clips or drops it.
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_action_done))
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_close))
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_pin))
                        .setOnClickListener {
                            val label = st.tripSummary?.destinationName
                                ?.takeIf { it.isNotBlank() }
                                ?: dest?.name.orEmpty()
                            app.navEngine.saveParkedCarHere(label)
                            CarToast.makeText(carContext, R.string.parked_car_saved_short, CarToast.LENGTH_SHORT).show()
                        }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_parking))
                        .setOnClickListener {
                            screenManager.push(
                                CarPlaceListScreen(
                                    carContext = carContext,
                                    app = app,
                                    title = carContext.getString(R.string.car_parking_label),
                                    categoryQuery = "parking"
                                )
                            )
                        }
                        .build()
                )
                if (dest != null && !isDestinationAlreadySaved(dest, app.savedPlaces)) {
                    builder.addAction(
                        Action.Builder()
                            .setIcon(CarIconCache.get(carContext, R.drawable.ic_star))
                            .setOnClickListener {
                                app.savedPlaces.saveOrUpdateFavorite(dest)
                                CarToast.makeText(carContext, R.string.saved_to_favorites, CarToast.LENGTH_SHORT).show()
                                safeInvalidate()
                            }
                            .build()
                    )
                }
            }
            NavMode.EXPLORE -> {
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_search_action))
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_search))
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_favorites_label))
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_star))
                        .setOnClickListener {
                            screenManager.push(CarFavoritesScreen(carContext, app))
                        }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_layers))
                        .setOnClickListener { screenManager.push(CarCategoriesScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_report))
                        .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
                        .build()
                )
            }
        }
        return builder.build()
    }

    private fun buildExploreShortcutMessage(st: NavState): MessageInfo? {
        val parked = app.savedPlaces.parkedCar
        if (parked != null) {
            val label = parked.address.ifBlank {
                parked.note.ifBlank { carContext.getString(R.string.car_parking_label) }
            }
            return MessageInfo.Builder(carContext.getString(R.string.car_saved_parking_action))
                .setText(label)
                .setImage(CarIconCache.get(carContext, R.drawable.ic_parking))
                .build()
        }
        val home = app.savedPlaces.home
        val work = app.savedPlaces.work
        if (home == null && work == null) return null

        val origin = if (st.hasLocationFix) st.displayLocation else null
        fun estMinutes(dest: com.sahl.maps.data.PlaceResult): Int? {
            if (origin == null) return null
            val dM = com.sahl.maps.nav.GeoMath.distanceMeters(origin, dest.point)
            if (!dM.isFinite() || dM < 50.0) return null
            return ((dM / 11.1) / 60.0).toInt().coerceAtLeast(1)
        }
        val parts = buildList {
            home?.let {
                val min = estMinutes(it)
                if (min != null) add(carContext.getString(R.string.car_commute_home_fmt, min))
                else add(carContext.getString(R.string.chip_home))
            }
            work?.let {
                val min = estMinutes(it)
                if (min != null) add(carContext.getString(R.string.car_commute_work_fmt, min))
                else add(carContext.getString(R.string.chip_work))
            }
        }
        return MessageInfo.Builder(carContext.getString(R.string.car_quick_commute_title))
            .setText(parts.joinToString(" · "))
            .setImage(CarIconCache.get(carContext, R.drawable.ic_home))
            .build()
    }

    private fun shouldShowMosqueOnRouteAction(st: NavState): Boolean {
        val dest = st.route?.destination?.point ?: return false
        return st.mode == NavMode.NAVIGATING &&
            app.prefs.prayerEtaEnabled &&
            Formatters.shouldOfferMosqueOnRoute(dest, st.remainingTimeSeconds)
    }

    private fun handleOneTapMosqueOnRoute() {
        val scope = collectScope ?: return
        CarToast.makeText(carContext, R.string.mosque_on_route_searching, CarToast.LENGTH_SHORT).show()
        scope.launch {
            val res = app.navEngine.addBestMosqueStopOnRoute()
            res.onSuccess { place ->
                CarToast.makeText(
                    carContext,
                    carContext.getString(R.string.mosque_stop_added_fmt, place.name),
                    CarToast.LENGTH_SHORT
                ).show()
            }.onFailure {
                CarToast.makeText(carContext, R.string.mosque_on_route_none, CarToast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleTrafficWithToast() {
        val on = app.navEngine.toggleTraffic()
        mapRenderer.refreshStyle()
        CarToast.makeText(
            carContext,
            if (on) R.string.traffic_on else R.string.traffic_off,
            CarToast.LENGTH_SHORT
        ).show()
    }

    @VisibleForTesting
    internal fun setStateForTest(state: NavState) {
        currentState = state
    }

    @VisibleForTesting
    internal fun buildActiveAlert(st: NavState): Alert? {
        val activeSlot = NavAlertPriorityQueue.selectActiveSlot(
            hasCamera = st.upcomingCamera != null,
            hasReport = st.upcomingReport != null,
            hasIncident = st.upcomingIncident != null,
            hasFasterRoute = st.fasterRoute != null
        )
        return when (activeSlot) {
            NavAlertPriorityQueue.AlertSlot.CAMERA -> {
                val cam = st.upcomingCamera ?: return null
                val steppedDist = CameraAlertEngine.stepDistanceMeters(st.distanceToUpcomingCameraMeters ?: 0)
                val verifiedLimit = com.sahl.maps.data.CameraStore.verifiedSpeedLimitKmh(cam)
                val title = carContext.getString(
                    R.string.camera_ahead_banner_fmt,
                    app.navEngine.cameraTypeLabel(cam.type),
                    steppedDist
                )
                val alertIcon = if (verifiedLimit != null) {
                    runCatching {
                        CarIcon.Builder(
                            IconCompat.createWithBitmap(
                                com.sahl.maps.ui.CameraIconRenderer.renderSpeedLimitSignIcon(verifiedLimit)
                            )
                        ).build()
                    }.getOrElse { CarIconCache.get(carContext, R.drawable.ic_speed_camera) }
                } else {
                    CarIconCache.get(carContext, R.drawable.ic_speed_camera)
                }
                Alert.Builder(
                    ALERT_ID_CAMERA,
                    CarText.create(title),
                    60_000L
                )
                    .setIcon(alertIcon)
                    .setCallback(object : AlertCallback {
                        override fun onCancel(reason: Int) {
                            clearAlertIfCurrent(ALERT_ID_CAMERA) {
                                lastShownCameraId = null
                                lastCameraAlertUpdateMs = 0L
                            }
                        }
                        override fun onDismiss() {
                            clearAlertIfCurrent(ALERT_ID_CAMERA) {
                                lastShownCameraId = null
                                lastCameraAlertUpdateMs = 0L
                            }
                        }
                    })
                    .build()
            }
            NavAlertPriorityQueue.AlertSlot.REPORT -> {
                val rep = st.upcomingReport ?: return null
                val dist = st.distanceToUpcomingReportMeters ?: 0
                val title = carContext.getString(R.string.report_banner_fmt, app.navEngine.hazardLabel(rep.kind), dist)
                Alert.Builder(
                    ALERT_ID_REPORT,
                    CarText.create(title),
                    IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS
                )
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_report))
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.report_still_there))
                            .setOnClickListener { app.navEngine.confirmUpcomingReport(rep.id) }
                            .build()
                    )
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.report_not_there))
                            .setOnClickListener { app.navEngine.dismissUpcomingReport(rep.id) }
                            .build()
                    )
                    .setCallback(object : AlertCallback {
                        override fun onCancel(reason: Int) {
                            clearAlertIfCurrent(ALERT_ID_REPORT)
                        }
                        override fun onDismiss() {
                            clearAlertIfCurrent(ALERT_ID_REPORT)
                        }
                    })
                    .build()
            }
            NavAlertPriorityQueue.AlertSlot.INCIDENT -> {
                val inc = st.upcomingIncident ?: return null
                Alert.Builder(
                    ALERT_ID_INCIDENT,
                    CarText.create(inc.description.ifBlank { carContext.getString(R.string.hazard_road) }),
                    IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS
                )
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_warning))
                    .setCallback(object : AlertCallback {
                        override fun onCancel(reason: Int) {
                            clearAlertIfCurrent(ALERT_ID_INCIDENT)
                        }
                        override fun onDismiss() {
                            clearAlertIfCurrent(ALERT_ID_INCIDENT)
                        }
                    })
                    .build()
            }
            NavAlertPriorityQueue.AlertSlot.FASTER_ROUTE -> {
                val faster = st.fasterRoute ?: return null
                val savedMin = (faster.savedSeconds / 60).coerceAtLeast(1)
                Alert.Builder(
                    ALERT_ID_FASTER_ROUTE,
                    CarText.create(carContext.getString(R.string.faster_route_saved_fmt, savedMin)),
                    15_000L
                )
                    .setSubtitle(CarText.create(carContext.getString(R.string.faster_route_title)))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_traffic))
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.faster_route_switch))
                            .setBackgroundColor(CarIconCache.sanitizeStandardColor(CarColor.GREEN))
                            .setOnClickListener { app.navEngine.acceptFasterRoute() }
                            .build()
                    )
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.faster_route_keep))
                            .setOnClickListener { app.navEngine.dismissFasterRoute() }
                            .build()
                    )
                    .setCallback(object : AlertCallback {
                        override fun onCancel(reason: Int) {
                            clearAlertIfCurrent(ALERT_ID_FASTER_ROUTE) {
                                app.navEngine.dismissFasterRoute()
                            }
                        }
                        override fun onDismiss() {
                            clearAlertIfCurrent(ALERT_ID_FASTER_ROUTE) {
                                app.navEngine.dismissFasterRoute()
                            }
                        }
                    })
                    .build()
            }
            else -> null
        }
    }

    @VisibleForTesting
    internal fun buildJamAlert(jam: TrafficAheadPolicy.JamAheadAlert): Alert {
        val isArabic = carContext.resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true) == true
        val title = TrafficAheadPolicy.formatJamAheadMessage(jam.distanceMeters, jam.delaySeconds, isArabic)
        return Alert.Builder(
            ALERT_ID_JAM,
            CarText.create(title),
            IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS
        )
            .setIcon(CarIconCache.get(carContext, R.drawable.ic_traffic))
            .setCallback(object : AlertCallback {
                override fun onCancel(reason: Int) {
                    clearAlertIfCurrent(ALERT_ID_JAM)
                }
                override fun onDismiss() {
                    clearAlertIfCurrent(ALERT_ID_JAM)
                }
            })
            .build()
    }

    @VisibleForTesting
    internal fun buildSpeedBumpAlert(distanceMeters: Int): Alert {
        val distLabel = Formatters.formatDistance(carContext, distanceMeters)
        val title = carContext.getString(R.string.speed_bump_ahead_fmt, distLabel)
        return Alert.Builder(
            ALERT_ID_SPEED_BUMP,
            CarText.create(title),
            5_000L
        )
            .setIcon(CarIconCache.get(carContext, R.drawable.ic_speed_bump))
            .setCallback(object : AlertCallback {
                override fun onCancel(reason: Int) {
                    clearAlertIfCurrent(ALERT_ID_SPEED_BUMP)
                }
                override fun onDismiss() {
                    clearAlertIfCurrent(ALERT_ID_SPEED_BUMP)
                }
            })
            .build()
    }

    private fun clearAlertIfCurrent(alertId: Int, onCleared: (() -> Unit)? = null) {
        if (lastShownAlertId == alertId) {
            lastShownAlertId = null
            lastShownAlertSig = null
            onCleared?.invoke()
        }
    }

    internal companion object {
        internal fun isUrgentTemplateChange(
            prevKey: CarTemplateDeduplicator.Key?,
            nextKey: CarTemplateDeduplicator.Key
        ): Boolean = prevKey == null ||
            nextKey.mode != prevKey.mode ||
            nextKey.routeId != prevKey.routeId ||
            nextKey.stepIndex != prevKey.stepIndex ||
            nextKey.isRerouting != prevKey.isRerouting ||
            nextKey.isCalculatingRoute != prevKey.isCalculatingRoute ||
            nextKey.voiceMode != prevKey.voiceMode ||
            nextKey.showTraffic != prevKey.showTraffic ||
            nextKey.alternativesCount != prevKey.alternativesCount ||
            nextKey.fasterRouteSavedSec != prevKey.fasterRouteSavedSec ||
            nextKey.upcomingCameraId != prevKey.upcomingCameraId ||
            nextKey.upcomingReportId != prevKey.upcomingReportId ||
            nextKey.upcomingIncidentId != prevKey.upcomingIncidentId ||
            nextKey.junctionSignVisible != prevKey.junctionSignVisible ||
            nextKey.lanesSignature != prevKey.lanesSignature ||
            nextKey.currentStepExitKey != prevKey.currentStepExitKey ||
            nextKey.arrivalSideCue != prevKey.arrivalSideCue
        internal fun shouldShowAltRouteActionInNav(st: NavState): Boolean =
            st.mode == NavMode.NAVIGATING && st.alternatives.size > 1

        internal const val CAMERA_COUNTDOWN_THROTTLE_MS = 1_000L

        /**
         * Live countdown signature combining camera ID and stepped remaining distance
         * (nearest 50m above 200m, nearest 10m below 200m) so Android Auto updates in place
         * as the vehicle approaches and clears cleanly once passed.
         */
        internal fun cameraAlertSignature(cameraId: String, steppedDistanceMeters: Int? = null): String =
            if (steppedDistanceMeters != null) "cam:$cameraId:$steppedDistanceMeters" else "cam:$cameraId"

        internal fun shouldShowCameraAlert(
            cameraId: String,
            lastShownSig: String?,
            steppedDistanceMeters: Int? = null
        ): Boolean = cameraAlertSignature(cameraId, steppedDistanceMeters) != lastShownSig

        internal fun shouldUpdateCameraAlert(
            cameraId: String,
            steppedDistanceMeters: Int,
            lastShownSig: String?,
            lastShownCameraId: String?,
            nowElapsedMs: Long,
            lastUpdateElapsedMs: Long,
            minIntervalMs: Long = CAMERA_COUNTDOWN_THROTTLE_MS
        ): Boolean {
            if (lastShownSig == null || lastShownCameraId != cameraId) return true
            if (cameraAlertSignature(cameraId, steppedDistanceMeters) == lastShownSig) return false
            return (nowElapsedMs - lastUpdateElapsedMs) >= minIntervalMs
        }

        internal fun shouldInvalidateForCameraCountdown(
            prevBucket: Int?,
            nextBucket: Int?,
            nowElapsedMs: Long,
            lastInvalidateElapsedMs: Long,
            minIntervalMs: Long = CAMERA_COUNTDOWN_THROTTLE_MS
        ): Boolean {
            if (prevBucket == nextBucket) return false
            if (prevBucket == null || nextBucket == null) return true
            return (nowElapsedMs - lastInvalidateElapsedMs) >= minIntervalMs
        }

        private const val ALERT_ID_FASTER_ROUTE = 101
        private const val ALERT_ID_REPORT = 102
        private const val ALERT_ID_INCIDENT = 103
        private const val ALERT_ID_CAMERA = 104
        private const val ALERT_ID_JAM = 105
        private const val ALERT_ID_SPEED_BUMP = 106

        internal data class ArrivalCardContent(
            val title: String,
            val text: String
        )

        internal fun isDestinationAlreadySaved(
            dest: com.sahl.maps.data.PlaceResult?,
            savedPlaces: com.sahl.maps.data.SavedPlacesStore?
        ): Boolean {
            if (dest == null || savedPlaces == null) return false
            if (savedPlaces.home?.let { com.sahl.maps.data.SavedPlacesStore.samePlace(dest, it) } == true) return true
            if (savedPlaces.work?.let { com.sahl.maps.data.SavedPlacesStore.samePlace(dest, it) } == true) return true
            return savedPlaces.isFavorite(dest)
        }

        internal fun buildArrivalCardContent(
            context: Context,
            st: NavState,
            savedPlaces: com.sahl.maps.data.SavedPlacesStore? = null
        ): ArrivalCardContent {
            val dest = st.route?.destination
            val rawName = (st.tripSummary?.destinationName?.takeIf { it.isNotBlank() } ?: dest?.name.orEmpty()).trim()
            val rawAddress = dest?.address.orEmpty().trim()

            val shortHeaderLabel: String? = when {
                dest != null && savedPlaces?.home?.let { com.sahl.maps.data.SavedPlacesStore.samePlace(dest, it) } == true ->
                    context.getString(R.string.chip_home)
                dest != null && savedPlaces?.work?.let { com.sahl.maps.data.SavedPlacesStore.samePlace(dest, it) } == true ->
                    context.getString(R.string.chip_work)
                !dest?.customName.isNullOrBlank() && dest!!.customName!!.trim().length <= 18 ->
                    dest.customName!!.trim()
                rawName.isNotEmpty() && rawName.length <= 18 && !rawName.contains(",") && !rawName.contains("،") ->
                    rawName
                else -> null
            }

            val title = if (shortHeaderLabel != null) {
                context.getString(R.string.car_arrived_header_fmt, shortHeaderLabel)
            } else {
                context.getString(R.string.car_arrived_header)
            }

            val distanceText = st.tripSummary?.let { Formatters.formatDistance(context, it.distanceMeters) }.orEmpty()

            val locationCandidate = when {
                rawAddress.isNotEmpty() && !rawAddress.equals(shortHeaderLabel, ignoreCase = true) ->
                    condenseArrivalAddress(rawAddress, maxChars = 24)
                rawName.isNotEmpty() && !rawName.equals(shortHeaderLabel, ignoreCase = true) ->
                    condenseArrivalAddress(rawName, maxChars = 24)
                else -> ""
            }

            // Keep the Arrived banner clean without stale trip/remaining minute suffixes (e.g. "· 5 min").
            val locationOrDistance = when {
                locationCandidate.isNotEmpty() -> locationCandidate
                distanceText.isNotEmpty() -> distanceText
                else -> ""
            }
            val sideCue = st.arrivalSideCue?.trim()?.takeIf { it.isNotEmpty() }
            val text = listOf(locationOrDistance, sideCue, context.getString(R.string.safe_arrival_subtitle))
                .filterNotNull()
                .filter { it.isNotBlank() }
                .joinToString(" · ")

            return ArrivalCardContent(title = title, text = text)
        }

        /**
         * Condenses an address or destination name cleanly at comma/word boundaries so Android Auto's
         * compact `MessageInfo` card never truncates mid-word (e.g. `Building 3, St 991, Zone 45, Doha`
         * -> `Building 3, St 991`).
         */
        internal fun condenseArrivalAddress(raw: String, maxChars: Int = 24): String {
            val clean = raw.trim().replace(Regex("""\s+"""), " ")
            if (clean.length <= maxChars) return clean

            val parts = clean.split(Regex("""[,،]""")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size > 1) {
                val sep = if (clean.contains("،")) "، " else ", "
                val joined = StringBuilder()
                for (part in parts) {
                    val candidate = if (joined.isEmpty()) part else "$joined$sep$part"
                    if (candidate.length <= maxChars) {
                        if (joined.isNotEmpty()) joined.append(sep)
                        joined.append(part)
                    } else {
                        break
                    }
                }
                if (joined.isNotEmpty()) return joined.toString()
            }

            val words = clean.split(" ")
            val built = StringBuilder()
            for (word in words) {
                val candidate = if (built.isEmpty()) word else "$built $word"
                if (candidate.length <= maxChars) {
                    if (built.isNotEmpty()) built.append(' ')
                    built.append(word)
                } else {
                    break
                }
            }
            return if (built.isNotEmpty()) built.toString() else clean.take(maxChars).trimEnd()
        }

        internal fun buildRoutingInfo(
            st: NavState,
            fallbackTitle: String,
            context: CarContext? = null
        ): RoutingInfo {
            if (st.isRerouting || st.isCalculatingRoute) {
                return RoutingInfo.Builder().setLoading(true).build()
            }
            val carStep = CarNavModelMapper.buildCarStep(
                fallbackTitle,
                st.currentStep,
                context,
                distanceToStepMeters = st.distanceToNextStepMeters,
                speedKmh = st.speedKmh,
                nextStep = st.nextStep,
                intermediateRoundaboutAhead = st.intermediateRoundaboutAhead
            )
            val dist = CarNavModelMapper.toCarDistance(st.distanceToNextStepMeters)
            val infoBuilder = RoutingInfo.Builder()
                .setCurrentStep(carStep, dist)

            if (CarNavModelMapper.shouldIncludeNextStep(st.currentStep, st.nextStep, st.speedKmh)) {
                st.nextStep?.let { next ->
                    infoBuilder.setNextStep(CarNavModelMapper.buildCarStep(fallbackTitle, next, context))
                }
            }

            // Attach Qatar-style overhead highway gantry signboard within ~800m of exits/ramps/forks;
            // automatically omitted once past the exit/fork.
            runCatching {
                CarJunctionSignRenderer.buildJunctionIcon(st, context)?.let { junctionIcon ->
                    infoBuilder.setJunctionImage(junctionIcon)
                }
            }
            return infoBuilder.build()
        }
    }
}
