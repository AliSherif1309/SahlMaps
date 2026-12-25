package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.SavedBump
import com.sahl.maps.data.SavedBumpsStore
import com.sahl.maps.ui.MapRouteRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AltRouteColorsAndSpeedBumpsV246Test {

    // --- 1. Alternative Route Colors & Pill Palettes ---

    @Test
    fun altRouteColors_matchExactFasterMint_SameOrange_SlowerRedSpec() {
        val faster = AlternativeRoutePolicy.AltRouteDeltaTone.FASTER
        val same = AlternativeRoutePolicy.AltRouteDeltaTone.SAME_ETA
        val slower = AlternativeRoutePolicy.AltRouteDeltaTone.SLOWER

        assertEquals("#00E676", MapRouteRenderer.resolveAltRouteLineColor(faster, isDark = true))
        assertEquals("#00E676", MapRouteRenderer.resolveAltRouteLineColor(faster, isDark = false))
        assertEquals("#FFA726", MapRouteRenderer.resolveAltRouteLineColor(same, isDark = true))
        assertEquals("#FFA726", MapRouteRenderer.resolveAltRouteLineColor(same, isDark = false))
        assertEquals("#EF5350", MapRouteRenderer.resolveAltRouteLineColor(slower, isDark = true))
        assertEquals("#EF5350", MapRouteRenderer.resolveAltRouteLineColor(slower, isDark = false))

        // Fork gate badge borders match line colors on both dark and light themes
        assertEquals("#00E676", MapRouteRenderer.resolveForkGatePalette(false, isDark = true, isFaster = true, deltaTone = faster).borderHex)
        assertEquals("#00E676", MapRouteRenderer.resolveForkGatePalette(false, isDark = false, isFaster = true, deltaTone = faster).borderHex)
        assertEquals("#FFA726", MapRouteRenderer.resolveForkGatePalette(false, isDark = true, isFaster = false, deltaTone = same).borderHex)
        assertEquals("#FFA726", MapRouteRenderer.resolveForkGatePalette(false, isDark = false, isFaster = false, deltaTone = same).borderHex)
        assertEquals("#EF5350", MapRouteRenderer.resolveForkGatePalette(false, isDark = true, isFaster = false, deltaTone = slower).borderHex)
        assertEquals("#EF5350", MapRouteRenderer.resolveForkGatePalette(false, isDark = false, isFaster = false, deltaTone = slower).borderHex)

        // Stroke styling & dash array remain completely unchanged
        assertEquals(3.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[0], 0.001f)
        assertEquals(2.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[1], 0.001f)
        assertEquals(0.70f, MapRouteRenderer.ALT_ROUTE_WIDTH_RATIO, 0.001f)
    }

    // --- 2. Overpass Single-Request traffic_calming Query & Parsing ---

    @Test
    fun overpassQuery_includesTrafficSignalsAndTrafficCalmingInSameRequest() {
        val route = listOf(GeoPoint(25.2800, 51.5300), GeoPoint(25.2850, 51.5300))
        val query = RouteTrafficSignalEnricher.buildBatchedTrafficSignalQuery(route)
        assertTrue(query.contains("""node["highway"="traffic_signals"]"""))
        assertTrue(query.contains("""node["traffic_calming"~"^(bump|hump|table|cushion|rumble_strip)$"]"""))
    }

    @Test
    fun parseTrafficCalmingNodes_filtersSupportedTypesOnlyAndDoesNotLeakSignals() {
        val json = """
            {
              "elements": [
                {"type":"node","lat":25.2810,"lon":51.5300,"tags":{"traffic_calming":"bump"}},
                {"type":"node","lat":25.2820,"lon":51.5300,"tags":{"traffic_calming":"hump"}},
                {"type":"node","lat":25.2830,"lon":51.5300,"tags":{"traffic_calming":"table"}},
                {"type":"node","lat":25.2840,"lon":51.5300,"tags":{"traffic_calming":"cushion"}},
                {"type":"node","lat":25.2850,"lon":51.5300,"tags":{"traffic_calming":"rumble_strip"}},
                {"type":"node","lat":25.2860,"lon":51.5300,"tags":{"traffic_calming":"choker"}},
                {"type":"node","lat":25.2870,"lon":51.5300,"tags":{"highway":"traffic_signals"}}
              ]
            }
        """.trimIndent()

        val bumps = RouteTrafficSignalEnricher.parseTrafficCalmingNodes(json)
        assertEquals(5, bumps.size)

        val signals = RouteTrafficSignalEnricher.parseTrafficSignalNodes(json)
        assertEquals(1, signals.size)
        assertEquals(25.2870, signals[0].lat, 0.0001)
    }

    // --- 3. 25m Clustering & Saved Bump Merge ---

    @Test
    fun clusterSpeedBumps_mergesNearbyNodesWithin25mAndDropsOffRoute() {
        val route = listOf(GeoPoint(25.2700, 51.5300), GeoPoint(25.2800, 51.5300))
        val raw = listOf(
            GeoPoint(25.27500, 51.53000),
            GeoPoint(25.27512, 51.53002), // ~13m north -> clusters with first
            GeoPoint(25.27750, 51.53000), // ~265m north -> separate bump
            GeoPoint(25.27500, 51.53150)  // ~150m east off-route -> dropped
        )
        val clustered = RouteTrafficSignalEnricher.clusterSpeedBumps(raw, route)
        assertEquals(2, clustered.size)
    }

    @Test
    fun mergeBumps_deduplicatesWithin25mAndPrefersSavedCoordinates() {
        val saved = listOf(GeoPoint(25.28000, 51.53000))
        val overpass = listOf(
            GeoPoint(25.28010, 51.53000), // ~11m away -> deduplicated
            GeoPoint(25.28100, 51.53000)  // ~111m away -> kept
        )
        val merged = RouteTrafficSignalEnricher.mergeBumps(overpass, saved)
        assertEquals(2, merged.size)
        assertEquals(25.28000, merged[0].lat, 0.00001)
        assertEquals(25.28100, merged[1].lat, 0.00001)
    }

    // --- 4. Local SavedBumpsStore Persistence & Undo ---

    @Test
    fun savedBumpsStore_persistsDedupsAndRemovesById() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SavedBumpsStore(ctx)
        store.clearAll()

        val b1 = store.addBump(GeoPoint(25.2850, 51.5300), nowMs = 1000L)
        assertNotNull(b1)
        assertEquals(1, store.count())

        // Within 15m -> deduplicated
        val dup = store.addBump(GeoPoint(25.28505, 51.53002), nowMs = 2000L)
        assertEquals(b1!!.id, dup!!.id)
        assertEquals(1, store.count())

        // JSON round-trip
        val restored = SavedBumpsStore.deserializeBumps(SavedBumpsStore.serializeBumps(store.getAll()))
        assertEquals(1, restored.size)
        assertEquals(b1.lat, restored[0].lat, 0.00001)

        // Undo remove
        assertTrue(store.removeById(b1.id))
        assertEquals(0, store.count())
        assertFalse(store.removeById("nonexistent"))
    }

    // --- 5. Proximity Warning Policy & Per-Bump Cooldown ---

    @Test
    fun speedBumpWarningPolicy_firesOnceAheadAbove25KmhWithCooldown() {
        val policy = SpeedBumpWarningPolicy()
        val user = GeoPoint(25.2800, 51.5300)
        val bumpAhead = GeoPoint(25.2811, 51.5300) // ~122m north

        // Disabled -> no alert
        assertNull(policy.evaluate(user, 45.0, 0f, true, listOf(bumpAhead), 1_000L, enabled = false))

        // Speed <= 25 km/h -> no alert
        assertNull(policy.evaluate(user, 20.0, 0f, true, listOf(bumpAhead), 1_000L, enabled = true))

        // Facing south (away from bump) -> no alert
        assertNull(policy.evaluate(user, 45.0, 180f, true, listOf(bumpAhead), 1_000L, enabled = true))

        // Valid approach -> announces once
        val first = policy.evaluate(user, 45.0, 0f, true, listOf(bumpAhead), 1_000L, enabled = true)
        assertNotNull(first)
        assertTrue(first!!.shouldAnnounce)

        // Within cooldown -> stays visible silently without re-announcing
        val repeat = policy.evaluate(user, 45.0, 0f, true, listOf(bumpAhead), 20_000L, enabled = true)
        assertNotNull(repeat)
        assertFalse(repeat!!.shouldAnnounce)

        // After cooldown expires -> may announce again
        val afterCooldown = policy.evaluate(user, 45.0, 0f, true, listOf(bumpAhead), 120_000L, enabled = true)
        assertNotNull(afterCooldown)
        assertTrue(afterCooldown!!.shouldAnnounce)
    }

    @Test
    fun speedBumpLayerConstants_areVisibleAtNavZoom15() {
        assertEquals("sahl-speed-bumps", MapRouteRenderer.LYR_SPEED_BUMPS)
        assertEquals(15.0f, MapRouteRenderer.SPEED_BUMP_MIN_ZOOM, 0.001f)
    }
}
