package com.sahl.maps.nav

import java.util.Locale
import kotlin.math.floor

/**
 * Pure Kotlin evaluator for Feature #20 ("Will I catch Jama'ah?").
 *
 * Compares the driver's ETA against the Adhan time and the mosque's estimated Iqamah time
 * (`adhan + iqamahOffsetMin`).
 */
object JamaahCatchEvaluator {

    const val DEFAULT_IQAMAH_OFFSET_MIN = 15
    const val FAJR_IQAMAH_OFFSET_MIN = 20
    const val MAGHRIB_IQAMAH_OFFSET_MIN = 10
    const val MIN_IQAMAH_OFFSET_MIN = 5
    const val MAX_IQAMAH_OFFSET_MIN = 45
    const val COMFORTABLE_MARGIN_MIN = 3
    const val UPCOMING_THRESHOLD_MIN = 60

    enum class JamaahStatus {
        CATCH_COMFORTABLY,
        CATCH_TIGHT,
        MAY_MISS_JAMAAH,
        NEXT_PRAYER_LATER,
        UNKNOWN
    }

    data class JamaahEvaluation(
        val status: JamaahStatus,
        val etaMinutes: Int,
        val minutesUntilAdhan: Int?,
        val minutesUntilIqamah: Int?,
        val marginBeforeIqamahMin: Int?,
        val iqamahOffsetMin: Int,
        val prayerName: String?
    ) {
        fun formatShortBadge(isArabic: Boolean): String = when (status) {
            JamaahStatus.CATCH_COMFORTABLY ->
                if (isArabic) "🟢 تلحق الجماعة" else "🟢 Catch Jama'ah"
            JamaahStatus.CATCH_TIGHT ->
                if (isArabic) "🟡 على وشك الإقامة" else "🟡 Tight for Iqamah"
            JamaahStatus.MAY_MISS_JAMAAH ->
                if (isArabic) "🔴 قد تفوتك الإقامة" else "🔴 Likely After Iqamah"
            JamaahStatus.NEXT_PRAYER_LATER ->
                if (isArabic) "🔵 الصلاة القادمة لاحقاً" else "🔵 Upcoming Prayer"
            JamaahStatus.UNKNOWN ->
                if (isArabic) "⚪ وقت الصلاة غير متاح" else "⚪ Prayer time unavailable"
        }

        fun formatSummary(isArabic: Boolean): String = when (status) {
            JamaahStatus.CATCH_COMFORTABLY -> {
                val iq = minutesUntilIqamah
                if (isArabic) {
                    if (iq != null && iq > 0) {
                        "تلحق الجماعة · الوصول $etaMinutes د · الإقامة بعد $iq د"
                    } else {
                        "تلحق الجماعة · الوصول $etaMinutes د"
                    }
                } else {
                    if (iq != null && iq > 0) {
                        "Catch Jama'ah · ETA ${etaMinutes}m · Iqamah in ${iq}m"
                    } else {
                        "Catch Jama'ah · ETA ${etaMinutes}m"
                    }
                }
            }
            JamaahStatus.CATCH_TIGHT -> {
                val iq = minutesUntilIqamah
                if (isArabic) {
                    if (iq != null && iq > 0) {
                        "على وشك الإقامة · الوصول $etaMinutes د · الإقامة بعد $iq د"
                    } else {
                        "على وشك الإقامة · الوصول $etaMinutes د"
                    }
                } else {
                    if (iq != null && iq > 0) {
                        "Tight for Iqamah · ETA ${etaMinutes}m · Iqamah in ${iq}m"
                    } else {
                        "Tight for Iqamah · ETA ${etaMinutes}m"
                    }
                }
            }
            JamaahStatus.MAY_MISS_JAMAAH -> {
                if (isArabic) {
                    "قد تفوتك الإقامة · الوصول $etaMinutes د"
                } else {
                    "Likely After Iqamah · ETA ${etaMinutes}m"
                }
            }
            JamaahStatus.NEXT_PRAYER_LATER -> {
                val adhan = minutesUntilAdhan
                if (isArabic) {
                    if (adhan != null && adhan > 0) {
                        "الصلاة القادمة لاحقاً · بعد $adhan د"
                    } else {
                        "الصلاة القادمة لاحقاً"
                    }
                } else {
                    if (adhan != null && adhan > 0) {
                        "Upcoming Prayer · in ${adhan}m"
                    } else {
                        "Upcoming Prayer"
                    }
                }
            }
            JamaahStatus.UNKNOWN ->
                if (isArabic) "وقت الصلاة غير متاح" else "Prayer time unavailable"
        }
    }

