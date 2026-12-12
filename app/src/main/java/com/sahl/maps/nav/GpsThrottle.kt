package com.sahl.maps.nav

/**
 * Adaptive GPS request profile for active navigation: full rate while moving, relaxed
 * once the vehicle has been stationary (< 5 km/h) for more than 15 seconds.
 */
class GpsThrottle {

    data class Profile(val minTimeMs: Long, val minDistanceM: Float)

    private var stationarySinceMs: Long = -1L
    var current: Profile = MOVING
        private set

    /** Feeds a speed sample; returns the new profile if it changed, otherwise null. */
    fun onSpeedSample(speedKmh: Float, nowMs: Long): Profile? {
        val next = if (speedKmh >= MOVING_THRESHOLD_KMH) {
            stationarySinceMs = -1L
            MOVING
        } else {
            if (stationarySinceMs < 0L) stationarySinceMs = nowMs
            if (nowMs - stationarySinceMs > STATIONARY_AFTER_MS) STATIONARY else current
        }
        if (next == current) return null
        current = next
        return next
    }

    companion object {
        const val MOVING_THRESHOLD_KMH = 5f
        const val STATIONARY_AFTER_MS = 15_000L
        val MOVING = Profile(1000L, 1f)
        val STATIONARY = Profile(3000L, 5f)
    }
}
