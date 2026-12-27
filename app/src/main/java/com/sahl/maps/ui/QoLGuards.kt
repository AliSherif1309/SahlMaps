package com.sahl.maps.ui

import com.sahl.maps.data.MapsPrefs

/**
 * Requires two back presses within [windowMs] before allowing exit from active
 * navigation so accidental edge-swipes do not kill guidance.
 */
class DoubleBackGuard(private val windowMs: Long = 2200L) {
    private var lastPressMs: Long = -1L

    fun allowExit(nowMs: Long): Boolean {
        if (lastPressMs >= 0L && nowMs >= lastPressMs && nowMs - lastPressMs <= windowMs) {
            lastPressMs = -1L
            return true
        }
        lastPressMs = nowMs
        return false
    }

    fun reset() {
        lastPressMs = -1L
    }
}

/** Cycles map theme modes: AUTO -> DAY -> NIGHT -> AUTO. */
fun nextMapThemeMode(current: MapsPrefs.MapThemeMode): MapsPrefs.MapThemeMode = when (current) {
    MapsPrefs.MapThemeMode.AUTO -> MapsPrefs.MapThemeMode.DAY
    MapsPrefs.MapThemeMode.DAY -> MapsPrefs.MapThemeMode.NIGHT
    MapsPrefs.MapThemeMode.NIGHT -> MapsPrefs.MapThemeMode.AUTO
}
