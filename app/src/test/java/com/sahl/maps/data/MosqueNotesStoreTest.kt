package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MosqueNotesStoreTest {

    @Test
    fun keyFor_roundsCoordinatesToFourDecimalPlaces() {
        val k1 = MosqueNotesStore.keyFor(25.2854123, 51.5310456)
        val k2 = MosqueNotesStore.keyFor(25.2854499, 51.5310001)
        assertEquals("25.2854,51.5310", k1)
        assertEquals(k1, k2)
    }

    @Test
    fun jsonRoundTrip_preservesAllPracticalFieldsAndClampsOffset() {
        val original = listOf(
            MosqueNote(
                key = "25.2854,51.5310",
                mosqueName = "Imam Muhammad ibn Abd al-Wahhab Mosque",
                lat = 25.2854,
                lon = 51.5310,
                isFavorite = true,
                hasWomenSection = true,
                hasParking = true,
                hasWudu = true,
                iqamahOffsetMin = 15,
                customNote = "إقامة العصر 15 دقيقة — مدخل النساء من الجهة الشمالية",
                updatedAtMs = 1_700_000_123_000L
            ),
            MosqueNote(
                key = "25.3200,51.4400",
                mosqueName = "Education City Mosque",
                lat = 25.3200,
                lon = 51.4400,
                isFavorite = false,
                hasWomenSection = true,
                hasParking = false,
                hasWudu = true,
                iqamahOffsetMin = 99, // should clamp to 45
                customNote = "",
                updatedAtMs = 0L
            )
        )

        val encoded = MosqueNotesStore.encodeJson(original)
        val decoded = MosqueNotesStore.decodeJson(encoded)

        assertEquals(2, decoded.size)

        val first = decoded[0]
        assertEquals("25.2854,51.5310", first.key)
        assertEquals("Imam Muhammad ibn Abd al-Wahhab Mosque", first.mosqueName)
        assertTrue(first.isFavorite)
        assertTrue(first.hasWomenSection)
        assertTrue(first.hasParking)
        assertTrue(first.hasWudu)
        assertEquals(15, first.iqamahOffsetMin)
        assertEquals("إقامة العصر 15 دقيقة — مدخل النساء من الجهة الشمالية", first.customNote)
        assertEquals(1_700_000_123_000L, first.updatedAtMs)

        val second = decoded[1]
        assertFalse(second.isFavorite)
        assertTrue(second.hasWomenSection)
        assertFalse(second.hasParking)
        assertTrue(second.hasWudu)
        assertEquals(45, second.iqamahOffsetMin)
        assertEquals("", second.customNote)
    }

    @Test
    fun decodeJson_ignoresMalformedInputSafely() {
        assertTrue(MosqueNotesStore.decodeJson("").isEmpty())
        assertTrue(MosqueNotesStore.decodeJson("not-json").isEmpty())
        assertTrue(MosqueNotesStore.decodeJson("[{\"mosqueName\":\"NoCoords\"}]").isEmpty())
    }

    @Test
    fun toPlaceResult_mapsFieldsCleanly() {
        val note = MosqueNote(
            key = "25.2854,51.5310",
            mosqueName = "Grand Mosque",
            lat = 25.2854,
            lon = 51.5310,
            isFavorite = true,
            customNote = "Spacious parking"
        )
        val place = note.toPlaceResult()
        assertEquals("mosque:25.2854,51.5310", place.id)
        assertEquals("Grand Mosque", place.name)
        assertEquals("mosque", place.category)
        assertEquals("Spacious parking", place.note)
        assertEquals(25.2854, place.point.lat, 1e-6)
        assertEquals(51.5310, place.point.lon, 1e-6)
    }
}
