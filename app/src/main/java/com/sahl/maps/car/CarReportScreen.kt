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
 * Driver-safe 1-tap Waze-style hazard reporting & camera pinning menu for Android Auto
 * (accessible during both free-drive and active navigation; obeys AA GridTemplate limits).
 */
class CarReportScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private sealed class ReportTile(val labelRes: Int, val iconRes: Int) {
        class Hazard(val kind: HazardKind, labelRes: Int, iconRes: Int) : ReportTile(labelRes, iconRes)
        object AddCamera : ReportTile(R.string.car_add_camera_action, R.drawable.ic_speed_camera)
    }

    override fun onGetTemplate(): Template {
        val gridLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        }.getOrDefault(6).coerceIn(1, 6)

        val listBuilder = ItemList.Builder()
        val tiles = listOf(
            ReportTile.AddCamera,
            ReportTile.Hazard(HazardKind.ACCIDENT, R.string.hazard_accident, R.drawable.ic_warning),
            ReportTile.Hazard(HazardKind.TRAFFIC_JAM, R.string.hazard_jam, R.drawable.ic_traffic),
            ReportTile.Hazard(HazardKind.POLICE, R.string.hazard_police, R.drawable.ic_police),
            ReportTile.Hazard(HazardKind.HAZARD, R.string.hazard_road, R.drawable.ic_report),
            ReportTile.Hazard(HazardKind.ROADWORK, R.string.hazard_roadwork, R.drawable.ic_roadwork)
        )

        tiles.take(gridLimit).forEach { tile ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(tile.labelRes))
                    .setImage(CarIconCache.get(carContext, tile.iconRes))
                    .setOnClickListener {
                        when (tile) {
                            ReportTile.AddCamera -> {
                                screenManager.push(CarCameraPinScreen(carContext, app))
                            }
                            is ReportTile.Hazard -> {
                                app.navEngine.reportHazard(tile.kind)
                                CarToast.makeText(carContext, R.string.report_thanks, CarToast.LENGTH_SHORT).show()
                                screenManager.pop()
                            }
                        }
                    }
                    .build()
            )
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_speed_bump))
                    .setOnClickListener {
                        val pt = app.navEngine.state.value.displayLocation
                        val added = app.savedBumps.addBump(pt)
                        if (added != null) {
                            CarToast.makeText(carContext, R.string.speed_bump_saved, CarToast.LENGTH_SHORT).show()
                        }
                        screenManager.pop()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_add_camera_action))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_speed_camera))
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
 * 1-tap driver-safe camera pinning screen for Android Auto:
 * - Seatbelt & Phone Camera (SEATBELT_PHONE)
 * - Speed Camera (SPEED)
 * - Red-Light Camera (RED_LIGHT)
 *
 * Saves at current GPS location, travel bearing, and current road speed limit (if known)
 * into persistent [com.sahl.maps.data.CameraStore], immediately refreshing both Phone and
 * Android Auto map camera layers.
 */
class CarCameraPinScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    internal data class CameraOption(
        val type: CameraType,
        val labelRes: Int,
        val iconRes: Int
    )

    override fun onGetTemplate(): Template {
        val gridLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        }.getOrDefault(6).coerceIn(1, 6)

        val listBuilder = ItemList.Builder()
        CAMERA_OPTIONS.take(gridLimit).forEach { opt ->
            listBuilder.addItem(
                GridItem.Builder()
                    .setTitle(carContext.getString(opt.labelRes))
                    .setImage(CarIconCache.get(carContext, opt.iconRes))
                    .setOnClickListener {
                        app.navEngine.saveCustomCameraHere(opt.type)
                        val msg = carContext.getString(R.string.camera_saved_toast, carContext.getString(opt.labelRes))
                        CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                        screenManager.popToRoot()
                    }
                    .build()
            )
        }

        return GridTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_add_camera_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }

    internal companion object {
        val CAMERA_OPTIONS: List<CameraOption> = listOf(
            CameraOption(CameraType.SEATBELT_PHONE, R.string.car_camera_seatbelt, R.drawable.ic_camera_seatbelt),
            CameraOption(CameraType.SPEED, R.string.car_camera_speed, R.drawable.ic_speed_camera),
            CameraOption(CameraType.RED_LIGHT, R.string.car_camera_red_light, R.drawable.ic_camera_red_light)
        )
    }
}
