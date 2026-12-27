package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.TravelMode

/**
 * Quick 1-tap stops for Android Auto:
 * - In Explore: Home, Work (if saved), Nearest Mosque, Fuel, Coffee, Search.
 * - In Navigating: Along-route Mosque, Fuel, Coffee, Pharmacy, Search (added as waypoint).
 */
class CarQuickStopsScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val asWaypoint: Boolean = false
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceIn(1, 6)
        val listBuilder = ItemList.Builder()
        var count = 0

        if (!asWaypoint) {
            app.savedPlaces.home?.let { home ->
                if (count < limit) {
                    count++
                    listBuilder.addItem(
                        Row.Builder()
                            .setTitle(carContext.getString(R.string.chip_home))
                            .apply { if (home.name.isNotBlank()) addText(home.name) }
                            .setImage(CarIconCache.get(carContext, R.drawable.ic_home))
                            .setOnClickListener {
                                app.navEngine.previewRouteTo(home, autoStart = false, travelModeOverride = TravelMode.CAR)
                                screenManager.pop()
                            }
                            .build()
                    )
                }
            }
            app.savedPlaces.work?.let { work ->
                if (count < limit) {
                    count++
                    listBuilder.addItem(
                        Row.Builder()
                            .setTitle(carContext.getString(R.string.chip_work))
                            .apply { if (work.name.isNotBlank()) addText(work.name) }
                            .setImage(CarIconCache.get(carContext, R.drawable.ic_work))
                            .setOnClickListener {
                                app.navEngine.previewRouteTo(work, autoStart = false, travelModeOverride = TravelMode.CAR)
                                screenManager.pop()
                            }
                            .build()
                    )
                }
            }
        }

        if (asWaypoint && app.navEngine.state.value.waypoints.isNotEmpty() && count < limit) {
            count++
            val stopCount = app.navEngine.state.value.waypoints.size
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.stops_chip_label_fmt, stopCount))
                    .addText(carContext.getString(R.string.car_stops_remove_hint))
                    .setImage(CarIconCache.get(carContext, R.drawable.ic_pin))
                    .setOnClickListener {
                        screenManager.push(CarStopsScreen(carContext, app))
                    }
                    .build()
            )
        }

        if (asWaypoint && count < limit) {
            count++
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.turns_list_action))
                    .setImage(CarIconCache.get(carContext, R.drawable.ic_maneuver_straight))
                    .setOnClickListener {
                        screenManager.push(CarTurnsListScreen(carContext, app))
                    }
                    .build()
            )
        }

        val categories = listOf(
            Triple(R.string.chip_mosque, "mosque", R.drawable.ic_mosque),
            Triple(R.string.chip_fuel, "gas station", R.drawable.ic_fuel),
            Triple(R.string.stop_coffee, "coffee shop", R.drawable.ic_coffee),
            Triple(R.string.stop_pharmacy, "pharmacy", R.drawable.ic_pharmacy),
            Triple(R.string.car_parking_label, "parking", R.drawable.ic_parking)
        )

        for ((titleRes, query, iconRes) in categories) {
            if (count >= (limit - 1).coerceAtLeast(0)) break // Reserve 1 slot for Search
            count++
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(carContext.getString(titleRes))
                    .setImage(CarIconCache.get(carContext, iconRes))
                    .setOnClickListener {
                        // Use driving-safe PlaceListNavigationTemplate (works with keyboard locked!)
                        screenManager.push(
                            CarPlaceListScreen(
                                carContext = carContext,
                                app = app,
                                title = carContext.getString(titleRes),
                                categoryQuery = query,
                                asWaypointStop = asWaypoint
                            )
                        )
                    }
                    .build()
            )
        }

        if (count < limit) {
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.car_search_action))
                    .setImage(CarIconCache.get(carContext, R.drawable.ic_search))
                    .setOnClickListener {
                        screenManager.push(CarSearchScreen(carContext, app, asWaypoint = asWaypoint))
                    }
                    .build()
            )
        }

        val title = if (asWaypoint) {
            carContext.getString(R.string.add_stop_title)
        } else {
            carContext.getString(R.string.quick_stops_title)
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_add_camera_action))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_speed_camera))
                    .setOnClickListener { screenManager.push(CarCameraPinScreen(carContext, app)) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_report))
                    .setOnClickListener { screenManager.push(CarReportScreen(carContext, app)) }
                    .build()
            )
            .build()

        return ListTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .setSingleList(listBuilder.build())
            .build()
    }
}
