package com.sahl.maps.nav

import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.TrafficSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficAheadPolicyTest {

    // North-south route with ~111m per 0.001 degree latitude (~4.4 km total)
    private val samplePoints: List<GeoPoint> = (0..40).map { i ->
        GeoPoint(25.2800 + i * 0.001, 51.5300)
    }

    private fun makeRoute(sections: List<TrafficSection>): RoutePlan = RoutePlan(
        destination = PlaceResult(id = "dest", name = "Dest", address = "", point = samplePoints.last()),
        points = samplePoints,
        steps = emptyList(),
        trafficSections = sections,
        lengthMeters = 4400,
        travelTimeSeconds = 600,
        trafficDelaySeconds = sections.sumOf { it.delaySeconds.coerceAtLeast(0) }
    )

    @Test
    fun clearRoute_returnsNull() {
        val route = makeRoute(
            listOf(TrafficSection(startPointIndex = 5, endPointIndex = 15, level = CongestionLevel.CLEAR, delaySeconds = 0))
        )
        assertNull(TrafficAheadPolicy.findJamAhead(route, traversedPointIndex = 0))
        assertNull(TrafficAheadPolicy.findJamAhead(null, traversedPointIndex = 0))
    }

    @Test
    fun jamAhead1_2KmWith5MinDelay_surfacesAlertAndFormatsEnAr() {
        // Index 11 is ~1.22 km ahead of index 0
        val route = makeRoute(
            listOf(
                TrafficSection(startPointIndex = 11, endPointIndex = 18, level = CongestionLevel.HEAVY, delaySeconds = 300)
            )
        )
        val jam = TrafficAheadPolicy.findJamAhead(route, traversedPointIndex = 0)
        assertNotNull(jam)
        assertEquals(CongestionLevel.HEAVY, jam!!.severity)
        assertEquals(300, jam.delaySeconds)
        assertTrue(jam.isSevere)
        assertTrue("Expected ~1.2 km, got ${jam.distanceMeters}m", jam.distanceMeters in 1150..1300)

        val en = TrafficAheadPolicy.formatJamAheadMessage(jam.distanceMeters, jam.delaySeconds, isArabic = false)
        val ar = TrafficAheadPolicy.formatJamAheadMessage(jam.distanceMeters, jam.delaySeconds, isArabic = true)
        assertEquals("Jam in 1.2 km · +5 min", en)
        assertEquals("زحمة بعد 1.2 كم · +5 د", ar)
    }

    @Test
    fun jamBehindCurrentIndex_isIgnored() {
        val route = makeRoute(
            listOf(
                TrafficSection(startPointIndex = 2, endPointIndex = 8, level = CongestionLevel.HEAVY, delaySeconds = 240)
            )
        )
        assertNull(TrafficAheadPolicy.findJamAhead(route, traversedPointIndex = 10))
    }

    @Test
    fun emptyOrMalformedSections_returnSafeNull() {
        val emptyRoute = makeRoute(emptyList())
        assertNull(TrafficAheadPolicy.findJamAhead(emptyRoute, traversedPointIndex = 0))

        val malformed = makeRoute(
            listOf(
                TrafficSection(startPointIndex = -5, endPointIndex = 10, level = CongestionLevel.HEAVY, delaySeconds = 240),
                TrafficSection(startPointIndex = 12, endPointIndex = 12, level = CongestionLevel.MODERATE, delaySeconds = 180),
                TrafficSection(startPointIndex = 20, endPointIndex = 15, level = CongestionLevel.SLOW, delaySeconds = 300),
                TrafficSection(startPointIndex = 5, endPointIndex = 10, level = CongestionLevel.MODERATE, delaySeconds = 45)
            )
        )
        assertNull(TrafficAheadPolicy.findJamAhead(malformed, traversedPointIndex = 0))
    }

    @Test
    fun bucketJamDistance_roundsTo200mBuckets() {
        assertEquals(1200, TrafficAheadPolicy.bucketJamDistance(1240))
        assertEquals(1400, TrafficAheadPolicy.bucketJamDistance(1310))
        assertEquals(0, TrafficAheadPolicy.bucketJamDistance(-50))
    }
}
