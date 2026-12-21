package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentAndAltRouteUxTest {

    @Test
    fun incidentDeduplicator_blocksSameIdAndNearbySameKindForTripAndCooldown() {
        val dedup = IncidentAlertDeduplicator(cooldownMs = 15 * 60 * 1_000L)
        val t0 = 1_000_000L

        // First sighting alerts
        assertTrue(dedup.shouldShowIncident("inc-1", 25.2850, 51.5300, "CLOSURE", routeId = 10L, nowMs = t0))
        // Exact same ID on same trip -> blocked
        assertFalse(dedup.shouldShowIncident("inc-1", 25.2850, 51.5300, "CLOSURE", routeId = 10L, nowMs = t0 + 10_000L))
        // Different ID from API refresh, same ~150m grid & same kind -> blocked
        assertFalse(dedup.shouldShowIncident("inc-2", 25.2854, 51.5303, "CLOSURE", routeId = 10L, nowMs = t0 + 20_000L))
        // Different kind at same location -> allowed
        assertTrue(dedup.shouldShowIncident("inc-3", 25.2850, 51.5300, "ACCIDENT", routeId = 10L, nowMs = t0 + 25_000L))
        // Same kind far away (> 500m) -> allowed
        assertTrue(dedup.shouldShowIncident("inc-4", 25.2920, 51.5300, "CLOSURE", routeId = 10L, nowMs = t0 + 30_000L))

        // Same trip after 15 min -> STILL blocked for the duration of the active trip
        assertFalse(dedup.shouldShowIncident("inc-1", 25.2850, 51.5300, "CLOSURE", routeId = 10L, nowMs = t0 + 20 * 60 * 1_000L))

        // Record a fresh incident at t1, then resetTrip / reroute within 15 min cooldown -> still blocked
        val t1 = t0 + 25 * 60 * 1_000L
        assertTrue(dedup.shouldShowIncident("inc-5", 25.3000, 51.5400, "CLOSURE", routeId = 10L, nowMs = t1))
        dedup.resetTrip()
        assertFalse(dedup.shouldShowIncident("inc-5", 25.3000, 51.5400, "CLOSURE", routeId = 11L, nowMs = t1 + 5 * 60 * 1_000L))

        // New trip after 15 min cooldown expires -> allowed again
        assertTrue(dedup.shouldShowIncident("inc-5", 25.3000, 51.5400, "CLOSURE", routeId = 12L, nowMs = t1 + 16 * 60 * 1_000L))
    }

    @Test
    fun incidentDeduplicator_blocksRepeatedJamForSameSegment() {
        val dedup = IncidentAlertDeduplicator()
        val t0 = 5_000_000L

        assertTrue(dedup.shouldShowJam(routeId = 42L, startPointIndex = 120, lat = 25.2800, lon = 51.5200, nowMs = t0))
        assertFalse(dedup.shouldShowJam(routeId = 42L, startPointIndex = 120, lat = 25.2801, lon = 51.5201, nowMs = t0 + 6_000L))
        assertTrue(dedup.shouldShowJam(routeId = 42L, startPointIndex = 250, lat = 25.3000, lon = 51.5200, nowMs = t0 + 8_000L))
        assertTrue(IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS in 5_000L..6_000L)
    }

    @Test
    fun divergentMidpointAnchor_placesPillAtMidpointOfDivergentSegment() {
        val primary = (0..20).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        // Shares indices 0..5 and 15..20, diverges ~600m east in indices 6..14
        val alt = (0..20).map { i ->
            val lonOffset = if (i in 6..14) 0.006 else 0.0
            GeoPoint(25.2800 + i * 0.001, 51.5300 + lonOffset)
        }

        val anchor = AlternativeRoutePolicy.findDivergentMidpointAnchor(alt, primary)
        assertNotNull(anchor)
        val distFromPrimary = GeoMath.distanceToPolylineMeters(anchor!!, primary)
        assertTrue("Anchor must sit well off primary route, got ${distFromPrimary}m", distFromPrimary > 400.0)
        // Midpoint of divergent segment 6..14 is near index 10 (lat ~ 25.2900)
        assertEquals(25.2900, anchor.lat, 0.0012)
        assertEquals(51.5360, anchor.lon, 0.0005)
    }

    @Test
    fun divergentMidpointAnchor_picksLongestDivergentRunWhenMultipleExist() {
        val primary = (0..30).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val alt = (0..30).map { i ->
            val lonOffset = when (i) {
                in 3..5 -> 0.004   // short divergent loop (~220m)
                in 12..24 -> 0.005 // long divergent loop (~1.3km)
                else -> 0.0
            }
            GeoPoint(25.2800 + i * 0.001, 51.5300 + lonOffset)
        }

        val anchor = AlternativeRoutePolicy.findDivergentMidpointAnchor(alt, primary)
        assertNotNull(anchor)
        // Expected midpoint near index 18 (lat ~ 25.2980)
        assertEquals(25.2980, anchor!!.lat, 0.0015)
        assertEquals(51.5350, anchor.lon, 0.0005)
    }

    @Test
    fun formatDeltaLabel_matchesSignUnitAndLocalizationSpec() {
        assertEquals("-2 min", AlternativeRoutePolicy.formatDeltaLabel(480, 600, isArabic = false))
        assertEquals("-2 د", AlternativeRoutePolicy.formatDeltaLabel(480, 600, isArabic = true))
        assertEquals("+4 min", AlternativeRoutePolicy.formatDeltaLabel(840, 600, isArabic = false))
        assertEquals("+4 د", AlternativeRoutePolicy.formatDeltaLabel(840, 600, isArabic = true))
        assertEquals("Same", AlternativeRoutePolicy.formatDeltaLabel(600, 600, isArabic = false))
        assertEquals("نفس الوقت", AlternativeRoutePolicy.formatDeltaLabel(600, 600, isArabic = true))
    }
}
