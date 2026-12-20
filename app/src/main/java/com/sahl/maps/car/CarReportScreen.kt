package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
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
        val gridLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        }.getOrDefault(6).coerceIn(1, 6)
        val listBuilder = ItemList.Builder()
        val items = listOf(
            Triple(HazardKind.ACCIDENT, R.string.hazard_accident, R.drawable.ic_warning),
            Triple(HazardKind.TRAFFIC_JAM, R.string.hazard_jam, R.drawable.ic_traffic),
            Triple(HazardKind.POLICE, R.string.hazard_police, R.drawable.ic_police),
            Triple(HazardKind.SPEED_CAMERA, R.string.hazard_speed_camera, R.drawable.ic_speed_camera),
            Triple(HazardKind.HAZARD, R.string.hazard_road, R.drawable.ic_report),
            Triple(HazardKind.ROADWORK, R.string.hazard_roadwork, R.drawable.ic_roadwork)
        )

        items.take(gridLimit).forEach { (kind, labelRes, iconRes) ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(labelRes))
                    .setImage(CarIconCache.get(carContext, iconRes))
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
        val gridLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        }.getOrDefault(6).coerceIn(1, 6)
        val listBuilder = ItemList.Builder()
        val types = listOf(
            Triple(CameraType.SPEED, R.string.camera_speed, R.drawable.ic_speed_camera),
            Triple(CameraType.SEATBELT_PHONE, R.string.camera_seatbelt_phone, R.drawable.ic_warning),
            Triple(CameraType.RED_LIGHT, R.string.camera_red_light, R.drawable.ic_traffic),
            Triple(CameraType.SURVEILLANCE, R.string.camera_surveillance, R.drawable.ic_report)
        )
        types.take(gridLimit).forEach { (type, labelRes, iconRes) ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(labelRes))
                    .setImage(CarIconCache.get(carContext, iconRes))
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
