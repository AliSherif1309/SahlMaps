package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin

/**
 * Offline sunrise / sunset estimator (NOAA-style approximation, ±~2 min) used by the
 * Auto (Sunrise–Sunset) map theme so Android Auto switches Day/Night by the real sun at the
 * driver's location, independently of the head unit's (often permanently dark) system chrome.
 */
object SolarDayNight {

    /** Standard sunrise/sunset solar altitude including refraction & solar disc radius. */
    private const val SUN_ALTITUDE_DEG = -0.833

    const val FALLBACK_DAY_START_HOUR = 6
    const val FALLBACK_NIGHT_START_HOUR = 18

    data class SunTimes(val sunriseHour: Double, val sunsetHour: Double)

    /**
     * Local sunrise/sunset hours (0..24, may fall slightly outside for extreme offsets) or `null`
     * during polar day/night when the sun never crosses the horizon.
     */
    fun sunTimes(location: GeoPoint, millis: Long, timeZone: TimeZone = TimeZone.getDefault()): SunTimes? {
        if (!location.lat.isFinite() || !location.lon.isFinite()) return null
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val tzHours = timeZone.getOffset(millis) / 3_600_000.0

        val b = Math.toRadians((360.0 / 365.0) * (dayOfYear - 81))
        val eotMinutes = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val decl = Math.toRadians(23.44 * sin(Math.toRadians((360.0 / 365.0) * (284 + dayOfYear))))
        val latRad = Math.toRadians(location.lat)
        val solarNoon = 12.0 + tzHours - (location.lon / 15.0) - (eotMinutes / 60.0)

        val cosH = (sin(Math.toRadians(SUN_ALTITUDE_DEG)) - sin(latRad) * sin(decl)) /
            (cos(latRad) * cos(decl))
        if (!cosH.isFinite() || cosH < -1.0 || cosH > 1.0) return null
        val halfDayHours = Math.toDegrees(acos(cosH)) / 15.0
        return SunTimes(solarNoon - halfDayHours, solarNoon + halfDayHours)
    }

    /**
     * `true` between local sunset and the next sunrise. Falls back to a fixed
     * 18:00–06:00 window when [location] is unknown or the sun times cannot be computed.
     */
    fun isNight(
        location: GeoPoint?,
        millis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val hour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
        val times = location?.let { sunTimes(it, millis, timeZone) }
        if (times == null) {
            if (location != null && location.lat.isFinite()) {
                // Polar day/night: decide by whether the sun is above the horizon at solar noon.
                val polar = polarIsNight(location, millis, timeZone)
                if (polar != null) return polar
            }
            return hour >= FALLBACK_NIGHT_START_HOUR || hour < FALLBACK_DAY_START_HOUR
        }
        return hour < times.sunriseHour || hour >= times.sunsetHour
    }

    private fun polarIsNight(location: GeoPoint, millis: Long, timeZone: TimeZone): Boolean? {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val decl = Math.toRadians(23.44 * sin(Math.toRadians((360.0 / 365.0) * (284 + dayOfYear))))
        val latRad = Math.toRadians(location.lat)
        val cosH = (sin(Math.toRadians(SUN_ALTITUDE_DEG)) - sin(latRad) * sin(decl)) /
            (cos(latRad) * cos(decl))
        if (!cosH.isFinite()) return null
        return when {
            cosH > 1.0 -> true // polar night
            cosH < -1.0 -> false // midnight sun
            else -> null
        }
    }
}
