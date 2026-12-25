package com.sahl.maps.nav

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.serialization.Bundleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.car.CarCameraPinScreen
import com.sahl.maps.car.CarIconCache
import com.sahl.maps.car.CarQuickStopsScreen
import com.sahl.maps.car.CarReportScreen
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.ui.CameraIconRenderer
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavHudTransitionHelper
import kotlinx.coroutines.flow.MutableStateFlow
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
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AltForkClipSpeedCardAndAaCameraV226Test {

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

    private fun createCarContext(apiLevel: Int = 7): CarContext {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, baseContext)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", apiLevel))
        return carContext
    }

    // -------------------------------------------------------------------------
    // 1. Alt-Route Fork Clipping (No Shared Trunk Behind Puck + Drop Passed Forks)
    // -------------------------------------------------------------------------

    @Test
    fun clipAltRouteFromFork_startsStrictlyAtForkWith5mLeadInAndOmitsSharedTrunk() {
        // 4.5 km straight north active route (~111m per vertex)
        val active = (0..40).map { i -> GeoPoint(25.2500 + i * 0.001, 51.5300) }
        // Alternative shares first 10 segments (~1.1 km trunk), then forks east from idx 10 -> 14 and runs north
        val alt = buildList {
            for (i in 0..10) add(GeoPoint(25.2500 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2600 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 15..40) add(GeoPoint(25.2500 + k * 0.001, 51.5340))
        }

        // Driver at index 3 (still well before fork at index 10)
        val clipped = AlternativeRoutePolicy.clipAltRouteFromFork(
            altPoints = alt,
            activePoints = active,
            activeTraversedIndex = 3
        )
        assertNotNull("Expected upcoming fork to produce a clipped polyline", clipped)
        val startPt = clipped!!.points.first()
        val forkPt = clipped.forkPoint

        // First vertex is the exact primary-route divergence anchor (0m gap from emerald active route)
        val gapToActiveM = GeoMath.distanceToPolylineMeters(startPt, active)
        assertTrue("Expected zero gap from active route (<= 1m), got ${gapToActiveM}m", gapToActiveM <= 1.0)
        assertEquals("forkPoint should coincide with seamless anchor vertex 0", forkPt, startPt)

        // Shared trunk behind puck (lat 25.2500..25.2590) must NEVER be present in clipped points
        val driverLat = active[3].lat
        assertTrue(
            "Clipped alt route must NEVER draw behind the puck (driverLat=$driverLat, firstLat=${startPt.lat})",
            startPt.lat > active[9].lat
        )
        assertTrue(
            "Clipped alt route must drop the shared trunk (raw=${alt.size}, clipped=${clipped.points.size})",
            clipped.points.size < alt.size - 8
        )
        assertEquals(alt.last(), clipped.points.last())
        assertEquals(AlternativeRoutePolicy.ForkBranchSide.RIGHT, clipped.gate.branchSide)
    }

    @Test
    fun clipAltRouteFromFork_dropsAlternativeOnceForkHasBeenPassedBehindUser() {
        val active = (0..40).map { i -> GeoPoint(25.2500 + i * 0.001, 51.5300) }
        // Fork occurs right after idx 5 (~555m from start) and stays east until end
        val alt = buildList {
            for (i in 0..5) add(GeoPoint(25.2500 + i * 0.001, 51.5300))
            for (j in 1..4) add(GeoPoint(25.2550 + j * 0.001, 51.5300 + j * 0.001))
            for (k in 10..40) add(GeoPoint(25.2500 + k * 0.001, 51.5340))
        }

        // Before fork (index 2): still visible
        assertNotNull(AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 2))

        // Past fork (index 10): driver passed the fork -> must be hidden/dropped (returns null)
        assertNull(
            "Alt route whose fork was already passed behind user must be dropped",
            AlternativeRoutePolicy.clipAltRouteFromFork(alt, active, activeTraversedIndex = 10)
        )

        // Snapped point past fork on active route -> also dropped
        assertNull(
            AlternativeRoutePolicy.clipAltRouteFromFork(
                altPoints = alt,
                activePoints = active,
                activeTraversedIndex = 8,
                snappedPoint = active[8]
            )
        )

        // Identical overlapping route with no divergence ahead -> dropped (never draws under active route)
        assertNull(
            AlternativeRoutePolicy.clipAltRouteFromFork(active, active, activeTraversedIndex = 0)
        )
    }

    @Test
    fun champagneGoldDashStylingTokens_matchSleekSpec() {
        assertEquals("#EF5350", MapRouteRenderer.NIGHT_ALT_ROUTE_COLOR)
        assertEquals("#EF5350", MapRouteRenderer.DAY_ALT_ROUTE_COLOR)
        assertEquals("#0B1F1A", MapRouteRenderer.NIGHT_ALT_ROUTE_CASING_COLOR)
        assertEquals("#6E5A28", MapRouteRenderer.DAY_ALT_ROUTE_CASING_COLOR)
        assertEquals(3.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[0], 0.001f)
        assertEquals(2.0f, MapRouteRenderer.ALT_ROUTE_DASH_ARRAY[1], 0.001f)
        assertEquals(0.70f, MapRouteRenderer.ALT_ROUTE_WIDTH_RATIO, 0.001f)
    }

    // -------------------------------------------------------------------------
    // 2. Phone speedCard Positioning Above Bottom Sheet / Nav Bottom Bar (Zero Overlap)
    // -------------------------------------------------------------------------

    @Test
    fun bottomFloatingHudOffset_clearsBottomSheetAndNavBarWithoutOverlap() {
        val rootH = 2400
        val dp16 = 48
        val dp96 = 288
        val dp6 = 18
        val dp12 = 36
        val navBarInset = 72

        // EXPLORE with collapsed sheet (sheetTop = 2040): speedCard resting bottom is rootH - dp16 = 2352
        val collapsedOffset = NavHudTransitionHelper.computeBottomFloatingHudOffsetPx(
            mode = NavMode.EXPLORE,
            rootHeight = rootH,
            sheetTop = 2040,
            bottomOverlayHeight = 0,
            navBarBottomInset = navBarInset,
            dp16 = dp16,
            dp96 = dp96,
            dp6 = dp6,
            sheetGapPx = dp12
        )
        val collapsedBottomY = (rootH - dp16) - collapsedOffset
        assertEquals("speedCard bottom must sit exactly 12dp above collapsed sheetTop", 2040 - dp12, collapsedBottomY)

        // EXPLORE with half-expanded sheet (sheetTop = 1344)
        val halfOffset = NavHudTransitionHelper.computeBottomFloatingHudOffsetPx(
            mode = NavMode.EXPLORE,
            rootHeight = rootH,
            sheetTop = 1344,
            bottomOverlayHeight = 0,
            navBarBottomInset = navBarInset,
            dp16 = dp16,
            dp96 = dp96,
            dp6 = dp6,
            sheetGapPx = dp12
        )
        val halfBottomY = (rootH - dp16) - halfOffset
        assertEquals("speedCard bottom must track half-expanded sheet cleanly", 1344 - dp12, halfBottomY)

        // EXPLORE with fully expanded sheet -> clamped strictly below topOverlayContainer bottom floor
        val clampedExpanded = NavHudTransitionHelper.clampHudOffsetBelowTopFloor(
            desiredOffsetPx = 2200,
            viewTopWithoutTranslation = 2150,
            topFloorPx = 380
        )
        assertEquals("Expanded sheet must clamp HUD cleanly below topFloor", 2150 - 380, clampedExpanded)

        // PREVIEW / NAVIGATING with bottomCard height 420 -> sits 10dp above bottomOverlayContainer top
        for (mode in listOf(NavMode.PREVIEW, NavMode.NAVIGATING)) {
            val navOffset = NavHudTransitionHelper.computeBottomFloatingHudOffsetPx(
                mode = mode,
                rootHeight = rootH,
                sheetTop = 0,
                bottomOverlayHeight = 420,
                navBarBottomInset = navBarInset,
                dp16 = dp16,
                dp96 = dp96,
                dp6 = dp6,
                sheetGapPx = dp12
            )
            val navBottomY = (rootH - dp16) - navOffset
            val bottomCardTopY = rootH - 420
            assertTrue(
                "$mode: speedCard bottom ($navBottomY) must stay cleanly above bottomCard top ($bottomCardTopY)",
                navBottomY < bottomCardTopY
            )
        }
    }

    // -------------------------------------------------------------------------
    // 3. Road-Pinned Camera Persistence & Vector Icon Mapping via CameraStore
    // -------------------------------------------------------------------------

    @Test
    fun saveCustomCameraHere_persistsLocationBearingSpeedLimitAndBumpsRevision() {
        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(app.navEngine) as MutableStateFlow<NavState>

        val gpsPoint = GeoPoint(25.3124, 51.5287)
        flow.value = flow.value.copy(
            mode = NavMode.NAVIGATING,
            currentLocation = gpsPoint,
            snappedLocation = gpsPoint,
            bearingDegrees = 135f,
            hasValidBearing = true,
            currentSpeedLimitKmh = 100
        )

        val revBefore = app.cameraStore.camerasRevision.value
        val savedSeatbelt = app.navEngine.saveCustomCameraHere(CameraType.SEATBELT_PHONE)
        assertNotNull(savedSeatbelt)
        assertEquals(CameraType.SEATBELT_PHONE, savedSeatbelt!!.type)
        assertEquals(gpsPoint.lat, savedSeatbelt.lat, 1e-6)
        assertEquals(gpsPoint.lon, savedSeatbelt.lon, 1e-6)
        assertEquals(135f, savedSeatbelt.bearingDeg!!, 0.01f)
        // Non-speed cameras (SEATBELT_PHONE) must NOT copy the road's speed limit onto the camera pin
        assertEquals("", savedSeatbelt.label)
        assertTrue(savedSeatbelt.isCustom)
        assertTrue(
            "Saving a camera must immediately bump camerasRevision for Phone + AA refresh",
            app.cameraStore.camerasRevision.value > revBefore
        )

        // Matching vector icon IDs (no emojis)
        assertEquals(CameraIconRenderer.IMG_CAM_SEATBELT, CameraIconRenderer.iconIdFor(savedSeatbelt))
        assertTrue(CameraIconRenderer.renderCameraIcon(CameraType.SEATBELT_PHONE).width > 0)

        // Speed camera picks up speed-limit badged icon ID; Red-light picks up redlight icon ID
        val savedSpeed = app.navEngine.saveCustomCameraHere(CameraType.SPEED)!!
        assertEquals("${CameraIconRenderer.IMG_CAM_SPEED}_100", CameraIconRenderer.iconIdFor(savedSpeed))
        val savedRedLight = app.navEngine.saveCustomCameraHere(CameraType.RED_LIGHT)!!
        assertEquals(CameraIconRenderer.IMG_CAM_REDLIGHT, CameraIconRenderer.iconIdFor(savedRedLight))

        // Survives app updates / process restarts (persisted in filesDir/cameras_custom_pins.json)
        val reloadedStore = CameraStore(baseContext)
        val persisted = reloadedStore.getCustomCameras()
        assertTrue(persisted.any { it.id == savedSeatbelt.id && it.type == CameraType.SEATBELT_PHONE && it.label == "" })
        assertTrue(persisted.any { it.id == savedSpeed.id && it.type == CameraType.SPEED && it.bearingDeg == 135f })
        assertTrue(persisted.any { it.id == savedRedLight.id && it.type == CameraType.RED_LIGHT })
    }

    // -------------------------------------------------------------------------
    // 4. Android Auto Report & 1-Tap Add Camera Template Validation
    // -------------------------------------------------------------------------

    @Test
    fun androidAutoReportAndCameraPinTemplates_obeyConstraintsAndSaveOnTap() {
        val carContext = createCarContext(apiLevel = 7)

        // 1) CarReportScreen obeys GridTemplate limits & includes Add Camera tile + ActionStrip
        val reportScreen = CarReportScreen(carContext, app)
        val reportTemplate = reportScreen.onGetTemplate() as GridTemplate
        val reportItems = reportTemplate.singleList!!.items
        assertTrue("Report grid must obey AA max 6 items, got ${reportItems.size}", reportItems.size in 1..6)
        assertNotNull(reportTemplate.actionStrip)
        ActionsConstraints.ACTIONS_CONSTRAINTS_SIMPLE.validateOrThrow(reportTemplate.actionStrip!!.actions)
        assertNotNull(Bundleable.create(reportTemplate))
        val addCameraTile = reportItems.first() as GridItem
        assertEquals(carContext.getString(R.string.car_add_camera_action), addCameraTile.title.toString())

        // 2) CarCameraPinScreen presents exactly 3 crisp driver-safe options: Seatbelt & Phone, Speed, Red-Light
        val pinScreen = CarCameraPinScreen(carContext, app)
        val pinTemplate = pinScreen.onGetTemplate() as GridTemplate
        val pinItems = pinTemplate.singleList!!.items
        assertEquals(3, pinItems.size)
        assertNotNull(Bundleable.create(pinTemplate))
        val titles = pinItems.map { (it as GridItem).title.toString() }
        assertEquals(
            listOf(
                carContext.getString(R.string.car_camera_seatbelt),
                carContext.getString(R.string.car_camera_speed),
                carContext.getString(R.string.car_camera_red_light)
            ),
            titles
        )
        // Zero emoji characters in AA titles
        titles.forEach { title ->
            assertFalse("No emojis allowed in AA title: $title", title.codePoints().anyMatch { it >= 0x1F000 })
        }

        // 3) CarQuickStopsScreen (active-nav '+' button) includes valid ActionStrip with Add Camera & Report
        val quickStopsScreen = CarQuickStopsScreen(carContext, app, asWaypoint = true)
        val quickStopsTemplate = quickStopsScreen.onGetTemplate() as ListTemplate
        assertNotNull(quickStopsTemplate.actionStrip)
        ActionsConstraints.ACTIONS_CONSTRAINTS_SIMPLE.validateOrThrow(quickStopsTemplate.actionStrip!!.actions)
        assertNotNull(Bundleable.create(quickStopsTemplate))
    }

    @Test
    fun arabicCameraLabels_matchRequestedCopyWithZeroEmojis() {
        val f = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val arDoc = f.newDocumentBuilder().parse(File("src/main/res/values-ar/strings.xml"))
        val nodes = arDoc.getElementsByTagName("string")
        val ar = (0 until nodes.length).associate {
            val e = nodes.item(it) as org.w3c.dom.Element
            e.getAttribute("name") to e.textContent
        }
        assertEquals("كاميرا حزام وجوال", ar.getValue("car_camera_seatbelt"))
        assertEquals("كاميرا سرعة", ar.getValue("car_camera_speed"))
        assertEquals("كاميرا إشارة", ar.getValue("car_camera_red_light"))
        assertEquals("إضافة كاميرا", ar.getValue("car_add_camera_action"))
    }
}
