package com.sahl.maps.data

import org.junit.Assert.*
import org.junit.Test

class TomTomClientTest {

    @Test
    fun parseSearchResponse_parsesPoiAndAddress() {
        val sample = """
            {
              "results": [
                {
                  "id": "qatar-katara",
                  "dist": 4200.5,
                  "poi": {
                    "name": "Katara Cultural Village",
                    "categories": ["cultural center"]
                  },
                  "address": {
                    "freeformAddress": "Al Corniche, Doha, Qatar"
                  },
                  "position": { "lat": 25.3596, "lon": 51.5256 }
                }
              ]
            }
        """.trimIndent()

        val places = TomTomClient.parseSearchResponse(sample)
        assertEquals(1, places.size)
        val p = places[0]
        assertEquals("Katara Cultural Village", p.name)
        assertEquals("Al Corniche, Doha, Qatar", p.address)
        assertEquals(25.3596, p.point.lat, 1e-4)
        assertEquals(51.5256, p.point.lon, 1e-4)
        assertEquals("cultural center", p.category)
    }

    @Test
    fun parseReverseGeocodeResponse_parsesStreetAndFreeformAddress() {
        val sample = """
            {
              "addresses": [
                {
                  "address": {
                    "streetName": "Al Corniche St",
                    "freeformAddress": "Al Corniche St, Doha, Qatar"
                  }
                }
              ]
            }
        """.trimIndent()

        val place = TomTomClient.parseReverseGeocodeResponse(sample, 25.2854, 51.5310)
        assertEquals("Al Corniche St", place.name)
        assertEquals("Al Corniche St, Doha, Qatar", place.address)
        assertEquals(25.2854, place.point.lat, 1e-4)
    }

