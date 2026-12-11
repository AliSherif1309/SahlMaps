package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.*

object GeoMath {

    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /**
     * Minimum distance in meters from [point] to any segment in [polyline].
     */
    fun distanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double {
        if (polyline.isEmpty()) return Double.MAX_VALUE
        if (polyline.size == 1) return distanceMeters(point, polyline[0])
        var best = Double.MAX_VALUE
        for (i in 0 until polyline.size - 1) {
            val d = pointToSegmentMeters(point, polyline[i], polyline[i + 1])
            if (d < best) best = d
        }
        return best
    }

    private fun pointToSegmentMeters(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val cosLat = cos(Math.toRadians(p.lat))
        val px = p.lon * cosLat
        val py = p.lat
        val ax = a.lon * cosLat
        val ay = a.lat
        val bx = b.lon * cosLat
        val by = b.lat
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq == 0.0) return distanceMeters(p, a)
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
        return distanceMeters(p, proj)
    }
}

/**
 * Lightweight astronomical prayer-time estimator (Umm al-Qura / Qatar angle convention)
 * so Sahl Maps can show "Arrives 18 min before Maghrib" offline without extra permissions.
 */
object PrayerEtaHelper {

    enum class Prayer { FAJR, DHUHR, ASR, MAGHRIB, ISHA }

    data class PrayerArrivalHint(
        val prayer: Prayer,
        val minutesBeforePrayer: Int
    )

    fun computeHint(
        location: GeoPoint,
        etaMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): PrayerArrivalHint? {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = etaMillis }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val tzHours = timeZone.getOffset(etaMillis) / 3_600_000.0
        val arrivalHour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0

        val b = Math.toRadians((360.0 / 365.0) * (dayOfYear - 81))
        val eotMinutes = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val decl = Math.toRadians(23.44 * sin(Math.toRadians((360.0 / 365.0) * (284 + dayOfYear))))
        val latRad = Math.toRadians(location.lat)

        val solarNoon = 12.0 + tzHours - (location.lon / 15.0) - (eotMinutes / 60.0)

        fun hourAngle(altitudeDeg: Double): Double? {
            val cosH = (sin(Math.toRadians(altitudeDeg)) - sin(latRad) * sin(decl)) /
                (cos(latRad) * cos(decl))
            if (cosH < -1.0 || cosH > 1.0) return null
            return Math.toDegrees(acos(cosH)) / 15.0
        }

        val fajrH = hourAngle(-18.5)?.let { solarNoon - it }
        val dhuhrH = solarNoon + 2.0 / 60.0
        val asrAlt = Math.toDegrees(atan(1.0 / (1.0 + tan(abs(latRad - decl)))))
        val asrH = hourAngle(asrAlt)?.let { solarNoon + it }
        val maghribH = hourAngle(-0.833)?.let { solarNoon + it }
        val ishaH = maghribH?.plus(1.5) // Umm al-Qura 90 min after Maghrib

        val schedule = listOfNotNull(
            fajrH?.let { Prayer.FAJR to it },
            Prayer.DHUHR to dhuhrH,
            asrH?.let { Prayer.ASR to it },
            maghribH?.let { Prayer.MAGHRIB to it },
            ishaH?.let { Prayer.ISHA to it }
        )

        val upcoming = schedule
            .map { (p, h) -> p to ((h - arrivalHour) * 60.0).roundToInt() }
            .firstOrNull { (_, diffMin) -> diffMin in 5..60 }
            ?: return null

        return PrayerArrivalHint(upcoming.first, upcoming.second)
    }
}
