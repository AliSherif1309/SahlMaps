package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Step2SearchAndLinksTest {

    @Test
    fun extractFromUrl_handlesWazeSchemeAndParams() {
        val wazeScheme = SearchLinkResolver.extractFromUrl("waze://?ll=25.2854,51.5310&navigate=yes") as LinkResolution.ExactCoordinate
        assertEquals(25.2854, wazeScheme.point.lat, 1e-6)
        assertEquals(51.5310, wazeScheme.point.lon, 1e-6)
    }

    @Test
    fun extractFromHtmlSnippet_findsBang3d4dPast32Kb() {
        assertTrue(SearchLinkResolver.MAX_HTML_SCAN_CHARS >= 262_144)
        val padding = "x".repeat(80_000)
        val html = "<html><head><meta property=\"og:title\" content=\"Katara Cultural Village\"/></head><body>$padding !3d25.3598!4d51.5261</body></html>"
        val res = SearchLinkResolver.extractFromHtmlSnippet(html, "html-fixture") as LinkResolution.ExactCoordinate
        assertEquals(25.3598, res.point.lat, 1e-5)
        assertEquals(51.5261, res.point.lon, 1e-5)
    }

    @Test
    fun shouldAutoRouteFallback_blocksDistant330kmJumpAndAllowsCloseHighConfidence() {
        val doha = GeoPoint(25.2854, 51.5310)
        val dammamFar = PlaceResult("dam", "Hamad Medical Center", "Dammam, Saudi Arabia", GeoPoint(26.4207, 50.0888))
        val dohaClose = PlaceResult("doh", "Hamad Medical City Building 329", "Doha, Qatar", GeoPoint(25.2925, 51.5012))

        assertFalse(SearchLinkResolver.shouldAutoRouteFallback("Hamad Medical", dammamFar, doha))
        assertTrue(SearchLinkResolver.shouldAutoRouteFallback("Hamad Medical City", dohaClose, doha))
        assertFalse(SearchLinkResolver.shouldAutoRouteFallback("Completely Different Place", dohaClose, doha))
    }
}
