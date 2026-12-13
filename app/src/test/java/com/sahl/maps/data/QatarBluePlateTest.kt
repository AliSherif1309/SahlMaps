package com.sahl.maps.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QatarBluePlateTest {

    @Test
    fun parsesLabeledArabicInAnyOrderWithAbbreviationsAndDigits() {
        val standard = QatarAddressParser.parse("منطقة 45 شارع 820 مبنى 12")
        assertEquals(QatarBluePlateQuery(45, 820, 12), standard)

        val reversed = QatarAddressParser.parse("مبنى ١٢ شارع ٨٢٠ منطقة ٤٥")
        assertEquals(QatarBluePlateQuery(45, 820, 12), reversed)

        val abbreviated = QatarAddressParser.parse("منطقه ۴۵ ش ۸۲۰ ب ۱۲a")
        assertEquals(QatarBluePlateQuery(45, 820, 12, "A"), abbreviated)

        val villa = QatarAddressParser.parse("فيلا 7 شارع 305 م 66")
        assertEquals(QatarBluePlateQuery(66, 305, 7), villa)

        val buildingOnlyAlt = QatarAddressParser.parse("عمارة 15، ش 200، منطقة 10")
        assertEquals(QatarBluePlateQuery(10, 200, 15), buildingOnlyAlt)
    }

    @Test
    fun parsesLabeledEnglishInAnyOrderWithSuffix() {
        val full = QatarAddressParser.parse("Zone 45 Street 820 Building 12")
        assertEquals(QatarBluePlateQuery(45, 820, 12), full)

        val compact = QatarAddressParser.parse("Z45 S820 B12A")
        assertEquals(QatarBluePlateQuery(45, 820, 12, "A"), compact)

        val reversed = QatarAddressParser.parse("Bldg 12, St 820, Zone 45")
        assertEquals(QatarBluePlateQuery(45, 820, 12), reversed)
    }

    @Test
    fun parsesCompactShorthandAndPartialZoneStreet() {
        assertEquals(QatarBluePlateQuery(45, 820, 12), QatarAddressParser.parse("45 820 12"))
        assertEquals(QatarBluePlateQuery(45, 820, 12), QatarAddressParser.parse("45/820/12"))
        assertEquals(QatarBluePlateQuery(45, 820, 12), QatarAddressParser.parse("45-820-12"))
        assertEquals(QatarBluePlateQuery(45, 820, 12), QatarAddressParser.parse("45, 820, 12"))
        assertEquals(QatarBluePlateQuery(45, 820, 12, "B"), QatarAddressParser.parse("45/820/12b"))

        assertEquals(QatarBluePlateQuery(45, 820, null), QatarAddressParser.parse("منطقة 45 شارع 820"))
        assertEquals(QatarBluePlateQuery(45, 820, null), QatarAddressParser.parse("Z45 S820"))
    }

    @Test
    fun rejectsCoordinatesPhoneNumbersOutOfRangeAndPlainNames() {
        assertNull(QatarAddressParser.parse("25.2854, 51.5310"))
        assertNull(QatarAddressParser.parse("25°17'07\"N 51°31'51\"E"))
        assertNull(QatarAddressParser.parse("geo:25.2854,51.5310"))
        assertNull(QatarAddressParser.parse("05 123 456"))
        assertNull(QatarAddressParser.parse("5555 123 45"))
        assertNull(QatarAddressParser.parse("120 820 12"))
        assertNull(QatarAddressParser.parse("45 1200 12"))
        assertNull(QatarAddressParser.parse("Souq Waqif Doha"))
        assertNull(QatarAddressParser.parse("Salwa Road"))
    }

    @Test
    fun buildsValidatedSqlWhereClauseAndReverseLookupUrl() {
        val exactWhere = QatarInwaniClient.buildWhereClause(QatarBluePlateQuery(45, 820, 12, "A"))
        assertEquals("ZONE_NO=45 AND STREET_NO=820 AND BUILDING_NO=12", exactWhere)

        val partialWhere = QatarInwaniClient.buildWhereClause(QatarBluePlateQuery(45, 820, null))
        assertEquals("ZONE_NO=45 AND STREET_NO=820", partialWhere)

        assertTrue(QatarInwaniClient.isInsideQatar(25.2854, 51.5310))
        assertFalse(QatarInwaniClient.isInsideQatar(24.7136, 46.6753)) // Riyadh

        val reverseUrl = QatarInwaniClient.buildReverseLookupUrl(25.2854, 51.5310)
        assertTrue(reverseUrl.contains("geometryType=esriGeometryPoint"))
        assertTrue(reverseUrl.contains("distance=35"))
        assertTrue(reverseUrl.contains("inSR=4326"))
    }

    @Test
    fun parsesArcGisJsonExactSuffixPartialMidpointAndHandlesErrors() {
        val exactJson = """
            {
              "features": [
                {
                  "attributes": { "ZONE_NO": 45, "STREET_NO": 820, "BUILDING_NO": 12, "BUILDING_NO_SUFFIX": "", "QARS": "45820012" },
                  "geometry": { "x": 51.5100, "y": 25.2500 }
                },
                {
                  "attributes": { "ZONE_NO": 45, "STREET_NO": 820, "BUILDING_NO": 12, "BUILDING_NO_SUFFIX": "A", "QARS": "45820012A" },
                  "geometry": { "x": 51.5105, "y": 25.2505 }
                }
              ]
            }
        """.trimIndent()

        val suffixHit = QatarInwaniClient.parseFeaturesResponse(
            exactJson,
            QatarBluePlateQuery(45, 820, 12, "A")
        )
        assertNotNull(suffixHit)
        assertEquals("12A", suffixHit!!.buildingDisplay)
        assertEquals(25.2505, suffixHit.point.lat, 1e-6)
        assertEquals(51.5105, suffixHit.point.lon, 1e-6)

        val partialMidpoint = QatarInwaniClient.parseFeaturesResponse(
            exactJson,
            QatarBluePlateQuery(45, 820, null)
        )
        assertNotNull(partialMidpoint)
        assertTrue(partialMidpoint!!.isStreetMidpoint)
        assertNull(partialMidpoint.building)
        assertEquals(25.25025, partialMidpoint.point.lat, 1e-6)
        assertEquals(51.51025, partialMidpoint.point.lon, 1e-6)

        assertNull(QatarInwaniClient.parseFeaturesResponse("""{"error":{"code":400,"message":"Bad"}}"""))
        assertNull(QatarInwaniClient.parseFeaturesResponse("""{"features":[]}"""))
        assertNull(QatarInwaniClient.parseFeaturesResponse("not-json"))
    }

    @Test
    fun federatedSearchPinsOfficialBluePlateFirstAndFallsBackWhenCgisUnavailable() = runBlocking {
        val tomTomFallbackCalls = mutableListOf<String>()
        val officialPlace = QatarInwaniClient.formatBluePlatePlace(
            QatarBluePlateRecord(45, 820, 12, null, "45820012", GeoPoint(25.251, 51.511)),
            isArabic = true
        )

        val hitEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { q, _, _, _ ->
                tomTomFallbackCalls.add(q)
                listOf(PlaceResult("tt_fallback", "Building 12, Street 820", "Zone 45, Doha", GeoPoint(25.250, 51.510)))
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            bluePlateProvider = { _, _ -> officialPlace }
        )

        val hitUpdate = hitEngine.search(
            "منطقة 45 شارع 820 مبنى 12",
            SearchContext(userLocation = GeoPoint(25.28, 51.53), tomtomApiKey = "key", isOnline = true)
        )
        assertTrue(QatarInwaniClient.isBluePlatePlace(hitUpdate.results.first()))
        assertEquals("مبنى 12 · شارع 820 · منطقة 45", hitUpdate.results.first().name)
        assertEquals("Building 12, Street 820, Zone 45, Qatar", tomTomFallbackCalls.first())

        val fallbackEngine = FederatedSearchEngine(
            localPlacesProvider = { emptyList() },
            tomTomProvider = { _, _, _, _ ->
                listOf(PlaceResult("tt_fallback", "Building 12, Street 820", "Zone 45, Doha", GeoPoint(25.250, 51.510)))
            },
            photonProvider = { _, _ -> emptyList() },
            nominatimProvider = { _, _ -> emptyList() },
            googlePlacesProvider = { _, _, _, _ -> emptyList() },
            reverseGeocodeProvider = { _, _, _, _ -> null },
            bluePlateProvider = { _, _ -> null }
        )

        val fallbackUpdate = fallbackEngine.search(
            "45/820/12",
            SearchContext(userLocation = GeoPoint(25.28, 51.53), tomtomApiKey = "key", isOnline = true)
        )
        assertEquals(1, fallbackUpdate.results.size)
        assertEquals("tt_fallback", fallbackUpdate.results.first().id)
    }
}
