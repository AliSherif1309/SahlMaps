package com.sahl.maps.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class GooglePlacesAutocompleteTest {

    private val dohaCenter = GeoPoint(25.2854, 51.5310)
    private val mapCenter = GeoPoint(25.3590, 51.5250)

    @Test
    fun buildGoogleAutocompleteRequestBody_andHeaders_includeSessionOriginBiasLanguageAndFieldMask() {
        val body = FederatedSearchEngine.buildGoogleAutocompleteRequestBody(
            query = "سوق واقف",
            biasPoint = mapCenter,
            origin = dohaCenter,
            language = "ar",
            sessionToken = "tok-123",
            countryCode = "QA"
        )

        assertEquals("سوق واقف", body.getString("input"))
        assertEquals("tok-123", body.getString("sessionToken"))
        assertEquals("ar", body.getString("languageCode"))
        assertEquals("qa", body.getString("regionCode"))
        assertFalse("Should not hard-block global searches with includedRegionCodes", body.has("includedRegionCodes"))

        val origin = body.getJSONObject("origin")
        assertEquals(dohaCenter.lat, origin.getDouble("latitude"), 1e-6)
        assertEquals(dohaCenter.lon, origin.getDouble("longitude"), 1e-6)

        val circle = body.getJSONObject("locationBias").getJSONObject("circle")
        assertEquals(50_000.0, circle.getDouble("radius"), 1e-3)
        assertEquals(mapCenter.lat, circle.getJSONObject("center").getDouble("latitude"), 1e-6)
        assertEquals(mapCenter.lon, circle.getJSONObject("center").getDouble("longitude"), 1e-6)

        val headers = FederatedSearchEngine.buildGoogleAutocompleteHeaders(
            apiKey = "AIzaTestKey",
            packageName = "com.sahl.maps",
            certSha1 = "AABBCCDD"
        )
        assertEquals("AIzaTestKey", headers["X-Goog-Api-Key"])
        assertEquals("com.sahl.maps", headers["X-Android-Package"])
        assertEquals("AABBCCDD", headers["X-Android-Cert"])
        assertEquals(FederatedSearchEngine.GOOGLE_AUTOCOMPLETE_FIELD_MASK, headers["X-Goog-FieldMask"])
    }

    @Test
    fun parseGoogleAutocompleteResponse_extractsTitleSubtitleDistancePlaceIdAndCategory() {
        val json = """
            {
              "suggestions": [
                {
                  "placePrediction": {
                    "placeId": "ChIJabc123",
                    "text": { "text": "Souq Waqif, Al Souq, Doha, Qatar" },
                    "structuredFormat": {
                      "mainText": { "text": "Souq Waqif" },
                      "secondaryText": { "text": "Al Souq, Doha, Qatar" }
                    },
                    "distanceMeters": 1420,
                    "types": ["point_of_interest", "establishment", "tourist_attraction"]
                  }
                },
                {
                  "placePrediction": {
                    "placeId": "ChIJdef456",
                    "text": { "text": "Starbucks, West Bay, Doha" },
                    "structuredFormat": {
                      "mainText": { "text": "Starbucks" },
                      "secondaryText": { "text": "West Bay, Doha" }
                    },
                    "distanceMeters": 3100,
                    "types": ["cafe"]
                  }
                },
                {
                  "placePrediction": {
                    "placeId": "ChIJghi789",
                    "text": { "text": "Starbucks, Pearl Qatar, Doha" },
                    "structuredFormat": {
                      "mainText": { "text": "Starbucks" },
                      "secondaryText": { "text": "Pearl Qatar, Doha" }
                    },
                    "distanceMeters": 8500,
                    "types": ["coffee_shop"]
                  }
                },
                {
                  "queryPrediction": {
                    "text": { "text": "ignored query suggestion" }
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = FederatedSearchEngine.parseGoogleAutocompleteHttpResponse(200, json)
        assertEquals(3, parsed.size)

        val first = parsed[0]
        assertEquals("gplaces:ChIJabc123", first.id)
        assertEquals("ChIJabc123", first.googlePlaceId)
        assertEquals("Souq Waqif", first.name)
        assertEquals("Al Souq, Doha, Qatar", first.address)
        assertEquals(1420.0, first.distanceMeters!!, 0.1)
        assertEquals("Tourist Attraction", first.category)
        assertTrue(first.needsCoordinatesLookup)

        // Two distinct branches with the same name and placeholder (0,0) coordinates must NOT be deduplicated away
        val deduped = SearchCoordinateHelper.deduplicatePlaces(parsed)
        assertEquals(3, deduped.size)
    }

    @Test
    fun typeahead_invokesGoogleAutocompleteAndDoesNotFallbackToTomTomOrOsm() = runBlocking {
        var autocompleteCalls = 0
        var textSearchCalls = 0
        var tomTomCalls = 0
        var photonCalls = 0
        var capturedToken: String? = null
        var capturedOrigin: GeoPoint? = null

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                tomTomCalls++
                listOf(PlaceResult("tt1", "Fallback", "Doha", dohaCenter))
            },
            photonProvider = { _, _ ->
                photonCalls++
                emptyList()
            },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ ->
                textSearchCalls++
                emptyList()
            },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            googleAutocompleteProvider = { _, _, origin, _, _, token, _ ->
                autocompleteCalls++
                capturedOrigin = origin
                capturedToken = token
                listOf(
                    PlaceResult(
                        id = "gplaces:p1",
                        name = "Villaggio Mall",
                        address = "Al Waab, Doha",
                        point = GeoPoint(0.0, 0.0),
                        distanceMeters = 5200.0,
                        category = "Shopping Mall",
                        googlePlaceId = "p1",
                        needsCoordinatesLookup = true
                    )
                )
            },
            sessionTokenGenerator = { "session-uuid-1" }
        )

        val update = engine.search(
            "Vill",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt-key",
                googlePlacesApiKey = "gp-key",
                isOnline = true,
                isTypeahead = true,
                searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
            )
        )

        assertEquals(1, autocompleteCalls)
        assertEquals(0, textSearchCalls)
        assertEquals(0, tomTomCalls)
        assertEquals(0, photonCalls)
        assertEquals("session-uuid-1", capturedToken)
        assertEquals(dohaCenter, capturedOrigin)
        assertEquals(1, update.results.size)
        assertEquals("p1", update.results.first().googlePlaceId)
        assertTrue(update.results.first().needsCoordinatesLookup)
    }

    @Test
    fun resolvePlaceDetails_reusesActiveSessionTokenAndRotatesAfterCompletion() = runBlocking {
        val counter = AtomicInteger(0)
        val tokensSeenInAutocomplete = mutableListOf<String>()
        val tokensSeenInDetails = mutableListOf<String>()

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ -> emptyList() },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            googleAutocompleteProvider = { _, _, _, _, _, token, _ ->
                tokensSeenInAutocomplete.add(token)
                listOf(
                    PlaceResult(
                        id = "gplaces:ChIJ1",
                        name = "Museum of Islamic Art",
                        address = "Corniche, Doha",
                        point = GeoPoint(0.0, 0.0),
                        distanceMeters = 1800.0,
                        googlePlaceId = "ChIJ1",
                        needsCoordinatesLookup = true
                    )
                )
            },
            googlePlaceDetailsProvider = { placeId, _, _, token ->
                tokensSeenInDetails.add(token)
                PlaceResult(
                    id = "gplaces:$placeId",
                    name = "Museum of Islamic Art",
                    address = "Corniche St, Doha, Qatar",
                    point = GeoPoint(25.2953, 51.5392),
                    category = "Museum",
                    googlePlaceId = placeId,
                    needsCoordinatesLookup = false
                )
            },
            sessionTokenGenerator = { "tok-${counter.incrementAndGet()}" }
        )

        val ctx = SearchContext(
            userLocation = dohaCenter,
            googlePlacesApiKey = "gp-key",
            isOnline = true,
            isTypeahead = true,
            searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
        )

        // Two keystrokes share the same session token
        engine.search("Mu", ctx)
        val update = engine.search("Muse", ctx)
        assertEquals(listOf("tok-1", "tok-1"), tokensSeenInAutocomplete)

        // Tapping resolves Place Details using the SAME token ("tok-1"), then clears the session
        val resolved = engine.resolvePlaceDetails(update.results.first(), ctx)
        assertNotNull(resolved)
        assertEquals(listOf("tok-1"), tokensSeenInDetails)
        assertFalse(resolved!!.needsCoordinatesLookup)
        assertEquals(25.2953, resolved.point.lat, 1e-4)
        assertEquals(51.5392, resolved.point.lon, 1e-4)
        assertEquals("Museum", resolved.category)
        assertEquals(1800.0, resolved.distanceMeters!!, 0.1)
        assertNull(engine.peekSessionToken())

        // Next search session gets a brand new session token ("tok-2")
        engine.search("Souq", ctx)
        assertNotEquals(tokensSeenInAutocomplete.first(), tokensSeenInAutocomplete.last())
        assertEquals("tok-2", tokensSeenInAutocomplete.last())
    }

    @Test
    fun textSearchParser_populatesPrimaryTypeDisplayNameAndGooglePlaceId() {
        val json = """
            {
              "places": [
                {
                  "id": "ChIJ_MIA",
                  "displayName": { "text": "Museum of Islamic Art" },
                  "formattedAddress": "Corniche, Doha, Qatar",
                  "location": { "latitude": 25.2953, "longitude": 51.5392 },
                  "primaryTypeDisplayName": { "text": "Museum" }
                }
              ]
            }
        """.trimIndent()
        val results = FederatedSearchEngine.parseGooglePlacesHttpResponse(200, json)
        assertEquals(1, results.size)
        assertEquals("ChIJ_MIA", results[0].googlePlaceId)
        assertEquals("Museum", results[0].category)
        assertFalse(results[0].needsCoordinatesLookup)
        assertTrue(FederatedSearchEngine.GOOGLE_TEXT_SEARCH_FIELD_MASK.contains("places.primaryTypeDisplayName"))
    }

    @Test
    fun errorClassification_surfacesErrorAndResetsCooldownOnKeyUpdate() = runBlocking {
        assertEquals(
            GooglePlacesDiagnosticStatus.INVALID_KEY,
            FederatedSearchEngine.classifyGooglePlacesError(401, "UNAUTHENTICATED")
        )
        assertEquals(
            GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED,
            FederatedSearchEngine.classifyGooglePlacesError(403, "PERMISSION_DENIED")
        )
        assertEquals(
            GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED,
            FederatedSearchEngine.classifyGooglePlacesError(429, "RESOURCE_EXHAUSTED")
        )

        var googleCalls = 0
        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                listOf(PlaceResult("tt1", "Doha", "Qatar", dohaCenter))
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            googleAutocompleteProvider = { _, _, _, _, apiKey, _, _ ->
                googleCalls++
                if (apiKey == "bad-key") {
                    throw GooglePlacesApiException(403, "PERMISSION_DENIED", "Places API (New) disabled")
                }
                listOf(
                    PlaceResult(
                        id = "gplaces:ok1",
                        name = "Good Result",
                        address = "Doha",
                        point = GeoPoint(0.0, 0.0),
                        googlePlaceId = "ok1",
                        needsCoordinatesLookup = true
                    )
                )
            }
        )

        // First call with bad-key fails with 403 -> cooldown active, error surfaced
        val failUpdate = engine.search(
            "Do",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt",
                googlePlacesApiKey = "bad-key",
                isOnline = true,
                isTypeahead = true,
                searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
            )
        )
        assertEquals(1, googleCalls)
        assertNotNull(failUpdate.googleError)
        assertEquals(GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED, failUpdate.googleError!!.status)
        assertEquals(403, failUpdate.googleError!!.httpCode)

        // Second call with same bad-key hits cooldown (no extra network call)
        engine.search(
            "Doh",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt",
                googlePlacesApiKey = "bad-key",
                isOnline = true,
                isTypeahead = true,
                searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
            )
        )
        assertEquals(1, googleCalls)

        // Updating to a new key resets cooldown immediately
        val okUpdate = engine.search(
            "Doh",
            SearchContext(
                userLocation = dohaCenter,
                tomtomApiKey = "tt",
                googlePlacesApiKey = "good-key",
                isOnline = true,
                isTypeahead = true,
                searchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK
            )
        )
        assertEquals(2, googleCalls)
        assertNull(okUpdate.googleError)
        assertEquals("gplaces:ok1", okUpdate.results.first().id)
    }
}
