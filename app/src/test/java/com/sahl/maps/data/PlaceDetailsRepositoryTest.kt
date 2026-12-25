package com.sahl.maps.data

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceDetailsRepositoryTest {

    private data class RecordedRequest(
        val url: String,
        val body: String,
        val headers: Map<String, String>
    )

    private class FakeHttpClient(
        private val responder: (RecordedRequest) -> HttpResponseData
    ) : PlaceDetailsHttpClient {
        val requests = mutableListOf<RecordedRequest>()
        override fun post(
            url: String,
            body: String,
            headers: Map<String, String>,
            connectTimeoutMs: Int,
            readTimeoutMs: Int
        ): HttpResponseData {
            val req = RecordedRequest(url, body, headers)
            requests.add(req)
            return responder(req)
        }
    }

    private val sampleGoogleJson = """
        {
          "places": [
            {
              "id": "ChIJ123456",
              "displayName": { "text": "Souq Waqif", "languageCode": "en" },
              "primaryTypeDisplayName": { "text": "Market", "languageCode": "en" },
              "formattedAddress": "Souq Waqif, Doha, Qatar",
              "internationalPhoneNumber": "+974 4400 1234",
              "websiteUri": "https://souqwaqif.qa",
              "currentOpeningHours": {
                "openNow": true
              },
              "regularOpeningHours": {
                "weekdayDescriptions": [
                  "Monday: 7:00 AM – 10:00 PM",
                  "Tuesday: 7:00 AM – 10:00 PM",
                  "Wednesday: 7:00 AM – 10:00 PM",
                  "Thursday: 7:00 AM – 11:00 PM",
                  "Friday: 1:00 PM – 11:00 PM",
                  "Saturday: 7:00 AM – 10:00 PM",
                  "Sunday: 7:00 AM – 10:00 PM"
                ]
              },
              "rating": 4.6,
              "userRatingCount": 18240,
              "reviews": [
                {
                  "authorAttribution": { "displayName": "Ali" },
                  "rating": 5,
                  "relativePublishTimeDescription": "2 days ago",
                  "text": { "text": "Wonderful atmosphere and traditional food." }
                },
                {
                  "authorAttribution": { "displayName": "Sara" },
                  "rating": 4,
                  "relativePublishTimeDescription": "1 week ago",
                  "text": { "text": "Great for evening walks." }
                },
                {
                  "authorAttribution": { "displayName": "Omar" },
                  "rating": 5,
                  "relativePublishTimeDescription": "2 weeks ago",
                  "text": { "text": "Must visit in Doha." }
                },
                {
                  "authorAttribution": { "displayName": "Lina" },
                  "rating": 5,
                  "relativePublishTimeDescription": "1 month ago",
                  "text": { "text": "Vibrant market and friendly shops." }
                },
                {
                  "authorAttribution": { "displayName": "Fifth Reviewer" },
                  "rating": 3,
                  "relativePublishTimeDescription": "2 months ago",
                  "text": { "text": "Should be capped at 4 reviews." }
                }
              ]
            }
          ]
        }
    """.trimIndent()

    private val sampleOsmJson = """
        {
          "elements": [
            {
              "type": "node",
              "id": 998877,
              "lat": 25.2867,
              "lon": 51.5333,
              "tags": {
                "name": "Souq Waqif",
                "name:ar": "سوق واقف",
                "name:en": "Souq Waqif",
                "amenity": "marketplace",
                "opening_hours": "Mo-Su 07:00-22:00",
                "contact:phone": "+974 4400 9999",
                "website": "https://osm.souqwaqif.qa",
                "addr:street": "Al Jasra St",
                "addr:city": "Doha"
              }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesGooglePlacesJsonAndEnforcesFieldMask() = runTest {
        val http = FakeHttpClient { HttpResponseData(200, sampleGoogleJson) }
        var now = 1_700_000_000_000L
        val repo = PlaceDetailsRepository(
            cache = InMemoryPlaceDetailsCache(),
            httpClient = http,
            clockMs = { now }
        )

        val details = repo.fetchDetails(
            poiName = "Souq Waqif",
            lat = 25.2867,
            lon = 51.5333,
            languageCode = "en",
            googleApiKey = "test-key",
            isSimulating = false
        )

        assertEquals(1, http.requests.size)
        val req = http.requests.single()
        assertEquals(PlaceDetailsRepository.GOOGLE_SEARCH_TEXT_URL, req.url)
        assertEquals(PlaceDetailsRepository.GOOGLE_FIELD_MASK, req.headers["X-Goog-FieldMask"])
        assertEquals("test-key", req.headers["X-Goog-Api-Key"])

        val bodyJson = JSONObject(req.body)
        assertEquals("Souq Waqif", bodyJson.getString("textQuery"))
        assertEquals(1, bodyJson.getInt("maxResultCount"))
        assertEquals("en", bodyJson.getString("languageCode"))
        assertEquals(
            100.0,
            bodyJson.getJSONObject("locationBias").getJSONObject("circle").getDouble("radius"),
            0.001
        )

        assertEquals(PlaceDetailsSource.GOOGLE_PLACES, details.source)
        assertEquals("Souq Waqif", details.name)
        assertEquals("Market", details.category)
        assertEquals("Souq Waqif, Doha, Qatar", details.formattedAddress)
        assertEquals("+974 4400 1234", details.phone)
        assertEquals("https://souqwaqif.qa", details.website)
        assertEquals(true, details.isOpenNow)
        assertEquals(7, details.weekdayDescriptions.size)
        assertEquals(4.6, details.rating ?: 0.0, 0.001)
        assertEquals(18240, details.userRatingCount)
        assertEquals(4, details.reviews.size)
        assertEquals("Ali", details.reviews[0].authorName)
    }

    @Test
    fun cacheHitWithin24HoursSkipsNetwork() = runTest {
        val http = FakeHttpClient { HttpResponseData(200, sampleGoogleJson) }
        var now = 1_700_000_000_000L
        val repo = PlaceDetailsRepository(
            cache = InMemoryPlaceDetailsCache(),
            httpClient = http,
            clockMs = { now }
        )

        val first = repo.fetchDetails(
            poiName = "Souq Waqif",
            lat = 25.28670,
            lon = 51.53330,
            languageCode = "en",
            googleApiKey = "test-key"
        )
        assertEquals(1, http.requests.size)

        // Advance 23 hours and tap within ~9m (same 30m bucket)
        now += 23L * 60L * 60L * 1000L
        val second = repo.fetchDetails(
            poiName = "  souq   waqif ",
            lat = 25.28662,
            lon = 51.53332,
            languageCode = "en",
            googleApiKey = "test-key"
        )
        assertEquals(1, http.requests.size)
        assertEquals(first.id, second.id)

        // Advance past 24h TTL -> should refetch
        now += 2L * 60L * 60L * 1000L
        repo.fetchDetails(
            poiName = "Souq Waqif",
            lat = 25.28670,
            lon = 51.53330,
            languageCode = "en",
            googleApiKey = "test-key"
        )
        assertEquals(2, http.requests.size)
    }

    @Test
    fun http403And429FallbackToOsmAndTriggerCooldown() = runTest {
        for (code in listOf(403, 429)) {
            val http = FakeHttpClient { req ->
                if (req.url == PlaceDetailsRepository.GOOGLE_SEARCH_TEXT_URL) {
                    val body = if (code == 429) """{"error":{"status":"RESOURCE_EXHAUSTED"}}""" else """{"error":{"status":"PERMISSION_DENIED"}}"""
                    HttpResponseData(code, body)
                } else {
                    HttpResponseData(200, sampleOsmJson)
                }
            }
            val now = 1_700_000_000_000L
            val repo = PlaceDetailsRepository(
                cache = InMemoryPlaceDetailsCache(),
                httpClient = http,
                clockMs = { now }
            )

            val details = repo.fetchDetails(
                poiName = "Souq Waqif",
                lat = 25.2867,
                lon = 51.5333,
                languageCode = "ar",
                googleApiKey = "test-key"
            )

            assertEquals("Expected cooldown for HTTP $code", true, repo.isGoogleInCooldown(now))
            assertEquals(PlaceDetailsSource.OPENSTREETMAP, details.source)
            assertEquals("سوق واقف", details.name)
            assertEquals("+974 4400 9999", details.phone)
            assertEquals("https://osm.souqwaqif.qa", details.website)
            assertEquals("Mo-Su 07:00-22:00", details.rawOpeningHours)
            assertEquals("Al Jasra St, Doha", details.formattedAddress)

            // Next tap on a different POI during cooldown must NOT call Google
            http.requests.clear()
            repo.fetchDetails(
                poiName = "Other Place",
                lat = 25.3000,
                lon = 51.5000,
                languageCode = "en",
                googleApiKey = "test-key"
            )
            assertTrue(http.requests.none { it.url == PlaceDetailsRepository.GOOGLE_SEARCH_TEXT_URL })
            assertEquals(1, http.requests.count { it.url == PlaceDetailsRepository.OVERPASS_URL })
        }
    }

    @Test
    fun parsesOsmTagsCorrectly() {
        val parsed = PlaceDetailsRepository.parseOverpassResponse(
            jsonBody = sampleOsmJson,
            poiName = "Souq Waqif",
            targetLat = 25.2867,
            targetLon = 51.5333,
            preferArabic = false
        )
        assertNotNull(parsed)
        assertEquals(PlaceDetailsSource.OPENSTREETMAP, parsed!!.source)
        assertEquals("Souq Waqif", parsed.name)
        assertEquals("Marketplace", parsed.category)
        assertEquals("+974 4400 9999", parsed.phone)
        assertEquals("https://osm.souqwaqif.qa", parsed.website)
        assertEquals("Al Jasra St, Doha", parsed.formattedAddress)
        assertEquals("Mo-Su 07:00-22:00", parsed.rawOpeningHours)
        assertNull(parsed.rating)
    }

    @Test
    fun simulationModeNeverCallsGooglePlacesApi() = runTest {
        val http = FakeHttpClient { req ->
            if (req.url == PlaceDetailsRepository.GOOGLE_SEARCH_TEXT_URL) {
                error("Google Places API must NEVER be called in simulation mode!")
            }
            HttpResponseData(200, sampleOsmJson)
        }
        val repo = PlaceDetailsRepository(
            cache = InMemoryPlaceDetailsCache(),
            httpClient = http
        )

        val details = repo.fetchDetails(
            poiName = "Souq Waqif",
            lat = 25.2867,
            lon = 51.5333,
            languageCode = "en",
            googleApiKey = "valid-key",
            isSimulating = true
        )

        assertFalse(http.requests.any { it.url == PlaceDetailsRepository.GOOGLE_SEARCH_TEXT_URL })
        assertEquals(PlaceDetailsSource.OPENSTREETMAP, details.source)
    }

    @Test
    fun roundTripSerializationPreservesFields() {
        val original = PlaceDetails(
            id = "ChIJ99",
            name = "Test Cafe",
            category = "Cafe",
            formattedAddress = "West Bay, Doha",
            phone = "+974 4444 0000",
            website = "https://example.com",
            isOpenNow = true,
            todayHours = "Monday: 8:00 AM – 10:00 PM",
            weekdayDescriptions = listOf("Monday: 8:00 AM – 10:00 PM"),
            rating = 4.7,
            userRatingCount = 120,
            reviews = listOf(PlaceReview("Noor", 5.0, "1 day ago", "Cozy spot.")),
            lat = 25.32,
            lon = 51.53,
            source = PlaceDetailsSource.GOOGLE_PLACES,
            fetchedAtMs = 1_700_000_000_000L
        )
        val restored = PlaceDetailsRepository.deserializeDetails(PlaceDetailsRepository.serializeDetails(original))
        assertEquals(original, restored)
    }
}
