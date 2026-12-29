package com.sahl.maps.nav

import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.map.MapRouteGeometryMath
import com.sahl.maps.ui.map.MapRouteLayerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused smoke & contract tests for the modules extracted from
 * [NavigationEngine] and [MapRouteRenderer] in Wave 8.
 */
class Wave8ExtractedModulesTest {

    @Test
    fun voicePromptFormatter_roundsAndFormatsBilingualOrdinals() {
        assertEquals(0, NavVoicePromptFormatter.roundVoiceDistance(-5))
        assertEquals(50, NavVoicePromptFormatter.roundVoiceDistance(46))
        assertEquals(250, NavVoicePromptFormatter.roundVoiceDistance(240))
        assertEquals(1200, NavVoicePromptFormatter.roundVoiceDistance(1180))

        assertEquals("2nd exit", NavVoicePromptFormatter.formatRoundaboutExitOrdinal(2, isArabic = false))
        assertEquals("11th exit", NavVoicePromptFormatter.formatRoundaboutExitOrdinal(11, isArabic = false))
        assertEquals("المخرج الثاني", NavVoicePromptFormatter.formatRoundaboutExitOrdinal(2, isArabic = true))
    }

    @Test
    fun voicePromptFormatter_sanitizesRingRoadAndPreservesKmh() {
        val en = NavVoicePromptFormatter.sanitizeForSpeech("D-Ring Rd / Salwa Rd at 80 km/h", isArabic = false)
        assertTrue(en.contains("D Ring Road"))
        assertTrue(en.contains("km/h"))

        val ar = NavVoicePromptFormatter.sanitizeForSpeech("D-Ring Rd", isArabic = true)
        assertTrue(ar.contains("الدائري الرابع"))
    }

    @Test
    fun routePolicy_parsesGeoSspAndValidatesArrivalGuards() {
        val target = NavRoutePolicy.parseGeoSsp("25.2854,51.5310?q=25.2854,51.5310(Souq%20Waqif)")
        assertTrue(target is NavigationEngine.ParsedGeoTarget.Coordinates)
        val coords = target as NavigationEngine.ParsedGeoTarget.Coordinates
        assertEquals("Souq Waqif", coords.label)
        assertEquals(25.2854, coords.point.lat, 1e-6)

        assertTrue(NavRoutePolicy.isBlockingArrivalManeuver(ManeuverKind.TURN_RIGHT))
        assertFalse(NavRoutePolicy.isBlockingArrivalManeuver(ManeuverKind.ARRIVE))
    }

    @Test
    fun mapRouteGeometryMath_smoothsAndComputesTurnArrowVisuals() {
        val raw = listOf(
            GeoPoint(25.2800, 51.5200),
            GeoPoint(25.2810, 51.5200),
            GeoPoint(25.2810, 51.5210)
        )
        val smoothed = MapRouteGeometryMath.smoothRouteCorners(raw)
        assertTrue(smoothed.points.size >= raw.size)
        assertEquals(raw.first(), smoothed.points.first())
        assertEquals(raw.last(), smoothed.points.last())

        val visualsFar = MapRouteGeometryMath.computeTurnArrowVisuals(distanceToStepMeters = 900, currentlyVisible = false)
        assertFalse(visualsFar.visible)
        val visualsNear = MapRouteGeometryMath.computeTurnArrowVisuals(distanceToStepMeters = 100, currentlyVisible = false)
        assertTrue(visualsNear.visible)
        assertTrue(visualsNear.opacity > 0.9f)
    }

    @Test
    fun mapRouteLayerPolicy_computesTrafficGradientSpansAndCameraStops() {
        val stops = MapRouteLayerPolicy.cameraIconZoomStops(
            baseStops = listOf(9 to 0.36f, 12 to 0.54f),
            scale = 1.0f
        )
        assertEquals(2, stops.size)
        assertEquals(0.36f, stops[0].second, 1e-4f)

        val cumDist = doubleArrayOf(0.0, 100.0, 200.0, 300.0)
        val spans = MapRouteLayerPolicy.buildTrafficGradientSpans(
            cumulativeDistances = cumDist,
            trafficSections = listOf(MapRouteRenderer.RouteTrafficSpan(1, 2, CongestionLevel.HEAVY)),
            baseStartAlongM = 0.0
        )
        assertEquals(1, spans.size)
        assertEquals(1.0 / 3.0, spans[0].startFrac, 1e-4)
        assertEquals(2.0 / 3.0, spans[0].endFrac, 1e-4)

        val stopsPassed = MapRouteLayerPolicy.computePassedRouteGradientStops(
            puckAlongM = 50.0,
            trimmedBaseAlongM = 0.0,
            currentLineLengthM = 500.0,
            behindFeatherMeters = 1.5
        )
        assertNotNull(stopsPassed)
        assertTrue(stopsPassed.transparentEndFrac < stopsPassed.solidStartFrac)
        assertEquals(stopsPassed.puckFrac, stopsPassed.solidStartFrac, 1e-6)
    }
}
