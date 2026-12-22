package com.sahl.maps.car

import android.graphics.Color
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
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.nav.IncidentAlertDeduplicator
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

    private var collectScope: CoroutineScope? = null
    private var currentState: NavState = app.navEngine.state.value
    private var lastTemplateKey: CarTemplateDeduplicator.Key? = null
    private var lastPushedPreviewRouteId: Long = -1L
    private var lastShownAlertSig: String? = null
    private var lastShownAlertId: Int? = null
    private val alertDeduplicator = IncidentAlertDeduplicator()
    private var lastShownError: String? = null
    private var lastBgLocBlocked: Boolean = false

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
                            invalidate()
                        }
                    }
                }
                s.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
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
                        // Ignore pure camera-distance bucket ticks for NavigationTemplate invalidation
                        // because cameras are rendered via AppManager.showAlert, not NavigationTemplate.
                        val key = CarTemplateDeduplicator.keyFor(st).copy(upcomingCameraDistBucket = null)
                        if (key != lastTemplateKey || (st.mode == NavMode.NAVIGATING && lastTemplateKey == null)) {
                            lastTemplateKey = key
                            invalidate()
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
                dismissActiveAlert()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
                dismissActiveAlert()
            }
        })
    }

    private fun dismissActiveAlert() {
        if (carContext.carAppApiLevel < 5) return
        lastShownAlertId?.let { id ->
            runCatching { carContext.getCarService(AppManager::class.java).dismissAlert(id) }
        }
        lastShownAlertId = null
        lastShownAlertSig = null
    }

    private val mapActionStrip: ActionStrip by lazy {
        ActionStrip.Builder()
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
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_recenter))
                    .setOnClickListener {
                        if (currentState.mode == NavMode.NAVIGATING) {
                            mapRenderer.toggleOverviewMode()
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
            builder.setMapActionStrip(mapActionStrip)
            builder.setPanModeListener { inPanMode -> mapRenderer.setPanMode(inPanMode) }
        }

        if (st.mode == NavMode.NAVIGATING || st.mode == NavMode.PREVIEW) {
            val fallbackCue = st.currentStep?.street?.takeIf { it.isNotBlank() }
                ?: carContext.getString(R.string.car_navigate_title)
            builder.setNavigationInfo(
                buildRoutingInfo(st, fallbackCue, carContext)
            )
            val tripHint = if (carContext.carAppApiLevel >= 5 && app.prefs.prayerEtaEnabled && st.route != null) {
                Formatters.formatPrayerHint(carContext, st.route.destination.point, st.remainingTimeSeconds)
            } else null
            builder.setDestinationTravelEstimate(CarNavModelMapper.buildDestinationEstimate(st, tripText = tripHint))
        } else if (st.mode == NavMode.ARRIVED) {
            val destName = st.tripSummary?.destinationName ?: st.route?.destination?.name.orEmpty()
            val stats = st.tripSummary?.let { s ->
                "${Formatters.formatDistance(carContext, s.distanceMeters)} · ${Formatters.formatDuration(carContext, s.elapsedSeconds)}"
            }.orEmpty()
            val msgText = buildString {
                if (destName.isNotBlank()) append(destName)
                if (stats.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(stats)
                }
                if (!st.isSimulating) {
                    if (isNotEmpty()) append("\n")
                    append(carContext.getString(R.string.parked_car_saved_short))
                }
            }
            val msgInfo = MessageInfo.Builder(carContext.getString(R.string.car_arrived_title))
                .apply {
                    if (msgText.isNotBlank()) setText(msgText)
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
        }

        return builder.build()
    }

    private fun syncActiveAlert(st: NavState) {
        if (carContext.carAppApiLevel < 5) return
        val appMgr = carContext.getCarService(AppManager::class.java)
        val allowAlert = st.mode == NavMode.NAVIGATING || (st.mode == NavMode.EXPLORE && st.upcomingCamera != null)
        if (!allowAlert) {
            lastShownAlertId?.let { id -> runCatching { appMgr.dismissAlert(id) } }
            lastShownAlertId = null
            lastShownAlertSig = null
            if (st.mode == NavMode.EXPLORE || st.mode == NavMode.ARRIVED) {
                alertDeduplicator.resetTrip()
            }
            return
        }

        val jamAhead = if (st.mode == NavMode.NAVIGATING) {
            TrafficAheadPolicy.findJamAhead(st.route, st.traversedPointIndex)
        } else null
        val (sig, alert) = when {
            st.fasterRoute != null && st.mode == NavMode.NAVIGATING ->
                "faster:${st.routeId}:${st.fasterRoute.savedSeconds}" to buildActiveAlert(st)
            st.upcomingCamera != null -> {
                val sig = cameraAlertSignature(st.upcomingCamera.id)
                if (shouldShowCameraAlert(st.upcomingCamera.id, lastShownAlertSig)) {
                    sig to buildActiveAlert(st)
                } else {
                    sig to null
                }
            }
            st.upcomingReport != null && st.mode == NavMode.NAVIGATING -> {
                val rep = st.upcomingReport
                val sig = "rep:${st.routeId}:${rep.id}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowReport(rep.id, rep.point.lat, rep.point.lon, rep.kind.name, st.routeId)) {
                    sig to buildActiveAlert(st)
                } else {
                    null to null
                }
            }
            jamAhead != null && st.mode == NavMode.NAVIGATING -> {
                val jamPt = st.route?.points?.getOrNull(jamAhead.startPointIndex)
                val sig = "jam:${st.routeId}:${jamAhead.startPointIndex}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowJam(
                        routeId = st.routeId,
                        startPointIndex = jamAhead.startPointIndex,
                        lat = jamPt?.lat ?: Double.NaN,
                        lon = jamPt?.lon ?: Double.NaN
                    )
                ) {
                    sig to buildJamAlert(jamAhead)
                } else {
                    null to null
                }
            }
            st.upcomingIncident != null && st.mode == NavMode.NAVIGATING -> {
                val inc = st.upcomingIncident
                val sig = "inc:${st.routeId}:${inc.id}"
                if (sig == lastShownAlertSig) {
                    sig to null
                } else if (alertDeduplicator.shouldShowIncident(inc.id, inc.point.lat, inc.point.lon, inc.kind.name, st.routeId)) {
                    sig to buildActiveAlert(st)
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
        } else if (alert != null && sig != lastShownAlertSig) {
            lastShownAlertSig = sig
            lastShownAlertId = alert.id
            runCatching { appMgr.showAlert(alert) }
        }
    }

    private fun buildMainActionStrip(st: NavState): ActionStrip {
        val builder = ActionStrip.Builder()
        when (st.mode) {
            NavMode.NAVIGATING -> {
                val voiceIconRes = if (st.voiceMuted) R.drawable.ic_voice_off else R.drawable.ic_voice
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, voiceIconRes))
                        .setOnClickListener { app.navEngine.toggleVoiceMute() }
                        .build()
                )
                // Always keep Add Stop accessible during active navigation (never hidden by alternatives)
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_add_stop))
                        .setOnClickListener {
                            screenManager.push(CarQuickStopsScreen(carContext, app, asWaypoint = true))
                        }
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
                            .setIcon(CarIconCache.get(carContext, R.drawable.ic_report))
                            .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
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
                        .setOnClickListener { app.navEngine.startNavigation() }
                        .build()
                )
            }
            NavMode.ARRIVED -> {
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.find_parking))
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
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_close))
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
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
                        .setOnClickListener {
                            val saved = buildList<com.sahl.maps.data.PlaceResult> {
                                val seen = mutableSetOf<String>()
                                app.savedPlaces.home?.let { if (seen.add(it.id)) add(it) }
                                app.savedPlaces.work?.let { if (seen.add(it.id)) add(it) }
                                app.savedPlaces.getFavorites().forEach { if (seen.add(it.id)) add(it) }
                                app.savedPlaces.getRecents().forEach { if (seen.add(it.id)) add(it) }
                            }
                            screenManager.push(
                                CarPlaceListScreen(
                                    carContext = carContext,
                                    app = app,
                                    title = carContext.getString(R.string.car_favorites_label),
                                    staticPlaces = saved,
                                    asWaypointStop = false
                                )
                            )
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
        st.fasterRoute?.let { faster ->
            val savedMin = (faster.savedSeconds / 60).coerceAtLeast(1)
            return Alert.Builder(
                ALERT_ID_FASTER_ROUTE,
                CarText.create(carContext.getString(R.string.faster_route_saved_fmt, savedMin)),
                15_000L
            )
                .setSubtitle(CarText.create(carContext.getString(R.string.faster_route_title)))
                .setIcon(CarIconCache.get(carContext, R.drawable.ic_traffic))
                .addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.faster_route_switch))
                        .setBackgroundColor(CarIconCache.EMERALD_ACCENT)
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
                        lastShownAlertId = null
                        lastShownAlertSig = null
                        app.navEngine.dismissFasterRoute()
                    }
                    override fun onDismiss() {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                        app.navEngine.dismissFasterRoute()
                    }
                })
                .build()
        }

        st.upcomingCamera?.let { cam ->
            val dist = st.distanceToUpcomingCameraMeters ?: 0
            val title = carContext.getString(
                R.string.camera_ahead_banner_fmt,
                app.navEngine.cameraTypeLabel(cam.type),
                dist
            )
            return Alert.Builder(
                ALERT_ID_CAMERA,
                CarText.create(title),
                60_000L
            )
                .setIcon(CarIconCache.get(carContext, R.drawable.ic_speed_camera))
                .setCallback(object : AlertCallback {
                    override fun onCancel(reason: Int) {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                    override fun onDismiss() {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                })
                .build()
        }

        st.upcomingReport?.let { rep ->
            val dist = st.distanceToUpcomingReportMeters ?: 0
            val title = carContext.getString(R.string.report_banner_fmt, app.navEngine.hazardLabel(rep.kind), dist)
            return Alert.Builder(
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
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                    override fun onDismiss() {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                })
                .build()
        }

        st.upcomingIncident?.let { inc ->
            return Alert.Builder(
                ALERT_ID_INCIDENT,
                CarText.create(inc.description.ifBlank { carContext.getString(R.string.hazard_road) }),
                IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS
            )
                .setIcon(CarIconCache.get(carContext, R.drawable.ic_warning))
                .setCallback(object : AlertCallback {
                    override fun onCancel(reason: Int) {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                    override fun onDismiss() {
                        lastShownAlertId = null
                        lastShownAlertSig = null
                    }
                })
                .build()
        }

        return null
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
                    lastShownAlertId = null
                    lastShownAlertSig = null
                }
                override fun onDismiss() {
                    lastShownAlertId = null
                    lastShownAlertSig = null
                }
            })
            .build()
    }

    internal companion object {
        internal fun shouldShowAltRouteActionInNav(st: NavState): Boolean =
            st.mode == NavMode.NAVIGATING && st.alternatives.size > 1

        /**
         * Stable per-camera alert signature (independent of countdown distance buckets) so
         * Android Auto shows each approaching camera alert once without re-chiming every 20m/50m.
         */
        internal fun cameraAlertSignature(cameraId: String): String = "cam:$cameraId"

        internal fun shouldShowCameraAlert(cameraId: String, lastShownSig: String?): Boolean =
            cameraAlertSignature(cameraId) != lastShownSig

        private const val ALERT_ID_FASTER_ROUTE = 101
        private const val ALERT_ID_REPORT = 102
        private const val ALERT_ID_INCIDENT = 103
        private const val ALERT_ID_CAMERA = 104
        private const val ALERT_ID_JAM = 105

        internal fun buildRoutingInfo(
            st: NavState,
            fallbackTitle: String,
            context: CarContext? = null
        ): RoutingInfo {
            if (st.isRerouting) {
                return RoutingInfo.Builder().setLoading(true).build()
            }
            val carStep = CarNavModelMapper.buildCarStep(
                fallbackTitle,
                st.currentStep,
                context,
                distanceToStepMeters = st.distanceToNextStepMeters
            )
            val dist = CarNavModelMapper.toCarDistance(st.distanceToNextStepMeters)
            val infoBuilder = RoutingInfo.Builder()
                .setCurrentStep(carStep, dist)

            if (CarNavModelMapper.shouldIncludeNextStep(st.currentStep, st.nextStep, st.speedKmh)) {
                st.nextStep?.let { next ->
                    infoBuilder.setNextStep(CarNavModelMapper.buildCarStep(fallbackTitle, next, context))
                }
            }
            return infoBuilder.build()
        }
    }
}
