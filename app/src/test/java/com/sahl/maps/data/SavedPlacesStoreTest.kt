package com.sahl.maps.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedPlacesStoreTest {

    private fun freshStore(): Pair<SavedPlacesStore, SharedPreferences> {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        return SavedPlacesStore(ctx) to prefs
    }

    @Test
    fun loadsLegacyFavoritesAndRecentsWithoutNewFields() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val legacyJson = """
            [
              {
                "id": "legacy_1",
                "name": "Building 316 · Street 340 · Zone 55",
                "address": "Doha, Qatar",
                "lat": 25.2854,
                "lon": 51.5310
              }
            ]
        """.trimIndent()
        prefs.edit()
            .putString("favorites", legacyJson)
            .putString("recents", legacyJson)
            .commit()

        val store = SavedPlacesStore(ctx)
        val favs = store.getFavorites()
        assertEquals(1, favs.size)
        assertEquals("legacy_1", favs[0].id)
        assertNull(favs[0].customName)
        assertEquals(PlaceCategory.FAVORITES, favs[0].savedCategory)
        assertNull(favs[0].note)
        assertEquals("Building 316 · Street 340 · Zone 55", favs[0].displayTitle)
        assertEquals(0, favs[0].visitCount)
        assertEquals(0L, favs[0].lastVisitedAt)

        val recs = store.getRecents()
        assertEquals(1, recs.size)
        assertEquals("legacy_1", recs[0].id)
    }

    @Test
    fun promotesRecentToCategorizedFavoriteWithCustomName() {
        val (store, _) = freshStore()
        val rawPlace = PlaceResult(
            id = "p_clinic",
            name = "Building 316 · Street 340 · Zone 55",
            address = "Street 340, Zone 55, Doha",
            point = GeoPoint(25.2911, 51.5022)
        )
        store.addRecent(rawPlace, nowMillis = 1_700_000_000_000L)
        store.addRecent(rawPlace, nowMillis = 1_700_000_060_000L)

        val recent = store.getRecents().first()
        assertEquals(2, recent.visitCount)
        assertEquals(1_700_000_060_000L, recent.lastVisitedAt)

        val saved = store.saveOrUpdateFavorite(
            place = recent,
            customName = "Hamad Clinic",
            category = PlaceCategory.SERVICES,
            note = "Gate 3 parking"
        )
        assertEquals("Hamad Clinic", saved.customName)
        assertEquals("Hamad Clinic", saved.displayTitle)
        assertEquals(PlaceCategory.SERVICES, saved.savedCategory)
        assertEquals("Gate 3 parking", saved.note)
        assertEquals(2, saved.visitCount)
        assertTrue(store.isFavorite(rawPlace))

        val loaded = store.findFavorite(rawPlace)
        assertNotNull(loaded)
        assertEquals("Hamad Clinic", loaded!!.displayTitle)
        assertEquals(PlaceCategory.SERVICES, loaded.savedCategory)
        assertEquals("Gate 3 parking", loaded.note)
    }

    @Test
    fun clearHistoryRemovesOnlyRecentsAndPreservesFavorites() {
        val (store, _) = freshStore()
        val home = PlaceResult("h1", "My Home", "Al Sadd", GeoPoint(25.27, 51.50))
        val work = PlaceResult("w1", "HMC", "Doha", GeoPoint(25.29, 51.51))
        val fav = PlaceResult("f1", "Souq Waqif", "Doha", GeoPoint(25.287, 51.533))
        val rec = PlaceResult("r1", "Villaggio Mall", "Aspire", GeoPoint(25.260, 51.442))

        store.home = home
        store.work = work
        store.saveOrUpdateFavorite(fav, customName = "Weekend Souq", category = PlaceCategory.FOOD, note = null)
        store.addRecent(rec, nowMillis = 1_700_000_100_000L)
        store.addRecent(fav, nowMillis = 1_700_000_200_000L)

        assertEquals(2, store.getRecents().size)
        store.clearHistory()

        assertTrue(store.getRecents().isEmpty())
        assertEquals(1, store.getFavorites().size)
        assertEquals("Weekend Souq", store.getFavorites()[0].displayTitle)
        assertEquals(PlaceCategory.FOOD, store.getFavorites()[0].savedCategory)
        assertNotNull(store.home)
        assertNotNull(store.work)
        assertFalse(store.isFavorite(rec))
    }

    @Test
    fun filtersFavoritesByCategoryAndCountsCorrectly() {
        val (store, _) = freshStore()
        store.saveOrUpdateFavorite(
            PlaceResult("a", "Place A", "Addr A", GeoPoint(25.20, 51.50)),
            category = PlaceCategory.WORK
        )
        store.saveOrUpdateFavorite(
            PlaceResult("b", "Place B", "Addr B", GeoPoint(25.21, 51.51)),
            category = PlaceCategory.WORK
        )
        store.saveOrUpdateFavorite(
            PlaceResult("c", "Place C", "Addr C", GeoPoint(25.22, 51.52)),
            category = PlaceCategory.FOOD
        )
        store.saveOrUpdateFavorite(
            PlaceResult("d", "Place D", "Addr D", GeoPoint(25.23, 51.53)),
            category = PlaceCategory.FAMILY
        )

        assertEquals(4, store.getFavoritesByCategory(null).size)
        assertEquals(2, store.getFavoritesByCategory(PlaceCategory.WORK).size)
        assertEquals(1, store.getFavoritesByCategory(PlaceCategory.FOOD).size)
        assertEquals(1, store.getFavoritesByCategory(PlaceCategory.FAMILY).size)
        assertEquals(0, store.getFavoritesByCategory(PlaceCategory.TRAVEL).size)

        val counts = store.countByCategory()
        assertEquals(2, counts[PlaceCategory.WORK])
        assertEquals(1, counts[PlaceCategory.FOOD])
        assertEquals(1, counts[PlaceCategory.FAMILY])
        assertEquals(0, counts[PlaceCategory.FAVORITES])
        assertEquals(0, counts[PlaceCategory.TRAVEL])
        assertEquals(0, counts[PlaceCategory.SERVICES])
    }

    @Test
    fun searchPlacesFindsMatchesAcrossNameCustomNameAddressNoteAndCategory() {
        val (store, _) = freshStore()
        store.saveOrUpdateFavorite(
            place = PlaceResult("f_clinic", "Hamad General", "Al Rayyan Road, Doha", GeoPoint(25.29, 51.50)),
            customName = "Dad Clinic",
            category = PlaceCategory.SERVICES,
            note = "Basement gate 3 parking",
            favoriteCategory = "Medical"
        )
        store.saveOrUpdateFavorite(
            place = PlaceResult("f_souq", "سوق واقف", "الدوحة قطر", GeoPoint(25.287, 51.533)),
            customName = "Weekend Souq",
            category = PlaceCategory.FOOD,
            note = "Best karak near falcon square",
            favoriteCategory = "Dining"
        )

        assertEquals("f_clinic", store.searchPlaces("Hamad").firstOrNull()?.id)
        assertEquals("f_clinic", store.searchPlaces("Dad Clinic").firstOrNull()?.id)
        assertEquals("f_clinic", store.searchPlaces("Rayyan").firstOrNull()?.id)
        assertEquals("f_clinic", store.searchPlaces("Basement").firstOrNull()?.id)
        assertEquals("f_clinic", store.searchPlaces("Medical").firstOrNull()?.id)
        assertEquals("f_souq", store.searchPlaces("سوق").firstOrNull()?.id)
        assertEquals("f_souq", store.searchPlaces("karak").firstOrNull()?.id)
        assertEquals("f_souq", store.searchPlaces("Dining").firstOrNull()?.id)
    }
}
