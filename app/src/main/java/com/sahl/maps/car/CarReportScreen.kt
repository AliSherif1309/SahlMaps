package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.HazardKind

/**
 * Driver-safe 1-tap Waze-style hazard reporting grid for Android Auto (max 6 tiles).
 */
class CarReportScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        val items = listOf(
            Triple(HazardKind.ACCIDENT, R.string.hazard_accident, R.drawable.ic_warning),
            Triple(HazardKind.TRAFFIC_JAM, R.string.hazard_jam, R.drawable.ic_traffic),
            Triple(HazardKind.POLICE, R.string.hazard_police, R.drawable.ic_police),
            Triple(HazardKind.SPEED_CAMERA, R.string.hazard_speed_camera, R.drawable.ic_speed_camera),
            Triple(HazardKind.HAZARD, R.string.hazard_road, R.drawable.ic_report),
            Triple(HazardKind.ROADWORK, R.string.hazard_roadwork, R.drawable.ic_roadwork)
        )

        items.forEach { (kind, labelRes, iconRes) ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(labelRes))
                    .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, iconRes)).build())
                    .setOnClickListener {
                        app.navEngine.reportHazard(kind)
                        CarToast.makeText(carContext, R.string.report_thanks, CarToast.LENGTH_SHORT).show()
                        screenManager.pop()
                    }
                    .build()
            )
        }

        return GridTemplate.Builder()
            .setTitle(carContext.getString(R.string.report_hazard_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
