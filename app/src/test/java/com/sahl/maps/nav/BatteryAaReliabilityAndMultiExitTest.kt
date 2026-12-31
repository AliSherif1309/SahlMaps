package com.sahl.maps.nav

import android.app.Application
import android.os.Build
import android.os.Looper
import com.sahl.maps.car.CarJunctionSignRenderer
import com.sahl.maps.car.CarLaneGuidanceRenderer
import com.sahl.maps.car.SahlCarSession
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.Point
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BatteryAaReliabilityAndMultiExitTest {

    // --- PART 1: AA STUCK / NOT MOVING ---

    @Test
    fun highAccuracyLocationRequest_enabledForApi31PlusNavAndCarFreeDrive() {
        assertTrue(
            NavigationService.shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION_CODES.S,
                hasFinePermission = true,
                isNavigating = false,
                isCarSessionActive = true
            )
        )
        assertTrue(
            NavigationService.shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasFinePermission = true,
                isNavigating = true,
                isCarSessionActive = false
            )
        )
        assertFalse(
            NavigationService.shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION_CODES.R,
                hasFinePermission = true,
                isNavigating = true,
                isCarSessionActive = true
            )
        )
        assertFalse(
            NavigationService.shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION_CODES.S,
                hasFinePermission = false,
                isNavigating = true,
                isCarSessionActive = true
            )
        )
        assertFalse(
            NavigationService.shouldUseHighAccuracyLocationRequest(
                sdkInt = Build.VERSION_CODES.S,
                hasFinePermission = true,
                isNavigating = false,
                isCarSessionActive = false
            )
        )
    }

    @Test
    fun multiSessionDisconnect_sessionADoesNotKillSessionB() {
        val ctx = RuntimeEnvironment.getApplication()
        shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = ctx.getSystemService(android.location.LocationManager::class.java)
        shadowOf(lm).setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)

        NavigationService.onCarSessionDisconnected(ctx, "session-a", NavMode.EXPLORE)
        NavigationService.onCarSessionDisconnected(ctx, "session-b", NavMode.EXPLORE)

        NavigationService.onCarSessionConnected(ctx, "session-a")
        NavigationService.onCarSessionConnected(ctx, "session-b")
        assertTrue(NavigationService.carSessionActive)

        NavigationService.onCarSessionDisconnected(ctx, "session-a", NavMode.EXPLORE)
        assertTrue("Session B must keep service active", NavigationService.carSessionActive)

        NavigationService.onCarSessionDisconnected(ctx, "session-b", NavMode.EXPLORE)
        assertFalse("Service should deactivate after last session disconnects", NavigationService.carSessionActive)
    }

    @Test
    fun gpsThrottle_resetToMovingWakesStationaryImmediately() {
        val throttle = GpsThrottle()
        assertNull(throttle.onSpeedSample(0f, 1_000L))
        assertEquals(GpsThrottle.STATIONARY, throttle.onSpeedSample(0f, 17_000L))
        assertEquals(GpsThrottle.STATIONARY, throttle.current)
        assertEquals(GpsThrottle.MOVING, throttle.resetToMoving())
        assertEquals(GpsThrottle.MOVING, throttle.current)
        assertNull(throttle.resetToMoving())
    }

    @Test
    fun midDriveRecovery_detectsStallsInNavAndFreeDrive() {
        assertTrue(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = false,
                isNavigating = false,
                hasLocationFix = true,
                msSinceLastLiveFix = 1_000L,
                backupGpsActive = false
            )
        )
        assertTrue(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = true,
                hasLocationFix = true,
                msSinceLastLiveFix = 12_000L,
                backupGpsActive = false
            )
        )
        assertFalse(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = false,
                hasLocationFix = true,
                msSinceLastLiveFix = 12_000L,
                backupGpsActive = false
            )
        )
        assertTrue(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = false,
                hasLocationFix = true,
                msSinceLastLiveFix = 30_000L,
                backupGpsActive = false
            )
        )
        assertFalse(
            SahlCarSession.shouldTriggerMidDriveRecovery(
                serviceRunning = true,
                isNavigating = true,
                hasLocationFix = true,
                msSinceLastLiveFix = 30_000L,
                backupGpsActive = true
            )
        )
    }

    @Test
    fun choreographerNavLoop_screenOffFallbackRecoversStalledVsyncAndCancelsCleanly() {
        var frames = 0
        val loop = ChoreographerNavLoop(
            minFrameIntervalMs = 33L,
            enableScreenOffFallback = true
        ) {
            frames++
        }
        loop.frameScheduler = object : ChoreographerNavLoop.FrameScheduler {
            override fun postFrameCallback(callback: android.view.Choreographer.FrameCallback) {
                // Intentionally never invoke VSync callback (simulates Display-0 STATE_OFF)
            }
            override fun removeFrameCallback(callback: android.view.Choreographer.FrameCallback) = Unit
        }

        loop.onLocationFix(
            target = GeoPoint(25.2854, 51.5310),
            targetBearing = 90f,
            speedKmh = 60f,
            isActiveNav = true
        )
        assertEquals(1, frames)
        assertTrue(loop.isRunning)

        // Advance main looper past fallback delay -> fallback runnable fires and advances frame
        shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.MILLISECONDS)
        assertTrue("Screen-off fallback must dispatch frame when VSync stalls", frames >= 2)

        val afterCancel = frames
        loop.cancel()
        assertFalse(loop.isRunning)
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals("Fallback must not fire after cancel()", afterCancel, frames)
    }

    // --- PART 2: BATTERY DRAIN ---

    @Test
    fun notificationQuantizationAndThrottle_cutsIpcSpamWhileKeepingInstantStepChanges() {
        assertEquals(1200, NavigationService.quantizeNotificationDistanceMeters(1248))
        assertEquals(700, NavigationService.quantizeNotificationDistanceMeters(745))
        assertEquals(450, NavigationService.quantizeNotificationDistanceMeters(482))
        assertEquals(60, NavigationService.quantizeNotificationDistanceMeters(78))
        assertEquals(15, NavigationService.quantizeNotificationDistanceMeters(15))

        // Identical key -> suppressed
        assertFalse(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step1",
                prevFullKey = "full1", nextFullKey = "full1",
                elapsedSinceLastNotifyMs = 30_000L, isCarActiveAndPhoneBg = false
            )
        )
        // Step transition -> immediate
        assertTrue(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step2",
                prevFullKey = "full1", nextFullKey = "full2",
                elapsedSinceLastNotifyMs = 100L, isCarActiveAndPhoneBg = true
            )
        )
        // Distance tick in Phone FG throttled < 5s, allowed >= 5s
        assertFalse(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step1",
                prevFullKey = "full1", nextFullKey = "full2",
                elapsedSinceLastNotifyMs = 3_000L, isCarActiveAndPhoneBg = false
            )
        )
        assertTrue(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step1",
                prevFullKey = "full1", nextFullKey = "full2",
                elapsedSinceLastNotifyMs = 5_500L, isCarActiveAndPhoneBg = false
            )
        )
        // Distance tick in AA + Phone BG throttled < 12s, allowed >= 12s
        assertFalse(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step1",
                prevFullKey = "full1", nextFullKey = "full2",
                elapsedSinceLastNotifyMs = 8_000L, isCarActiveAndPhoneBg = true
            )
        )
        assertTrue(
            NavigationService.shouldDispatchNotificationUpdate(
                prevStepKey = "step1", nextStepKey = "step1",
                prevFullKey = "full1", nextFullKey = "full2",
                elapsedSinceLastNotifyMs = 12_500L, isCarActiveAndPhoneBg = true
            )
        )
    }

    @Test
    fun resolveMapMaxFps_capsCruiseClusterAndHighFpsCorrectly() {
        assertEquals(20, NavFrameThrottlePolicy.resolveMapMaxFps(highFrameRateMotion = true, isCarSurface = true, isCluster = true))
        assertEquals(60, NavFrameThrottlePolicy.resolveMapMaxFps(highFrameRateMotion = true, isCarSurface = false))
        assertEquals(60, NavFrameThrottlePolicy.resolveMapMaxFps(highFrameRateMotion = false, isCarSurface = false, isActiveTurnOrSwoop = true))
        assertEquals(30, NavFrameThrottlePolicy.resolveMapMaxFps(highFrameRateMotion = false, isCarSurface = false, isActiveTurnOrSwoop = false))
    }

    @Test
    fun horizonDecimatedPoints_keepsFullDetailNearAndThinsFarPreservingEndpoint() {
        // 300 vertices spaced 20m apart = 6,000m route
        val pts = (0 until 300).map { GeoPoint(25.28 + it * 0.00018, 51.53) }
        val mlPts = pts.map { Point.fromLngLat(it.lon, it.lat) }
        val cum = DoubleArray(pts.size) { it * 20.0 }

        val decimated = MapRouteRenderer.buildHorizonDecimatedPoints(
            remainingPoints = mlPts,
            smoothedPoints = pts,
            cumulativeDistances = cum,
            splitSegIdx = 0,
            splitAlongM = 0.0,
            fullDetailMeters = 1_500.0,
            farStrideMeters = 120.0
        )

        assertTrue("Decimated route must be much smaller than 300", decimated.size < 130)
        assertEquals(mlPts.first(), decimated.first())
        assertEquals(mlPts.last(), decimated.last())
    }

    // --- PART 3: MULTI-EXIT & LANE GUIDANCE ---

    @Test
    fun resolveMultiExitGuidance_narrowsOptimalLaneForFollowUpLeftSplitAndFormatsBilingualCues() {
        val exitStep = NavStep(
            point = GeoPoint(25.29, 51.53),
            routeOffsetMeters = 1_000,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14",
            street = "Salwa Rd",
            exitNumber = "14",
            adjacentExitsBefore = 1,
            lanes = listOf(
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true),
                LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
            )
        )
        val splitLeftStep = NavStep(
            point = GeoPoint(25.291, 51.531),
            routeOffsetMeters = 1_120,
            maneuver = ManeuverKind.SLIGHT_LEFT,
            instruction = "Keep left toward Lusail",
            street = "Lusail"
        )

        val en = LaneGuidancePolicy.resolveMultiExitGuidance(
            step = exitStep,
            nextStep = splitLeftStep,
            distanceToStepMeters = 400,
            speedKmh = 100,
            isArabic = false
        )
        assertEquals(setOf(2), en.optimalLaneIndices)
        assertEquals("Take 2nd exit", en.exitOrdinalCue)
        assertEquals("Inner right lane", en.lanePositionCue)
        assertTrue(en.splitFollowUpCue.startsWith("Then keep left"))
        assertTrue(en.isMultiExitComplex)

        val ar = LaneGuidancePolicy.resolveMultiExitGuidance(
            step = exitStep,
            nextStep = splitLeftStep,
            distanceToStepMeters = 400,
            speedKmh = 100,
            isArabic = true
        )
        assertEquals("خذ المخرج الثاني", ar.exitOrdinalCue)
        assertEquals("المسار الأيمن الداخلي", ar.lanePositionCue)
        assertTrue(ar.splitFollowUpCue.startsWith("ثم الزم اليسار"))
    }

    @Test
    fun osmExitEnricher_countsSameCarriagewayAdjacentExitsAndRejectsOppositeCarriageway() {
        val baseLat = 25.2800
        val baseLon = 51.5300
        // Straight northbound route ~800m long (~0.0009 deg latitude per 100m)
        val routePts = listOf(
            GeoPoint(baseLat, baseLon),
            GeoPoint(baseLat + 0.0072, baseLon)
        )
        val exitStep = NavStep(
            point = GeoPoint(baseLat + 0.0036, baseLon), // ~400m from start
            routeOffsetMeters = 400,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14",
            exitNumber = "14"
        )
        val plan = RoutePlan(
            destination = PlaceResult("d", "Dest", "", routePts.last()),
            points = routePts,
            steps = listOf(exitStep),
            trafficSections = emptyList(),
            lengthMeters = 800,
            travelTimeSeconds = 40,
            trafficDelaySeconds = 0
        )

        val junctions = listOf(
            // Self junction
            OsmExitEnricher.JunctionTag(1L, exitStep.point, ref = "14"),
            // Adjacent same-carriageway exit ~150m BEFORE
            OsmExitEnricher.JunctionTag(2L, GeoPoint(baseLat + 0.0022, baseLon + 0.00005), ref = "13"),
            // Opposite carriageway ~60m laterally away (must be rejected)
            OsmExitEnricher.JunctionTag(3L, GeoPoint(baseLat + 0.0025, baseLon + 0.00060), ref = "13B"),
            // Adjacent same-carriageway exit ~120m AFTER
            OsmExitEnricher.JunctionTag(4L, GeoPoint(baseLat + 0.0047, baseLon + 0.00004), ref = "15")
        )

        val enriched = OsmExitEnricher.enrichSteps(plan, junctions)
        assertEquals(1, enriched.steps.first().adjacentExitsBefore)
        assertEquals(1, enriched.steps.first().adjacentExitsAfter)
    }

    @Test
    fun carJunctionAndLaneRenderers_renderMultiExitSpecAndOptimalSignature() {
        val lanes = listOf(
            LaneHint(listOf(LaneArrow.STRAIGHT), recommended = false),
            LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true),
            LaneHint(listOf(LaneArrow.SLIGHT_RIGHT), recommended = true)
        )
        val sigAll = CarLaneGuidanceRenderer.computeLaneSignature(lanes, ManeuverKind.EXIT_RIGHT)
        val sigOpt = CarLaneGuidanceRenderer.computeLaneSignature(lanes, ManeuverKind.EXIT_RIGHT, optimalLaneIndices = setOf(1))
        assertNotEquals(sigAll, sigOpt)

        val step = NavStep(
            point = GeoPoint(25.29, 51.53),
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit",
            street = "D-Ring Rd",
            adjacentExitsBefore = 1,
            lanes = lanes
        )
        val nextStep = NavStep(
            point = GeoPoint(25.291, 51.531),
            routeOffsetMeters = 620,
            maneuver = ManeuverKind.SLIGHT_LEFT,
            instruction = "Keep left"
        )
        val plan = RoutePlan(
            destination = PlaceResult("d", "Dest", "", nextStep.point),
            points = listOf(step.point, nextStep.point),
            steps = listOf(step, nextStep),
            trafficSections = emptyList(),
            lengthMeters = 1000,
            travelTimeSeconds = 60,
            trafficDelaySeconds = 0
        )
        val st = NavState(
            mode = NavMode.NAVIGATING,
            route = plan,
            currentStepIndex = 0,
            distanceToNextStepMeters = 450,
            speedKmh = 95
        )
        val spec = CarJunctionSignRenderer.resolveSpec(st)
        assertNotNull(spec)
        assertEquals("2ND EXIT", spec!!.exitOrdinalBadge)
        assertTrue(spec.splitFollowUpText.startsWith("Then keep left"))
        val bmp = CarJunctionSignRenderer.buildSignBitmap(spec)
        assertEquals(CarJunctionSignRenderer.SIGN_WIDTH_PX, bmp.width)
        assertEquals(CarJunctionSignRenderer.SIGN_HEIGHT_PX, bmp.height)
    }

    @Test
    fun voiceFormatterAndTurnArrow_handleAdjacentExitsAndExitRampLength() {
        val step = NavStep(
            point = GeoPoint(25.29, 51.53),
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take the ramp",
            exitNumber = "14",
            adjacentExitsBefore = 1
        )
        val en = NavVoicePromptFormatter.formatSpokenStep(step, isArabic = false)
        assertTrue("Expected 2nd exit ordinal in EN prompt, got: $en", en.contains("2nd exit", ignoreCase = true))
        val ar = NavVoicePromptFormatter.formatSpokenStep(step, isArabic = true)
        assertTrue("Expected Arabic 2nd exit ordinal, got: $ar", ar.contains("المخرج الثاني"))

        assertEquals(34.0, MapRouteRenderer.computeEffectiveTurnArrowPostMetersForManeuver(ManeuverKind.EXIT_RIGHT), 0.01)
        assertEquals(34.0, MapRouteRenderer.computeEffectiveTurnArrowPostMetersForManeuver(ManeuverKind.SLIGHT_LEFT), 0.01)
        assertEquals(22.0, MapRouteRenderer.computeEffectiveTurnArrowPostMetersForManeuver(ManeuverKind.TURN_RIGHT), 0.01)
    }
}
