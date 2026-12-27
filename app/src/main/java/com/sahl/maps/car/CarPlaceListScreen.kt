package com.sahl.maps.car

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarLocation
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Metadata
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.OpenStatus
import com.sahl.maps.data.OpeningHoursFormatter
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.TravelMode
import com.sahl.maps.nav.GeoMath
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Driving-safe map-backed place list for Android Auto (`PlaceListNavigationTemplate`),
 * with automatic fallback to [ListTemplate] whenever GPS is null/invalid or any
 * [PlaceListNavigationTemplate] invariant cannot be guaranteed.
 */
class CarPlaceListScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val title: String,
    private val categoryQuery: String? = null,
    private val staticPlaces: List<PlaceResult>? = null,
    private val asWaypointStop: Boolean = false,
    private val originProvider: () -> GeoPoint? = {
        CarPlaceRowFormatter.resolveValidOrigin(app.navEngine.state.value)
    }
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
        CarPlaceRowFormatter.safeInvalidate(this)
        scope.launch {
            val isNav = app.navEngine.state.value.mode == NavMode.NAVIGATING
            val res = if (asWaypointStop && isNav) {
                app.navEngine.searchStopsAlongRoute(query)
            } else {
                app.navEngine.searchCategory(query)
            }
            isLoading = false
            places = res.getOrDefault(emptyList())
            CarPlaceRowFormatter.safeInvalidate(this@CarPlaceListScreen)
        }
    }

    override fun onGetTemplate(): Template {
        val origin = originProvider().takeIf { CarPlaceRowFormatter.isValidPoint(it) }
        val validPlaces = places.filter { CarPlaceRowFormatter.isValidPlace(it) }

        if (isLoading && validPlaces.isEmpty()) {
            return if (origin != null) {
                PlaceListNavigationTemplate.Builder()
                    .setTitle(title)
                    .setHeaderAction(Action.BACK)
                    .setLoading(true)
                    .build()
            } else {
                ListTemplate.Builder()
                    .setTitle(title)
                    .setHeaderAction(Action.BACK)
                    .setLoading(true)
                    .build()
            }
        }

        // Strict GPS guard: only use PlaceListNavigationTemplate when GPS is valid and every invariant holds
        if (origin != null) {
            val placeTemplate = runCatching {
                buildPlaceListNavigationTemplate(validPlaces, origin)
            }.getOrNull()
            if (placeTemplate != null) return placeTemplate
        }

        return buildFallbackListTemplate(validPlaces, origin)
    }

    private fun buildPlaceListNavigationTemplate(
        validPlaces: List<PlaceResult>,
        origin: GeoPoint
    ): PlaceListNavigationTemplate {
        val maxItems = CarPlaceRowFormatter.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST
        )
        val now = System.currentTimeMillis()
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_places))

        validPlaces.take(maxItems).forEachIndexed { idx, place ->
            val safeTitle = CarPlaceRowFormatter.cleanTitle(place) ?: return@forEachIndexed
            val distM = (place.distanceMeters?.takeIf { it.isFinite() && it >= 0.0 }
                ?: GeoMath.distanceMeters(origin, place.point))
                .takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val dist = CarNavModelMapper.toCarDistance(distM.toInt())

            val detourLine = if (asWaypointStop) CarPlaceRowFormatter.formatDetourMetaLine(carContext, place) else null
            val line1: CharSequence = if (detourLine != null) {
                detourLine
            } else {
                SpannableStringBuilder(" ").apply {
                    setSpan(DistanceSpan.create(dist), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val statusLabel = formatOpenStatus(place, now)
                    if (statusLabel != null) {
                        append(" \u00b7 ").append(statusLabel)
                    } else if (!place.customName.isNullOrBlank()) {
                        val catLabel = carContext.getString(com.sahl.maps.ui.placeCategoryLabelRes(place.savedCategory))
                        append(" \u00b7 ").append(catLabel)
                    }
                }
            }

            val line2 = CarPlaceRowFormatter.cleanAddressForCar(place.address, safeTitle)
            // Car App Library invariant: PlaceListNavigationTemplate forbids setting BOTH a
            // PlaceMarker and Row.setImage on the same row (validateNoRowsHaveBothMarkersAndImages).
            val marker = PlaceMarker.Builder()
                .setColor(CarColor.PRIMARY)
                .setLabel((idx + 1).toString())
                .build()
            val carPlace = Place.Builder(CarLocation.create(place.point.lat, place.point.lon))
                .setMarker(marker)
                .build()
            val metadata = Metadata.Builder().setPlace(carPlace).build()

            val rowBuilder = Row.Builder()
                .setTitle(safeTitle)
                .addText(line1)
                .setBrowsable(false)
                .setMetadata(metadata)
                .setOnClickListener { handlePlaceClick(place) }

            if (line2.isNotEmpty()) {
                rowBuilder.addText(line2)
            }
            listBuilder.addItem(rowBuilder.build())
        }

        return PlaceListNavigationTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setLoading(false)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun buildFallbackListTemplate(
        validPlaces: List<PlaceResult>,
        origin: GeoPoint?
    ): ListTemplate {
        val maxItems = CarPlaceRowFormatter.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_LIST
        )
        val now = System.currentTimeMillis()
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_places))

        validPlaces.take(maxItems).forEach { place ->
            val safeTitle = CarPlaceRowFormatter.cleanTitle(place) ?: return@forEach
            val detourLine = if (asWaypointStop) CarPlaceRowFormatter.formatDetourMetaLine(carContext, place) else null
            val distText = CarPlaceRowFormatter.formatDistanceText(carContext, origin, place)
            val statusLabel = formatOpenStatus(place, now)
            val line1 = detourLine ?: CarPlaceRowFormatter.joinMetaLine(distText, statusLabel)
            val line2 = CarPlaceRowFormatter.cleanAddressForCar(place.address, safeTitle)
            val iconSpec = CarPlaceRowFormatter.resolveIconSpec(
                place,
                CarPlaceRowFormatter.PlaceRole.CATEGORY_SEARCH
            )
            listBuilder.addItem(
                CarPlaceRowFormatter.buildListRowSafe(
                    context = carContext,
                    title = safeTitle,
                    subtitleLine1 = line1,
                    subtitleLine2 = line2,
                    iconSpec = iconSpec,
                    onClick = { handlePlaceClick(place) }
                )
            )
        }

        return ListTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }

    private fun formatOpenStatus(place: PlaceResult, now: Long): String? =
        when (val openStatus = OpeningHoursFormatter.status(place.openingHours, now)) {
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

    private fun handlePlaceClick(place: PlaceResult) {
        if (asWaypointStop && app.navEngine.state.value.mode == NavMode.NAVIGATING) {
            app.navEngine.addWaypointStop(place)
            screenManager.popToRoot()
        } else {
            app.navEngine.previewRouteTo(place, autoStart = false, travelModeOverride = TravelMode.CAR)
            screenManager.popToRoot()
            if (screenManager.top !is CarRoutePreviewScreen) {
                screenManager.push(CarRoutePreviewScreen(carContext, app))
            }
        }
    }
}
