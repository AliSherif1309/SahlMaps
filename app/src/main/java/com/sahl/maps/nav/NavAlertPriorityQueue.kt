package com.sahl.maps.nav

/**
 * Deterministic single-slot priority selector for secondary navigation banners below the
 * primary maneuver card so alerts never stack into a tall wall blocking the forward road view.
 *
 * Priority order (highest to lowest):
 * `CAMERA > REPORT > INCIDENT > FASTER_ROUTE > SPEED_BUMP > JAM_AHEAD > PRAYER_ETA > MOSQUE_ON_ROUTE > GPS_OFF > OFFLINE`
 */
object NavAlertPriorityQueue {

    enum class AlertSlot {
        NONE,
        CAMERA,
        REPORT,
        INCIDENT,
        FASTER_ROUTE,
        SPEED_BUMP,
        JAM_AHEAD,
        PRAYER_ETA,
        MOSQUE_ON_ROUTE,
        GPS_OFF,
        OFFLINE
    }

    fun selectActiveSlot(
        hasCamera: Boolean = false,
        hasReport: Boolean = false,
        hasIncident: Boolean = false,
        hasFasterRoute: Boolean = false,
        hasSpeedBump: Boolean = false,
        hasJamAhead: Boolean = false,
        hasPrayerEta: Boolean = false,
        hasMosqueOnRoute: Boolean = false,
        hasGpsOff: Boolean = false,
        hasOffline: Boolean = false
    ): AlertSlot = when {
        hasCamera -> AlertSlot.CAMERA
        hasReport -> AlertSlot.REPORT
        hasIncident -> AlertSlot.INCIDENT
        hasFasterRoute -> AlertSlot.FASTER_ROUTE
        hasSpeedBump -> AlertSlot.SPEED_BUMP
        hasJamAhead -> AlertSlot.JAM_AHEAD
        hasPrayerEta -> AlertSlot.PRAYER_ETA
        hasMosqueOnRoute -> AlertSlot.MOSQUE_ON_ROUTE
        hasGpsOff -> AlertSlot.GPS_OFF
        hasOffline -> AlertSlot.OFFLINE
        else -> AlertSlot.NONE
    }
}
