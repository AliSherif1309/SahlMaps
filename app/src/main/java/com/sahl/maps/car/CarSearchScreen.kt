package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SearchCoordinateHelper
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

    private data class ShortcutItem(val title: String, val subtitle: String, val place: PlaceResult)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var searchJob: Job? = null
    private var results: List<ShortcutItem> = buildInitialShortcuts()
    private var isLoading = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchJob?.cancel()
                scope.cancel()
            }
        })

        if (initialCategory != null) {
            isLoading = true
            scope.launch {
                val res = if (asWaypoint) {
                    app.navEngine.searchStopsAlongRoute(initialCategory)
                } else {
                    app.navEngine.searchCategory(initialCategory)
                }
                res.onSuccess { found ->
                    results = found.map { ShortcutItem(it.name, it.address, it) }
                }
                isLoading = false
                invalidate()
            }
        }
    }

    private fun buildInitialShortcuts(): List<ShortcutItem> {
        val seen = HashSet<String>()
        return buildList {
            app.savedPlaces.home?.let { home ->
                if (seen.add(home.id)) {
                    add(ShortcutItem(
                        title = "${carContext.getString(R.string.chip_home)} · ${home.name}",
                        subtitle = home.address,
                        place = home
                    ))
                }
            }
            app.savedPlaces.work?.let { work ->
                if (seen.add(work.id)) {
                    add(ShortcutItem(
                        title = "${carContext.getString(R.string.chip_work)} · ${work.name}",
                        subtitle = work.address,
                        place = work
                    ))
                }
            }
            app.savedPlaces.getFavorites().forEach { fav ->
                if (seen.add(fav.id)) {
                    add(ShortcutItem(
                        title = fav.name,
                        subtitle = fav.address.ifBlank { carContext.getString(R.string.favorites_section) },
                        place = fav
                    ))
                }
            }
            app.savedPlaces.getRecents().forEach { rec ->
                if (seen.add(rec.id)) {
                    add(ShortcutItem(rec.name, rec.address, rec))
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.no_results))

        results.take(6).forEach { item ->
            val rowBuilder = Row.Builder()
                .setTitle(item.title)
                .setOnClickListener {
                    if (asWaypoint) {
                        app.navEngine.addWaypointStop(item.place)
                    } else {
                        app.navEngine.previewRouteTo(item.place, autoStart = true)
                    }
                    screenManager.pop()
                }
            if (item.subtitle.isNotBlank()) {
                rowBuilder.addText(item.subtitle)
            }
            listBuilder.addItem(rowBuilder.build())
        }

        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                searchJob?.cancel()
                val exactPoint = SearchCoordinateHelper.parseCoordinates(searchText)
                if (exactPoint != null || searchText.length >= 3) {
                    searchJob = scope.launch {
                        delay(if (exactPoint != null) 150L else 350L)
                        performSearch(searchText)
                    }
                } else if (searchText.isBlank()) {
                    results = buildInitialShortcuts()
                    invalidate()
                }
            }

            override fun onSearchSubmitted(searchText: String) {
                searchJob?.cancel()
                if (searchText.isNotBlank()) performSearch(searchText)
            }
        })
            .setHeaderAction(Action.BACK)
            .setSearchHint(carContext.getString(R.string.search_hint))
            .setLoading(isLoading)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun performSearch(query: String) {
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query)
        val exactPlace = exactPoint?.let {
            SearchCoordinateHelper.buildExactCoordPlace(
                it,
                carContext.getString(R.string.exact_coords_title)
            )
        }
        if (exactPlace != null) {
            results = listOf(ShortcutItem(exactPlace.name, exactPlace.address, exactPlace))
        }
        isLoading = true
        invalidate()
        scope.launch {
            app.navEngine.searchPlaces(query).onSuccess { found ->
                val merged = SearchCoordinateHelper.mergeWithExactCoordinate(exactPlace, found)
                results = merged.map { ShortcutItem(it.name, it.address, it) }
            }.onFailure {
                if (exactPlace != null) {
                    results = listOf(ShortcutItem(exactPlace.name, exactPlace.address, exactPlace))
                }
            }
            isLoading = false
            invalidate()
        }
    }
}
