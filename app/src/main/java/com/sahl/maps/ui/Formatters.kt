package com.sahl.maps.ui

import android.content.Context
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.nav.PrayerEtaHelper
import java.text.DateFormat
import java.util.Date

object Formatters {

    private val timeFormatThreadLocal = ThreadLocal.withInitial {
        DateFormat.getTimeInstance(DateFormat.SHORT)
    }
    @Volatile private var cachedPrayerMinuteKey: Long = -1L
    @Volatile private var cachedPrayerHint: PrayerEtaHelper.PrayerArrivalHint? = null
    @Volatile private var cachedMosquePromptMinuteKey: Long = -1L
    @Volatile private var cachedMosquePrompt: PrayerEtaHelper.PrayerUrgency? = null

    fun formatDistance(context: Context, meters: Int): String {
        val m = meters.coerceAtLeast(0)
        return if (m < 1000) {
            val rounded = when {
                m >= 200 -> ((m + 25) / 50) * 50
                m >= 20 -> ((m + 5) / 10) * 10
                else -> m
            }
            context.getString(R.string.dist_m_fmt, rounded)
        } else {
            context.getString(R.string.dist_km_fmt, m / 1000.0)
        }
    }

    fun formatDuration(context: Context, seconds: Int): String {
        val totalMin = ((seconds + 30) / 60).coerceAtLeast(1)
        val hours = totalMin / 60
        val mins = totalMin % 60
        return if (hours > 0) {
            if (mins == 0) {
                val isAr = context.resources.configuration.locales.get(0)?.language?.equals("ar", true) == true
                if (isAr) "$hours س" else "$hours hr"
            } else {
                context.getString(R.string.eta_hr_min_fmt, hours, mins)
            }
        } else {
            context.getString(R.string.eta_min_fmt, totalMin)
        }
    }

    fun formatArrivalClock(remainingSeconds: Int): String {
        val etaMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1000L
        return (timeFormatThreadLocal.get() ?: DateFormat.getTimeInstance(DateFormat.SHORT)).format(Date(etaMs))
    }

    fun formatTrafficBadge(context: Context, delaySeconds: Int): String {
        val delayMin = (delaySeconds + 30) / 60
        return if (delaySeconds >= 60 && delayMin >= 1) {
            context.getString(R.string.traffic_delay_fmt, delayMin)
        } else {
            context.getString(R.string.traffic_clear)
        }
    }

    fun formatStepInstruction(context: Context, step: NavStep?): String {
        if (step == null) return ""
        val exitNum = step.roundaboutExitNumber
        val raw = step.instruction.trim()
        val isArabic = context.resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true) == true
        return if (step.maneuver == ManeuverKind.ROUNDABOUT && exitNum != null && exitNum > 0) {
            val badge = com.sahl.maps.nav.RoundaboutExitHelper.formatExitBadge(exitNum, isArabic)
            if (raw.isBlank()) {
                badge
            } else if (raw.contains(badge, ignoreCase = true)) {
                raw
            } else {
                "$badge · $raw"
            }
        } else {
            raw
        }
    }

    fun maneuverIconRes(kind: ManeuverKind?): Int = when (kind) {
        ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> R.drawable.ic_maneuver_left
        ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> R.drawable.ic_maneuver_right
        ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT -> R.drawable.ic_maneuver_slight_left
        ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT -> R.drawable.ic_maneuver_slight_right
        ManeuverKind.UTURN -> R.drawable.ic_maneuver_uturn
        ManeuverKind.ROUNDABOUT -> R.drawable.ic_maneuver_roundabout
        ManeuverKind.ARRIVE -> R.drawable.ic_maneuver_arrive
        else -> R.drawable.ic_maneuver_straight
    }

    fun formatPrayerHint(context: Context, destination: GeoPoint, remainingSeconds: Int): String? =
        runCatching {
            val etaMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1000L
            val minuteKey = etaMs / 60_000L
            val hint = if (minuteKey == cachedPrayerMinuteKey) {
                cachedPrayerHint
            } else {
                PrayerEtaHelper.computeHint(destination, etaMs).also {
                    cachedPrayerMinuteKey = minuteKey
                    cachedPrayerHint = it
                }
            } ?: return@runCatching null
            val nameRes = when (hint.prayer) {
                PrayerEtaHelper.Prayer.FAJR -> R.string.prayer_fajr
                PrayerEtaHelper.Prayer.DHUHR -> R.string.prayer_dhuhr
                PrayerEtaHelper.Prayer.ASR -> R.string.prayer_asr
                PrayerEtaHelper.Prayer.MAGHRIB -> R.string.prayer_maghrib
                PrayerEtaHelper.Prayer.ISHA -> R.string.prayer_isha
            }
            context.getString(R.string.prayer_eta_fmt, hint.minutesBeforePrayer, context.getString(nameRes))
        }.getOrNull()

    fun shouldOfferMosqueOnRoute(destination: GeoPoint, remainingSeconds: Int): Boolean =
        runCatching {
            val nowMs = System.currentTimeMillis()
            val minuteKey = nowMs / 60_000L
            val urgency = if (minuteKey == cachedMosquePromptMinuteKey) {
                cachedMosquePrompt
            } else {
                PrayerEtaHelper.computeMosquePrompt(destination, nowMs, remainingSeconds).also {
                    cachedMosquePromptMinuteKey = minuteKey
                    cachedMosquePrompt = it
                }
            }
            urgency != null
        }.getOrDefault(false)
}
