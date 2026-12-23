package com.sahl.maps.data

import android.app.Application
import android.content.Context
import kotlinx.coroutines.test.runTest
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
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GoogleTakeoutImporterTest {

    private fun freshStore(): SavedPlacesStore {
        val ctx: Context = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()
        return SavedPlacesStore(ctx)
    }

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun rfc4180CsvParser_handlesMultilineQuotesEscapedQuotesBidiAndEmptyRows() {
        val csv = "\uFEFFTitle,Note,URL,Tags,Comment\r\n" +
            "\"Ministry of\nInterior \"\"HQ\"\"\",\u202DGate 2 entrance,https://www.google.com/maps/search/25.2912,51.5223,,\r\n" +
            ",,,,\r\n" +
            "\"7GP4+C9\",Main Clinic,https://www.google.com/maps/search/25.2854,51.5310,,\r\n" +
            "\"30°02'28.7\"\"N 31°16'52.6\"\"E\",Cairo Family Villa,https://maps.google.com/?q=30.0413,31.2813,,\r\n" +
            "Cute Cat,Ignore me,https://imgur.com/gallery/abc123,,\r\n" +
            "Design Board,,https://www.pinterest.com/pin/987654,,\r\n"

        val batch = GoogleTakeoutImporter.parseCsvList(csv, "Takeout/Saved/Qatar Government.csv")
        assertEquals(2, batch.skippedNonMapsRows)
        assertEquals(3, batch.candidates.size)

        val first = batch.candidates[0]
        assertEquals("Ministry of Interior \"HQ\"", first.name)
        assertEquals("Gate 2 entrance", first.note)
        assertEquals("Qatar Government", first.favoriteCategory)
        assertNotNull(first.point)
        assertEquals(25.2912, first.point!!.lat, 1e-4)
        assertEquals(51.5223, first.point!!.lon, 1e-4)

        val second = batch.candidates[1]
        assertEquals("Main Clinic", second.name)
        assertNull("Note promoted to name should not duplicate as note", second.note)
        assertEquals(25.2854, second.point!!.lat, 1e-4)

        val third = batch.candidates[2]
        assertEquals("Cairo Family Villa", third.name)
        assertEquals(30.0413, third.point!!.lat, 1e-4)
        assertEquals(31.2813, third.point!!.lon, 1e-4)
    }

    @Test
    fun urlFilterAndCoordinateExtraction_supportsAllGoogleMapsPatternsAndRejectsOthers() {
        assertTrue(GoogleTakeoutImporter.isGoogleMapsUrl("https://www.google.com/maps/place/Souq+Waqif"))
        assertTrue(GoogleTakeoutImporter.isGoogleMapsUrl("http://maps.google.com/?q=25.28,51.53"))
        assertTrue(GoogleTakeoutImporter.isGoogleMapsUrl("https://maps.app.goo.gl/abc123XYZ"))
        assertFalse(GoogleTakeoutImporter.isGoogleMapsUrl("https://imgur.com/a/123"))
        assertFalse(GoogleTakeoutImporter.isGoogleMapsUrl("https://www.pinterest.com/pin/456"))
        assertFalse(GoogleTakeoutImporter.isGoogleMapsUrl(""))

        val pSearch = GoogleTakeoutImporter.extractCoordinatesFromMapsUrl(
            "https://www.google.com/maps/search/25.2854,51.5310"
        )
        assertNotNull(pSearch)
        assertEquals(25.2854, pSearch!!.lat, 1e-5)
        assertEquals(51.5310, pSearch.lon, 1e-5)

        val pAt = GoogleTakeoutImporter.extractCoordinatesFromMapsUrl(
            "https://www.google.com/maps/@25.3180,51.5290,15z"
        )
        assertNotNull(pAt)
        assertEquals(25.3180, pAt!!.lat, 1e-5)
        assertEquals(51.5290, pAt.lon, 1e-5)

        val pBang = GoogleTakeoutImporter.extractCoordinatesFromMapsUrl(
            "https://www.google.com/maps/place/Katara/@25.3000,51.5000,14z/data=!3m1!4b1!4m5!3m4!1s0x3e45c5:0x99!8m2!3d25.3592!4d51.5261"
        )
        assertNotNull(pBang)
        // !3d!4d exact pin takes priority over @viewport
        assertEquals(25.3592, pBang!!.lat, 1e-5)
        assertEquals(51.5261, pBang.lon, 1e-5)

        val pQuery = GoogleTakeoutImporter.extractCoordinatesFromMapsUrl(
            "https://maps.google.com/?q=25.2605,51.4422"
        )
        assertNotNull(pQuery)
        assertEquals(25.2605, pQuery!!.lat, 1e-5)
        assertEquals(51.4422, pQuery.lon, 1e-5)
    }

    @Test
    fun csvFilenameToCategoryMapping_mapsCustomListsAndClearsGenericNames() {
        assertEquals("Work", GoogleTakeoutImporter.categoryFromCsvFilename("Takeout/Saved/Work.csv"))
        assertEquals("Personal", GoogleTakeoutImporter.categoryFromCsvFilename("Personal.csv"))
        assertEquals("Qatar Government", GoogleTakeoutImporter.categoryFromCsvFilename("Takeout/Saved/Qatar Government.csv"))
        assertEquals("Services", GoogleTakeoutImporter.categoryFromCsvFilename("Services.csv"))
        assertEquals("", GoogleTakeoutImporter.categoryFromCsvFilename("Takeout/Saved/Favourite places.csv"))
        assertEquals("", GoogleTakeoutImporter.categoryFromCsvFilename("Favorite places.csv"))
        assertEquals("", GoogleTakeoutImporter.categoryFromCsvFilename("Saved Places.json"))
        assertEquals("", GoogleTakeoutImporter.categoryFromCsvFilename("Saved Places.csv"))
        assertEquals("", GoogleTakeoutImporter.categoryFromCsvFilename("Default list.csv"))
    }

    @Test
    fun savedPlacesJsonParser_supportsLowercaseAndCapitalizedSchemasAndSwapsLngLat() {
        val json = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5330, 25.2870] },
                  "properties": {
                    "google_maps_url": "https://www.google.com/maps/place/Souq+Waqif/data=!4m2!3m1!1s0x3e45c5:0x111",
                    "location": {
                      "name": "Souq Waqif",
                      "address": "Al Souq St, Doha"
                    }
                  }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5260, 25.3590] },
                  "properties": {
                    "Title": "Katara Cultural Village",
                    "Google Maps URL": "https://maps.google.com/?cid=998877",
                    "Location": {
                      "Business Name": "Katara Cultural Village",
                      "Address": "Katara, Doha, Qatar"
                    },
                    "Comment": "Evening walk"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = GoogleTakeoutImporter.parseSavedPlacesJson(json)
        assertEquals(2, parsed.size)

        assertEquals("Souq Waqif", parsed[0].name)
        assertEquals("Al Souq St, Doha", parsed[0].address)
        assertEquals(25.2870, parsed[0].point!!.lat, 1e-5)
        assertEquals(51.5330, parsed[0].point!!.lon, 1e-5)
        assertEquals("", parsed[0].favoriteCategory)
        assertEquals("0x3e45c5:0x111", parsed[0].cid)

        assertEquals("Katara Cultural Village", parsed[1].name)
        assertEquals("Katara, Doha, Qatar", parsed[1].address)
        assertEquals("Evening walk", parsed[1].note)
        assertEquals(25.3590, parsed[1].point!!.lat, 1e-5)
        assertEquals(51.5260, parsed[1].point!!.lon, 1e-5)
    }

    @Test
    fun zipImport_scansJsonAndCsvsResolvesHexCidAndDeduplicatesNonDestructively() = runTest {
        val store = freshStore()
        // Pre-populate existing Home, Work, and an existing Favorite that MUST win
        store.home = PlaceResult("my_home", "My Villa", "Al Waab", GeoPoint(25.2600, 51.4900))
        store.work = PlaceResult("my_work", "Main Office", "West Bay", GeoPoint(25.3200, 51.5300))
        store.saveOrUpdateFavorite(
            PlaceResult(
                id = "gmaps_cid:0x3e45c5:0x1234abcd",
                name = "Existing Favorite",
                address = "Doha",
                point = GeoPoint(25.2900, 51.5100),
                favoriteCategory = "Personal"
            )
        )

        val zipBytes = buildZip(
            mapOf(
                "Takeout/Maps (your places)/Saved Places.json" to """
                    {
                      "type": "FeatureCollection",
                      "features": [
                        {
                          "type": "Feature",
                          "geometry": { "type": "Point", "coordinates": [51.5330, 25.2870] },
                          "properties": {
                            "google_maps_url": "https://www.google.com/maps/place/Souq+Waqif/data=!4m2!3m1!1s0x3e45c5:0xaaa",
                            "location": { "name": "Souq Waqif", "address": "Doha" }
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                "Takeout/Saved/Work.csv" to (
                    "Title,Note,URL,Tags,Comment\n" +
                        "West Bay Tower,,https://www.google.com/maps/search/25.3201,51.5300,,\n" + // Dup of Work (~11m)
                        "Lusail Branch,,https://www.google.com/maps/place/Lusail+Branch/data=!4m2!3m1!1s0x3e45c5:0xbbb,,\n" + // Hex-CID
                        "Unresolved Spot,,https://www.google.com/maps/place/Ghost+Spot/data=!4m2!3m1!1s0x3e45c5:0xdead,,\n"
                    ),
                "Takeout/Saved/Services.csv" to (
                    "Title,Note,URL,Tags,Comment\n" +
                        "Existing Dup,,https://www.google.com/maps/place/Existing/data=!4m2!3m1!1s0x3e45c5:0x1234abcd,,\n" + // Dup by CID
                        "7GP4+C9,Car Wash,https://www.google.com/maps/search/25.2750,51.5050,,\n"
                    ),
                "Takeout/Saved/Favourite places.csv" to (
                    "Title,Note,URL,Tags,Comment\n" +
                        "Souq Waqif,,https://www.google.com/maps/place/Souq+Waqif/data=!4m2!3m1!1s0x3e45c5:0xaaa,,\n" + // Cross-enriched from JSON
                        "Home Dup,,https://www.google.com/maps/search/25.2602,51.4900,,\n" // Dup of Home (~22m)
                    ),
                "Takeout/Saved/Images.csv" to (
                    "Title,Note,URL,Tags,Comment\n" +
                        "Wallpaper,,https://imgur.com/a/wallpaper,,\n" +
                        "Decor,,https://www.pinterest.com/pin/12345,,\n"
                    )
            )
        )

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val report = GoogleTakeoutImporter.importFromBytes(
            bytes = zipBytes,
            fileName = "takeout-20261223.zip",
            savedPlacesStore = store,
            linkResolver = { url ->
                when {
                    url.contains("0xbbb") -> LinkResolution.ExactCoordinate(GeoPoint(25.4100, 51.5250), "Lusail Branch")
                    else -> null
                }
            },
            placeTextSearcher = { _, _ -> null },
            rateLimitDelayMs = 0L,
            onProgress = { cur, total -> progressEvents.add(cur to total) }
        )

        // New unique places: Lusail Branch (Work), Car Wash (Services), Souq Waqif ("")
        assertEquals(3, report.importedCount)
        // Duplicates skipped: Work dup, Home dup, Existing CID dup, plus duplicate Souq Waqif from Saved Places.json
        assertTrue("Expected duplicates skipped >= 3, got ${report.skippedDuplicates}", report.skippedDuplicates >= 3)
        assertEquals(1, report.unresolvedCount)
        assertEquals(2, report.skippedNonMapsRows)
        assertEquals(setOf("Work", "Services"), report.categoriesImported)
        assertTrue("Expected progress events for Hex-CID resolution", progressEvents.isNotEmpty())

        // Existing Home, Work, and Favorite untouched
        assertEquals("My Villa", store.home?.name)
        assertEquals("Main Office", store.work?.name)
        val favs = store.getFavorites()
        assertEquals(4, favs.size) // 1 existing + 3 imported
        assertEquals("Personal", favs.first { it.name == "Existing Favorite" }.favoriteCategory)
        assertEquals("Work", favs.first { it.name == "Lusail Branch" }.favoriteCategory)
        assertEquals("Services", favs.first { it.name == "Car Wash" }.favoriteCategory)
        assertEquals("", favs.first { it.name == "Souq Waqif" }.favoriteCategory)

        // Verify custom category queries & CloudSync round-trip
        assertEquals(listOf("Personal", "Services", "Work"), store.getCustomCategories())
        val map = CloudSyncEngine.placeToFirestoreMap("fav_lusail", CloudSyncEngine.PlaceType.FAVORITE, favs.first { it.name == "Lusail Branch" })
        assertEquals("Work", map["favoriteCategory"])
        assertEquals("Work", map["category"])
        val parsedRemote = CloudSyncEngine.parseRemotePlace("fav_lusail", map)
        assertNotNull(parsedRemote)
        assertEquals("Work", parsedRemote!!.favoriteCategory)
    }

    @Test
    fun emptySearchHelpers_strictlyExcludeHomeAndWork() {
        val home = PlaceResult("h1", "My Villa", "Al Waab", GeoPoint(25.2600, 51.4900))
        val work = PlaceResult("w1", "West Bay HQ", "West Bay", GeoPoint(25.3200, 51.5300))
        val recent1 = PlaceResult("r1", "Villaggio Mall", "Aspire Zone", GeoPoint(25.2605, 51.4422))
        val fav1 = PlaceResult("f1", "Souq Waqif", "Doha", GeoPoint(25.2870, 51.5330), favoriteCategory = "Personal")

        // Phone empty search filter
        val phoneRecents = SavedPlacesStore.filterExcludingHomeAndWork(
            places = listOf(home, recent1, work),
            home = home,
            work = work
        )
        assertEquals(1, phoneRecents.size)
        assertEquals("Villaggio Mall", phoneRecents.single().name)

        // Android Auto empty search shortcuts
        val carShortcuts = com.sahl.maps.car.CarSearchScreen.buildEmptySearchShortcuts(
            home = home,
            work = work,
            recents = listOf(home, recent1),
            favorites = listOf(work, fav1),
            distanceFormatter = { "2.0 km" },
            categoryLabelFormatter = { it.effectiveFavoriteCategory.ifBlank { "Saved" } }
        )
        assertEquals(2, carShortcuts.size)
        assertEquals("Villaggio Mall", carShortcuts[0].title)
        assertEquals("Souq Waqif", carShortcuts[1].title)
        assertTrue(carShortcuts[1].subtitle.contains("Personal"))
        assertTrue(carShortcuts.none { it.place.id == "h1" || it.place.id == "w1" })
    }
}
