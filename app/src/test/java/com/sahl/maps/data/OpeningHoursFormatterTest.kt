package com.sahl.maps.data

import org.junit.Assert.assertEquals
import org.junit.Test

class OpeningHoursFormatterTest {

    private val hourMs = 3_600_000L
    private val base = 1_700_000_000_000L

    @Test
    fun emptyRanges_returnsUnknown() {
        assertEquals(OpenStatus.Unknown, OpeningHoursFormatter.status(emptyList(), base))
    }

    @Test
    fun insideRange_returnsOpenClosesAt() {
        val ranges = listOf(OpeningRange(base + 8 * hourMs, base + 22 * hourMs))
        val result = OpeningHoursFormatter.status(ranges, base + 12 * hourMs)
        assertEquals(OpenStatus.OpenClosesAt(base + 22 * hourMs), result)
    }

    @Test
    fun beforeRange_returnsClosedOpensAt() {
        val ranges = listOf(OpeningRange(base + 8 * hourMs, base + 22 * hourMs))
        val result = OpeningHoursFormatter.status(ranges, base + 6 * hourMs)
        assertEquals(OpenStatus.ClosedOpensAt(base + 8 * hourMs), result)
    }

    @Test
    fun afterAllRanges_returnsUnknown() {
        val ranges = listOf(OpeningRange(base + 8 * hourMs, base + 22 * hourMs))
        val result = OpeningHoursFormatter.status(ranges, base + 23 * hourMs)
        assertEquals(OpenStatus.Unknown, result)
    }

    @Test
    fun fullDayRange_returnsOpen24H() {
        val ranges = listOf(OpeningRange(base, base + 24 * hourMs))
        val result = OpeningHoursFormatter.status(ranges, base + 10 * hourMs)
        assertEquals(OpenStatus.Open24H, result)
    }

    @Test
    fun adjacentMidnightRanges_mergeIntoOpen24H() {
        val ranges = listOf(
            OpeningRange(base, base + 12 * hourMs),
            OpeningRange(base + 12 * hourMs, base + 24 * hourMs)
        )
        val result = OpeningHoursFormatter.status(ranges, base + 15 * hourMs)
        assertEquals(OpenStatus.Open24H, result)
    }
}
