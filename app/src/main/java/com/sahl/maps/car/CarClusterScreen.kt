package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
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

/**
 * Minimal read-only Instrument Cluster screen for Android Auto (`isCluster = true`).
 *
 * Shows only essential maneuver guidance and destination ETA without interactive ActionStrips,
 * alert popups, or pan/search controls that violate cluster display guidelines.
 */
class CarClusterScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private var collectScope: CoroutineScope? = null
    private var lastKey: CarTemplateDeduplicator.Key? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = scope
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        val key = CarTemplateDeduplicator.keyFor(st)
                        if (key != lastKey) {
                            lastKey = key
                            runCatching { invalidate() }
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st: NavState = app.navEngine.state.value
        val minimalActionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, com.sahl.maps.R.drawable.ic_recenter))
                    .setOnClickListener { }
                    .build()
            )
            .build()
        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(CarIconCache.EMERALD_BG)
            .setActionStrip(minimalActionStrip)
        if (st.mode == NavMode.NAVIGATING && (st.route != null || st.isRerouting || st.isCalculatingRoute)) {
            val fallbackTitle = st.currentStep?.street?.takeIf { it.isNotBlank() }
                ?: carContext.getString(com.sahl.maps.R.string.car_navigate_title)
            builder.setNavigationInfo(
                CarNavigationScreen.buildRoutingInfo(st, fallbackTitle, carContext)
            )
            if (st.route != null) {
                builder.setDestinationTravelEstimate(CarNavModelMapper.buildDestinationEstimate(st))
            }
        }
        return builder.build()
    }
}
