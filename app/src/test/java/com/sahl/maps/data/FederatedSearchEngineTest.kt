package com.sahl.maps.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FederatedSearchEngineTest {

    private val dohaCenter = GeoPoint(25.2854, 51.5310)

    @Test
    fun arabicNormalization_stripsDiacriticsAndNormalizesFormsWithSingleRetry() = runBlocking {
        val tomTomCalls = mutableListOf<Pair<String, String>>()
        val photonCalls = mutableListOf<String>()

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { q, _, lang, _ ->
                tomTomCalls.add(q to lang)
                if (q == "جامعه قطر") {
                    listOf(PlaceResult("tt1", "جامعة قطر", "الدفنة، الدوحة", GeoPoint(25.377, 51.491)))
                } else {
                    emptyList()
                }
            },
            photonProvider = { q, _ ->
                photonCalls.add(q)
                if (q == "جامعه قطر") {
                    listOf(
                        PlaceResult("ph1", "مكتبة جامعة قطر", "الدفنة", GeoPoint(25.378, 51.492)),
                        PlaceResult("ph2", "كلية الهندسة", "جامعة قطر", GeoPoint(25.379, 51.493))
                    )
                } else {
                    emptyList()
                }
            },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val update = engine.search(
            "جَامِعَةُ قَطَر",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "test-key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )

        // Script-aware language must be "ar"
        assertTrue(tomTomCalls.all { it.second == "ar" })
        // Initial raw query + 1 normalized retry ("جامعه قطر")
        assertEquals(2, tomTomCalls.size)
        assertEquals("جامعه قطر", tomTomCalls[1].first)
        assertEquals(2, photonCalls.size)
        assertEquals(3, update.results.size)
    }

    @Test
    fun crossEngine100mDedup_keepsRicherAddressAndNeverDuplicatesTitleIntoSubtitle() = runBlocking {
        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                listOf(
                    PlaceResult("tt1", "Al Bidda Park", "", GeoPoint(25.29800, 51.51900)),
                    PlaceResult("tt2", "Souq Waqif", "Souq Waqif", GeoPoint(25.28670, 51.53340))
                )
            },
            photonProvider = { _, _ ->
                listOf(
                    // Within 100m of tt1 with Arabic/normalized same name & richer address
                    PlaceResult("ph1", "Al Bidda Park", "Corniche Street, Doha, Qatar", GeoPoint(25.29815, 51.51910), category = "park")
                )
            },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val update = engine.search(
            "Al Bidda",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )

        assertEquals(2, update.results.size)
        val bidda = update.results.first { it.name == "Al Bidda Park" }
        assertEquals("Corniche Street, Doha, Qatar", bidda.address)
        assertEquals("park", bidda.category)

        val souq = update.results.first { it.name == "Souq Waqif" }
        // Title must never be duplicated into subtitle
        assertEquals("", souq.address)
    }

    @Test
    fun ranking_pinsExactCoordFirstThenSavedThenRelevanceAndProximity() = runBlocking {
        val savedHome = PlaceResult("home", "Katara Home", "Katara District", GeoPoint(25.359, 51.525))
        val engine = FederatedSearchEngine(
            localPlacesProvider = { listOf(savedHome) },
            tomTomProvider = { _, _, _, _ ->
                listOf(
                    PlaceResult("far_city", "London", "United Kingdom", GeoPoint(51.5072, -0.1276)),
                    PlaceResult("near_cafe", "London Cafe", "Doha", GeoPoint(25.2860, 51.5320))
                )
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        // 1. Exact coordinate + Saved match: exact coord #1, saved/remote ordered properly
        val exactUpdate = engine.search(
            "25.300015, 51.505045",
            SearchContext(userLocation = dohaCenter, tomtomApiKey = "key", isOnline = false)
        )
        assertTrue(SearchCoordinateHelper.isExactCoordPlace(exactUpdate.results[0]))
        assertEquals(25.300015, exactUpdate.results[0].point.lat, 0.0)

        // 2. Exact-match distant major city ("London") remains findable above partial nearby match
        val cityUpdate = engine.search(
            "London",
            SearchContext(userLocation = dohaCenter, tomtomApiKey = "key", isOnline = true)
        )
        assertEquals("London", cityUpdate.results[0].name)
        assertEquals("London Cafe", cityUpdate.results[1].name)

        // 3. Saved place surfaces at #1 when no exact coord is present
        val savedUpdate = engine.search(
            "Katara",
            SearchContext(userLocation = dohaCenter, tomtomApiKey = "", isOnline = false)
        )
        assertEquals("home", savedUpdate.results[0].id)
    }

    @Test
    fun nominatimGateAndGooglePlacesToggle_respectStrictConditions() = runBlocking {
        var nominatimCalls = 0
        var googleCalls = 0

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                listOf(
                    PlaceResult("1", "City Center", "Doha", GeoPoint(25.32, 51.53)),
                    PlaceResult("2", "City Center Mall", "Doha", GeoPoint(25.321, 51.531))
                )
            },
            photonProvider = { _, _ ->
                listOf(PlaceResult("3", "City Center Tower", "Doha", GeoPoint(25.322, 51.532)))
            },
            nominatimProvider = { _, _ ->
                nominatimCalls++
                emptyList()
            },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                emptyList()
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        // Parallel Nominatim always runs alongside TomTom+Photon in ALL_COMBINED; blank Google key => 0 Google calls
        engine.search(
            "City Center",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt",
                googlePlacesApiKey = "",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )
        assertEquals(1, nominatimCalls)
        assertEquals(0, googleCalls)

        // Address-like query + non-blank Google key in ALL_COMBINED => Nominatim + Google both called
        engine.search(
            "Corniche Street 12",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt",
                googlePlacesApiKey = "gp-key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )
        assertEquals(2, nominatimCalls)
        assertEquals(1, googleCalls)
    }

    @Test
    fun ranking_numberedBuildingOutranksGenericDistrictAndBiasFollowsNonQatarLocation() = runBlocking {
        val ranked = FederatedSearchEngine.rankRemoteResults(
            places = listOf(
                PlaceResult("gen", "Al Sadd", "Doha, Qatar", GeoPoint(25.2855, 51.5010)),
                PlaceResult("bld", "Hamad Medical City Building 329", "Al Sadd, Doha", GeoPoint(25.2925, 51.5012))
            ),
            query = "Hamad Medical City Building 329",
            biasPoint = dohaCenter
        )
        assertEquals("bld", ranked.first().id)

        // Dynamic global bias: Riyadh coordinates and countryCode="SA" forwarded cleanly
        val riyadh = GeoPoint(24.7136, 46.6753)
        var capturedPoint: GeoPoint? = null
        var capturedCountry: String? = null
        val globalEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, near, _, _ ->
                capturedPoint = near
                listOf(PlaceResult("riy1", "Kingdom Centre", "Riyadh, Saudi Arabia", GeoPoint(24.7114, 46.6744)))
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            tomTomLocalProvider = { _, near, _, _, cc ->
                capturedPoint = near
                capturedCountry = cc
                listOf(PlaceResult("riy1", "Kingdom Centre", "Riyadh, Saudi Arabia", GeoPoint(24.7114, 46.6744)))
            }
        )
        val res = globalEngine.search(
            "Kingdom Centre",
            SearchContext(userLocation = riyadh, tomtomApiKey = "key", isOnline = true, countryCode = "SA")
        )
        assertEquals(riyadh, capturedPoint)
        assertEquals("SA", capturedCountry)
        assertEquals("riy1", res.results.first().id)

        val url = TomTomClient.buildSearchUrl("Kingdom Centre", riyadh, "en-US", "key", "SA")
        assertTrue(url.contains("idxSet=POI,PAD,Addr,Str,Geo"))
        assertTrue(url.contains("lat=24.7136"))
        assertTrue(url.contains("lon=46.6753"))
    }
}
