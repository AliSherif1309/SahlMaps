package com.sahl.maps.ui

import com.sahl.maps.ui.sheets.PoiFeatureFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class RelativeTimeAndPoiFilterTest {

    private fun utcCalendar(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, monthZeroBased, day, hour, 0, 0)
        }

    @Test
    fun `resolve returns NONE for zero or negative timestamps`() {
        val now = utcCalendar(2026, Calendar.DECEMBER, 29)
        assertEquals(RelativeTimeKind.NONE, RelativeTimeLabel.resolve(0L, now))
        assertEquals(RelativeTimeKind.NONE, RelativeTimeLabel.resolve(-1000L, now))
    }

    @Test
    fun `resolve returns TODAY for same calendar day`() {
        val now = utcCalendar(2026, Calendar.DECEMBER, 29, hour = 18)
        val earlierToday = utcCalendar(2026, Calendar.DECEMBER, 29, hour = 2)
        assertEquals(RelativeTimeKind.TODAY, RelativeTimeLabel.resolve(earlierToday.timeInMillis, now))
    }

    @Test
    fun `resolve returns YESTERDAY for previous calendar day in same year`() {
        val now = utcCalendar(2026, Calendar.DECEMBER, 29, hour = 10)
        val yesterday = utcCalendar(2026, Calendar.DECEMBER, 28, hour = 23)
        assertEquals(RelativeTimeKind.YESTERDAY, RelativeTimeLabel.resolve(yesterday.timeInMillis, now))
    }

    @Test
    fun `resolve returns DATE for older days or different year`() {
        val now = utcCalendar(2026, Calendar.DECEMBER, 29)
        val twoDaysAgo = utcCalendar(2026, Calendar.DECEMBER, 27)
        val prevYear = utcCalendar(2025, Calendar.DECEMBER, 29)
        assertEquals(RelativeTimeKind.DATE, RelativeTimeLabel.resolve(twoDaysAgo.timeInMillis, now))
        assertEquals(RelativeTimeKind.DATE, RelativeTimeLabel.resolve(prevYear.timeInMillis, now))
    }

    @Test
    fun `poi feature filter excludes bare place labels and null categories`() {
        assertTrue(PoiFeatureFilter.isPlaceLabelOnly(null))
        assertTrue(PoiFeatureFilter.isPlaceLabelOnly("city"))
        assertTrue(PoiFeatureFilter.isPlaceLabelOnly("SUBURB"))
        assertTrue(PoiFeatureFilter.isPlaceLabelOnly("neighbourhood"))
        assertTrue(PoiFeatureFilter.isPlaceLabelOnly("country"))
        assertFalse(PoiFeatureFilter.isPlaceLabelOnly("mosque"))
        assertFalse(PoiFeatureFilter.isPlaceLabelOnly("fuel"))
        assertFalse(PoiFeatureFilter.isPlaceLabelOnly("coffee_shop"))
    }

    @Test
    fun `poi feature filter prettifies underscore category names`() {
        assertEquals("Coffee shop", PoiFeatureFilter.prettifyCategory("coffee_shop"))
        assertEquals("Petrol station", PoiFeatureFilter.prettifyCategory("petrol_station"))
        assertEquals("Mosque", PoiFeatureFilter.prettifyCategory("mosque"))
    }
}
