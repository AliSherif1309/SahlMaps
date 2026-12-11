package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.*
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.PlaceResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Android Auto destination search & saved places screen (SearchTemplate).
 */
class CarSearchScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val initialCategory: String? = null
) : Screen(carContext) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var results: List<PlaceResult> = buildInitialList()
    private var isLoading = false

    init {
        if (initialCategory != null) {
            isLoading = true
            scope.launch {
                app.navEngine.searchCategory(initialCategory).onSuccess { found ->
                    results = found
                }
                isLoading = false
                invalidate()
            }
        }
    }

    private fun buildInitialList(): List<PlaceResult> = buildList {
        app.savedPlaces.home?.let { add(it) }
        app.savedPlaces.work?.let { add(it) }
        addAll(app.savedPlaces.getRecents())
    }.distinctBy { it.id }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.no_results))

        results.take(6).forEach { place ->
            val rowBuilder = Row.Builder()
                .setTitle(place.name)
                .setOnClickListener {
                    app.navEngine.previewRouteTo(place, autoStart = true)
                    screenManager.pop()
                }
            if (place.address.isNotBlank()) {
                rowBuilder.addText(place.address)
            }
            listBuilder.addItem(rowBuilder.build())
        }

        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                if (searchText.length >= 3) performSearch(searchText)
            }

            override fun onSearchSubmitted(searchText: String) {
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
        isLoading = true
        invalidate()
        scope.launch {
            app.navEngine.searchPlaces(query).onSuccess { found ->
                results = found
            }
            isLoading = false
            invalidate()
        }
    }
}
