package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp

/**
 * Clean 1-tap nearby search categories screen for Android Auto (Google Maps / Waze style).
 */
class CarCategoriesScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val maxItems = CarPlaceRowFormatter.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_LIST
        )
        val listBuilder = ItemList.Builder()
        CATEGORIES.take(maxItems).forEach { (titleRes, query, iconRes) ->
            val label = carContext.getString(titleRes)
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(label)
                    .setImage(CarIconCache.get(carContext, iconRes))
                    .setOnClickListener {
                        screenManager.push(
                            CarPlaceListScreen(
                                carContext = carContext,
                                app = app,
                                title = label,
                                categoryQuery = query,
                                asWaypointStop = false
                            )
                        )
                    }
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_categories_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }

    companion object {
        val CATEGORIES = listOf(
            Triple(R.string.car_cat_fuel, "gas station", R.drawable.ic_fuel),
            Triple(R.string.car_cat_mosques, "mosque", R.drawable.ic_mosque),
            Triple(R.string.car_cat_food, "restaurant", R.drawable.ic_food),
            Triple(R.string.car_cat_pharmacies, "pharmacy", R.drawable.ic_pharmacy),
            Triple(R.string.car_cat_parking, "parking", R.drawable.ic_parking),
            Triple(R.string.car_cat_hospitals, "hospital", R.drawable.ic_hospital)
        )
    }
}
