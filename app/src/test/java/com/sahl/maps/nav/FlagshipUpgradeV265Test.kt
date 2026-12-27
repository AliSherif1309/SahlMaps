package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.Trip
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarClusterScreen
import com.sahl.maps.car.CarNavigationScreen
import com.sahl.maps.car.CarPlaceRowFormatter
import com.sahl.maps.car.CarReportScreen
import com.sahl.maps.car.CarRouteOptionsScreen
import com.sahl.maps.car.CarStopsScreen
import com.sahl.maps.car.SahlCarSession
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.RouteLeg
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.SavedBumpsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.TomTomClient
import com.sahl.maps.data.TripSummary
import com.sahl.maps.ui.HorizonHazePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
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
import java.lang.reflect.Method
import java.util.Locale

/**
 * Comprehensive unit test suite for Sahl Maps v2.65 (versionCode 165) 10X Flagship Upgrade:
 * - Pillar 1: Core Engine & Search
 * - Pillar 2: Map Rendering & Offline
 * - Pillar 3: Phone UX & Manifest
 * - Pillar 4: Android Auto Parity
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FlagshipUpgradeV265Test {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp

    @Before
    fun setUp() {
        baseContext = RuntimeEnvironment.getApplication()
        baseContext.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        GoogleRoutesClient.resetDailyCounter()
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
        val savedBumps = SavedBumpsStore(ctx)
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
        setField("savedBumps", savedBumps)
        setField("roadReports", roadReports)
        setField("cameraStore", cameraStore)
        setField("navEngine", navEngine)
        return sahlApp
    }

    private fun createCarContext(locale: Locale = Locale.ENGLISH): CarContext {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            val reg = androidx.lifecycle.LifecycleRegistry(this).apply {
                currentState = androidx.lifecycle.Lifecycle.State.CREATED
            }
            override val lifecycle: androidx.lifecycle.Lifecycle get() = reg
        }
        val carContext = CarContext.create(owner.lifecycle)
        val cfg = android.content.res.Configuration(baseContext.resources.configuration).apply {
            setLocale(locale)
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

    private fun northPolyline(
        count: Int = 30,
        stepMeters: Double = 100.0,
        origin: GeoPoint = GeoPoint(25.2800, 51.5300)
    ): List<GeoPoint> =
        (0 until count).map { i -> GeoMath.projectPoint(origin, 0.0, i * stepMeters) }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 1: Core Engine & Search
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar1_tomTomClient_buildRouteUrlAppendsAvoidUnpaved() {
        val origin = GeoPoint(25.2800, 51.5300)
        val dest = GeoPoint(25.3200, 51.5300)

        val urlWithAvoid = TomTomClient.buildRouteUrl(
            origin = origin,
            destination = dest,
            language = "en-US",
            apiKey = "test-key",
            avoidUnpaved = true
        )
        assertTrue(
            "Expected avoid=unpavedRoads when avoidUnpaved=true, got: $urlWithAvoid",
            urlWithAvoid.contains("&avoid=unpavedRoads")
        )

        val urlWithoutAvoid = TomTomClient.buildRouteUrl(
            origin = origin,
            destination = dest,
            language = "en-US",
            apiKey = "test-key",
            avoidUnpaved = false
        )
        assertFalse(
            "Did not expect avoid=unpavedRoads when avoidUnpaved=false, got: $urlWithoutAvoid",
            urlWithoutAvoid.contains("unpavedRoads")
        )
    }

    @Test
    fun pillar1_tomTomClient_mapsWaypointReachedToManeuverKindWaypoint() {
        assertEquals(ManeuverKind.WAYPOINT, TomTomClient.mapManeuver("WAYPOINT_REACHED"))
        assertEquals(ManeuverKind.WAYPOINT, TomTomClient.mapManeuver("WAYPOINT_LEFT"))
        assertEquals(ManeuverKind.WAYPOINT, TomTomClient.mapManeuver("WAYPOINT_RIGHT"))
        assertEquals(ManeuverKind.ARRIVE, TomTomClient.mapManeuver("ARRIVE"))
    }

    @Test
    fun pillar1_tomTomClient_rankAlongRouteCandidatesComputesDetourAndAlongRoute() {
        val route = northPolyline(count = 40, stepMeters = 100.0)
        // Directly on route ~500m ahead
        val onRoute = PlaceResult("on", "On Route Cafe", "Doha", route[5])
        // Offset 400m east at ~1200m ahead
        val offRoute = PlaceResult("off", "Detour Station", "Doha", GeoMath.projectPoint(route[12], 90.0, 400.0))
        // Far off route (> maxDetourMeters)
        val tooFar = PlaceResult("far", "Too Far Mall", "Doha", GeoMath.projectPoint(route[10], 90.0, 5000.0))

        val ranked = TomTomClient.rankAlongRouteCandidates(
            candidates = listOf(offRoute, tooFar, onRoute),
            routePoints = route,
            maxDetourMeters = 3500,
            limit = 10
        )

        assertEquals("Too far candidate must be filtered out", 2, ranked.size)
        assertEquals("On-route candidate should rank first", "on", ranked[0].id)
        assertEquals(0, ranked[0].detourMeters)
        assertEquals(0, ranked[0].detourSeconds)
        assertTrue("onRoute alongRouteMeters should be ~500m, got ${ranked[0].alongRouteMeters}", (ranked[0].alongRouteMeters ?: 0) in 480..520)

        assertEquals("off", ranked[1].id)
        assertTrue("detourMeters should be > 0, got ${ranked[1].detourMeters}", (ranked[1].detourMeters ?: 0) > 800)
        assertTrue("detourSeconds should be >= 60, got ${ranked[1].detourSeconds}", (ranked[1].detourSeconds ?: 0) >= 60)
        assertTrue("offRoute alongRouteMeters should be ~1200m, got ${ranked[1].alongRouteMeters}", (ranked[1].alongRouteMeters ?: 0) in 1180..1220)
    }

    @Test
    fun pillar1_googleRoutesClient_dailyCapCounterResetsAndIncrements() {
        GoogleRoutesClient.resetDailyCounter()
        assertEquals(0, GoogleRoutesClient.getDailyRequestCount())

        val checkMethod: Method = GoogleRoutesClient.Companion::class.java.getDeclaredMethod(
            "checkAndIncrementDailyCounter",
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }

        val first = checkMethod.invoke(GoogleRoutesClient.Companion, 2)
        val second = checkMethod.invoke(GoogleRoutesClient.Companion, 2)
        val third = checkMethod.invoke(GoogleRoutesClient.Companion, 2)

        assertEquals(1, first)
        assertEquals(2, second)
        assertNull("Third call at cap=2 should return null", third)
        assertEquals(2, GoogleRoutesClient.getDailyRequestCount())

        GoogleRoutesClient.resetDailyCounter()
        assertEquals(0, GoogleRoutesClient.getDailyRequestCount())
    }

    @Test
    fun pillar1_navigationEngine_waypointsTunnelDrAndTripSummaryFields() {
        assertTrue(
            "TUNNEL_DR_MAX_DURATION_MS must be >= 90_000L, got ${NavigationEngine.TUNNEL_DR_MAX_DURATION_MS}",
            NavigationEngine.TUNNEL_DR_MAX_DURATION_MS >= 90_000L
        )

        val summary = TripSummary(
            destinationName = "Souq Waqif",
            distanceMeters = 12_400,
            elapsedSeconds = 960,
            arrivedAtMillis = 1_700_000_000_000L,
            averageSpeedKmh = 46,
            maxSpeedKmh = 92,
            timeSavedSeconds = 180
        )
        assertEquals(46, summary.averageSpeedKmh)
        assertEquals(92, summary.maxSpeedKmh)
        assertEquals(180, summary.timeSavedSeconds)

        // Seed state with destination + 3 waypoints
        val route = RoutePlan(
            points = northPolyline(count = 10, stepMeters = 100.0),
            steps = emptyList(),
            trafficSections = emptyList(),
            lengthMeters = 900,
            travelTimeSeconds = 120,
            trafficDelaySeconds = 0,
            destination = PlaceResult("dest", "Dest", "Doha", GeoPoint(25.2900, 51.5300))
        )
        val wp1 = PlaceResult("w1", "Stop 1", "Doha", GeoPoint(25.2820, 51.5300))
        val wp2 = PlaceResult("w2", "Stop 2", "Doha", GeoPoint(25.2840, 51.5300))
        val wp3 = PlaceResult("w3", "Stop 3", "Doha", GeoPoint(25.2860, 51.5300))

        val stateField = NavigationEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(app.navEngine) as MutableStateFlow<NavState>
        stateFlow.value = NavState(
            mode = NavMode.PREVIEW,
            route = route,
            waypoints = listOf(wp1, wp2, wp3)
        )

        // reorderWaypoints(0, 2) -> [wp2, wp3, wp1]
        app.navEngine.reorderWaypoints(0, 2)
        assertEquals(listOf("w2", "w3", "w1"), app.navEngine.state.value.waypoints.map { it.id })

        // removeWaypoint(1) -> [wp2, wp1]
        app.navEngine.removeWaypoint(1)
        assertEquals(listOf("w2", "w1"), app.navEngine.state.value.waypoints.map { it.id })

        // clearWaypoints() -> []
        app.navEngine.clearWaypoints()
        assertTrue(app.navEngine.state.value.waypoints.isEmpty())
    }

    @Test
    fun pillar1_searchCoordinateHelper_transliterationAndFuzzyScore() {
        val msh = SearchCoordinateHelper.transliterateArabicToLatin("مشيرب")
        assertTrue("Expected transliteration of مشيرب to contain m/sh/r/b, got: $msh", msh.contains("msh") && msh.contains("rb"))

        assertTrue("mshereb should fuzzy-match مشيرب", SearchCoordinateHelper.fuzzyScore("mshereb", "مشيرب") > 0)
        assertTrue("souq should fuzzy-match سوق", SearchCoordinateHelper.fuzzyScore("souq", "سوق") > 0)
        assertTrue("1-2 char typo should match", SearchCoordinateHelper.fuzzyScore("doha festval cty", "Doha Festival City") > 0)
        assertTrue("exact match should score 100", SearchCoordinateHelper.fuzzyScore("Lusail", "Lusail") == 100)
    }

    @Test
    fun pillar1_savedPlacesStore_categoryRenameDeleteAndExports() {
        val store = SavedPlacesStore(baseContext)
        val p1 = PlaceResult("fav1", "Coffee House", "West Bay", GeoPoint(25.3200, 51.5300), favoriteCategory = "Coffee")
        val p2 = PlaceResult("fav2", "Bakery", "Pearl", GeoPoint(25.3700, 51.5500), favoriteCategory = "Coffee")
        store.saveOrUpdateFavorite(p1)
        store.saveOrUpdateFavorite(p2)

        val renamed = store.renameFavoriteCategory("Coffee", "Cafes")
        assertEquals(2, renamed)
        assertTrue(store.getFavorites().all { it.effectiveFavoriteCategory == "Cafes" })

        val geoJson = JSONObject(store.exportFavoritesToGeoJson())
        assertEquals("FeatureCollection", geoJson.getString("type"))
        assertEquals(2, geoJson.getJSONArray("features").length())

        val backup = JSONObject(store.exportAllSavedPlacesJson())
        assertEquals(1, backup.getInt("schemaVersion"))
        assertEquals(2, backup.getJSONArray("favorites").length())

        // deleteFavoriteCategory with deletePlaces=false keeps places but clears category
        val affected = store.deleteFavoriteCategory("Cafes", deletePlaces = false)
        assertEquals(2, affected)
        assertEquals(2, store.getFavorites().size)
        assertTrue(store.getFavorites().all { it.favoriteCategory.isBlank() })
    }

    @Test
    fun pillar1_shareFormatters_etaWithDistanceStopsAndRouteLink() {
        val etaEn = ShareEtaFormatter.format(
            isArabic = false,
            destName = "Hamad Airport",
            arrivalClock = "18:45",
            remainingSeconds = 1200,
            lat = 25.2731,
            lon = 51.6081,
            remainingDistanceMeters = 14_500,
            stopCount = 2
        )
        assertTrue(etaEn.contains("14.5 km"))
        assertTrue(etaEn.contains("2 stops"))
        assertTrue(etaEn.contains("https://maps.google.com/?q=25.273100,51.608100"))

        val etaAr = ShareEtaFormatter.format(
            isArabic = true,
            destName = "مطار حمد",
            arrivalClock = "18:45",
            remainingSeconds = 600,
            lat = 25.2731,
            lon = 51.6081,
            remainingDistanceMeters = 800,
            stopCount = 1
        )
        assertTrue(etaAr.contains("800 م"))
        assertTrue(etaAr.contains("محطة توقف واحدة"))

        val route = RoutePlan(
            points = listOf(GeoPoint(25.2800, 51.5300), GeoPoint(25.3200, 51.5300)),
            steps = emptyList(),
            trafficSections = emptyList(),
            lengthMeters = 10_200,
            travelTimeSeconds = 900,
            trafficDelaySeconds = 0,
            destination = PlaceResult("d", "Lusail", "Qatar", GeoPoint(25.4300, 51.4900)),
            waypoints = listOf(PlaceResult("w1", "West Bay", "Doha", GeoPoint(25.3200, 51.5300)))
        )
        val link = ShareRouteFormatter.formatRouteLink(route, origin = GeoPoint(25.2800, 51.5300), isArabic = false)
        assertTrue(link.contains("https://www.google.com/maps/dir/?api=1"))
        assertTrue(link.contains("&waypoints=25.320000,51.530000"))
        assertTrue(link.contains("10.2 km"))
        assertTrue(link.contains("West Bay"))
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 2: Map Rendering & Offline
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar2_horizonHazePolicy_darkRgbMatchesExactContrastLevels() {
        assertEquals(0x121D1A, HorizonHazePolicy.darkRgbFor(MapsPrefs.DarkMapContrast.DEEP_NIGHT))
        assertEquals(0x1A2824, HorizonHazePolicy.darkRgbFor(MapsPrefs.DarkMapContrast.BALANCED))
        assertEquals(0x263632, HorizonHazePolicy.darkRgbFor(MapsPrefs.DarkMapContrast.HIGH_CONTRAST))
    }

    @Test
    fun pillar2_sahlMapStyles_satelliteHybridResolvesAndBuildsValidJson() {
        assertEquals(
            MapsPrefs.MapBaseEngine.SATELLITE_HYBRID,
            SahlMapStyles.resolveMapBaseEngine(MapsPrefs.MapBaseEngine.SATELLITE_HYBRID, "")
        )

        val jsonStr = SahlMapStyles.buildSatelliteHybridStyleJson(
            showTraffic = false,
            tomtomApiKey = "",
            labelLanguage = MapsPrefs.LabelLanguage.BILINGUAL
        )
        val root = JSONObject(jsonStr)
        val sources = root.getJSONObject("sources")
        assertTrue("Expected esri-satellite source", sources.has("esri-satellite"))
        assertEquals("raster", sources.getJSONObject("esri-satellite").getString("type"))
        assertTrue("Expected openmaptiles vector source", sources.has("openmaptiles"))
        assertEquals("vector", sources.getJSONObject("openmaptiles").getString("type"))
        assertTrue("Expected layers array", root.getJSONArray("layers").length() > 0)
    }

    @Test
    fun pillar2_offlineRegionManager_styleUrlAndInitialActiveDownload() {
        val prefs = MapsPrefs(baseContext)
        assertEquals(
            OfflineRegionManager.DEFAULT_STYLE_URL,
            OfflineRegionManager.resolveOfflineStyleUrl(prefs, isDark = false)
        )
        assertEquals(
            OfflineRegionManager.DEFAULT_STYLE_URL,
            OfflineRegionManager.resolveOfflineStyleUrl(prefs, isDark = true)
        )
        assertNull(OfflineRegionManager.activeDownload.value)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 3: Phone UX & Manifest
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar3_manifest_declaresRecognizeSpeechQuery() {
        val manifestFile = File("src/main/AndroidManifest.xml").let {
            if (it.exists()) it else File("app/src/main/AndroidManifest.xml")
        }
        assertTrue("AndroidManifest.xml should exist at ${manifestFile.absolutePath}", manifestFile.exists())
        val xml = manifestFile.readText()
        assertTrue(
            "AndroidManifest.xml must declare android.speech.action.RECOGNIZE_SPEECH in <queries>",
            xml.contains("android.speech.action.RECOGNIZE_SPEECH")
        )
    }

    @Test
    fun pillar3_mapsPrefs_avoidUnpavedAndShowFavoritePinsRoundTrip() {
        val prefs = MapsPrefs(baseContext)
        assertFalse(prefs.avoidUnpaved)
        assertFalse(prefs.showFavoritePins)

        prefs.avoidUnpaved = true
        prefs.showFavoritePins = true

        val reloaded = MapsPrefs(baseContext)
        assertTrue(reloaded.avoidUnpaved)
        assertTrue(reloaded.showFavoritePins)

        reloaded.avoidUnpaved = false
        reloaded.showFavoritePins = false
        assertFalse(MapsPrefs(baseContext).avoidUnpaved)
        assertFalse(MapsPrefs(baseContext).showFavoritePins)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Pillar 4: Android Auto Parity
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pillar4_sahlCarSession_buildCarTripUsesRealRouteLegsMonotonically() {
        val carCtx = createCarContext()
        val session = SahlCarSession()
        val carContextField = androidx.car.app.Session::class.java.getDeclaredField("mCarContext").apply {
            isAccessible = true
        }
        carContextField.set(session, carCtx)

        val wp1 = PlaceResult("w1", "Stop 1", "Doha", GeoPoint(25.2900, 51.5300))
        val wp2 = PlaceResult("w2", "Stop 2", "Doha", GeoPoint(25.3100, 51.5300))
        val route = RoutePlan(
            points = northPolyline(count = 20, stepMeters = 200.0),
            steps = listOf(
                NavStep(GeoPoint(25.2800, 51.5300), 200, ManeuverKind.STRAIGHT, "Go straight", routeOffsetSeconds = 20),
                NavStep(GeoPoint(25.3180, 51.5300), 4000, ManeuverKind.ARRIVE, "Arrive", routeOffsetSeconds = 400)
            ),
            trafficSections = emptyList(),
            lengthMeters = 10_000,
            travelTimeSeconds = 600,
            trafficDelaySeconds = 0,
            destination = PlaceResult("d", "Final Dest", "Doha", GeoPoint(25.3500, 51.5300)),
            waypoints = listOf(wp1, wp2),
            legs = listOf(
                RouteLeg(distanceMeters = 3_000, durationSeconds = 200, endPointIndex = 5),
                RouteLeg(distanceMeters = 4_000, durationSeconds = 220, endPointIndex = 12),
                RouteLeg(distanceMeters = 3_000, durationSeconds = 180, endPointIndex = 19)
            )
        )
        val navState = NavState(
            mode = NavMode.NAVIGATING,
            route = route,
            waypoints = listOf(wp1, wp2),
            remainingDistanceMeters = 10_000,
            remainingTimeSeconds = 600
        )

        val buildCarTrip = SahlCarSession::class.java.getDeclaredMethod("buildCarTrip", NavState::class.java).apply {
            isAccessible = true
        }
        val trip = buildCarTrip.invoke(session, navState) as Trip
        val destEstimates = trip.destinationTravelEstimates
        assertEquals("Expected 2 waypoint estimates + 1 final destination estimate", 3, destEstimates.size)

        val d0 = destEstimates[0].remainingDistance!!.displayDistance
        val d1 = destEstimates[1].remainingDistance!!.displayDistance
        val d2 = destEstimates[2].remainingDistance!!.displayDistance
        assertTrue("Waypoint 1 distance ($d0) should match leg 0 (~3 km)", d0 in 2.9..3.1)
        assertTrue("Waypoint 2 distance ($d1) should match leg 0+1 (~7 km)", d1 in 6.9..7.1)
        assertTrue("Final destination distance ($d2) should be ~10 km", d2 in 9.9..10.1)
    }

    @Test
    fun pillar4_carClusterScreen_handlesArrivedAndExploreWithoutActionStrip() {
        val carCtx = createCarContext()
        val clusterScreen = CarClusterScreen(carCtx, app)

        val stateField = NavigationEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(app.navEngine) as MutableStateFlow<NavState>

        // ARRIVED
        stateFlow.value = NavState(
            mode = NavMode.ARRIVED,
            tripSummary = TripSummary("Souq Waqif", 5000, 300, 1000L)
        )
        val arrivedTpl = clusterScreen.onGetTemplate() as NavigationTemplate
        assertTrue(arrivedTpl.navigationInfo is MessageInfo)
        assertTrue(
            "Cluster screen must not set interactive custom actions",
            arrivedTpl.actionStrip?.actions?.all { it.type == Action.TYPE_APP_ICON } == true
        )

        // EXPLORE
        stateFlow.value = NavState(mode = NavMode.EXPLORE)
        val exploreTpl = clusterScreen.onGetTemplate() as NavigationTemplate
        assertTrue(exploreTpl.navigationInfo is MessageInfo)
        assertTrue(
            "Cluster screen must not set interactive custom actions",
            exploreTpl.actionStrip?.actions?.all { it.type == Action.TYPE_APP_ICON } == true
        )
    }

    @Test
    fun pillar4_carRouteOptionsScreen_buildsListWithFourAvoidToggles() {
        val carCtx = createCarContext()
        val screen = CarRouteOptionsScreen(carCtx, app)
        val tpl = screen.onGetTemplate() as ListTemplate
        val items = tpl.singleList!!.items
        assertEquals(4, items.size)
        val titles = items.map { (it as androidx.car.app.model.Row).title!!.toString() }
        assertTrue(titles.contains(carCtx.getString(R.string.avoid_tolls)))
        assertTrue(titles.contains(carCtx.getString(R.string.settings_avoid_highways)))
        assertTrue(titles.contains(carCtx.getString(R.string.avoid_ferries)))
        assertTrue(titles.contains(carCtx.getString(R.string.avoid_unpaved)))
    }

    @Test
    fun pillar4_carStopsScreen_buildsNumberedStopListAndActions() {
        val carCtx = createCarContext()
        val stateField = NavigationEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(app.navEngine) as MutableStateFlow<NavState>
        stateFlow.value = NavState(
            mode = NavMode.PREVIEW,
            waypoints = listOf(
                PlaceResult("s1", "Fuel Stop", "Doha", GeoPoint(25.29, 51.53)),
                PlaceResult("s2", "Mosque Stop", "Doha", GeoPoint(25.30, 51.53))
            )
        )

        val screen = CarStopsScreen(carCtx, app)
        val tpl = screen.onGetTemplate() as ListTemplate
        val items = tpl.singleList!!.items
        assertEquals(2, items.size)
        assertEquals("1. Fuel Stop", (items[0] as androidx.car.app.model.Row).title!!.toString())
        assertEquals("2. Mosque Stop", (items[1] as androidx.car.app.model.Row).title!!.toString())
        assertEquals("Expected Add Stop and Clear All actions", 2, tpl.actionStrip!!.actions.size)
    }

    @Test
    fun pillar4_carReportScreen_includesSpeedBumpAndNoDuplicateCameraTile() {
        val carCtx = createCarContext()
        val screen = CarReportScreen(carCtx, app)
        val tpl = screen.onGetTemplate() as GridTemplate
        val titles = tpl.singleList!!.items.map {
            (it as androidx.car.app.model.GridItem).title!!.toString()
        }
        assertTrue("Expected Speed Bump tile", titles.contains(carCtx.getString(R.string.car_report_speed_bump)))
        assertFalse(
            "Grid should not duplicate Add Camera tile (lives in ActionStrip)",
            titles.contains(carCtx.getString(R.string.car_add_camera_action))
        )
        assertEquals(1, tpl.actionStrip!!.actions.size)
    }

    @Test
    fun pillar4_carNavigationScreen_keepsReportHazardWithMultipleAlternatives() {
        val carCtx = createCarContext()
        val mapRenderer = com.sahl.maps.car.CarMapSurfaceRenderer(carCtx, app)
        val navScreen = CarNavigationScreen(carCtx, app, mapRenderer)
        val route1 = RoutePlan(
            points = northPolyline(count = 10, stepMeters = 100.0),
            steps = emptyList(),
            trafficSections = emptyList(),
            lengthMeters = 1000,
            travelTimeSeconds = 100,
            trafficDelaySeconds = 0,
            destination = PlaceResult("d", "Dest", "Doha", GeoPoint(25.29, 51.53))
        )
        val route2 = route1.copy(travelTimeSeconds = 120)
        val st = NavState(
            mode = NavMode.NAVIGATING,
            route = route1,
            alternatives = listOf(route1, route2),
            remainingDistanceMeters = 1000,
            remainingTimeSeconds = 100
        )

        val buildStrip = CarNavigationScreen::class.java.getDeclaredMethod("buildMainActionStrip", NavState::class.java).apply {
            isAccessible = true
        }
        val strip = buildStrip.invoke(navScreen, st) as androidx.car.app.model.ActionStrip
        assertTrue(
            "Expected Report Hazard action to be present even with multiple alternatives (count=${strip.actions.size})",
            strip.actions.size == 4 &&
                strip.actions[1].type == Action.TYPE_CUSTOM &&
                strip.actions[1].icon != null &&
                strip.actions[2].title?.toString() == carCtx.getString(R.string.car_routes_action)
        )
    }

    @Test
    fun pillar4_carPlaceRowFormatter_formatDetourMetaLine() {
        val carCtx = createCarContext(Locale.ENGLISH)
        val withDetour = PlaceResult(
            id = "p1",
            name = "Cafe",
            address = "Doha",
            point = GeoPoint(25.29, 51.53),
            alongRouteMeters = 8400,
            detourSeconds = 150
        )
        val detourStr = CarPlaceRowFormatter.formatDetourMetaLine(carCtx, withDetour)
        assertNotNull(detourStr)
        assertTrue("Expected '+2 min' in detour string, got: $detourStr", detourStr!!.contains("2"))
        assertTrue("Expected '8.4 km' in detour string, got: $detourStr", detourStr.contains("8.4"))

        val onRoute = withDetour.copy(alongRouteMeters = 3100, detourSeconds = 0)
        val onRouteStr = CarPlaceRowFormatter.formatDetourMetaLine(carCtx, onRoute)
        assertNotNull(onRouteStr)
        assertTrue("Expected '3.1 km' in on-route string, got: $onRouteStr", onRouteStr!!.contains("3.1"))

        val noAlong = withDetour.copy(alongRouteMeters = null)
        assertNull(CarPlaceRowFormatter.formatDetourMetaLine(carCtx, noAlong))
    }
}
