package com.sahl.maps.ui

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.LocationManager
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.NavigationEngine
import com.sahl.maps.nav.NavigationService
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StartNavigationTransitionTest {

    private fun sampleRoute(): RoutePlan {
        val pts = listOf(
            GeoPoint(25.2854, 51.5310),
            GeoPoint(25.2950, 51.5315),
            GeoPoint(25.3050, 51.5320)
        )
        return RoutePlan(
            destination = PlaceResult("dest-1", "Doha Corniche", "Doha", pts.last()),
            points = pts,
            steps = listOf(
                NavStep(pts[0], 0, ManeuverKind.DEPART, "Head north"),
                NavStep(pts[1], 1100, ManeuverKind.TURN_RIGHT, "Turn right onto Al Corniche St", "Al Corniche St"),
                NavStep(pts[2], 2200, ManeuverKind.ARRIVE, "Arrive at destination")
            ),
            trafficSections = emptyList(),
            lengthMeters = 2200,
            travelTimeSeconds = 240,
            trafficDelaySeconds = 0
        )
    }

    @Test
    fun startNavigation_withoutLocationPermission_transitionsWithoutCrashingOrStartingFgs() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val prefs = MapsPrefs(app).apply { tomtomApiKey = "" }
        val engine = NavigationEngine(app, prefs, SavedPlacesStore(app), enableVoice = false)
        val route = sampleRoute()

        @Suppress("UNCHECKED_CAST")
        val flow = NavigationEngine::class.java.getDeclaredField("_state")
            .apply { isAccessible = true }.get(engine) as MutableStateFlow<NavState>
        flow.value = flow.value.copy(
            mode = NavMode.PREVIEW,
            route = route,
            alternatives = listOf(route),
            remainingDistanceMeters = route.lengthMeters,
            remainingTimeSeconds = route.travelTimeSeconds
        )

        engine.startNavigation()

        assertEquals(NavMode.NAVIGATING, engine.state.value.mode)
        assertFalse(NavigationService.canStartForegroundLocation(app))
        assertNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun navigationService_withoutPermission_stopsCleanlyWithoutSecurityException() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val controller = Robolectric.buildService(NavigationService::class.java)
        controller.create().startCommand(0, 0)

        assertTrue(Shadows.shadowOf(controller.get()).isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun navigationService_withPermissionAndGps_startsForegroundAndInflatesNotification() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        Shadows.shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val controller = Robolectric.buildService(NavigationService::class.java)
        controller.create().startCommand(0, 0)
        val service = controller.get()

        assertFalse(Shadows.shadowOf(service).isStoppedBySelf)
        assertNotNull(Shadows.shadowOf(service).lastForegroundNotification)

        val notif = service.buildNotification(
            title = "250 m · Turn right",
            text = "Doha Corniche · 4 min",
            maneuver = ManeuverKind.TURN_RIGHT,
            muted = false
        )
        assertTrue((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0)

        val host = FrameLayout(app)
        val cardView = RemoteViews(app.packageName, R.layout.notif_sahl_nav).apply(app, host)
        assertNotNull(cardView.findViewById<ImageView>(R.id.notifManeuverIcon))
        assertNotNull(cardView.findViewById<TextView>(R.id.notifTitle))
        assertNotNull(cardView.findViewById<TextView>(R.id.notifSubtitle))

        controller.destroy()
    }

    @Test
    fun hudTransition_bottomSheetAndPaddingAndCompass_safeAcrossAllModesAndSmallViewport() {
        val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_SahlMaps)
        val coordinator = CoordinatorLayout(ctx)
        val exploreSheet = LinearLayout(ctx).apply {
            layoutParams = CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                behavior = BottomSheetBehavior<View>()
            }
        }
        coordinator.addView(exploreSheet)

        val behavior = NavHudTransitionHelper.configureExploreBottomSheet(exploreSheet, 240)
        assertNotNull(behavior)
        assertFalse(behavior!!.isHideable)
        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, behavior.state)

        // Mismatched LayoutParams must safely return null instead of crashing.
        val badSheet = LinearLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        assertNull(NavHudTransitionHelper.configureExploreBottomSheet(badSheet, 240))

        // Transition cycle starting from HALF_EXPANDED must never set STATE_HIDDEN on non-hideable sheet.
        behavior.state = BottomSheetBehavior.STATE_HALF_EXPANDED
        NavHudTransitionHelper.setExploreSheetVisible(exploreSheet, behavior, visible = false)
        assertEquals(View.GONE, exploreSheet.visibility)
        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, behavior.state)

        NavHudTransitionHelper.setExploreSheetVisible(exploreSheet, behavior, visible = true)
        assertEquals(View.VISIBLE, exploreSheet.visibility)
        assertEquals(BottomSheetBehavior.STATE_COLLAPSED, behavior.state)

        val fabCompass = FloatingActionButton(ctx).apply {
            layoutParams = CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        coordinator.addView(fabCompass)
        NavHudTransitionHelper.applyCompassTopMargin(fabCompass, topOverlayBottom = 220, gapPx = 20)
        assertEquals(240, (fabCompass.layoutParams as ViewGroup.MarginLayoutParams).topMargin)

        // Small viewport where rootHeight / 2 < dp96 must not throw coerceIn IllegalArgumentException.
        val tinyPad = NavHudTransitionHelper.computeMapPadding(
            mode = NavMode.EXPLORE,
            topOverlayHeight = 100,
            bottomOverlayHeight = 100,
            rootHeight = 120,
            mapHeight = 120,
            sheetTop = 50,
            navBarBottomInset = 0,
            dp96 = 288
        )
        assertTrue(tinyPad[1] >= 0 && tinyPad[3] >= 0)

        val navPad = NavHudTransitionHelper.computeMapPadding(
            mode = NavMode.NAVIGATING,
            topOverlayHeight = 500,
            bottomOverlayHeight = 400,
            rootHeight = 1000,
            mapHeight = 1000,
            sheetTop = 0,
            navBarBottomInset = 48,
            dp96 = 288
        )
        assertTrue(navPad[1] + navPad[3] <= 720)

        val topOverlay = LinearLayout(ctx)
        val bottomOverlay = LinearLayout(ctx)
        NavHudTransitionHelper.beginSafeModeTransition(topOverlay, bottomOverlay)

        // TripTrafficBarView handles pre-layout 0x0 draw safely and draws active route cleanly.
        val trafficBar = TripTrafficBarView(ctx)
        trafficBar.draw(Canvas())
        trafficBar.layout(0, 0, 72, 440)
        trafficBar.update(sampleRoute(), traversedPointIndex = 1)
        val bmp = Bitmap.createBitmap(72, 440, Bitmap.Config.ARGB_8888)
        trafficBar.draw(Canvas(bmp))
    }

    @Test
    fun puckZoomScaleExpr_andAllAvatarBitmaps_areValid() {
        val puckExpr = MapRouteRenderer.puckZoomScaleExpr().toArray()
        assertTrue(puckExpr.isNotEmpty())
        assertEquals("interpolate", puckExpr[0])

        val lineExpr = MapRouteRenderer.zoomWidthExpr(1.4f, 8 to 4.5f, 13 to 8f, 17 to 11.5f).toArray()
        assertTrue(lineExpr.isNotEmpty())
        assertEquals("interpolate", lineExpr[0])

        for (style in NavAvatarStyle.entries) {
            for (color in NavAvatarColor.entries) {
                val bmp = NavAvatarRenderer.renderPuckBitmap(style, color)
                assertFalse(bmp.isRecycled)
                assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.width)
                assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.height)
                val preview = NavAvatarRenderer.renderPreviewBitmap(style, color, 160)
                assertEquals(160, preview.width)
            }
        }
    }

    @Test
    fun activityMainAndNotifXml_containRequiredHudIdsAndNonHideableBottomSheet() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val mainDoc = factory.newDocumentBuilder().parse(File("src/main/res/layout/activity_main.xml"))
        assertEquals(
            "androidx.coordinatorlayout.widget.CoordinatorLayout",
            mainDoc.documentElement.tagName
        )

        val elementsById = mutableMapOf<String, Element>()
        val allNodes = mainDoc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val el = allNodes.item(i) as? Element ?: continue
            val id = el.getAttribute("android:id")
            if (id.isNotBlank()) elementsById[id.substringAfter("/")] = el
        }

        val requiredMainIds = listOf(
            "mapView", "topOverlayContainer", "bottomOverlayContainer",
            "exploreBottomSheet", "btnStartOrEnd", "navTopGroup",
            "maneuverBannerCard", "ivManeuverIcon", "tvTurnDistance", "tvTurnInstruction",
            "tripTrafficBar", "speedCard", "tvSpeed", "tvSpeedLimit",
            "fabCompass", "btnRecenterPill", "bottomCard", "navBottomGroup"
        )
        requiredMainIds.forEach { id ->
            assertTrue("Missing @+id/$id in activity_main.xml", elementsById.containsKey(id))
        }

        val sheetEl = elementsById.getValue("exploreBottomSheet")
        assertEquals(
            "com.google.android.material.bottomsheet.BottomSheetBehavior",
            sheetEl.getAttribute("app:layout_behavior")
        )
        assertEquals("false", sheetEl.getAttribute("app:behavior_hideable"))

        val notifDoc = factory.newDocumentBuilder().parse(File("src/main/res/layout/notif_sahl_nav.xml"))
        val notifIds = mutableSetOf<String>()
        val notifNodes = notifDoc.getElementsByTagName("*")
        for (i in 0 until notifNodes.length) {
            val el = notifNodes.item(i) as? Element ?: continue
            val id = el.getAttribute("android:id")
            if (id.isNotBlank()) notifIds.add(id.substringAfter("/"))
        }
        assertTrue(notifIds.containsAll(listOf("notifManeuverIcon", "notifTitle", "notifSubtitle")))
    }
}
