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
    fun parseRouteResponse_parsesStepsAndTrafficSections() {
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
                        "maneuver": "KEEP_RIGHT",
                        "message": "Keep right onto Lusail Expy",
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
                }
              ]
            }
        """.trimIndent()

        val dest = PlaceResult("k", "Katara", "Doha", GeoPoint(25.3596, 51.5256))
        val plans = TomTomClient.parseRoutesResponse(sample, dest)
        assertEquals(1, plans.size)
        val plan = plans[0]

        assertEquals(8400, plan.lengthMeters)
        assertEquals(840, plan.travelTimeSeconds)
        assertEquals(240, plan.trafficDelaySeconds)
        assertEquals(3, plan.points.size)
        assertEquals(3, plan.steps.size)
        assertEquals(ManeuverKind.SLIGHT_RIGHT, plan.steps[1].maneuver)
        assertEquals(ManeuverKind.ARRIVE, plan.steps[2].maneuver)
        assertEquals(2, plan.trafficSections.size)
        assertEquals(CongestionLevel.HEAVY, plan.trafficSections[0].level)
        assertEquals(CongestionLevel.MODERATE, plan.trafficSections[1].level)
        assertEquals(1, plan.speedLimitSections.size)
        assertEquals(100, plan.speedLimitSections[0].maxSpeedKmh)
    }
}
