package com.sahl.maps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Crash-proof Android Auto Favorite Categories ("Lists") screen built strictly on [ListTemplate]:
 * - Uses only standard [CarColor.DEFAULT] and vector [CarIconCache] drawables
 * - Dynamically caps rows to minOf(ConstraintManager host limit, 6)
 * - Counts only valid places (finite coords, non-blank title)
 * - Tapping any category opens [CarFavoritesScreen] filtered to that list for 1-tap navigation
 */
class CarFavoriteCategoriesScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val favoritesProvider: () -> List<PlaceResult> = { app.savedPlaces.getFavorites() },
    private val originProvider: () -> GeoPoint? = {
        CarPlaceRowFormatter.resolveValidOrigin(app.navEngine.state.value)
    }
) : Screen(carContext) {

    internal data class CategoryEntry(
        val name: String,
        val count: Int
    )

    private var collectScope: CoroutineScope? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = s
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
        val categories = prepareCategories(favoritesProvider(), maxItems)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_lists_empty))

        categories.forEach { cat ->
            val countText = if (cat.count == 1) {
                carContext.getString(R.string.car_list_count_one)
            } else {
                carContext.resources.getQuantityString(R.plurals.car_list_count_many_fmt, cat.count, cat.count)
            }
            val row = CarPlaceRowFormatter.buildListRowSafe(
                context = carContext,
                title = cat.name,
                subtitleLine1 = countText,
                subtitleLine2 = null,
                iconSpec = CarPlaceRowFormatter.IconSpec(R.drawable.ic_lists, CarColor.DEFAULT),
                onClick = {
                    screenManager.push(
                        CarFavoritesScreen(
                            carContext = carContext,
                            app = app,
                            homeProvider = { null },
                            workProvider = { null },
                            favoritesProvider = favoritesProvider,
                            originProvider = originProvider,
                            categoryFilter = cat.name
                        )
                    )
                }
            )
            listBuilder.addItem(row)
        }

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_lists_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }

    internal companion object {
        internal fun prepareCategories(
            favorites: List<PlaceResult>,
            maxItems: Int
        ): List<CategoryEntry> {
            val canonical = LinkedHashMap<String, String>()
            val counts = LinkedHashMap<String, Int>()
            for (fav in favorites) {
                if (!CarPlaceRowFormatter.isValidPlace(fav)) continue
                val clean = fav.effectiveFavoriteCategory
                if (clean.isEmpty()) continue
                val key = clean.lowercase(Locale.ROOT)
                canonical.putIfAbsent(key, clean)
                counts[key] = (counts[key] ?: 0) + 1
            }
            return canonical.entries
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
                .take(maxItems.coerceAtLeast(1))
                .map { (key, display) -> CategoryEntry(name = display, count = counts[key] ?: 0) }
        }
    }
}
