package com.sahl.maps

import android.app.Application
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.LinkResolution
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.QatarAddressParser
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.SearchContext
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.nav.CameraAlertEngine
import com.sahl.maps.nav.NavigationEngine
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ElevationV184Test {

    @Test
    fun parseGeoSsp_supportsCoordsQueryAndArabicDigits() {
        val direct = NavigationEngine.parseGeoSsp("25.2854,51.5310?q=25.2854,51.5310(Souq%20Waqif)")
        assertTrue(direct is NavigationEngine.ParsedGeoTarget.Coordinates)
        val directCoords = direct as NavigationEngine.ParsedGeoTarget.Coordinates
        assertEquals(25.2854, directCoords.point.lat, 0.0001)
        assertEquals(51.5310, directCoords.point.lon, 0.0001)

        val arabicDigits = NavigationEngine.parseGeoSsp("٠,٠?q=٢٥٫٢٨٥٤,٥١٫٥٣١٠(سوق)")
        assertTrue(arabicDigits is NavigationEngine.ParsedGeoTarget.Coordinates)
        val arabicCoords = arabicDigits as NavigationEngine.ParsedGeoTarget.Coordinates
        assertEquals(25.2854, arabicCoords.point.lat, 0.0001)
        assertEquals(51.5310, arabicCoords.point.lon, 0.0001)
    }

    @Test
    fun carNavModelMapper_lanesAndRoundaboutWithoutExitDoNotCrash() {
        val ctx = RuntimeEnvironment.getApplication()
        val lanesStep = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 450,
            maneuver = ManeuverKind.SLIGHT_RIGHT,
            instruction = "Keep right onto Corniche",
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT, LaneArrow.SLIGHT_RIGHT), recommended = true),
                LaneHint(listOf(LaneArrow.RIGHT), recommended = true)
            )
        )
        val builtStep = CarNavModelMapper.buildCarStep(ctx, lanesStep)
        assertNotNull(builtStep.lanesImage)
        assertEquals(3, builtStep.lanes.size)

        val roundaboutNoExit = NavStep(
            point = GeoPoint(25.2860, 51.5320),
            routeOffsetMeters = 600,
            maneuver = ManeuverKind.ROUNDABOUT,
            instruction = "Enter roundabout",
            roundaboutExitNumber = null
        )
        val rbStep = CarNavModelMapper.buildCarStep(ctx, roundaboutNoExit)
        assertNotNull(rbStep.maneuver)

        val state = NavState(
            mode = NavMode.NAVIGATING,
            route = RoutePlan(
                destination = PlaceResult("d1", "Dest", "Doha", GeoPoint(25.30, 51.53)),
                points = listOf(GeoPoint(25.2854, 51.5310), GeoPoint(25.30, 51.53)),
                steps = listOf(lanesStep),
                trafficSections = emptyList(),
                lengthMeters = 1000,
                travelTimeSeconds = 120,
                trafficDelaySeconds = 0
            ),
            currentStepIndex = 0,
            distanceToNextStepMeters = 450
        )
        val routingInfo = CarNavigationScreen.buildRoutingInfo(state, "Navigate")
        assertNotNull(routingInfo.currentStep)
    }

    @Test
    fun tomtomClient_routeUrlIncludesLanesAndManeuverMappings() {
        val url = TomTomClient.buildRouteUrl(
            origin = GeoPoint(25.2854, 51.5310),
            destination = GeoPoint(25.3548, 51.5183),
            apiKey = "TEST_KEY",
            language = "en-US"
        )
        assertTrue(url.contains("sectionType=lanes"))
        assertTrue(url.contains("computeTravelTimeFor=all"))

        assertEquals(ManeuverKind.EXIT_RIGHT, TomTomClient.mapManeuver("EXIT_MOTORWAY_RIGHT"))
        assertEquals(ManeuverKind.EXIT_LEFT, TomTomClient.mapManeuver("EXIT_MOTORWAY_LEFT"))
        assertEquals(ManeuverKind.UTURN, TomTomClient.mapManeuver("TRY_MAKE_UTURN"))
        assertEquals(ManeuverKind.ROUNDABOUT, TomTomClient.mapManeuver("ROUNDABOUT_CROSS"))
        assertEquals(ManeuverKind.WAYPOINT, TomTomClient.mapManeuver("WAYPOINT_REACHED"))
    }

    @Test
    fun mapRouteRenderer_buildRouteGradientExpression_isValid() {
        val expr = MapRouteRenderer.buildRouteGradientExpression(
            progressFrac = 0.25,
            trafficSpans = listOf(
                MapRouteRenderer.TrafficGradientSpan(0.30, 0.45, CongestionLevel.MODERATE),
                MapRouteRenderer.TrafficGradientSpan(0.45, 0.65, CongestionLevel.HEAVY),
                MapRouteRenderer.TrafficGradientSpan(0.75, 0.90, CongestionLevel.SLOW)
            )
        )
        val serialized = expr.toString()
        assertTrue(serialized.contains("interpolate"))
        assertTrue(serialized.contains("line-progress"))
    }

    @Test
    fun cameraAlertEngine_findVisibleApproachingCamera_staysVisibleWithoutCooldown() {
        val cam = CameraPin(
            id = "cam_1",
            type = CameraType.SPEED,
            lat = 25.2880,
            lon = 51.5310,
            bearingDeg = 0f
        )
        val first = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam),
            currentPos = GeoPoint(25.2854, 51.5310),
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 60f,
            routePoints = null
        )
        val second = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam),
            currentPos = GeoPoint(25.2860, 51.5310),
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 60f,
            routePoints = null
        )
        assertNotNull(first)
        assertNotNull(second)
        assertEquals("cam_1", first!!.camera.id)
        assertEquals("cam_1", second!!.camera.id)
    }

    @Test
    fun searchLinkResolver_prioritizesPinAndLastDirPointAndCleansArabicTitle() {
        val placeUrl = "https://www.google.com/maps/place/Souq+Waqif/@25.1000,51.1000,14z/data=!3m1!4b1!4m5!3m4!1s0x0:0x0!8m2!3d25.2854!4d51.5310"
        val res = SearchLinkResolver.extractFromUrl(placeUrl)
        assertTrue(res is LinkResolution.ExactCoordinate)
        val exact = res as LinkResolution.ExactCoordinate
        assertEquals(25.2854, exact.point.lat, 0.0001)
        assertEquals(51.5310, exact.point.lon, 0.0001)

        val dirUrl = "https://www.google.com/maps/dir/Start/End/@25.20,51.20,12z/data=!3d25.2500!4d51.5000!3d25.3548!4d51.5183"
        val dirRes = SearchLinkResolver.extractFromUrl(dirUrl)
        assertTrue(dirRes is LinkResolution.ExactCoordinate)
        val dirExact = dirRes as LinkResolution.ExactCoordinate
        assertEquals(25.3548, dirExact.point.lat, 0.0001)
        assertEquals(51.5183, dirExact.point.lon, 0.0001)

        val cleaned = SearchLinkResolver.cleanSharedTitle("القيادة إلى سوق واقف باستخدام Waze: https://waze.com/ul/abc")
        assertFalse(cleaned.contains("waze.com", ignoreCase = true))
        assertTrue(cleaned.contains("سوق واقف"))
    }

    @Test
    fun qatarAddressParser_supportsArabicDefiniteArticlesAndFourDigits() {
        val parsed = QatarAddressParser.parse("المنطقة 66 الشارع 1234 المبنى 1050A")
        assertNotNull(parsed)
        assertEquals(66, parsed!!.zone)
        assertEquals(1234, parsed.street)
        assertEquals(1050, parsed.building)
        assertEquals("A", parsed.buildingSuffix)
    }

    @Test
    fun navigationHelpers_roundingCommaAndDivergence() {
        assertEquals(50, NavigationEngine.roundVoiceDistance(48))
        assertEquals(150, NavigationEngine.roundVoiceDistance(142))
        assertEquals(400, NavigationEngine.roundVoiceDistance(388))
        assertEquals(1200, NavigationEngine.roundVoiceDistance(1180))

        val step = NavStep(
            point = GeoPoint(25.2854, 51.5310),
            routeOffsetMeters = 300,
            maneuver = ManeuverKind.ROUNDABOUT,
            instruction = "Enter roundabout",
            roundaboutExitNumber = 2,
            street = "Corniche St"
        )
        val spokenEn = NavigationEngine.formatSpokenStep(step, isArabic = false)
        assertTrue(spokenEn.contains(", "))
        assertFalse(spokenEn.contains("،"))

        val base = listOf(GeoPoint(25.28, 51.53), GeoPoint(25.29, 51.53), GeoPoint(25.30, 51.53))
        val diverged = listOf(GeoPoint(25.28, 51.53), GeoPoint(25.29, 51.54), GeoPoint(25.30, 51.55))
        assertTrue(NavigationEngine.routeDivergesFrom(diverged, base, traversedIndex = 0))
    }

    @Test
    fun savedPlacesStore_samePlaceSeparatesDistinctDroppedPins() {
        val a = PlaceResult(id = "", name = "Dropped Pin", address = "A", point = GeoPoint(25.2854, 51.5310))
        val b = PlaceResult(id = "", name = "Dropped Pin", address = "B", point = GeoPoint(25.3548, 51.5183))
        assertFalse(SavedPlacesStore.samePlace(a, b))
        assertTrue(SavedPlacesStore.samePlace(a, a.copy(address = "A2")))
    }

    @Test
    fun searchContext_prefersPannedMapCenterOver2Km() {
        val user = GeoPoint(25.2854, 51.5310)
        val farCenter = GeoPoint(25.3548, 51.5183)
        val ctx = SearchContext(userLocation = user, mapCenter = farCenter)
        assertEquals(farCenter, ctx.biasPoint)

        val closeCenter = GeoPoint(25.2860, 51.5315)
        val closeCtx = SearchContext(userLocation = user, mapCenter = closeCenter)
        assertEquals(user, closeCtx.biasPoint)
    }

    @Test
    fun searchCoordinateHelper_dedupMergesRichFields() {
        val first = PlaceResult(
            id = "p1",
            name = "Souq Waqif",
            address = "Doha",
            point = GeoPoint(25.2854, 51.5310),
            category = "market"
        )
        val second = PlaceResult(
            id = "p2",
            name = "Souq Waqif",
            address = "Al Souq St, Doha, Qatar",
            point = GeoPoint(25.2855, 51.5311),
            phone = "+974 4400 0000",
            website = "https://souqwaqif.qa",
            brand = "Souq"
        )
        val deduped = SearchCoordinateHelper.deduplicatePlaces(listOf(first, second))
        assertEquals(1, deduped.size)
        assertEquals("Al Souq St, Doha, Qatar", deduped[0].address)
        assertEquals("+974 4400 0000", deduped[0].phone)
        assertEquals("https://souqwaqif.qa", deduped[0].website)
        assertEquals("Souq", deduped[0].brand)
    }
}
