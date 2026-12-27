package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.sahl.maps.R
import com.sahl.maps.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.cos

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TunnelHysteresisAndArrivalSideTest {

    private lateinit var ctx: Context
    private lateinit var prefs: MapsPrefs
    private lateinit var engine: NavigationEngine

    private val eastRouteStart = GeoPoint(25.2800, 51.5300)
    private val eastRouteEnd = GeoPoint(25.2800, 51.5600) // ~3 km east
    private val eastRoutePoints: List<GeoPoint> by lazy {
        (0..60).map { GeoPoint(25.2800, 51.5300 + it * 0.0005) }
    }

    private fun makeRoute(
        points: List<GeoPoint> = eastRoutePoints,
        destPoint: GeoPoint = points.last(),
        destName: String = "Al Meera"
    ): RoutePlan {
        val geom = GeoMath.precomputeRoute(points)
        val totalM = geom.totalLengthMeters.toInt().coerceAtLeast(100)
        return RoutePlan(
            destination = PlaceResult("dest", destName, "", destPoint),
            points = points,
            steps = listOf(
                NavStep(points.first(), 0, ManeuverKind.DEPART, "Head east"),
                NavStep(points.last(), totalM, ManeuverKind.ARRIVE, "Arrive at $destName")
            ),
            trafficSections = emptyList(),
            lengthMeters = totalM,
            travelTimeSeconds = (totalM / 15).coerceAtLeast(30),
            trafficDelaySeconds = 0
        )
    }

    private fun seedActiveRoute(route: RoutePlan, stepIndex: Int = 0) {
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>
        flow.value = flow.value.copy(
            mode = NavMode.NAVIGATING,
            routeId = 42L,
            route = route,
            currentStepIndex = stepIndex,
            remainingDistanceMeters = route.lengthMeters,
            remainingTimeSeconds = route.travelTimeSeconds,
            destinationSide = NavigationEngine.computeDestinationSide(route.points, route.destination.point),
            arrivalSideCue = null,
            isRerouting = false
        )
    }

    private fun offsetMeters(origin: GeoPoint, eastMeters: Double, northMeters: Double): GeoPoint {
        val dLat = northMeters / 111_195.0
        val dLon = eastMeters / (111_195.0 * cos(Math.toRadians(origin.lat)))
        return GeoPoint(origin.lat + dLat, origin.lon + dLon)
    }

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = MapsPrefs(ctx)
        prefs.tomtomApiKey = "test-key"
        engine = NavigationEngine(ctx, prefs, SavedPlacesStore(ctx), enableVoice = false)
    }

    // -------------------------------------------------------------------------
    // (a) Overpass / Parallel Service-Road Off-Route Hysteresis
    // -------------------------------------------------------------------------

    @Test
    fun parallelRoadHysteresis_holdsOffModerateAlignedOffsetUntilSustained() {
        // 40m off-route (25-55m) and heading aligned within 15 deg (<= 35 deg):
        // Hold off at 1 fix and 2 fixes (< 4s)
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 40.0,
                hasValidBearing = true,
                bearingDeg = 105f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 1,
                offRouteSustainedMs = 0L
            )
        )
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 40.0,
                hasValidBearing = true,
                bearingDeg = 105f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 2,
                offRouteSustainedMs = 2_500L
            )
        )
        // Still holds off at 2 fixes even at 4s; requires >= 3 fixes AND >= 4s sustained on parallel road
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 40.0,
                hasValidBearing = true,
                bearingDeg = 105f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 2,
                offRouteSustainedMs = 4_000L
            )
        )
        // Triggers once >= 3 consecutive fixes AND >= 4s sustained
        assertTrue(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 40.0,
                hasValidBearing = true,
                bearingDeg = 105f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 3,
                offRouteSustainedMs = 4_000L
            )
        )
    }

    @Test
    fun genuineTurnAway_andSevereOffRoute_reroutePromptly() {
        // Heading divergence 50 deg (> 45 deg) and distance 32m (> 28m): 0ms glitch absorbed, >= 3s sustained triggers
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 32.0,
                hasValidBearing = true,
                bearingDeg = 140f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 1,
                offRouteSustainedMs = 0L
            )
        )
        assertTrue(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 32.0,
                hasValidBearing = true,
                bearingDeg = 140f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 2,
                offRouteSustainedMs = 3_100L
            )
        )
        // Severe off-route (> 60m) even with aligned heading: 1 spike absorbed, 2nd fix after >= 3s triggers
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 65.0,
                hasValidBearing = true,
                bearingDeg = 95f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 1,
                offRouteSustainedMs = 0L
            )
        )
        assertTrue(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = 65.0,
                hasValidBearing = true,
                bearingDeg = 95f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 2,
                offRouteSustainedMs = 3_100L
            )
        )
        // Invalid/NaN inputs never trigger false reroute
        assertFalse(
            NavigationEngine.shouldTriggerOffRouteReroute(
                distOffRouteMeters = Double.NaN,
                hasValidBearing = true,
                bearingDeg = 90f,
                segBearingDeg = 90f,
                consecutiveOffRouteFixes = 5,
                offRouteSustainedMs = 10_000L
            )
        )
    }

    @Test
    fun engineIntegration_parallelServiceRoadHoldsOffThenReroutesOnThirdFix() {
        val route = makeRoute()
        seedActiveRoute(route)

        // Drive 40m north of Eastbound highway while still heading East (90 deg, aligned <= 35 deg)
        val p1 = offsetMeters(eastRoutePoints[10], eastMeters = 0.0, northMeters = 40.0)
        val p2 = offsetMeters(eastRoutePoints[11], eastMeters = 0.0, northMeters = 40.0)
        val p3 = offsetMeters(eastRoutePoints[12], eastMeters = 0.0, northMeters = 40.0)

        engine.onLocationUpdate(p1, bearingDeg = 92f, speedMps = 16f, accuracyMeters = 8f, hasBearing = true)
        assertFalse("1st parallel fix must hold off", engine.state.value.isRerouting)

        engine.onLocationUpdate(p2, bearingDeg = 93f, speedMps = 16f, accuracyMeters = 8f, hasBearing = true)
        assertFalse("2nd parallel aligned fix must hold off", engine.state.value.isRerouting)

        // Simulate >= 4s sustained on parallel service road
        NavigationEngine::class.java.getDeclaredField("offRouteSinceMs")
            .apply { isAccessible = true }
            .setLong(engine, System.currentTimeMillis() - 4_200L)
        engine.onLocationUpdate(p3, bearingDeg = 91f, speedMps = 16f, accuracyMeters = 8f, hasBearing = true)
        assertTrue("3rd consecutive parallel off-route fix after >= 4s should trigger reroute", engine.state.value.isRerouting)
    }

    @Test
    fun engineIntegration_genuineTurnAwayTriggersImmediately() {
        val route = makeRoute()
        seedActiveRoute(route)

        // Turn 60 deg north-east (bearing 30 deg vs route 90 deg -> 60 deg divergence) at 35m off-route
        val turnedPt = offsetMeters(eastRoutePoints[10], eastMeters = 0.0, northMeters = 35.0)
        // Single glitch (< 3s) is held back by v2.44 quota debounce
        engine.onLocationUpdate(turnedPt, bearingDeg = 30f, speedMps = 12f, accuracyMeters = 8f, hasBearing = true)
        assertFalse("Single-fix turn glitch must wait for >= 3s sustained confirmation", engine.state.value.isRerouting)

        // Once sustained >= 3s, genuine turn away reroutes promptly
        NavigationEngine::class.java.getDeclaredField("offRouteSinceMs")
            .apply { isAccessible = true }
            .setLong(engine, System.currentTimeMillis() - 3_200L)
        engine.onLocationUpdate(turnedPt, bearingDeg = 30f, speedMps = 12f, accuracyMeters = 8f, hasBearing = true)
        assertTrue("Sustained genuine turn away (> 45 deg, > 28m, >= 3s) should reroute", engine.state.value.isRerouting)
    }

    // -------------------------------------------------------------------------
    // (b) Gentle Tunnel Dead-Reckoning
    // -------------------------------------------------------------------------

    @Test
    fun tunnelDeadReckoning_activationThresholdsDecayAndStrict20sCap() {
        val route = makeRoute()
        val geom = GeoMath.precomputeRoute(route.points)

        // Inactive when activeRoute == null
        assertNull(
            NavigationEngine.extrapolateTunnelPosition(
                activeRoute = null,
                baseAlongMeters = 200.0,
                lastValidSpeedKmh = 72f,
                elapsedGapMs = 5_000L
            )
        )
        // Inactive when speed < 20 km/h
        assertNull(
            NavigationEngine.extrapolateTunnelPosition(
                activeRoute = route,
                geom = geom,
                baseAlongMeters = 200.0,
                lastValidSpeedKmh = 19.5f,
                elapsedGapMs = 5_000L
            )
        )
        // Inactive when GPS gap <= 2.5s
        assertNull(
            NavigationEngine.extrapolateTunnelPosition(
                activeRoute = route,
                geom = geom,
                baseAlongMeters = 200.0,
                lastValidSpeedKmh = 72f,
                elapsedGapMs = 2_500L
            )
        )

        // Active at 5s, 40s, and 90s with monotonic forward progress and gentle speed decay after 30s
        val at5s = NavigationEngine.extrapolateTunnelPosition(
            activeRoute = route,
            geom = geom,
            baseAlongMeters = 200.0,
            lastValidSpeedKmh = 72f,
            elapsedGapMs = 5_000L
        )
        val at40s = NavigationEngine.extrapolateTunnelPosition(
            activeRoute = route,
            geom = geom,
            baseAlongMeters = 200.0,
            lastValidSpeedKmh = 72f,
            elapsedGapMs = 40_000L
        )
        val at90s = NavigationEngine.extrapolateTunnelPosition(
            activeRoute = route,
            geom = geom,
            baseAlongMeters = 200.0,
            lastValidSpeedKmh = 72f,
            elapsedGapMs = 90_000L
        )
        assertNotNull(at5s)
        assertNotNull(at40s)
        assertNotNull(at90s)
        assertTrue(at5s!!.distanceAlongRouteMeters > 200.0)
        assertTrue(at40s!!.distanceAlongRouteMeters > at5s.distanceAlongRouteMeters)
        assertTrue(at90s!!.distanceAlongRouteMeters > at40s.distanceAlongRouteMeters)
        assertTrue("Speed should gently decay after 30s steady cruise", at40s.decayedSpeedKmh < at5s.decayedSpeedKmh)
        assertTrue("Speed should continue gentle decay at 90s", at90s.decayedSpeedKmh < at40s.decayedSpeedKmh)
        assertTrue("Decayed distance must be strictly less than constant speed",
            (at90s.distanceAlongRouteMeters - 200.0) < (87.5 * 20.0))

        // Strictly capped at 90s max (90_001ms returns null so it never runs away)
        assertNull(
            NavigationEngine.extrapolateTunnelPosition(
                activeRoute = route,
                geom = geom,
                baseAlongMeters = 200.0,
                lastValidSpeedKmh = 72f,
                elapsedGapMs = 90_001L
            )
        )
    }

    @Test
    fun tunnelDeadReckoning_neverFalselyTriggersArrivalNearRouteEnd() {
        val route = makeRoute()
        val geom = GeoMath.precomputeRoute(route.points)
        val nearEndAlong = geom.totalLengthMeters - 100.0

        val ext = NavigationEngine.extrapolateTunnelPosition(
            activeRoute = route,
            geom = geom,
            baseAlongMeters = nearEndAlong,
            lastValidSpeedKmh = 80f,
            elapsedGapMs = 15_000L
        )
        assertNotNull(ext)
        assertTrue(
            "Extrapolation must stop short of arrival threshold",
            ext!!.remainingDistanceMeters >= NavigationEngine.ARRIVAL_THRESHOLD_M
        )
    }

    @Test
    fun engineIntegration_tunnelDrAdvancesSmoothlyCapsAt20sAndInstantlySnapsBackToGps() {
        val route = makeRoute()
        seedActiveRoute(route)

        // Establish valid moving fix at 72 km/h (20 m/s) along route
        val entryPt = eastRoutePoints[5]
        engine.onLocationUpdate(entryPt, bearingDeg = 90f, speedMps = 20f, accuracyMeters = 6f, hasBearing = true)
        val entryDisplay = engine.state.value.displayLocation
        val fixWallMs = System.currentTimeMillis()

        // At +2.0s (<= 2.5s): must NOT activate
        assertFalse(engine.tickTunnelDeadReckoning(fixWallMs + 2_000L))
        assertEquals(entryDisplay, engine.state.value.displayLocation)

        // At +8.0s (> 2.5s): activates and smoothly advances along route without rerouting
        assertTrue(engine.tickTunnelDeadReckoning(fixWallMs + 8_000L))
        val drDisplay = engine.state.value.displayLocation
        assertTrue("DR display position should advance east along route", drDisplay.lon > entryDisplay.lon)
        assertEquals(25.2800, drDisplay.lat, 1e-4)
        assertFalse("Tunnel DR must never trigger false reroute", engine.state.value.isRerouting)

        // At +91.0s (> 90s cap): deactivates so it never runs away
        assertFalse(engine.tickTunnelDeadReckoning(fixWallMs + 91_000L))
        assertEquals(drDisplay, engine.state.value.displayLocation)

        // Re-activate at +10s then send a fresh real GPS fix behind the DR estimate -> instant snap-back!
        assertTrue(engine.tickTunnelDeadReckoning(fixWallMs + 10_000L))
        val realRecoveryPt = eastRoutePoints[6]
        engine.onLocationUpdate(realRecoveryPt, bearingDeg = 90f, speedMps = 18f, accuracyMeters = 8f, hasBearing = true)
        val recovered = engine.state.value
        assertEquals(realRecoveryPt.lat, recovered.displayLocation.lat, 1e-4)
        assertEquals(realRecoveryPt.lon, recovered.displayLocation.lon, 1e-4)
        assertFalse("Fresh GPS recovery must not trigger false reroute", recovered.isRerouting)
    }

    // -------------------------------------------------------------------------
    // (c) Last-50m Arrival Side Callout + EN/AR Strings Parity
    // -------------------------------------------------------------------------

    @Test
    fun computeDestinationSide_allCardinalDirectionsAnd4mThreshold() {
        val origin = GeoPoint(25.2850, 51.5310)

        // Driving North: East is RIGHT, West is LEFT
        val northSeg = listOf(origin, offsetMeters(origin, eastMeters = 0.0, northMeters = 100.0))
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(northSeg, offsetMeters(northSeg.last(), eastMeters = 10.0, northMeters = 0.0))
        )
        assertEquals(
            DestinationSide.LEFT,
            NavigationEngine.computeDestinationSide(northSeg, offsetMeters(northSeg.last(), eastMeters = -10.0, northMeters = 0.0))
        )
        assertEquals(
            DestinationSide.AHEAD,
            NavigationEngine.computeDestinationSide(northSeg, offsetMeters(northSeg.last(), eastMeters = 3.5, northMeters = 0.0))
        )

        // Driving East: South is RIGHT, North is LEFT
        val eastSeg = listOf(origin, offsetMeters(origin, eastMeters = 100.0, northMeters = 0.0))
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(eastSeg, offsetMeters(eastSeg.last(), eastMeters = 0.0, northMeters = -8.0))
        )
        assertEquals(
            DestinationSide.LEFT,
            NavigationEngine.computeDestinationSide(eastSeg, offsetMeters(eastSeg.last(), eastMeters = 0.0, northMeters = 8.0))
        )

        // Driving South: West is RIGHT, East is LEFT
        val southSeg = listOf(origin, offsetMeters(origin, eastMeters = 0.0, northMeters = -100.0))
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(southSeg, offsetMeters(southSeg.last(), eastMeters = -12.0, northMeters = 0.0))
        )
        assertEquals(
            DestinationSide.LEFT,
            NavigationEngine.computeDestinationSide(southSeg, offsetMeters(southSeg.last(), eastMeters = 12.0, northMeters = 0.0))
        )

        // Driving West: North is RIGHT, South is LEFT
        val westSeg = listOf(origin, offsetMeters(origin, eastMeters = -100.0, northMeters = 0.0))
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(westSeg, offsetMeters(westSeg.last(), eastMeters = 0.0, northMeters = 12.0))
        )
        assertEquals(
            DestinationSide.LEFT,
            NavigationEngine.computeDestinationSide(westSeg, offsetMeters(westSeg.last(), eastMeters = 0.0, northMeters = -12.0))
        )

        // Degenerate / duplicate trailing vertex handled cleanly
        val dupEnd = listOf(origin, northSeg.last(), northSeg.last())
        assertEquals(
            DestinationSide.RIGHT,
            NavigationEngine.computeDestinationSide(dupEnd, offsetMeters(northSeg.last(), eastMeters = 6.0, northMeters = 0.0))
        )
        assertEquals(DestinationSide.AHEAD, NavigationEngine.computeDestinationSide(listOf(origin), origin))
    }

    @Test
    fun voiceGuidance_appendArrivalSideCue_formatsEnglishAndArabicWithoutDuplication() {
        assertEquals(
            "Arrive at Al Meera, on your right",
            VoiceGuidance.appendArrivalSideCue("Arrive at Al Meera", "on your right", isArabic = false)
        )
        assertEquals(
            "Arrive at Al Meera, on your right",
            VoiceGuidance.appendArrivalSideCue("Arrive at Al Meera, on your right", "on your right", isArabic = false)
        )
        assertEquals(
            "الوصول إلى الميرة، على يسارك",
            VoiceGuidance.appendArrivalSideCue("الوصول إلى الميرة", "على يسارك", isArabic = true)
        )
        assertEquals(
            "You have arrived",
            VoiceGuidance.appendArrivalSideCue("You have arrived", null, isArabic = false)
        )
    }

    @Test
    fun engineIntegration_last80mAppendsLocalizedArrivalSideCueToBannerStep() {
        // Driving East; destination is 15m South of final point -> RIGHT side
        val destRight = offsetMeters(eastRouteEnd, eastMeters = 0.0, northMeters = -15.0)
        val route = makeRoute(points = eastRoutePoints, destPoint = destRight, destName = "Al Meera")
        seedActiveRoute(route, stepIndex = 1)

        // At ~150m before end -> too far, no arrival side cue yet
        val farPt = offsetMeters(eastRouteEnd, eastMeters = -150.0, northMeters = 0.0)
        engine.onLocationUpdate(farPt, bearingDeg = 90f, speedMps = 10f, accuracyMeters = 6f, hasBearing = true)
        assertEquals(DestinationSide.RIGHT, engine.state.value.destinationSide)
        assertNull(engine.state.value.arrivalSideCue)
        assertEquals("Arrive at Al Meera", engine.state.value.currentStep?.instruction)

        // At ~65m before end (within 60-80m callout window) -> side cue appended!
        val nearPt = offsetMeters(eastRouteEnd, eastMeters = -65.0, northMeters = 0.0)
        engine.onLocationUpdate(nearPt, bearingDeg = 90f, speedMps = 10f, accuracyMeters = 6f, hasBearing = true)
        assertEquals(DestinationSide.RIGHT, engine.state.value.destinationSide)
        assertEquals("on your right", engine.state.value.arrivalSideCue)
        assertEquals("Arrive at Al Meera, on your right", engine.state.value.currentStep?.instruction)
    }

    @Test
    fun arabicLocale_resolvesArabicArrivalSideCue() {
        val arConfig = Configuration(ctx.resources.configuration).apply {
            setLocale(Locale("ar"))
        }
        val arCtx = ctx.createConfigurationContext(arConfig)
        val arEngine = NavigationEngine(arCtx, prefs, SavedPlacesStore(ctx), enableVoice = false)

        // Driving East; destination is 15m North of final point -> LEFT side
        val destLeft = offsetMeters(eastRouteEnd, eastMeters = 0.0, northMeters = 15.0)
        val route = makeRoute(points = eastRoutePoints, destPoint = destLeft, destName = "الميرة")
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(arEngine) as MutableStateFlow<NavState>
        flow.value = flow.value.copy(
            mode = NavMode.NAVIGATING,
            routeId = 99L,
            route = route,
            currentStepIndex = 1,
            remainingDistanceMeters = route.lengthMeters
        )

        val nearPt = offsetMeters(eastRouteEnd, eastMeters = -65.0, northMeters = 0.0)
        arEngine.onLocationUpdate(nearPt, bearingDeg = 90f, speedMps = 10f, accuracyMeters = 6f, hasBearing = true)
        assertEquals(DestinationSide.LEFT, arEngine.state.value.destinationSide)
        assertEquals("على يسارك", arEngine.state.value.arrivalSideCue)
        assertTrue(arEngine.state.value.currentStep!!.instruction.endsWith("، على يسارك"))
    }

    @Test
    fun arrivalSideStrings_existInBothEnglishAndArabicWithExactCopy() {
        fun loadStrings(path: String): Map<String, String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
            val nodes = doc.getElementsByTagName("string")
            return (0 until nodes.length).associate { i ->
                val el = nodes.item(i)
                el.attributes.getNamedItem("name").nodeValue to el.textContent
            }
        }
        val en = loadStrings("src/main/res/values/strings.xml")
        val ar = loadStrings("src/main/res/values-ar/strings.xml")

        assertEquals("on your right", en["arrival_side_right"])
        assertEquals("on your left", en["arrival_side_left"])
        assertEquals("على يمينك", ar["arrival_side_right"])
        assertEquals("على يسارك", ar["arrival_side_left"])
        assertNotNull(en["arrival_side_spoken_fmt"])
        assertNotNull(ar["arrival_side_spoken_fmt"])
        assertEquals(en.keys, ar.keys)
    }
}
