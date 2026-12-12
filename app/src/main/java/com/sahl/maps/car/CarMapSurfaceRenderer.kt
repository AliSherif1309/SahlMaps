package com.sahl.maps.car

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.SmoothPuckAnimator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * Renders Sahl Maps' live MapLibre Native vector map + TomTom live traffic overlay
 * directly onto Android Auto's car display Surface via a VirtualDisplay Presentation,
 * with 60fps smooth puck interpolation and speed-adaptive navigation camera.
 */
class CarMapSurfaceRenderer(
    private val carContext: CarContext,
    private val app: SahlMapsApp
) : SurfaceCallback {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var followUser = true

    private val puckAnimator = SmoothPuckAnimator { point, bearing, accuracy ->
        map?.getStyle { style ->
            MapRouteRenderer.updateUserLocation(style, point, bearing, accuracy)
        }
    }

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        scope.launch {
            app.navEngine.state.collectLatest { st ->
                renderNavState(st)
            }
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        releaseSurface()
        val surface = surfaceContainer.surface ?: return
        val width = surfaceContainer.width.coerceAtLeast(1)
        val height = surfaceContainer.height.coerceAtLeast(1)
        val dpi = surfaceContainer.dpi.coerceAtLeast(120)

        val dm = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val vd = dm.createVirtualDisplay(
            "SahlMapsAutoDisplay",
            width,
            height,
            dpi,
            surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )
        virtualDisplay = vd

        val pres = Presentation(carContext, vd.display)
        val mv = MapView(carContext)
        mv.onCreate(null)
        mv.onStart()
        mv.onResume()
        pres.setContentView(mv)
        pres.show()

        presentation = pres
        mapView = mv

        mv.getMapAsync { mlMap ->
            map = mlMap
            mlMap.uiSettings.isAttributionEnabled = false
            mlMap.uiSettings.isLogoEnabled = false
            refreshStyle()
            recenter()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        val mv = mapView ?: return
        val mlMap = map ?: return
        val left = visibleArea.left
        val top = visibleArea.top
        val right = (mv.width - visibleArea.right).coerceAtLeast(0)
        val bottom = (mv.height - visibleArea.bottom).coerceAtLeast(0)
        mlMap.setPadding(left, top, right, bottom)
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        followUser = false
        map?.scrollBy(-distanceX, -distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val mlMap = map ?: return
        val curZoom = mlMap.cameraPosition.zoom
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        mlMap.moveCamera(CameraUpdateFactory.zoomTo((curZoom + delta).coerceIn(3.0, 19.0)))
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurface()
    }

    fun refreshStyle() {
        val mlMap = map ?: return
        val theme = if (carContext.isDarkMode) SahlMapStyles.MapTheme.DOHA_DUSK
            else SahlMapStyles.MapTheme.DAYLIGHT_CREAM
        val st = app.navEngine.state.value
        val styleJson = SahlMapStyles.buildStyleJson(
            theme = theme,
            showTraffic = st.showTraffic,
            tomtomApiKey = app.prefs.tomtomApiKey,
            labelLanguage = app.prefs.labelLanguage,
            systemDarkMode = carContext.isDarkMode
        )
        mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            MapRouteRenderer.updateIncidents(style, st.incidents)
            MapRouteRenderer.updateUserLocation(style, st.displayLocation, st.bearingDegrees, st.accuracyMeters)
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = if (st.mode == NavMode.PREVIEW) st.alternatives else emptyList(),
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex
            )
        }
    }

    fun recenter() {
        followUser = true
        val st = app.navEngine.state.value
        animateCarCamera(st)
    }

    private fun renderNavState(st: NavState) {
        val mlMap = map ?: return
        puckAnimator.animateTo(st.displayLocation, st.bearingDegrees, st.accuracyMeters)
        mlMap.getStyle { style ->
            MapRouteRenderer.updateIncidents(style, st.incidents)
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = if (st.mode == NavMode.PREVIEW) st.alternatives else emptyList(),
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex
            )
        }
        if (followUser) {
            animateCarCamera(st)
        }
    }

    private fun animateCarCamera(st: NavState) {
        val (zoom, tilt) = if (st.mode == NavMode.NAVIGATING) {
            GeoMath.speedAdaptiveCamera(st.speedKmh)
        } else {
            14.2 to 0.0
        }
        val pos = CameraPosition.Builder()
            .target(LatLng(st.displayLocation.lat, st.displayLocation.lon))
            .zoom(zoom)
            .bearing(if (st.mode == NavMode.NAVIGATING) st.bearingDegrees.toDouble() else 0.0)
            .tilt(tilt)
            .build()
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 500)
    }

    private fun releaseSurface() {
        puckAnimator.cancel()
        mapView?.let { mv ->
            mv.onPause()
            mv.onStop()
            mv.onDestroy()
        }
        mapView = null
        map = null
        presentation?.dismiss()
        presentation = null
        virtualDisplay?.release()
        virtualDisplay = null
    }

    fun release() {
        releaseSurface()
        scope.cancel()
    }
}
