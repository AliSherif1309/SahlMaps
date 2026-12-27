package com.sahl.maps.car

import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.RoutePlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Native Android Auto multi-route picker using [RoutePreviewNavigationTemplate].
 * Selecting any route highlights it live on the MapLibre surface.
 */
class CarRoutePreviewScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentState: NavState = app.navEngine.state.value
    private var lastPreviewSig: String = ""
    private var popped = false
    private var startingNavigation = false

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (!startingNavigation && currentState.mode == NavMode.PREVIEW) {
                app.navEngine.stopNavigation()
            }
            if (!popped) {
                popped = true
                screenManager.pop()
            }
        }
    }

    init {
        carContext.onBackPressedDispatcher.addCallback(this, backCallback)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
                        if (st.mode != NavMode.PREVIEW && !(st.mode == NavMode.EXPLORE && st.isCalculatingRoute)) {
                            if (!popped) {
                                popped = true
                                screenManager.pop()
                            }
                        } else {
                            val sig = "${st.routeId}|${st.selectedRouteIndex}|${st.alternatives.size}|${st.isCalculatingRoute}"
                            if (sig != lastPreviewSig) {
                                lastPreviewSig = sig
                                invalidate()
                            }
                        }
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                backCallback.remove()
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st = currentState
        val visibleAlts = st.alternatives.take(MAX_ROUTES)
        val firstFastestIdx = if (visibleAlts.isNotEmpty()) {
            val minSec = visibleAlts.minOf { it.travelTimeSeconds }
            visibleAlts.indexOfFirst { it.travelTimeSeconds == minSec }
        } else 0
        val previewActionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_route_options_action))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_settings))
                    .setOnClickListener {
                        screenManager.push(CarRouteOptionsScreen(carContext, app))
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_stops_action))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_add_stop))
                    .setOnClickListener {
                        screenManager.push(CarStopsScreen(carContext, app))
                    }
                    .build()
            )
            .build()
        return buildRoutePreviewTemplate(
            state = st,
            fallbackTitle = carContext.getString(R.string.car_navigate_title),
            navigateActionTitle = carContext.getString(R.string.start_navigation),
            onSelectRoute = { index -> app.navEngine.selectAlternativeRoute(index) },
            onStartNavigation = {
                startingNavigation = true
                if (app.prefs.gentleRemembranceEnabled) {
                    CarToast.makeText(
                        carContext,
                        carContext.getString(R.string.remembrance_travel_dua),
                        CarToast.LENGTH_LONG
                    ).show()
                }
                app.navEngine.startNavigation()
                if (!popped) {
                    popped = true
                    screenManager.pop()
                }
            },
            actionStrip = previewActionStrip,
            rowBuilderFactory = { idx, plan, fastestSec ->
                val durationText = SpannableString(" ").apply {
                    setSpan(
                        DurationSpan.create(plan.travelTimeSeconds.toLong().coerceAtLeast(60L)),
                        0,
                        1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                val dist = CarNavModelMapper.toCarDistance(plan.lengthMeters)
                val diffMin = ((plan.travelTimeSeconds - fastestSec) / 60).coerceAtLeast(0)
                val badge = when {
                    plan.travelTimeSeconds == fastestSec && idx == firstFastestIdx ->
                        carContext.getString(R.string.route_fastest)
                    diffMin > 0 -> carContext.getString(R.string.route_slower_fmt, diffMin)
                    else -> carContext.getString(R.string.route_alternative_fmt, idx + 1)
                }
                val delayMin = plan.trafficDelaySeconds / 60
                // Use SpannableStringBuilder so DistanceSpan is preserved (string interpolation strips spans!)
                val subtitle = SpannableStringBuilder(" ")
                subtitle.setSpan(DistanceSpan.create(dist), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                subtitle.append(" · ").append(badge)
                if (delayMin > 0) {
                    subtitle.append(" · +").append(delayMin.toString()).append(" ")
                        .append(carContext.getString(R.string.traffic_delay_short))
                }

                Row.Builder()
                    .setTitle(durationText)
                    .addText(subtitle)
                    .build()
            }
        )
    }

    internal companion object {
        internal const val MAX_ROUTES = 3

        internal fun buildRoutePreviewTemplate(
            state: NavState,
            fallbackTitle: String,
            navigateActionTitle: String,
            onSelectRoute: (Int) -> Unit,
            onStartNavigation: () -> Unit,
            actionStrip: ActionStrip? = null,
            rowBuilderFactory: (idx: Int, plan: RoutePlan, fastestSec: Int) -> Row
        ): RoutePreviewNavigationTemplate {
            val title = state.route?.destination?.name?.takeIf { it.isNotBlank() }
                ?: state.pendingDestination?.name?.takeIf { it.isNotBlank() }
                ?: fallbackTitle
            val alts = state.alternatives.take(MAX_ROUTES)

            val builder = RoutePreviewNavigationTemplate.Builder()
                .setTitle(title)
                .setHeaderAction(Action.BACK)
            if (actionStrip != null) {
                builder.setActionStrip(actionStrip)
            }

            if (state.isCalculatingRoute || alts.isEmpty()) {
                // Selectable ItemList cannot be empty and setLoading(true) cannot be combined with setItemList.
                return builder
                    .setLoading(true)
                    .build()
            }

            val fastestSec = alts.minOf { it.travelTimeSeconds }
            val listBuilder = ItemList.Builder()
                .setSelectedIndex(state.selectedRouteIndex.coerceIn(0, alts.size - 1))
                .setOnSelectedListener(onSelectRoute)

            alts.forEachIndexed { idx, plan ->
                listBuilder.addItem(rowBuilderFactory(idx, plan, fastestSec))
            }

            return builder
                .setLoading(false)
                .setItemList(listBuilder.build())
                .setNavigateAction(
                    Action.Builder()
                        .setTitle(navigateActionTitle)
                        .setOnClickListener(onStartNavigation)
                        .build()
                )
                .build()
        }
    }
}
