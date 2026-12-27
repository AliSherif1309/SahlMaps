package com.sahl.maps.car

import androidx.annotation.VisibleForTesting
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.TravelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Crash-proof Android Auto Recents screen built on the proven [ListTemplate] shell:
 * - Filters malformed entries (blank title or NaN/invalid coordinates)
 * - Sorts strictly newest-first before dynamically capping to <= 6 rows
 * - Rich 2-line glanceable rows: live distance + concise relative recency on line 1,
 *   trimmed street/district name on line 2, crisp vector icon with standard CarColor tint
 * - Per-row defensive fallback to a minimal title-only Row
 */
class CarRecentsScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val fromFavorites: Boolean = false,
    private val recentsProvider: () -> List<PlaceResult> = { app.savedPlaces.getRecents() },
    private val originProvider: () -> GeoPoint? = {
        CarPlaceRowFormatter.resolveValidOrigin(app.navEngine.state.value)
    },
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) : Screen(carContext) {

    private var collectScope: CoroutineScope? = null
    private var lastRenderedOrigin: GeoPoint? = null
    @VisibleForTesting
    internal var richRowInterceptorForTest: ((PlaceResult) -> Row?)? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = s
                s.launch {
                    app.navEngine.state.collectLatest { st ->
                        val nextOrigin = CarPlaceRowFormatter.resolveValidOrigin(st)
                        if (CarPlaceRowFormatter.shouldRefreshForGpsChange(lastRenderedOrigin, nextOrigin)) {
                            lastRenderedOrigin = nextOrigin
                            CarPlaceRowFormatter.safeInvalidate(this@CarRecentsScreen)
                        }
                    }
                }
                s.launch {
                    app.savedPlaces.placesRevision.drop(1).collectLatest {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            notifyDataChanged()
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                collectScope?.cancel()
                collectScope = null
            }
        })
    }

    internal fun notifyDataChanged() {
        CarPlaceRowFormatter.safeInvalidate(this)
    }

    override fun onGetTemplate(): Template {
        val maxItems = CarPlaceRowFormatter.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_LIST
        )
        val origin = originProvider().takeIf { CarPlaceRowFormatter.isValidPoint(it) }
        lastRenderedOrigin = origin
        val now = nowProvider()

        val validSortedRecents = prepareRecents(recentsProvider(), maxItems)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_recents))

        validSortedRecents.forEach { place ->
            val safeTitle = CarPlaceRowFormatter.cleanTitle(place) ?: return@forEach
            val onClick = {
                app.navEngine.previewRouteTo(place, autoStart = false, travelModeOverride = TravelMode.CAR)
                screenManager.popToRoot()
                if (screenManager.top !is CarRoutePreviewScreen) {
                    screenManager.push(CarRoutePreviewScreen(carContext, app))
                }
            }
            val row = CarPlaceRowFormatter.buildListRowSafe(
                context = carContext,
                title = safeTitle,
                subtitleLine1 = runCatching {
                    val distText = CarPlaceRowFormatter.formatDistanceText(carContext, origin, place)
                    val recencyText = CarPlaceRowFormatter.formatRelativeRecency(carContext, place.lastVisitedAt, now)
                    CarPlaceRowFormatter.joinMetaLine(distText, recencyText)
                }.getOrNull(),
                subtitleLine2 = runCatching {
                    CarPlaceRowFormatter.cleanAddressForCar(place.address, safeTitle)
                }.getOrNull(),
                iconSpec = CarPlaceRowFormatter.resolveIconSpec(place, CarPlaceRowFormatter.PlaceRole.RECENT),
                onClick = onClick,
                richOverride = richRowInterceptorForTest?.let { interceptor ->
                    {
                        interceptor(place) ?: error("No override row")
                    }
                }
            )
            listBuilder.addItem(row)
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_favorites_label))
                    .setIcon(CarIconCache.get(carContext, R.drawable.ic_star))
                    .setOnClickListener {
                        if (fromFavorites) {
                            screenManager.pop()
                        } else {
                            screenManager.push(CarFavoritesScreen(carContext, app))
                        }
                    }
                    .build()
            )
            .build()

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_recents_label))
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .setSingleList(listBuilder.build())
            .build()
    }

    internal companion object {
        internal fun prepareRecents(raw: List<PlaceResult>, maxItems: Int): List<PlaceResult> {
            val valid = raw.filter { CarPlaceRowFormatter.isValidPlace(it) }
            // Stable descending sort puts newest timestamps first while preserving store order on ties
            val sorted = valid.sortedWith(compareByDescending<PlaceResult> { it.lastVisitedAt })
            val deduped = ArrayList<PlaceResult>(minOf(sorted.size, maxItems))
            for (candidate in sorted) {
                if (deduped.none { SavedPlacesStore.samePlace(it, candidate) }) {
                    deduped.add(candidate)
                    if (deduped.size >= maxItems) break
                }
            }
            return deduped
        }
    }
}
