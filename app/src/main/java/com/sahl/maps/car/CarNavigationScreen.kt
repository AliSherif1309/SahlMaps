package com.sahl.maps.car

import android.graphics.Color
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentState: NavState = app.navEngine.state.value
    private var lastTemplateKey: CarTemplateDeduplicator.Key? = null
    private var lastPushedPreviewRouteId: Long = -1L
    private var lastShownAlertSig: String? = null
    private var lastShownAlertId: Int? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
                        if (st.mode == NavMode.PREVIEW &&
                            st.alternatives.size > 1 &&
                            st.routeId != lastPushedPreviewRouteId
                        ) {
                            lastPushedPreviewRouteId = st.routeId
                            screenManager.push(CarRoutePreviewScreen(carContext, app))
                        }
                        syncActiveAlert(st)
                        val key = CarTemplateDeduplicator.keyFor(st)
                        if (key != lastTemplateKey) {
                            lastTemplateKey = key
                            invalidate()
                        }
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st = currentState
        val emeraldBg = CarColor.createCustom(Color.parseColor("#0E4D3B"), Color.parseColor("#0E4D3B"))

        val actionStrip = buildMainActionStrip(st)
        val mapActionStrip = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_zoom_in)).build())
                    .setOnClickListener { mapRenderer.zoomBy(1.0) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_zoom_out)).build())
                    .setOnClickListener { mapRenderer.zoomBy(-1.0) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_recenter)).build())
                    .setOnClickListener { mapRenderer.recenter() }
                    .build()
            )
            .build()

        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(emeraldBg)
            .setActionStrip(actionStrip)
            .setMapActionStrip(mapActionStrip)

        if (st.mode == NavMode.NAVIGATING || st.mode == NavMode.PREVIEW) {
            builder.setNavigationInfo(
                buildRoutingInfo(st, carContext.getString(R.string.car_navigate_title))
            )
            builder.setDestinationTravelEstimate(CarNavModelMapper.buildDestinationEstimate(st))
        }

        return builder.build()
    }

    private fun syncActiveAlert(st: NavState) {
        if (carContext.carAppApiLevel < 5) return
        val appMgr = carContext.getCarService(AppManager::class.java)
        if (st.mode != NavMode.NAVIGATING) {
            lastShownAlertId?.let { id -> runCatching { appMgr.dismissAlert(id) } }
            lastShownAlertId = null
            lastShownAlertSig = null
            return
        }

        val (sig, alert) = when {
            st.fasterRoute != null -> "faster:${st.routeId}:${st.fasterRoute.savedSeconds}" to buildActiveAlert(st)
            st.upcomingReport != null -> "rep:${st.upcomingReport.id}" to buildActiveAlert(st)
            st.upcomingIncident != null -> "inc:${st.upcomingIncident.id}" to buildActiveAlert(st)
            else -> null to null
        }

        if (sig == null || alert == null) {
            lastShownAlertId?.let { id -> runCatching { appMgr.dismissAlert(id) } }
            lastShownAlertId = null
            lastShownAlertSig = null
        } else if (sig != lastShownAlertSig) {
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
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, voiceIconRes)).build())
                        .setOnClickListener { app.navEngine.toggleVoiceMute() }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_report)).build())
                        .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_add_stop)).build())
                        .setOnClickListener {
                            screenManager.push(CarQuickStopsScreen(carContext, app, asWaypoint = true))
                        }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_close)).build())
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
            }
            NavMode.PREVIEW -> {
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_search)).build())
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
                            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_traffic)).build())
                            .setOnClickListener { toggleTrafficWithToast() }
                            .build()
                    )
                }
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_play)).build())
                        .setOnClickListener { app.navEngine.startSimulatedDrive() }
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
                        .setTitle(carContext.getString(R.string.car_search_action))
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_search)).build())
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_close)).build())
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
            }
            NavMode.EXPLORE -> {
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_search_action))
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_search)).build())
                        .setOnClickListener { screenManager.push(CarSearchScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_stops_action))
                        .setOnClickListener { screenManager.push(CarQuickStopsScreen(carContext, app, asWaypoint = false)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_report)).build())
                        .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
                        .build()
                )
                builder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_traffic)).build())
                        .setOnClickListener { toggleTrafficWithToast() }
                        .build()
                )
            }
        }
        return builder.build()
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

    private fun buildActiveAlert(st: NavState): Alert? {
        st.fasterRoute?.let { faster ->
            val savedMin = (faster.savedSeconds / 60).coerceAtLeast(1)
            return Alert.Builder(
                ALERT_ID_FASTER_ROUTE,
                CarText.create(carContext.getString(R.string.faster_route_saved_fmt, savedMin)),
                15_000L
            )
                .setSubtitle(CarText.create(carContext.getString(R.string.faster_route_title)))
                .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_traffic)).build())
                .addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.faster_route_switch))
                        .setOnClickListener { app.navEngine.acceptFasterRoute() }
                        .build()
                )
                .addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.faster_route_keep))
                        .setOnClickListener { app.navEngine.dismissFasterRoute() }
                        .build()
                )
                .build()
        }

        st.upcomingReport?.let { rep ->
            val dist = st.distanceToUpcomingReportMeters ?: 0
            val title = carContext.getString(R.string.report_banner_fmt, app.navEngine.hazardLabel(rep.kind), dist)
            return Alert.Builder(
                ALERT_ID_REPORT,
                CarText.create(title),
                12_000L
            )
                .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_report)).build())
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
                .build()
        }

        st.upcomingIncident?.let { inc ->
            return Alert.Builder(
                ALERT_ID_INCIDENT,
                CarText.create(inc.description.ifBlank { carContext.getString(R.string.hazard_road) }),
                10_000L
            )
                .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_warning)).build())
                .build()
        }

        return null
    }

    internal companion object {
        private const val ALERT_ID_FASTER_ROUTE = 101
        private const val ALERT_ID_REPORT = 102
        private const val ALERT_ID_INCIDENT = 103

        internal fun buildRoutingInfo(st: NavState, fallbackTitle: String): RoutingInfo {
            if (st.isRerouting) {
                return RoutingInfo.Builder().setLoading(true).build()
            }
            val carStep = CarNavModelMapper.buildCarStep(fallbackTitle, st.currentStep)
            val dist = CarNavModelMapper.toCarDistance(st.distanceToNextStepMeters)
            val infoBuilder = RoutingInfo.Builder()
                .setCurrentStep(carStep, dist)

            st.nextStep?.let { next ->
                infoBuilder.setNextStep(CarNavModelMapper.buildCarStep(fallbackTitle, next))
            }
            return infoBuilder.build()
        }
    }
}
