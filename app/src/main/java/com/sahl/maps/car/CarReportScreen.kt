package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.HazardKind

/**
 * Driver-safe 1-tap Waze-style hazard reporting grid for Android Auto (max 6 tiles),
 * plus a header action to pin personal cameras (Speed, Seatbelt & Phone, Red Light).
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

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_save_camera_action))
                    .setOnClickListener { screenManager.push(CarCameraPinScreen(carContext, app)) }
                    .build()
            )
            .build()

        return GridTemplate.Builder()
            .setTitle(carContext.getString(R.string.report_hazard_title))
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .setSingleList(listBuilder.build())
            .build()
    }
}

/**
 * 1-tap personal camera pinning screen for Android Auto (Speed, Seatbelt & Phone, Red Light).
 */
class CarCameraPinScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        val types = listOf(
            CameraType.SPEED to R.string.camera_speed,
            CameraType.SEATBELT_PHONE to R.string.camera_seatbelt_phone,
            CameraType.RED_LIGHT to R.string.camera_red_light
        )
        types.forEach { (type, labelRes) ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(labelRes))
                    .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_speed_camera)).build())
                    .setOnClickListener {
                        app.navEngine.saveCustomCameraHere(type)
                        val msg = carContext.getString(R.string.camera_saved_toast, carContext.getString(labelRes))
                        CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                        screenManager.popToRoot()
                    }
                    .build()
            )
        }
        return GridTemplate.Builder()
            .setTitle(carContext.getString(R.string.camera_save_section))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
