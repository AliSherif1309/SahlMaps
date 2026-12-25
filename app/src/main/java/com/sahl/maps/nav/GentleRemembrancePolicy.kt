package com.sahl.maps.nav

/** Low-noise remembrance policy, independent of Android for deterministic unit tests. */
class GentleRemembrancePolicy(
    private val stopThresholdMs: Long = STOP_THRESHOLD_MS,
    private val cooldownMs: Long = COOLDOWN_MS
) {
    private var lastTravelDuaRouteId: Long? = null
    private var stoppedSinceMs: Long? = null
    private var lastDhikrShownAtMs: Long? = null
    private var dhikrVisible = false

    /** Once per real route; simulation never consumes the route ID. */
    fun shouldShowTravelDua(routeId: Long, isSimulating: Boolean): Boolean {
        if (isSimulating || lastTravelDuaRouteId == routeId) return false
        lastTravelDuaRouteId = routeId
        return true
    }

    /** Ends the current trip's one-shot travel-dua lifecycle without clearing dhikr cooldown. */
    fun onNavigationEnded() {
        lastTravelDuaRouteId = null
        stoppedSinceMs = null
        dhikrVisible = false
    }

    /** Requires a continuous stop below 3 km/h in confirmed heavy congestion. */
    fun updateDhikr(
        activeNavigation: Boolean,
        isSimulating: Boolean,
        speedKmh: Int,
        confirmedHeavyTraffic: Boolean,
        nowMs: Long
    ): Boolean {
        if (!activeNavigation || isSimulating || !confirmedHeavyTraffic) {
            stoppedSinceMs = null
            dhikrVisible = false
            return false
        }
        if (dhikrVisible) {
            if (speedKmh >= HIDE_SPEED_KMH) {
                dhikrVisible = false
                stoppedSinceMs = null
            }
            return dhikrVisible
        }
        if (speedKmh >= STOP_SPEED_KMH) {
            stoppedSinceMs = null
            return false
        }
        val stoppedAt = stoppedSinceMs ?: nowMs.also { stoppedSinceMs = it }
        if (nowMs - stoppedAt < stopThresholdMs) return false
        val lastShown = lastDhikrShownAtMs
        if (lastShown != null && nowMs - lastShown < cooldownMs) return false
        lastDhikrShownAtMs = nowMs
        dhikrVisible = true
        return true
    }

    companion object {
        const val STOP_SPEED_KMH = 3
        const val HIDE_SPEED_KMH = 8
        const val STOP_THRESHOLD_MS = 25_000L
        const val COOLDOWN_MS = 10 * 60_000L
    }
}
