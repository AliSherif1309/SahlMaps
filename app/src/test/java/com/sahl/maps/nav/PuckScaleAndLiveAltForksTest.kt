package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PuckScaleAndLiveAltForksTest {

    private fun makeRoute(id: String, points: List<GeoPoint>, travelTimeSec: Int): RoutePlan = RoutePlan(
        destination = PlaceResult(id = id, name = id, address = "", point = points.last()),
        points = points,
        steps = emptyList(),
        trafficSections = emptyList(),
        lengthMeters = 5000,
        travelTimeSeconds = travelTimeSec,
        trafficDelaySeconds = 0
    )

    @Test
    fun puckSizeScale_defaultsToOneAndClampsToRange() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        assertEquals(1.0f, prefs.puckSizeScale, 0.0001f)

        prefs.puckSizeScale = 0.2f
        assertEquals(0.7f, prefs.puckSizeScale, 0.0001f)

        prefs.puckSizeScale = 2.5f
        assertEquals(1.6f, prefs.puckSizeScale, 0.0001f)

        prefs.puckSizeScale = Float.NaN
        assertEquals(1.0f, prefs.puckSizeScale, 0.0001f)

        prefs.puckSizeScale = 1.3f
        assertEquals(1.3f, MapsPrefs(ctx).puckSizeScale, 0.0001f)
    }

    @Test
    fun studioPuckIconSize_scalesPhoneAndCarAcrossExploreAndNav() {
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_PHONE_EXPLORE, MapRouteRenderer.studioPuckIconSize(isCarSurface = false, isNavigating = false, userScale = 1.0f), 0.0001f)
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_PHONE_NAV, MapRouteRenderer.studioPuckIconSize(isCarSurface = false, isNavigating = true, userScale = 1.0f), 0.0001f)
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_CAR_EXPLORE, MapRouteRenderer.studioPuckIconSize(isCarSurface = true, isNavigating = false, userScale = 1.0f), 0.0001f)
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_CAR_NAV, MapRouteRenderer.studioPuckIconSize(isCarSurface = true, isNavigating = true, userScale = 1.0f), 0.0001f)

        // Scaled by 1.2x
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_PHONE_NAV * 1.2f, MapRouteRenderer.studioPuckIconSize(isCarSurface = false, isNavigating = true, userScale = 1.2f), 0.0001f)
        // Clamped at max 1.6x
        assertEquals(MapRouteRenderer.PUCK_ICON_SIZE_CAR_NAV * 1.6f, MapRouteRenderer.studioPuckIconSize(isCarSurface = true, isNavigating = true, userScale = 9.0f), 0.0001f)
    }

    @Test
    fun forkPillAnchor_placesPillNearDivergencePointNotFarMidpoint() {
        // Long north-south active route (~5 km from lat 25.2800 to 25.3250)
        val activePts = (0..45).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val forkPoint = GeoPoint(25.2850, 51.5300) // ~555m ahead of origin

        // Alternative shares the first 555m, then forks east quickly and continues north for ~4.5 km
        val altPts = buildList {
            for (i in 0..5) add(GeoPoint(25.2800 + i * 0.001, 51.5300))
            // Diverges east ~120m per 100m north for 500m, then runs straight north
            for (j in 1..5) add(GeoPoint(25.2850 + j * 0.001, 51.5300 + j * 0.0012))
            for (k in 11..45) add(GeoPoint(25.2800 + k * 0.001, 51.5360))
        }

        val anchor = AlternativeRoutePolicy.findForkPillAnchor(
            altPoints = altPts,
            activePoints = activePts,
            activeTraversedIndex = 0
        )
        assertNotNull(anchor)
        val distFromFork = GeoMath.distanceMeters(forkPoint, anchor!!)
        val farMidpoint = altPts[altPts.size / 2]
        val distFromMidpoint = GeoMath.distanceMeters(farMidpoint, anchor)

        // Should land near the upcoming fork (~180–550m past divergence), far closer than the route midpoint (~2+ km away)
        assertTrue("Expected pill close to fork, got ${distFromFork}m", distFromFork in 150.0..600.0)
        assertTrue("Expected pill well ahead of midpoint, got distFromMidpoint=${distFromMidpoint}m", distFromMidpoint > 1000.0)
    }

    @Test
    fun mergeLiveAlternatives_keepsActiveRouteIntactAndUpdatesExtras() {
        val active = makeRoute(
            "active",
            listOf(GeoPoint(25.2850, 51.5300), GeoPoint(25.3000, 51.5300)),
            travelTimeSec = 600
        )
        val alt1 = makeRoute(
            "alt1",
            listOf(GeoPoint(25.2850, 51.5300), GeoPoint(25.2920, 51.5350), GeoPoint(25.3000, 51.5300)),
            travelTimeSec = 720
        )
        val alt2 = makeRoute(
            "alt2",
            listOf(GeoPoint(25.2850, 51.5300), GeoPoint(25.2920, 51.5250), GeoPoint(25.3000, 51.5300)),
            travelTimeSec = 660
        )
        val alt3 = makeRoute(
            "alt3",
            listOf(GeoPoint(25.2850, 51.5300), GeoPoint(25.2920, 51.5400), GeoPoint(25.3000, 51.5300)),
            travelTimeSec = 780
        )

        val (merged, selectedIdx) = NavigationEngine.mergeLiveAlternatives(
            activeRoute = active,
            divergingCandidates = listOf(alt1, alt2, alt3),
            maxAlternatives = 2
        )
        assertEquals(0, selectedIdx)
        assertEquals(3, merged.size)
        assertEquals("active", merged[0].destination.id)
        assertEquals("alt1", merged[1].destination.id)
        assertEquals("alt2", merged[2].destination.id)
    }
}
