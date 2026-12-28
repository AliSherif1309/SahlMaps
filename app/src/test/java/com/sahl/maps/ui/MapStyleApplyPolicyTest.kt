package com.sahl.maps.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleApplyPolicyTest {

    private fun key(
        themeMode: String = "SYSTEM",
        theme: String = "DOHA",
        resolvedDark: Boolean = false,
        labelLanguage: String = "SYSTEM",
        showTraffic: Boolean = true,
        tomtomApiKey: String = "key",
        mapBaseEngine: String = "MAPLIBRE",
        darkContrast: String = "STANDARD"
    ) = MapStyleApplyKey(
        themeMode, theme, resolvedDark, labelLanguage, showTraffic,
        tomtomApiKey, mapBaseEngine, darkContrast
    )

    @Test
    fun firstApplicationAndChangedInputsRequireReload() {
        val policy = MapStyleApplyPolicy()
        val initial = key()

        assertTrue(policy.shouldApply(initial))
        policy.markApplied(initial)
        assertFalse(policy.shouldApply(initial))
        assertTrue(policy.shouldApply(initial.copy(theme = "SATELLITE")))
        assertTrue(policy.shouldApply(initial.copy(resolvedDark = true)))
        assertTrue(policy.shouldApply(initial.copy(labelLanguage = "ARABIC")))
        assertTrue(policy.shouldApply(initial.copy(showTraffic = false)))
        assertTrue(policy.shouldApply(initial.copy(tomtomApiKey = "new-key")))
        assertTrue(policy.shouldApply(initial.copy(mapBaseEngine = "TOMTOM")))
        assertTrue(policy.shouldApply(initial.copy(darkContrast = "HIGH")))
    }

    @Test
    fun forceReloadBypassesAnIdenticalCachedKey() {
        val policy = MapStyleApplyPolicy()
        val initial = key()
        policy.markApplied(initial)

        assertTrue(policy.shouldApply(initial, force = true))
        assertFalse(policy.shouldApply(initial))
    }

    @Test
    fun inPlaceContrastUpdateIsReflectedInCachedKey() {
        val policy = MapStyleApplyPolicy()
        val initial = key()
        policy.markApplied(initial)
        policy.updateDarkContrast("HIGH")

        assertFalse(policy.shouldApply(initial.copy(darkContrast = "HIGH")))
        assertTrue(policy.shouldApply(initial.copy(darkContrast = "STANDARD")))
    }
}
