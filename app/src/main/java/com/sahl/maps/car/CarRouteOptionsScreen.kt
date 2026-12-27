package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp

/**
 * Driving-safe Route Options toggle screen for Android Auto:
 * - Avoid Tolls
 * - Avoid Highways
 * - Avoid Ferries
 * - Avoid Unpaved
 *
 * Each toggle persists to [com.sahl.maps.data.MapsPrefs] and immediately triggers
 * [com.sahl.maps.nav.NavigationEngine.recalculateActiveOrPreview].
 */
class CarRouteOptionsScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val prefs = app.prefs
        val listBuilder = ItemList.Builder()

        listBuilder.addItem(
            Row.Builder()
                .setTitle(carContext.getString(R.string.avoid_tolls))
                .setImage(CarIconCache.get(carContext, R.drawable.ic_sahl_toll), Row.IMAGE_TYPE_ICON)
                .setToggle(
                    Toggle.Builder { checked ->
                        prefs.avoidTolls = checked
                        app.navEngine.recalculateActiveOrPreview()
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                        .setChecked(prefs.avoidTolls)
                        .build()
                )
                .build()
        )

        listBuilder.addItem(
            Row.Builder()
                .setTitle(carContext.getString(R.string.settings_avoid_highways))
                .setImage(CarIconCache.get(carContext, R.drawable.ic_sahl_highway), Row.IMAGE_TYPE_ICON)
                .setToggle(
                    Toggle.Builder { checked ->
                        prefs.avoidHighways = checked
                        app.navEngine.recalculateActiveOrPreview()
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                        .setChecked(prefs.avoidHighways)
                        .build()
                )
                .build()
        )

        listBuilder.addItem(
            Row.Builder()
                .setTitle(carContext.getString(R.string.avoid_ferries))
                .setImage(CarIconCache.get(carContext, R.drawable.ic_sahl_ferry), Row.IMAGE_TYPE_ICON)
                .setToggle(
                    Toggle.Builder { checked ->
                        prefs.avoidFerries = checked
                        app.navEngine.recalculateActiveOrPreview()
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                        .setChecked(prefs.avoidFerries)
                        .build()
                )
                .build()
        )

        listBuilder.addItem(
            Row.Builder()
                .setTitle(carContext.getString(R.string.avoid_unpaved))
                .setImage(CarIconCache.get(carContext, R.drawable.ic_roadwork), Row.IMAGE_TYPE_ICON)
                .setToggle(
                    Toggle.Builder { checked ->
                        prefs.avoidUnpaved = checked
                        app.navEngine.recalculateActiveOrPreview()
                        CarPlaceRowFormatter.safeInvalidate(this)
                    }
                        .setChecked(prefs.avoidUnpaved)
                        .build()
                )
                .build()
        )

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_route_options_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
