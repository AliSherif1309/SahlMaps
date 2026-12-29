package com.sahl.maps.ui

import android.content.Context
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.nav.PrayerEtaHelper
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {

    private data class TimeFormatKey(val locale: Locale, val is24Hour: Boolean?)

    private val timeFormatCache = ThreadLocal.withInitial {
        mutableMapOf<TimeFormatKey, DateFormat>()
    }

    private fun getTimeFormatter(locale: Locale, is24Hour: Boolean? = null): DateFormat {
        val map = timeFormatCache.get()
            ?: mutableMapOf<TimeFormatKey, DateFormat>().also { timeFormatCache.set(it) }
        val key = TimeFormatKey(locale, is24Hour)
        return map.getOrPut(key) {
            when (is24Hour) {
                true -> SimpleDateFormat("HH:mm", locale)
                false -> SimpleDateFormat("h:mm a", locale)
                null -> DateFormat.getTimeInstance(DateFormat.SHORT, locale)
            }
        }
    }
    @Volatile private var cachedPrayerMinuteKey: Long = -1L
    @Volatile private var cachedPrayerHint: PrayerEtaHelper.PrayerArrivalHint? = null
    @Volatile private var cachedMosquePromptMinuteKey: Long = -1L
    @Volatile private var cachedMosquePrompt: PrayerEtaHelper.PrayerUrgency? = null

    internal fun appLocale(context: Context): Locale =
        context.resources.configuration.locales.get(0) ?: Locale.getDefault()

    internal fun isArabic(context: Context): Boolean =
        appLocale(context).language.equals("ar", ignoreCase = true)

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
                context.getString(R.string.eta_hr_fmt, hours)
            } else {
                context.getString(R.string.eta_hr_min_fmt, hours, mins)
            }
        } else {
            context.getString(R.string.eta_min_fmt, totalMin)
        }
    }

    @JvmOverloads
    fun formatArrivalClock(
        remainingSeconds: Int,
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean? = null
    ): String {
        val etaMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1000L
        return getTimeFormatter(locale, is24Hour).format(Date(etaMs))
    }

    fun formatArrivalClock(context: Context, remainingSeconds: Int): String {
        val locale = appLocale(context)
        val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
        return formatArrivalClock(remainingSeconds, locale = locale, is24Hour = is24Hour)
    }

    enum class TrafficEtaSeverity {
        CLEAR,
        MODERATE,
        HEAVY
    }

    /**
     * Unified live traffic ETA severity shared across Phone (`MainActivity`) and Android Auto
     * (`CarNavigationScreen` / `CarNavModelMapper`):
     * - [TrafficEtaSeverity.HEAVY] (Red): delay >= 3 min OR remaining route has a [CongestionLevel.HEAVY] section ahead.
     * - [TrafficEtaSeverity.MODERATE] (Amber): delay >= 1 min.
     * - [TrafficEtaSeverity.CLEAR] (Green): otherwise.
     */
    fun trafficEtaSeverity(
        delaySeconds: Int,
        route: com.sahl.maps.data.RoutePlan? = null,
        traversedPointIndex: Int = 0
    ): TrafficEtaSeverity {
        val safeDelay = delaySeconds.coerceAtLeast(0)
        val hasHeavyAhead = route?.trafficSections?.any { sec ->
            sec.endPointIndex > traversedPointIndex &&
                sec.level == com.sahl.maps.data.CongestionLevel.HEAVY
        } == true
        return when {
            safeDelay >= 180 || hasHeavyAhead -> TrafficEtaSeverity.HEAVY
            safeDelay >= 60 -> TrafficEtaSeverity.MODERATE
            else -> TrafficEtaSeverity.CLEAR
        }
    }

    /**
     * Compact traffic delay token (`"+3 min"` EN / `"+3 د"` AR) when delay >= 1 min, else `null`.
     */
    fun formatShortTrafficDelay(context: Context, delaySeconds: Int): String? {
        val delayMin = (delaySeconds + 30) / 60
        return if (delaySeconds >= 60 && delayMin >= 1) {
            context.getString(R.string.route_slower_fmt, delayMin)
        } else {
            null
        }
    }

    fun formatTrafficBadge(context: Context, delaySeconds: Int): String {
        val delayMin = (delaySeconds + 30) / 60
        return if (delaySeconds >= 60 && delayMin >= 1) {
            context.getString(R.string.traffic_delay_fmt, delayMin)
        } else {
            context.getString(R.string.traffic_clear)
        }
    }

    private val MULTI_CLAUSE_NEWLINE_REGEX = Regex("\\s*\\r?\\n+\\s*")
    private val SECONDARY_CLAUSE_COMMA_EN_REGEX = Regex(
        ",\\s+(?=(?:Go through|Pass by|Destination will be)\\b)",
        RegexOption.IGNORE_CASE
    )
    private val SECONDARY_CLAUSE_REGEX = Regex(
        "(?<=[^·.,;:!\\s])\\s+(?=(?:Go through|Pass by|Destination will be)\\b)",
        RegexOption.IGNORE_CASE
    )
    private val SECONDARY_CLAUSE_AR_REGEX = Regex(
        "(?<=[^·.,;:!،؟\\s])\\s+(?=(?:المرور بـ|ستكون وجهتك))"
    )
    private val REPEATED_SEPARATOR_REGEX = Regex("(?:\\s*·\\s*){2,}")

    internal fun normalizeInstructionText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val singleLine = trimmed.replace(MULTI_CLAUSE_NEWLINE_REGEX, " · ")
        val separated = singleLine
            .replace(SECONDARY_CLAUSE_COMMA_EN_REGEX, " · ")
            .replace(SECONDARY_CLAUSE_REGEX, " · ")
            .replace(SECONDARY_CLAUSE_AR_REGEX, " · ")
        return separated.replace(REPEATED_SEPARATOR_REGEX, " · ").trim()
    }

    fun formatStepInstruction(context: Context, step: NavStep?): String {
        if (step == null) return ""
        val exitNum = step.roundaboutExitNumber
        val raw = normalizeInstructionText(step.instruction)
        val isArabic = isArabic(context)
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

    fun hazardIconRes(kind: com.sahl.maps.data.HazardKind): Int = when (kind) {
        com.sahl.maps.data.HazardKind.ACCIDENT -> R.drawable.ic_warning
        com.sahl.maps.data.HazardKind.TRAFFIC_JAM -> R.drawable.ic_traffic
        com.sahl.maps.data.HazardKind.POLICE -> R.drawable.ic_police
        com.sahl.maps.data.HazardKind.SPEED_CAMERA -> R.drawable.ic_speed_camera
        com.sahl.maps.data.HazardKind.HAZARD -> R.drawable.ic_report
        com.sahl.maps.data.HazardKind.ROADWORK -> R.drawable.ic_roadwork
    }

    fun maneuverIconRes(kind: ManeuverKind?): Int = when (kind) {
        ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> R.drawable.ic_maneuver_left
        ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> R.drawable.ic_maneuver_right
        ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT -> R.drawable.ic_maneuver_slight_left
        ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT -> R.drawable.ic_maneuver_slight_right
        ManeuverKind.UTURN -> R.drawable.ic_maneuver_uturn
        ManeuverKind.ROUNDABOUT -> R.drawable.ic_maneuver_roundabout
        ManeuverKind.ARRIVE, ManeuverKind.WAYPOINT -> R.drawable.ic_maneuver_arrive
        else -> R.drawable.ic_maneuver_straight
    }

    fun maneuverIconRes(kind: ManeuverKind?, roundaboutExitNumber: Int?): Int =
        if (kind == ManeuverKind.ROUNDABOUT) {
            when (roundaboutExitNumber) {
                1 -> R.drawable.ic_maneuver_roundabout_exit_1
                2 -> R.drawable.ic_maneuver_roundabout_exit_2
                3 -> R.drawable.ic_maneuver_roundabout_exit_3
                4 -> R.drawable.ic_maneuver_roundabout_exit_4
                else -> R.drawable.ic_maneuver_roundabout
            }
        } else {
            maneuverIconRes(kind)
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
