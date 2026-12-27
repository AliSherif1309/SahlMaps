package com.sahl.maps

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LinkResolution
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver
import com.sahl.maps.nav.CameraAlertEngine
import com.sahl.maps.nav.HighwayExitHelper
import com.sahl.maps.ui.ClipboardLocationDetector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingAndShareV268Test {

    @Test
    fun shareGoogleAndConsentWallRedirect_resolveCleanly() = runBlocking {
        assertTrue(SearchLinkResolver.looksLikeMapLink("https://share.google/abc123XYZ"))
        assertTrue(SearchLinkResolver.looksLikeMapLink("https://app.goo.gl/maps/abc123"))
        assertNotNull(ClipboardLocationDetector.detect("https://share.google/abc123XYZ"))

        val consentUrl =
            "https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FSouq%2BWaqif%2F%4025.2867%2C51.5334%2C17z%2Fdata%3D!8m2!3d25.286712!4d51.533412"
        val unwrapped = SearchLinkResolver.unwrapConsentRedirect(consentUrl)
        assertNotNull(unwrapped)
        assertTrue(unwrapped!!.startsWith("https://www.google.com/maps/place/"))

        val resolved = SearchLinkResolver.resolve(
            rawText = "Souq Waqif\nhttps://share.google/abc123XYZ",
            redirectFollower = {
                SearchLinkResolver.RedirectOutcome(
                    finalUrl = "https://www.google.com/maps/place/@25.286712,51.533412,17z"
                )
            }
        ) as? LinkResolution.ExactCoordinate
        assertNotNull(resolved)
        assertEquals(25.286712, resolved!!.point.lat, 1e-6)
        assertEquals(51.533412, resolved.point.lon, 1e-6)
        assertEquals("Souq Waqif", resolved.label)
    }

    @Test
    fun htmlSnippet_decodesEntitiesContentFirstMetaAndStaticMapMarkers() {
        val html = """
            <html><head>
            <meta content="Katara Cultural Village" itemprop="name">
            <meta content="https://maps.google.com/maps/api/staticmap?markers=color:red%7C25.360211%252C51.526142&amp;zoom=15" property="og:image">
            </head></html>
        """.trimIndent()
        val res = SearchLinkResolver.extractFromHtmlSnippet(html, "https://maps.app.goo.gl/test")
            as? LinkResolution.ExactCoordinate
        assertNotNull(res)
        assertEquals(25.360211, res!!.point.lat, 1e-6)
        assertEquals(51.526142, res.point.lon, 1e-6)
        assertEquals("Katara Cultural Village", res.label)
    }

    @Test
    fun coordinates_parseArabicDmsLabeledMultilineAndPlusCodeWithCity() {
        val arabicDms = SearchCoordinateHelper.parseCoordinates("""25°17'07.4"ش 51°31'51.6"ق""")
        assertNotNull(arabicDms)
        assertEquals(25.285389, arabicDms!!.lat, 1e-5)
        assertEquals(51.531000, arabicDms.lon, 1e-5)

        val labeled = SearchCoordinateHelper.parseCoordinates("إحداثيات: ٢٥٫٢٨٥٤٤٧، ٥١٫٥٣١٠٤٠")
        assertNotNull(labeled)
        assertEquals(25.285447, labeled!!.lat, 1e-6)
        assertEquals(51.531040, labeled.lon, 1e-6)

        val multiline = SearchCoordinateHelper.parseCoordinates("Pinned Location\n25.285447, 51.531040\nDoha, Qatar")
        assertNotNull(multiline)
        assertEquals(25.285447, multiline!!.lat, 1e-6)
        assertEquals(51.531040, multiline.lon, 1e-6)

        val plusWithCity = SearchCoordinateHelper.parseCoordinates("7HQH7GPJ+5C Doha")
        assertNotNull(plusWithCity)
        assertEquals(25.2854, plusWithCity!!.lat, 0.002)
        assertEquals(51.5310, plusWithCity.lon, 0.002)

        val shortPlusArabicCity = SearchCoordinateHelper.parseCoordinates("7GPJ+5C الدوحة", GeoPoint(25.29, 51.52))
        assertNotNull(shortPlusArabicCity)
        assertEquals(plusWithCity.lat, shortPlusArabicCity!!.lat, 1e-6)
    }

    @Test
    fun highwayExits_supportArabicLettersAndRoadShieldFallback() {
        assertEquals("14B", HighwayExitHelper.normalizeExitToken("مخرج رقم ١٤ ب"))
        assertEquals("14A", HighwayExitHelper.extractFromInstruction("الزم اليمين عند المخرج 14أ باتجاه المطار"))

        val stepWithRoad = NavStep(
            point = GeoPoint(25.28, 51.53),
            instruction = "Keep right onto E11",
            street = "Doha Expressway",
            routeOffsetMeters = 0,
            maneuver = ManeuverKind.SLIGHT_RIGHT,
            roadNumbers = listOf("E11")
        )
        assertEquals("E11", HighwayExitHelper.formatRoadShield(stepWithRoad))
    }

    @Test
    fun curvedRouteRadar_detectedAroundHighwayBendPast45Degrees() {
        // Vehicle heading North (0°) approaching a sweeping right-hand highway bend to East (90°).
        // Camera sits ~250m ahead along the curve (bearing ~60° from current position, > 45° straight cone).
        val route = listOf(
            GeoPoint(25.2800, 51.5300),
            GeoPoint(25.2809, 51.5300), // ~100m North
            GeoPoint(25.2812, 51.5312), // curves East
            GeoPoint(25.2812, 51.5326)  // ~140m further East
        )
        val camOnCurve = CameraPin(
            id = "cam_curve_1",
            lat = 25.2812,
            lon = 51.5322,
            type = CameraType.SPEED,
            label = "100 km/h",
            bearingDeg = 90f,
            speedLimitKmh = 100
        )
        val alert = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(camOnCurve),
            currentPos = route[0],
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 95f,
            routePoints = route,
            traversedPointIndex = 0
        )
        assertNotNull("Radar on curving highway corridor must be detected ahead", alert)
        assertEquals("cam_curve_1", alert!!.camera.id)
    }
}