    fun defaultIqamahOffsetFor(prayerName: String?): Int {
        val norm = prayerName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            norm.contains("fajr") || norm.contains("فجر") -> FAJR_IQAMAH_OFFSET_MIN
            norm.contains("maghrib") || norm.contains("مغرب") -> MAGHRIB_IQAMAH_OFFSET_MIN
            else -> DEFAULT_IQAMAH_OFFSET_MIN
        }
    }

    fun clampIqamahOffset(offsetMin: Int): Int =
        offsetMin.coerceIn(MIN_IQAMAH_OFFSET_MIN, MAX_IQAMAH_OFFSET_MIN)

    /**
     * Evaluates whether the driver can catch Jama'ah.
     *
     * @param nowMs current epoch time in milliseconds
     * @param nextPrayerEpochMs prayer Adhan epoch time in milliseconds (null/<=0 if unavailable)
     * @param inPrayerWindow true if currently inside an active prayer window
     * @param etaMinutes estimated travel time to the mosque in minutes
     * @param prayerName optional prayer name (used to pick Fajr=20 / Maghrib=10 defaults)
     * @param iqamahOffsetMin optional per-mosque override (clamped to `5..45` min)
     */
    fun evaluate(
        nowMs: Long,
        nextPrayerEpochMs: Long?,
        inPrayerWindow: Boolean,
        etaMinutes: Int,
        prayerName: String? = null,
        iqamahOffsetMin: Int? = null
    ): JamaahEvaluation {
        val safeEtaMin = etaMinutes.coerceAtLeast(0)
        val resolvedOffset = clampIqamahOffset(
            iqamahOffsetMin ?: defaultIqamahOffsetFor(prayerName)
        )

        if (nextPrayerEpochMs == null || nextPrayerEpochMs <= 0L) {
            return JamaahEvaluation(
                status = JamaahStatus.UNKNOWN,
                etaMinutes = safeEtaMin,
                minutesUntilAdhan = null,
                minutesUntilIqamah = null,
                marginBeforeIqamahMin = null,
                iqamahOffsetMin = resolvedOffset,
                prayerName = prayerName
            )
        }

        val minutesUntilAdhan = floor((nextPrayerEpochMs - nowMs) / 60_000.0).toInt()
        val iqamahEpochMs = nextPrayerEpochMs + resolvedOffset * 60_000L
        val minutesUntilIqamah = floor((iqamahEpochMs - nowMs) / 60_000.0).toInt()
        val arrivalEpochMs = nowMs + safeEtaMin * 60_000L
        val marginBeforeIqamahMin = floor((iqamahEpochMs - arrivalEpochMs) / 60_000.0).toInt()

        val status = when {
            !inPrayerWindow && minutesUntilAdhan > UPCOMING_THRESHOLD_MIN ->
                JamaahStatus.NEXT_PRAYER_LATER
            inPrayerWindow && minutesUntilAdhan > UPCOMING_THRESHOLD_MIN ->
                JamaahStatus.NEXT_PRAYER_LATER
            marginBeforeIqamahMin >= COMFORTABLE_MARGIN_MIN ->
                JamaahStatus.CATCH_COMFORTABLY
            marginBeforeIqamahMin >= 0 ->
                JamaahStatus.CATCH_TIGHT
            else ->
                JamaahStatus.MAY_MISS_JAMAAH
        }

        return JamaahEvaluation(
            status = status,
            etaMinutes = safeEtaMin,
            minutesUntilAdhan = minutesUntilAdhan,
            minutesUntilIqamah = minutesUntilIqamah,
            marginBeforeIqamahMin = marginBeforeIqamahMin,
            iqamahOffsetMin = resolvedOffset,
            prayerName = prayerName
        )
    }
}
