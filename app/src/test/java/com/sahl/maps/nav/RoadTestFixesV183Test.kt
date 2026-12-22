package com.sahl.maps.nav

import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.data.FederatedSearchEngine
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LinkResolution
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SearchContext
import com.sahl.maps.data.SearchLinkResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RoadTestFixesV183Test {

    @Test
    fun snapAlignment_rejectsBearingMismatchOver45DegOrDistanceOver18m() {
        val northRoute = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2900, 51.5300)
        )
        val onRoutePoint = GeoPoint(25.2850, 51.5300)
        val snapOn = GeoMath.snapToPolyline(onRoutePoint, northRoute)
        assertTrue(GeoMath.isSnapAligned(snapOn, northRoute, actualBearingDeg = 10f, hasValidBearing = true))
        assertTrue(GeoMath.isSnapAligned(snapOn, northRoute, actualBearingDeg = 320f, hasValidBearing = true))
        assertFalse(GeoMath.isSnapAligned(snapOn, northRoute, actualBearingDeg = 50f, hasValidBearing = true))
        assertFalse(GeoMath.isSnapAligned(snapOn, northRoute, actualBearingDeg = 90f, hasValidBearing = true))

        val farPoint = GeoPoint(25.2850, 51.53025)
        val snapFar = GeoMath.snapToPolyline(farPoint, northRoute)
        assertTrue(snapFar.distanceOffRouteMeters > 18.0)
        assertFalse(GeoMath.isSnapAligned(snapFar, northRoute, actualBearingDeg = 0f, hasValidBearing = true))
    }

    @Test
    fun shareLinkParser_extractsWazeHtmlJsonAndCleansSharedTitle() {
        val html = """<script>window.__STATE__ = {"venue":{"latLng":{"lat":25.3015,"lng":51.5199}}}</script>"""
        val htmlRes = SearchLinkResolver.extractFromHtmlSnippet(html, "waze-share") as LinkResolution.ExactCoordinate
        assertEquals(25.3015, htmlRes.point.lat, 0.0001)
        assertEquals(51.5199, htmlRes.point.lon, 0.0001)

        val llSnippet = """<a href="?ll=25.2854%2C51.5310&navigate=yes">Go</a>"""
        val llRes = SearchLinkResolver.extractFromHtmlSnippet(llSnippet, "waze-share") as LinkResolution.ExactCoordinate
        assertEquals(25.2854, llRes.point.lat, 0.0001)
        assertEquals(51.5310, llRes.point.lon, 0.0001)

        val dirty = "Use Waze to drive to Hamad Medical City Building 329 - shared via app"
        assertEquals("Hamad Medical City Building 329 - app", SearchLinkResolver.cleanSharedTitle(dirty))
    }

    @Test
    fun federatedSearch_runsNominatimInParallelWithCountryBiasAndBoostsBuildingNumber() = runBlocking {
        var nominatimCalled = false
        var passedCountry: String? = null
        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                listOf(
                    PlaceResult("tt1", "Hamad Medical City", "Al Sadd, Doha", GeoPoint(25.2920, 51.5010)),
                    PlaceResult("tt2", "Hamad Hospital Metro", "Doha", GeoPoint(25.2910, 51.5020)),
                    PlaceResult("tt3", "Hamad Park", "Doha", GeoPoint(25.2930, 51.5030)),
                    PlaceResult("tt4", "Hamad Street", "Doha", GeoPoint(25.2940, 51.5040))
                )
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            nominatimLocalProvider = { _, _, cc ->
                nominatimCalled = true
                passedCountry = cc
                listOf(
                    PlaceResult("nom1", "Building 329 - Hamad Medical City", "Doha, Qatar", GeoPoint(25.2925, 51.5012))
                )
            }
        )

        val update = engine.search(
            "Hamad Medical City Building 329",
            SearchContext(
                userLocation = GeoPoint(25.2900, 51.5000),
                tomtomApiKey = "dummy",
                isOnline = true,
                countryCode = "QA",
                searchProvider = com.sahl.maps.data.MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )
        assertTrue(nominatimCalled)
        assertEquals("QA", passedCountry)
        assertEquals("Building 329 - Hamad Medical City", update.results.first().name)

        val query = FederatedSearchEngine.buildNominatimQuery("Hamad Medical City Building 329", GeoPoint(25.29, 51.50), "QA")
        assertTrue(query.contains("countrycodes=qa"))
        assertTrue(query.contains("limit=5"))
    }

    @Test
    fun carRoutingInfo_alwaysPopulatesStepDistanceAndNextStep() {
        val current = NavStep(
            point = GeoPoint(25.2850, 51.5300),
            routeOffsetMeters = 300,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right onto Al Amir St",
            street = "Al Amir St"
        )
        val next = NavStep(
            point = GeoPoint(25.2860, 51.5310),
            routeOffsetMeters = 480,
            maneuver = ManeuverKind.ROUNDABOUT,
            instruction = "At the roundabout take exit 2",
            street = "Al Waab St",
            roundaboutExitNumber = 2
        )
        val route = RoutePlan(
            destination = PlaceResult("d1", "Hamad Medical City", "Doha", GeoPoint(25.2925, 51.5012)),
            points = listOf(current.point, next.point),
            steps = listOf(current, next),
            trafficSections = emptyList(),
            lengthMeters = 1500,
            travelTimeSeconds = 180,
            trafficDelaySeconds = 0
        )
        val st = NavState(
            mode = NavMode.NAVIGATING,
            route = route,
            currentStepIndex = 0,
            distanceToNextStepMeters = 300,
            remainingDistanceMeters = 1500,
            remainingTimeSeconds = 180
        )

        assertTrue(CarNavModelMapper.shouldIncludeNextStep(current, next))
        val info = CarNavigationScreen.buildRoutingInfo(st, "Continue")
        assertNotNull(info.currentStep)
        assertNotNull(info.currentDistance)
        assertNotNull(info.nextStep)
        assertEquals("Turn right onto Al Amir St", info.currentStep!!.cue!!.toString())
        assertEquals(300.0, info.currentDistance!!.displayDistance, 0.01)
    }
}
