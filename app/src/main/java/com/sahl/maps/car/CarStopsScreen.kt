package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Driving-safe Trip Stops Manager for Android Auto:
 * - Shows all active intermediate waypoints numbered 1, 2, ...
 * - Tapping any stop removes it immediately via [com.sahl.maps.nav.NavigationEngine.removeWaypoint].
 * - ActionStrip provides quick Add Stop and Clear Stops actions.
 */
class CarStopsScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private var collectScope: CoroutineScope? = null
    private var lastWaypointsSig: String = ""

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = scope
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        val sig = "${st.routeId}|${st.waypoints.joinToString(",") { it.id }}"
                        if (sig != lastWaypointsSig) {
                            lastWaypointsSig = sig
                            CarPlaceRowFormatter.safeInvalidate(this@CarStopsScreen)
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
        val waypoints = app.navEngine.state.value.waypoints
        val maxItems = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceIn(1, 6)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.stops_manager_empty))

        val removeHint = carContext.getString(R.string.car_stops_remove_hint)
        waypoints.take(maxItems).forEachIndexed { idx, wp ->
            val name = wp.displayTitle.ifBlank { carContext.getString(R.string.car_navigate_title) }
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("${idx + 1}. $name")
                    .addText(removeHint)
                    .setImage(CarIconCache.get(carContext, R.drawable.ic_pin), Row.IMAGE_TYPE_ICON)
                    .setOnClickListener {
                        app.navEngine.removeWaypoint(idx)
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                    .build()
            )
        }

        val stripBuilder = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_add_stop))
                    .setOnClickListener {
                        screenManager.push(CarQuickStopsScreen(carContext, app, asWaypoint = true))
                    }
                    .build()
            )
        if (waypoints.isNotEmpty()) {
            stripBuilder.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.stops_manager_clear_all))
                    .setOnClickListener {
                        app.navEngine.clearWaypoints()
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                    .build()
            )
        }

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_stops_title))
            .setHeaderAction(Action.BACK)
            .setActionStrip(stripBuilder.build())
            .setSingleList(listBuilder.build())
            .build()
    }
}
