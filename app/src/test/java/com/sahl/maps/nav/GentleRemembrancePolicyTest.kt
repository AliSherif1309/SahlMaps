package com.sahl.maps.nav

import com.sahl.maps.ui.SettingsAccordionPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GentleRemembrancePolicyTest {
    @Test
    fun travelDuaIsOncePerRealRouteAndSimulationDoesNotConsumeIt() {
        val policy = GentleRemembrancePolicy()
        assertFalse(policy.shouldShowTravelDua(41L, true))
        assertTrue(policy.shouldShowTravelDua(41L, false))
        assertFalse(policy.shouldShowTravelDua(41L, false))
        assertTrue(policy.shouldShowTravelDua(42L, false))
    }

    @Test
    fun sameRouteCanReceiveASecondDuaAfterASeparateNavigationTrip() {
        val policy = GentleRemembrancePolicy()
        assertTrue(policy.shouldShowTravelDua(41L, false))
        policy.onNavigationEnded()
        assertTrue(policy.shouldShowTravelDua(41L, false))
    }

    @Test
    fun dhikrRequiresActiveRealNavigationHeavyTrafficAndTwentyFiveSecondStop() {
        val policy = GentleRemembrancePolicy()
        assertFalse(policy.updateDhikr(false, false, 0, true, 0L))
        assertFalse(policy.updateDhikr(true, true, 0, true, 0L))
        assertFalse(policy.updateDhikr(true, false, 0, false, 0L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 1_000L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 25_999L))
        assertTrue(policy.updateDhikr(true, false, 2, true, 26_000L))
    }

    @Test
    fun stopTimerResetsWhenSpeedReachesThreeBeforeThreshold() {
        val policy = GentleRemembrancePolicy()
        assertFalse(policy.updateDhikr(true, false, 2, true, 1_000L))
        assertFalse(policy.updateDhikr(true, false, 3, true, 20_000L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 25_000L))
        assertTrue(policy.updateDhikr(true, false, 2, true, 50_000L))
    }

    @Test
    fun visibleDhikrHidesAtEightAndHonorsTenMinuteCooldown() {
        val policy = GentleRemembrancePolicy()
        assertFalse(policy.updateDhikr(true, false, 2, true, 1_000L))
        assertTrue(policy.updateDhikr(true, false, 2, true, 26_000L))
        assertTrue(policy.updateDhikr(true, false, 6, true, 27_000L))
        assertFalse(policy.updateDhikr(true, false, 8, true, 28_000L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 29_000L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 53_000L))
        assertTrue(policy.updateDhikr(true, false, 2, true, 626_000L))
    }

    @Test
    fun leavingNavigationOrHeavyTrafficHidesDhikrImmediately() {
        val policy = GentleRemembrancePolicy()
        assertFalse(policy.updateDhikr(true, false, 2, true, 1_000L))
        assertTrue(policy.updateDhikr(true, false, 2, true, 26_000L))
        assertFalse(policy.updateDhikr(false, false, 2, true, 27_000L))
        assertFalse(policy.updateDhikr(true, false, 2, true, 28_000L))
        assertFalse(policy.updateDhikr(true, false, 2, false, 60_000L))
    }

    @Test
    fun accordionDefaultsKeepSetupSmartAndOfflineAdvancedCollapsed() {
        assertTrue(SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.SETUP, false))
        assertFalse(SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.SETUP, true))
        assertFalse(SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS, false))
        assertFalse(SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.ANDROID_AUTO_AND_ADVANCED, false))
        assertTrue(SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.ABOUT_AND_UPDATES, false))
    }
}
