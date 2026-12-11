package com.sahl.maps.ui

import android.content.Context
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.nav.PrayerEtaHelper
import java.text.DateFormat
import java.util.Date

object Formatters {

    fun formatDistance(context: Context, meters: Int): String {
        val m = meters.coerceAtLeast(0)
        return if (m < 1000) {
            val rounded = if (m >= 100) (m / 10) * 10 else m
            context.getString(R.string.dist_m_fmt, rounded)
        } else {
            context.getString(R.string.dist_km_fmt, m / 1000.0)
        }
    }

    fun formatDuration(context: Context, seconds: Int): String {
        val totalMin = (seconds / 60).coerceAtLeast(1)
        val hours = totalMin / 60
        val mins = totalMin % 60
        return if (hours > 0) {
            context.getString(R.string.eta_hr_min_fmt, hours, mins)
        } else {
            context.getString(R.string.eta_min_fmt, totalMin)
        }
    }

    fun formatArrivalClock(remainingSeconds: Int): String {
        val etaMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1000L
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(etaMs))
    }

    fun formatTrafficBadge(context: Context, delaySeconds: Int): String {
        val delayMin = delaySeconds / 60
        return if (delayMin >= 1) {
            context.getString(R.string.traffic_delay_fmt, delayMin)
        } else {
            context.getString(R.string.traffic_clear)
        }
    }

    fun formatPrayerHint(context: Context, destination: GeoPoint, remainingSeconds: Int): String? {
        val etaMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1000L
        val hint = PrayerEtaHelper.computeHint(destination, etaMs) ?: return null
        val nameRes = when (hint.prayer) {
            PrayerEtaHelper.Prayer.FAJR -> R.string.prayer_fajr
            PrayerEtaHelper.Prayer.DHUHR -> R.string.prayer_dhuhr
            PrayerEtaHelper.Prayer.ASR -> R.string.prayer_asr
            PrayerEtaHelper.Prayer.MAGHRIB -> R.string.prayer_maghrib
            PrayerEtaHelper.Prayer.ISHA -> R.string.prayer_isha
        }
        return context.getString(R.string.prayer_eta_fmt, hint.minutesBeforePrayer, context.getString(nameRes))
    }
}