    @Test
    fun parseRoutesResponse_parsesAlternativesRoundaboutExitAndSpeedLimits() {
        val sample = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 8400,
                    "travelTimeInSeconds": 840,
                    "trafficDelayInSeconds": 240
                  },
                  "legs": [
                    {
                      "points": [
                        { "latitude": 25.2854, "longitude": 51.5310 },
                        { "latitude": 25.3200, "longitude": 51.5280 },
                        { "latitude": 25.3596, "longitude": 51.5256 }
                      ]
                    }
                  ],
                  "sections": [
                    {
                      "startPointIndex": 0,
                      "endPointIndex": 1,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 3,
                      "delayInSeconds": 180
                    },
                    {
                      "startPointIndex": 1,
                      "endPointIndex": 2,
                      "sectionType": "TRAFFIC",
                      "magnitudeOfDelay": 1,
                      "delayInSeconds": 60
                    },
                    {
                      "startPointIndex": 0,
                      "endPointIndex": 2,
                      "sectionType": "SPEED_LIMIT",
                      "maxSpeedLimitInKmh": 100
                    }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "routeOffsetInMeters": 0,
                        "point": { "latitude": 25.2854, "longitude": 51.5310 },
                        "maneuver": "DEPART",
                        "message": "Head north on Al Corniche St",
                        "street": "Al Corniche St"
                      },
                      {
                        "routeOffsetInMeters": 450,
                        "point": { "latitude": 25.3200, "longitude": 51.5280 },
                        "maneuver": "ROUNDABOUT_RIGHT",
                        "roundaboutExitNumber": 2,
                        "message": "At the roundabout take the 2nd exit",
                        "street": "Lusail Expy"
                      },
                      {
                        "routeOffsetInMeters": 8400,
                        "point": { "latitude": 25.3596, "longitude": 51.5256 },
                        "maneuver": "ARRIVE",
                        "message": "You have arrived at Katara Cultural Village"
                      }
                    ]
                  }
                },
                {
                  "summary": {
                    "lengthInMeters": 9600,
                    "travelTimeInSeconds": 980,
                    "trafficDelayInSeconds": 60
                  },
                  "legs": [
                    {
                      "points": [
                        { "latitude": 25.2854, "longitude": 51.5310 },
                        { "latitude": 25.3596, "longitude": 51.5256 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val dest = PlaceResult("k", "Katara", "Doha", GeoPoint(25.3596, 51.5256))
        val plans = TomTomClient.parseRoutesResponse(sample, dest)
        assertEquals(2, plans.size)

        val primary = plans[0]
        assertEquals(8400, primary.lengthMeters)
        assertEquals(840, primary.travelTimeSeconds)
        assertEquals(240, primary.trafficDelaySeconds)
        assertEquals(ManeuverKind.ROUNDABOUT, primary.steps[1].maneuver)
        assertEquals(2, primary.steps[1].roundaboutExitNumber)
        assertEquals(CongestionLevel.HEAVY, primary.trafficSections[0].level)
        assertEquals(100, primary.speedLimitSections[0].maxSpeedKmh)

        val alt = plans[1]
        assertEquals(9600, alt.lengthMeters)
        assertEquals(980, alt.travelTimeSeconds)
    }

    @Test
    fun parseIncidentsResponse_parsesPointAndLineStringIncidents() {
        val sample = """
            {
              "incidents": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5310, 25.2950] },
                  "properties": {
                    "id": "inc-1",
                    "iconCategory": 1,
                    "delay": 300,
                    "roadNumbers": ["Corniche St"],
                    "events": [{ "description": "Multi-vehicle accident" }]
                  }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "LineString", "coordinates": [[51.5280, 25.3200], [51.5270, 25.3250]] },
                  "properties": {
                    "id": "inc-2",
                    "iconCategory": 9,
                    "delay": 180,
                    "roadNumbers": ["Lusail Expy"],
                    "events": [{ "description": "Roadworks lane closed" }]
                  }
                }
              ]
            }
        """.trimIndent()

        val incidents = TomTomClient.parseIncidentsResponse(sample)
        assertEquals(2, incidents.size)
        assertEquals(IncidentKind.ACCIDENT, incidents[0].kind)
        assertEquals("Multi-vehicle accident", incidents[0].description)
        assertEquals(300, incidents[0].delaySeconds)
        assertEquals("Corniche St", incidents[0].roadName)
        assertEquals(25.2950, incidents[0].point.lat, 1e-4)

        assertEquals(IncidentKind.ROADWORK, incidents[1].kind)
        assertEquals(25.3200, incidents[1].point.lat, 1e-4)
    }

    @Test
    fun buildRouteUrl_includesWaypointsAndAvoidParameters() {
        val url = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.2854, 51.5310),
            destination = GeoPoint(25.3596, 51.5256),
            waypoints = listOf(GeoPoint(25.3100, 51.5290)),
            language = "ar-SA",
            apiKey = "KEY123",
            avoidTolls = true,
            avoidHighways = false,
            maxAlternatives = 2
        )
        assertTrue(url.contains("25.2854,51.531:25.31,51.529:25.3596,51.5256"))
        assertTrue(url.contains("avoid=tollRoads"))
        assertFalse(url.contains("maxAlternatives="))
        assertTrue(url.contains("language=ar-SA"))
    }

    @Test
    fun buildRouteUrl_sendsHeadingOnlyWhenKnown() {
        val a = GeoPoint(25.28, 51.53)
        val b = GeoPoint(25.32, 51.50)
        val with = TomTomClient.buildRouteUrl(a, b, language = "en-US", apiKey = "k", vehicleHeadingDeg = 90)
        val without = TomTomClient.buildRouteUrl(a, b, language = "en-US", apiKey = "k")
        assertTrue(with.contains("&vehicleHeading=90"))
        assertTrue(!without.contains("vehicleHeading"))
    }

    @Test
    fun parseSearchResponse_parsesPhoneWebsiteBrandAndOpeningHoursDefensively() {
        val sample = """
            {
              "results": [
                {
                  "id": "poi-1",
                  "poi": {
                    "name": "Pearl Cafe",
                    "phone": "+974 4400 1234",
                    "url": "pearlcafe.qa",
                    "brands": [{ "name": "Pearl Group" }],
                    "openingHours": {
                      "timeRanges": [
                        {
                          "startTime": { "date": "2026-12-15", "hour": 8, "minute": 0 },
                          "endTime": { "date": "2026-12-15", "hour": 22, "minute": 30 }
                        },
                        {
                          "startTime": { "date": "bad-date", "hour": 8, "minute": 0 },
                          "endTime": { "date": "2026-12-15", "hour": 22, "minute": 0 }
                        }
                      ]
                    }
                  },
                  "address": { "freeformAddress": "The Pearl, Doha" },
                  "position": { "lat": 25.3692, "lon": 51.5513 }
                }
              ]
            }
        """.trimIndent()

        val places = TomTomClient.parseSearchResponse(sample)
        assertEquals(1, places.size)
        val p = places[0]
        assertEquals("+974 4400 1234", p.phone)
        assertEquals("https://pearlcafe.qa", p.website)
        assertEquals("Pearl Group", p.brand)
        assertEquals(1, p.openingHours.size)
        assertTrue(p.openingHours[0].endMillis > p.openingHours[0].startMillis)
    }

    @Test
    fun buildRouteUrl_carWithAvoidFerries_keepsCarParamsAndOmitsTravelMode() {
        val url = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.28, 51.53),
            destination = GeoPoint(25.32, 51.50),
            language = "en-US",
            apiKey = "k",
            avoidFerries = true,
            travelMode = TravelMode.CAR
        )
        assertTrue(url.contains("avoid=ferries"))
        assertTrue(url.contains("traffic=true"))
        assertFalse(url.contains("travelMode="))
    }

    @Test
    fun buildRouteUrl_walkAndBicycle_disableTrafficAvoidsAndHeading() {
        val walkUrl = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.28, 51.53),
            destination = GeoPoint(25.32, 51.50),
            language = "en-US",
            apiKey = "k",
            avoidTolls = true,
            avoidHighways = true,
            avoidFerries = true,
            travelMode = TravelMode.WALK,
            vehicleHeadingDeg = 90
        )
        assertTrue(walkUrl.contains("travelMode=pedestrian"))
        assertTrue(walkUrl.contains("traffic=false"))
        assertFalse(walkUrl.contains("sectionType=traffic"))
        assertFalse(walkUrl.contains("avoid="))
        assertFalse(walkUrl.contains("vehicleHeading"))

        val bikeUrl = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.28, 51.53),
            destination = GeoPoint(25.32, 51.50),
            language = "en-US",
            apiKey = "k",
            travelMode = TravelMode.BICYCLE
        )
        assertTrue(bikeUrl.contains("travelMode=bicycle"))
        assertTrue(bikeUrl.contains("traffic=false"))
    }

    @Test
    fun buildSearchUrl_alwaysIncludesLatLonAndCountrySetWhenPresent() {
        val doha = GeoPoint(25.2854, 51.5310)
        val localUrl = TomTomClient.buildSearchUrl(
            query = "Souq Waqif",
            near = doha,
            language = "en-US",
            apiKey = "testKey",
            countrySet = "qa",
            limit = 8
        )
        assertTrue(localUrl.contains("lat=25.2854"))
        assertTrue(localUrl.contains("lon=51.531"))
        assertTrue(localUrl.contains("countrySet=QA"))

        val globalUrl = TomTomClient.buildSearchUrl(
            query = "Eiffel Tower",
            near = doha,
            language = "en-US",
            apiKey = "testKey",
            countrySet = null,
            limit = 8
        )
        assertTrue(globalUrl.contains("lat=25.2854"))
        assertFalse(globalUrl.contains("countrySet="))
    }

    @Test
    fun executeLocalFirstSearch_skipsGlobalWhenLocalHasResults_andFallsBackWhenEmpty() = kotlinx.coroutines.runBlocking {
        val doha = GeoPoint(25.2854, 51.5310)
        val dohaPlace = PlaceResult(
            id = "qa-1",
            name = "Villaggio Mall",
            address = "Doha, QA",
            point = GeoPoint(25.2606, 51.4430),
            distanceMeters = 5000.0
        )
        val parisPlace = PlaceResult(
            id = "fr-1",
            name = "Eiffel Tower",
            address = "Paris, FR",
            point = GeoPoint(48.8584, 2.2945),
            distanceMeters = 4900000.0
        )

        val urlsWithHit = mutableListOf<String>()
        val localHit = TomTomClient.executeLocalFirstSearch(
            query = "Villaggio",
            near = doha,
            language = "en-US",
            apiKey = "k",
            countrySet = "QA"
        ) { url ->
            urlsWithHit.add(url)
            if (url.contains("countrySet=QA")) listOf(dohaPlace) else listOf(parisPlace)
        }.getOrThrow()
        assertEquals(1, urlsWithHit.size)
        assertTrue(urlsWithHit[0].contains("countrySet=QA"))
        assertEquals(1, localHit.size)
        assertEquals("qa-1", localHit[0].id)

        val urlsWithFallback = mutableListOf<String>()
        val fallback = TomTomClient.executeLocalFirstSearch(
            query = "Eiffel Tower",
            near = doha,
            language = "en-US",
            apiKey = "k",
            countrySet = "QA"
        ) { url ->
            urlsWithFallback.add(url)
            if (url.contains("countrySet=QA")) emptyList() else listOf(parisPlace)
        }.getOrThrow()
        assertEquals(2, urlsWithFallback.size)
        assertTrue(urlsWithFallback[0].contains("countrySet=QA"))
        assertFalse(urlsWithFallback[1].contains("countrySet="))
        assertEquals(1, fallback.size)
        assertEquals("fr-1", fallback[0].id)
    }

    @Test
    fun rankNearbyFirst_ordersCloserResultsFirst() {
        val doha = GeoPoint(25.2854, 51.5310)
        val far = PlaceResult("far", "Far Place", "Al Khor", GeoPoint(25.6804, 51.4969), distanceMeters = null)
        val near = PlaceResult("near", "Near Place", "Doha", GeoPoint(25.2870, 51.5320), distanceMeters = null)
        val ranked = TomTomClient.rankNearbyFirst(listOf(far, near), doha)
        assertEquals("near", ranked[0].id)
        assertEquals("far", ranked[1].id)
    }

    @Test
    fun parseReverseGeocodeDetails_extractsSpeedLimitAndCountryCode() {
        val sampleKph = """
            {
              "addresses": [
                {
                  "address": {
                    "freeformAddress": "Salwa Road, Doha",
                    "countryCode": "QA",
                    "speedLimit": "80.00KPH"
                  }
                }
              ]
            }
        """.trimIndent()
        val detailsKph = TomTomClient.parseReverseGeocodeDetails(sampleKph, 25.2854, 51.5310)
        assertEquals("Salwa Road, Doha", detailsKph.place.name)
        assertEquals("QA", detailsKph.countryCode)
        assertEquals(80, detailsKph.speedLimitKmh)

        val sampleMph = """
            {
              "addresses": [
                {
                  "address": {
                    "freeformAddress": "I-95",
                    "countryCode": "US",
                    "speedLimit": "50MPH"
                  }
                }
              ]
            }
        """.trimIndent()
        val detailsMph = TomTomClient.parseReverseGeocodeDetails(sampleMph, 40.7128, -74.0060)
        assertEquals("US", detailsMph.countryCode)
        assertEquals(80, detailsMph.speedLimitKmh)
    }

}
