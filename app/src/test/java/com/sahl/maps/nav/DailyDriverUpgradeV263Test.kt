package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.car.app.CarContext
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarClusterScreen
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.car.CarTemplateDeduplicator
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.DestinationSide
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.NavHudTransitionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Method
import java.util.Locale
import kotlin.math.abs

/**
 * Comprehensive unit test suite for v2.63 (versionCode 163) Daily Driver Upgrade:
 * - Pillar 1: Motion, Camera, Guidance & Themes
 * - Pillar 2: Routing & Smart Recovery
 * - Pillar 3: Voice Guidance & Smart Alerts
 * - Pillar 4: Pre-Drive, Driving UX, Android Auto & Insets
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DailyDriverUpgradeV263Test {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    @Before
    fun setUp() {
        baseContext = RuntimeEnvironment.getApplication()
        baseContext.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app = createTestSahlMapsApp(baseContext)
    }

    private fun createTestSahlMapsApp(ctx: Context): SahlMapsApp {
        val sahlApp = SahlMapsApp()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(sahlApp, ctx)

        val prefs = MapsPrefs(ctx)
        val savedPlaces = SavedPlacesStore(ctx)
        val roadReports = RoadReportsStore(ctx)
        val cameraStore = CameraStore(ctx)
        val navEngine = NavigationEngine(
            appContext = ctx,
            prefs = prefs,
            savedPlaces = savedPlaces,
            enableVoice = false,
            roadReports = roadReports,
            cameraStore = cameraStore
        )

        fun setField(name: String, value: Any) {
            SahlMapsApp::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(sahlApp, value)
            }
        }
        setField("prefs", prefs)
        setField("savedPlaces", savedPlaces)
        setField("roadReports", roadReports)
        setField("cameraStore", cameraStore)
        setField("navEngine", navEngine)
        return sahlApp
    }

    private fun createCarContext(): CarContext {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            val reg = androidx.lifecycle.LifecycleRegistry(this).apply {
                currentState = androidx.lifecycle.Lifecycle.State.CREATED
            }
            override val lifecycle: androidx.lifecycle.Lifecycle get() = reg
        }
        val carContext = CarContext.create(owner.lifecycle)
        val cfg = android.content.res.Configuration(baseContext.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        }
        val localizedCtx = baseContext.createConfigurationContext(cfg)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, localizedCtx)
        carContext.updateHandshakeInfo(
            androidx.car.app.HandshakeInfo("com.google.android.projection.gearhead", 7)
        )
        return carContext
    }

    private fun sampleRoute(points: List<GeoPoint>, steps: List<NavStep>, lengthMeters: Int = 3000, durationSec: Int = 180): RoutePlan =
        RoutePlan(
            points = points,
            steps = steps,
            trafficSections = emptyList(),
            lengthMeters = lengthMeters,
            travelTimeSeconds = durationSec,
            trafficDelaySeconds = 0,
            destination = PlaceResult("dest", "Doha Festival City", "Al Daayen", points.last())
        )

    private fun northPolyline(count: Int = 40, stepMeters: Double = 50.0, origin: GeoPoint = GeoPoint(25.2800, 51.5300)): List<GeoPoint> =
        (0 until count).map { i -> GeoMath.projectPoint(origin, 0.0, i * stepMeters) }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 1: Motion, Camera, Guidance & Themes
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar1_maneuverZoomPolicy_continuousAcrossCruiseToNearAndArrivalApproach() {
        val controller = ManeuverZoomPolicy.Controller()
        // Cruise well before junction
        val cruise = controller.targetAt(
            speedKmh = 60f,
            distanceToNextStepMeters = 360,
            upcomingManeuver = ManeuverKind.TURN_RIGHT,
            nowMs = 1_000L
        )
        assertEquals(ManeuverZoomPolicy.Band.CRUISE, controller.band)

        // Cross into NEAR (<= 350m)
        val justNear = controller.targetAt(
            speedKmh = 60f,
            distanceToNextStepMeters = 345,
            upcomingManeuver = ManeuverKind.TURN_RIGHT,
            nowMs = 1_100L
        )
        assertEquals(ManeuverZoomPolicy.Band.NEAR, controller.band)

        // C0 continuity: no pitch bounce-back or massive zoom/lookAhead lurch
        assertTrue(
            "Zoom jump across CRUISE->NEAR should be smooth (< 0.35), got ${abs(justNear.zoom - cruise.zoom)}",
            abs(justNear.zoom - cruise.zoom) < 0.35
        )
        assertTrue(
            "Pitch jump across CRUISE->NEAR should be smooth (< 4 deg), got ${abs(justNear.pitch - cruise.pitch)}",
            abs(justNear.pitch - cruise.pitch) < 4.0
        )
        if (cruise.lookAheadMeters != null && justNear.lookAheadMeters != null) {
            assertTrue(
                "Look-ahead should not lurch abruptly (> 30m) across CRUISE->NEAR",
                abs(justNear.lookAheadMeters!! - cruise.lookAheadMeters!!) < 30.0
            )
        }

        // ARRIVE is NOT a junction maneuver, yet final 1..150m smoothly zooms in & flattens
        assertFalse(ManeuverZoomPolicy.isJunctionManeuver(ManeuverKind.ARRIVE))
        val farArrive = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.CRUISE, 40f, 300, ManeuverKind.ARRIVE)
        val closeArrive = ManeuverZoomPolicy.target(ManeuverZoomPolicy.Band.CRUISE, 40f, 60, ManeuverKind.ARRIVE)
        assertTrue("Final arrival approach should zoom closer", closeArrive.zoom > farArrive.zoom)
        assertTrue("Final arrival approach should flatten pitch", closeArrive.pitch < farArrive.pitch)
    }

    @Test
    fun pillar1_navMotionLoop_resolveTargetCameraBearingSmoothstepTapersWithoutSplineTangent() {
        val route = northPolyline(count = 20, stepMeters = 50.0)
        val puckPoint = GeoPoint(25.2805, 51.5300)

        val withSpline = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = puckPoint,
            routePoints = route,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 600,
            hasSplineTangent = true
        )
        val withoutSpline = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = puckPoint,
            routePoints = route,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 600,
            hasSplineTangent = false
        )
        val withoutSplineMid = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = puckPoint,
            routePoints = route,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 110,
            hasSplineTangent = false
        )
        val withoutSplineClose = ChoreographerNavLoop.resolveTargetCameraBearing(
            useRoutePredictiveBearing = true,
            puckBearing = 25f,
            puckPoint = puckPoint,
            routePoints = route,
            hintSegmentIndex = 0,
            speedKmh = 60f,
            distanceToNextStepMeters = 80,
            hasSplineTangent = false
        )
        assertTrue("With spline tangent should blend puck (25) toward route (0), got $withSpline", withSpline > 0f && withSpline < 25f)
        assertEquals("Without spline tangent far from turn should cap blend at 0.30 (17.5 deg)", 17.5f, withoutSpline, 0.2f)
        assertTrue("Without spline tangent at 110m should smoothstep-taper between $withoutSpline and $withoutSplineClose, got $withoutSplineMid", withoutSplineMid > withoutSpline && withoutSplineMid < withoutSplineClose)
        assertEquals("Without spline tangent at <= 80m should settle at puck bearing (25 deg)", 25f, withoutSplineClose, 0.01f)
    }

    @Test
    fun pillar1_laneGuidancePolicy_highwayRangeSharedDirectionsAndThenStepGap() {
        val turnStep = NavStep(
            point = GeoPoint(25.285, 51.530),
            routeOffsetMeters = 500,
            maneuver = ManeuverKind.TURN_RIGHT,
            instruction = "Turn right",
            routeOffsetSeconds = 25
        )
        assertEquals(850, LaneGuidancePolicy.visibilityRangeMeters(turnStep, speedKmh = 80))
        assertEquals(850, LaneGuidancePolicy.visibilityRangeMeters(turnStep, speedKmh = 100))
        assertEquals(600, LaneGuidancePolicy.visibilityRangeMeters(turnStep, speedKmh = 50))

        // Shared lane directions: highlight only the maneuver direction
        assertTrue(LaneGuidancePolicy.matchesManeuverDirection(LaneArrow.RIGHT, ManeuverKind.TURN_RIGHT))
        assertFalse(LaneGuidancePolicy.matchesManeuverDirection(LaneArrow.STRAIGHT, ManeuverKind.TURN_RIGHT))
        assertTrue(LaneGuidancePolicy.matchesManeuverDirection(LaneArrow.LEFT, ManeuverKind.TURN_LEFT))

        // shouldIncludeNextStep honors 250m urban / 450m highway
        val nextAt240 = turnStep.copy(routeOffsetMeters = 740, maneuver = ManeuverKind.TURN_LEFT)
        val nextAt350 = turnStep.copy(routeOffsetMeters = 850, maneuver = ManeuverKind.TURN_LEFT)
        val nextAt460 = turnStep.copy(routeOffsetMeters = 960, maneuver = ManeuverKind.TURN_LEFT)

        assertTrue(LaneGuidancePolicy.shouldIncludeNextStep(turnStep, nextAt240, speedKmh = 50.0))
        assertFalse(LaneGuidancePolicy.shouldIncludeNextStep(turnStep, nextAt350, speedKmh = 50.0))
        assertTrue(LaneGuidancePolicy.shouldIncludeNextStep(turnStep, nextAt350, speedKmh = 90.0))
        assertFalse(LaneGuidancePolicy.shouldIncludeNextStep(turnStep, nextAt460, speedKmh = 90.0))
    }

    @Test
    fun pillar1_sahlMapStyles_distinctDayRoadTiersBilingualAndHiddenTrafficLayer() {
        val day = SahlMapStyles.dayDesertPalette()
        assertNotEquals("roadPrimary and roadSecondary must be distinct", day.roadPrimary, day.roadSecondary)
        assertNotEquals("roadSecondary and roadMinor must be distinct", day.roadSecondary, day.roadMinor)
        assertNotEquals("roadPrimary and roadMinor must be distinct", day.roadPrimary, day.roadMinor)

        val jsonStr = SahlMapStyles.buildStyleJson(
            theme = SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            showTraffic = false,
            tomtomApiKey = "test-key-v263",
            labelLanguage = MapsPrefs.LabelLanguage.BILINGUAL
        )
        val root = JSONObject(jsonStr)
        val layers = root.getJSONArray("layers")
        val layerList = (0 until layers.length()).map { layers.getJSONObject(it) }

        val trafficLayer = layerList.firstOrNull { it.getString("id") == "tomtom-traffic-layer" }
        assertNotNull("tomtom-traffic-layer must be present when TomTom key is provided", trafficLayer)
        assertEquals("none", trafficLayer!!.getJSONObject("layout").getString("visibility"))

        // Bilingual label expression present in road-labels
        val roadLabels = layerList.first { it.getString("id") == "road-labels" }
        val textField = roadLabels.getJSONObject("layout").get("text-field").toString()
        assertTrue("Bilingual style should reference both name:ar and name:en or name", textField.contains("ar") && (textField.contains("en") || textField.contains("latin")))
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 2: Routing & Smart Recovery
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar2_alternativeRoutePolicy_applesToApplesDeltaAndActiveTrunkTapRejection() {
        val origin = GeoPoint(25.2800, 51.5300)
        val activePts = northPolyline(count = 40, stepMeters = 50.0, origin = origin)
        // Alt shares first 10 points (500m), then diverges east
        val altPts = buildList {
            for (i in 0..10) add(activePts[i])
            for (i in 11 until 40) add(GeoMath.projectPoint(activePts[i], 90.0, (i - 10) * 35.0))
        }
        val active = sampleRoute(activePts, emptyList(), lengthMeters = 2000, durationSec = 200)
        val slowerAlt = sampleRoute(altPts, emptyList(), lengthMeters = 2400, durationSec = 300)

        // Mid-trip at 500m along route (150s remaining on active, ~225s remaining on alt):
        // delta MUST be positive (slower), NEVER inverted negative
        val delta = AlternativeRoutePolicy.computeAltDeltaSeconds(
            alt = slowerAlt,
            activeRemainingSeconds = 150,
            snappedLocation = activePts[10],
            isNavigating = true
        )
        assertTrue("Slower mid-trip alternative must have positive deltaSeconds, got $delta", delta > 0)

        // Tapping on shared trunk must be rejected when activeRoute is passed
        val trunkTap = activePts[5]
        val rejected = AlternativeRoutePolicy.findTappedAlternativeIndex(
            tapPoint = trunkTap,
            alternatives = listOf(active, slowerAlt),
            selectedIndex = 0,
            maxDistanceMeters = 80.0,
            activeRoute = active
        )
        assertEquals(-1, rejected)

        // Tapping on genuine divergent alt segment must succeed
        val divergentTap = altPts[25]
        val accepted = AlternativeRoutePolicy.findTappedAlternativeIndex(
            tapPoint = divergentTap,
            alternatives = listOf(active, slowerAlt),
            selectedIndex = 0,
            maxDistanceMeters = 80.0,
            activeRoute = active
        )
        assertEquals(1, accepted)
    }

    @Test
    fun pillar2_geoMathSnap_boundaryClampFallbackAndRelaxedForwardPenalty() {
        val pts = northPolyline(count = 30, stepMeters = 50.0)
        val geom = GeoMath.precomputeRoute(pts)

        // Simulate recovery after GPS gap: point is way ahead of stale hintSegmentIndex=0
        val farAhead = pts[20]
        val snap = GeoMath.snapToPolylineBearingAware(
            point = farAhead,
            geom = geom,
            hintSegmentIndex = 0,
            bearingDeg = 0f,
            hasValidBearing = true,
            maxForwardWindowMeters = 260.0,
            hintAlongMeters = 0.0,
            speedMps = 20f,
            relaxForwardPenalty = true
        )
        assertTrue(
            "Relaxed forward penalty / boundary fallback should snap near idx 20, got ${snap.segmentIndex}",
            snap.segmentIndex in 18..21
        )
        assertTrue("Distance off route should be near zero, got ${snap.distanceOffRouteMeters}", snap.distanceOffRouteMeters < 5.0)
    }

    @Test
    fun pillar2_navigationEngine_destinationSidePrefersHintAndTextFallback() {
        val pts = northPolyline(count = 10, stepMeters = 50.0)
        val dest = pts.last()

        val hintLeftStep = NavStep(
            point = dest,
            routeOffsetMeters = 450,
            maneuver = ManeuverKind.ARRIVE,
            instruction = "Arrive",
            routeOffsetSeconds = 30,
            arrivalSideHint = DestinationSide.LEFT
        )
        assertEquals(
            DestinationSide.LEFT,
            NavigationEngine.computeDestinationSide(pts, dest, finalStep = hintLeftStep)
        )

        val textRightStep = NavStep(
            point = dest,
            routeOffsetMeters = 450,
            maneuver = ManeuverKind.ARRIVE,
            instruction = "Destination will be on the right",
            routeOffsetSeconds = 30,
            arrivalSideHint = null
        )
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(pts, dest, finalStep = textRightStep)
        )
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 3: Voice Guidance & Smart Alerts
    // ═════════════════════════════════════════════════════════════════════════

    private class FakeTtsBackend : VoiceGuidance.TtsBackend {
        val speakCalls = mutableListOf<Triple<String, Int, String>>()
        val silenceCalls = mutableListOf<Triple<Long, Int, String>>()
        var listener: UtteranceProgressListener? = null
        var speaking = false
        override fun setAudioAttributes(attrs: android.media.AudioAttributes) {}
        override fun setLanguage(locale: Locale): Int = TextToSpeech.LANG_AVAILABLE
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) { this.listener = listener }
        override fun isSpeaking(): Boolean = speaking
        override fun playSilentUtterance(durationInMs: Long, queueMode: Int, utteranceId: String): Int {
            silenceCalls.add(Triple(durationInMs, queueMode, utteranceId))
            return TextToSpeech.SUCCESS
        }
        override fun speak(text: CharSequence, queueMode: Int, utteranceId: String): Int {
            speakCalls.add(Triple(text.toString(), queueMode, utteranceId))
            speaking = true
            return TextToSpeech.SUCCESS
        }
        override fun stop(): Int { speaking = false; return TextToSpeech.SUCCESS }
        override fun shutdown() {}
        override fun maxSpeechInputLength(): Int = 4000
    }

    private class FakeFocusBackend : VoiceGuidance.AudioFocusBackend {
        var requests = 0
        var abandons = 0
        override fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Int {
            requests++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        override fun abandonFocus() { abandons++ }
    }

    private class FakeWatchdog : VoiceGuidance.WatchdogScheduler {
        val entries = mutableListOf<Pair<Long, Runnable>>()
        val cancelled = mutableSetOf<Runnable>()
        override fun schedule(delayMs: Long, action: Runnable): Runnable {
            entries.add(delayMs to action)
            return action
        }
        override fun cancel(token: Runnable) { cancelled.add(token) }
    }

    @Test
    fun pillar3_voiceGuidance_tailReleaseDuplicateSuppressionAndSideCueDedup() {
        val tts = FakeTtsBackend()
        val focus = FakeFocusBackend()
        val watchdog = FakeWatchdog()
        val vg = VoiceGuidance(tts, focus, watchdog)
        vg.onInit(TextToSpeech.SUCCESS)

        // Constants
        assertEquals(350L, VoiceGuidance.BT_TAIL_RELEASE_MS)
        assertEquals(2, VoiceGuidance.MAX_QUEUED_NORMAL_EXTRAS)

        // Speak first prompt -> done -> focus release deferred by 350ms
        vg.speak("Turn right in 200 meters", isArabic = false, priority = VoiceGuidance.Priority.NORMAL)
        val firstId = tts.speakCalls.last().third
        tts.listener?.onDone(firstId)
        assertEquals(0, focus.abandons)
        val pendingRelease = watchdog.entries.lastOrNull { it.first == VoiceGuidance.BT_TAIL_RELEASE_MS }
        assertNotNull("Expected 350ms deferred AudioFocus release", pendingRelease)

        // Next speak cancels the deferred release
        vg.speak("Camera ahead", isArabic = false, priority = VoiceGuidance.Priority.HIGH)
        assertTrue("Deferred AudioFocus release should be cancelled by next speak()", pendingRelease!!.second in watchdog.cancelled)

        // stop() abandons focus synchronously
        vg.stop()
        assertEquals(1, focus.abandons)

        // Side cue dedup (EN & AR)
        assertEquals(
            "Arrive at your destination, on the right",
            VoiceGuidance.appendArrivalSideCue("Arrive at your destination, on the right", "on your right", isArabic = false)
        )
        assertEquals(
            "لقد وصلت إلى وجهتك على اليمين",
            VoiceGuidance.appendArrivalSideCue("لقد وصلت إلى وجهتك على اليمين", "على يمينك", isArabic = true)
        )
        assertTrue(
            VoiceGuidance.appendArrivalSideCue("Arrive at Doha Mall", "on your right", isArabic = false).contains("on your right")
        )
    }

    @Test
    fun pillar3_navigationEngineSpeech_highwayCardinalRoundaboutOrdinalAndAbbreviations() {
        // Highway exits stay cardinal
        val enHwy = NavigationEngine.sanitizeForSpeech("Take exit 14", isArabic = false, isRoundabout = false)
        assertTrue("Highway exit must stay cardinal, got: $enHwy", enHwy.contains("14") && !enHwy.contains("14th"))

        val arHwy = NavigationEngine.sanitizeForSpeech("اسلك المخرج 5", isArabic = true, isRoundabout = false)
        assertTrue("Arabic highway exit must stay cardinal, got: $arHwy", arHwy.contains("5") && !arHwy.contains("الخامس"))

        // Roundabout exits become ordinal (including Arabic-Indic digits)
        val arRa = NavigationEngine.sanitizeForSpeech("خذ المخرج ٢", isArabic = true, isRoundabout = true)
        assertTrue("Arabic-Indic roundabout exit should become ordinal 'الثاني', got: $arRa", arRa.contains("الثاني"))

        val enRa = NavigationEngine.sanitizeForSpeech("Take exit 2", isArabic = false, isRoundabout = true)
        assertTrue("English roundabout exit should become ordinal '2nd exit', got: $enRa", enRa.contains("2nd exit"))

        // Arabic & English road abbreviations
        val arAbbrev = NavigationEngine.sanitizeForSpeech("D-Ring Rd R/A Int.", isArabic = true, isRoundabout = false)
        assertFalse("Arabic speech should expand R/A abbreviation, got: $arAbbrev", arAbbrev.contains("R/A"))

        val enAbbrev = NavigationEngine.sanitizeForSpeech("Salwa Rd W", isArabic = false, isRoundabout = false)
        assertTrue("English speech should expand trailing compass W -> West, got: $enAbbrev", enAbbrev.contains("West", ignoreCase = true))
    }

    @Test
    fun pillar3_mapsPrefsVoiceMode_persistsAndSyncsVoiceEnabled() {
        val prefs = MapsPrefs(baseContext)
        assertEquals(MapsPrefs.VoiceMode.ALL, prefs.voiceMode)
        assertTrue(prefs.voiceEnabled)

        prefs.voiceMode = MapsPrefs.VoiceMode.ALERTS_ONLY
        assertEquals(MapsPrefs.VoiceMode.ALERTS_ONLY, prefs.voiceMode)
        assertTrue(prefs.voiceEnabled)

        prefs.voiceMode = MapsPrefs.VoiceMode.MUTED
        assertEquals(MapsPrefs.VoiceMode.MUTED, prefs.voiceMode)
        assertFalse(prefs.voiceEnabled)

        prefs.voiceEnabled = true
        assertEquals(MapsPrefs.VoiceMode.ALL, prefs.voiceMode)
    }

    @Test
    fun pillar3_cameraAlertEngine_excludesSurveillanceFromEnforcementAlerts() {
        val route = northPolyline(count = 20, stepMeters = 50.0)
        val user = route[0]
        val survCam = CameraPin(
            id = "surv_1",
            type = CameraType.SURVEILLANCE,
            lat = route[3].lat,
            lon = route[3].lon
        )
        val result = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(survCam),
            currentPos = user,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 60f,
            routePoints = route,
            traversedPointIndex = 0
        )
        assertNull("SURVEILLANCE camera must NOT trigger enforcement alert", result)
    }

    @Test
    fun pillar3_speedBumpWarningPolicy_corridorConeHighwaySuppressionAndCooldown() {
        val route = northPolyline(count = 20, stepMeters = 50.0)
        val user = route[0]
        val bumpOnRoute = route[1] // 50m ahead on route
        val bumpFarOff = GeoMath.projectPoint(route[1], 90.0, 35.0) // 35m lateral (> 20m)

        val policy = SpeedBumpWarningPolicy()

        // Active nav: <= 20m corridor alerts, > 20m ignored
        assertNotNull(
            policy.evaluate(
                userPoint = user,
                speedKmh = 45.0,
                bearingDeg = 0f,
                hasValidBearing = true,
                bumps = listOf(bumpOnRoute),
                nowMs = 1_000L,
                enabled = true,
                routePoints = route,
                traversedPointIndex = 0,
                recordCooldown = false
            )
        )
        assertNull(
            policy.evaluate(
                userPoint = user,
                speedKmh = 45.0,
                bearingDeg = 0f,
                hasValidBearing = true,
                bumps = listOf(bumpFarOff),
                nowMs = 1_000L,
                enabled = true,
                routePoints = route,
                traversedPointIndex = 0,
                recordCooldown = false
            )
        )

        // Highway speed (> 85 km/h) suppresses speed bump alert
        assertNull(
            policy.evaluate(
                userPoint = user,
                speedKmh = 95.0,
                bearingDeg = 0f,
                hasValidBearing = true,
                bumps = listOf(bumpOnRoute),
                nowMs = 1_000L,
                enabled = true,
                routePoints = route,
                traversedPointIndex = 0,
                recordCooldown = false
            )
        )

        // recordCooldown = false allows re-evaluation until recordAnnounced is called;
        // once recorded, voice announcement is suppressed (shouldAnnounce == false).
        policy.recordAnnounced(bumpOnRoute, nowMs = 1_000L)
        val afterAnnounce = policy.evaluate(
            userPoint = user,
            speedKmh = 45.0,
            bearingDeg = 0f,
            hasValidBearing = true,
            bumps = listOf(bumpOnRoute),
            nowMs = 2_000L,
            enabled = true,
            routePoints = route,
            traversedPointIndex = 0,
            recordCooldown = false
        )
        assertNotNull("Visual bump alert should remain visible", afterAnnounce)
        assertFalse("Voice announcement must be suppressed after recordAnnounced()", afterAnnounce!!.shouldAnnounce)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 4: Pre-Drive, Driving UX, Android Auto & Insets
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar4_carClusterScreen_onGetTemplateSucceedsNormallyAndWhenRerouting() {
        val carCtx = createCarContext()
        val clusterScreen = CarClusterScreen(carCtx, app)

        val route = sampleRoute(
            northPolyline(count = 10, stepMeters = 50.0),
            listOf(
                NavStep(GeoPoint(25.2800, 51.5300), 100, ManeuverKind.TURN_RIGHT, "Turn right", street = "Corniche", routeOffsetSeconds = 10),
                NavStep(GeoPoint(25.2845, 51.5300), 500, ManeuverKind.ARRIVE, "Arrive", routeOffsetSeconds = 40)
            )
        )

        val stateField = NavigationEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(app.navEngine) as MutableStateFlow<NavState>

        // Normal navigation
        stateFlow.value = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            route = route,
            currentStepIndex = 0,
            distanceToNextStepMeters = 100,
            remainingDistanceMeters = 500,
            remainingTimeSeconds = 40
        )
        val normalTpl = clusterScreen.onGetTemplate()
        assertTrue(normalTpl is NavigationTemplate)

        // Rerouting state must NOT throw IllegalStateException
        stateFlow.value = stateFlow.value.copy(isRerouting = true)
        val rerouteTpl = clusterScreen.onGetTemplate()
        assertTrue(rerouteTpl is NavigationTemplate)
    }

    @Test
    fun pillar4_buildRoutingInfo_transientOffRouteStaysVisibleWhileReroutingShowsLoading() {
        val route = sampleRoute(
            northPolyline(count = 10, stepMeters = 50.0),
            listOf(
                NavStep(GeoPoint(25.2800, 51.5300), 100, ManeuverKind.TURN_RIGHT, "Turn right", street = "Corniche", routeOffsetSeconds = 10),
                NavStep(GeoPoint(25.2845, 51.5300), 500, ManeuverKind.ARRIVE, "Arrive", routeOffsetSeconds = 40)
            )
        )
        val transientOffRoute = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            route = route,
            currentStepIndex = 0,
            distanceToNextStepMeters = 100,
            isOffRoute = true,
            isRerouting = false,
            isCalculatingRoute = false
        )
        val transientInfo: RoutingInfo = CarNavigationScreen.buildRoutingInfo(transientOffRoute, "Navigating")
        assertFalse("Transient off-route without rerouting must NOT blank to loading", transientInfo.isLoading)

        val reroutingInfo = CarNavigationScreen.buildRoutingInfo(transientOffRoute.copy(isRerouting = true), "Navigating")
        assertTrue("Active rerouting must show loading RoutingInfo", reroutingInfo.isLoading)

        val calcInfo = CarNavigationScreen.buildRoutingInfo(transientOffRoute.copy(isCalculatingRoute = true), "Navigating")
        assertTrue("Calculating route must show loading RoutingInfo", calcInfo.isLoading)
    }

    @Test
    fun pillar4_navAlertPriorityQueue_cameraOutranksFasterRoute() {
        val slot = NavAlertPriorityQueue.selectActiveSlot(
            hasCamera = true,
            hasFasterRoute = true
        )
        assertEquals(NavAlertPriorityQueue.AlertSlot.CAMERA, slot)
    }

    @Test
    fun pillar4_carTemplateDeduplicatorKey_distinctForAllNewV263Fields() {
        val base = CarTemplateDeduplicator.Key(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            stepIndex = 0,
            stepDistBucket = 100,
            remDistBucket = 500,
            remMinBucket = 5,
            trafficDelayMin = 0,
            isRerouting = false,
            voiceMuted = false,
            showTraffic = true,
            isSimulating = false,
            fasterRouteSavedSec = null,
            upcomingReportId = null,
            upcomingReportKind = null,
            upcomingReportDistBucket = null,
            upcomingIncidentId = null
        )
        assertNotEquals(base, base.copy(lanesSignature = "R|S"))
        assertNotEquals(base, base.copy(arrivalSideCue = "on your right"))
        assertNotEquals(base, base.copy(alternativesCount = 2))
        assertNotEquals(base, base.copy(currentStepExitKey = "14"))
        assertNotEquals(base, base.copy(voiceMode = MapsPrefs.VoiceMode.ALERTS_ONLY))
        assertNotEquals(base, base.copy(isCalculatingRoute = true))
    }

    @Test
    fun pillar4_navHudTransitionHelper_stableNavTopHeightPreventsPaddingChurn() {
        val padA = NavHudTransitionHelper.computeMapPadding(
            mode = NavMode.NAVIGATING,
            topOverlayHeight = 240,
            bottomOverlayHeight = 180,
            rootHeight = 2000,
            mapHeight = 2000,
            sheetTop = 2000,
            navBarBottomInset = 60,
            dp96 = 288,
            stableNavTopHeight = 320
        )
        val padB = NavHudTransitionHelper.computeMapPadding(
            mode = NavMode.NAVIGATING,
            topOverlayHeight = 410,
            bottomOverlayHeight = 180,
            rootHeight = 2000,
            mapHeight = 2000,
            sheetTop = 2000,
            navBarBottomInset = 60,
            dp96 = 288,
            stableNavTopHeight = 320
        )
        val expectedTop = 320 + (2000 * 0.30f).toInt()
        assertEquals("Active nav top padding must use stableNavTopHeight + lookAhead offset", expectedTop, padA[1])
        assertEquals("Live topOverlayHeight fluctuation must not shift active nav top padding", padA[1], padB[1])
    }
}
