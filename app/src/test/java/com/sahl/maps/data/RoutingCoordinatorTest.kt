package com.sahl.maps.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingCoordinatorTest {

    @org.junit.Before
    fun setUp() {
        RoutingCoordinator.resetCircuitBreakers()
    }

    private val dest = PlaceResult(
        id = "d",
        name = "West Bay",
        address = "Doha",
        point = GeoPoint(25.32, 51.53)
    )

    private fun samplePlan(len: Int) = RoutePlan(
        destination = dest,
        points = listOf(GeoPoint(25.28, 51.53), dest.point),
        steps = emptyList(),
        trafficSections = emptyList(),
        lengthMeters = len,
        travelTimeSeconds = 300,
        trafficDelaySeconds = 0
    )

    @Test
    fun tomtomSelected_callsTomTomDirectly() = runTest {
        var googleCalled = false
        val outcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = {
                googleCalled = true
                Result.success(listOf(samplePlan(100)))
            },
            tomtomCall = { Result.success(listOf(samplePlan(200))) }
        )
        assertTrue(outcome.result.isSuccess)
        assertEquals(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, outcome.usedEngine)
        assertNull(outcome.fallbackReason)
        assertEquals(200, outcome.result.getOrThrow().first().lengthMeters)
        assertTrue(!googleCalled)
    }

    @Test
    fun googleSelected_withValidKey_usesGoogle() = runTest {
        var ttCalled = false
        val outcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = { Result.success(listOf(samplePlan(111))) },
            tomtomCall = {
                ttCalled = true
                Result.success(listOf(samplePlan(222)))
            }
        )
        assertTrue(outcome.result.isSuccess)
        assertEquals(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, outcome.usedEngine)
        assertNull(outcome.fallbackReason)
        assertEquals(111, outcome.result.getOrThrow().first().lengthMeters)
        assertTrue(!ttCalled)
    }

    @Test
    fun googleSelected_withMissingKey_fallsBackToTomTom() = runTest {
        val outcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "",
            tomtomApiKey = "tt-key",
            googleCall = { error("Should not be called") },
            tomtomCall = { Result.success(listOf(samplePlan(333))) }
        )
        assertTrue(outcome.result.isSuccess)
        assertEquals(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, outcome.usedEngine)
        assertEquals(RoutingCoordinator.FallbackReason.MISSING_GOOGLE_KEY, outcome.fallbackReason)
        assertEquals(333, outcome.result.getOrThrow().first().lengthMeters)
    }

    @Test
    fun googleSelected_onQuotaOrAuthError_fallsBackToTomTom() = runTest {
        val quotaOutcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = { Result.failure(GoogleRoutesQuotaException("429")) },
            tomtomCall = { Result.success(listOf(samplePlan(444))) }
        )
        assertTrue(quotaOutcome.result.isSuccess)
        assertEquals(RoutingCoordinator.FallbackReason.GOOGLE_QUOTA, quotaOutcome.fallbackReason)

        RoutingCoordinator.resetCircuitBreakers()
        val authOutcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = { Result.failure(GoogleRoutesAuthException("403")) },
            tomtomCall = { Result.success(listOf(samplePlan(555))) }
        )
        assertTrue(authOutcome.result.isSuccess)
        assertEquals(RoutingCoordinator.FallbackReason.GOOGLE_AUTH, authOutcome.fallbackReason)
    }
}
