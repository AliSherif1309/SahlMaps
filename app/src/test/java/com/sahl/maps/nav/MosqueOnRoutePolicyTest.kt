package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class MosqueOnRoutePolicyTest {

    private val start = GeoPoint(25.2800, 51.5300)
    private val end = GeoMath.projectPoint(start, 0.0, 5000.0)
    private val route = listOf(start, end)

    private fun place(id: String, name: String, pt: GeoPoint): PlaceResult =
        PlaceResult(id = id, name = name, address = "", point = pt)

    @Test
    fun pickBestMosque_prefersMinimalDetourOverCloserOffRouteMosque() {
        val offRoutePt = GeoMath.projectPoint(GeoMath.projectPoint(start, 0.0, 500.0), 90.0, 900.0)
        val onRoutePt = GeoMath.projectPoint(GeoMath.projectPoint(start, 0.0, 1800.0), 90.0, 40.0)
        val offRoute = place("off", "Off Route Mosque", offRoutePt)
        val onRoute = place("on", "On Route Mosque", onRoutePt)

        val best = MosqueOnRoutePolicy.pickBestMosque(listOf(offRoute, onRoute), route)
        assertNotNull(best)
        assertEquals("on", best!!.place.id)
        assertTrue(best.detourMeters < 60.0)
    }

    @Test
    fun pickBestMosque_prefersEarlierWhenDetourIsComparable() {
        val earlyPt = GeoMath.projectPoint(GeoMath.projectPoint(start, 0.0, 800.0), 90.0, 25.0)
        val latePt = GeoMath.projectPoint(GeoMath.projectPoint(start, 0.0, 3500.0), 90.0, 25.0)

        val best = MosqueOnRoutePolicy.pickBestMosque(
            listOf(place("late", "Late", latePt), place("early", "Early", earlyPt)),
            route
        )
        assertNotNull(best)
        assertEquals("early", best!!.place.id)
    }

    @Test
    fun pickBestMosque_returnsNullWhenEmptyOrBeyondMaxDetour() {
        assertNull(MosqueOnRoutePolicy.pickBestMosque(emptyList(), route))
        val farPt = GeoMath.projectPoint(GeoMath.projectPoint(start, 0.0, 1000.0), 90.0, 4000.0)
        assertNull(MosqueOnRoutePolicy.pickBestMosque(listOf(place("far", "Far", farPt)), route))
    }

    @Test
    fun prayerMosquePrompt_triggersWithin20MinOrArrivalAfterAdhan() {
        val tz = TimeZone.getTimeZone("Asia/Qatar")
        val doha = GeoPoint(25.2854, 51.5310)
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 21, 11, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // Dhuhr in Doha in late Dec is ~11:30 - 11:35; 11:15 with 60s remaining is within 20 min
        val promptWithin20 = PrayerEtaHelper.computeMosquePrompt(
            location = doha,
            nowMillis = cal.timeInMillis,
            remainingSeconds = 60,
            timeZone = tz
        )
        assertNotNull(promptWithin20)
        assertEquals(PrayerEtaHelper.Prayer.DHUHR, promptWithin20!!.prayer)

        // At 10:30, Dhuhr is ~60 min away: short 10-min trip -> null, long 90-min trip -> arrives after adhan!
        cal.set(Calendar.HOUR_OF_DAY, 10)
        cal.set(Calendar.MINUTE, 30)
        assertNull(
            PrayerEtaHelper.computeMosquePrompt(
                location = doha,
                nowMillis = cal.timeInMillis,
                remainingSeconds = 10 * 60,
                timeZone = tz
            )
        )
        val arrivesAfter = PrayerEtaHelper.computeMosquePrompt(
            location = doha,
            nowMillis = cal.timeInMillis,
            remainingSeconds = 90 * 60,
            timeZone = tz
        )
        assertNotNull(arrivesAfter)
        assertTrue(arrivesAfter!!.arrivesAfterAdhan)
    }
}
