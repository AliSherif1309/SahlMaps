package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.OfflineRegionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavAlertPriorityQueueTest {

    @Test
    fun selectActiveSlot_returnsHighestPriorityAlert() {
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.CAMERA,
            NavAlertPriorityQueue.selectActiveSlot(hasCamera = true, hasReport = true, hasIncident = true, hasOffline = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.REPORT,
            NavAlertPriorityQueue.selectActiveSlot(hasReport = true, hasIncident = true, hasSpeedBump = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.INCIDENT,
            NavAlertPriorityQueue.selectActiveSlot(hasIncident = true, hasFasterRoute = true, hasJamAhead = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.FASTER_ROUTE,
            NavAlertPriorityQueue.selectActiveSlot(hasFasterRoute = true, hasSpeedBump = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.SPEED_BUMP,
            NavAlertPriorityQueue.selectActiveSlot(hasSpeedBump = true, hasPrayerEta = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.OFFLINE,
            NavAlertPriorityQueue.selectActiveSlot(hasOffline = true)
        )
        assertEquals(
            NavAlertPriorityQueue.AlertSlot.NONE,
            NavAlertPriorityQueue.selectActiveSlot()
        )
    }

    @Test
    fun buildRouteCorridorBounds_padsRouteAndHandlesEmpty() {
        assertNull(OfflineRegionManager.buildRouteCorridorBounds(emptyList()))
        val bounds = OfflineRegionManager.buildRouteCorridorBounds(
            listOf(GeoPoint(25.28, 51.50), GeoPoint(25.35, 51.56)),
            padDeg = 0.04
        )
        assertNotNull(bounds)
        assertTrue(bounds!!.latitudeSouth < 25.28)
        assertTrue(bounds.latitudeNorth > 25.35)
        assertTrue(bounds.longitudeWest < 51.50)
        assertTrue(bounds.longitudeEast > 51.56)
    }
}
