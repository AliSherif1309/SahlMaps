package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4FreeDriveAndAltRoutesTest {

    private fun makeRoute(id: String, points: List<GeoPoint>, travelTimeSec: Int): RoutePlan = RoutePlan(
        destination = PlaceResult(id = id, name = id, address = "", point = points.last()),
        points = points,
        steps = emptyList(),
        trafficSections = emptyList(),
        lengthMeters = 1000,
        travelTimeSeconds = travelTimeSec,
        trafficDelaySeconds = 0
    )

    @Test
    fun freeDriveCamera_adaptsZoomAndTiltToSpeed() {
        val slow = FreeDriveCameraPolicy.cameraForSpeed(10f)
        val city = FreeDriveCameraPolicy.cameraForSpeed(50f)
        val highway = FreeDriveCameraPolicy.cameraForSpeed(110f)

        assertTrue(slow.zoom > city.zoom)
        assertTrue(city.zoom > highway.zoom)
        assertTrue(highway.tilt > slow.tilt)
    }

    @Test
    fun freeDriveFollow_pausesOnManualPanAndAutoRecentersAfter10s() {
        val ctrl = FreeDriveCameraPolicy.FollowController(autoRecenterDelayMs = 10_000L)
        assertTrue(ctrl.isFollowing)

        ctrl.onManualPan(nowMs = 1_000L)
        assertFalse(ctrl.isFollowing)
        assertFalse(ctrl.checkAutoRecenter(nowMs = 5_000L))
        assertFalse(ctrl.isFollowing)

        // After 10 seconds it automatically resumes follow
        assertTrue(ctrl.checkAutoRecenter(nowMs = 11_000L))
        assertTrue(ctrl.isFollowing)

        // Manual recenter resets immediately
        ctrl.onManualPan(nowMs = 20_000L)
        assertFalse(ctrl.isFollowing)
        ctrl.onRecenter()
        assertTrue(ctrl.isFollowing)
    }

    @Test
    fun altRouteDeltaLabel_formatsEnglishAndArabic() {
        // Same ETA
        assertEquals("Same", AlternativeRoutePolicy.formatDeltaLabel(610, 600, isArabic = false))
        assertEquals("نفس الوقت", AlternativeRoutePolicy.formatDeltaLabel(610, 600, isArabic = true))

        // Slower (+2 min)
        assertEquals("+2 min", AlternativeRoutePolicy.formatDeltaLabel(720, 600, isArabic = false))
        assertEquals("+2 د", AlternativeRoutePolicy.formatDeltaLabel(720, 600, isArabic = true))

        // Faster (-4 min / -4 د)
        assertEquals("-4 min", AlternativeRoutePolicy.formatDeltaLabel(360, 600, isArabic = false))
        assertEquals("-4 د", AlternativeRoutePolicy.formatDeltaLabel(360, 600, isArabic = true))
    }

    @Test
    fun autoAdoptTracker_promotesAlternativeAfter45mProgress() {
        val activeRoute = makeRoute(
            "active",
            listOf(GeoPoint(25.2850, 51.5300), GeoPoint(25.2900, 51.5300)),
            travelTimeSec = 600
        )
        // Parallel road ~100m east of active route
        val altRoute = makeRoute(
            "alt",
            listOf(GeoPoint(25.2850, 51.5310), GeoPoint(25.2900, 51.5310)),
            travelTimeSec = 660
        )
        val alts = listOf(activeRoute, altRoute)
        val tracker = AlternativeRoutePolicy.AutoAdoptTracker()

        // First fix snapped onto alternative (0m progress so far) -> does not promote yet
        val p1 = GeoPoint(25.2855, 51.5310)
        assertNull(tracker.update(p1, activeRouteDistMeters = 100.0, alternatives = alts, activeRouteIndex = 0))

        // Second fix only ~22m further north -> still < 45m
        val p2 = GeoPoint(25.2857, 51.5310)
        assertNull(tracker.update(p2, activeRouteDistMeters = 100.0, alternatives = alts, activeRouteIndex = 0))

        // Third fix ~66m north of start -> >= 45m progress, smoothly promotes index 1
        val p3 = GeoPoint(25.2861, 51.5310)
        assertEquals(1, tracker.update(p3, activeRouteDistMeters = 100.0, alternatives = alts, activeRouteIndex = 0))
    }

    @Test
    fun highContrastCarStyle_usesDistinctHighContrastColorsOnEmeraldBase() {
        val standard = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = true,
            tomtomApiKey = "test-key",
            systemDarkMode = false,
            highContrastCar = false
        )
        val car = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DOHA_DUSK,
            showTraffic = true,
            tomtomApiKey = "test-key",
            systemDarkMode = false,
            highContrastCar = true
        )
        assertTrue(car.contains("#172220"))
        assertTrue(car.contains("#233330"))
        assertTrue(car.contains("#F7D36C"))
        assertTrue(car.contains("#344A45"))
        assertTrue("highContrastCar must visibly differ from standard dark theme", standard != car)
    }
}
