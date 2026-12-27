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
 * Crash-proof Android Auto Favorites screen built on the proven [ListTemplate] shell:
 * - Pins configured Home and Work entries at the top, followed by saved favorites
 * - Filters malformed entries (blank title or NaN/invalid coordinates)
 * - Dynamically caps rows to minOf(hostLimit, 6) AFTER pinning Home/Work
 * - Rich 2-line glanceable rows: live distance + badge (Home / Work / Saved) on line 1,
 *   trimmed street/district name on line 2, crisp category vector icon with standard CarColor tint
 * - Per-row defensive fallback to a minimal title-only Row
 */
class CarFavoritesScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val homeProvider: () -> PlaceResult? = { app.savedPlaces.home },
    private val workProvider: () -> PlaceResult? = { app.savedPlaces.work },
    private val favoritesProvider: () -> List<PlaceResult> = { app.savedPlaces.getFavorites() },
    private val originProvider: () -> GeoPoint? = {
        CarPlaceRowFormatter.resolveValidOrigin(app.navEngine.state.value)
    },
    private val categoryFilter: String? = null
) : Screen(carContext) {

    internal data class FavoriteEntry(
        val place: PlaceResult,
        val role: CarPlaceRowFormatter.PlaceRole
    )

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
                            CarPlaceRowFormatter.safeInvalidate(this@CarFavoritesScreen)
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

        val allFavorites = favoritesProvider()
        val activeFilter = categoryFilter?.trim()?.takeIf { it.isNotEmpty() }
        val entries = if (activeFilter != null) {
            prepareFavorites(
                home = null,
                work = null,
                favorites = allFavorites.filter {
                    it.effectiveFavoriteCategory.equals(activeFilter, ignoreCase = true)
                },
                maxItems = maxItems
            )
        } else {
            prepareFavorites(
                home = homeProvider(),
                work = workProvider(),
                favorites = allFavorites,
                maxItems = maxItems
            )
        }

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_favorites))

        entries.forEach { entry ->
            val place = entry.place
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
                    val badge = CarPlaceRowFormatter.favoriteBadgeLabel(carContext, place, entry.role)
                    CarPlaceRowFormatter.joinMetaLine(distText, badge)
                }.getOrNull(),
                subtitleLine2 = runCatching {
                    CarPlaceRowFormatter.cleanAddressForCar(place.address, safeTitle)
                }.getOrNull(),
                iconSpec = CarPlaceRowFormatter.resolveIconSpec(place, entry.role),
                onClick = onClick,
                richOverride = richRowInterceptorForTest?.let { interceptor ->
                    {
                        interceptor(place) ?: error("No override row")
                    }
                }
            )
            listBuilder.addItem(row)
        }

        val templateBuilder = ListTemplate.Builder()
            .setTitle(activeFilter ?: carContext.getString(R.string.car_favorites_label))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())

        if (activeFilter == null) {
            val hasCustomCategories = CarFavoriteCategoriesScreen
                .prepareCategories(allFavorites, maxItems = 1)
                .isNotEmpty()
            val stripBuilder = ActionStrip.Builder()
            if (hasCustomCategories) {
                // Car App Library ListTemplate ActionStrip allows at most 1 custom title across up to 2 actions:
                // keep titled "Lists" action + icon-only Recents button so ActionsConstraints never throws.
                stripBuilder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_lists_action))
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_lists))
                        .setOnClickListener {
                            screenManager.push(
                                CarFavoriteCategoriesScreen(
                                    carContext = carContext,
                                    app = app,
                                    favoritesProvider = favoritesProvider,
                                    originProvider = originProvider
                                )
                            )
                        }
                        .build()
                )
                stripBuilder.addAction(
                    Action.Builder()
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_recent_clock))
                        .setOnClickListener {
                            screenManager.push(CarRecentsScreen(carContext, app, fromFavorites = true))
                        }
                        .build()
                )
            } else {
                stripBuilder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_recents_label))
                        .setIcon(CarIconCache.get(carContext, R.drawable.ic_recent_clock))
                        .setOnClickListener {
                            screenManager.push(CarRecentsScreen(carContext, app, fromFavorites = true))
                        }
                        .build()
                )
            }
            templateBuilder.setActionStrip(stripBuilder.build())
        }

        return templateBuilder.build()
    }

    internal companion object {
        internal fun prepareFavorites(
            home: PlaceResult?,
            work: PlaceResult?,
            favorites: List<PlaceResult>,
            maxItems: Int
        ): List<FavoriteEntry> {
            val result = ArrayList<FavoriteEntry>(maxItems)

            fun addIfUnique(place: PlaceResult?, role: CarPlaceRowFormatter.PlaceRole) {
                if (result.size >= maxItems) return
                if (place == null || !CarPlaceRowFormatter.isValidPlace(place)) return
                if (result.none { SavedPlacesStore.samePlace(it.place, place) }) {
                    result.add(FavoriteEntry(place, role))
                }
            }

            addIfUnique(home, CarPlaceRowFormatter.PlaceRole.HOME)
            addIfUnique(work, CarPlaceRowFormatter.PlaceRole.WORK)
            for (fav in favorites) {
                addIfUnique(fav, CarPlaceRowFormatter.PlaceRole.FAVORITE)
                if (result.size >= maxItems) break
            }
            return result
        }
    }
}
