package com.sahl.maps.nav

import android.app.Application
import androidx.car.app.navigation.model.Maneuver
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LaneRoundaboutAutoZoomTest {

    @Test
    fun roundaboutExitHelper_extractsEnglishAndArabicExits() {
        assertEquals(1, RoundaboutExitHelper.extractExitNumber("At the roundabout, take the 1st exit onto Corniche Rd"))
        assertEquals(2, RoundaboutExitHelper.extractExitNumber("Take the 2nd exit"))
        assertEquals(3, RoundaboutExitHelper.extractExitNumber("At roundabout take exit 3"))
        assertEquals(4, RoundaboutExitHelper.extractExitNumber("Take the fourth exit"))
        assertEquals(1, RoundaboutExitHelper.extractExitNumber("عند الدوار، خذ المخرج الأول"))
        assertEquals(2, RoundaboutExitHelper.extractExitNumber("اسلك المخرج الثاني"))
        assertEquals(3, RoundaboutExitHelper.extractExitNumber("المخرج ٣ إلى شارع اللؤلؤة"))
        assertNull(RoundaboutExitHelper.extractExitNumber("Turn right onto Al Sadd St"))
    }

    @Test
    fun roundaboutExitHelper_formatsOrdinalBadgesInEnAndAr() {
        assertEquals("1st Exit", RoundaboutExitHelper.formatExitBadge(1, isArabic = false))
        assertEquals("2nd Exit", RoundaboutExitHelper.formatExitBadge(2, isArabic = false))
        assertEquals("3rd Exit", RoundaboutExitHelper.formatExitBadge(3, isArabic = false))
        assertEquals("4th Exit", RoundaboutExitHelper.formatExitBadge(4, isArabic = false))
        assertEquals("11th Exit", RoundaboutExitHelper.formatExitBadge(11, isArabic = false))
        assertEquals("المخرج الأول", RoundaboutExitHelper.formatExitBadge(1, isArabic = true))
        assertEquals("المخرج الثاني", RoundaboutExitHelper.formatExitBadge(2, isArabic = true))
        assertEquals("المخرج الثالث", RoundaboutExitHelper.formatExitBadge(3, isArabic = true))
    }

    @Test
    fun googleRoutesClient_extractsRoundaboutExitAndOptionalLanes() {
        val json = """
            {
              "routes": [
                {
                  "duration": "120s",
                  "staticDuration": "120s",
                  "distanceMeters": 900,
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "legs": [
                    {
                      "steps": [
                        {
                          "distanceMeters": 400,
                          "staticDuration": "45s",
                          "startLocation": { "latLng": { "latitude": 25.2854, "longitude": 51.5310 } },
                          "navigationInstruction": {
                            "maneuver": "ROUNDABOUT_RIGHT",
                            "instructions": "At the roundabout, take the 2nd exit onto Al Corniche"
                          },
                          "lanes": [
                            { "directions": ["STRAIGHT"], "follow": "NONE" },
                            { "directions": ["STRAIGHT", "RIGHT"], "follow": "RIGHT" }
                          ]
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dest = PlaceResult("d1", "Corniche", "Doha", GeoPoint(25.29, 51.54))
        val routes = GoogleRoutesClient.parseRoutesResponse(json, dest)
        assertEquals(1, routes.size)
        val step = routes.first().steps.first()
        assertEquals(ManeuverKind.ROUNDABOUT, step.maneuver)
        assertEquals(2, step.roundaboutExitNumber)
        assertEquals(2, step.lanes.size)
        assertEquals(false, step.lanes[0].recommended)
        assertEquals(true, step.lanes[1].recommended)
        assertEquals(listOf(LaneArrow.STRAIGHT, LaneArrow.RIGHT), step.lanes[1].directions)
    }

    @Test
    fun tomtomClient_parsesLaneAliasesAndRoundaboutFallback() {
        val json = """
            {
              "routes": [
                {
                  "summary": { "lengthInMeters": 600, "travelTimeInSeconds": 90, "trafficDelayInSeconds": 0 },
                  "legs": [
                    {
                      "points": [
                        { "latitude": 25.2854, "longitude": 51.5310 },
                        { "latitude": 25.2880, "longitude": 51.5320 }
                      ]
                    }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "point": { "latitude": 25.2854, "longitude": 51.5310 },
                        "routeOffsetInMeters": 0,
                        "maneuver": "ROUNDABOUT_RIGHT",
                        "message": "At the roundabout take the 3rd exit",
                        "lanes": [
                          { "directions": ["STRAIGHT_ON"], "recommended": false },
                          { "directions": ["SHARP_RIGHT"], "follow": "RIGHT" }
                        ]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val dest = PlaceResult("d2", "Katara", "Doha", GeoPoint(25.29, 51.54))
        val route = TomTomClient.parseRouteResponse(json, dest)
        val step = route.steps.first()
        assertEquals(3, step.roundaboutExitNumber)
        assertEquals(2, step.lanes.size)
        assertEquals(listOf(LaneArrow.STRAIGHT), step.lanes[0].directions)
        assertEquals(listOf(LaneArrow.RIGHT), step.lanes[1].directions)
        assertTrue(step.lanes[1].recommended)
    }

    @Test
    fun carNavModelMapper_gatesLanesAt500mAndSupportsCwCcwRoundabouts() {
        val step = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 300,
            maneuver = ManeuverKind.ROUNDABOUT,
            instruction = "Take the 2nd exit",
            roundaboutExitNumber = 2,
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
            )
        )

        val farCarStep = CarNavModelMapper.buildCarStep("Continue", step, distanceToStepMeters = 850)
        assertTrue("Expected no lanes when > 500m away", farCarStep.lanes.isEmpty())

        val nearCarStep = CarNavModelMapper.buildCarStep("Continue", step, distanceToStepMeters = 300)
        assertEquals(2, nearCarStep.lanes.size)
        assertNotNull(nearCarStep.lanesImage)

        val ccw = CarNavModelMapper.buildManeuver(ManeuverKind.ROUNDABOUT, exitNum = 2, isClockwise = false)
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, ccw.type)
        assertEquals(2, ccw.roundaboutExitNumber)

        val cw = CarNavModelMapper.buildManeuver(ManeuverKind.ROUNDABOUT, exitNum = 2, isClockwise = true)
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW, cw.type)
        assertEquals(2, cw.roundaboutExitNumber)
    }

    @Test
    fun speedAndJunctionAutoZoom_respectsBandsRoundaboutAndHysteresis() {
        val (cityZoom, _) = MapRouteRenderer.navAdaptiveCamera(20f)
        val (urbanZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f)
        val (highwayZoom, _) = MapRouteRenderer.navAdaptiveCamera(105f)

        assertTrue("City zoom ($cityZoom) should be tighter than urban ($urbanZoom)", cityZoom > urbanZoom)
        assertTrue("Urban zoom ($urbanZoom) should be tighter than highway ($highwayZoom)", urbanZoom > highwayZoom)
        assertTrue("Highway zoom ($highwayZoom) should stay in 15.5..16.3", highwayZoom in 15.5..16.3)

        val (farTurnZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, 300, ManeuverKind.TURN_RIGHT)
        val (turnZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, 60, ManeuverKind.TURN_RIGHT)
        val (rbZoom, _) = MapRouteRenderer.navAdaptiveCamera(60f, 60, ManeuverKind.ROUNDABOUT)

        assertEquals(urbanZoom, farTurnZoom, 1e-6)
        assertTrue("Expected turn approach zoom-in ($turnZoom > $urbanZoom)", turnZoom > urbanZoom)
        assertTrue("Expected roundabout boost ($rbZoom >= $turnZoom)", rbZoom >= turnZoom)

        // Hysteresis deadband ignores micro-jitter
        val held = MapRouteRenderer.smoothZoomWithHysteresis(currentZoom = 16.50, targetZoom = 16.55, dtSec = 0.033f)
        assertEquals(16.50, held, 1e-6)

        // Outside deadband moves smoothly toward target
        val moved = MapRouteRenderer.smoothZoomWithHysteresis(currentZoom = 16.50, targetZoom = 17.50, dtSec = 0.1f)
        assertTrue("Expected smooth zoom step toward 17.50, got $moved", moved > 16.50 && moved < 17.50)
    }
}
