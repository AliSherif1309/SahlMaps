package com.sahl.maps.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JamaahCatchEvaluatorTest {

    private val baseNowMs = 1_700_000_000_000L
    private fun minMs(minutes: Long): Long = minutes * 60_000L

    @Test
    fun unknown_whenPrayerTimeMissingOrZero() {
        val nullEval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = null,
            inPrayerWindow = false,
            etaMinutes = 8
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.UNKNOWN, nullEval.status)
        assertNull(nullEval.minutesUntilAdhan)
        assertNull(nullEval.minutesUntilIqamah)
        assertNull(nullEval.marginBeforeIqamahMin)
        assertTrue(nullEval.formatSummary(isArabic = true).contains("غير متاح"))
        assertTrue(nullEval.formatSummary(isArabic = false).contains("unavailable"))

        val zeroEval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = 0L,
            inPrayerWindow = false,
            etaMinutes = 8
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.UNKNOWN, zeroEval.status)
    }

    @Test
    fun nextPrayerLater_whenMoreThan60MinutesAway() {
        val eval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs + minMs(75),
            inPrayerWindow = false,
            etaMinutes = 10,
            prayerName = "Asr"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.NEXT_PRAYER_LATER, eval.status)
        assertEquals(75, eval.minutesUntilAdhan)
        assertEquals(15, eval.iqamahOffsetMin)
        assertTrue(eval.formatShortBadge(isArabic = true).contains("الصلاة القادمة"))
        assertTrue(eval.formatShortBadge(isArabic = false).contains("Upcoming"))
    }

    @Test
    fun catchComfortably_atExactThreeMinuteMarginBoundary() {
        // Adhan in 5m, default offset 15m -> Iqamah in 20m, ETA 17m -> exact 3m margin
        val eval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs + minMs(5),
            inPrayerWindow = false,
            etaMinutes = 17,
            prayerName = "Dhuhr"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.CATCH_COMFORTABLY, eval.status)
        assertEquals(3, eval.marginBeforeIqamahMin)
        assertEquals(20, eval.minutesUntilIqamah)
        val ar = eval.formatSummary(isArabic = true)
        val en = eval.formatSummary(isArabic = false)
        assertTrue(ar.contains("تلحق الجماعة"))
        assertTrue(ar.contains("17"))
        assertTrue(ar.contains("20"))
        assertTrue(en.contains("Catch Jama'ah"))
        assertTrue(en.contains("17m"))
        assertTrue(en.contains("20m"))
    }

    @Test
    fun catchTight_betweenZeroAndTwoMinutesBeforeIqamah() {
        // Adhan passed 5m ago, offset 15m -> Iqamah in 10m, ETA 10m -> exact 0m margin
        val exactZero = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs - minMs(5),
            inPrayerWindow = true,
            etaMinutes = 10,
            prayerName = "Asr"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.CATCH_TIGHT, exactZero.status)
        assertEquals(0, exactZero.marginBeforeIqamahMin)
        assertTrue(exactZero.formatSummary(isArabic = true).contains("على وشك الإقامة"))
        assertTrue(exactZero.formatSummary(isArabic = false).contains("Tight for Iqamah"))

        // Margin = 2m (still < 3m)
        val twoMin = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs - minMs(5),
            inPrayerWindow = true,
            etaMinutes = 8,
            prayerName = "Asr"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.CATCH_TIGHT, twoMin.status)
        assertEquals(2, twoMin.marginBeforeIqamahMin)
    }

    @Test
    fun mayMissJamaah_whenArrivingAfterEstimatedIqamah() {
        // Adhan passed 10m ago, offset 15m -> Iqamah in 5m, ETA 8m -> margin = -3m
        val eval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs - minMs(10),
            inPrayerWindow = true,
            etaMinutes = 8,
            prayerName = "Isha"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.MAY_MISS_JAMAAH, eval.status)
        assertEquals(-3, eval.marginBeforeIqamahMin)
        assertTrue(eval.formatSummary(isArabic = true).contains("قد تفوتك الإقامة"))
        assertTrue(eval.formatSummary(isArabic = false).contains("Likely After Iqamah"))
    }

    @Test
    fun defaultOffsets_forFajrAndMaghribAndClampBounds() {
        assertEquals(20, JamaahCatchEvaluator.defaultIqamahOffsetFor("Fajr"))
        assertEquals(20, JamaahCatchEvaluator.defaultIqamahOffsetFor("الفجر"))
        assertEquals(10, JamaahCatchEvaluator.defaultIqamahOffsetFor("Maghrib"))
        assertEquals(10, JamaahCatchEvaluator.defaultIqamahOffsetFor("المغرب"))
        assertEquals(15, JamaahCatchEvaluator.defaultIqamahOffsetFor("Dhuhr"))

        assertEquals(5, JamaahCatchEvaluator.clampIqamahOffset(1))
        assertEquals(45, JamaahCatchEvaluator.clampIqamahOffset(90))

        // Fajr default 20m: Adhan now, ETA 16m -> margin 4m -> CATCH_COMFORTABLY
        val fajr = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs,
            inPrayerWindow = true,
            etaMinutes = 16,
            prayerName = "Fajr"
        )
        assertEquals(20, fajr.iqamahOffsetMin)
        assertEquals(JamaahCatchEvaluator.JamaahStatus.CATCH_COMFORTABLY, fajr.status)

        // Maghrib default 10m: Adhan now, ETA 12m -> margin -2m -> MAY_MISS_JAMAAH
        val maghrib = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs,
            inPrayerWindow = true,
            etaMinutes = 12,
            prayerName = "Maghrib"
        )
        assertEquals(10, maghrib.iqamahOffsetMin)
        assertEquals(JamaahCatchEvaluator.JamaahStatus.MAY_MISS_JAMAAH, maghrib.status)
    }

    @Test
    fun exactSixtyMinuteBoundary_evaluatesNormallyNotLater() {
        val eval = JamaahCatchEvaluator.evaluate(
            nowMs = baseNowMs,
            nextPrayerEpochMs = baseNowMs + minMs(60),
            inPrayerWindow = false,
            etaMinutes = 12,
            prayerName = "Dhuhr"
        )
        assertEquals(JamaahCatchEvaluator.JamaahStatus.CATCH_COMFORTABLY, eval.status)
        assertEquals(60, eval.minutesUntilAdhan)
        assertEquals(63, eval.marginBeforeIqamahMin)
    }
}
