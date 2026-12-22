package com.sahl.maps.nav

import androidx.car.app.navigation.model.Maneuver
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.FederatedSearchEngine
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SearchContext
import com.sahl.maps.data.TomTomClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2TrafficAndGuidanceTest {

    @Test
    fun mapTrafficLevel_mapsAllFourBandsCorrectly() {
        assertEquals(CongestionLevel.CLEAR, TomTomClient.mapTrafficLevel(0))
        assertEquals(CongestionLevel.MODERATE, TomTomClient.mapTrafficLevel(1))
        assertEquals(CongestionLevel.SLOW, TomTomClient.mapTrafficLevel(2))
        assertEquals(CongestionLevel.HEAVY, TomTomClient.mapTrafficLevel(3))
        assertEquals(CongestionLevel.HEAVY, TomTomClient.mapTrafficLevel(4))
    }

    @Test
    fun pickFasterRouteCandidate_requiresAtLeast3MinSavingsAndPicksFastest() {
        val dest = PlaceResult("d", "Dest", "", GeoPoint(25.30, 51.50))
        val pts = listOf(GeoPoint(25.28, 51.53), GeoPoint(25.30, 51.50))

        val tooSmall = RoutePlan(dest, pts, emptyList(), emptyList(), 5000, travelTimeSeconds = 850, trafficDelaySeconds = 0)
        // Current remaining = 1000s, saving = 150s (< 180s) -> must NOT suggest
        assertNull(NavigationEngine.pickFasterRouteCandidate(1000, listOf(tooSmall)))

        val ok1 = RoutePlan(dest, pts, emptyList(), emptyList(), 5000, travelTimeSeconds = 820, trafficDelaySeconds = 0) // saves 180s (3 min)
        val ok2 = RoutePlan(dest, pts, emptyList(), emptyList(), 5200, travelTimeSeconds = 700, trafficDelaySeconds = 0) // saves 300s (5 min)
        val picked = NavigationEngine.pickFasterRouteCandidate(1000, listOf(tooSmall, ok1, ok2))
        assertNotNull(picked)
        assertEquals(700, picked!!.first.travelTimeSeconds)
        assertEquals(300, picked.second)
    }

    @Test
    fun fasterRouteCheckInterval_isThreeAndHalfMinutes() {
        assertEquals(210_000L, NavigationEngine.FASTER_ROUTE_CHECK_INTERVAL_MS)
        assertEquals(180, NavigationEngine.FASTER_ROUTE_MIN_SAVINGS_SEC)
    }

    @Test
    fun carNavModelMapper_mapsAllCoreManeuverTypes() {
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.TURN_LEFT))
        assertEquals(Maneuver.TYPE_TURN_NORMAL_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.TURN_RIGHT))
        assertEquals(Maneuver.TYPE_TURN_SLIGHT_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SLIGHT_LEFT))
        assertEquals(Maneuver.TYPE_TURN_SLIGHT_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.SLIGHT_RIGHT))
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, CarNavModelMapper.toCarManeuverType(ManeuverKind.ROUNDABOUT))
        assertEquals(Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.EXIT_RIGHT))
        assertEquals(Maneuver.TYPE_U_TURN_LEFT, CarNavModelMapper.toCarManeuverType(ManeuverKind.UTURN))
        assertEquals(Maneuver.TYPE_DESTINATION, CarNavModelMapper.toCarManeuverType(ManeuverKind.ARRIVE))
        assertEquals(Maneuver.TYPE_STRAIGHT, CarNavModelMapper.toCarManeuverType(ManeuverKind.STRAIGHT))
    }

    @Test
    fun hybridSearch_mergesTomTomAndPhoton_dedupsNearby_andKeepsUniqueLocalSpots() = runBlocking {
        val user = GeoPoint(25.2854, 51.5310)
        val ttMosque = PlaceResult("tt-1", "Al Noor Mosque", "Doha", GeoPoint(25.2860, 51.5315))
        val photonDup = PlaceResult("ph-dup", "Al Noor Mosque", "Doha", GeoPoint(25.2861, 51.5316)) // ~15m dup
        val photonUniqueLocal = PlaceResult("ph-2", "Al Noor Grocery", "Doha", GeoPoint(25.2858, 51.5312)) // closer unique shop

        val engine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ -> listOf(ttMosque) },
            photonProvider = { _, _ -> listOf(photonDup, photonUniqueLocal) },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null }
        )
        val res = engine.search(
            rawQuery = "Al Noor",
            context = SearchContext(
                userLocation = user,
                tomtomApiKey = "k",
                isOnline = true,
                countryCode = "QA",
                searchProvider = com.sahl.maps.data.MapsPrefs.SearchProvider.ALL_COMBINED
            )
        )
        assertEquals(2, res.results.size)
        val ids = res.results.map { it.id }
        assertTrue(ids.contains("ph-2"))
        assertTrue(ids.contains("tt-1"))
    }
}
