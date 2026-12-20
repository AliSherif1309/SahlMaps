package com.sahl.maps.car

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarLocation
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Metadata
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.OpenStatus
import com.sahl.maps.data.OpeningHoursFormatter
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.nav.GeoMath
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Driving-safe map-backed place list for Android Auto (`PlaceListNavigationTemplate`).
 * Works with the keyboard locked while driving and keeps the live MapLibre map visible.
 */
class CarPlaceListScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val title: String,
    private val categoryQuery: String? = null,
    private val staticPlaces: List<PlaceResult>? = null,
    private val asWaypointStop: Boolean = false
) : Screen(carContext) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var places: List<PlaceResult> = staticPlaces.orEmpty()
    private var isLoading: Boolean = staticPlaces == null

    init {
        if (categoryQuery != null) {
            loadCategory(categoryQuery)
        }
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    private fun loadCategory(query: String) {
        isLoading = true
        invalidate()
        scope.launch {
            val isNav = app.navEngine.state.value.mode == NavMode.NAVIGATING
            val res = if (asWaypointStop && isNav) {
                app.navEngine.searchStopsAlongRoute(query)
            } else {
                app.navEngine.searchCategory(query)
            }
            isLoading = false
            places = res.getOrDefault(emptyList())
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = PlaceListNavigationTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setLoading(isLoading)

        if (isLoading && places.isEmpty()) {
            return builder.build()
        }

        val maxItems = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
        }.getOrDefault(6).coerceIn(1, 6)

        val origin = app.navEngine.state.value.displayLocation
        val now = System.currentTimeMillis()
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_places))

        places.take(maxItems).forEachIndexed { idx, place ->
            val distM = place.distanceMeters ?: GeoMath.distanceMeters(origin, place.point)
            val dist = CarNavModelMapper.toCarDistance(distM.toInt())
            val line = SpannableStringBuilder()
            line.append(" ")
            line.setSpan(DistanceSpan.create(dist), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val openStatus = OpeningHoursFormatter.status(place.openingHours, now)
            val statusLabel = when (openStatus) {
                is OpenStatus.Open24H -> carContext.getString(R.string.place_open_24h)
                is OpenStatus.OpenClosesAt -> carContext.getString(
                    R.string.place_open_closes_fmt,
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(openStatus.closesAtMillis))
                )
                is OpenStatus.ClosedOpensAt -> carContext.getString(
                    R.string.place_closed_opens_fmt,
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(openStatus.opensAtMillis))
                )
                OpenStatus.Unknown -> null
            }
            if (statusLabel != null) {
                line.append(" · ").append(statusLabel)
            }
            if (!place.customName.isNullOrBlank()) {
                val catLabel = carContext.getString(com.sahl.maps.ui.placeCategoryLabelRes(place.savedCategory))
                line.append(" · ").append(catLabel)
            }
            if (place.address.isNotBlank() && place.address != place.displayTitle) {
                line.append(" · ").append(place.address)
            }

            val marker = PlaceMarker.Builder()
                .setColor(CarIconCache.GOLD_ACCENT)
                .setLabel((idx + 1).toString())
                .build()
            val carPlace = Place.Builder(CarLocation.create(place.point.lat, place.point.lon))
                .setMarker(marker)
                .build()
            val metadata = Metadata.Builder().setPlace(carPlace).build()

            listBuilder.addItem(
                Row.Builder()
                    .setTitle(place.displayTitle.ifBlank { title })
                    .addText(line)
                    .setBrowsable(false)
                    .setMetadata(metadata)
                    .setOnClickListener {
                        if (asWaypointStop && app.navEngine.state.value.mode == NavMode.NAVIGATING) {
                            app.navEngine.addWaypointStop(place)
                            screenManager.popToRoot()
                        } else {
                            app.navEngine.previewRouteTo(place, autoStart = false)
                            screenManager.popToRoot()
                        }
                    }
                    .build()
            )
        }

        return builder.setItemList(listBuilder.build()).build()
    }
}
