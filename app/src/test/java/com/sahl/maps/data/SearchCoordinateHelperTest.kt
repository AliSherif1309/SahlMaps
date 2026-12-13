package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchCoordinateHelperTest {

    @Test
    fun parseCoordinates_acceptsCommaSpaceSignsArabicPersianAndParentheses() {
        val p1 = SearchCoordinateHelper.parseCoordinates("25.300015, 51.505045")
        assertNotNull(p1)
        assertEquals(25.300015, p1!!.lat, 0.0)
        assertEquals(51.505045, p1.lon, 0.0)

        val p2 = SearchCoordinateHelper.parseCoordinates("25.300015 51.505045")
        assertNotNull(p2)
        assertEquals(25.300015, p2!!.lat, 0.0)
        assertEquals(51.505045, p2.lon, 0.0)

        val pSigned = SearchCoordinateHelper.parseCoordinates(" +25.300015 , -51.505045 ")
        assertNotNull(pSigned)
        assertEquals(25.300015, pSigned!!.lat, 0.0)
        assertEquals(-51.505045, pSigned.lon, 0.0)

        val pUnicodeMinus = SearchCoordinateHelper.parseCoordinates("−25.300015 51.505045")
        assertNotNull(pUnicodeMinus)
        assertEquals(-25.300015, pUnicodeMinus!!.lat, 0.0)
        assertEquals(51.505045, pUnicodeMinus.lon, 0.0)

        // Arabic-Indic digits, Arabic decimal separator (٫), Arabic comma (،), and BiDi marks
        val pArabic = SearchCoordinateHelper.parseCoordinates("\u200F٢٥٫٣٠٠٠١٥، ٥١٫٥٠٥٠٤٥\u200E")
        assertNotNull(pArabic)
        assertEquals(25.300015, pArabic!!.lat, 0.0)
        assertEquals(51.505045, pArabic.lon, 0.0)

        // Persian digits + parentheses + semicolon
        val pPersian = SearchCoordinateHelper.parseCoordinates("(۲۵.۳۰۰۰۱۵; ۵۱.۵۰۵۰۴۵)")
        assertNotNull(pPersian)
        assertEquals(25.300015, pPersian!!.lat, 0.0)
        assertEquals(51.505045, pPersian.lon, 0.0)
    }

    @Test
    fun parseCoordinates_rejectsOutOfRangeBareIntegerPairsAndText() {
        assertNull(SearchCoordinateHelper.parseCoordinates("90.0001, 51.505045"))
        assertNull(SearchCoordinateHelper.parseCoordinates("-90.1, 51.505045"))
        assertNull(SearchCoordinateHelper.parseCoordinates("25.300015, 180.0001"))
        assertNull(SearchCoordinateHelper.parseCoordinates("25.300015, -180.1"))
        assertNull(SearchCoordinateHelper.parseCoordinates("20 80"))
        assertNull(SearchCoordinateHelper.parseCoordinates("Wadi Al Sail 20"))
        assertNull(SearchCoordinateHelper.parseCoordinates("25.3, 51.5, 10"))
        assertNull(SearchCoordinateHelper.parseCoordinates("   "))
    }

    @Test
    fun mergeWithExactCoordinate_pinsExactCoordsFirstWithoutSnappingAndEnrichesSubtitle() {
        val exact = GeoPoint(25.300015, 51.505045)
        val initial = SearchCoordinateHelper.buildExactCoordPlace(exact, "Pinned Location")
        assertTrue(SearchCoordinateHelper.isExactCoordPlace(initial))
        assertEquals("25.300015, 51.505045", initial.address)
        assertEquals(25.300015, initial.point.lat, 0.0)
        assertEquals(51.505045, initial.point.lon, 0.0)

        val enriched = SearchCoordinateHelper.buildExactCoordPlace(exact, "إحداثيات دقيقة", "Al Corniche, Doha")
        assertEquals("25.300015, 51.505045 · Al Corniche, Doha", enriched.address)
        assertEquals(25.300015, enriched.point.lat, 0.0)
        assertEquals(51.505045, enriched.point.lon, 0.0)

        val nearbyRemote = listOf(
            PlaceResult("r1", "Nearby Building", "Doha", GeoPoint(25.300200, 51.505200)),
            PlaceResult("r2", "Nearby Building", "Doha", GeoPoint(25.300250, 51.505220)),
            PlaceResult("r3", "Al Bidda Park", "Doha", GeoPoint(25.298000, 51.519000))
        )
        val merged = SearchCoordinateHelper.mergeWithExactCoordinate(enriched, nearbyRemote)
        assertEquals(3, merged.size)
        assertEquals(enriched.id, merged[0].id)
        assertEquals(25.300015, merged[0].point.lat, 0.0)
        assertEquals(51.505045, merged[0].point.lon, 0.0)
        assertEquals("Nearby Building", merged[1].name)
        assertEquals("Al Bidda Park", merged[2].name)
    }

    @Test
    fun deduplicatePlaces_collapsesRepeatedNearbySameNameAndKeepsDistinctOrDistant() {
        val base = GeoPoint(25.2854, 51.5310)
        val dup1 = PlaceResult("id1", "Wadi Al Sail 20", "Doha", base)
        val dup2 = PlaceResult("id2", "Wadi Al Sail 20", "Zone 20, Doha", GeoPoint(25.2855, 51.5311))
        val dup3 = PlaceResult("id3", "  wadi al sail ٢٠ ", "Doha", GeoPoint(25.2856, 51.5312))
        val dup4 = PlaceResult("id4", "Wadi Al Sail 20", "Doha", GeoPoint(25.2857, 51.5313))
        val differentNameSameSpot = PlaceResult("id5", "Al Bidda Metro", "Doha", base)
        // ~500m north (> 100m), same name should remain distinct
        val distantSameName = PlaceResult("id6", "Wadi Al Sail 20", "North Zone 20", GeoPoint(25.2900, 51.5310))

        val result = SearchCoordinateHelper.deduplicatePlaces(
            listOf(dup1, dup2, dup3, dup4, differentNameSameSpot, distantSameName)
        )
        assertEquals(3, result.size)
        assertEquals("id1", result[0].id)
        assertEquals("id5", result[1].id)
        assertEquals("id6", result[2].id)
    }
}
