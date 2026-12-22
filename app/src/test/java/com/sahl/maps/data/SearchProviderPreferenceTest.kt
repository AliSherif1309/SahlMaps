package com.sahl.maps.data

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchProviderPreferenceTest {

    private val dohaCenter = GeoPoint(25.2854, 51.5310)

    @Test
    fun mapsPrefs_searchProviderDefaultsToGoogleAutoFallbackAndPersistsUnderSearchProviderKey() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        assertEquals("search_provider", MapsPrefs.KEY_SEARCH_PROVIDER)
        assertEquals(MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK, prefs.searchProvider)

        for (mode in MapsPrefs.SearchProvider.values()) {
            prefs.searchProvider = mode
            assertEquals(mode, MapsPrefs(ctx).searchProvider)
            assertEquals(
                mode.name,
                ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)
                    .getString(MapsPrefs.KEY_SEARCH_PROVIDER, null)
            )
        }

        // Unknown/corrupt persisted value safely falls back to default
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString(MapsPrefs.KEY_SEARCH_PROVIDER, "LEGACY_UNKNOWN")
            .commit()
        assertEquals(MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK, MapsPrefs(ctx).searchProvider)
    }

    @Test
    fun defaultGoogleAutoFallback_returnsGoogleOnlyResultsWithoutCallingFallbacksAndPreservesOrderAndAddress() = runBlocking {
        var googleCalls = 0
        var tomTomCalls = 0
        var photonCalls = 0
        var nominatimCalls = 0

        val googleResult1 = PlaceResult(
            id = "gplaces:med_comm_hq",
            name = "Medical Commission Department",
            address = "Al Muntazah, Doha, Qatar",
            point = GeoPoint(25.2680, 51.5220)
        )
        val googleResult2 = PlaceResult(
            id = "gplaces:med_comm_clinic",
            name = "Medical Commission",
            address = "Al Gharrafa, Doha, Qatar",
            point = GeoPoint(25.3310, 51.4520)
        )

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                listOf(PlaceResult("tt1", "Medical Commission", "Doha", GeoPoint(25.2855, 51.5311)))
            },
            photonProvider = { _, _ ->
                photonCalls++
                listOf(PlaceResult("ph1", "Medical Commission (OSM)", "Old Airport", GeoPoint(25.2600, 51.5500)))
            },
            nominatimProvider = { _, _ ->
                nominatimCalls++
                listOf(PlaceResult("nom1", "Medical Commission Building", "Doha", GeoPoint(25.2700, 51.5200)))
            },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                listOf(googleResult1, googleResult2)
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val update = engine.search(
            "Medical Commission",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "google-key",
                isOnline = true
            )
        )

        assertEquals(1, googleCalls)
        assertEquals(0, tomTomCalls)
        assertEquals(0, photonCalls)
        assertEquals(0, nominatimCalls)

        // Exact Google-only list preserved in Google's native relevance order with full formatted address subtitles
        assertEquals(listOf("gplaces:med_comm_hq", "gplaces:med_comm_clinic"), update.results.map { it.id })
        assertEquals("Al Muntazah, Doha, Qatar", update.results[0].address)
        assertEquals("Al Gharrafa, Doha, Qatar", update.results[1].address)
    }

    @Test
    fun googleAutoFallback_fallsBackCleanlyOnHttp429_403_QuotaError_NetworkException_Empty_AndMissingKey() = runBlocking {
        val scenarios: List<Pair<String, suspend () -> List<PlaceResult>>> = listOf(
            "HTTP 429" to { throw GooglePlacesApiException(429, "RESOURCE_EXHAUSTED", "Too many requests") },
            "HTTP 403" to { throw GooglePlacesApiException(403, "PERMISSION_DENIED", "Forbidden") },
            "OVER_QUERY_LIMIT" to { throw GooglePlacesApiException(200, "OVER_QUERY_LIMIT", "Quota exceeded") },
            "Network exception" to { throw IOException("Connection reset") },
            "Empty list" to { emptyList() }
        )

        for ((label, googleBehavior) in scenarios) {
            var googleCalls = 0
            var tomTomCalls = 0
            var photonCalls = 0
            val engine = FederatedSearchEngine(
                localPlacesProvider = { emptyList() },
                tomTomProvider = { _, _, _, _ ->
                    tomTomCalls++
                    listOf(PlaceResult("tt_fb", "Medical Commission", "Al Muntazah, Doha", GeoPoint(25.268, 51.522)))
                },
                photonProvider = { _, _ ->
                    photonCalls++
                    listOf(PlaceResult("ph_fb", "Medical Commission OSM", "Doha", GeoPoint(25.269, 51.523)))
                },
                nominatimProvider = { _, _ -> emptyList() },
                googlePlacesProvider = { _, _, _, _ ->
                    googleCalls++
                    googleBehavior()
                },
                reverseGeocodeProvider = { _, _, _, _ -> null }
            )

            val update = engine.search(
                "Medical Commission",
                SearchContext(
                    userLocation = dohaCenter,
                    tomtomApiKey = "tt-key",
                    googlePlacesApiKey = "google-key",
                    isOnline = true,
                    searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
                )
            )
            assertEquals("Google should be attempted for $label", 1, googleCalls)
            assertEquals("TomTom fallback should run for $label", 1, tomTomCalls)
            assertEquals("OSM should not be called when TomTom fallback succeeds for $label", 0, photonCalls)
            assertEquals("TomTom fallback result expected for $label", listOf("tt_fb"), update.results.map { it.id })
        }

        // Missing Google key -> skips Google completely, falls back to TomTom -> then OSM if TomTom also empty
        var googleCallsNoKey = 0
        var tomTomCallsNoKey = 0
        var photonCallsNoKey = 0
        val cascadeEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCallsNoKey++
                emptyList()
            },
            photonProvider = { _, _ ->
                photonCallsNoKey++
                listOf(PlaceResult("ph_only", "Medical Commission", "Doha, Qatar", GeoPoint(25.268, 51.522)))
            },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ ->
                googleCallsNoKey++
                listOf(PlaceResult("gp_unused", "Unused", "Doha", dohaCenter))
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )
        val cascaded = cascadeEngine.search(
            "Medical Commission",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
            )
        )
        assertEquals(0, googleCallsNoKey)
        assertEquals(1, tomTomCallsNoKey)
        assertEquals(1, photonCallsNoKey)
        assertEquals(listOf("ph_only"), cascaded.results.map { it.id })
    }

    @Test
    fun parseGooglePlacesHttpResponse_detects429_403_QuotaErrors_AndKeepsFormattedAddress() {
        assertThrows(GooglePlacesApiException::class.java) {
            FederatedSearchEngine.parseGooglePlacesHttpResponse(
                429,
                """{"error":{"code":429,"message":"Quota exceeded","status":"RESOURCE_EXHAUSTED"}}"""
            )
        }
        assertThrows(GooglePlacesApiException::class.java) {
            FederatedSearchEngine.parseGooglePlacesHttpResponse(
                403,
                """{"error":{"code":403,"message":"API key invalid","status":"PERMISSION_DENIED"}}"""
            )
        }
        assertThrows(GooglePlacesApiException::class.java) {
            FederatedSearchEngine.parseGooglePlacesHttpResponse(
                200,
                """{"status":"OVER_QUERY_LIMIT","error_message":"Daily limit exceeded"}"""
            )
        }

        val ok = FederatedSearchEngine.parseGooglePlacesHttpResponse(
            200,
            """
            {
              "places": [
                {
                  "id": "ChIJ123",
                  "displayName": { "text": "Medical Commission" },
                  "formattedAddress": "Al Muntazah, Doha, Qatar",
                  "location": { "latitude": 25.2680, "longitude": 51.5220 }
                }
              ]
            }
            """.trimIndent()
        )
        assertEquals(1, ok.size)
        assertEquals("gplaces:ChIJ123", ok[0].id)
        assertEquals("Medical Commission", ok[0].name)
        assertEquals("Al Muntazah, Doha, Qatar", ok[0].address)
    }

    @Test
    fun explicitTomTomSearch_skipsGoogleAndFallsBackToFreeOsmOnlyOnTomTomEmptyOrError() = runBlocking {
        var googleCalls = 0
        var tomTomCalls = 0
        var photonCalls = 0
        var nominatimCalls = 0

        val tomTomSuccessEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                listOf(PlaceResult("tt1", "Katara Cultural Village", "West Bay Lagoon, Doha", GeoPoint(25.359, 51.525)))
            },
            photonProvider = { _, _ ->
                photonCalls++
                listOf(PlaceResult("ph1", "Katara", "Doha", GeoPoint(25.359, 51.525)))
            },
            nominatimProvider = { _, _ ->
                nominatimCalls++
                emptyList()
            },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                listOf(PlaceResult("gp1", "Katara Google", "Doha", GeoPoint(25.359, 51.525)))
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val ttRes = tomTomSuccessEngine.search(
            "Katara",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "google-key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.TOMTOM_SEARCH
            )
        )
        assertEquals(0, googleCalls)
        assertEquals(1, tomTomCalls)
        assertEquals(0, photonCalls)
        assertEquals(0, nominatimCalls)
        assertEquals(listOf("tt1"), ttRes.results.map { it.id })

        // When TomTom fails -> falls back to free OSM (still zero Google calls)
        val tomTomFailEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                throw IOException("TomTom unavailable")
            },
            photonProvider = { _, _ ->
                photonCalls++
                listOf(PlaceResult("ph_fb", "Katara", "Al Qassar, Doha", GeoPoint(25.359, 51.525)))
            },
            nominatimProvider = { _, _ ->
                nominatimCalls++
                emptyList()
            },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                listOf(PlaceResult("gp1", "Katara Google", "Doha", GeoPoint(25.359, 51.525)))
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val fbRes = tomTomFailEngine.search(
            "Katara",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "google-key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.TOMTOM_SEARCH
            )
        )
        assertEquals(0, googleCalls)
        assertEquals(2, tomTomCalls)
        assertEquals(1, photonCalls)
        assertEquals(1, nominatimCalls)
        assertEquals(listOf("ph_fb"), fbRes.results.map { it.id })
    }

    @Test
    fun explicitFreeOsm_neverCallsGoogleOrTomTomEvenWhenKeysPresent() = runBlocking {
        var googleCalls = 0
        var tomTomCalls = 0
        var photonCalls = 0
        var nominatimCalls = 0

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                listOf(PlaceResult("tt1", "Souq Waqif", "Doha", dohaCenter))
            },
            photonProvider = { _, _ ->
                photonCalls++
                listOf(PlaceResult("ph1", "Souq Waqif", "Al Jasra, Doha, Qatar", GeoPoint(25.2867, 51.5334)))
            },
            nominatimProvider = { _, _ ->
                nominatimCalls++
                listOf(PlaceResult("nom1", "Souq Waqif Metro", "Al Souq, Doha, Qatar", GeoPoint(25.2875, 51.5345)))
            },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                listOf(PlaceResult("gp1", "Souq Waqif Google", "Doha", dohaCenter))
            },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )

        val update = engine.search(
            "Souq Waqif",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "google-key",
                isOnline = true,
                searchProvider = MapsPrefs.SearchProvider.FREE_OSM
            )
        )

        assertEquals(0, googleCalls)
        assertEquals(0, tomTomCalls)
        assertEquals(1, photonCalls)
        assertEquals(1, nominatimCalls)
        assertTrue(update.results.map { it.id }.containsAll(listOf("ph1", "nom1")))
    }

    @Test
    fun sharedDefaultSearchProviderSupplier_appliesPersistedPreferenceToCallersOmittingSearchProvider() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        prefs.searchProvider = MapsPrefs.SearchProvider.FREE_OSM

        var googleCalls = 0
        var tomTomCalls = 0
        var photonCalls = 0

        // Simulates CarSearchScreen passing SearchContext without explicit searchProvider
        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                listOf(PlaceResult("tt1", "Corniche", "Doha", dohaCenter))
            },
            photonProvider = { _, _ ->
                photonCalls++
                listOf(PlaceResult("ph1", "Doha Corniche", "Al Bidda, Doha", dohaCenter))
            },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ ->
                googleCalls++
                listOf(PlaceResult("gp1", "Doha Corniche", "Doha, Qatar", dohaCenter))
            },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            defaultSearchProvider = { prefs.searchProvider }
        )

        val osmUpdate = engine.search(
            "Corniche",
            SearchContext(userLocation = dohaCenter, tomtomApiKey = "tt-key", googlePlacesApiKey = "gp-key", isOnline = true)
        )
        assertEquals(0, googleCalls)
        assertEquals(0, tomTomCalls)
        assertEquals(1, photonCalls)
        assertEquals(listOf("ph1"), osmUpdate.results.map { it.id })

        // Switching preference to GOOGLE_AUTO_FALLBACK takes effect immediately without recreating the engine
        prefs.searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
        val googleUpdate = engine.search(
            "Corniche",
            SearchContext(userLocation = dohaCenter, tomtomApiKey = "tt-key", googlePlacesApiKey = "gp-key", isOnline = true)
        )
        assertEquals(1, googleCalls)
        assertEquals(0, tomTomCalls)
        assertEquals(1, photonCalls)
        assertEquals(listOf("gp1"), googleUpdate.results.map { it.id })
    }
}
