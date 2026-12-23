package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.CarColor
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.model.constraints.CarTextConstraints
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarIconCache
import com.sahl.maps.car.CarMapSurfaceRenderer
import com.sahl.maps.car.CarNavModelMapper
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.SpeedLimitSection
import com.sahl.maps.data.TomTomClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoadTestFixesV231Test {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun setUp() {
        CarIconCache.clear()
        baseContext = RuntimeEnvironment.getApplication()
        File(baseContext.filesDir, "cameras_custom_pins.json").delete()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        CarIconCache.clear()
        File(baseContext.filesDir, "cameras_custom_pins.json").delete()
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

    private fun createCarContext(apiLevel: Int = 7, locale: Locale = Locale.ENGLISH): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        val cfg = Configuration(baseContext.resources.configuration).apply {
            setLocale(locale)
        }
        val localizedCtx = baseContext.createConfigurationContext(cfg)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, localizedCtx)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    // -------------------------------------------------------------------------
    // 1. Seamless Fork Anchor for Alternative Routes (Zero Visual Gap)
    // -------------------------------------------------------------------------

    @Test
    fun clipAltRouteFromFork_prependsExactPrimaryDivergenceAnchorWithZeroGap() {
        // Straight north active expressway (~111m per vertex)
        val active = (0..30).map { i -> GeoPoint(25.2000 + i * 0.001, 51.5000) }
        // Alt shares 0..8, then diverges sharply east at idx 9..12 and runs parallel north
        val alt = buildList {
            for (i in 0..8) add(GeoPoint(25.2000 + i * 0.001, 51.5000))
            for (j in 1..4) add(GeoPoint(25.2080 + j * 0.001, 51.5000 + j * 0.0009))
            for (k in 13..30) add(GeoPoint(25.2000 + k * 0.001, 51.5036))
        }

        val clipped = AlternativeRoutePolicy.clipAltRouteFromFork(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = 2
        )
        assertNotNull(clipped)
        val vertex0 = clipped!!.points.first()
        val gapMeters = GeoMath.distanceToPolylineMeters(vertex0, active)
        assertTrue("Vertex 0 must sit directly on active route (0m gap), got ${gapMeters}m", gapMeters < 0.5)
        assertEquals(active[8].lat, vertex0.lat, 1e-6)
        assertEquals(active[8].lon, vertex0.lon, 1e-6)
        assertEquals(vertex0, clipped.forkPoint)
        assertEquals(alt.last(), clipped.points.last())
    }

    @Test
    fun clipAltRouteFromFork_gradualOffRampAnchorsDirectlyOnPrimaryRoute() {
        // Dense 25m vertices north along G-Ring
        val base = GeoPoint(25.2200, 51.5100)
        val active = (0..40).map { i -> GeoMath.projectPoint(base, 0.0, i * 25.0) }
        // Gradual off-ramp peeling east: 0m at idx 10, 6m at 11, 16m at 12, 32m at 13, 60m at 14..
        val alt = (0..40).map { i ->
            val eastOffset = when {
                i <= 10 -> 0.0
                i == 11 -> 6.0
                i == 12 -> 16.0
                i == 13 -> 32.0
                else -> 32.0 + (i - 13) * 18.0
            }
            val northPt = GeoMath.projectPoint(base, 0.0, i * 25.0)
            if (eastOffset > 0.0) GeoMath.projectPoint(northPt, 90.0, eastOffset) else northPt
        }

        val clipped = AlternativeRoutePolicy.clipAltRouteFromFork(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = 4
        )
        assertNotNull(clipped)
        val vertex0 = clipped!!.points.first()
        val gapMeters = GeoMath.distanceToPolylineMeters(vertex0, active)
        assertTrue("Gradual ramp vertex 0 must touch active route with zero gap, got ${gapMeters}m", gapMeters < 0.5)
        // Must preserve intermediate ramp points so line curves smoothly out of the expressway
        assertTrue("Expected ramp vertices preserved after anchor", clipped.points.size >= 30)
        // Shared trunk behind idx 10 must be omitted
        assertTrue(vertex0.lat >= active[9].lat)
    }

    // -------------------------------------------------------------------------
    // 2. Accurate Highway Speed Limits (G-Ring 120 vs Stale 100 / Service Roads)
    // -------------------------------------------------------------------------

    @Test
    fun highwaySpeedLimitMatching_prefersMotorwayAndHeadingAlignedCandidates() {
        val candidates = listOf(
            // Closer parallel service road (8m away, 60 km/h)
            RoadSpeedCandidate(60, RoadClass.SERVICE_OR_RAMP, distanceMeters = 8.0, wayBearingDeg = 90f),
            // Opposite carriageway (10m away, 100 km/h)
            RoadSpeedCandidate(100, RoadClass.MOTORWAY, distanceMeters = 10.0, wayBearingDeg = 270f),
            // Cross-street overpass (5m away, 80 km/h)
            RoadSpeedCandidate(80, RoadClass.PRIMARY, distanceMeters = 5.0, wayBearingDeg = 0f),
            // True G-Ring expressway (18m away, aligned eastbound, 120 km/h)
            RoadSpeedCandidate(120, RoadClass.MOTORWAY, distanceMeters = 18.0, wayBearingDeg = 92f)
        )

        val picked = SpeedHudPolicy.selectBestRoadSpeedLimit(
            candidates = candidates,
            vehicleSpeedKmh = 115,
            vehicleBearingDeg = 90f,
            hasValidBearing = true
        )
        assertNotNull(picked)
        assertEquals(120, picked!!.speedLimitKmh)
        assertEquals(RoadClass.MOTORWAY, picked.roadClass)
    }

    @Test
    fun resolveEffectiveSpeedLimit_preventsStaleOsmOrServiceRoadOverrideAndHonorsMotorwayCamera() {
        // 1. Approaching same-heading 120 km/h motorway camera upgrades stale 100 km/h limit on G-Ring
        val cam120 = CameraPin("c_gring", CameraType.SPEED, 25.21, 51.52, bearingDeg = 90f, label = "120 km/h")
        val alignedCamLimit = SpeedHudPolicy.extractAlignedCameraSpeedLimit(
            camera = cam120,
            distanceMeters = 400,
            vehicleBearingDeg = 92f,
            hasValidBearing = true
        )
        assertEquals(120, alignedCamLimit)

        val upgraded = SpeedHudPolicy.resolveEffectiveSpeedLimit(
            tomtomRouteLimitKmh = 100,
            approachingCameraLimitKmh = alignedCamLimit,
            osmMaxSpeedKmh = 100,
            currentSpeedKmh = 114,
            previousLimitKmh = 100
        )
        assertEquals(120, upgraded)

        // 2. Opposite-heading camera must NOT be used
        val oppositeCam = CameraPin("c_opp", CameraType.SPEED, 25.21, 51.52, bearingDeg = 270f, label = "80 km/h")
        assertNull(
            SpeedHudPolicy.extractAlignedCameraSpeedLimit(
                camera = oppositeCam,
                distanceMeters = 300,
                vehicleBearingDeg = 90f,
                hasValidBearing = true
            )
        )

        // 3. TomTom 120 route limit is never overridden by stale OSM 100 or adjacent 60 service road
        val kept120 = SpeedHudPolicy.resolveEffectiveSpeedLimit(
            tomtomRouteLimitKmh = 120,
            approachingCameraLimitKmh = null,
            reverseGeocodeLimitKmh = 60,
            reverseGeocodeRoadClass = RoadClass.SERVICE_OR_RAMP,
            osmMaxSpeedKmh = 100,
            osmRoadClass = RoadClass.MOTORWAY,
            currentSpeedKmh = 115,
            previousLimitKmh = 120
        )
        assertEquals(120, kept120)

        // 4. Reverse geocode returning adjacent service road (60 km/h) while cruising 110 on expressway
        //    must NOT downgrade previously established 120 km/h expressway limit
        val protectedExpressway = SpeedHudPolicy.resolveEffectiveSpeedLimit(
            tomtomRouteLimitKmh = null,
            approachingCameraLimitKmh = null,
            reverseGeocodeLimitKmh = 60,
            reverseGeocodeRoadClass = RoadClass.SERVICE_OR_RAMP,
            currentSpeedKmh = 110,
            previousLimitKmh = 120
        )
        assertEquals(120, protectedExpressway)

        // 5. TomTom Reverse Geocode URL includes heading & returnRoadUse, and parser prefers LimitedAccess at highway speed
        val url = TomTomClient.buildReverseGeocodeUrl(25.21, 51.52, "en-US", "testKey", headingDeg = 95)
        assertTrue(url.contains("returnSpeedLimit=true"))
        assertTrue(url.contains("returnRoadUse=true"))
        assertTrue(url.contains("heading=95"))

        val multiAddrJson = """
            {
              "addresses": [
                {
                  "address": { "streetName": "Service Rd", "speedLimit": "60.00KPH", "countryCode": "QA" },
                  "roadUse": ["Ramp", "LocalStreet"]
                },
                {
                  "address": { "streetName": "G Ring Road", "speedLimit": "120.00KPH", "countryCode": "QA" },
                  "roadUse": ["LimitedAccess"]
                }
              ]
            }
        """.trimIndent()
        val parsedHighway = TomTomClient.parseReverseGeocodeDetails(multiAddrJson, 25.21, 51.52, vehicleSpeedKmh = 112)
        assertEquals(120, parsedHighway.speedLimitKmh)
        assertEquals(RoadClass.MOTORWAY, parsedHighway.roadClass)
    }

    // -------------------------------------------------------------------------
    // 3. Live Camera Alert Distance Countdown Stepping & Post-Pass Dismissal
    // -------------------------------------------------------------------------

    @Test
    fun cameraCountdownStepping_rounds50mAbove200And10mBelow200() {
        assertEquals(500, CameraAlertEngine.stepDistanceMeters(512))
        assertEquals(500, CameraAlertEngine.stepDistanceMeters(480))
        assertEquals(450, CameraAlertEngine.stepDistanceMeters(462))
        assertEquals(400, CameraAlertEngine.stepDistanceMeters(410))
        assertEquals(250, CameraAlertEngine.stepDistanceMeters(240))
        assertEquals(200, CameraAlertEngine.stepDistanceMeters(210))
        assertEquals(200, CameraAlertEngine.stepDistanceMeters(200))
        assertEquals(190, CameraAlertEngine.stepDistanceMeters(194))
        assertEquals(150, CameraAlertEngine.stepDistanceMeters(153))
        assertEquals(100, CameraAlertEngine.stepDistanceMeters(102))
        assertEquals(50, CameraAlertEngine.stepDistanceMeters(54))
        assertEquals(20, CameraAlertEngine.stepDistanceMeters(18))
        assertEquals(10, CameraAlertEngine.stepDistanceMeters(12))
        assertEquals(6, CameraAlertEngine.stepDistanceMeters(6))
    }

    @Test
    fun liveCameraCountdown_updatesEveryGpsTickAndClearsCleanlyOncePassed() {
        val base = GeoPoint(25.2000, 51.5000)
        // Straight 1.2 km north expressway route
        val routePoints = (0..12).map { i -> GeoMath.projectPoint(base, 0.0, i * 100.0) }
        val camPos = GeoMath.projectPoint(base, 0.0, 600.0)
        val savedCam = app.cameraStore.saveCustomCamera(
            type = CameraType.SPEED,
            point = camPos,
            bearingDeg = 0f,
            label = "120 km/h"
        )
        // Inject a fresh route with stale 100 km/h speed limit to test BOTH live countdown AND 120 upgrade
        val route = RoutePlan(
            destination = PlaceResult("dest", "Doha Express", "", routePoints.last()),
            points = routePoints,
            steps = listOf(
                NavStep(routePoints.first(), 0, ManeuverKind.STRAIGHT, "Continue on G-Ring Rd"),
                NavStep(routePoints.last(), 1200, ManeuverKind.ARRIVE, "Arrive")
            ),
            trafficSections = emptyList(),
            lengthMeters = 1200,
            travelTimeSeconds = 40,
            trafficDelaySeconds = 0,
            speedLimitSections = listOf(SpeedLimitSection(0, routePoints.lastIndex, 100))
        )

        val applyMethod = NavigationEngine::class.java.getDeclaredMethod(
            "applySelectedRoute",
            List::class.java,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            List::class.java,
            com.sahl.maps.data.TravelMode::class.java,
            Boolean::class.javaPrimitiveType,
            GeoPoint::class.java
        ).apply { isAccessible = true }
        applyMethod.invoke(app.navEngine, listOf(route), 0, true, emptyList<PlaceResult>(), com.sahl.maps.data.TravelMode.CAR, false, null)

        val speedMps = 110f / 3.6f // 110 km/h -> 600m lead distance
        val observedStepped = mutableListOf<Int>()
        val approachOffsetsM = listOf(100.0, 160.0, 220.0, 410.0, 470.0, 530.0, 575.0)
        approachOffsetsM.forEachIndexed { idx, alongM ->
            val pos = GeoMath.projectPoint(base, 0.0, alongM)
            app.navEngine.onLocationUpdate(
                point = pos,
                bearingDeg = 0f,
                speedMps = speedMps,
                accuracyMeters = 6f,
                fromSimulation = false,
                hasBearing = true,
                fixElapsedNanos = (idx + 1) * 1_000_000_000L
            )
            val st = app.navEngine.state.value
            assertNotNull("Camera should be visible at along=${alongM}m", st.upcomingCamera)
            assertEquals(savedCam.id, st.upcomingCamera!!.id)
            assertNotNull(st.distanceToUpcomingCameraMeters)
            observedStepped.add(CameraAlertEngine.stepDistanceMeters(st.distanceToUpcomingCameraMeters!!))
            // Motorway 120 km/h camera must also upgrade stale 100 limit to 120!
            assertEquals(120, st.currentSpeedLimitKmh)
        }

        // Stepped countdown must strictly decrease as vehicle approaches (e.g. 500 -> 450 -> 400 -> 190 -> 130 -> 70 -> 30)
        assertTrue("Expected countdown to start >= 450m, got $observedStepped", observedStepped.first() >= 450)
        assertTrue("Expected countdown to reach <= 40m near camera, got $observedStepped", observedStepped.last() <= 40)
        assertTrue("Countdown must be monotonically non-increasing: $observedStepped",
            observedStepped.zipWithNext().all { (a, b) -> b <= a })
        assertTrue("Countdown must step through distinct values, got $observedStepped",
            observedStepped.distinct().size >= 5)

        // Pass the camera (640m along route, 40m past camera) -> must dismiss cleanly!
        val passedPos = GeoMath.projectPoint(base, 0.0, 640.0)
        app.navEngine.onLocationUpdate(
            point = passedPos,
            bearingDeg = 0f,
            speedMps = speedMps,
            accuracyMeters = 6f,
            fromSimulation = false,
            hasBearing = true,
            fixElapsedNanos = 20_000_000_000L
        )
        assertNull("Camera alert must clear cleanly once passed", app.navEngine.state.value.upcomingCamera)
        assertNull("Camera distance must clear cleanly once passed", app.navEngine.state.value.distanceToUpcomingCameraMeters)
    }

    @Test
    fun carCameraCountdownThrottle_updatesPerStepAtMostOncePerSecondAndClearsImmediately() {
        val sig500 = CarNavigationScreen.cameraAlertSignature("cam_1", 500)
        // First appearance: immediate
        assertTrue(
            CarNavigationScreen.shouldUpdateCameraAlert("cam_1", 500, null, null, nowElapsedMs = 1_000L, lastUpdateElapsedMs = 0L)
        )
        // Same stepped distance: skip
        assertFalse(
            CarNavigationScreen.shouldUpdateCameraAlert("cam_1", 500, sig500, "cam_1", nowElapsedMs = 2_500L, lastUpdateElapsedMs = 1_000L)
        )
        // New stepped distance (450m) within < 1s: throttled
        assertFalse(
            CarNavigationScreen.shouldUpdateCameraAlert("cam_1", 450, sig500, "cam_1", nowElapsedMs = 1_500L, lastUpdateElapsedMs = 1_000L)
        )
        // New stepped distance (450m) after >= 1s: allowed!
        assertTrue(
            CarNavigationScreen.shouldUpdateCameraAlert("cam_1", 450, sig500, "cam_1", nowElapsedMs = 2_000L, lastUpdateElapsedMs = 1_000L)
        )
        // Template invalidation throttle: immediate on appear/clear, >= 1s between live steps
        assertTrue(CarNavigationScreen.shouldInvalidateForCameraCountdown(null, 500, 1_000L, 0L))
        assertFalse(CarNavigationScreen.shouldInvalidateForCameraCountdown(500, 450, 1_400L, 1_000L))
        assertTrue(CarNavigationScreen.shouldInvalidateForCameraCountdown(500, 450, 2_000L, 1_000L))
        assertTrue(CarNavigationScreen.shouldInvalidateForCameraCountdown(50, null, 2_100L, 2_000L))
    }

    // -------------------------------------------------------------------------
    // 4. Prominent Highway Exit Number Extraction (Google EN/AR + TomTom)
    // -------------------------------------------------------------------------

    @Test
    fun highwayExitExtraction_parsesEnglishArabicAndTomTomFieldsWithoutRoundaboutConfusion() {
        // English Google instructions
        assertEquals("14", HighwayExitHelper.extractFromInstruction("Take exit 14 onto G-Ring Rd", ManeuverKind.EXIT_RIGHT))
        assertEquals("14B", HighwayExitHelper.extractFromInstruction("Exit 14B toward Al Wakra", ManeuverKind.EXIT_RIGHT))
        assertEquals("7A", HighwayExitHelper.extractFromInstruction("Keep right to take exit 7a", ManeuverKind.SLIGHT_RIGHT))

        // Arabic Google instructions (Western & Arabic-Indic digits)
        assertEquals("14", HighwayExitHelper.extractFromInstruction("اسلك مخرج 14 نحو الوكرة", ManeuverKind.EXIT_RIGHT))
        assertEquals("14", HighwayExitHelper.extractFromInstruction("خذ المخرج 14 إلى الطريق الدائري السابع", ManeuverKind.EXIT_RIGHT))
        assertEquals("14B", HighwayExitHelper.extractFromInstruction("المخرج ١٤B نحو المطار", ManeuverKind.EXIT_LEFT))

        // Must NOT confuse roundabout exits with highway exit badges
        assertEquals("", HighwayExitHelper.extractFromInstruction("At the roundabout, take the 2nd exit", ManeuverKind.ROUNDABOUT))
        assertEquals("", HighwayExitHelper.extractFromInstruction("At the roundabout take exit 3", ManeuverKind.STRAIGHT))
        assertEquals("", HighwayExitHelper.extractFromInstruction("عند الدوار، خذ المخرج الثاني", ManeuverKind.ROUNDABOUT))
        assertEquals("", HighwayExitHelper.extractFromInstruction("عند الدوار اسلك المخرج 2", ManeuverKind.STRAIGHT))

        // Formatting
        assertEquals("EXIT 14B", HighwayExitHelper.formatPhoneBadge("14b", isArabic = false))
        assertEquals("مخرج 14B", HighwayExitHelper.formatPhoneBadge("14b", isArabic = true))
        assertEquals("Exit 14", HighwayExitHelper.formatCarCue("14", isArabic = false))
        assertEquals("مخرج 14", HighwayExitHelper.formatCarCue("14", isArabic = true))

        // Google Routes API v2 JSON parsing
        val googleJson = """
            {
              "routes": [
                {
                  "distanceMeters": 5000,
                  "duration": "300s",
                  "staticDuration": "300s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "legs": [
                    {
                      "steps": [
                        {
                          "distanceMeters": 2500,
                          "staticDuration": "120s",
                          "navigationInstruction": {
                            "maneuver": "OFF_RAMP_RIGHT",
                            "instructions": "Take <b>exit 14B</b> toward Hamad Airport"
                          },
                          "startLocation": { "latLng": { "latitude": 25.22, "longitude": 51.51 } }
                        },
                        {
                          "distanceMeters": 2500,
                          "staticDuration": "180s",
                          "navigationInstruction": {
                            "maneuver": "OFF_RAMP_LEFT",
                            "instructions": "اسلك المخرج 14 نحو الوكرة"
                          },
                          "startLocation": { "latLng": { "latitude": 25.24, "longitude": 51.52 } }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dest = PlaceResult("d1", "Airport", "", GeoPoint(25.26, 51.55))
        val googleRoutes = GoogleRoutesClient.parseRoutesResponse(googleJson, dest)
        assertEquals("14B", googleRoutes.first().steps[0].exitNumber)
        assertEquals("14", googleRoutes.first().steps[1].exitNumber)

        // TomTom Routing API JSON parsing (explicit exitNumber + signpostText fallback)
        val tomtomJson = """
            {
              "routes": [
                {
                  "summary": { "lengthInMeters": 4000, "travelTimeInSeconds": 240, "trafficDelayInSeconds": 0 },
                  "legs": [
                    {
                      "points": [
                        { "latitude": 25.20, "longitude": 51.50 },
                        { "latitude": 25.24, "longitude": 51.52 }
                      ]
                    }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "routeOffsetInMeters": 500,
                        "point": { "latitude": 25.21, "longitude": 51.505 },
                        "maneuver": "MOTORWAY_EXIT_RIGHT",
                        "message": "Take the exit toward Lusail",
                        "street": "G-Ring Road",
                        "exitNumber": "14B",
                        "signpostText": "Lusail / Pearl",
                        "roadNumbers": ["G-Ring"]
                      },
                      {
                        "routeOffsetInMeters": 2000,
                        "point": { "latitude": 25.23, "longitude": 51.515 },
                        "maneuver": "MOTORWAY_EXIT_RIGHT",
                        "message": "Take the exit right",
                        "signpostText": "Exit 22 Al Khor",
                        "roadNumbers": ["22"]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val tomtomRoute = TomTomClient.parseRouteResponse(tomtomJson, dest)
        assertEquals("14B", tomtomRoute.steps[0].exitNumber)
        assertEquals("22", tomtomRoute.steps[1].exitNumber)
    }

    // -------------------------------------------------------------------------
    // 5. Robolectric AA CarNavigationScreen onGetTemplate() with Exit Cue + Live Camera
    // -------------------------------------------------------------------------

    @Test
    fun robolectricCarNavigationScreen_rendersExitCueAndLiveCameraCountdownWithZeroErrors() {
        val p0 = GeoPoint(25.2200, 51.5100)
        val p1 = GeoPoint(25.2600, 51.5400)
        val exitStepEn = NavStep(
            point = p0,
            routeOffsetMeters = 400,
            maneuver = ManeuverKind.EXIT_RIGHT,
            instruction = "Take exit 14B toward Al Wakra",
            street = "G-Ring Road",
            exitNumber = "14B",
            routeOffsetSeconds = 20
        )
        val routeEn = RoutePlan(
            destination = PlaceResult("d1", "Al Wakra", "Qatar", p1),
            points = listOf(p0, p1),
            steps = listOf(
                exitStepEn,
                NavStep(p1, 5000, ManeuverKind.ARRIVE, "Arrive at Al Wakra", routeOffsetSeconds = 300)
            ),
            trafficSections = emptyList(),
            lengthMeters = 5000,
            travelTimeSeconds = 300,
            trafficDelaySeconds = 0
        )
        val cam = CameraPin("cam_gring", CameraType.SPEED, 25.225, 51.512, bearingDeg = 45f, label = "120 km/h")

        // English Android Auto screen
        val carCtxEn = createCarContext(apiLevel = 7, locale = Locale.ENGLISH)
        val screenEn = CarNavigationScreen(carCtxEn, app, CarMapSurfaceRenderer(carCtxEn, app))
        val navState500 = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 50L,
            route = routeEn,
            alternatives = listOf(routeEn),
            currentStepIndex = 0,
            distanceToNextStepMeters = 400,
            remainingDistanceMeters = 4800,
            remainingTimeSeconds = 280,
            speedKmh = 115,
            currentSpeedLimitKmh = 120,
            upcomingCamera = cam,
            distanceToUpcomingCameraMeters = 482
        )
        screenEn.setStateForTest(navState500)
        val templateEn = screenEn.onGetTemplate() as NavigationTemplate
        ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(templateEn.actionStrip!!.actions)
        ActionsConstraints.ACTIONS_CONSTRAINTS_MAP.validateOrThrow(templateEn.mapActionStrip!!.actions)
        templateEn.actionStrip!!.actions.forEach { assertEquals(CarColor.DEFAULT, it.backgroundColor) }

        val routingInfoEn = templateEn.navigationInfo as RoutingInfo
        val stepEn = routingInfoEn.currentStep!!
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(stepEn.cue!!)
        assertTrue(stepEn.cue.toString().contains("EXIT 14B"))
        assertTrue(stepEn.cue.toString().contains("Al Wakra"))

        // Live camera alerts step cleanly from 500m -> 180m -> 50m
        val alert500 = screenEn.buildActiveAlert(navState500)!!
        assertTrue("Expected stepped 500 m in alert title, got: ${alert500.title}", alert500.title.toString().contains("500"))
        assertNotNull(Bundleable.create(alert500))

        val alert180 = screenEn.buildActiveAlert(navState500.copy(distanceToUpcomingCameraMeters = 183))!!
        assertTrue("Expected stepped 180 m in alert title, got: ${alert180.title}", alert180.title.toString().contains("180"))
        assertNotNull(Bundleable.create(alert180))

        val alert50 = screenEn.buildActiveAlert(navState500.copy(distanceToUpcomingCameraMeters = 52))!!
        assertTrue("Expected stepped 50 m in alert title, got: ${alert50.title}", alert50.title.toString().contains("50"))
        assertNotNull(Bundleable.create(alert50))

        // Arabic Android Auto screen
        val carCtxAr = createCarContext(apiLevel = 7, locale = Locale("ar"))
        val screenAr = CarNavigationScreen(carCtxAr, app, CarMapSurfaceRenderer(carCtxAr, app))
        val exitStepAr = exitStepEn.copy(instruction = "اسلك المخرج 14B نحو الوكرة")
        val routeAr = routeEn.copy(steps = listOf(exitStepAr, routeEn.steps.last()))
        screenAr.setStateForTest(navState500.copy(route = routeAr, alternatives = listOf(routeAr)))
        val templateAr = screenAr.onGetTemplate() as NavigationTemplate
        val routingInfoAr = templateAr.navigationInfo as RoutingInfo
        val stepAr = routingInfoAr.currentStep!!
        CarTextConstraints.TEXT_AND_ICON.validateOrThrow(stepAr.cue!!)
        assertTrue(stepAr.cue.toString().contains("مخرج 14B"))
        assertTrue(stepAr.cue.toString().contains("الوكرة"))

        // Direct CarNavModelMapper verification
        val carStepEn = CarNavModelMapper.buildCarStep(carCtxEn, exitStepEn)
        assertTrue(carStepEn.cue.toString().contains("EXIT 14B"))
        val carStepAr = CarNavModelMapper.buildCarStep(carCtxAr, exitStepAr)
        assertTrue(carStepAr.cue.toString().contains("مخرج 14B"))
    }
}
