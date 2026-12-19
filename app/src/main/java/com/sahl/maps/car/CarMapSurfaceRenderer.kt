package com.sahl.maps.car

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.nav.AlternativeRoutePolicy
import com.sahl.maps.nav.FreeDriveCameraPolicy
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MapRouteRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.util.Locale

/**
 * Renders Sahl Maps' live MapLibre Native vector map + TomTom live traffic overlay
 * directly onto Android Auto's car display Surface via a VirtualDisplay Presentation,
 * with 60fps smooth puck interpolation, zero-tail route slicing, free-drive 3D heading-up follow
 * with 10s auto-recenter, high-contrast Dark Emerald car theme, live alternative routes,
 * and a Sahl-styled Speed + Speed Limit HUD positioned strictly inside `stableArea`.
 */
class CarMapSurfaceRenderer(
    private val carContext: CarContext,
    private val app: SahlMapsApp
) : SurfaceCallback {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var rootFrame: FrameLayout? = null
    private var mapView: MapView? = null
    private var speedHudView: CarSpeedHudView? = null
    private var map: MapLibreMap? = null
    private var lastStableArea: Rect? = null
    private var lastVisibleArea: Rect? = null
    private val followController = FreeDriveCameraPolicy.FollowController()
    private var lastFramedPreviewRouteId: Long = -1L

    private val navFrameLoop = ChoreographerNavLoop { frame ->
        val mlMap = map ?: return@ChoreographerNavLoop
        followController.checkAutoRecenter(System.currentTimeMillis())
        runCatching {
            mlMap.getStyle { style ->
                if (!style.isFullyLoaded) return@getStyle
                MapRouteRenderer.updateUserLocation(
                    style,
                    frame.puckPoint,
                    frame.puckBearing,
                    frame.puckAccuracy,
                    frame.haloPulseScale
                )
                if (frame.isActiveNav) {
                    MapRouteRenderer.trimActiveRouteToPoint(
                        style,
                        frame.puckPoint,
                        frame.hintSegmentIndex
                    )
                }
            }
            if (followController.isFollowing) {
                val pos = CameraPosition.Builder()
                    .target(LatLng(frame.cameraTarget.lat, frame.cameraTarget.lon))
                    .zoom(frame.cameraZoom)
                    .bearing(frame.cameraBearing.toDouble())
                    .tilt(frame.cameraPitch)
                    .build()
                mlMap.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
            }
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
        val container = FrameLayout(carContext)
        val mv = MapView(carContext)
        mv.onCreate(null)
        mv.onStart()
        mv.onResume()
        container.addView(
            mv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val hud = CarSpeedHudView(carContext)
        val hudLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        )
        container.addView(hud, hudLp)
        pres.setContentView(container)
        pres.show()

        presentation = pres
        rootFrame = container
        mapView = mv
        speedHudView = hud

        val curState = app.navEngine.state.value
        hud.update(curState.speedKmh, curState.currentSpeedLimitKmh)
        positionSpeedHudInsideSafeArea(width, height)

        mv.getMapAsync { mlMap ->
            map = mlMap
            mlMap.uiSettings.isAttributionEnabled = false
            mlMap.uiSettings.isLogoEnabled = false
            refreshStyle()
            recenter()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        lastVisibleArea = Rect(visibleArea)
        val mv = mapView ?: return
        val mlMap = map ?: return
        val left = visibleArea.left
        val top = visibleArea.top
        val right = (mv.width - visibleArea.right).coerceAtLeast(0)
        val bottom = (mv.height - visibleArea.bottom).coerceAtLeast(0)
        mlMap.setPadding(left, top, right, bottom)
        positionSpeedHudInsideSafeArea(mv.width, mv.height)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        val container = rootFrame
        positionSpeedHudInsideSafeArea(container?.width ?: 0, container?.height ?: 0)
    }

    private fun positionSpeedHudInsideSafeArea(surfaceWidth: Int, surfaceHeight: Int) {
        val hud = speedHudView ?: return
        val safe = lastStableArea ?: lastVisibleArea ?: return
        val lp = (hud.layoutParams as? FrameLayout.LayoutParams) ?: return
        val w = surfaceWidth.takeIf { it > 0 } ?: rootFrame?.width ?: return
        val h = surfaceHeight.takeIf { it > 0 } ?: rootFrame?.height ?: return
        if (w <= 0 || h <= 0) return

        val marginPx = (12f * carContext.resources.displayMetrics.density).toInt()
        val rightInset = (w - safe.right).coerceAtLeast(0)
        val bottomInset = (h - safe.bottom).coerceAtLeast(0)
        val nextRight = rightInset + marginPx
        val nextBottom = bottomInset + marginPx
        if (lp.rightMargin != nextRight || lp.bottomMargin != nextBottom) {
            lp.gravity = Gravity.BOTTOM or Gravity.END
            lp.rightMargin = nextRight
            lp.bottomMargin = nextBottom
            hud.layoutParams = lp
        }
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        followController.onManualPan(System.currentTimeMillis())
        map?.scrollBy(-distanceX, -distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val mlMap = map ?: return
        followController.onManualPan(System.currentTimeMillis())
        val curZoom = mlMap.cameraPosition.zoom
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        mlMap.moveCamera(CameraUpdateFactory.zoomTo((curZoom + delta).coerceIn(3.0, 19.0)))
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurface()
    }

    private fun useDarkEmeraldOnCar(): Boolean =
        app.prefs.alwaysDarkOnCar || carContext.isDarkMode

    fun refreshStyle() {
        val mlMap = map ?: return
        val useDark = useDarkEmeraldOnCar()
        val theme = if (useDark) SahlMapStyles.MapTheme.DOHA_DUSK
            else SahlMapStyles.MapTheme.DAYLIGHT_CREAM
        val st = app.navEngine.state.value
        val styleJson = SahlMapStyles.buildStyleJson(
            theme = theme,
            showTraffic = st.showTraffic,
            tomtomApiKey = app.prefs.tomtomApiKey,
            labelLanguage = app.prefs.labelLanguage,
            systemDarkMode = useDark,
            highContrastCar = true
        )
        val showAlts = st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING
        val activeAlts = if (showAlts) st.alternatives else emptyList()
        mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            MapRouteRenderer.updateAvatarAppearance(
                style,
                app.prefs.navAvatarStyle,
                app.prefs.navAvatarColor
            )
            MapRouteRenderer.updateIncidents(style, st.incidents)
            MapRouteRenderer.updateRoadReports(style, st.roadReports)
            MapRouteRenderer.updateUserLocation(style, st.displayLocation, st.bearingDegrees, st.accuracyMeters)
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex,
                snappedPoint = if (st.mode == NavMode.NAVIGATING) st.displayLocation else null
            )
            MapRouteRenderer.updateAlternativeEtaPills(
                style = style,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                isDark = useDark
            ) { alt, _, isSelected ->
                formatCarEtaPill(st.alternatives, st.selectedRouteIndex, alt, isSelected)
            }
        }
    }

    fun recenter() {
        followController.onRecenter()
        val st = app.navEngine.state.value
        animateCarCamera(st)
    }

    fun zoomBy(delta: Double) {
        val mlMap = map ?: return
        followController.onManualPan(System.currentTimeMillis())
        val targetZoom = (mlMap.cameraPosition.zoom + delta).coerceIn(3.0, 19.0)
        mlMap.animateCamera(CameraUpdateFactory.zoomTo(targetZoom), 250)
    }

    private fun renderNavState(st: NavState) {
        speedHudView?.update(st.speedKmh, st.currentSpeedLimitKmh)
        val mlMap = map ?: return
        val isNav = st.mode == NavMode.NAVIGATING
        val isPreview = st.mode == NavMode.PREVIEW
        val showAlts = isPreview || isNav
        val activeAlts = if (showAlts) st.alternatives else emptyList()
        val useDark = useDarkEmeraldOnCar()
        val upcomingManeuverPoint = if (isNav) {
            st.currentStep?.takeIf {
                it.maneuver != ManeuverKind.ARRIVE && it.maneuver != ManeuverKind.DEPART
            }?.point
        } else null
        followController.checkAutoRecenter(System.currentTimeMillis())
        navFrameLoop.onLocationFix(
            target = st.displayLocation,
            targetBearing = st.bearingDegrees,
            targetAccuracy = st.accuracyMeters,
            speedKmh = st.speedKmh.toFloat(),
            routePoints = st.route?.points,
            hintSegmentIndex = st.traversedPointIndex,
            isActiveNav = isNav,
            distanceToNextStepMeters = st.distanceToNextStepMeters,
            upcomingManeuver = st.currentStep?.maneuver
        )
        mlMap.getStyle { style ->
            MapRouteRenderer.updateIncidents(style, st.incidents)
            MapRouteRenderer.updateRoadReports(style, st.roadReports)
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex,
                snappedPoint = if (isNav) st.displayLocation else null
            )
            MapRouteRenderer.updateAlternativeEtaPills(
                style = style,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                isDark = useDark
            ) { alt, _, isSelected ->
                formatCarEtaPill(st.alternatives, st.selectedRouteIndex, alt, isSelected)
            }
            MapRouteRenderer.updateTurnArrow(
                style = style,
                maneuverPoint = upcomingManeuverPoint,
                distanceToStepMeters = st.distanceToNextStepMeters,
                hintSegmentIndex = st.traversedPointIndex
            )
        }
        if (isPreview && st.route != null && st.routeId != lastFramedPreviewRouteId) {
            lastFramedPreviewRouteId = st.routeId
            fitPreviewBounds(mlMap, st.route.points)
        } else if (followController.isFollowing && !isPreview && !isNav) {
            animateCarCamera(st)
        }
    }

    private fun formatCarEtaPill(
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        alt: RoutePlan,
        isSelected: Boolean
    ): String {
        val dur = Formatters.formatDuration(carContext, alt.travelTimeSeconds)
        if (isSelected) {
            return carContext.getString(R.string.eta_pill_fastest_fmt, dur)
        }
        val activeSec = alternatives.getOrNull(selectedIndex)?.travelTimeSeconds
            ?: alternatives.firstOrNull()?.travelTimeSeconds
            ?: alt.travelTimeSeconds
        val isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true)
        return AlternativeRoutePolicy.formatDeltaLabel(
            altTravelSeconds = alt.travelTimeSeconds,
            activeTravelSeconds = activeSec,
            isArabic = isArabic
        )
    }

    private fun fitPreviewBounds(mlMap: MapLibreMap, points: List<com.sahl.maps.data.GeoPoint>) {
        if (points.size < 2) return
        val mv = mapView ?: return
        if (mv.width <= 0 || mv.height <= 0) return
        val builder = LatLngBounds.Builder()
        points.forEach { builder.include(LatLng(it.lat, it.lon)) }
        runCatching {
            mlMap.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 72), 450)
        }
    }

    private fun animateCarCamera(st: NavState) {
        if (st.mode == NavMode.NAVIGATING) {
            val (zoom, tilt) = MapRouteRenderer.navAdaptiveCamera(
                speedKmh = st.speedKmh.toFloat(),
                distanceToNextStepMeters = st.distanceToNextStepMeters,
                upcomingManeuver = st.currentStep?.maneuver
            )
            navFrameLoop.snapCameraTo(
                point = st.displayLocation,
                bearing = st.bearingDegrees,
                zoom = zoom,
                pitch = tilt
            )
            return
        }
        // Free-drive 3D heading-up follow with speed-adaptive zoom & mild tilt
        val profile = FreeDriveCameraPolicy.cameraForSpeed(st.speedKmh.toFloat())
        val pos = CameraPosition.Builder()
            .target(LatLng(st.displayLocation.lat, st.displayLocation.lon))
            .zoom(profile.zoom)
            .bearing(st.bearingDegrees.toDouble())
            .tilt(profile.tilt)
            .build()
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
    }

    private fun releaseSurface() {
        navFrameLoop.cancel()
        mapView?.let { mv ->
            mv.onPause()
            mv.onStop()
            mv.onDestroy()
        }
        mapView = null
        speedHudView = null
        rootFrame = null
        map = null
        lastStableArea = null
        lastVisibleArea = null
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
