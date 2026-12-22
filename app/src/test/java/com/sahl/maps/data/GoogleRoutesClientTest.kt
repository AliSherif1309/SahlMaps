package com.sahl.maps.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleRoutesClientTest {

    private val dest = PlaceResult(
        id = "doha-dest",
        name = "Souq Waqif",
        address = "Doha, Qatar",
        point = GeoPoint(25.2867, 51.5333)
    )

    @Test
    fun fieldMask_isStrictlyScopedToProTier() {
        val fields = GoogleRoutesClient.PRO_TIER_FIELD_MASK.split(",").toSet()
        assertEquals(
            setOf(
                "routes.duration",
                "routes.staticDuration",
                "routes.distanceMeters",
                "routes.polyline.encodedPolyline",
                "routes.legs.steps",
                "routes.routeLabels",
                "routes.travelAdvisory.speedReadingIntervals"
            ),
            fields
        )
        assertFalse(GoogleRoutesClient.PRO_TIER_FIELD_MASK.contains("tollInfo"))
        assertFalse(GoogleRoutesClient.PRO_TIER_FIELD_MASK.contains("polylineDetails"))
    }

    @Test
    fun buildRequestJson_usesTrafficAwareAndLocale() {
        val raw = GoogleRoutesClient.buildRequestJson(
            origin = GeoPoint(25.2854, 51.5310),
            destination = dest.point,
            language = "ar-QA",
            avoidTolls = true,
            avoidHighways = false,
            avoidFerries = true,
            travelMode = TravelMode.CAR,
            computeAlternatives = true,
            vehicleHeadingDeg = 370
        )
        val obj = JSONObject(raw)
        assertEquals("DRIVE", obj.getString("travelMode"))
        assertEquals("TRAFFIC_AWARE", obj.getString("routingPreference"))
        val extra = obj.getJSONArray("extraComputations")
        assertEquals(1, extra.length())
        assertEquals("TRAFFIC_ON_POLYLINE", extra.getString(0))
        assertTrue(obj.getBoolean("computeAlternativeRoutes"))
        assertEquals("ar", obj.getString("languageCode"))
        assertEquals("METRIC", obj.getString("units"))
        assertEquals(10, obj.getJSONObject("origin").getJSONObject("location").getInt("heading"))
        assertTrue(obj.getJSONObject("routeModifiers").getBoolean("avoidTolls"))
        assertFalse(obj.getJSONObject("routeModifiers").getBoolean("avoidHighways"))
        assertTrue(obj.getJSONObject("routeModifiers").getBoolean("avoidFerries"))
    }

    @Test
    fun buildRequestJson_omitsTrafficPreferenceForWalk() {
        val raw = GoogleRoutesClient.buildRequestJson(
            origin = GeoPoint(25.2854, 51.5310),
            destination = dest.point,
            language = "en-US",
            travelMode = TravelMode.WALK,
            computeAlternatives = true
        )
        val obj = JSONObject(raw)
        assertEquals("WALK", obj.getString("travelMode"))
        assertFalse(obj.has("routingPreference"))
        assertFalse(obj.has("extraComputations"))
        assertFalse(obj.has("routeModifiers"))
        assertEquals("en", obj.getString("languageCode"))
    }

    @Test
    fun decodePolyline_decodesStandardExample() {
        // Classic Google encoded polyline sample: (38.5,-120.2), (40.7,-120.95), (43.252,-126.453)
        val pts = GoogleRoutesClient.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].lat, 1e-4)
        assertEquals(-120.2, pts[0].lon, 1e-4)
        assertEquals(40.7, pts[1].lat, 1e-4)
        assertEquals(-120.95, pts[1].lon, 1e-4)
        assertEquals(43.252, pts[2].lat, 1e-4)
        assertEquals(-126.453, pts[2].lon, 1e-4)
    }

    @Test
    fun parseRoutesResponse_mapsStepsTrafficAndDefaultOrder() {
        val json = """
            {
              "routes": [
                {
                  "routeLabels": ["ALTERNATE_ROUTE"],
                  "distanceMeters": 5000,
                  "duration": "600s",
                  "staticDuration": "540s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "legs": [{ "steps": [] }]
                },
                {
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "distanceMeters": 4200,
                  "duration": "480s",
                  "staticDuration": "360s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "travelAdvisory": {
                    "speedReadingIntervals": [
                      { "startPolylinePointIndex": 0, "endPolylinePointIndex": 1, "speed": "NORMAL" },
                      { "startPolylinePointIndex": 1, "endPolylinePointIndex": 2, "speed": "TRAFFIC_JAM" }
                    ]
                  },
                  "legs": [
                    {
                      "steps": [
                        {
                          "distanceMeters": 1200,
                          "staticDuration": "120s",
                          "startLocation": { "latLng": { "latitude": 25.2854, "longitude": 51.5310 } },
                          "navigationInstruction": {
                            "maneuver": "TURN_RIGHT",
                            "instructions": "Turn <b>right</b> onto Corniche St"
                          }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val routes = GoogleRoutesClient.parseRoutesResponse(json, dest, maxAlternatives = 2)
        assertEquals(2, routes.size)
        val primary = routes[0]
        assertEquals(4200, primary.lengthMeters)
        assertEquals(480, primary.travelTimeSeconds)
        assertEquals(120, primary.trafficDelaySeconds)
        assertEquals(1, primary.trafficSections.size)
        assertEquals(CongestionLevel.HEAVY, primary.trafficSections[0].level)
        assertEquals(2, primary.steps.size) // TURN_RIGHT + appended ARRIVE
        assertEquals(ManeuverKind.TURN_RIGHT, primary.steps[0].maneuver)
        assertEquals("Turn right onto Corniche St", primary.steps[0].instruction)
        assertEquals(ManeuverKind.ARRIVE, primary.steps[1].maneuver)
        assertEquals(5000, routes[1].lengthMeters)
    }
}
