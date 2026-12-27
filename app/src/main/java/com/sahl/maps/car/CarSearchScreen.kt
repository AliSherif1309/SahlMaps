package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.FederatedSearchEngine
import com.sahl.maps.data.GooglePlacesDiagnosticStatus
import com.sahl.maps.data.GooglePlacesError
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.TravelMode
import com.sahl.maps.data.QatarAddressParser
import com.sahl.maps.data.SearchContext
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.Formatters
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android Auto destination search & Home / Work / Favorites / Recents shortcuts screen.
 */
class CarSearchScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val initialCategory: String? = null,
    private val asWaypoint: Boolean = false
) : Screen(carContext) {

    internal data class ShortcutItem(val title: String, val subtitle: String, val place: PlaceResult)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val federatedSearch by lazy {
        FederatedSearchEngine.create(carContext, TomTomClient(), app.savedPlaces)
    }
    private var searchJob: Job? = null
    private var resolveJob: Job? = null
    private var results: List<ShortcutItem> = if (initialCategory != null) emptyList() else buildInitialShortcuts()
    private var isLoading = false
    private var lastNotifiedGoogleErrorKey: String? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchJob?.cancel()
                resolveJob?.cancel()
                federatedSearch.clearSessionToken()
                scope.cancel()
            }
        })

        if (initialCategory != null) {
            isLoading = true
            searchJob = scope.launch {
                val res = if (asWaypoint) {
                    app.navEngine.searchStopsAlongRoute(initialCategory)
                } else {
                    app.navEngine.searchCategory(initialCategory)
                }
                res.onSuccess { found ->
                    results = found.map {
                        ShortcutItem(
                            title = it.name,
                            subtitle = formatShortcutSubtitle(distanceTextFor(it), it.address),
                            place = it
                        )
                    }
                }
                isLoading = false
                invalidate()
            }
        }
    }

    private fun distanceTextFor(place: PlaceResult): String {
        val meters = if (place.needsCoordinatesLookup) {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
        } else {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
                ?: GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        } ?: return ""
        return Formatters.formatDistance(carContext, meters)
    }

    private fun buildInitialShortcuts(): List<ShortcutItem> =
        buildEmptySearchShortcuts(
            home = app.savedPlaces.home,
            work = app.savedPlaces.work,
            recents = app.savedPlaces.getRecents(),
            favorites = app.savedPlaces.getFavorites(),
            distanceFormatter = { distanceTextFor(it) },
            categoryLabelFormatter = { fav ->
                fav.effectiveFavoriteCategory.ifBlank {
                    carContext.getString(com.sahl.maps.ui.placeCategoryLabelRes(fav.savedCategory))
                }
            }
        )

    override fun onGetTemplate(): Template {
        val listLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(MAX_ITEMS).coerceIn(1, MAX_ITEMS)

        return buildSearchTemplate(
            results = results,
            isLoading = isLoading,
            searchHint = carContext.getString(R.string.search_hint),
            noItemsMessage = carContext.getString(R.string.no_results),
            fallbackTitle = carContext.getString(R.string.car_search_action),
            maxItems = listLimit,
            searchCallback = object : SearchTemplate.SearchCallback {
                override fun onSearchTextChanged(searchText: String) {
                    searchJob?.cancel()
                    val bias = app.navEngine.state.value.displayLocation
                    val exactPoint = SearchCoordinateHelper.parseCoordinates(searchText, bias)
                    val isLink = SearchLinkResolver.looksLikeMapLink(searchText)
                    val isBluePlate = QatarAddressParser.parse(searchText) != null
                    if (exactPoint != null || isLink || isBluePlate || searchText.trim().length >= 2) {
                        searchJob = scope.launch {
                            delay(280L)
                            performSearch(searchText, isTypeahead = true)
                        }
                    } else if (searchText.isBlank()) {
                        federatedSearch.clearSessionToken()
                        results = buildInitialShortcuts()
                        isLoading = false
                        invalidate()
                    } else if (isLoading) {
                        isLoading = false
                        invalidate()
                    }
                }

                override fun onSearchSubmitted(searchText: String) {
                    searchJob?.cancel()
                    if (searchText.isNotBlank()) performSearch(searchText, isTypeahead = false)
                }
            },
            onItemClick = { place ->
                handlePlaceClick(place)
            }
        )
    }

    private fun handlePlaceClick(place: PlaceResult) {
        if (!place.needsCoordinatesLookup) {
            openResolvedCarPlace(place)
            return
        }
        resolveJob?.cancel()
        isLoading = true
        invalidate()
        val ctx = buildCarSearchContext(isTypeahead = false)
        resolveJob = scope.launch {
            val resolved = federatedSearch.resolvePlaceDetails(place, ctx)
            isLoading = false
            invalidate()
            if (resolved != null) {
                openResolvedCarPlace(resolved)
            } else {
                androidx.car.app.CarToast.makeText(
                    carContext,
                    R.string.google_place_resolve_failed,
                    androidx.car.app.CarToast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun openResolvedCarPlace(place: PlaceResult) {
        if (asWaypoint) {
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

    private fun buildCarSearchContext(isTypeahead: Boolean): SearchContext {
        val bias = app.navEngine.state.value.displayLocation
        val cm = carContext.getSystemService(android.net.ConnectivityManager::class.java)
        val isOnline = runCatching {
            val net = cm?.activeNetwork ?: return@runCatching false
            cm.getNetworkCapabilities(net)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
        return SearchContext(
            userLocation = bias,
            mapCenter = null,
            tomtomApiKey = app.prefs.tomtomApiKey,
            googlePlacesApiKey = app.prefs.googlePlacesApiKey,
            exactCoordTitle = carContext.getString(R.string.exact_coords_title),
            isOnline = isOnline,
            isArabicUi = Locale.getDefault().language == "ar",
            countryCode = app.navEngine.currentCountryCode,
            isTypeahead = isTypeahead,
            searchProvider = app.prefs.searchProvider
        )
    }

    private fun maybeNotifyCarGoogleError(apiKey: String, error: GooglePlacesError?) {
        if (error == null) return
        val noticeKey = "${apiKey.hashCode()}:${error.status.name}"
        if (lastNotifiedGoogleErrorKey == noticeKey) return
        val msgRes = when (error.status) {
            GooglePlacesDiagnosticStatus.INVALID_KEY -> R.string.google_places_notice_401
            GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED -> R.string.google_places_notice_403
            GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED -> R.string.google_places_notice_429
            else -> return
        }
        lastNotifiedGoogleErrorKey = noticeKey
        androidx.car.app.CarToast.makeText(
            carContext,
            msgRes,
            androidx.car.app.CarToast.LENGTH_LONG
        ).show()
    }

    private fun performSearch(query: String, isTypeahead: Boolean = false) {
        val bias = app.navEngine.state.value.displayLocation
        val exactTitle = carContext.getString(R.string.exact_coords_title)
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query, bias)
        val exactPlace = exactPoint?.let {
            SearchCoordinateHelper.buildExactCoordPlace(it, exactTitle)
        }
        if (exactPlace != null) {
            results = listOf(ShortcutItem(exactPlace.name, exactPlace.address, exactPlace))
        }
        isLoading = true
        invalidate()
        searchJob?.cancel()
        searchJob = scope.launch {
            val ctx = buildCarSearchContext(isTypeahead = isTypeahead)
            val update = federatedSearch.search(query, ctx) { partial ->
                if (partial.results.isNotEmpty()) {
                    results = partial.results.map { toShortcutItem(it) }
                    isLoading = partial.isLoading
                    invalidate()
                }
            }
            maybeNotifyCarGoogleError(ctx.googlePlacesApiKey, update.googleError)
            results = update.results.map { toShortcutItem(it) }
            isLoading = false
            invalidate()
        }
    }

    private fun toShortcutItem(place: PlaceResult): ShortcutItem {
        val sanitized = if (SearchCoordinateHelper.isExactCoordPlace(place)) {
            place
        } else {
            SearchCoordinateHelper.sanitizeSubtitle(place)
        }
        return ShortcutItem(
            title = sanitized.name,
            subtitle = formatShortcutSubtitle(distanceTextFor(sanitized), sanitized.address),
            place = sanitized
        )
    }

    internal companion object {
        internal const val MAX_ITEMS = 6

        /**
         * Builds Android Auto empty-search suggestions: strictly excludes Home and Work
         * (already pinned in Favorites) so slots go to actual recent searches and saved places.
         */
        internal fun buildEmptySearchShortcuts(
            home: PlaceResult?,
            work: PlaceResult?,
            recents: List<PlaceResult>,
            favorites: List<PlaceResult>,
            distanceFormatter: (PlaceResult) -> String?,
            categoryLabelFormatter: (PlaceResult) -> String
        ): List<ShortcutItem> {
            val filteredRecents = com.sahl.maps.data.SavedPlacesStore.filterExcludingHomeAndWork(recents, home, work)
            val filteredFavorites = com.sahl.maps.data.SavedPlacesStore.filterExcludingHomeAndWork(favorites, home, work)
            val addedPlaces = ArrayList<PlaceResult>()
            return buildList {
                filteredRecents.forEach { rec ->
                    if (addedPlaces.none { com.sahl.maps.data.SavedPlacesStore.samePlace(it, rec) }) {
                        addedPlaces.add(rec)
                        add(
                            ShortcutItem(
                                title = rec.displayTitle,
                                subtitle = formatShortcutSubtitle(distanceFormatter(rec), rec.address),
                                place = rec
                            )
                        )
                    }
                }
                filteredFavorites.forEach { fav ->
                    if (addedPlaces.none { com.sahl.maps.data.SavedPlacesStore.samePlace(it, fav) }) {
                        addedPlaces.add(fav)
                        val catLabel = categoryLabelFormatter(fav)
                        val addr = fav.address.ifBlank { catLabel }
                        val detail = if (addr.equals(catLabel, ignoreCase = true)) catLabel else "$catLabel \u00b7 $addr"
                        add(
                            ShortcutItem(
                                title = fav.displayTitle,
                                subtitle = formatShortcutSubtitle(distanceFormatter(fav), detail),
                                place = fav
                            )
                        )
                    }
                }
            }
        }

        internal fun formatShortcutSubtitle(distanceText: String?, address: String): String {
            val dist = distanceText?.trim().orEmpty()
            val addr = address.trim()
            return when {
                dist.isNotEmpty() && addr.isNotEmpty() -> "$dist \u00b7 $addr"
                dist.isNotEmpty() -> dist
                addr.isNotEmpty() -> addr
                else -> ""
            }
        }

        internal fun buildSearchTemplate(
            results: List<ShortcutItem>,
            isLoading: Boolean,
            searchHint: String,
            noItemsMessage: String,
            fallbackTitle: String,
            searchCallback: SearchTemplate.SearchCallback,
            onItemClick: (PlaceResult) -> Unit,
            maxItems: Int = MAX_ITEMS
        ): SearchTemplate {
            val builder = SearchTemplate.Builder(searchCallback)
                .setHeaderAction(Action.BACK)
                .setSearchHint(searchHint)

            // AndroidX Car App invariant: setLoading(true) and setItemList(...) are mutually exclusive.
            val showLoadingOnly = isLoading && results.isEmpty()
            if (showLoadingOnly) {
                builder.setLoading(true)
            } else {
                val listBuilder = ItemList.Builder()
                    .setNoItemsMessage(noItemsMessage)

                results.take(maxItems.coerceIn(1, MAX_ITEMS)).forEach { item ->
                    val safeTitle = item.title.ifBlank { item.subtitle.ifBlank { fallbackTitle } }
                    val rowBuilder = Row.Builder()
                        .setTitle(safeTitle)
                        .setOnClickListener { onItemClick(item.place) }
                    if (item.subtitle.isNotBlank()) {
                        rowBuilder.addText(item.subtitle)
                    }
                    listBuilder.addItem(rowBuilder.build())
                }

                builder.setLoading(false)
                    .setItemList(listBuilder.build())
            }

            return builder.build()
        }
    }
}
