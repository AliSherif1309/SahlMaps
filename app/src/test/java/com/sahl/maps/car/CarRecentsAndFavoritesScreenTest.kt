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
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.PlaceCategory
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.NavigationEngine
import java.util.Locale
import java.util.TimeZone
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarRecentsAndFavoritesScreenTest {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    private val dohaGps = GeoPoint(25.2854, 51.5310)
    private val fixedNowMs = 1_760_000_000_000L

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
        address: String = "Al Corniche St, West Bay, Doha, 12345, State of Qatar",
        lat: Double = 25.3180,
        lon: Double = 51.5290,
        category: String? = null,
        savedCategory: PlaceCategory = PlaceCategory.FAVORITES,
        lastVisitedAt: Long = 0L
    ) = PlaceResult(
        id = id,
        name = name,
        address = address,
        point = GeoPoint(lat, lon),
        category = category,
        savedCategory = savedCategory,
        lastVisitedAt = lastVisitedAt
    )

    private fun assertSafeListTemplate(template: ListTemplate) {
        assertNotNull("Template must serialize cleanly via Bundleable", Bundleable.create(template))
        val strip = template.actionStrip
        if (strip != null) {
            strip.actions.forEach { action ->
                assertEquals(
                    "Non-primary ActionStrip button must not set custom background color",
                    CarColor.DEFAULT,
                    action.backgroundColor
                )
            }
        }
        val items = template.singleList?.items.orEmpty()
        assertTrue("Row count must be strictly <= 6, got ${items.size}", items.size <= 6)
        items.forEach { item ->
            val row = item as Row
            assertNotNull("Row title must be present", row.title)
            assertTrue("Row title must not be blank", row.title.toString().isNotBlank())
            assertTrue("Row must have strictly <= 2 text lines, got ${row.texts.size}", row.texts.size <= 2)
            row.image?.let { img ->
                assertEquals("Row image must use Row.IMAGE_TYPE_ICON", Row.IMAGE_TYPE_ICON, row.rowImageType)
                val tint = img.tint
                if (tint != null) {
                    assertTrue(
                        "Row icon tint must be a standard CarColor, got type=${tint.type}",
                        tint.type in allowedStandardColorTypes
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Edge Case 1: Empty list (0 items)
    // -------------------------------------------------------------------------

    @Test
    fun edgeCase1_emptyRecentsAndFavorites_renderCleanEmptyListTemplate() {
        val carContext = createCarContext()

        val recentsScreen = CarRecentsScreen(
            carContext = carContext,
            app = app,
            recentsProvider = { emptyList() },
            originProvider = { dohaGps },
            nowProvider = { fixedNowMs }
        )
        val recentsTemplate = recentsScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(recentsTemplate)
        assertTrue(recentsTemplate.singleList!!.items.isEmpty())
        assertEquals(
            carContext.getString(R.string.car_no_recents),
            recentsTemplate.singleList!!.noItemsMessage.toString()
        )

        val favoritesScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { null },
            workProvider = { null },
            favoritesProvider = { emptyList() },
            originProvider = { dohaGps }
        )
        val favoritesTemplate = favoritesScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(favoritesTemplate)
        assertTrue(favoritesTemplate.singleList!!.items.isEmpty())
        assertEquals(
            carContext.getString(R.string.car_no_favorites),
            favoritesTemplate.singleList!!.noItemsMessage.toString()
        )
    }

    // -------------------------------------------------------------------------
    // Edge Case 2: GPS = null (location off / no fix)
    // -------------------------------------------------------------------------

    @Test
    fun edgeCase2_nullGps_recentsFavoritesAndPlaceListNeverThrowDistanceSpanCrash() {
        val carContext = createCarContext()
        val sampleRecent = place(
            id = "r1",
            name = "Souq Waqif",
            address = "Al Souq St, Doha, Qatar",
            lastVisitedAt = fixedNowMs - 2L * 3_600_000L
        )
        val sampleHome = place(
            id = "h1",
            name = "Al Waab Villa",
            address = "Al Waab St, Doha, State of Qatar"
        )

        val recentsScreen = CarRecentsScreen(
            carContext = carContext,
            app = app,
            recentsProvider = { listOf(sampleRecent) },
            originProvider = { null },
            nowProvider = { fixedNowMs }
        )
        val recentsTemplate = recentsScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(recentsTemplate)
        val rRow = recentsTemplate.singleList!!.items.single() as Row
        assertEquals("Souq Waqif", rRow.title.toString())
        assertEquals(2, rRow.texts.size)
        assertEquals("2h ago", rRow.texts[0].toString())
        assertFalse("Country tail must be stripped", rRow.texts[1].toString().contains("Qatar", ignoreCase = true))

        val favoritesScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { sampleHome },
            workProvider = { null },
            favoritesProvider = { listOf(sampleRecent) },
            originProvider = { null }
        )
        val favoritesTemplate = favoritesScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(favoritesTemplate)
        assertEquals(2, favoritesTemplate.singleList!!.items.size)
        val hRow = favoritesTemplate.singleList!!.items[0] as Row
        assertEquals("Home", hRow.texts[0].toString())
        val fRow = favoritesTemplate.singleList!!.items[1] as Row
        assertEquals("Saved", fRow.texts[0].toString())

        // CarPlaceListScreen MUST fall back cleanly from PlaceListNavigationTemplate to ListTemplate when GPS is null
        val placeListScreen = CarPlaceListScreen(
            carContext = carContext,
            app = app,
            title = "Mosques",
            staticPlaces = listOf(sampleRecent),
            originProvider = { null }
        )
        val fallbackTemplate = placeListScreen.onGetTemplate()
        assertTrue(
            "PlaceListScreen must fall back to ListTemplate when GPS is null",
            fallbackTemplate is ListTemplate
        )
        assertSafeListTemplate(fallbackTemplate as ListTemplate)
    }

    // -------------------------------------------------------------------------
    // Edge Case 3: Valid Doha GPS + 25 items (strict cap <= 6, newest-first preserved)
    // -------------------------------------------------------------------------

    @Test
    fun edgeCase3_dohaGpsWith25Items_capsAtSixAndPreservesNewestFirstAndPinning() {
        val carContext = createCarContext()
        // Build 25 items in oldest-first order to prove sorting newest-first happens BEFORE capping
        val twentyFiveRecents = (1..25).map { idx ->
            place(
                id = "rec_$idx",
                name = "Doha Place $idx",
                address = "Street $idx, West Bay, 12345, Qatar",
                lat = 25.2854 + idx * 0.002,
                lon = 51.5310 + idx * 0.002,
                lastVisitedAt = fixedNowMs - (26 - idx) * 60_000L // idx 25 is newest (1m ago -> Just now)
            )
        }

        val recentsScreen = CarRecentsScreen(
            carContext = carContext,
            app = app,
            recentsProvider = { twentyFiveRecents },
            originProvider = { dohaGps },
            nowProvider = { fixedNowMs }
        )
        val recentsTemplate = recentsScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(recentsTemplate)
        val recRows = recentsTemplate.singleList!!.items.map { it as Row }
        assertEquals(6, recRows.size)
        assertEquals("Doha Place 25", recRows[0].title.toString())
        assertEquals("Doha Place 24", recRows[1].title.toString())
        assertEquals("Doha Place 20", recRows[5].title.toString())
        assertTrue(
            "Newest row line 1 should contain live distance and Just now, got: ${recRows[0].texts[0]}",
            recRows[0].texts[0].toString().contains("km") && recRows[0].texts[0].toString().contains("Just now")
        )
        assertEquals("Street 25, West Bay", recRows[0].texts[1].toString())

        // 25 favorites + Home & Work -> strictly capped at 6 with Home/Work pinned at 0 and 1
        val home = place("home", "My Villa", "Al Waab St, Al Waab, Qatar", lat = 25.2600, lon = 51.4900)
        val work = place("work", "West Bay Tower", "Al Corniche St, West Bay, Qatar", lat = 25.3200, lon = 51.5300)
        val favoritesScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { home },
            workProvider = { work },
            favoritesProvider = { twentyFiveRecents },
            originProvider = { dohaGps }
        )
        val favTemplate = favoritesScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(favTemplate)
        val favRows = favTemplate.singleList!!.items.map { it as Row }
        assertEquals(6, favRows.size)
        assertEquals("My Villa", favRows[0].title.toString())
        assertTrue(favRows[0].texts[0].toString().contains("Home"))
        assertTrue(favRows[0].texts[0].toString().contains("km"))
        assertEquals("West Bay Tower", favRows[1].title.toString())
        assertTrue(favRows[1].texts[0].toString().contains("Work"))
        assertEquals("Doha Place 1", favRows[2].title.toString())
        assertTrue(favRows[2].texts[0].toString().contains("Saved"))

        // CarPlaceListScreen with valid Doha GPS + 25 items uses PlaceListNavigationTemplate capped at 6
        val placeListScreen = CarPlaceListScreen(
            carContext = carContext,
            app = app,
            title = "Fuel",
            staticPlaces = twentyFiveRecents,
            originProvider = { dohaGps }
        )
        val navPlaceTemplate = placeListScreen.onGetTemplate()
        assertTrue(navPlaceTemplate is PlaceListNavigationTemplate)
        val navPlaceRows = (navPlaceTemplate as PlaceListNavigationTemplate).itemList!!.items.map { it as Row }
        assertEquals(6, navPlaceRows.size)
        navPlaceRows.forEach { row ->
            assertTrue("PlaceList row must have <= 2 text lines", row.texts.size <= 2)
            assertTrue(
                "PlaceList row line 1 must carry DistanceSpan",
                row.texts[0].spans.isNotEmpty()
            )
            assertNotNull("PlaceList row must include Place metadata", row.metadata?.place)
            assertEquals(
                "PlaceMarker must use standard CarColor.PRIMARY",
                CarColor.PRIMARY,
                row.metadata?.place?.marker?.color
            )
        }
    }

    // -------------------------------------------------------------------------
    // Edge Case 4: Mixed Arabic/English titles, blank addresses, and NaN coordinates
    // -------------------------------------------------------------------------

    @Test
    fun edgeCase4_mixedArabicEnglishBlankAddressAndNanCoords_filteredAndLocalizedSafely() {
        val mixedPlaces = listOf(
            place("bad_nan_lat", "Broken Lat", "Doha", lat = Double.NaN, lon = 51.53),
            place("bad_nan_lon", "Broken Lon", "Doha", lat = 25.28, lon = Double.NaN),
            place("bad_inf", "Infinite Coords", "Doha", lat = Double.POSITIVE_INFINITY, lon = 51.53),
            place("bad_oob", "Out of Range", "Doha", lat = 95.0, lon = 51.53),
            place("bad_blank", "   ", "Al Sadd St", lat = 25.28, lon = 51.53),
            place(
                id = "ar_mosque",
                name = "مسجد الإمام محمد بن عبد الوهاب",
                address = "",
                lat = 25.3130,
                lon = 51.5030,
                category = "mosque",
                lastVisitedAt = fixedNowMs - 30L * 60_000L
            ),
            place(
                id = "en_hosp",
                name = "Hamad General Hospital",
                address = "   ",
                lat = 25.2930,
                lon = 51.5020,
                category = "hospital",
                lastVisitedAt = fixedNowMs - 26L * 3_600_000L
            ),
            place(
                id = "ar_food",
                name = "مطعم الشام",
                address = "شارع السد، السد، 12345، دولة قطر",
                lat = 25.2810,
                lon = 51.5060,
                category = "restaurant",
                lastVisitedAt = fixedNowMs - 3L * 86_400_000L
            ),
            place(
                id = "en_fuel",
                name = "Woqod Lusail",
                address = "Lusail Blvd, Lusail, Qatar",
                lat = 25.4190,
                lon = 51.5150,
                category = "gas station",
                lastVisitedAt = fixedNowMs - 5L * 60_000L
            )
        )

        // Test under Arabic locale to verify AR localization & RTL safety
        val arCarContext = createCarContext(locale = Locale("ar"))
        val recentsScreen = CarRecentsScreen(
            carContext = arCarContext,
            app = app,
            recentsProvider = { mixedPlaces },
            originProvider = { dohaGps },
            nowProvider = { fixedNowMs }
        )
        val arTemplate = recentsScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(arTemplate)
        val rows = arTemplate.singleList!!.items.map { it as Row }
        assertEquals("All 5 malformed entries must be skipped leaving 4 valid places", 4, rows.size)
        // Newest-first: Woqod (5m), Mosque (30m), Hospital (Yesterday), Restaurant (3d)
        assertEquals("Woqod Lusail", rows[0].title.toString())
        assertEquals("مسجد الإمام محمد بن عبد الوهاب", rows[1].title.toString())
        assertEquals("Blank address should yield only 1 subtitle line", 1, rows[1].texts.size)
        assertTrue(
            "Arabic relative time expected on row 1, got: ${rows[1].texts[0]}",
            rows[1].texts[0].toString().contains("منذ")
        )
        assertEquals("Hamad General Hospital", rows[2].title.toString())
        assertEquals(1, rows[2].texts.size)
        assertTrue(
            "Arabic yesterday expected, got: ${rows[2].texts[0]}",
            rows[2].texts[0].toString().contains("أمس")
        )
        assertEquals("مطعم الشام", rows[3].title.toString())
        assertEquals(2, rows[3].texts.size)
        assertFalse("Arabic country tail must be stripped", rows[3].texts[1].toString().contains("قطر"))
        assertFalse("Postal code must be stripped", rows[3].texts[1].toString().contains("12345"))

        // Also test Favorites with the same mixed + malformed entries
        val favScreen = CarFavoritesScreen(
            carContext = arCarContext,
            app = app,
            homeProvider = { place("bad_home", "Home", "Doha", lat = Double.NaN, lon = 51.5) },
            workProvider = { place("bad_work", "   ", "Doha", lat = 25.28, lon = 51.5) },
            favoritesProvider = { mixedPlaces },
            originProvider = { dohaGps }
        )
        val arFavTemplate = favScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(arFavTemplate)
        assertEquals(4, arFavTemplate.singleList!!.items.size)
    }

    // -------------------------------------------------------------------------
    // Edge Case 5: Home & Work configured vs unconfigured in Favorites
    // -------------------------------------------------------------------------

    @Test
    fun edgeCase5_favoritesHomeAndWorkConfiguredVsUnconfigured() {
        val carContext = createCarContext()
        val home = place("home_1", "Pearl Residence", "Porto Arabia, The Pearl, Qatar", lat = 25.3680, lon = 51.5510)
        val work = place("work_1", "Lusail HQ", "Marina District, Lusail, Qatar", lat = 25.4100, lon = 51.5250)
        val fav1 = place("fav_1", "Katara Cultural Village", "Katara, Doha, Qatar", lat = 25.3590, lon = 51.5260)
        val favDupOfHome = home.copy(id = "home_1")

        // Configured: Home & Work pinned at 0 & 1, duplicate of Home in favorites deduplicated
        val configuredScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { home },
            workProvider = { work },
            favoritesProvider = { listOf(favDupOfHome, fav1) },
            originProvider = { dohaGps }
        )
        val configuredTemplate = configuredScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(configuredTemplate)
        val configuredRows = configuredTemplate.singleList!!.items.map { it as Row }
        assertEquals(3, configuredRows.size)
        assertEquals("Pearl Residence", configuredRows[0].title.toString())
        assertTrue(configuredRows[0].texts[0].toString().contains("Home"))
        assertEquals("Lusail HQ", configuredRows[1].title.toString())
        assertTrue(configuredRows[1].texts[0].toString().contains("Work"))
        assertEquals("Katara Cultural Village", configuredRows[2].title.toString())
        assertTrue(configuredRows[2].texts[0].toString().contains("Saved"))

        // Unconfigured: Home & Work null -> only saved favorites shown cleanly
        val unconfiguredScreen = CarFavoritesScreen(
            carContext = carContext,
            app = app,
            homeProvider = { null },
            workProvider = { null },
            favoritesProvider = { listOf(fav1) },
            originProvider = { dohaGps }
        )
        val unconfiguredTemplate = unconfiguredScreen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(unconfiguredTemplate)
        val unconfiguredRows = unconfiguredTemplate.singleList!!.items.map { it as Row }
        assertEquals(1, unconfiguredRows.size)
        assertEquals("Katara Cultural Village", unconfiguredRows[0].title.toString())
        assertTrue(unconfiguredRows[0].texts[0].toString().contains("Saved"))
    }

    // -------------------------------------------------------------------------
    // Defensive Guards: Per-Row Fallback, Icon Classification, Standard Colors, Safe Invalidate
    // -------------------------------------------------------------------------

    @Test
    fun defensiveRowFallback_recoversToMinimalTitleOnlyRowWhenFormattingFails() {
        val carContext = createCarContext()
        val p1 = place("ok", "Good Place", "Al Sadd St, Doha")
        val p2 = place("boom", "Fallback Place", "Corniche St, Doha")

        val screen = CarRecentsScreen(
            carContext = carContext,
            app = app,
            recentsProvider = { listOf(p1, p2) },
            originProvider = { dohaGps },
            nowProvider = { fixedNowMs }
        ).apply {
            richRowInterceptorForTest = { item ->
                if (item.id == "boom") throw IllegalStateException("Simulated formatting failure")
                Row.Builder().setTitle(item.name).addText("1.0 km").build()
            }
        }

        val template = screen.onGetTemplate() as ListTemplate
        assertSafeListTemplate(template)
        val rows = template.singleList!!.items.map { it as Row }
        assertEquals(2, rows.size)
        assertEquals("Good Place", rows[0].title.toString())
        assertEquals("Fallback Place", rows[1].title.toString())
        assertTrue("Fallback row should be minimal title-only", rows[1].texts.isEmpty())
    }

    @Test
    fun iconSpecAndStandardColorSanitizer_neverEmitCustomCarColors() {
        assertEquals(CarColor.DEFAULT, CarIconCache.sanitizeStandardColor(CarIconCache.GOLD_ACCENT))
        assertEquals(CarColor.DEFAULT, CarIconCache.sanitizeStandardColor(CarIconCache.EMERALD_ACCENT))
        assertEquals(CarColor.PRIMARY, CarIconCache.sanitizeStandardColor(CarColor.PRIMARY))
        assertEquals(CarColor.GREEN, CarIconCache.sanitizeStandardColor(CarColor.GREEN))
        assertEquals(CarColor.YELLOW, CarIconCache.sanitizeStandardColor(CarColor.YELLOW))

        val cases = listOf(
            place("1", "Villa", category = null) to CarPlaceRowFormatter.PlaceRole.HOME to R.drawable.ic_home,
            place("2", "Office", category = null) to CarPlaceRowFormatter.PlaceRole.WORK to R.drawable.ic_work,
            place("3", "Al Noor Mosque", category = "mosque") to CarPlaceRowFormatter.PlaceRole.RECENT to R.drawable.ic_mosque,
            place("4", "Hamad Hospital", category = "hospital") to CarPlaceRowFormatter.PlaceRole.RECENT to R.drawable.ic_hospital,
            place("5", "Woqod Station", category = "fuel") to CarPlaceRowFormatter.PlaceRole.RECENT to R.drawable.ic_fuel,
            place("6", "Shawarma House", category = "restaurant") to CarPlaceRowFormatter.PlaceRole.RECENT to R.drawable.ic_food,
            place("7", "Favorite Spot", category = null) to CarPlaceRowFormatter.PlaceRole.FAVORITE to R.drawable.ic_star,
            place("8", "Recent Spot", category = null) to CarPlaceRowFormatter.PlaceRole.RECENT to R.drawable.ic_recent_clock
        )
        cases.forEach { (pair, expectedRes) ->
            val (item, role) = pair
            val spec = CarPlaceRowFormatter.resolveIconSpec(item, role)
            assertEquals("Wrong icon for ${item.name}", expectedRes, spec.resId)
            assertTrue("Tint must be standard CarColor", spec.tint.type in allowedStandardColorTypes)
        }
    }

    @Test
    fun safeInvalidate_whenNotStartedOrFromBackgroundThread_neverThrows() {
        val carContext = createCarContext()
        val recentsScreen = CarRecentsScreen(carContext, app)
        val favoritesScreen = CarFavoritesScreen(carContext, app)

        // Newly constructed Screen is INITIALIZED (not STARTED) -> must be a safe no-op
        recentsScreen.notifyDataChanged()
        favoritesScreen.notifyDataChanged()

        // Calling from a background thread must also be completely safe
        val bgErrors = mutableListOf<Throwable>()
        val t = Thread {
            runCatching {
                recentsScreen.notifyDataChanged()
                favoritesScreen.notifyDataChanged()
            }.onFailure { bgErrors.add(it) }
        }
        t.start()
        t.join(2_000L)
        assertTrue("Background notifyDataChanged must not throw: $bgErrors", bgErrors.isEmpty())

        // Verify relative recency edge formatting with UTC timezone
        val tz = TimeZone.getTimeZone("UTC")
        assertEquals(
            "Just now",
            CarPlaceRowFormatter.formatRelativeRecency(carContext, fixedNowMs - 30_000L, fixedNowMs, tz)
        )
        assertEquals(
            "15m ago",
            CarPlaceRowFormatter.formatRelativeRecency(carContext, fixedNowMs - 15L * 60_000L, fixedNowMs, tz)
        )
        assertEquals(
            "Yesterday",
            CarPlaceRowFormatter.formatRelativeRecency(carContext, fixedNowMs - 26L * 3_600_000L, fixedNowMs, tz)
        )
    }
}
