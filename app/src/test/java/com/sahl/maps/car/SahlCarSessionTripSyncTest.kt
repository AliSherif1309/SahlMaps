package com.sahl.maps.car

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SahlCarSessionTripSyncTest {

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    private class RecordingTripDispatcher : SahlCarSession.TripDispatcher {
        var startedCount = 0
        var endedCount = 0
        val trips = mutableListOf<Trip>()

        override fun navigationStarted() {
            startedCount++
        }

        override fun updateTrip(trip: Trip) {
            trips.add(trip)
        }

        override fun navigationEnded() {
            endedCount++
        }
    }

    private fun createCarContext(): CarContext {
        val baseContext = RuntimeEnvironment.getApplication()
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, baseContext)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", 7))
        return carContext
    }

    private fun sampleRoute(id: String, destName: String, lengthMeters: Int, seconds: Int): RoutePlan {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2900, 51.5350)
        return RoutePlan(
            destination = PlaceResult(id, destName, "Doha, Qatar", p1),
            points = listOf(p0, p1),
            steps = listOf(
                NavStep(
                    point = p0,
                    routeOffsetMeters = 0,
                    maneuver = ManeuverKind.TURN_RIGHT,
                    instruction = "Turn right onto Al Corniche St",
                    street = "Al Corniche St",
                    routeOffsetSeconds = 40
                ),
                NavStep(
                    point = p1,
                    routeOffsetMeters = lengthMeters,
                    maneuver = ManeuverKind.ARRIVE,
                    instruction = "Arrive at $destName",
                    street = destName,
                    routeOffsetSeconds = seconds
                )
            ),
            trafficSections = emptyList(),
            lengthMeters = lengthMeters,
            travelTimeSeconds = seconds,
            trafficDelaySeconds = 0
        )
    }

    private fun createSession(isCluster: Boolean = false): Pair<SahlCarSession, RecordingTripDispatcher> {
        val session = SahlCarSession(isCluster = isCluster)
        session.attachCarContextForTest(createCarContext())
        val dispatcher = RecordingTripDispatcher()
        session.tripDispatcherForTest = dispatcher
        return session to dispatcher
    }

    @Test
    fun shouldDispatchTripImmediately_returnsTrueOnRouteIdStepOrRerouteAndFalseOnDistanceBucket() {
        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)
        val k1 = CarTemplateDeduplicator.keyFor(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 1L,
                route = r1,
                currentStepIndex = 0,
                distanceToNextStepMeters = 600,
                remainingDistanceMeters = 5_400,
                remainingTimeSeconds = 420
            )
        )
        val kRouteChangedSameStep = k1.copy(routeId = 2L)
        val kStepChanged = k1.copy(stepIndex = 1)
        val kReroutingChanged = k1.copy(isRerouting = true)
        val kDistBucketOnly = k1.copy(stepDistBucket = 550)

        assertTrue(SahlCarSession.shouldDispatchTripImmediately(null, k1))
        assertTrue(SahlCarSession.shouldDispatchTripImmediately(k1, kRouteChangedSameStep))
        assertTrue(SahlCarSession.shouldDispatchTripImmediately(k1, kStepChanged))
        assertTrue(SahlCarSession.shouldDispatchTripImmediately(k1, kReroutingChanged))
        assertFalse(SahlCarSession.shouldDispatchTripImmediately(k1, kDistBucketOnly))
    }

    @Test
    fun syncNavigationManager_dispatchesRouteChangeImmediatelyWithinThrottleWindow() {
        val (session, dispatcher) = createSession()
        var nowMs = 10_000L
        session.tripClockMs = { nowMs }

        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)
        val r2 = sampleRoute("r2", "Katara Cultural Village", 6_200, 480)

        session.syncNavigationManager(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 1L,
                route = r1,
                currentStepIndex = 0,
                distanceToNextStepMeters = 600,
                remainingDistanceMeters = 5_400,
                remainingTimeSeconds = 420
            )
        )
        assertEquals(1, dispatcher.startedCount)
        assertEquals(1, dispatcher.trips.size)
        assertEquals("Souq Waqif", dispatcher.trips.last().destinations.first().name?.toString())

        // Route replacement only 250ms later with the same stepIndex=0 and isRerouting=false
        // previously dropped updateTrip silently and left AA stuck on Souq Waqif.
        nowMs += 250L
        session.syncNavigationManager(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 2L,
                route = r2,
                currentStepIndex = 0,
                distanceToNextStepMeters = 600,
                remainingDistanceMeters = 6_200,
                remainingTimeSeconds = 480
            )
        )
        assertEquals(1, dispatcher.startedCount)
        assertEquals(2, dispatcher.trips.size)
        assertEquals("Katara Cultural Village", dispatcher.trips.last().destinations.first().name?.toString())
    }

    @Test
    fun syncNavigationManager_defersThrottledDistanceUpdateInsteadOfDroppingIt() {
        val (session, dispatcher) = createSession()
        var nowMs = 20_000L
        session.tripClockMs = { nowMs }

        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)
        val s1 = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            route = r1,
            currentStepIndex = 0,
            distanceToNextStepMeters = 600,
            remainingDistanceMeters = 5_400,
            remainingTimeSeconds = 420
        )
        session.syncNavigationManager(s1)
        assertEquals(1, dispatcher.trips.size)

        // Sub-bucket jitter must be deduplicated completely.
        nowMs += 100L
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 610))
        assertEquals(1, dispatcher.trips.size)

        // Real distance bucket changes within 1s window must be deferred, then flushed with latest state.
        nowMs += 200L // t + 300ms
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 500, remainingDistanceMeters = 5_300))
        nowMs += 200L // t + 500ms
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 400, remainingDistanceMeters = 5_200))
        assertEquals(1, dispatcher.trips.size)

        nowMs += 600L // t + 1100ms
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        mainLooper.idleFor(800L, TimeUnit.MILLISECONDS)
        mainLooper.runToEndOfTasks()
        assertEquals(
            "expected deferred update to flush; nowMs=$nowMs",
            2,
            dispatcher.trips.size
        )
        val flushedStepDist = dispatcher.trips.last().stepTravelEstimates.first().remainingDistance?.displayDistance
        assertEquals(400.0, flushedStepDist ?: -1.0, 0.01)
    }

    @Test
    fun syncNavigationManager_cancelsPendingDeferredUpdateWhenNavigationEndsOrReverts() {
        val (session, dispatcher) = createSession()
        var nowMs = 30_000L
        session.tripClockMs = { nowMs }

        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)
        val s1 = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            route = r1,
            currentStepIndex = 0,
            distanceToNextStepMeters = 600,
            remainingDistanceMeters = 5_400,
            remainingTimeSeconds = 420
        )
        session.syncNavigationManager(s1)
        assertEquals(1, dispatcher.trips.size)

        // Schedule a deferred update, then revert to s1 -> pending update must be cancelled.
        nowMs += 200L
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 500))
        nowMs += 100L
        session.syncNavigationManager(s1)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1_200L, TimeUnit.MILLISECONDS)
        assertEquals(1, dispatcher.trips.size)

        // Schedule another deferred update, then exit navigation -> must emit navigationEnded without stale trip.
        nowMs += 100L
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 450))
        session.syncNavigationManager(NavState(mode = NavMode.ARRIVED, route = r1))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1_200L, TimeUnit.MILLISECONDS)
        assertEquals(1, dispatcher.endedCount)
        assertEquals(1, dispatcher.trips.size)
    }

    @Test
    fun syncNavigationManager_clusterSessionNeverCallsTripDispatcher() {
        val (session, dispatcher) = createSession(isCluster = true)
        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)

        session.syncNavigationManager(
            NavState(
                mode = NavMode.NAVIGATING,
                routeId = 1L,
                route = r1,
                remainingDistanceMeters = 5_400,
                remainingTimeSeconds = 420
            )
        )
        session.syncNavigationManager(NavState(mode = NavMode.EXPLORE))

        assertEquals(0, dispatcher.startedCount)
        assertEquals(0, dispatcher.trips.size)
        assertEquals(0, dispatcher.endedCount)
    }

    @Test
    fun resetSessionTrackingForReentry_forcesNavigationStartedAndUpdateTripAgain() {
        val (session, dispatcher) = createSession()
        var nowMs = 30_000L
        session.tripClockMs = { nowMs }

        val r1 = sampleRoute("r1", "Souq Waqif", 5_400, 420)
        val s1 = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            route = r1,
            currentStepIndex = 0,
            distanceToNextStepMeters = 600,
            remainingDistanceMeters = 5_400,
            remainingTimeSeconds = 420
        )

        session.syncNavigationManager(s1)
        assertEquals(1, dispatcher.startedCount)
        assertEquals(1, dispatcher.trips.size)

        // Schedule a deferred update before re-entry
        nowMs += 100L
        session.syncNavigationManager(s1.copy(distanceToNextStepMeters = 500))

        // Simulate Session.onCreateScreen re-entry
        session.resetSessionTrackingForReentry()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1_200L, TimeUnit.MILLISECONDS)
        // Deferred pre-reentry trip update must have been cancelled
        assertEquals(1, dispatcher.trips.size)

        // Re-syncing the exact same state after re-entry must re-emit navigationStarted + updateTrip
        session.syncNavigationManager(s1)
        assertEquals(2, dispatcher.startedCount)
        assertEquals(2, dispatcher.trips.size)
    }
}
