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
    fun deriveLaneHints_producesRecommendedLaneForDirectionalManeuvers() {
        val rightLanes = TomTomClient.deriveLaneHints(ManeuverKind.TURN_RIGHT)
        assertEquals(3, rightLanes.size)
        assertTrue(rightLanes.last().recommended)
        assertTrue(rightLanes.last().directions.contains(LaneArrow.RIGHT))

        val leftLanes = TomTomClient.deriveLaneHints(ManeuverKind.TURN_LEFT)
        assertEquals(3, leftLanes.size)
        assertTrue(leftLanes.first().recommended)
        assertTrue(leftLanes.first().directions.contains(LaneArrow.LEFT))

        assertTrue(TomTomClient.deriveLaneHints(ManeuverKind.STRAIGHT).isEmpty())
    }
}
