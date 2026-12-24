package com.sahl.maps.car

import android.app.Application
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.nav.SpeedAlertLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CarSpeedHudTrafficTest {

    private fun sampleRoute(
        delaySec: Int = 0,
        sections: List<TrafficSection> = emptyList()
    ): RoutePlan {
        val pts = listOf(
            GeoPoint(25.2850, 51.5310),
            GeoPoint(25.2860, 51.5320),
            GeoPoint(25.2870, 51.5330)
        )
        return RoutePlan(
            destination = PlaceResult("dest", "Corniche", "Doha", pts.last()),
            points = pts,
            steps = emptyList(),
            trafficSections = sections,
            lengthMeters = 1200,
            travelTimeSeconds = 300,
            trafficDelaySeconds = delaySec
        )
    }

    @Test
    fun freeDrive_hidesTrafficTrackAndDelayRow_usesDefaultBorder() {
        val state = CarSpeedHudView.evaluateTrafficHud(
            speedAlertLevel = SpeedAlertLevel.NORMAL,
            isNavigating = false,
            route = sampleRoute(delaySec = 420),
            traversedPointIndex = 0
        )
        assertFalse(state.showTrafficTrack)
        assertFalse(state.showDelayRow)
        assertEquals(HudTrafficSeverity.CLEAR, state.severity)
        assertEquals(HudBorderStyle.DEFAULT, state.borderStyle)
    }

    @Test
    fun clearRouteDuringNav_keepsSpeedCardClean_withoutEmbeddedTrackOrDelayRow() {
        val state = CarSpeedHudView.evaluateTrafficHud(
            speedAlertLevel = SpeedAlertLevel.NORMAL,
            isNavigating = true,
            route = sampleRoute(delaySec = 30),
            traversedPointIndex = 0
        )
        assertFalse(state.showTrafficTrack)
        assertFalse(state.showDelayRow)
        assertEquals(HudTrafficSeverity.CLEAR, state.severity)
        assertEquals(HudBorderStyle.DEFAULT, state.borderStyle)
    }

    @Test
    fun moderateTraffic_keepsSpeedCardClean_whilePreservingSeverityMetadata() {
        val route = sampleRoute(
            delaySec = 240,
            sections = listOf(TrafficSection(1, 2, CongestionLevel.MODERATE, 240))
        )
        val state = CarSpeedHudView.evaluateTrafficHud(
            speedAlertLevel = SpeedAlertLevel.NORMAL,
            isNavigating = true,
            route = route,
            traversedPointIndex = 0
        )
        assertFalse(state.showTrafficTrack)
        assertFalse(state.showDelayRow)
        assertEquals(HudTrafficSeverity.MODERATE, state.severity)
        assertEquals(4, state.delayMinutes)
        assertEquals(CarSpeedHudView.COLOR_TRAFFIC_MOD, state.accentColor)
        assertEquals(HudBorderStyle.DEFAULT, state.borderStyle)
        assertEquals("+4 min", CarSpeedHudView.formatDelayLabel(state.delayMinutes, isArabic = false))
        assertEquals("+4 د", CarSpeedHudView.formatDelayLabel(state.delayMinutes, isArabic = true))
    }

    @Test
    fun heavyJam_keepsSpeedCardMinimal_withoutClutteringSpeedCardBorder() {
        val route = sampleRoute(
            delaySec = 360,
            sections = listOf(TrafficSection(1, 2, CongestionLevel.HEAVY, 360))
        )
        val state = CarSpeedHudView.evaluateTrafficHud(
            speedAlertLevel = SpeedAlertLevel.NORMAL,
            isNavigating = true,
            route = route,
            traversedPointIndex = 0
        )
        assertFalse(state.showTrafficTrack)
        assertFalse(state.showDelayRow)
        assertEquals(HudTrafficSeverity.HEAVY, state.severity)
        assertEquals(CarSpeedHudView.COLOR_TRAFFIC_HEAVY, state.accentColor)
        assertEquals(HudBorderStyle.DEFAULT, state.borderStyle)
    }

    @Test
    fun overspeeding_alwaysAppliesOverspeedBorder() {
        val route = sampleRoute(
            delaySec = 480,
            sections = listOf(TrafficSection(0, 2, CongestionLevel.HEAVY, 480))
        )
        val state = CarSpeedHudView.evaluateTrafficHud(
            speedAlertLevel = SpeedAlertLevel.OVER_RED,
            isNavigating = true,
            route = route,
            traversedPointIndex = 0
        )
        assertFalse(state.showTrafficTrack)
        assertFalse(state.showDelayRow)
        assertEquals(HudTrafficSeverity.HEAVY, state.severity)
        assertEquals(HudBorderStyle.OVERSPEED, state.borderStyle)
        assertEquals(2.0f, state.borderStyle.strokeWidthDp, 0.01f)
    }

    @Test
    fun hudWidth_remainsCompactAndConstant_andHeightDoesNotGrowForTraffic() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val view = CarSpeedHudView(context)
        val unspec = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)

        // Free drive, no speed limit
        view.update(speedKmh = 50, speedLimitKmh = null, route = null, traversedPointIndex = 0, isNavigating = false)
        view.measure(unspec, unspec)
        val wNoLimit = view.measuredWidth
        val hNoLimit = view.measuredHeight
        assertTrue("HUD width should stay readable and constant (76..84dp), was ${wNoLimit / density}dp", wNoLimit in (76f * density).toInt()..(84f * density).toInt())

        // Free drive, speed limit badge visible (e.g. 80)
        view.update(speedKmh = 50, speedLimitKmh = 80, route = null, traversedPointIndex = 0, isNavigating = false)
        view.measure(unspec, unspec)
        assertEquals("Width must not expand when speed limit appears", wNoLimit, view.measuredWidth)
        assertTrue("Height should grow vertically when speed limit appears", view.measuredHeight > hNoLimit)
        val hWithLimit = view.measuredHeight

        // Active navigation with 3-digit speed limit and heavy traffic: Speed card stays minimal (no embedded traffic bar)
        val jamRoute = sampleRoute(
            delaySec = 420,
            sections = listOf(TrafficSection(0, 2, CongestionLevel.HEAVY, 420))
        )
        view.update(speedKmh = 110, speedLimitKmh = 120, route = jamRoute, traversedPointIndex = 0, isNavigating = true)
        view.measure(unspec, unspec)
        assertEquals("Width must not expand for 3-digit speed limit", wNoLimit, view.measuredWidth)
        assertEquals("Height must stay clean and identical when traffic is relocated", hWithLimit, view.measuredHeight)
    }
}
