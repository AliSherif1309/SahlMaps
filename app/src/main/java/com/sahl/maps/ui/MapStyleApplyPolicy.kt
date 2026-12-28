package com.sahl.maps.ui

/**
 * Tracks the inputs that require a full map-style reload.
 *
 * Dark contrast can also be applied in-place by the preference listener, so updating the cache
 * here avoids a redundant full style reload on the next applyMapStyle call.
 */
internal data class MapStyleApplyKey(
    val themeMode: String,
    val theme: String,
    val resolvedDark: Boolean,
    val labelLanguage: String,
    val showTraffic: Boolean,
    val tomtomApiKey: String,
    val mapBaseEngine: String,
    val darkContrast: String
)

internal class MapStyleApplyPolicy {
    private var appliedKey: MapStyleApplyKey? = null

    fun shouldApply(requestedKey: MapStyleApplyKey, force: Boolean = false): Boolean =
        force || requestedKey != appliedKey

    fun markApplied(key: MapStyleApplyKey) {
        appliedKey = key
    }

    fun updateDarkContrast(darkContrast: String) {
        appliedKey = appliedKey?.copy(darkContrast = darkContrast)
    }
}
