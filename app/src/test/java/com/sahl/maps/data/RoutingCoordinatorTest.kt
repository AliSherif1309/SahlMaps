package com.sahl.maps.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

    @Test
    fun googleSelected_onCancellationResult_rethrowsWithoutTomTomFallback() = runTest {
        var ttCalled = false
        try {
            RoutingCoordinator.calculateRoutesWithProviders(
                requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                googleApiKey = "g-key",
                tomtomApiKey = "tt-key",
                googleCall = { Result.failure(CancellationException("user changed destination")) },
                tomtomCall = {
                    ttCalled = true
                    Result.success(listOf(samplePlan(666)))
                }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse("Fallback TomTom call must not run when Google request was cancelled", ttCalled)

        // Subsequent non-cancelled request must still use Google (no cooldown poisoned)
        val followUp = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = { Result.success(listOf(samplePlan(777))) },
            tomtomCall = {
                ttCalled = true
                Result.success(listOf(samplePlan(888)))
            }
        )
        assertEquals(MapsPrefs.RoutingEngine.GOOGLE_ROUTES, followUp.usedEngine)
        assertNull(followUp.fallbackReason)
        assertEquals(777, followUp.result.getOrThrow().first().lengthMeters)
        assertFalse(ttCalled)
    }

    @Test
    fun tomtomSelected_onCancellationResult_rethrowsWithoutGoogleFallback() = runTest {
        var googleCalled = false
        try {
            RoutingCoordinator.calculateRoutesWithProviders(
                requestedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
                googleApiKey = "g-key",
                tomtomApiKey = "tt-key",
                googleCall = {
                    googleCalled = true
                    Result.success(listOf(samplePlan(100)))
                },
                tomtomCall = { Result.failure(CancellationException("reroute superseded")) }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse("Fallback Google call must not run when TomTom request was cancelled", googleCalled)

        // Subsequent request must still go directly to TomTom (no cooldown poisoned)
        val followUp = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = {
                googleCalled = true
                Result.success(listOf(samplePlan(100)))
            },
            tomtomCall = { Result.success(listOf(samplePlan(250))) }
        )
        assertEquals(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, followUp.usedEngine)
        assertEquals(250, followUp.result.getOrThrow().first().lengthMeters)
        assertFalse(googleCalled)
    }

    @Test
    fun googleSelected_withoutTomTomKey_onCancellationResult_rethrows() = runTest {
        try {
            RoutingCoordinator.calculateRoutesWithProviders(
                requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                googleApiKey = "g-key",
                tomtomApiKey = "",
                googleCall = { Result.failure(CancellationException("nav stopped")) },
                tomtomCall = { error("Should not be called") }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun googleSelected_onNonCancellationFailure_stillFallsBackToTomTom() = runTest {
        var ttCalled = false
        val outcome = RoutingCoordinator.calculateRoutesWithProviders(
            requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
            googleApiKey = "g-key",
            tomtomApiKey = "tt-key",
            googleCall = { Result.failure(IllegalStateException("HTTP 503")) },
            tomtomCall = {
                ttCalled = true
                Result.success(listOf(samplePlan(999)))
            }
        )
        assertTrue(ttCalled)
        assertTrue(outcome.result.isSuccess)
        assertEquals(MapsPrefs.RoutingEngine.TOMTOM_ROUTING, outcome.usedEngine)
        assertEquals(RoutingCoordinator.FallbackReason.GOOGLE_UNAVAILABLE, outcome.fallbackReason)
        assertEquals(999, outcome.result.getOrThrow().first().lengthMeters)
    }

    @Test
    fun googleSelected_whenCoroutineCancelledDuringFailure_doesNotInvokeFallback() = runTest {
        var ttCalled = false
        var caughtCancel = false
        val job = launch(Job()) {
            try {
                RoutingCoordinator.calculateRoutesWithProviders(
                    requestedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                    googleApiKey = "g-key",
                    tomtomApiKey = "tt-key",
                    googleCall = {
                        coroutineContext[Job]?.cancel("timeout")
                        Result.failure(IllegalStateException("socket closed"))
                    },
                    tomtomCall = {
                        ttCalled = true
                        Result.success(listOf(samplePlan(321)))
                    }
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        job.join()
        assertTrue("Expected CancellationException when coroutine cancelled before fallback", caughtCancel)
        assertFalse("Fallback TomTom call must not run after coroutine cancellation", ttCalled)
    }
}
