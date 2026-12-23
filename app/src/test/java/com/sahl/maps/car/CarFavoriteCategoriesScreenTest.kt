package com.sahl.maps.car

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.CarColor
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.NavigationEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarFavoriteCategoriesScreenTest {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    private val dohaGps = GeoPoint(25.2854, 51.5310)
    private val allowedStandardColorTypes = setOf(
        CarColor.TYPE_DEFAULT,
        CarColor.TYPE_PRIMARY,
        CarColor.TYPE_GREEN,
        CarColor.TYPE_YELLOW
    )

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun setUp() {
        CarIconCache.clear()
        baseContext = RuntimeEnvironment.getApplication()
        baseContext.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        CarIconCache.clear()
    }

    private fun createTestSahlMapsApp(ctx: Context): SahlMapsApp {
        val sahlApp = SahlMapsApp()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(sahlApp, ctx)

        val prefs = MapsPrefs(ctx)
        val savedPlaces = SavedPlacesStore(ctx)
        val roadReports = RoadReportsStore(ctx)
        val cameraStore = CameraStore(ctx)
        val navEngine = NavigationEngine(
            appContext = ctx,
            prefs = prefs,
            savedPlaces = savedPlaces,
            enableVoice = false,
            roadReports = roadReports,
            cameraStore = cameraStore
        )

        fun setField(name: String, value: Any) {
            SahlMapsApp::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(sahlApp, value)
            }
        }
        setField("prefs", prefs)
        setField("savedPlaces", savedPlaces)
        setField("roadReports", roadReports)
        setField("cameraStore", cameraStore)
        setField("navEngine", navEngine)
        return sahlApp
    }

    private fun createCarContext(locale: Locale = Locale.ENGLISH, apiLevel: Int = 7): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        val localizedBase = if (locale == Locale.ENGLISH) {
            baseContext
        } else {
            val cfg = Configuration(baseContext.resources.configuration).apply {
                setLocale(locale)
            }
            baseContext.createConfigurationContext(cfg)
        }
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, localizedBase)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    private fun place(
        id: String,
        name: String,
        favoriteCategory: String = "",
        lat: Double = 25.3180,
        lon: Double = 51.5290
    ) = PlaceResult(
        id = id,
        name = name,
        address = "Al Corniche St, Doha, Qatar",
        point = GeoPoint(lat, lon),
        favoriteCategory = favoriteCategory
    )

    private fun assertSafeListTemplate(template: ListTemplate) {
        assertNotNull("Template must serialize cleanly via Bundleable", Bundleable.create(template))
        template.actionStrip?.actions?.forEach { action ->
            assertEquals(
                "ActionStrip buttons must use CarColor.DEFAULT background",
                CarColor.DEFAULT,
                action.backgroundColor
            )
        }
        val items = template.singleList?.items.orEmpty()
        assertTrue("Row count must be strictly <= 6, got ${items.size}", items.size <= 6)
        items.forEach { item ->
            val row = item as Row
            assertTrue("Row title must not be blank", row.title.toString().isNotBlank())
            assertTrue("Row must have <= 2 text lines", row.texts.size <= 2)
            row.image?.tint?.let { tint ->
                assertTrue("Icon tint must be standard CarColor", tint.type in allowedStandardColorTypes)
            }
        }
    }

    @Test
    fun emptyFavoritesAndCategories_hidesListsActionAndRendersCleanEmptyListTemplates() {
        val carContext = createCarContext()

        val favScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { null },
            workProvider = { null },
            favoritesProvider = { emptyList() },
            originProvider = { dohaGps }
        )
        val favTemplate = favScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(favTemplate)
        val actions = favTemplate.actionStrip?.actions.orEmpty()
        assertEquals("Only Recents action should show when no custom categories exist", 1, actions.size)
        assertEquals(carContext.getString(R.string.car_recents_label), actions[0].title.toString())

        val catScreen = CarFavoriteCategoriesScreen(
            carContext = carContext,
            app = app,
            favoritesProvider = { emptyList() },
            originProvider = { dohaGps }
        )
        val catTemplate = catScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(catTemplate)
        assertTrue(catTemplate.singleList!!.items.isEmpty())
    }

    @Test
    fun nullGpsAndMultipleCategories_rendersListsActionCategoryCountsAndFilteredSubscreenSafely() {
        val carContext = createCarContext()
        val favs = listOf(
            place("1", "MOI HQ", favoriteCategory = "Qatar Government"),
            place("2", "Traffic Dept", favoriteCategory = "Qatar Government"),
            place("3", "Clinic", favoriteCategory = "Services"),
            place("4", "Office Annex", favoriteCategory = "Work"),
            place("5", "Souq Waqif", favoriteCategory = "")
        )

        val favScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { null },
            workProvider = { null },
            favoritesProvider = { favs },
            originProvider = { null }
        )
        val favTemplate = favScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(favTemplate)
        val actions = favTemplate.actionStrip?.actions.orEmpty()
        assertEquals("Lists + Recents actions expected", 2, actions.size)
        assertEquals(carContext.getString(R.string.car_lists_action), actions[0].title.toString())
        assertNotNull("Second action must carry Recents icon without extra custom title", actions[1].icon)
        // First row badge shows custom category when GPS is null
        val firstFavRow = favTemplate.singleList!!.items[0] as Row
        assertEquals("Qatar Government", firstFavRow.texts[0].toString())

        val catScreen = CarFavoriteCategoriesScreen(
            carContext = carContext,
            app = app,
            favoritesProvider = { favs },
            originProvider = { null }
        )
        val catTemplate = catScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(catTemplate)
        val catRows = catTemplate.singleList!!.items.map { it as Row }
        assertEquals(3, catRows.size)
        assertEquals("Qatar Government", catRows[0].title.toString())
        assertEquals("2 places", catRows[0].texts[0].toString())
        assertEquals("Services", catRows[1].title.toString())
        assertEquals("1 place", catRows[1].texts[0].toString())
        assertEquals("Work", catRows[2].title.toString())
        assertEquals("1 place", catRows[2].texts[0].toString())

        // Filtered category sub-screen with null GPS
        val filteredScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { place("home", "My Villa") },
            workProvider = { place("work", "My Office") },
            favoritesProvider = { favs },
            originProvider = { null },
            categoryFilter = "Qatar Government"
        )
        val filteredTemplate = filteredScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(filteredTemplate)
        assertEquals("Qatar Government", filteredTemplate.title.toString())
        val filteredRows = filteredTemplate.singleList!!.items.map { it as Row }
        assertEquals("Filtered list must only contain Qatar Government places", 2, filteredRows.size)
        assertEquals("MOI HQ", filteredRows[0].title.toString())
        assertEquals("Traffic Dept", filteredRows[1].title.toString())
    }

    @Test
    fun twentyFiveItemsAndManyCategories_strictlyCappedAtSixInEnglishAndArabic() {
        val twentyFive = (1..25).map { idx ->
            place(
                id = "p_$idx",
                name = "Place $idx",
                favoriteCategory = "List ${(idx % 10) + 1}",
                lat = 25.2854 + idx * 0.001,
                lon = 51.5310 + idx * 0.001
            )
        }
        val twentyFiveInOneCategory = (1..25).map { idx ->
            place(
                id = "q_$idx",
                name = "Gov Center $idx",
                favoriteCategory = "Qatar Government",
                lat = 25.2854 + idx * 0.001,
                lon = 51.5310 + idx * 0.001
            )
        }

        val arCarContext = createCarContext(locale = Locale("ar"))

        val catScreen = CarFavoriteCategoriesScreen(
            carContext = arCarContext,
            app = app,
            favoritesProvider = { twentyFive },
            originProvider = { dohaGps }
        )
        val catTemplate = catScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(catTemplate)
        assertEquals(6, catTemplate.singleList!!.items.size)
        assertEquals("قوائم المفضّلة", catTemplate.title.toString())

        val filteredScreen = CarFavoritesScreen(
            carContext = arCarContext,
            app = app,
            favoritesProvider = { twentyFiveInOneCategory },
            originProvider = { dohaGps },
            categoryFilter = "Qatar Government"
        )
        val filteredTemplate = filteredScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(filteredTemplate)
        assertEquals(6, filteredTemplate.singleList!!.items.size)
    }

    @Test
    fun carSearchScreen_emptySearchTemplateExcludesHomeAndWork() {
        val carContext = createCarContext()
        app.savedPlaces.home = place("home_1", "My Villa", lat = 25.2600, lon = 51.4900)
        app.savedPlaces.work = place("work_1", "West Bay Tower", lat = 25.3200, lon = 51.5300)
        app.savedPlaces.addRecent(app.savedPlaces.home!!)
        app.savedPlaces.addRecent(place("rec_1", "Villaggio Mall", lat = 25.2605, lon = 51.4422))
        app.savedPlaces.saveOrUpdateFavorite(place("fav_1", "Katara Beach", favoriteCategory = "Personal"))

        val searchScreen = CarSearchScreen(carContext, app)
        val template = searchScreen.onGetTemplate() as SearchTemplate
        assertNotNull(Bundleable.create(template))
        val rows = template.itemList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }
        assertEquals(listOf("Villaggio Mall", "Katara Beach"), titles)
        assertFalse(titles.any { it.contains("My Villa") || it.contains("West Bay Tower") })
    }
}
