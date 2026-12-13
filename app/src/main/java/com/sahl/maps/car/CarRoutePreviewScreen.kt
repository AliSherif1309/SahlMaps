package com.sahl.maps.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Distance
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

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
                        if (st.mode != NavMode.PREVIEW) {
                            screenManager.pop()
                        } else {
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
        val alts = st.alternatives.take(3)
        val fastestSec = alts.minOfOrNull { it.travelTimeSeconds } ?: 0

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.no_results))
            .setSelectedIndex(st.selectedRouteIndex.coerceIn(0, (alts.size - 1).coerceAtLeast(0)))
            .setOnSelectedListener { index ->
                app.navEngine.selectAlternativeRoute(index)
            }

        alts.forEachIndexed { idx, plan ->
            val durationText = SpannableString(" ").apply {
                setSpan(
                    DurationSpan.create(plan.travelTimeSeconds.toLong().coerceAtLeast(60L)),
                    0,
                    1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val dist = if (plan.lengthMeters < 1000) {
                Distance.create(plan.lengthMeters.toDouble(), Distance.UNIT_METERS)
            } else {
                Distance.create(plan.lengthMeters / 1000.0, Distance.UNIT_KILOMETERS_P1)
            }
            val distSpan = SpannableString(" ").apply {
                setSpan(DistanceSpan.create(dist), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }

            val diffMin = ((plan.travelTimeSeconds - fastestSec) / 60).coerceAtLeast(0)
            val badge = when {
                idx == 0 && diffMin == 0 -> carContext.getString(R.string.route_fastest)
                diffMin > 0 -> carContext.getString(R.string.route_slower_fmt, diffMin)
                else -> carContext.getString(R.string.route_alternative_fmt, idx + 1)
            }
            val delayMin = plan.trafficDelaySeconds / 60
            val subtitle = if (delayMin > 0) {
                "$distSpan · $badge · +$delayMin ${carContext.getString(R.string.traffic_delay_short)}"
            } else {
                "$distSpan · $badge"
            }

            listBuilder.addItem(
                Row.Builder()
                    .setTitle(durationText)
                    .addText(subtitle)
                    .build()
            )
        }

        return RoutePreviewNavigationTemplate.Builder()
            .setTitle(st.route?.destination?.name ?: carContext.getString(R.string.car_navigate_title))
            .setHeaderAction(Action.BACK)
            .setItemList(listBuilder.build())
            .setNavigateAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.start_navigation))
                    .setOnClickListener {
                        app.navEngine.startNavigation()
                        screenManager.pop()
                    }
                    .build()
            )
            .build()
    }
}
