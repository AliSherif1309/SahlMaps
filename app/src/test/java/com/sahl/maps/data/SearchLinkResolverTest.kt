package com.sahl.maps.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchLinkResolverTest {

    @Test
    fun parseDms_supportsStandardTypographicAndReversedHemisphere() {
        val p1 = SearchCoordinateHelper.parseCoordinates("""25°17'07.4"N 51°31'51.6"E""")
        assertNotNull(p1)
        assertEquals(25.285389, p1!!.lat, 1e-5)
        assertEquals(51.531000, p1.lon, 1e-5)

        val p2 = SearchCoordinateHelper.parseCoordinates("""N 25°17'07.4", E 51°31'51.6"""")
        assertNotNull(p2)
        assertEquals(25.285389, p2!!.lat, 1e-5)
        assertEquals(51.531000, p2.lon, 1e-5)

        val pDdm = SearchCoordinateHelper.parseCoordinates("""25°17.123′N, 51°31.860′E""")
        assertNotNull(pDdm)
        assertEquals(25.285383, pDdm!!.lat, 1e-5)
        assertEquals(51.531000, pDdm.lon, 1e-5)

        val pEastFirst = SearchCoordinateHelper.parseCoordinates("""51°31'51.6"E 25°17'07.4"N""")
        assertNotNull(pEastFirst)
        assertEquals(25.285389, pEastFirst!!.lat, 1e-5)
        assertEquals(51.531000, pEastFirst.lon, 1e-5)

        // Invalid minutes >= 60
        assertNull(SearchCoordinateHelper.parseCoordinates("""25°65'00"N 51°31'00"E"""))
    }

    @Test
    fun parseGeoUri_supportsDirectAndZeroZeroQuery() {
        val direct = SearchCoordinateHelper.parseCoordinates("geo:25.2854,51.5310?z=16")
        assertNotNull(direct)
        assertEquals(25.2854, direct!!.lat, 1e-6)
        assertEquals(51.5310, direct.lon, 1e-6)

        val qCoords = SearchCoordinateHelper.parseCoordinates("geo:0,0?q=25.300015,51.505045(Katara%20Tower)")
        assertNotNull(qCoords)
        assertEquals(25.300015, qCoords!!.lat, 1e-6)
        assertEquals(51.505045, qCoords.lon, 1e-6)

        // Query-only geo URI returns null from parseCoordinates so SearchLinkResolver extracts text
        assertNull(SearchCoordinateHelper.parseCoordinates("geo:0,0?q=Souq+Waqif+Doha"))
    }

    @Test
    fun parsePlusCode_decodesFullAndRecoversShortRelativeToReference() {
        // Full 10-char Plus Code in Doha (~25.2854, 51.5310)
        val full = SearchCoordinateHelper.parseCoordinates("7HQH7GPJ+5C")
        assertNotNull(full)
        assertEquals(25.2854, full!!.lat, 0.002)
        assertEquals(51.5310, full.lon, 0.002)

        // Short Plus Code requires referencePoint
        assertNull(SearchCoordinateHelper.parseCoordinates("7GPJ+5C"))

        val ref = GeoPoint(25.2900, 51.5200)
        val recovered = SearchCoordinateHelper.parseCoordinates("7GPJ+5C", ref)
        assertNotNull(recovered)
        assertEquals(full.lat, recovered!!.lat, 1e-6)
        assertEquals(full.lon, recovered.lon, 1e-6)
    }

    @Test
    fun extractFromUrl_handlesGoogleAndAppleMapsPatternsWithBang3dPriority() {
        // !3d!4d exact pin must take priority over @ viewport center
        val bangOverAt = SearchLinkResolver.extractFromUrl(
            "https://www.google.com/maps/place/Souq+Waqif/@25.280000,51.520000,15z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d25.286712!4d51.533412"
        )
        assertTrue(bangOverAt is LinkResolution.ExactCoordinate)
        val exactBang = bangOverAt as LinkResolution.ExactCoordinate
        assertEquals(25.286712, exactBang.point.lat, 1e-6)
        assertEquals(51.533412, exactBang.point.lon, 1e-6)
        assertEquals("Souq Waqif", exactBang.label)

        val qRes = SearchLinkResolver.extractFromUrl(
            "https://maps.google.com/?q=25.3189,51.5312(City+Center+Doha)"
        ) as LinkResolution.ExactCoordinate
        assertEquals(25.3189, qRes.point.lat, 1e-6)
        assertEquals(51.5312, qRes.point.lon, 1e-6)
        assertEquals("City Center Doha", qRes.label)

        val appleRes = SearchLinkResolver.extractFromUrl(
            "https://maps.apple.com/?ll=25.2854,51.5310&q=Al+Corniche"
        ) as LinkResolution.ExactCoordinate
        assertEquals(25.2854, appleRes.point.lat, 1e-6)
        assertEquals(51.5310, appleRes.point.lon, 1e-6)
        assertEquals("Al Corniche", appleRes.label)

        val destRes = SearchLinkResolver.extractFromUrl(
            "https://www.google.com/maps/dir/?api=1&destination=25.2600,51.5600"
        ) as LinkResolution.ExactCoordinate
        assertEquals(25.2600, destRes.point.lat, 1e-6)
        assertEquals(51.5600, destRes.point.lon, 1e-6)

        val fallback = SearchLinkResolver.extractFromUrl(
            "https://www.google.com/maps/search/?api=1&query=Hamad+International+Airport"
        ) as LinkResolution.FallbackQuery
        assertEquals("Hamad International Airport", fallback.query)
    }

    @Test
    fun resolve_followsShortLinkFromWhatsappText() = runBlocking {
        val sharedWhatsapp = "Check this spot: https://maps.app.goo.gl/abc123XYZ let's meet there"
        val resolved = SearchLinkResolver.resolve(
            rawText = sharedWhatsapp,
            redirectFollower = { shortUrl ->
                assertEquals("https://maps.app.goo.gl/abc123XYZ", shortUrl)
                SearchLinkResolver.RedirectOutcome(
                    finalUrl = "https://www.google.com/maps/place/Katara+Mosque/@25.3590,51.5250,17z/data=!3m1!4b1!4m5!3m4!1s0x0:0x0!8m2!3d25.359812!4d51.526145"
                )
            }
        )
        assertTrue(resolved is LinkResolution.ExactCoordinate)
        val exact = resolved as LinkResolution.ExactCoordinate
        assertEquals(25.359812, exact.point.lat, 1e-6)
        assertEquals(51.526145, exact.point.lon, 1e-6)
        assertEquals("Katara Mosque", exact.label)
    }

    @Test
    fun resolve_parsesGeoUriAndEmbeddedRawLatLonText() = runBlocking {
        val geo = SearchLinkResolver.resolve("geo:25.2854,51.5310?q=25.2854,51.5310(Souq+Waqif)")
        assertTrue(geo is LinkResolution.ExactCoordinate)
        val geoExact = geo as LinkResolution.ExactCoordinate
        assertEquals(25.2854, geoExact.point.lat, 1e-5)
        assertEquals(51.5310, geoExact.point.lon, 1e-5)

        val rawEmbedded = SearchLinkResolver.resolve("Meet me at 25.36920, 51.55130 near the marina")
        assertTrue(rawEmbedded is LinkResolution.ExactCoordinate)
        val rawExact = rawEmbedded as LinkResolution.ExactCoordinate
        assertEquals(25.3692, rawExact.point.lat, 1e-5)
        assertEquals(51.5513, rawExact.point.lon, 1e-5)
    }
}
