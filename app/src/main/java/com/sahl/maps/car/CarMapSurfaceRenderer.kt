package com.sahl.maps.car

import android.app.Presentation
import android.content.Context
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.RoutePlan
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.nav.AlternativeRoutePolicy
import com.sahl.maps.nav.CameraAlertEngine
import com.sahl.maps.nav.FreeDriveCameraPolicy
import com.sahl.maps.ui.ChoreographerNavLoop
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.HorizonHazePolicy
import com.sahl.maps.ui.MapRouteRenderer
import com.sahl.maps.ui.NavFrameThrottlePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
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
    private val app: SahlMapsApp,
    private val isCluster: Boolean = false
) : SurfaceCallback {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var rootFrame: FrameLayout? = null
    private var mapView: MapView? = null
    private var horizonHazeView: View? = null
    private var speedHudView: CarSpeedHudView? = null
    private var trafficBarView: CarRouteTrafficBarView? = null
    private var map: MapLibreMap? = null
    private var lastStableArea: Rect? = null
    private var lastVisibleArea: Rect? = null
    private var lastMode: NavMode = NavMode.EXPLORE
    private var lastCameraRouteId: Long? = null
    private var isOverviewMode: Boolean = false
    internal val isOverviewModeActive: Boolean get() = isOverviewMode
    private var isPanMode: Boolean = false
    private var isInternalCameraMove: Boolean = false
    private var hostVisible: Boolean = true
    private var carMapStarted: Boolean = false
    private var carMapResumed: Boolean = false
    private var carConnectivityMonitor: com.sahl.maps.ui.NetworkConnectivityMonitor? = null
    private var lastStyleLoadFailed: Boolean = false
    private var hasAutoCenteredOnFirstFix: Boolean = false
    private var destinationPulseAnimator: android.animation.ValueAnimator? = null
    private var destinationPulsePhase: Float = 0f
    private var destinationPulseActive: Boolean = false
    private var destinationPulseStartedMs: Long = 0L
    private var lastDestinationPulsePushMs: Long = 0L
    private var lastAppliedMaxFps: Int = -1
    private val followController = FreeDriveCameraPolicy.FollowController()
    private var lastFramedPreviewRouteId: Long = -1L
    private var activeStyleChain: List<SahlMapStyles.ResolvedStyleSource> = emptyList()
    private var activeStyleChainIndex: Int = 0
    private var activeStyleChainIsDark: Boolean = true
    private var activeStyleLoadGen: Int = 0
    private var lastCarStyleKey: String = ""
    private var lastRenderedIncidentsRef: List<com.sahl.maps.data.TrafficIncident>? = null
    private var lastRenderedReportsRef: List<com.sahl.maps.data.RoadReport>? = null
    private var lastRenderedSignalsKey: String = ""
    private var lastRenderedBumpsKey: String = ""
    private var lastRenderedSavedPinsKey: String = ""
    private var lastOrderedRouteLayerSig: String = ""
    private var carCameraRefreshJob: Job? = null
    private var hazeIsDark: Boolean = true
    private var lastThemeCheckElapsedMs: Long = 0L
    private val maneuverZoom = com.sahl.maps.nav.ManeuverZoomPolicy.Controller()

    private val navFrameLoop = ChoreographerNavLoop(
        minFrameIntervalMs = if (isCluster) 50L else app.prefs.resolveBaseFrameIntervalMs(isCarSurface = true),
        cameraTargetProvider = maneuverZoom,
        enableScreenOffFallback = true
    ) { frame ->
        val mlMap = map ?: return@ChoreographerNavLoop
        if (!hostVisible) return@ChoreographerNavLoop
        val justAutoRecentered = followController.checkAutoRecenter(System.currentTimeMillis())
        if (justAutoRecentered && (lastMode == NavMode.NAVIGATING || lastMode == NavMode.EXPLORE) && !isOverviewMode && !isPanMode) {
            triggerCarCameraSwoop(mlMap, durationMs = 680L, resetLiveCameraTarget = true)
        }
        runCatching {
            // Drive both active navigation and Android Auto free-drive camera through the single
            // VSync ChoreographerNavLoop so puck and camera stay locked on one clock (never fights
            // PREVIEW fitBounds() or ARRIVED state).
            val shouldDriveCamera = (frame.isActiveNav && lastMode == NavMode.NAVIGATING) ||
                (frame.isFreeDriveFollow && lastMode == NavMode.EXPLORE)
            val drivingCamera = followController.isFollowing && shouldDriveCamera && !isOverviewMode && !isPanMode
            val camPos = mlMap.cameraPosition
            val relYawDeg = if (drivingCamera) {
                frame.relativeYawDeg
            } else {
                com.sahl.maps.data.VehicleTurntableCatalog.computeRelativeYawDeg(
                    camPos.bearing.toFloat(),
                    frame.puckBearing
                )
            }
            val effectivePitch = if (drivingCamera) frame.cameraPitch else camPos.tilt
            mlMap.getStyle { style ->
                if (!style.isFullyLoaded) return@getStyle
                MapRouteRenderer.updateUserLocation(
                    style = style,
                    point = frame.puckPoint,
                    bearingDeg = frame.puckBearing,
                    accuracyMeters = frame.puckAccuracy,
                    haloPulseScale = frame.haloPulseScale,
                    relativeYawDeg = relYawDeg,
                    cameraPitch = effectivePitch
                )
                if (frame.isActiveNav) {
                    MapRouteRenderer.trimActiveRouteToPoint(
                        style = style,
                        point = frame.puckPoint,
                        hintSegmentIndex = frame.hintSegmentIndex,
                        knownAlongMeters = frame.alongRouteMeters
                    )
                }
            }
            if (drivingCamera) {
                val pos = CameraPosition.Builder()
                    .target(LatLng(frame.cameraTarget.lat, frame.cameraTarget.lon))
                    .zoom(frame.cameraZoom)
                    .bearing(frame.cameraBearing.toDouble())
                    .tilt(frame.cameraPitch)
                    .build()
                isInternalCameraMove = true
                try {
                    mlMap.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
                } finally {
                    isInternalCameraMove = false
                }
            }
            mapView?.invalidate()
        }
    }

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        scope.launch {
            app.navEngine.state.collectLatest { st ->
                renderNavState(st)
            }
        }
        scope.launch {
            app.cameraStore.camerasRevision.collectLatest { rev ->
                if (rev <= 0L || !hostVisible) return@collectLatest
                map?.getStyle { style ->
                    refreshCarCamerasAsync(style)
                }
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
        val pCtx = pres.context
        val container = FrameLayout(pCtx).apply {
            // AA visibleArea/stableArea rects use physical screen coordinates; keep
            // container LTR so Gravity.START/END align with computed left/right margins.
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        // textureMode(true) prevents SurfaceView Z-order / black-frame flicker inside VirtualDisplay Presentation
        val mvOptions = MapLibreMapOptions.createFromAttributes(pCtx).textureMode(true)
        val mv = MapView(pCtx, mvOptions)
        container.addView(
            mv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val carDensity = pCtx.resources.displayMetrics.density
        val haze = View(pCtx).apply {
            alpha = 0f
            visibility = View.INVISIBLE
            isClickable = false
            isFocusable = false
        }
        container.addView(
            haze,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                HorizonHazePolicy.computeCarHazeHeightPx(height, carDensity),
                Gravity.TOP
            )
        )

        var hud: CarSpeedHudView? = null
        var trafficBar: CarRouteTrafficBarView? = null
        if (!isCluster) {
            val hView = CarSpeedHudView(pCtx)
            val hudLp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            )
            container.addView(hView, hudLp)
            hud = hView

            val tView = CarRouteTrafficBarView(pCtx)
            val trafficBarLp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            )
            container.addView(tView, trafficBarLp)
            trafficBar = tView
        }
        container.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if ((r - l) != (oldR - oldL) || (b - t) != (oldB - oldT)) {
                updateCarHorizonHazeSize(b - t)
                positionSpeedHudInsideSafeArea(r - l, b - t)
            }
        }
        val useDark = useDarkEmeraldOnCar()
        val landColor = resolveSurfaceLandColor(useDark, app.prefs.darkMapContrast)
        pres.window?.setBackgroundDrawable(ColorDrawable(landColor))
        container.setBackgroundColor(landColor)
        mv.setBackgroundColor(landColor)
        syncMapLibreConnectivity(null)
        carConnectivityMonitor?.stop()
        carConnectivityMonitor = com.sahl.maps.ui.NetworkConnectivityMonitor(app) { online ->
            if (!online) return@NetworkConnectivityMonitor
            scope.launch {
                syncMapLibreConnectivity(true)
                val ml = map ?: return@launch
                if (hostVisible && shouldRetryStyleOnRecovery(
                        styleFullyLoaded = ml.style?.isFullyLoaded == true,
                        lastStyleLoadFailed = lastStyleLoadFailed,
                        activeStyleChainIndex = activeStyleChainIndex
                    )
                ) {
                    refreshStyle(force = true)
                } else {
                    ml.triggerRepaint()
                    mapView?.invalidate()
                }
            }
        }.also { it.start() }
        mv.onCreate(null)
        pres.setContentView(container)
        pres.show()
        if (hostVisible) {
            navFrameLoop.setHostActive(true)
            mv.onStart()
            carMapStarted = true
            mv.onResume()
            carMapResumed = true
        } else {
            navFrameLoop.setHostActive(false)
        }

        presentation = pres
        rootFrame = container
        mapView = mv
        horizonHazeView = haze
        speedHudView = hud
        trafficBarView = trafficBar

        val curState = app.navEngine.state.value
        hazeIsDark = useDark
        haze.background = HorizonHazePolicy.createDrawable(useDark, isCarSurface = true, darkContrast = app.prefs.darkMapContrast)
        hud?.setDarkTheme(useDark)
        trafficBar?.setDarkTheme(useDark)
        hud?.update(
            speedKmh = curState.speedKmh,
            speedLimitKmh = curState.currentSpeedLimitKmh,
            route = curState.route,
            traversedPointIndex = curState.traversedPointIndex,
            isNavigating = curState.mode == NavMode.NAVIGATING
        )
        trafficBar?.update(
            route = curState.route,
            traversedPointIndex = curState.traversedPointIndex,
            isNavigating = curState.mode == NavMode.NAVIGATING
        )
        positionSpeedHudInsideSafeArea(width, height)

        mv.addOnDidFailLoadingMapListener { _ ->
            if (mapView === mv) {
                lastStyleLoadFailed = true
                advanceCarStyleFallback(mv)
            }
        }
        mv.getMapAsync { mlMap ->
            if (mapView !== mv) return@getMapAsync
            map = mlMap
            mlMap.uiSettings.isAttributionEnabled = false
            mlMap.uiSettings.isLogoEnabled = false
            mlMap.uiSettings.isCompassEnabled = false
            mlMap.addOnCameraMoveListener {
                val camPos = mlMap.cameraPosition
                updateCarHorizonHaze(camPos.tilt)
                if (!isInternalCameraMove) {
                    mlMap.getStyle { style ->
                        if (style.isFullyLoaded) {
                            MapRouteRenderer.updateVehicleCameraPerspective(style, camPos.bearing.toFloat(), camPos.tilt)
                        }
                    }
                }
            }
            mlMap.addOnCameraIdleListener {
                val camPos = mlMap.cameraPosition
                updateCarHorizonHaze(camPos.tilt)
                mlMap.getStyle { style ->
                    if (style.isFullyLoaded) {
                        MapRouteRenderer.updateVehicleCameraPerspective(style, camPos.bearing.toFloat(), camPos.tilt)
                    }
                }
            }
            updateCarHorizonHaze(mlMap.cameraPosition.tilt)
            applyCarMaxFps(mlMap, isActiveTurnOrSwoop = false)
            applyVisibleAreaPadding(mlMap, mv)
            app.prefs.unregisterOnChangeListener(prefsChangeListener)
            app.prefs.registerOnChangeListener(prefsChangeListener)
            if (hostVisible && app.navEngine.state.value.hasLocationFix) {
                navFrameLoop.setHostActive(true)
            }
            refreshStyle()
            recenter()
            if (app.navEngine.state.value.hasLocationFix) {
                hasAutoCenteredOnFirstFix = true
            }
        }
    }

    private fun syncMapLibreConnectivity(online: Boolean?) {
        runCatching {
            org.maplibre.android.net.ConnectivityReceiver.instance(app).setConnected(online)
        }
    }

    fun setHostVisible(visible: Boolean) {
        if (hostVisible == visible) return
        hostVisible = visible
        if (!visible) {
            navFrameLoop.setHostActive(false)
            speedHudView?.setHostActive(false)
        }
        syncDestinationPulseAnimator()
        val mv = mapView ?: return
        if (visible) {
            syncMapLibreConnectivity(online = carConnectivityMonitor?.isOnline ?: true)
            navFrameLoop.setBaseMinFrameIntervalMs(
                if (isCluster) 50L else app.prefs.resolveBaseFrameIntervalMs(isCarSurface = true)
            )
            map?.let { applyCarMaxFps(it, isActiveTurnOrSwoop = navFrameLoop.isSwoopActive) }
            navFrameLoop.setHostActive(true)
            if (!carMapStarted) {
                mv.onStart()
                carMapStarted = true
            }
            if (!carMapResumed) {
                mv.onResume()
                carMapResumed = true
            }
            if (shouldRetryStyleOnRecovery(
                    styleFullyLoaded = map?.style?.isFullyLoaded == true,
                    lastStyleLoadFailed = lastStyleLoadFailed,
                    activeStyleChainIndex = activeStyleChainIndex
                )
            ) {
                refreshStyle(force = true)
            }
            speedHudView?.setHostActive(true)
            val cur = app.navEngine.state.value
            lastMode = cur.mode
            speedHudView?.update(
                speedKmh = cur.speedKmh,
                speedLimitKmh = cur.currentSpeedLimitKmh,
                route = cur.route,
                traversedPointIndex = cur.traversedPointIndex,
                isNavigating = cur.mode == NavMode.NAVIGATING
            )
            trafficBarView?.update(
                route = cur.route,
                traversedPointIndex = cur.traversedPointIndex,
                isNavigating = cur.mode == NavMode.NAVIGATING
            )
            positionSpeedHudInsideSafeArea(rootFrame?.width ?: 0, rootFrame?.height ?: 0)
            recenter()
            map?.triggerRepaint()
            mv.invalidate()
        } else {
            if (carMapResumed) {
                mv.onPause()
                carMapResumed = false
            }
            if (carMapStarted) {
                mv.onStop()
                carMapStarted = false
            }
        }
    }

    fun setPanMode(inPanMode: Boolean) {
        isPanMode = inPanMode
        if (inPanMode) {
            followController.onManualPan(System.currentTimeMillis())
        } else {
            recenter()
        }
    }

    fun toggleOverviewMode(): Boolean {
        val mlMap = map ?: return isOverviewMode
        val st = app.navEngine.state.value
        isOverviewMode = !isOverviewMode
        if (isOverviewMode && st.route != null) {
            fitPreviewBounds(mlMap, st.route.points)
        } else {
            recenter()
        }
        return isOverviewMode
    }

    private fun applyVisibleAreaPadding(mlMap: MapLibreMap, mv: MapView) {
        if (mv.width <= 0 || mv.height <= 0) return
        val isNav = lastMode == NavMode.NAVIGATING && !isOverviewMode
        val plan = computeSafeCarPadding(
            visibleArea = lastVisibleArea,
            stableArea = lastStableArea,
            surfaceWidth = mv.width,
            surfaceHeight = mv.height,
            isNavigating = isNav
        ) ?: return
        mlMap.setPadding(plan.left, plan.top, plan.right, plan.bottom)
        val density = (presentation?.context ?: carContext).resources.displayMetrics.density
        val lat = app.navEngine.state.value.displayLocation.lat
        maneuverZoom.updateViewport(
            maxPuckOffsetPx = plan.maxPuckOffsetPx,
            density = density,
            latitudeDeg = lat
        )
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        lastVisibleArea = Rect(visibleArea)
        val mv = mapView ?: return
        val mlMap = map ?: return
        applyVisibleAreaPadding(mlMap, mv)
        positionSpeedHudInsideSafeArea(mv.width, mv.height)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        val mv = mapView
        val mlMap = map
        if (mv != null && mlMap != null) {
            applyVisibleAreaPadding(mlMap, mv)
        }
        val container = rootFrame
        positionSpeedHudInsideSafeArea(container?.width ?: 0, container?.height ?: 0)
    }

    private fun positionSpeedHudInsideSafeArea(surfaceWidth: Int, surfaceHeight: Int) {
        val w = surfaceWidth.takeIf { it > 0 } ?: rootFrame?.width ?: return
        val h = surfaceHeight.takeIf { it > 0 } ?: rootFrame?.height ?: return
        if (w <= 0 || h <= 0) return
        val safe = resolveSafeHudArea(lastVisibleArea, lastStableArea, w, h) ?: return

        val density = (presentation?.context ?: carContext).resources.displayMetrics.density
        val marginPx = (HUD_EDGE_MARGIN_DP * density).toInt()

        val hud = speedHudView
        val lp = hud?.layoutParams as? FrameLayout.LayoutParams
        if (hud != null && lp != null) {
            val shouldShow = (lastMode == NavMode.NAVIGATING || lastMode == NavMode.EXPLORE) &&
                safe.width() >= (220f * density)
            hud.visibility = if (shouldShow) View.VISIBLE else View.GONE
            if (shouldShow) {
                val (nextRight, nextBottom) = computeSpeedHudMargins(safe, w, h, marginPx)
                if (lp.gravity != (Gravity.BOTTOM or Gravity.END) ||
                    lp.leftMargin != 0 ||
                    lp.topMargin != 0 ||
                    lp.rightMargin != nextRight ||
                    lp.bottomMargin != nextBottom
                ) {
                    lp.gravity = Gravity.BOTTOM or Gravity.END
                    lp.leftMargin = 0
                    lp.topMargin = 0
                    lp.rightMargin = nextRight
                    lp.bottomMargin = nextBottom
                    hud.layoutParams = lp
                }
            }
        }

        val bar = trafficBarView
        val barLp = bar?.layoutParams as? FrameLayout.LayoutParams
        if (bar != null && barLp != null) {
            val showBar = lastMode == NavMode.NAVIGATING &&
                bar.hasActiveRoute &&
                safe.width() >= (280f * density)
            bar.visibility = if (showBar) View.VISIBLE else View.GONE
            if (showBar) {
                val (nextLeft, nextBottom) = computeTrafficBarMargins(safe, w, h, marginPx)
                if (barLp.gravity != (Gravity.BOTTOM or Gravity.START) ||
                    barLp.leftMargin != nextLeft ||
                    barLp.topMargin != 0 ||
                    barLp.rightMargin != 0 ||
                    barLp.bottomMargin != nextBottom
                ) {
                    barLp.gravity = Gravity.BOTTOM or Gravity.START
                    barLp.leftMargin = nextLeft
                    barLp.topMargin = 0
                    barLp.rightMargin = 0
                    barLp.bottomMargin = nextBottom
                    bar.layoutParams = barLp
                }
            }
        }
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        navFrameLoop.cancelCameraSwoop()
        followController.onManualPan(System.currentTimeMillis())
        map?.scrollBy(-distanceX, -distanceY)
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        navFrameLoop.cancelCameraSwoop()
        followController.onManualPan(System.currentTimeMillis())
        val mlMap = map ?: return
        val dx = (velocityX * 0.14f).coerceIn(-600f, 600f)
        val dy = (velocityY * 0.14f).coerceIn(-600f, 600f)
        mlMap.scrollBy(dx, dy, 350L)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        val mlMap = map ?: return
        navFrameLoop.cancelCameraSwoop()
        followController.onManualPan(System.currentTimeMillis())
        val curZoom = mlMap.cameraPosition.zoom
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        val newZoom = (curZoom + delta).coerceIn(3.0, 19.0)
        if (focusX > 0f && focusY > 0f && focusX.isFinite() && focusY.isFinite()) {
            val focalScreen = PointF(focusX, focusY)
            val beforeGeo = runCatching { mlMap.projection.fromScreenLocation(focalScreen) }.getOrNull()
            if (beforeGeo != null) {
                mlMap.moveCamera(CameraUpdateFactory.zoomTo(newZoom))
                val afterGeo = runCatching { mlMap.projection.fromScreenLocation(focalScreen) }.getOrNull()
                val curTarget = mlMap.cameraPosition.target
                if (afterGeo != null && curTarget != null) {
                    val shiftedLat = (curTarget.latitude + (beforeGeo.latitude - afterGeo.latitude)).coerceIn(-85.0, 85.0)
                    val shiftedLon = curTarget.longitude + (beforeGeo.longitude - afterGeo.longitude)
                    mlMap.moveCamera(CameraUpdateFactory.newLatLng(LatLng(shiftedLat, shiftedLon)))
                }
                return
            }
        }
        mlMap.moveCamera(CameraUpdateFactory.zoomTo(newZoom))
    }

    override fun onClick(x: Float, y: Float) {
        val mlMap = map ?: return
        runCatching {
            val pt = PointF(x, y)
            val density = (presentation?.context ?: carContext).resources.displayMetrics.density
            val tolPx = AlternativeRoutePolicy.TAP_TOLERANCE_DP * density
            val tapBox = android.graphics.RectF(x - tolPx, y - tolPx, x + tolPx, y + tolPx)
            val st = app.navEngine.state.value

            if ((st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) && st.alternatives.size > 1) {
                val reengageFollowIfNav = {
                    if (st.mode == NavMode.NAVIGATING) {
                        isOverviewMode = false
                        isPanMode = false
                        followController.onRecenter()
                    }
                }
                val pillHits = mlMap.queryRenderedFeatures(
                    tapBox,
                    MapRouteRenderer.LYR_ALT_ETA_PILLS,
                    MapRouteRenderer.LYR_ALT_FORK_DOT
                )
                val pillIdx = pillHits.firstOrNull()?.getNumberProperty("routeIndex")?.toInt()
                if (pillIdx != null && pillIdx in st.alternatives.indices && pillIdx != st.selectedRouteIndex) {
                    app.navEngine.selectAlternativeRoute(pillIdx)
                    reengageFollowIfNav()
                    return@runCatching
                }

                val lineHits = mlMap.queryRenderedFeatures(
                    tapBox,
                    MapRouteRenderer.LYR_ALT_ROUTES,
                    MapRouteRenderer.LYR_ALT_ROUTES_CASING
                )
                val lineIdx = lineHits.firstOrNull()?.getNumberProperty("routeIndex")?.toInt()
                if (lineIdx != null && lineIdx in st.alternatives.indices && lineIdx != st.selectedRouteIndex) {
                    app.navEngine.selectAlternativeRoute(lineIdx)
                    reengageFollowIfNav()
                    return@runCatching
                }

                val latLng = mlMap.projection.fromScreenLocation(pt)
                val tapGeo = com.sahl.maps.data.GeoPoint(latLng.latitude, latLng.longitude)
                val metersPerPx = mlMap.projection.getMetersPerPixelAtLatitude(latLng.latitude)
                val maxDistMeters = AlternativeRoutePolicy.screenMetersTolerance(
                    metersPerPixel = metersPerPx,
                    tolerancePx = tolPx.toDouble(),
                    minMeters = if (st.mode == NavMode.NAVIGATING) 60.0 else 120.0
                )
                val bestIdx = AlternativeRoutePolicy.findTappedAlternativeIndex(
                    tapPoint = tapGeo,
                    alternatives = st.alternatives,
                    selectedIndex = st.selectedRouteIndex,
                    maxDistanceMeters = maxDistMeters,
                    activeRoute = st.route
                )
                if (bestIdx >= 0) {
                    app.navEngine.selectAlternativeRoute(bestIdx)
                    reengageFollowIfNav()
                    return@runCatching
                }
            }

            val incHits = mlMap.queryRenderedFeatures(pt, MapRouteRenderer.LYR_INCIDENTS)
            val incId = incHits.firstOrNull()?.getStringProperty("id")
            if (incId != null) {
                val inc = st.incidents.firstOrNull { it.id == incId }
                if (inc != null) {
                    CarToast.makeText(carContext, inc.description, CarToast.LENGTH_SHORT).show()
                    return@runCatching
                }
            }
            val repHits = mlMap.queryRenderedFeatures(pt, MapRouteRenderer.LYR_REPORTS)
            val repId = repHits.firstOrNull()?.getStringProperty("id")
            if (repId != null) {
                val rep = st.roadReports.firstOrNull { it.id == repId }
                if (rep != null) {
                    CarToast.makeText(carContext, app.navEngine.hazardLabel(rep.kind), CarToast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val prefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MapsPrefs.KEY_HIGH_FPS_MOTION -> {
                navFrameLoop.setBaseMinFrameIntervalMs(
                    if (isCluster) 50L else app.prefs.resolveBaseFrameIntervalMs(isCarSurface = true)
                )
                map?.let { applyCarMaxFps(it, isActiveTurnOrSwoop = navFrameLoop.isSwoopActive) }
            }
            MapsPrefs.KEY_MAP_BASE_ENGINE,
            MapsPrefs.KEY_MAP_THEME_MODE,
            MapsPrefs.KEY_THEME,
            MapsPrefs.KEY_LABEL_LANG,
            MapsPrefs.KEY_ALWAYS_DARK_ON_CAR -> refreshStyle()
            MapsPrefs.KEY_DARK_MAP_CONTRAST -> {
                horizonHazeView?.background = HorizonHazePolicy.createDrawable(
                    hazeIsDark,
                    isCarSurface = true,
                    darkContrast = app.prefs.darkMapContrast
                )
                map?.getStyle { style ->
                    MapRouteRenderer.applyLiveMapPalette(
                        style = style,
                        isDark = activeStyleChainIsDark,
                        darkContrast = app.prefs.darkMapContrast,
                        isCarSurface = true
                    )
                }
            }
            MapsPrefs.KEY_SPEED_CAMERAS,
            MapsPrefs.KEY_TRAFFIC_INCIDENTS -> {
                map?.getStyle { style ->
                    MapRouteRenderer.setOverlayVisibility(
                        style = style,
                        showIncidents = app.prefs.showTrafficIncidents,
                        showCameras = app.prefs.showSpeedCameras
                    )
                }
            }
            MapsPrefs.KEY_CAMERA_ICON_SCALE -> {
                map?.getStyle { style ->
                    MapRouteRenderer.updateCameraIconScale(style, app.prefs.cameraIconScale)
                }
            }
            MapsPrefs.KEY_VEHICLE_PUCK_STYLE,
            MapsPrefs.KEY_PUCK_SIZE_SCALE -> {
                map?.getStyle { style ->
                    MapRouteRenderer.updateVehiclePuck(
                        style = style,
                        puckStyle = app.prefs.vehiclePuckStyle,
                        isCarSurface = true,
                        isNavigating = lastMode == NavMode.NAVIGATING,
                        sizeScale = app.prefs.puckSizeScale
                    )
                }
            }
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        app.prefs.unregisterOnChangeListener(prefsChangeListener)
        releaseSurface()
    }

    /**
     * Auto (Sunrise–Sunset) on Android Auto follows the real sun at the car's position and
     * deliberately ignores `carContext.isDarkMode`, because many head units keep AA's system
     * chrome permanently dark, which used to force the Night map in broad daylight.
     */
    private fun useDarkEmeraldOnCar(): Boolean {
        if (app.prefs.alwaysDarkOnCar) return true
        val st = app.navEngine.state.value
        return SahlMapStyles.resolveIsDarkSolar(
            mode = app.prefs.mapThemeMode,
            systemDarkMode = carContext.isDarkMode,
            location = if (st.hasLocationFix) st.displayLocation else null,
            followSystemDark = false
        )
    }

    /** Re-evaluates the Auto theme at most once per [THEME_RECHECK_INTERVAL_MS] (sunrise/sunset crossing). */
    private fun maybeRefreshAutoTheme() {
        if (app.prefs.mapThemeMode != MapsPrefs.MapThemeMode.AUTO) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastThemeCheckElapsedMs < THEME_RECHECK_INTERVAL_MS) return
        lastThemeCheckElapsedMs = now
        if (map != null && useDarkEmeraldOnCar() != activeStyleChainIsDark) {
            refreshStyle()
        }
    }

    private fun effectiveShowTraffic(st: NavState): Boolean =
        st.showTraffic || (
            st.travelMode == com.sahl.maps.data.TravelMode.CAR &&
                st.mode == NavMode.EXPLORE &&
                CameraAlertEngine.isFreeDriveCoPilotSpeed(st.speedKmh)
            )

    private var lastEffectiveTraffic: Boolean? = null

    fun refreshStyle(force: Boolean = false) {
        val mlMap = map ?: return
        val mv = mapView ?: return
        val useDark = useDarkEmeraldOnCar()
        val theme = if (useDark) SahlMapStyles.MapTheme.DOHA_DUSK
            else SahlMapStyles.MapTheme.DAYLIGHT_CREAM
        val st = app.navEngine.state.value
        val showTrafficNow = effectiveShowTraffic(st)
        val styleKey = buildCarStyleKey(
            useDark = useDark,
            labelLanguage = app.prefs.labelLanguage.name,
            showTraffic = st.showTraffic,
            mapBaseEngine = app.prefs.mapBaseEngine.name,
            darkContrast = app.prefs.darkMapContrast.name,
            tomtomApiKeyHash = app.prefs.tomtomApiKey.hashCode()
        )
        if (!force && shouldSkipStyleReload(styleKey, lastCarStyleKey, mlMap.style?.isFullyLoaded == true)) {
            return
        }
        lastCarStyleKey = styleKey
        val landColor = resolveSurfaceLandColor(useDark, app.prefs.darkMapContrast)
        presentation?.window?.setBackgroundDrawable(ColorDrawable(landColor))
        rootFrame?.setBackgroundColor(landColor)
        mv.setBackgroundColor(landColor)
        lastEffectiveTraffic = showTrafficNow
        activeStyleChain = SahlMapStyles.buildStyleFallbackChain(
            theme = theme,
            showTraffic = showTrafficNow,
            tomtomApiKey = app.prefs.tomtomApiKey,
            labelLanguage = app.prefs.labelLanguage,
            systemDarkMode = useDark,
            highContrastCar = true,
            mapBaseEngine = app.prefs.mapBaseEngine,
            darkContrast = app.prefs.darkMapContrast
        )
        activeStyleChainIndex = 0
        activeStyleChainIsDark = useDark
        activeStyleLoadGen++
        hazeIsDark = useDark
        horizonHazeView?.background = HorizonHazePolicy.createDrawable(useDark, isCarSurface = true, darkContrast = app.prefs.darkMapContrast)
        updateCarHorizonHaze(mlMap.cameraPosition.tilt)
        speedHudView?.setDarkTheme(useDark)
        trafficBarView?.setDarkTheme(useDark)
        loadCarStyleCandidate(mlMap, mv, activeStyleLoadGen)
    }

    private fun refreshCarCamerasAsync(style: Style) {
        carCameraRefreshJob?.cancel()
        carCameraRefreshJob = scope.launch {
            val prepared = withContext(Dispatchers.Default) {
                val cams = app.cameraStore.getAllCamerasAsync()
                MapRouteRenderer.prepareCamerasForDisplay(cams)
            }
            if (mapView == null || !style.isFullyLoaded || map?.style !== style) return@launch
            MapRouteRenderer.updateCamerasPrepared(style, prepared)
            MapRouteRenderer.setOverlayVisibility(
                style = style,
                showIncidents = app.prefs.showTrafficIncidents,
                showCameras = app.prefs.showSpeedCameras
            )
            MapRouteRenderer.ensureCameraLayerOnTop(style)
        }
    }

    private fun advanceCarStyleFallback(mv: MapView) {
        val mlMap = map ?: return
        if (mapView !== mv) return
        if (activeStyleChainIndex + 1 >= activeStyleChain.size) return
        activeStyleChainIndex++
        loadCarStyleCandidate(mlMap, mv, activeStyleLoadGen)
    }

    private fun loadCarStyleCandidate(mlMap: MapLibreMap, mv: MapView, generation: Int) {
        val candidate = activeStyleChain.getOrNull(activeStyleChainIndex) ?: return
        val useDark = activeStyleChainIsDark
        val builder = when (candidate) {
            is SahlMapStyles.ResolvedStyleSource.VectorUri -> Style.Builder().fromUri(candidate.uri)
            is SahlMapStyles.ResolvedStyleSource.InlineJson -> Style.Builder().fromJson(candidate.json)
        }
        runCatching {
            mlMap.setStyle(builder) { style ->
                if (generation != activeStyleLoadGen || mapView !== mv || !style.isFullyLoaded) return@setStyle
                lastStyleLoadFailed = false
                if (candidate is SahlMapStyles.ResolvedStyleSource.VectorUri) {
                    MapRouteRenderer.polishTomTomVectorStyle(
                        style = style,
                        isDark = useDark,
                        isCarSurface = true,
                        darkContrast = app.prefs.darkMapContrast,
                        labelLanguage = app.prefs.labelLanguage
                    )
                } else {
                    MapRouteRenderer.applyLiveMapPalette(
                        style = style,
                        isDark = useDark,
                        darkContrast = app.prefs.darkMapContrast,
                        isCarSurface = true
                    )
                }
                hazeIsDark = useDark
                horizonHazeView?.background = HorizonHazePolicy.createDrawable(useDark, isCarSurface = true, darkContrast = app.prefs.darkMapContrast)
                updateCarHorizonHaze(mlMap.cameraPosition.tilt)
                resetOverlayDirtyKeys()
                val st = app.navEngine.state.value
                val showAlts = st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING
                val activeAlts = if (showAlts) st.alternatives else emptyList()
                // Render full-resolution 256x256 studio 3D puck sprite on Android Auto
                MapRouteRenderer.updateVehiclePuck(
                    style = style,
                    puckStyle = app.prefs.vehiclePuckStyle,
                    isCarSurface = true,
                    isNavigating = st.mode == NavMode.NAVIGATING,
                    sizeScale = app.prefs.puckSizeScale
                )
                lastRenderedIncidentsRef = st.incidents
                MapRouteRenderer.updateIncidents(style, st.incidents)
                lastRenderedReportsRef = st.roadReports
                MapRouteRenderer.updateRoadReports(style, st.roadReports)
                refreshCarCamerasAsync(style)
                val signalsKey = buildSignalsKey(showAlts, st.routeId, st.routeTrafficSignals.size)
                lastRenderedSignalsKey = signalsKey
                MapRouteRenderer.updateTrafficSignals(
                    style,
                    if (showAlts) st.routeTrafficSignals else emptyList()
                )
                val bumpsEnabled = app.prefs.speedBumpsEnabled
                val savedBumpsList = if (bumpsEnabled) app.savedBumps.getAll() else emptyList()
                val bumpsKey = buildBumpsKey(bumpsEnabled, st.routeId, st.routeSpeedBumps.size, savedBumpsList.size)
                lastRenderedBumpsKey = bumpsKey
                MapRouteRenderer.updateSpeedBumps(
                    style,
                    if (bumpsEnabled) {
                        com.sahl.maps.nav.RouteTrafficSignalEnricher.mergeBumps(
                            st.routeSpeedBumps,
                            savedBumpsList.map { it.point }
                        )
                    } else {
                        emptyList()
                    }
                )
                MapRouteRenderer.updateCameraIconScale(style, app.prefs.cameraIconScale)
                MapRouteRenderer.setOverlayVisibility(
                    style = style,
                    showIncidents = app.prefs.showTrafficIncidents,
                    showCameras = app.prefs.showSpeedCameras
                )
                val home = app.savedPlaces.home
                val work = app.savedPlaces.work
                val parked = app.savedPlaces.parkedCar
                lastRenderedSavedPinsKey = buildSavedPinsKey(home, work, parked)
                MapRouteRenderer.updateSavedPins(
                    style,
                    home,
                    work,
                    parked
                )
                val camPos = mlMap.cameraPosition
                MapRouteRenderer.updateUserLocation(
                    style = style,
                    point = st.displayLocation,
                    bearingDeg = st.bearingDegrees,
                    accuracyMeters = st.accuracyMeters,
                    relativeYawDeg = com.sahl.maps.data.VehicleTurntableCatalog.computeRelativeYawDeg(
                        camPos.bearing.toFloat(),
                        st.bearingDegrees
                    ),
                    cameraPitch = camPos.tilt
                )
                MapRouteRenderer.updateRoute(
                    style = style,
                    route = st.route,
                    alternatives = activeAlts,
                    selectedIndex = st.selectedRouteIndex,
                    traversedPointIndex = st.traversedPointIndex,
                    snappedPoint = if (st.mode == NavMode.NAVIGATING) st.displayLocation else null,
                    isDark = useDark,
                    activeRemainingTimeSeconds = if (st.mode == NavMode.NAVIGATING) st.remainingTimeSeconds else null
                )
                MapRouteRenderer.updateAlternativeEtaPills(
                    style = style,
                    alternatives = activeAlts,
                    selectedIndex = st.selectedRouteIndex,
                    isDark = useDark,
                    activeTraversedIndex = st.traversedPointIndex,
                    isNavigating = st.mode == NavMode.NAVIGATING,
                    snappedPoint = if (st.mode == NavMode.NAVIGATING) st.displayLocation else null,
                    activeRemainingTimeSeconds = if (st.mode == NavMode.NAVIGATING) st.remainingTimeSeconds else null
                ) { alt, _, isSelected ->
                    formatCarEtaPill(st.alternatives, st.selectedRouteIndex, alt, isSelected)
                }
                val curStep = st.currentStep
                val nextStep = st.nextStep
                val turnPt = if (st.mode == NavMode.NAVIGATING) {
                    curStep?.takeIf { it.maneuver != ManeuverKind.ARRIVE && it.maneuver != ManeuverKind.DEPART }?.point
                } else null
                val showSplitArrow = st.mode == NavMode.NAVIGATING && curStep != null && nextStep != null &&
                    com.sahl.maps.nav.LaneGuidancePolicy.shouldIncludeNextStep(curStep, nextStep, st.speedKmh.toDouble()) &&
                    com.sahl.maps.nav.ManeuverZoomPolicy.isJunctionManeuver(nextStep.maneuver)
                MapRouteRenderer.updateTurnArrow(
                    style = style,
                    maneuverPoint = turnPt,
                    distanceToStepMeters = st.distanceToNextStepMeters,
                    hintSegmentIndex = st.traversedPointIndex,
                    maneuver = curStep?.maneuver,
                    nextManeuverPoint = if (showSplitArrow) nextStep?.point else null,
                    nextManeuver = if (showSplitArrow) nextStep?.maneuver else null,
                    showNextTurnArrow = showSplitArrow
                )
                lastOrderedRouteLayerSig = buildOrderSig(activeStyleLoadGen, st.routeId, activeAlts.size, st.mode)
                MapRouteRenderer.ensureAltRouteLayersOrdered(style)
                MapRouteRenderer.ensureRouteTrafficLayersOrdered(style)
                MapRouteRenderer.ensureCameraLayerOnTop(style)
                mlMap.triggerRepaint()
                mv.invalidate()
            }
        }
    }

    fun recenter() {
        isOverviewMode = false
        isPanMode = false
        followController.onRecenter()
        navFrameLoop.cancelCameraSwoop()
        val st = app.navEngine.state.value
        animateCarCamera(st, forceImmediateSnap = false)
    }

    fun zoomBy(delta: Double) {
        val mlMap = map ?: return
        navFrameLoop.cancelCameraSwoop()
        followController.onManualPan(System.currentTimeMillis())
        val targetZoom = (mlMap.cameraPosition.zoom + delta).coerceIn(3.0, 19.0)
        mlMap.animateCamera(CameraUpdateFactory.zoomTo(targetZoom), 250)
    }

    private fun renderNavState(st: NavState) {
        if (!hostVisible) {
            lastMode = st.mode
            return
        }
        val modeChanged = st.mode != lastMode
        lastMode = st.mode
        speedHudView?.update(
            speedKmh = st.speedKmh,
            speedLimitKmh = st.currentSpeedLimitKmh,
            route = st.route,
            traversedPointIndex = st.traversedPointIndex,
            isNavigating = st.mode == NavMode.NAVIGATING
        )
        val hadBarRoute = trafficBarView?.hasActiveRoute == true
        trafficBarView?.update(
            route = st.route,
            traversedPointIndex = st.traversedPointIndex,
            isNavigating = st.mode == NavMode.NAVIGATING
        )
        val hasBarRouteNow = trafficBarView?.hasActiveRoute == true
        if (st.routeId != lastCameraRouteId) {
            lastCameraRouteId = st.routeId
            maneuverZoom.reset()
        }
        if (modeChanged || hadBarRoute != hasBarRouteNow) {
            if (modeChanged && st.mode == NavMode.NAVIGATING) maneuverZoom.reset()
            positionSpeedHudInsideSafeArea(rootFrame?.width ?: 0, rootFrame?.height ?: 0)
            if (modeChanged) {
                val mv = mapView
                val ml = map
                if (mv != null && ml != null) applyVisibleAreaPadding(ml, mv)
            }
        }
        val mlMap = map ?: return
        val isNav = st.mode == NavMode.NAVIGATING
        val isPreview = st.mode == NavMode.PREVIEW
        val showAlts = isPreview || isNav
        val activeAlts = if (showAlts) st.alternatives else emptyList()
        maybeRefreshAutoTheme()
        val useDark = useDarkEmeraldOnCar()
        val upcomingManeuverPoint = if (isNav) {
            st.currentStep?.takeIf {
                it.maneuver != ManeuverKind.ARRIVE && it.maneuver != ManeuverKind.DEPART
            }?.point
        } else null
        val autoRecentered = followController.checkAutoRecenter(System.currentTimeMillis())

        // Refresh live traffic incidents periodically even when phone screen is locked on AA
        val showTrafficNow = effectiveShowTraffic(st)
        if (lastEffectiveTraffic != null && lastEffectiveTraffic != showTrafficNow) {
            mlMap.getStyle { style ->
                val toggledInPlace = style.isFullyLoaded &&
                    MapRouteRenderer.setTrafficLayerVisible(style, showTrafficNow)
                if (toggledInPlace) {
                    lastEffectiveTraffic = showTrafficNow
                } else {
                    refreshStyle(force = true)
                }
            }
        }
        if (showTrafficNow && st.hasLocationFix) {
            val c = st.displayLocation
            app.navEngine.refreshIncidentsIfDue(c.lon - 0.12, c.lat - 0.12, c.lon + 0.12, c.lat + 0.12)
        }

        val isFreeDrive = st.mode == NavMode.EXPLORE
        if (st.displayLocation.lat.isFinite()) {
            maneuverZoom.updateLatitude(st.displayLocation.lat)
        }
        navFrameLoop.onLocationFix(
            target = st.displayLocation,
            targetBearing = st.bearingDegrees,
            targetAccuracy = st.accuracyMeters,
            speedKmh = st.speedKmh.toFloat(),
            routePoints = st.route?.points,
            hintSegmentIndex = st.traversedPointIndex,
            isActiveNav = isNav,
            distanceToNextStepMeters = st.distanceToNextStepMeters,
            upcomingManeuver = st.currentStep?.maneuver,
            speedMps = st.speedMps,
            fixElapsedNanos = st.lastFixElapsedNanos,
            isFreeDriveFollow = isFreeDrive
        )
        if (st.hasLocationFix && !hasAutoCenteredOnFirstFix && st.mode == NavMode.EXPLORE && !isOverviewMode && !isPanMode) {
            hasAutoCenteredOnFirstFix = true
            animateCarCamera(st, forceImmediateSnap = true)
            mlMap.triggerRepaint()
            mapView?.invalidate()
        } else if ((isNav || isFreeDrive) && (modeChanged || (autoRecentered && !isOverviewMode && !isPanMode))) {
            triggerCarCameraSwoop(
                mlMap,
                durationMs = if (modeChanged) MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS else 680L,
                resetLiveCameraTarget = true
            )
        } else if (modeChanged && st.mode == NavMode.ARRIVED) {
            val destPoint = st.route?.destination?.point
            if (destPoint != null && destPoint.lat.isFinite() && destPoint.lon.isFinite()) {
                navFrameLoop.cancelCameraSwoop()
                val midLat = (st.displayLocation.lat + destPoint.lat) / 2.0
                val midLon = (st.displayLocation.lon + destPoint.lon) / 2.0
                val pos = CameraPosition.Builder()
                    .target(LatLng(midLat, midLon))
                    .zoom(18.0)
                    .tilt(30.0)
                    .build()
                runCatching { mlMap.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 800) }
            }
        }
        mlMap.getStyle { style ->
            if (modeChanged) {
                MapRouteRenderer.updateVehiclePuck(
                    style = style,
                    puckStyle = app.prefs.vehiclePuckStyle,
                    isCarSurface = true,
                    isNavigating = isNav,
                    sizeScale = app.prefs.puckSizeScale
                )
            }
            if (st.incidents !== lastRenderedIncidentsRef) {
                lastRenderedIncidentsRef = st.incidents
                MapRouteRenderer.updateIncidents(style, st.incidents)
            }
            if (st.roadReports !== lastRenderedReportsRef) {
                lastRenderedReportsRef = st.roadReports
                MapRouteRenderer.updateRoadReports(style, st.roadReports)
            }
            val signalsKey = buildSignalsKey(showAlts, st.routeId, st.routeTrafficSignals.size)
            if (signalsKey != lastRenderedSignalsKey) {
                lastRenderedSignalsKey = signalsKey
                MapRouteRenderer.updateTrafficSignals(
                    style,
                    if (showAlts) st.routeTrafficSignals else emptyList()
                )
            }
            val bumpsEnabled = app.prefs.speedBumpsEnabled
            val savedBumpsCount = if (bumpsEnabled) app.savedBumps.count() else 0
            val bumpsKey = buildBumpsKey(bumpsEnabled, st.routeId, st.routeSpeedBumps.size, savedBumpsCount)
            if (bumpsKey != lastRenderedBumpsKey) {
                lastRenderedBumpsKey = bumpsKey
                MapRouteRenderer.updateSpeedBumps(
                    style,
                    if (bumpsEnabled) {
                        com.sahl.maps.nav.RouteTrafficSignalEnricher.mergeBumps(
                            st.routeSpeedBumps,
                            app.savedBumps.getAll().map { it.point }
                        )
                    } else {
                        emptyList()
                    }
                )
            }
            val home = app.savedPlaces.home
            val work = app.savedPlaces.work
            val parked = app.savedPlaces.parkedCar
            val savedPinsKey = buildSavedPinsKey(home, work, parked)
            if (savedPinsKey != lastRenderedSavedPinsKey) {
                lastRenderedSavedPinsKey = savedPinsKey
                MapRouteRenderer.updateSavedPins(style, home, work, parked)
            }
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex,
                snappedPoint = if (isNav) st.displayLocation else null,
                isDark = useDark,
                activeRemainingTimeSeconds = if (isNav) st.remainingTimeSeconds else null
            )
            MapRouteRenderer.updateAlternativeEtaPills(
                style = style,
                alternatives = activeAlts,
                selectedIndex = st.selectedRouteIndex,
                isDark = useDark,
                activeTraversedIndex = st.traversedPointIndex,
                isNavigating = isNav,
                snappedPoint = if (isNav) st.displayLocation else null,
                activeRemainingTimeSeconds = if (isNav) st.remainingTimeSeconds else null
            ) { alt, _, isSelected ->
                formatCarEtaPill(st.alternatives, st.selectedRouteIndex, alt, isSelected)
            }
            val curStep = st.currentStep
            val nextStep = st.nextStep
            val showSplitArrow = isNav && curStep != null && nextStep != null &&
                com.sahl.maps.nav.LaneGuidancePolicy.shouldIncludeNextStep(curStep, nextStep, st.speedKmh.toDouble()) &&
                com.sahl.maps.nav.ManeuverZoomPolicy.isJunctionManeuver(nextStep.maneuver)
            MapRouteRenderer.updateTurnArrow(
                style = style,
                maneuverPoint = upcomingManeuverPoint,
                distanceToStepMeters = st.distanceToNextStepMeters,
                hintSegmentIndex = st.traversedPointIndex,
                maneuver = curStep?.maneuver,
                nextManeuverPoint = if (showSplitArrow) nextStep?.point else null,
                nextManeuver = if (showSplitArrow) nextStep?.maneuver else null,
                showNextTurnArrow = showSplitArrow
            )
            val activeTurnOrSwoop = navFrameLoop.isSwoopActive ||
                (isNav && st.distanceToNextStepMeters in 1..NavFrameThrottlePolicy.TURN_BOOST_DISTANCE_TO_STEP_M)
            applyCarMaxFps(mlMap, isActiveTurnOrSwoop = activeTurnOrSwoop)
            val orderSig = buildOrderSig(activeStyleLoadGen, st.routeId, activeAlts.size, st.mode)
            if (orderSig != lastOrderedRouteLayerSig) {
                lastOrderedRouteLayerSig = orderSig
                MapRouteRenderer.ensureAltRouteLayersOrdered(style)
                MapRouteRenderer.ensureRouteTrafficLayersOrdered(style)
                MapRouteRenderer.ensureCameraLayerOnTop(style)
            }
            val arrivingOrArrived = st.mode == NavMode.ARRIVED ||
                (isNav && st.remainingDistanceMeters in 1..300)
            updateDestinationPulseState(arrivingOrArrived, style)
        }
        if (isPreview && st.route != null && st.routeId != lastFramedPreviewRouteId) {
            lastFramedPreviewRouteId = st.routeId
            fitPreviewBounds(mlMap, st.route.points)
        }
        val screenOff = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        if (screenOff && st.hasLocationFix) {
            mlMap.triggerRepaint()
        }
    }

    private fun formatCarEtaPill(
        alternatives: List<RoutePlan>,
        selectedIndex: Int,
        alt: RoutePlan,
        isSelected: Boolean
    ): String {
        val st = app.navEngine.state.value
        val dur = Formatters.formatDuration(carContext, alt.travelTimeSeconds)
        if (isSelected) {
            return carContext.getString(R.string.eta_pill_fastest_fmt, dur)
        }
        val isNav = st.mode == NavMode.NAVIGATING
        val activeSec = if (isNav) {
            st.remainingTimeSeconds
        } else {
            alternatives.getOrNull(selectedIndex)?.travelTimeSeconds
                ?: alternatives.firstOrNull()?.travelTimeSeconds
                ?: alt.travelTimeSeconds
        }
        val deltaSec = AlternativeRoutePolicy.computeAltDeltaSeconds(
            alt = alt,
            activeRemainingSeconds = activeSec,
            snappedLocation = if (isNav) st.displayLocation else null,
            isNavigating = isNav
        )
        val isArabic = Formatters.isArabic(carContext)
        return AlternativeRoutePolicy.formatForkGateDeltaLabel(
            altTravelSeconds = activeSec + deltaSec,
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
        val padPx = (36f * carContext.resources.displayMetrics.density).toInt().coerceAtLeast(36)
        runCatching {
            mlMap.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), padPx), 450)
        }
    }

    private fun triggerCarCameraSwoop(
        mlMap: MapLibreMap,
        durationMs: Long = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS,
        resetLiveCameraTarget: Boolean = false
    ): Boolean {
        val cp = mlMap.cameraPosition
        val target = cp.target ?: return false
        runCatching { mlMap.cancelTransitions() }
        navFrameLoop.startCameraSwoopFrom(
            currentTarget = com.sahl.maps.data.GeoPoint(target.latitude, target.longitude),
            currentBearing = cp.bearing.toFloat(),
            currentZoom = cp.zoom,
            currentPitch = cp.tilt,
            durationMs = durationMs,
            resetLiveCameraTarget = resetLiveCameraTarget
        )
        return true
    }

    private fun animateCarCamera(st: NavState, forceImmediateSnap: Boolean = false) {
        val mlMap = map
        val isNav = st.mode == NavMode.NAVIGATING
        val isFreeDrive = st.mode == NavMode.EXPLORE
        val liveTarget = resolveRecenterPoint(st)
        navFrameLoop.onLocationFix(
            target = liveTarget,
            targetBearing = st.bearingDegrees,
            targetAccuracy = st.accuracyMeters,
            speedKmh = st.speedKmh.toFloat(),
            routePoints = if (isNav) st.route?.points else null,
            hintSegmentIndex = st.traversedPointIndex,
            isActiveNav = isNav,
            distanceToNextStepMeters = st.distanceToNextStepMeters,
            upcomingManeuver = st.currentStep?.maneuver,
            speedMps = st.speedMps,
            fixElapsedNanos = st.lastFixElapsedNanos,
            isFreeDriveFollow = isFreeDrive
        )
        if (isNav) {
            val target = maneuverZoom.target(
                speedKmh = st.speedKmh.toFloat(),
                distanceToNextStepMeters = st.distanceToNextStepMeters,
                upcomingManeuver = st.currentStep?.maneuver
            )
            if (!forceImmediateSnap && mlMap != null && triggerCarCameraSwoop(mlMap, durationMs = 680L, resetLiveCameraTarget = true)) {
                return
            }
            navFrameLoop.snapCameraTo(
                point = liveTarget,
                bearing = st.bearingDegrees,
                zoom = target.zoom,
                pitch = target.pitch
            )
            if (mlMap != null) {
                runCatching { mlMap.cancelTransitions() }
                val pos = CameraPosition.Builder()
                    .target(LatLng(liveTarget.lat, liveTarget.lon))
                    .zoom(target.zoom)
                    .bearing(st.bearingDegrees.toDouble())
                    .tilt(target.pitch)
                    .build()
                mlMap.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
            }
            return
        }
        // Free-drive / preview / arrived recenter: always center immediately onto live GPS on tap 1
        val profile = FreeDriveCameraPolicy.cameraForSpeed(st.speedKmh.toFloat())
        navFrameLoop.snapCameraTo(
            point = liveTarget,
            bearing = st.bearingDegrees,
            zoom = profile.zoom,
            pitch = profile.tilt
        )
        if (mlMap != null) {
            runCatching { mlMap.cancelTransitions() }
            val pos = CameraPosition.Builder()
                .target(LatLng(liveTarget.lat, liveTarget.lon))
                .zoom(profile.zoom)
                .bearing(st.bearingDegrees.toDouble())
                .tilt(profile.tilt)
                .build()
            mlMap.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
        }
    }

    private fun updateCarHorizonHaze(tiltDegrees: Double) {
        val haze = horizonHazeView ?: return
        HorizonHazePolicy.applyTilt(haze, tiltDegrees, isDark = hazeIsDark, isCarSurface = true)
    }

    private fun updateCarHorizonHazeSize(surfaceHeight: Int) {
        val haze = horizonHazeView ?: return
        val lp = haze.layoutParams as? FrameLayout.LayoutParams ?: return
        val density = (presentation?.context ?: carContext).resources.displayMetrics.density
        val nextH = HorizonHazePolicy.computeCarHazeHeightPx(surfaceHeight, density)
        if (nextH > 0 && lp.height != nextH) {
            lp.height = nextH
            haze.layoutParams = lp
        }
    }

    internal val isDestinationPulseActive: Boolean
        get() = destinationPulseActive

    internal val isDestinationPulseRunning: Boolean
        get() = destinationPulseAnimator?.isRunning == true

    internal fun updateDestinationPulseState(active: Boolean, style: Style? = null) {
        if (active == destinationPulseActive) {
            if (style != null) {
                MapRouteRenderer.updateDestinationPulse(style, active, destinationPulsePhase)
            }
            syncDestinationPulseAnimator()
            return
        }
        destinationPulseActive = active
        if (!active) {
            destinationPulsePhase = 0f
            syncDestinationPulseAnimator()
            val targetStyle = style
            if (targetStyle != null) {
                MapRouteRenderer.updateDestinationPulse(targetStyle, active = false, phase01 = 0f)
            } else {
                map?.getStyle { s ->
                    if (s.isFullyLoaded) MapRouteRenderer.updateDestinationPulse(s, active = false, phase01 = 0f)
                }
            }
            return
        }
        if (style != null) {
            MapRouteRenderer.updateDestinationPulse(style, active = true, phase01 = destinationPulsePhase)
        }
        syncDestinationPulseAnimator()
    }

    private fun applyCarMaxFps(mlMap: MapLibreMap, isActiveTurnOrSwoop: Boolean) {
        val targetFps = NavFrameThrottlePolicy.resolveMapMaxFps(
            highFrameRateMotion = app.prefs.highFrameRateMotion,
            isCarSurface = true,
            isCluster = isCluster,
            isActiveTurnOrSwoop = isActiveTurnOrSwoop
        )
        if (targetFps == lastAppliedMaxFps) return
        lastAppliedMaxFps = targetFps
        runCatching { mapView?.setMaximumFps(targetFps) }
    }

    private fun syncDestinationPulseAnimator() {
        if (!shouldRunDestinationPulse(destinationPulseActive, hostVisible)) {
            destinationPulseAnimator?.cancel()
            destinationPulseAnimator = null
            destinationPulseStartedMs = 0L
            return
        }
        if (destinationPulseAnimator?.isRunning == true) return
        destinationPulseAnimator?.cancel()
        destinationPulseStartedMs = android.os.SystemClock.uptimeMillis()
        lastDestinationPulsePushMs = 0L
        destinationPulseAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_400L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.RESTART
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { anim ->
                val nowMs = android.os.SystemClock.uptimeMillis()
                if (lastMode == NavMode.ARRIVED && (nowMs - destinationPulseStartedMs) >= 15_000L) {
                    anim.cancel()
                    return@addUpdateListener
                }
                if ((nowMs - lastDestinationPulsePushMs) < 100L) return@addUpdateListener
                lastDestinationPulsePushMs = nowMs
                val phase = anim.animatedValue as Float
                destinationPulsePhase = phase
                if (hostVisible) {
                    map?.getStyle { s ->
                        if (s.isFullyLoaded) {
                            MapRouteRenderer.updateDestinationPulse(s, active = true, phase01 = phase)
                        }
                    }
                }
            }
            start()
        }
    }

    private fun resetOverlayDirtyKeys() {
        lastRenderedIncidentsRef = null
        lastRenderedReportsRef = null
        lastRenderedSignalsKey = ""
        lastRenderedBumpsKey = ""
        lastRenderedSavedPinsKey = ""
        lastOrderedRouteLayerSig = ""
    }

    private fun releaseSurface() {
        app.prefs.unregisterOnChangeListener(prefsChangeListener)
        carConnectivityMonitor?.stop()
        carConnectivityMonitor = null
        carCameraRefreshJob?.cancel()
        carCameraRefreshJob = null
        lastCarStyleKey = ""
        lastStyleLoadFailed = false
        hasAutoCenteredOnFirstFix = false
        lastAppliedMaxFps = -1
        resetOverlayDirtyKeys()
        destinationPulseAnimator?.cancel()
        destinationPulseAnimator = null
        destinationPulseActive = false
        destinationPulsePhase = 0f
        navFrameLoop.setHostActive(false)
        speedHudView?.setHostActive(false)
        mapView?.let { mv ->
            if (carMapResumed) mv.onPause()
            if (carMapStarted) mv.onStop()
            mv.onDestroy()
        }
        carMapResumed = false
        carMapStarted = false
        mapView = null
        horizonHazeView = null
        speedHudView = null
        trafficBarView = null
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
        app.prefs.unregisterOnChangeListener(prefsChangeListener)
        carConnectivityMonitor?.stop()
        carConnectivityMonitor = null
        runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(null) }
        releaseSurface()
        scope.cancel()
    }

    internal companion object {
        const val HUD_EDGE_MARGIN_DP = 8f
        const val THEME_RECHECK_INTERVAL_MS = 60_000L
        const val MIN_CAMERA_CENTER_BOTTOM_FRACTION = 0.28

        internal fun shouldRunDestinationPulse(
            active: Boolean,
            hostVisible: Boolean
        ): Boolean = active && hostVisible

        internal fun shouldRetryStyleOnRecovery(
            styleFullyLoaded: Boolean,
            lastStyleLoadFailed: Boolean,
            activeStyleChainIndex: Int
        ): Boolean = !styleFullyLoaded || lastStyleLoadFailed || activeStyleChainIndex > 0

        internal data class CarPaddingPlan(
            val left: Int,
            val top: Int,
            val right: Int,
            val bottom: Int,
            val safeTop: Int,
            val safeBottom: Int,
            val camCenterY: Double,
            val maxPuckY: Double,
            val maxPuckOffsetPx: Double
        )

        /**
         * Computes Android Auto MapLibre camera padding and strict safe-bottom puck headroom:
         * - Clears both `visibleArea` and `stableArea` bottom edges (media/dock bar).
         * - Clamps top navigation bias so the camera center never pushes the puck floor below
         *   30% of the safe viewport height (`ManeuverZoomPolicy.MIN_PUCK_BOTTOM_FRACTION`).
         */
        fun computeSafeCarPadding(
            visibleArea: Rect?,
            stableArea: Rect?,
            surfaceWidth: Int,
            surfaceHeight: Int,
            isNavigating: Boolean
        ): CarPaddingPlan? {
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return null
            val va = visibleArea?.let { clampRect(it, surfaceWidth, surfaceHeight) }
            val sa = stableArea?.let { clampRect(it, surfaceWidth, surfaceHeight) }
            if (va == null && sa == null) return null

            val left = (va?.left ?: sa?.left ?: 0).coerceIn(0, surfaceWidth)
            val rightEdge = (va?.right ?: sa?.right ?: surfaceWidth).coerceIn(left, surfaceWidth)
            val right = (surfaceWidth - rightEdge).coerceAtLeast(0)

            val safeTop = (va?.top ?: sa?.top ?: 0).coerceIn(0, surfaceHeight)
            val safeBottom = when {
                va != null && sa != null -> minOf(va.bottom, sa.bottom)
                va != null -> va.bottom
                else -> sa!!.bottom
            }.coerceIn(safeTop, surfaceHeight)

            val bottom = (surfaceHeight - safeBottom).coerceAtLeast(0)
            val safeHeight = (safeBottom - safeTop).coerceAtLeast(0)
            val maxPuckY = safeBottom - safeHeight * com.sahl.maps.nav.ManeuverZoomPolicy.MIN_PUCK_BOTTOM_FRACTION

            val baseCamCenterY = (safeTop + safeBottom) / 2.0
            val clampedNavBias = if (isNavigating && safeHeight > 0) {
                val desiredNavBias = (safeHeight * 0.36).toInt()
                val maxAllowedCamCenterY = safeBottom - safeHeight * MIN_CAMERA_CENTER_BOTTOM_FRACTION
                val maxNavBias = ((maxAllowedCamCenterY - baseCamCenterY) * 2.0).toInt().coerceAtLeast(0)
                desiredNavBias.coerceIn(0, maxNavBias)
            } else {
                0
            }
            val top = (safeTop + clampedNavBias).coerceIn(0, (surfaceHeight - bottom).coerceAtLeast(0))
            val camCenterY = (surfaceHeight + top - bottom) / 2.0
            val maxPuckOffsetPx = (maxPuckY - camCenterY).coerceAtLeast(0.0)

            return CarPaddingPlan(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                safeTop = safeTop,
                safeBottom = safeBottom,
                camCenterY = camCenterY,
                maxPuckY = maxPuckY,
                maxPuckOffsetPx = maxPuckOffsetPx
            )
        }

        /**
         * Returns the safe inner rect constrained strictly inside both [visibleArea] and
         * [stableArea] (when available), clamped to the surface bounds `[0..surfaceWidth, 0..surfaceHeight]`.
         */
        fun resolveSafeHudArea(
            visibleArea: Rect?,
            stableArea: Rect?,
            surfaceWidth: Int,
            surfaceHeight: Int
        ): Rect? {
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return null
            val va = visibleArea?.let { clampRect(it, surfaceWidth, surfaceHeight) }
            val sa = stableArea?.let { clampRect(it, surfaceWidth, surfaceHeight) }
            return when {
                va != null && sa != null -> {
                    val inter = Rect(
                        maxOf(va.left, sa.left),
                        maxOf(va.top, sa.top),
                        minOf(va.right, sa.right),
                        minOf(va.bottom, sa.bottom)
                    )
                    if (inter.left < inter.right && inter.top < inter.bottom) inter else sa
                }
                sa != null -> sa
                va != null -> va
                else -> null
            }
        }

        private fun clampRect(r: Rect, maxW: Int, maxH: Int): Rect = Rect(
            r.left.coerceIn(0, maxW),
            r.top.coerceIn(0, maxH),
            r.right.coerceIn(0, maxW),
            r.bottom.coerceIn(0, maxH)
        )

        /**
         * Computes physical `(rightMargin, bottomMargin)` inside [safe] with [marginPx] edge clearance.
         */
        fun computeSpeedHudMargins(
            safe: Rect,
            surfaceWidth: Int,
            surfaceHeight: Int,
            marginPx: Int
        ): Pair<Int, Int> {
            val rightInset = (surfaceWidth - safe.right).coerceAtLeast(0)
            val bottomInset = (surfaceHeight - safe.bottom).coerceAtLeast(0)
            return (rightInset + marginPx) to (bottomInset + marginPx)
        }

        /**
         * Computes physical `(leftMargin, bottomMargin)` inside [safe] for the relocated
         * horizontal route traffic bar positioned safely just above the bottom-left ETA card.
         */
        fun computeTrafficBarMargins(
            safe: Rect,
            surfaceWidth: Int,
            surfaceHeight: Int,
            marginPx: Int
        ): Pair<Int, Int> {
            val leftInset = safe.left.coerceIn(0, surfaceWidth)
            val bottomInset = (surfaceHeight - safe.bottom).coerceAtLeast(0)
            return (leftInset + marginPx) to (bottomInset + marginPx)
        }

        /**
         * Resolves the authoritative live GPS target for My Location / Recenter (`🎯`) taps:
         * during active navigation uses route-snapped live location, otherwise ALWAYS uses
         * `currentLocation` so ARRIVED/PREVIEW/PAN never jumps to a stale destination.
         */
        fun resolveRecenterPoint(st: NavState): com.sahl.maps.data.GeoPoint =
            if (st.mode == NavMode.NAVIGATING) st.displayLocation else st.currentLocation

        /**
         * Resolves the opaque background land color matching the active car map theme so the
         * Android Auto VirtualDisplay never flashes white before MapLibre finishes first frame.
         */
        fun resolveSurfaceLandColor(
            useDark: Boolean,
            darkContrast: MapsPrefs.DarkMapContrast
        ): Int {
            val fallback = if (useDark) 0xFF0A1D18.toInt() else 0xFFF2ECE0.toInt()
            return runCatching {
                android.graphics.Color.parseColor(SahlMapStyles.paletteFor(useDark, darkContrast).land)
            }.getOrDefault(fallback)
        }

        /** Builds a deduplication key for Android Auto MapLibre style reloads. */
        fun buildCarStyleKey(
            useDark: Boolean,
            labelLanguage: String,
            showTraffic: Boolean,
            mapBaseEngine: String,
            darkContrast: String,
            tomtomApiKeyHash: Int
        ): String = "$useDark:$labelLanguage:$showTraffic:$mapBaseEngine:$darkContrast:$tomtomApiKeyHash"

        /** Returns true when a style reload can be skipped because the loaded style already matches. */
        fun shouldSkipStyleReload(
            nextStyleKey: String,
            lastStyleKey: String,
            styleFullyLoaded: Boolean
        ): Boolean = styleFullyLoaded && nextStyleKey == lastStyleKey

        /** Dirty-tracking key for route traffic signals on Android Auto. */
        fun buildSignalsKey(showSignals: Boolean, routeId: Long, signalCount: Int): String =
            if (showSignals) "1:$routeId:$signalCount" else "0"

        /** Dirty-tracking key for merged route + saved speed bumps on Android Auto. */
        fun buildBumpsKey(enabled: Boolean, routeId: Long, routeBumpCount: Int, savedBumpCount: Int): String =
            if (enabled) "1:$routeId:$routeBumpCount:$savedBumpCount" else "0"

        /** Dirty-tracking key for home / work / parked-car saved pins on Android Auto. */
        fun buildSavedPinsKey(
            home: com.sahl.maps.data.PlaceResult?,
            work: com.sahl.maps.data.PlaceResult?,
            parked: com.sahl.maps.data.ParkedCar?
        ): String = "${home?.point?.lat},${home?.point?.lon}|${work?.point?.lat},${work?.point?.lon}|${parked?.point?.lat},${parked?.point?.lon}"

        /** Dirty-tracking key for style layer z-order scans on Android Auto. */
        fun buildOrderSig(styleLoadGen: Int, routeId: Long, altCount: Int, mode: NavMode): String =
            "$styleLoadGen:$routeId:$altCount:${mode.name}"
    }
}
