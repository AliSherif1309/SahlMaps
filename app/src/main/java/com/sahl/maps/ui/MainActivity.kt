package com.sahl.maps.ui

import android.Manifest
import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import com.google.android.material.snackbar.Snackbar
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aly.typography.ArabicDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.*
import com.sahl.maps.ui.sheets.*
import com.sahl.maps.nav.BearingSourceSelector
import com.sahl.maps.nav.CompassHeadingProvider
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.NavigationService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlin.math.abs
import kotlin.math.hypot

class MainActivity : AppCompatActivity(), LocationListener {

    internal lateinit var app: SahlMapsApp
    private lateinit var mapView: MapView
    internal var map: MapLibreMap? = null
    private var locationManager: LocationManager? = null
    private var isPassiveLocationRunning = false
    private var isLocationProviderReceiverRegistered = false
    private val locationProviderReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshGpsOffBannerState()
                if (com.sahl.maps.data.DeviceSetupEvaluator.isLocationServicesEnabled(this@MainActivity)) {
                    restartPassiveLocation()
                }
            }
        }
    }

    internal var followUser = true
    private var isOverviewMode = false
    private var lastFittedRouteId: Long = -1L
    private var lastRenderedMode: NavMode? = null
    internal var recentsDirty = true
    private var lastPaddingKey: String? = null
    internal var searchJob: Job? = null
    internal var resolvePlaceJob: Job? = null
    internal var lastNotifiedGoogleErrorKey: String? = null
    private var autoRecenterJob: Job? = null
    internal var searchSkeletonAnimator: ValueAnimator? = null
    internal var searchRequestSeq = 0L
    internal var currentExactCoordPlace: PlaceResult? = null
    internal var suppressNextSearchTextChange = false
    private var lastHapticCameraId: String? = null
    private val doubleBackGuard = DoubleBackGuard()
    internal val federatedSearch by lazy {
        FederatedSearchEngine.create(this, TomTomClient(), app.savedPlaces)
    }

    private val mapStyleApplyPolicy = MapStyleApplyPolicy()
    internal var lastAppliedAvatarStyle: NavAvatarStyle? = null
    internal var lastAppliedAvatarColor: NavAvatarColor? = null
    private var lastResumedPuckKey: String = ""
    private var lastResumedCamScale: Float = -1f
    private var lastResumedOverlayVisKey: String = ""
    private var lastResumedCamerasRev: Long = -1L
    private var lastResumedSavedPinsKey: String = ""
    private var lastStyleCamerasRefreshed: Style? = null
    private var cameraRefreshJob: Job? = null
    private var currentPalette: SahlUiPalette? = null

    private var isGpsOffBannerActive = false
    private var isOfflineBannerActive = false
    private var activeIncidentForBanner: TrafficIncident? = null
    private var lastPipMode: NavMode? = null
    private var lastPipVoiceMode: MapsPrefs.VoiceMode? = null
    private var lastPipCarActive: Boolean? = null
    private var isPipReceiverRegistered = false
    private val pipActionReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (isFinishing || isDestroyed) return
            when (intent?.action) {
                ACTION_PIP_TOGGLE_MUTE -> {
                    val muted = app.navEngine.state.value.voiceMode == MapsPrefs.VoiceMode.MUTED
                    app.navEngine.setVoiceMuted(!muted)
                    updatePictureInPictureParams(app.navEngine.state.value)
                }
                ACTION_PIP_END_NAV -> {
                    app.navEngine.stopNavigation()
                    val cur = app.navEngine.state.value
                    updatePictureInPictureParams(cur)
                    dismissPictureInPictureIfNeeded(cur)
                }
            }
        }
    }

    private val prefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MapsPrefs.KEY_MAP_THEME_MODE,
            MapsPrefs.KEY_THEME,
            MapsPrefs.KEY_MAP_BASE_ENGINE,
            MapsPrefs.KEY_LABEL_LANG -> runOnUiThread {
                if (!isFinishing && !isDestroyed) applyMapStyle(force = true)
            }
            MapsPrefs.KEY_DARK_MAP_CONTRAST -> runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val contrast = app.prefs.darkMapContrast
                    mapStyleApplyPolicy.updateDarkContrast(contrast.name)
                    val resolvedDark = SahlMapStyles.resolveIsDarkSolar(
                        app.prefs.mapThemeMode,
                        isSystemDarkMode(),
                        app.navEngine.state.value.displayLocation.takeIf { app.navEngine.state.value.hasLocationFix } ?: com.sahl.maps.data.GeoPoint(25.2854, 51.5310),
                        followSystemDark = true
                    )
                    map?.getStyle { style ->
                        MapRouteRenderer.applyLiveMapPalette(
                            style = style,
                            isDark = resolvedDark,
                            darkContrast = contrast,
                            isCarSurface = false
                        )
                    }
                }
            }
            MapsPrefs.KEY_CAMERA_ICON_SCALE -> runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    map?.getStyle { style ->
                        MapRouteRenderer.updateCameraIconScale(style, app.prefs.cameraIconScale)
                    }
                }
            }
            MapsPrefs.KEY_SPEED_CAMERAS,
            MapsPrefs.KEY_TRAFFIC_INCIDENTS -> runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    map?.getStyle { style ->
                        MapRouteRenderer.setOverlayVisibility(
                            style = style,
                            showIncidents = app.prefs.showTrafficIncidents,
                            showCameras = app.prefs.showSpeedCameras
                        )
                    }
                }
            }
        }
    }

    internal var exploreSheetBehavior: BottomSheetBehavior<View>? = null
    private var navBarBottomInset: Int = 0

    internal enum class SearchOverlayMode { NAVIGATE, PICK_HOME, PICK_WORK }
    internal var searchOverlayMode = SearchOverlayMode.NAVIGATE

    private var connectivityMonitor: NetworkConnectivityMonitor? = null
    internal var isNetworkOnline = true

    private lateinit var compassProvider: CompassHeadingProvider
    private val bearingSelector = BearingSourceSelector()
    private var lastCompassBearing: Float? = null
    private var compassFollowMode = false
    private var isUiVisible = false
    private var activityResumed = false
    private var phoneMapResumed = false
    private var userOverridePhoneMapDuringCar = false

    private var pendingJumpBounds: LatLngBounds? = null
    internal var activeOfflineDownload: OfflineRegionManager.DownloadHandle? = null
    private var crashDialogChecked = false
    private var activeStyleChain: List<SahlMapStyles.ResolvedStyleSource> = emptyList()
    private var activeStyleChainIndex: Int = 0
    private var activeStyleChainIsDark: Boolean = true
    private var activeStyleLoadGen: Int = 0

    internal fun palette(): SahlUiPalette =
        currentPalette ?: SahlUiPalette.of(this, isSystemDarkMode()).also { currentPalette = it }

    private var lastMergedBumpsKey: Long = Long.MIN_VALUE
    private var lastMergedBumpsCache: List<GeoPoint> = emptyList()

    private val phoneCameraController = com.sahl.maps.nav.ManeuverZoomPolicy.Controller()
    private var lastCameraRouteId: Long = -1L

    private val navFrameLoop = ChoreographerNavLoop(
        minFrameIntervalMs = NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS,
        cameraTargetProvider = phoneCameraController
    ) { frame ->
        if (isFinishing || isDestroyed) return@ChoreographerNavLoop
        val mlMap = map ?: return@ChoreographerNavLoop
        runCatching {
            val drivingCamera = frame.isActiveNav && followUser && !isOverviewMode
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
                if (btnRecenterPill.visibility != View.GONE) {
                    btnRecenterPill.visibility = View.GONE
                }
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

    internal lateinit var rootContainer: ViewGroup
    private lateinit var statusBarScrim: View
    private lateinit var horizonHazeView: View
    private lateinit var topOverlayContainer: ViewGroup
    private lateinit var bottomOverlayContainer: ViewGroup
    private lateinit var exploreTopGroup: View
    private lateinit var searchBarCard: MaterialCardView
    private lateinit var searchSettingsDivider: View
    private lateinit var btnSettings: ImageButton
    private lateinit var quickChipsScroll: View
    private lateinit var chipHome: Chip
    private lateinit var chipWork: Chip
    private lateinit var chipMyCar: Chip
    private lateinit var chipMosque: Chip
    private lateinit var chipFuel: Chip
    private lateinit var chipCoffee: Chip
    private lateinit var chipPharmacy: Chip
    private lateinit var navTopGroup: View
    private lateinit var maneuverBannerCard: MaterialCardView
    private lateinit var maneuverContentRow: View
    private lateinit var turnApproachTrack: View
    private lateinit var turnApproachProgress: View
    private var approachProgressAnimator: android.animation.ObjectAnimator? = null
    private var lastApproachTargetFrac: Float = -1f
    private var previewStepOffset: Int = 0
    private var lastObservedStepIndex: Int = -1
    private var lastAltRoutesRenderKey: String = ""
    private var lastManeuverSubRowVisKey: String = ""
    private var lastJamAheadKey: String = ""
    private var jamAheadDismissedKey: String = ""
    private val jamAheadAutoDismissRunnable = Runnable {
        jamAheadDismissedKey = lastJamAheadKey
        jamAheadPill?.let { HudCraftAnimator.setAlertBannerVisible(it, visible = false, slideOffsetPx = dp(this, 10f).toFloat()) }
    }
    private val solarRecheckHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val solarRecheckRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (app.prefs.mapThemeMode == MapsPrefs.MapThemeMode.AUTO) {
                applyMapStyle()
            }
            solarRecheckHandler.postDelayed(this, 60_000L)
        }
    }
    private var phoneSpeedCardController: PhoneSpeedCardController? = null
    private var cameraAlertPulseController: CameraAlertPulseController? = null
    private lateinit var exploreBottomSheet: LinearLayout
    private lateinit var exploreHandleHeader: View
    private lateinit var tvRecentTitle: TextView
    private lateinit var ivExploreChevron: ImageView
    private lateinit var rightActionRail: View
    private lateinit var bottomCard: MaterialCardView
    private lateinit var navBottomGroup: View
    private lateinit var previewOptionsScroll: View
    private lateinit var chipModeCar: Chip
    private lateinit var chipModeWalk: Chip
    private lateinit var chipModeBike: Chip
    internal lateinit var chipPreviewAvoidTolls: Chip
    internal lateinit var chipPreviewAvoidHighways: Chip
    internal lateinit var chipPreviewAvoidFerries: Chip
    internal lateinit var chipPreviewAvoidUnpaved: Chip
    private lateinit var chipPreviewStops: Chip
    private lateinit var chipPreviewTurns: Chip
    private lateinit var chipPreviewShare: Chip
    private lateinit var searchInput: EditText
    internal lateinit var searchProgress: ProgressBar
    private lateinit var btnVoiceSearch: ImageButton
    private lateinit var btnClearSearch: ImageButton
    internal lateinit var searchResultsCard: MaterialCardView
    private lateinit var bgLocationBanner: MaterialCardView
    private lateinit var btnBgLocationSettings: MaterialButton
    private lateinit var btnDismissBgLocation: ImageButton
    private var bgLocBannerDismissed: Boolean = false
    internal lateinit var searchResultsList: LinearLayout
    internal lateinit var recentsContainer: LinearLayout
    private lateinit var altRoutesScroll: View
    private lateinit var altRoutesContainer: LinearLayout
    private lateinit var ivManeuverIcon: ImageView
    private lateinit var tvTurnDistance: TextView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var btnRepeatManeuverVoice: android.widget.ImageButton
    private lateinit var tvIntermediateRoundaboutPill: TextView
    private lateinit var tvArrivalSideBannerPill: TextView
    private lateinit var laneGuidanceRow: LinearLayout
    private var ivPhoneJunctionSign: ImageView? = null
    private var divJunctionSign: View? = null
    private var tvLaneGuidanceCue: TextView? = null
    private var lastPhoneJunctionSpec: com.sahl.maps.car.CarJunctionSignRenderer.JunctionSignSpec? = null
    private var lastRenderedOptimalLanes: Set<Int> = emptySet()
    private var lastRenderedLaneCue: String = ""
    private var lastAppliedMaxFps: Int = -1
    private var lastRenderedIncidentsRef: List<com.sahl.maps.data.TrafficIncident>? = null
    private var lastRenderedReportsRef: List<com.sahl.maps.data.RoadReport>? = null
    private var lastRenderedSignalsKey: String = ""
    private var lastRenderedBumpsKey: String = ""
    private var lastRenderedPuckKey: String = ""
    private lateinit var thenRow: View
    private lateinit var ivThenManeuverIcon: ImageView
    private lateinit var tvThenInstruction: TextView
    private lateinit var prayerEtaPillCard: MaterialCardView
    private lateinit var tvPrayerEtaPill: TextView
    private lateinit var mosqueOnRouteCard: MaterialCardView
    private lateinit var incidentBannerCard: MaterialCardView
    private lateinit var tvIncidentBanner: TextView
    private val phoneIncidentDeduplicator = com.sahl.maps.nav.IncidentAlertDeduplicator()
    private val gentleRemembrancePolicy get() = app.gentleRemembrancePolicy
    private var lastRemembranceMode: NavMode = NavMode.EXPLORE
    private var lastRemembranceRouteId: Long = Long.MIN_VALUE
    private var dhikrSnackbar: Snackbar? = null
    private val incidentAutoDismissRunnable = Runnable {
        if (::incidentBannerCard.isInitialized) {
            HudCraftAnimator.setAlertBannerVisible(
                incidentBannerCard,
                visible = false,
                slideOffsetPx = dp(this, 12f).toFloat()
            )
        }
    }
    private lateinit var reportAlertCard: MaterialCardView
    private lateinit var ivReportAlertIcon: ImageView
    private lateinit var tvReportAlertTitle: TextView
    private lateinit var btnReportStillThere: MaterialButton
    private lateinit var btnReportNotThere: MaterialButton
    private lateinit var fasterRouteCard: View
    private lateinit var tvFasterRouteLabel: TextView
    private lateinit var btnFasterRouteSwitch: MaterialButton
    private lateinit var btnFasterRouteKeep: MaterialButton
    private lateinit var tripTrafficBar: TripTrafficBarView
    private var jamAheadPill: android.widget.TextView? = null
    private lateinit var chipParking: Chip
    private lateinit var arrivedSummaryGroup: View
    private lateinit var routeLoadingGroup: View
    private lateinit var tvRouteLoadingTitle: TextView
    private lateinit var btnCancelRouteCalc: MaterialButton
    private lateinit var arrivedDistCard: MaterialCardView
    private lateinit var arrivedTimeCard: MaterialCardView
    private lateinit var tvArrivedTitle: TextView
    private lateinit var tvArrivedSideCue: TextView
    private lateinit var tvArrivedParked: TextView
    private lateinit var btnArrivedParkingNote: MaterialButton
    private lateinit var btnArrivedFindParking: MaterialButton
    private lateinit var btnArrivedSave: MaterialButton
    private lateinit var btnArrivedWalk: MaterialButton
    private lateinit var tvArrivedDistance: TextView
    private lateinit var tvArrivedDuration: TextView
    private lateinit var tvArrivedStats: TextView
    private lateinit var btnArrivedDone: MaterialButton
    private lateinit var tvDestinationTitle: TextView
    private lateinit var tvEtaMain: TextView
    private lateinit var tvTrafficBadge: TextView
    private lateinit var tvEtaSub: TextView
    private lateinit var previewActionsRow: View
    private lateinit var btnSimulateRoute: ImageButton
    private lateinit var btnShareEta: ImageButton
    private lateinit var btnStartOrEnd: MaterialButton
    private lateinit var btnEndNav: MaterialButton
    private lateinit var btnCancelPreview: MaterialButton
    private lateinit var bottomStartHudGroup: LinearLayout
    private lateinit var btnSimPill: ImageButton
    private lateinit var btnRecenterPill: MaterialButton
    private lateinit var fabCompass: FloatingActionButton
    private lateinit var mapControlDockCard: MaterialCardView
    private lateinit var btnMapLayers: ImageButton
    private lateinit var btnTraffic: ImageButton
    private lateinit var btnVoice: ImageButton
    private lateinit var btnAddStop: ImageButton
    private lateinit var btnOverview: ImageButton
    private lateinit var btnReportHazard: ImageButton
    private lateinit var btnMarkSpeedBump: ImageButton
    private lateinit var divDock6: View
    private lateinit var speedBumpAlertPill: MaterialCardView
    private lateinit var tvSpeedBumpAlert: TextView
    private lateinit var tvTunnelDrPill: TextView
    private lateinit var divDock1: View
    private lateinit var divDock2: View
    private lateinit var divDock3: View
    private lateinit var divDock4: View
    private lateinit var divDock5: View
    private lateinit var fabRecenter: FloatingActionButton
    private lateinit var speedCard: MaterialCardView
    private lateinit var tvSpeed: TextView
    private lateinit var tvSpeedLimit: TextView
    private lateinit var tvSpeedUnit: TextView
    private var hasAutoPannedToFirstFix = false
    private var lastRenderedLanes: List<LaneHint>? = null
    private lateinit var cameraAlertCard: MaterialCardView
    private lateinit var ivCameraAlertIcon: ImageView
    private lateinit var tvCameraAlertTitle: TextView
    private lateinit var tvCameraAlertDist: TextView
    private lateinit var tvCameraAlertSpeedBadge: TextView
    private lateinit var cameraApproachProgress: ProgressBar
    private lateinit var highwayExitRow: LinearLayout
    private lateinit var tvHighwayExitBadge: TextView
    private lateinit var tvHighwayExitSignpost: TextView
    private lateinit var gpsOffBannerCard: MaterialCardView
    private lateinit var ivGpsOffIcon: ImageView
    private lateinit var tvGpsOffBanner: TextView
    private lateinit var btnEnableGps: MaterialButton
    private lateinit var offlineBannerCard: MaterialCardView
    private lateinit var tvOfflineBanner: TextView
    internal lateinit var searchOverlay: LinearLayout
    private lateinit var searchOverlayBarCard: MaterialCardView
    internal lateinit var btnSearchOverlayBack: ImageButton
    internal lateinit var searchOverlayInput: EditText
    internal lateinit var searchOverlayProgress: ProgressBar
    internal lateinit var btnSearchOverlayVoice: ImageButton
    internal lateinit var btnSearchOverlayClear: ImageButton
    internal lateinit var btnSearchBluePlate: MaterialCardView
    private lateinit var ivSearchBluePlateIcon: ImageView
    private lateinit var tvSearchBluePlateLabel: TextView
    internal lateinit var btnSearchPasteLocation: MaterialCardView
    internal lateinit var ivSearchPasteLocationIcon: ImageView
    internal lateinit var tvSearchPasteLocationLabel: TextView
    internal lateinit var tvSearchOverlayHint: TextView
    internal lateinit var searchOverlayRecentsHeader: View
    internal lateinit var searchOverlayQuickChipsRow: View
    private lateinit var chipSearchHome: com.google.android.material.chip.Chip
    private lateinit var chipSearchWork: com.google.android.material.chip.Chip
    private lateinit var tvSearchOverlayRecentsTitle: TextView
    internal lateinit var btnClearAllRecents: TextView
    internal lateinit var searchOverlayRecentsList: LinearLayout
    internal lateinit var searchOverlayResultsList: LinearLayout
    private lateinit var aaCompanionOverlay: LinearLayout
    private lateinit var ivAaCompanionIcon: ImageView
    private lateinit var tvAaCompanionTitle: TextView
    private lateinit var tvAaCompanionSubtitle: TextView
    private lateinit var aaCompanionTripCard: MaterialCardView
    private lateinit var tvAaCompanionDest: TextView
    private lateinit var tvAaCompanionEta: TextView
    private lateinit var btnAaCompanionTripAction: MaterialButton
    private lateinit var btnAaCompanionSearch: MaterialButton
    private lateinit var btnAaCompanionSettings: MaterialButton
    private lateinit var btnAaCompanionShowMap: MaterialButton

    internal enum class PlacesTab { RECENT, FAVORITES, CATEGORIES }
    internal var activePlacesTab: PlacesTab = PlacesTab.RECENT
    internal var selectedCategoryFilter: PlaceCategory? = null
    internal var selectedFavoriteCategoryFilter: String? = null
    private val commutePeekLimiter = com.sahl.maps.nav.CommutePeekLimiter()

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotBlank()) {
                if (searchOverlay.visibility == View.VISIBLE) {
                    searchOverlayInput.setText(spoken)
                    searchOverlayInput.setSelection(spoken.length)
                    runOverlaySearch(spoken, showErrorToast = true)
                } else {
                    searchInput.setText(spoken)
                    runSearch(spoken, showErrorToast = true)
                }
            }
        }
    }

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            startPassiveLocation()
        } else {
            Toast.makeText(this, R.string.location_permission_needed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        app = application as SahlMapsApp
        lastRemembranceMode = app.navEngine.state.value.mode
        lastRemembranceRouteId = app.navEngine.state.value.routeId
        setContentView(R.layout.activity_main)
        Updater.scheduleDaily(this)

        bindViews()
        applyEdgeToEdgeInsets()
        setupExploreBottomSheet()
        setupSearchOverlay()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    searchOverlay.visibility == View.VISIBLE -> closeSearchOverlay()
                    searchResultsCard.visibility == View.VISIBLE -> searchResultsCard.visibility = View.GONE
                    app.navEngine.state.value.mode == NavMode.PREVIEW -> app.navEngine.stopNavigation()
                    isOverviewMode -> {
                        isOverviewMode = false
                        followUser = true
                        recenterActiveCamera()
                    }
                    exploreSheetBehavior?.state == BottomSheetBehavior.STATE_EXPANDED ||
                        exploreSheetBehavior?.state == BottomSheetBehavior.STATE_HALF_EXPANDED -> {
                        exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
                    }
                    app.navEngine.state.value.mode == NavMode.NAVIGATING -> {
                        if (doubleBackGuard.allowExit(System.currentTimeMillis())) {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                            isEnabled = true
                        } else {
                            Toast.makeText(this@MainActivity, R.string.nav_back_again_to_exit, Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
        compassProvider = CompassHeadingProvider(this) { heading ->
            lastCompassBearing = heading
            val st = app.navEngine.state.value
            val allowCompass = st.mode != NavMode.NAVIGATING || st.travelMode == TravelMode.WALK
            if (allowCompass && bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)) {
                navFrameLoop.updateBearingImmediate(heading)
            }
        }
        mapView.onCreate(savedInstanceState)
        mapView.addOnDidFailLoadingMapListener { _ ->
            if (!isFinishing && !isDestroyed) {
                advanceMapStyleFallback()
            }
        }
        mapView.getMapAsync { mlMap ->
            if (isFinishing || isDestroyed) return@getMapAsync
            runCatching {
                map = mlMap
                mlMap.uiSettings.isAttributionEnabled = false
                mlMap.uiSettings.isLogoEnabled = false
                mlMap.uiSettings.isCompassEnabled = false
                applyPhoneMaxFps(mlMap, isActiveTurnOrSwoop = false)
                setupMapListeners(mlMap)
                applyMapStyle(force = true)
                val jump = pendingJumpBounds
                if (jump != null) {
                    pendingJumpBounds = null
                    jumpToBounds(jump)
                } else {
                    centerOn(app.navEngine.state.value.displayLocation, zoom = 13.8)
                }
            }
        }

        setupControls()
        registerPipActionReceiver()
        applyResponsiveOverlayLayout()
        observeNavState()
        requestLocationIfNeeded()
        handleIncomingIntent(intent)
        handleJumpIntent(intent)
        rootContainer.post { showPendingCrashReportIfNeeded() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
        handleJumpIntent(intent)
    }

    private fun showPendingCrashReportIfNeeded() {
        if (crashDialogChecked || isFinishing || isDestroyed) return
        crashDialogChecked = true
        val crashText = CrashLogStore.readPendingCrash(this) ?: return
        val isDark = SahlMapStyles.resolveTheme(app.prefs.mapTheme, isSystemDarkMode()) == SahlMapStyles.MapTheme.DOHA_DUSK
        val pal = currentPalette ?: SahlUiPalette.of(this, isDark)
        CrashReportDialog.show(
            activity = this,
            palette = pal,
            crashText = crashText,
            markSeenOnDismiss = true
        )
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)
        mapView = findViewById(R.id.mapView)
        statusBarScrim = findViewById(R.id.statusBarScrim)
        horizonHazeView = findViewById(R.id.horizonHazeView)
        topOverlayContainer = findViewById(R.id.topOverlayContainer)
        bottomOverlayContainer = findViewById(R.id.bottomOverlayContainer)
        exploreTopGroup = findViewById(R.id.exploreTopGroup)
        searchBarCard = findViewById(R.id.searchBarCard)
        searchSettingsDivider = findViewById(R.id.searchSettingsDivider)
        btnSettings = findViewById(R.id.btnSettings)
        navTopGroup = findViewById(R.id.navTopGroup)
        maneuverBannerCard = findViewById(R.id.maneuverBannerCard)
        maneuverContentRow = findViewById(R.id.maneuverContentRow)
        turnApproachTrack = findViewById(R.id.turnApproachTrack)
        turnApproachProgress = findViewById(R.id.turnApproachProgress)
        exploreBottomSheet = findViewById(R.id.exploreBottomSheet)
        exploreHandleHeader = findViewById(R.id.exploreHandleHeader)
        tvRecentTitle = findViewById(R.id.tvRecentTitle)
        ivExploreChevron = findViewById(R.id.ivExploreChevron)
        rightActionRail = findViewById(R.id.rightActionRail)
        bottomCard = findViewById(R.id.bottomCard)
        navBottomGroup = findViewById(R.id.navBottomGroup)
        previewOptionsScroll = findViewById(R.id.previewOptionsScroll)
        chipModeCar = findViewById(R.id.chipModeCar)
        chipModeWalk = findViewById(R.id.chipModeWalk)
        chipModeBike = findViewById(R.id.chipModeBike)
        chipPreviewAvoidTolls = findViewById(R.id.chipPreviewAvoidTolls)
        chipPreviewAvoidHighways = findViewById(R.id.chipPreviewAvoidHighways)
        chipPreviewAvoidFerries = findViewById(R.id.chipPreviewAvoidFerries)
        chipPreviewAvoidUnpaved = findViewById(R.id.chipPreviewAvoidUnpaved)
        chipPreviewStops = findViewById(R.id.chipPreviewStops)
        chipPreviewTurns = findViewById(R.id.chipPreviewTurns)
        chipPreviewShare = findViewById(R.id.chipPreviewShare)
        searchInput = findViewById(R.id.searchInput)
        searchProgress = findViewById(R.id.searchProgress)
        btnVoiceSearch = findViewById(R.id.btnVoiceSearch)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        searchResultsCard = findViewById(R.id.searchResultsCard)
        bgLocationBanner = findViewById(R.id.bgLocationBanner)
        btnBgLocationSettings = findViewById(R.id.btnBgLocationSettings)
        btnDismissBgLocation = findViewById(R.id.btnDismissBgLocation)
        btnBgLocationSettings.setOnClickListener {
            runCatching {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", packageName, null)
                    )
                )
            }
        }
        btnDismissBgLocation.setOnClickListener {
            bgLocBannerDismissed = true
            bgLocationBanner.visibility = View.GONE
        }
        searchResultsList = findViewById(R.id.searchResultsList)
        recentsContainer = findViewById(R.id.recentsContainer)
        altRoutesScroll = findViewById(R.id.altRoutesScroll)
        altRoutesContainer = findViewById(R.id.altRoutesContainer)
        ivManeuverIcon = findViewById(R.id.ivManeuverIcon)
        tvTurnDistance = findViewById(R.id.tvTurnDistance)
        highwayExitRow = findViewById(R.id.highwayExitRow)
        tvHighwayExitBadge = findViewById(R.id.tvHighwayExitBadge)
        tvHighwayExitSignpost = findViewById(R.id.tvHighwayExitSignpost)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        btnRepeatManeuverVoice = findViewById(R.id.btnRepeatManeuverVoice)
        tvIntermediateRoundaboutPill = findViewById(R.id.tvIntermediateRoundaboutPill)
        tvArrivalSideBannerPill = findViewById(R.id.tvArrivalSideBannerPill)
        laneGuidanceRow = findViewById(R.id.laneGuidanceRow)
        ivPhoneJunctionSign = findViewById(R.id.ivPhoneJunctionSign)
        divJunctionSign = findViewById(R.id.divJunctionSign)
        tvLaneGuidanceCue = findViewById(R.id.tvLaneGuidanceCue)
        thenRow = findViewById(R.id.thenRow)
        ivThenManeuverIcon = findViewById(R.id.ivThenManeuverIcon)
        tvThenInstruction = findViewById(R.id.tvThenInstruction)
        prayerEtaPillCard = findViewById(R.id.prayerEtaPillCard)
        mosqueOnRouteCard = findViewById(R.id.mosqueOnRouteCard)
        cameraAlertCard = findViewById(R.id.cameraAlertCard)
        ivCameraAlertIcon = findViewById(R.id.ivCameraAlertIcon)
        tvCameraAlertTitle = findViewById(R.id.tvCameraAlertTitle)
        tvCameraAlertDist = findViewById(R.id.tvCameraAlertDist)
        tvCameraAlertSpeedBadge = findViewById(R.id.tvCameraAlertSpeedBadge)
        cameraApproachProgress = findViewById(R.id.cameraApproachProgress)
        tvPrayerEtaPill = findViewById(R.id.tvPrayerEtaPill)
        incidentBannerCard = findViewById(R.id.incidentBannerCard)
        tvIncidentBanner = findViewById(R.id.tvIncidentBanner)
        reportAlertCard = findViewById(R.id.reportAlertCard)
        ivReportAlertIcon = findViewById(R.id.ivReportAlertIcon)
        tvReportAlertTitle = findViewById(R.id.tvReportAlertTitle)
        btnReportStillThere = findViewById(R.id.btnReportStillThere)
        btnReportNotThere = findViewById(R.id.btnReportNotThere)
        fasterRouteCard = findViewById(R.id.fasterRouteCard)
        tvFasterRouteLabel = findViewById(R.id.tvFasterRouteLabel)
        btnFasterRouteSwitch = findViewById(R.id.btnFasterRouteSwitch)
        btnFasterRouteKeep = findViewById(R.id.btnFasterRouteKeep)
        tripTrafficBar = findViewById(R.id.tripTrafficBar)
        chipHome = findViewById(R.id.chipHome)
        chipWork = findViewById(R.id.chipWork)
        chipMyCar = findViewById(R.id.chipMyCar)
        chipMosque = findViewById(R.id.chipMosque)
        chipFuel = findViewById(R.id.chipFuel)
        chipCoffee = findViewById(R.id.chipCoffee)
        chipPharmacy = findViewById(R.id.chipPharmacy)
        chipParking = findViewById(R.id.chipParking)
        routeLoadingGroup = findViewById(R.id.routeLoadingGroup)
        tvRouteLoadingTitle = findViewById(R.id.tvRouteLoadingTitle)
        btnCancelRouteCalc = findViewById(R.id.btnCancelRouteCalc)
        arrivedSummaryGroup = findViewById(R.id.arrivedSummaryGroup)
        arrivedDistCard = findViewById(R.id.arrivedDistCard)
        arrivedTimeCard = findViewById(R.id.arrivedTimeCard)
        tvArrivedTitle = findViewById(R.id.tvArrivedTitle)
        tvArrivedSideCue = findViewById(R.id.tvArrivedSideCue)
        tvArrivedParked = findViewById(R.id.tvArrivedParked)
        btnArrivedParkingNote = findViewById(R.id.btnArrivedParkingNote)
        btnArrivedFindParking = findViewById(R.id.btnArrivedFindParking)
        btnArrivedSave = findViewById(R.id.btnArrivedSave)
        btnArrivedWalk = findViewById(R.id.btnArrivedWalk)
        tvArrivedDistance = findViewById(R.id.tvArrivedDistance)
        tvArrivedDuration = findViewById(R.id.tvArrivedDuration)
        tvArrivedStats = findViewById(R.id.tvArrivedStats)
        btnArrivedDone = findViewById(R.id.btnArrivedDone)
        btnCancelRouteCalc.setOnClickListener { app.navEngine.stopNavigation() }
        btnArrivedParkingNote.setOnClickListener {
            app.savedPlaces.parkedCar?.let { showParkingSheet(it) }
        }
        btnArrivedFindParking.setOnClickListener {
            showAddStopSheet(initialCategory = "parking", directDestination = true)
        }
        btnArrivedSave.setOnClickListener {
            val dest = app.navEngine.state.value.route?.destination ?: return@setOnClickListener
            app.savedPlaces.saveOrUpdateFavorite(dest)
            btnArrivedSave.isEnabled = false
            btnArrivedSave.setText(R.string.place_details_saved)
            Toast.makeText(this, R.string.arrived_saved_toast, Toast.LENGTH_SHORT).show()
        }
        btnArrivedWalk.setOnClickListener {
            val dest = app.navEngine.state.value.route?.destination ?: return@setOnClickListener
            app.navEngine.setTravelMode(TravelMode.WALK)
            app.navEngine.previewRouteTo(dest, autoStart = true)
        }
        tvDestinationTitle = findViewById(R.id.tvDestinationTitle)
        tvEtaMain = findViewById(R.id.tvEtaMain)
        tvTrafficBadge = findViewById(R.id.tvTrafficBadge)
        tvEtaSub = findViewById(R.id.tvEtaSub)
        previewActionsRow = findViewById(R.id.previewActionsRow)
        btnSimulateRoute = findViewById(R.id.btnSimulateRoute)
        btnShareEta = findViewById(R.id.btnShareEta)
        btnStartOrEnd = findViewById(R.id.btnStartOrEnd)
        btnEndNav = findViewById(R.id.btnEndNav)
        btnCancelPreview = findViewById(R.id.btnCancelPreview)
        bottomStartHudGroup = findViewById(R.id.bottomStartHudGroup)
        btnSimPill = findViewById(R.id.btnSimPill)
        btnRecenterPill = findViewById(R.id.btnRecenterPill)
        fabCompass = findViewById(R.id.fabCompass)
        mapControlDockCard = findViewById(R.id.mapControlDockCard)
        btnMapLayers = findViewById(R.id.btnMapLayers)
        btnTraffic = findViewById(R.id.btnTraffic)
        quickChipsScroll = findViewById(R.id.quickChipsScroll)
        btnVoice = findViewById(R.id.btnVoice)
        btnAddStop = findViewById(R.id.btnAddStop)
        btnOverview = findViewById(R.id.btnOverview)
        btnReportHazard = findViewById(R.id.btnReportHazard)
        btnMarkSpeedBump = findViewById(R.id.btnMarkSpeedBump)
        divDock6 = findViewById(R.id.divDock6)
        speedBumpAlertPill = findViewById(R.id.speedBumpAlertPill)
        tvSpeedBumpAlert = findViewById(R.id.tvSpeedBumpAlert)
        tvTunnelDrPill = findViewById(R.id.tvTunnelDrPill)
        divDock1 = findViewById(R.id.divDock1)
        divDock2 = findViewById(R.id.divDock2)
        divDock3 = findViewById(R.id.divDock3)
        divDock4 = findViewById(R.id.divDock4)
        divDock5 = findViewById(R.id.divDock5)
        fabRecenter = findViewById(R.id.fabRecenter)
        speedCard = findViewById(R.id.speedCard)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvSpeedLimit = findViewById(R.id.tvSpeedLimit)
        tvSpeedUnit = findViewById(R.id.tvSpeedUnit)
        HudCraftAnimator.enableTabularNumerals(
            tvSpeed,
            tvTurnDistance,
            tvHighwayExitBadge,
            tvEtaMain,
            tvSpeedLimit,
            tvCameraAlertDist
        )
        phoneSpeedCardController = PhoneSpeedCardController(
            speedCard = speedCard,
            tvSpeed = tvSpeed,
            tvSpeedLimit = tvSpeedLimit,
            tvSpeedUnit = tvSpeedUnit,
            baseStrokeWidthPx = dp(this, 1.2f).coerceAtLeast(1),
            pulseMaxStrokeWidthPx = dp(this, 2.5f).coerceAtLeast(2)
        )
        cameraAlertPulseController = CameraAlertPulseController(cameraAlertCard)
        gpsOffBannerCard = findViewById(R.id.gpsOffBannerCard)
        ivGpsOffIcon = findViewById(R.id.ivGpsOffIcon)
        tvGpsOffBanner = findViewById(R.id.tvGpsOffBanner)
        btnEnableGps = findViewById(R.id.btnEnableGps)
        btnEnableGps.setOnClickListener {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        }
        offlineBannerCard = findViewById(R.id.offlineBannerCard)
        tvOfflineBanner = findViewById(R.id.tvOfflineBanner)
        searchOverlay = findViewById(R.id.searchOverlay)
        searchOverlayBarCard = findViewById(R.id.searchOverlayBarCard)
        btnSearchOverlayBack = findViewById(R.id.btnSearchOverlayBack)
        searchOverlayInput = findViewById(R.id.searchOverlayInput)
        searchOverlayProgress = findViewById(R.id.searchOverlayProgress)
        btnSearchOverlayVoice = findViewById(R.id.btnSearchOverlayVoice)
        btnSearchOverlayClear = findViewById(R.id.btnSearchOverlayClear)
        btnSearchBluePlate = findViewById(R.id.btnSearchBluePlate)
        ivSearchBluePlateIcon = findViewById(R.id.ivSearchBluePlateIcon)
        tvSearchBluePlateLabel = findViewById(R.id.tvSearchBluePlateLabel)
        btnSearchPasteLocation = findViewById(R.id.btnSearchPasteLocation)
        ivSearchPasteLocationIcon = findViewById(R.id.ivSearchPasteLocationIcon)
        tvSearchPasteLocationLabel = findViewById(R.id.tvSearchPasteLocationLabel)
        tvSearchOverlayHint = findViewById(R.id.tvSearchOverlayHint)
        searchOverlayRecentsHeader = findViewById(R.id.searchOverlayRecentsHeader)
        searchOverlayQuickChipsRow = findViewById(R.id.searchOverlayQuickChipsRow)
        chipSearchHome = findViewById(R.id.chipSearchHome)
        chipSearchWork = findViewById(R.id.chipSearchWork)
        chipSearchHome.setOnClickListener {
            val home = app.savedPlaces.home
            if (home != null) {
                closeSearchOverlay()
                handleOverlayPlaceSelected(home)
            } else {
                closeSearchOverlay()
                chipHome.performClick()
            }
        }
        chipSearchWork.setOnClickListener {
            val work = app.savedPlaces.work
            if (work != null) {
                closeSearchOverlay()
                handleOverlayPlaceSelected(work)
            } else {
                closeSearchOverlay()
                chipWork.performClick()
            }
        }
        tvSearchOverlayRecentsTitle = findViewById(R.id.tvSearchOverlayRecentsTitle)
        btnClearAllRecents = findViewById(R.id.btnClearAllRecents)
        searchOverlayRecentsList = findViewById(R.id.searchOverlayRecentsList)
        searchOverlayResultsList = findViewById(R.id.searchOverlayResultsList)
        aaCompanionOverlay = findViewById(R.id.aaCompanionOverlay)
        ivAaCompanionIcon = findViewById(R.id.ivAaCompanionIcon)
        tvAaCompanionTitle = findViewById(R.id.tvAaCompanionTitle)
        tvAaCompanionSubtitle = findViewById(R.id.tvAaCompanionSubtitle)
        aaCompanionTripCard = findViewById(R.id.aaCompanionTripCard)
        tvAaCompanionDest = findViewById(R.id.tvAaCompanionDest)
        tvAaCompanionEta = findViewById(R.id.tvAaCompanionEta)
        btnAaCompanionTripAction = findViewById(R.id.btnAaCompanionTripAction)
        btnAaCompanionSearch = findViewById(R.id.btnAaCompanionSearch)
        btnAaCompanionSettings = findViewById(R.id.btnAaCompanionSettings)
        btnAaCompanionShowMap = findViewById(R.id.btnAaCompanionShowMap)

        TouchTargetHelper.ensureMinTouchTarget(
            btnVoiceSearch,
            btnClearSearch,
            btnSettings,
            btnDismissBgLocation,
            btnRepeatManeuverVoice,
            btnReportNotThere,
            btnReportStillThere,
            btnFasterRouteKeep,
            btnFasterRouteSwitch,
            btnEnableGps,
            btnMapLayers,
            btnTraffic,
            btnVoice,
            btnAddStop,
            btnOverview,
            btnReportHazard,
            btnMarkSpeedBump,
            btnSimPill,
            btnArrivedParkingNote,
            btnArrivedFindParking,
            btnArrivedSave,
            btnArrivedWalk,
            btnSimulateRoute,
            btnShareEta,
            btnAaCompanionTripAction,
            btnAaCompanionSettings,
            btnAaCompanionShowMap,
            btnSearchOverlayBack,
            btnSearchOverlayVoice,
            btnSearchOverlayClear
        )
    }

    private fun applyEdgeToEdgeInsets() {
        val dp14 = dp(this, 14f)
        val dp16 = dp(this, 16f)
        val dp18 = dp(this, 18f)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            navBarBottomInset = bars.bottom
            // Use physical setPadding so left/right display cutouts never swap in Arabic RTL
            val scrimHeight = bars.top + dp(this, 28f)
            (statusBarScrim.layoutParams as? ViewGroup.LayoutParams)?.let { lp ->
                if (lp.height != scrimHeight) {
                    lp.height = scrimHeight
                    statusBarScrim.layoutParams = lp
                }
            }
            topOverlayContainer.setPadding(bars.left + dp14, bars.top + dp14, bars.right + dp14, 0)
            bottomOverlayContainer.setPadding(
                bars.left + dp14, 0, bars.right + dp14, maxOf(bars.bottom, ime.bottom) + dp16
            )
            exploreBottomSheet.setPadding(
                bars.left + dp18, dp(this, 12f), bars.right + dp18, bars.bottom + dp16
            )
            exploreSheetBehavior?.peekHeight = dp(this, 96f) + bars.bottom
            exploreSheetBehavior?.expandedOffset = NavHudTransitionHelper.computeExploreSheetExpandedOffsetPx(
                statusBarTopInset = bars.top,
                topMarginPx = dp(this, 12f)
            )
            searchOverlay.setPadding(
                bars.left + dp14, bars.top + dp14, bars.right + dp14, maxOf(bars.bottom, ime.bottom)
            )
            val dp24 = dp(this, 24f)
            aaCompanionOverlay.setPadding(
                bars.left + dp24, bars.top + dp18, bars.right + dp24, bars.bottom + dp18
            )
            val isRtl = rootContainer.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val startInset = if (isRtl) bars.right else bars.left
            val endInset = if (isRtl) bars.left else bars.right
            (fabCompass.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginEnd = endInset + dp14
                fabCompass.layoutParams = lp
            }
            (rightActionRail.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginEnd = endInset + dp14
                rightActionRail.layoutParams = lp
            }
            (bottomStartHudGroup.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = startInset + dp14
                bottomStartHudGroup.layoutParams = lp
            }
            (tripTrafficBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginStart = startInset + dp(this, 4f)
                tripTrafficBar.layoutParams = lp
            }
            updateCompassTopMargin()
            insets
        }

        // Keep Compass FAB strictly below the top maneuver/search container at all times.
        topOverlayContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateCompassTopMargin()
        }
        bottomOverlayContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateRightRailTranslation()
        }
        exploreBottomSheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateRightRailTranslation()
        }
    }

    private fun updateCompassTopMargin() {
        NavHudTransitionHelper.applyCompassTopMargin(
            fabCompass = fabCompass,
            topOverlayBottom = topOverlayContainer.bottom,
            gapPx = dp(this, 10f)
        )
        updateRightRailTranslation()
    }

    private fun updateRightRailTranslation() {
        val mode = app.navEngine.state.value.mode
        val dp16 = dp(this, 16f)
        val dp96 = dp(this, 96f)
        val dp6 = dp(this, 6f)
        val dp10 = dp(this, 10f)
        val dp12 = dp(this, 12f)

        val rawRailOffsetPx = NavHudTransitionHelper.computeBottomFloatingHudOffsetPx(
            mode = mode,
            rootHeight = rootContainer.height,
            sheetTop = exploreBottomSheet.top,
            bottomOverlayHeight = bottomOverlayContainer.height,
            navBarBottomInset = navBarBottomInset,
            dp16 = dp16,
            dp96 = dp96,
            dp6 = dp6,
            sheetGapPx = dp10
        )
        val endTopFloor = if (fabCompass.visibility == View.VISIBLE) {
            val fabBottom = if (fabCompass.bottom > 0) fabCompass.bottom
            else ((fabCompass.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0) + fabCompass.measuredHeight
            maxOf(topOverlayContainer.bottom, fabBottom) + dp10
        } else {
            topOverlayContainer.bottom + dp10
        }
        val railOffsetPx = NavHudTransitionHelper.clampHudOffsetBelowTopFloor(
            desiredOffsetPx = rawRailOffsetPx,
            viewTopWithoutTranslation = rightActionRail.top,
            topFloorPx = endTopFloor
        )
        rightActionRail.translationY = -railOffsetPx.toFloat()

        val rawStartHudOffsetPx = NavHudTransitionHelper.computeBottomFloatingHudOffsetPx(
            mode = mode,
            rootHeight = rootContainer.height,
            sheetTop = exploreBottomSheet.top,
            bottomOverlayHeight = bottomOverlayContainer.height,
            navBarBottomInset = navBarBottomInset,
            dp16 = dp16,
            dp96 = dp96,
            dp6 = dp6,
            sheetGapPx = dp12
        )
        val startTopFloor = topOverlayContainer.bottom + dp10
        val startHudOffsetPx = NavHudTransitionHelper.clampHudOffsetBelowTopFloor(
            desiredOffsetPx = rawStartHudOffsetPx,
            viewTopWithoutTranslation = bottomStartHudGroup.top,
            topFloorPx = startTopFloor
        )
        bottomStartHudGroup.translationY = -startHudOffsetPx.toFloat()
    }

    private fun setupExploreBottomSheet() {
        val behavior = NavHudTransitionHelper.configureExploreBottomSheet(
            exploreBottomSheet,
            dp(this, 96f) + navBarBottomInset
        )
        exploreSheetBehavior = behavior
        behavior?.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (app.navEngine.state.value.mode != NavMode.EXPLORE) return
                val collapsed = newState == BottomSheetBehavior.STATE_COLLAPSED
                NavHudTransitionHelper.setExploreSheetListVisible(recentsContainer, !collapsed)
                ivExploreChevron.animate().rotation(if (collapsed) 180f else 0f).setDuration(180L).start()
                if (newState == BottomSheetBehavior.STATE_COLLAPSED ||
                    newState == BottomSheetBehavior.STATE_HALF_EXPANDED ||
                    newState == BottomSheetBehavior.STATE_EXPANDED
                ) {
                    updateMapPadding(isNav = false)
                }
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) {
                if (app.navEngine.state.value.mode != NavMode.EXPLORE) return
                if (slideOffset > 0.01f) {
                    NavHudTransitionHelper.setExploreSheetListVisible(recentsContainer, true)
                }
                updateRightRailTranslation()
            }
        })
    }

    private fun applyUiPalette(isDark: Boolean) {
        val pal = SahlUiPalette.of(this, isDark)
        currentPalette = pal
        val mapLandHex = SahlMapStyles.paletteFor(isDark, app.prefs.darkMapContrast).land
        runCatching { rootContainer.setBackgroundColor(android.graphics.Color.parseColor(mapLandHex)) }

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        tripTrafficBar.setDarkTheme(isDark)

        val accentColor = SahlDesignComponents.accentOf(pal)
        val glassBorder = if (pal.isDark) 0x42E2C25B else pal.hairline
        val focusStroke = if (searchInput.hasFocus()) {
            ContextCompat.getColor(this, R.color.sahl_stroke_gold_strong)
        } else {
            glassBorder
        }
        searchBarCard.setCardBackgroundColor(pal.glassSurface)
        searchBarCard.strokeColor = focusStroke
        findViewById<ImageView?>(R.id.ivSearchIcon)?.imageTintList = ColorStateList.valueOf(accentColor)

        statusBarScrim.background = HorizonHazePolicy.createStatusBarScrimDrawable(isDark)
        horizonHazeView.background = HorizonHazePolicy.createDrawable(
            isDark = isDark,
            isCarSurface = false,
            darkContrast = app.prefs.darkMapContrast
        )
        HorizonHazePolicy.applyTilt(horizonHazeView, map?.cameraPosition?.tilt ?: 0.0)
        searchSettingsDivider.setBackgroundColor(pal.divider)
        searchInput.setTextColor(pal.textPrimary)
        searchInput.setHintTextColor(pal.textSecondary)
        btnVoiceSearch.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnClearSearch.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnSettings.imageTintList = ColorStateList.valueOf(accentColor)
        btnSettings.background = SahlDesignComponents.tonalCircleDrawable(this, pal)
        btnSimulateRoute.background = SahlDesignComponents.tonalCircleDrawable(this, pal)
        btnSimulateRoute.imageTintList = ColorStateList.valueOf(accentColor)
        btnShareEta.background = SahlDesignComponents.tonalCircleDrawable(this, pal)
        btnShareEta.imageTintList = ColorStateList.valueOf(accentColor)
        findViewById<ImageView?>(R.id.ivArrivedBadge)?.apply {
            background = SahlDesignComponents.tonalCircleDrawable(this@MainActivity, pal, accentColor)
            imageTintList = ColorStateList.valueOf(accentColor)
        }
        findViewById<View?>(R.id.exploreDragHandle)?.background =
            roundedDrawable(pal.handleColor, 99f, this)

        val quickChips = listOf(chipHome, chipWork, chipMyCar, chipMosque, chipFuel, chipCoffee, chipPharmacy, chipParking, chipSearchHome, chipSearchWork)
        quickChips.forEach { chip -> styleQuickChip(chip, pal) }
        val activeChipFill = if (pal.isDark) 0xFF14523E.toInt() else pal.emerald
        val activeChipStroke = if (pal.isDark) pal.gold else pal.emerald
        val activeChipFg = 0xFFFFFFFF.toInt()
        listOf(
            chipModeCar, chipModeWalk, chipModeBike,
            chipPreviewAvoidTolls, chipPreviewAvoidHighways,
            chipPreviewAvoidFerries, chipPreviewAvoidUnpaved
        ).forEach { chip ->
            val checked = chip.isChecked
            chip.chipBackgroundColor = ColorStateList.valueOf(if (checked) activeChipFill else pal.innerBg)
            chip.chipStrokeColor = ColorStateList.valueOf(if (checked) activeChipStroke else pal.hairline)
            chip.setTextColor(if (checked) activeChipFg else pal.textPrimary)
        }
        listOf(chipPreviewStops, chipPreviewTurns, chipPreviewShare).forEach { chip ->
            chip.chipBackgroundColor = ColorStateList.valueOf(pal.innerBg)
            chip.chipStrokeColor = ColorStateList.valueOf(pal.hairline)
            chip.setTextColor(if (chip === chipPreviewStops) accentColor else pal.textPrimary)
            chip.chipIconTint = ColorStateList.valueOf(accentColor)
        }

        searchResultsCard.setCardBackgroundColor(pal.glassSurface)
        searchResultsCard.strokeColor = glassBorder

        mapControlDockCard.setCardBackgroundColor(pal.glassSurface)
        mapControlDockCard.strokeColor = glassBorder
        btnMapLayers.imageTintList = ColorStateList.valueOf(accentColor)
        btnAddStop.imageTintList = ColorStateList.valueOf(accentColor)
        btnOverview.imageTintList = ColorStateList.valueOf(accentColor)
        fabCompass.backgroundTintList = ColorStateList.valueOf(pal.glassSurface)
        fabRecenter.backgroundTintList = ColorStateList.valueOf(0xFF1F6F50.toInt())
        fabRecenter.imageTintList = ColorStateList.valueOf(0xFFF4E3B8.toInt())
        listOf(divDock1, divDock2, divDock3, divDock4, divDock5, divDock6).forEach {
            it.setBackgroundColor(pal.divider)
        }

        speedUnitUpdate(pal)
        applyEtaTrafficColors(app.navEngine.state.value, pal)

        exploreBottomSheet.background = topRoundedSheetDrawable(pal.cardSurface, glassBorder, this)
        bottomCard.setCardBackgroundColor(pal.glassSurface)
        bottomCard.strokeColor = glassBorder
        arrivedDistCard.setCardBackgroundColor(pal.innerBg)
        arrivedDistCard.strokeColor = pal.hairline
        arrivedTimeCard.setCardBackgroundColor(pal.innerBg)
        arrivedTimeCard.strokeColor = pal.hairline
        tvArrivedDistance.setTextColor(pal.textPrimary)
        tvArrivedDuration.setTextColor(pal.textPrimary)
        tvArrivedTitle.setTextColor(accentColor)
        findViewById<TextView?>(R.id.tvArrivedDistLabel)?.setTextColor(pal.textSecondary)
        findViewById<TextView?>(R.id.tvArrivedDurLabel)?.setTextColor(pal.textSecondary)
        tvArrivedStats.setTextColor(pal.textSecondary)
        tvArrivedSideCue.setTextColor(accentColor)
        tvArrivedParked.setTextColor(if (isDark) 0xFF1FD199.toInt() else pal.emerald)
        listOf(btnArrivedParkingNote, btnArrivedSave).forEach { btn ->
            btn.setTextColor(accentColor)
            btn.strokeColor = ColorStateList.valueOf(pal.hairline)
            btn.setBackgroundColor(pal.innerBg)
        }
        btnArrivedSave.iconTint = ColorStateList.valueOf(accentColor)
        listOf(btnArrivedFindParking, btnArrivedWalk).forEach { btn ->
            btn.setTextColor(pal.textPrimary)
            btn.strokeColor = ColorStateList.valueOf(pal.hairline)
            btn.setBackgroundColor(pal.innerBg)
        }
        btnArrivedDone.setBackgroundTintList(ColorStateList.valueOf(if (isDark) 0xFF14523E.toInt() else pal.emerald))
        btnArrivedDone.setTextColor(0xFFFFFFFF.toInt())
        btnArrivedDone.strokeColor = ColorStateList.valueOf(if (isDark) pal.gold else pal.emerald)

        prayerEtaPillCard.setCardBackgroundColor(pal.glassSurface)
        prayerEtaPillCard.strokeColor = if (isDark) 0x4CE2C25B else pal.hairline
        mosqueOnRouteCard.setCardBackgroundColor(if (isDark) 0xFF0E2A22.toInt() else pal.glassSurface)
        mosqueOnRouteCard.strokeColor = accentColor
        incidentBannerCard.setCardBackgroundColor(pal.glassSurface)
        incidentBannerCard.strokeColor = if (isDark) 0x80F59E0B.toInt() else 0x80B45309.toInt()
        gpsOffBannerCard.setCardBackgroundColor(if (isDark) 0xF20E2A22.toInt() else pal.cardSurface)
        gpsOffBannerCard.strokeColor = if (isDark) 0x99E5BC54.toInt() else pal.gold
        ivGpsOffIcon.imageTintList = ColorStateList.valueOf(if (isDark) pal.gold else pal.emerald)
        tvGpsOffBanner.setTextColor(pal.textPrimary)
        offlineBannerCard.setCardBackgroundColor(pal.glassSurface)
        offlineBannerCard.strokeColor = if (isDark) 0x80F59E0B.toInt() else 0x80B45309.toInt()
        reportAlertCard.setCardBackgroundColor(pal.glassSurface)
        reportAlertCard.strokeColor = accentColor
        tvReportAlertTitle.setTextColor(pal.textPrimary)
        btnReportNotThere.setTextColor(pal.textSecondary)

        searchOverlay.setBackgroundColor(pal.innerBg)
        searchOverlayBarCard.setCardBackgroundColor(pal.cardSurface)
        searchOverlayBarCard.strokeColor = if (isDark) pal.gold else pal.emerald
        findViewById<ImageButton?>(R.id.btnSearchOverlayBack)?.imageTintList = ColorStateList.valueOf(accentColor)
        findViewById<ImageButton?>(R.id.btnSearchOverlayVoice)?.imageTintList = ColorStateList.valueOf(accentColor)
        tvSearchOverlayHint.setTextColor(accentColor)
        searchOverlayInput.setTextColor(pal.textPrimary)
        searchOverlayInput.setHintTextColor(pal.textSecondary)
        btnSearchOverlayClear.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnSearchBluePlate.setCardBackgroundColor(pal.chipBg)
        btnSearchBluePlate.strokeColor = pal.hairline
        ivSearchBluePlateIcon.imageTintList = ColorStateList.valueOf(if (isDark) pal.gold else pal.emerald)
        tvSearchBluePlateLabel.setTextColor(pal.textPrimary)
        btnSearchPasteLocation.setCardBackgroundColor(pal.chipBg)
        btnSearchPasteLocation.strokeColor = if (isDark) pal.gold else pal.emerald
        ivSearchPasteLocationIcon.imageTintList = ColorStateList.valueOf(if (isDark) pal.gold else pal.emerald)
        tvSearchPasteLocationLabel.setTextColor(pal.textPrimary)
        tvSearchOverlayRecentsTitle.setTextColor(pal.textPrimary)
        btnClearAllRecents.setTextColor(pal.textSecondary)

        aaCompanionOverlay.setBackgroundColor(pal.innerBg)
        ivAaCompanionIcon.background = SahlDesignComponents.tonalCircleDrawable(this, pal, accentColor)
        ivAaCompanionIcon.imageTintList = ColorStateList.valueOf(accentColor)
        tvAaCompanionTitle.setTextColor(pal.textPrimary)
        tvAaCompanionSubtitle.setTextColor(pal.textSecondary)
        aaCompanionTripCard.setCardBackgroundColor(pal.cardSurface)
        aaCompanionTripCard.strokeColor = if (isDark) pal.gold else pal.emerald
        tvAaCompanionDest.setTextColor(pal.textPrimary)
        tvAaCompanionEta.setTextColor(pal.textSecondary)
        btnAaCompanionSearch.backgroundTintList = ColorStateList.valueOf(pal.emerald)
        btnAaCompanionSearch.setTextColor(ContextCompat.getColor(this, android.R.color.white))
        btnAaCompanionSearch.iconTint = ColorStateList.valueOf(ContextCompat.getColor(this, android.R.color.white))
        btnAaCompanionSettings.setTextColor(pal.textPrimary)
        btnAaCompanionSettings.iconTint = ColorStateList.valueOf(accentColor)
        btnAaCompanionSettings.strokeColor = ColorStateList.valueOf(pal.hairline)
        btnAaCompanionShowMap.setTextColor(pal.textPrimary)
        btnAaCompanionShowMap.strokeColor = ColorStateList.valueOf(pal.hairline)

        tvRecentTitle.setTextColor(pal.textPrimary)
        val isArUi = resources.configuration.locales.get(0)?.language?.equals("ar", true) == true
        tvRecentTitle.isAllCaps = !isArUi
        tvRecentTitle.letterSpacing = if (isArUi) 0f else 0.08f
        tvRecentTitle.textSize = 12f
        tvSpeedUnit.letterSpacing = if (isArUi) 0f else 0.06f
        ivExploreChevron.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        tvDestinationTitle.setTextColor(pal.textPrimary)
        tvEtaSub.setTextColor(pal.textSecondary)
        btnCancelPreview.setTextColor(pal.textSecondary)

        if (app.navEngine.state.value.mode == NavMode.EXPLORE) {
            refreshRecents()
        }
    }

    private fun applyEtaTrafficColors(st: NavState, pal: SahlUiPalette) {
        val severity = Formatters.trafficEtaSeverity(
            delaySeconds = st.trafficDelaySeconds,
            route = st.route,
            traversedPointIndex = st.traversedPointIndex
        )
        val etaColor = when (severity) {
            Formatters.TrafficEtaSeverity.HEAVY -> if (pal.isDark) 0xFFFF5A52.toInt() else 0xFFDC2626.toInt()
            Formatters.TrafficEtaSeverity.MODERATE -> pal.trafficModText
            Formatters.TrafficEtaSeverity.CLEAR -> pal.etaPrimary
        }
        val badgeStyle = SahlUiPalette.resolveTrafficBadgeStyle(severity, pal.isDark)
        tvEtaMain.setTextColor(etaColor)
        tvTrafficBadge.setTextColor(badgeStyle.textColor)
        tvTrafficBadge.background = roundedDrawable(
            fillColor = badgeStyle.fillColor,
            radiusDp = 10f,
            context = this,
            strokeColor = badgeStyle.strokeColor,
            strokeDp = 0.9f
        )
    }

    private fun speedUnitUpdate(pal: SahlUiPalette) {
        val st = app.navEngine.state.value
        val alert = com.sahl.maps.nav.SpeedHudPolicy.alertLevel(st.speedKmh, st.currentSpeedLimitKmh)
        val controller = phoneSpeedCardController
        if (controller != null) {
            controller.update(
                alertLevel = alert,
                speedLimitKmh = st.currentSpeedLimitKmh,
                pal = pal,
                visible = speedCard.visibility == View.VISIBLE,
                animate = false
            )
            if (speedCard.visibility != View.VISIBLE) {
                speedCard.setCardBackgroundColor(pal.speedCardBg)
                speedCard.strokeColor = pal.speedCardBorder
                tvSpeed.setTextColor(pal.textPrimary)
                tvSpeedUnit.setTextColor(pal.speedCardUnitText)
            }
        } else {
            speedCard.setCardBackgroundColor(pal.speedCardBg)
            speedCard.strokeColor = pal.speedCardBorder
            tvSpeed.setTextColor(pal.textPrimary)
            tvSpeedUnit.setTextColor(pal.speedCardUnitText)
        }
    }

    private fun setupMapListeners(mlMap: MapLibreMap) {
        mlMap.addOnMoveListener(object : MapLibreMap.OnMoveListener {
            override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                autoRecenterJob?.cancel()
                navFrameLoop.cancelCameraSwoop()
                if (followUser) {
                    followUser = false
                    updateRecenterPillVisibility()
                }
                if (app.navEngine.state.value.mode == NavMode.EXPLORE &&
                    exploreSheetBehavior?.state != BottomSheetBehavior.STATE_COLLAPSED
                ) {
                    exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
                }
            }

            override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
            override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                scheduleAutoRecenterIfNavigating()
            }
        })

        mlMap.addOnScaleListener(object : MapLibreMap.OnScaleListener {
            override fun onScaleBegin(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) {
                autoRecenterJob?.cancel()
                navFrameLoop.cancelCameraSwoop()
                if (followUser) {
                    followUser = false
                    updateRecenterPillVisibility()
                }
                if (app.navEngine.state.value.mode == NavMode.EXPLORE &&
                    exploreSheetBehavior?.state != BottomSheetBehavior.STATE_COLLAPSED
                ) {
                    exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
                }
            }

            override fun onScale(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) = Unit
            override fun onScaleEnd(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) {
                scheduleAutoRecenterIfNavigating()
            }
        })

        mlMap.addOnRotateListener(object : MapLibreMap.OnRotateListener {
            override fun onRotateBegin(detector: org.maplibre.android.gestures.RotateGestureDetector) {
                autoRecenterJob?.cancel()
                navFrameLoop.cancelCameraSwoop()
                if (followUser) {
                    followUser = false
                    updateRecenterPillVisibility()
                }
            }
            override fun onRotate(detector: org.maplibre.android.gestures.RotateGestureDetector) = Unit
            override fun onRotateEnd(detector: org.maplibre.android.gestures.RotateGestureDetector) {
                scheduleAutoRecenterIfNavigating()
            }
        })

        mlMap.addOnShoveListener(object : MapLibreMap.OnShoveListener {
            override fun onShoveBegin(detector: org.maplibre.android.gestures.ShoveGestureDetector) {
                autoRecenterJob?.cancel()
                navFrameLoop.cancelCameraSwoop()
                if (followUser) {
                    followUser = false
                    updateRecenterPillVisibility()
                }
            }
            override fun onShove(detector: org.maplibre.android.gestures.ShoveGestureDetector) = Unit
            override fun onShoveEnd(detector: org.maplibre.android.gestures.ShoveGestureDetector) {
                scheduleAutoRecenterIfNavigating()
            }
        })

        mlMap.addOnCameraMoveListener {
            val camPos = mlMap.cameraPosition
            HorizonHazePolicy.applyTilt(horizonHazeView, camPos.tilt)
            val bearing = camPos.bearing.toFloat()
            mlMap.getStyle { style ->
                if (style.isFullyLoaded) {
                    MapRouteRenderer.updateVehicleCameraPerspective(style, bearing, camPos.tilt)
                }
            }
            val showCompass = abs(bearing) > 2f && abs(bearing - 360f) > 2f
            val newVis = if (showCompass) View.VISIBLE else View.GONE
            val visChanged = fabCompass.visibility != newVis
            fabCompass.visibility = newVis
            if (showCompass) {
                fabCompass.rotation = -bearing
            }
            if (visChanged) {
                updateRightRailTranslation()
            }
        }

        mlMap.addOnCameraIdleListener {
            val camPos = mlMap.cameraPosition
            HorizonHazePolicy.applyTilt(horizonHazeView, camPos.tilt)
            mlMap.getStyle { style ->
                if (style.isFullyLoaded) {
                    MapRouteRenderer.updateVehicleCameraPerspective(style, camPos.bearing.toFloat(), camPos.tilt)
                }
            }
            refreshIncidentsForVisibleBounds(force = false)
        }

        // Tap an alternative route FIRST during preview/nav, and never open accidental detail
        // sheets while actively driving (NavMode.NAVIGATING).
        mlMap.addOnMapClickListener { latLng ->
            hideKeyboard()
            val tapPt = GeoPoint(latLng.latitude, latLng.longitude)
            val st = app.navEngine.state.value

            if ((st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) && st.alternatives.size > 1) {
                val tapScreen = runCatching { mlMap.projection.toScreenLocation(latLng) }.getOrNull()
                val tolPx = dp(this, com.sahl.maps.nav.AlternativeRoutePolicy.TAP_TOLERANCE_DP).toFloat()
                val tapBox = tapScreen?.let {
                    android.graphics.RectF(it.x - tolPx, it.y - tolPx, it.x + tolPx, it.y + tolPx)
                }

                val onAltRouteTapped: (Int) -> Unit = { idx ->
                    rootContainer.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (st.mode == NavMode.NAVIGATING) {
                        val needsRecenter = !followUser || isOverviewMode
                        autoRecenterJob?.cancel()
                        followUser = true
                        isOverviewMode = false
                        updateRecenterPillVisibility()
                        app.navEngine.selectAlternativeRoute(idx)
                        if (needsRecenter) {
                            recenterActiveCamera()
                        }
                    } else {
                        app.navEngine.selectAlternativeRoute(idx)
                    }
                }

                val pillHit = if (tapBox != null) {
                    runCatching {
                        mlMap.queryRenderedFeatures(
                            tapBox,
                            MapRouteRenderer.LYR_ALT_ETA_PILLS,
                            MapRouteRenderer.LYR_ALT_FORK_DOT
                        ).firstOrNull()
                    }.getOrNull()
                } else null
                val pillIdx = pillHit?.getNumberProperty("routeIndex")?.toInt()
                if (pillIdx != null && pillIdx in st.alternatives.indices && pillIdx != st.selectedRouteIndex) {
                    onAltRouteTapped(pillIdx)
                    return@addOnMapClickListener true
                }

                val lineHit = if (tapBox != null) {
                    runCatching {
                        mlMap.queryRenderedFeatures(
                            tapBox,
                            MapRouteRenderer.LYR_ALT_ROUTES,
                            MapRouteRenderer.LYR_ALT_ROUTES_CASING
                        ).firstOrNull()
                    }.getOrNull()
                } else null
                val lineIdx = lineHit?.getNumberProperty("routeIndex")?.toInt()
                if (lineIdx != null && lineIdx in st.alternatives.indices && lineIdx != st.selectedRouteIndex) {
                    onAltRouteTapped(lineIdx)
                    return@addOnMapClickListener true
                }

                val metersPerPx = runCatching {
                    mlMap.projection.getMetersPerPixelAtLatitude(latLng.latitude)
                }.getOrDefault(0.0)
                val maxDistMeters = com.sahl.maps.nav.AlternativeRoutePolicy.screenMetersTolerance(
                    metersPerPixel = metersPerPx,
                    tolerancePx = tolPx.toDouble(),
                    minMeters = if (st.mode == NavMode.NAVIGATING) 60.0 else 120.0
                )
                val bestIdx = com.sahl.maps.nav.AlternativeRoutePolicy.findTappedAlternativeIndex(
                    tapPoint = tapPt,
                    alternatives = st.alternatives,
                    selectedIndex = st.selectedRouteIndex,
                    maxDistanceMeters = maxDistMeters,
                    activeRoute = st.route
                )
                if (bestIdx >= 0) {
                    onAltRouteTapped(bestIdx)
                    return@addOnMapClickListener true
                }
            }

            // Check if user tapped the location puck -> open Navigation Avatar Picker (never during active nav)
            if (shouldAllowPuckAvatarSheet(st.mode)) {
                val puckTapped = runCatching {
                    val tapScreen: PointF = mlMap.projection.toScreenLocation(latLng)
                    val puckScreen: PointF = mlMap.projection.toScreenLocation(
                        LatLng(st.displayLocation.lat, st.displayLocation.lon)
                    )
                    hypot((tapScreen.x - puckScreen.x).toDouble(), (tapScreen.y - puckScreen.y).toDouble()) <= dp(this, 42f)
                }.getOrDefault(false)
                if (puckTapped) {
                    rootContainer.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    showNavAvatarPickerSheet()
                    return@addOnMapClickListener true
                }
            }

            // Camera and incident detail sheets are strictly Explore-mode only so drivers never
            // get a modal popup covering ETA / End while actively navigating.
            if (shouldAllowMapOverlayDetailSheet(st.mode)) {
                if (app.prefs.showSpeedCameras) {
                    val camHit = runCatching {
                        val tapScreen = mlMap.projection.toScreenLocation(latLng)
                        val camTolPx = dp(this, CAMERA_TAP_TOLERANCE_DP).toFloat()
                        val camBox = android.graphics.RectF(
                            tapScreen.x - camTolPx,
                            tapScreen.y - camTolPx,
                            tapScreen.x + camTolPx,
                            tapScreen.y + camTolPx
                        )
                        mlMap.queryRenderedFeatures(camBox, MapRouteRenderer.LYR_CAMERAS).firstOrNull()
                    }.getOrNull()
                    val camId = camHit?.getStringProperty("id")
                    val tappedCam = camId?.let { id ->
                        app.cameraStore.getAllCameras().firstOrNull { it.id == id }
                    }
                    if (tappedCam != null) {
                        rootContainer.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        showCameraDetailSheet(tappedCam)
                        return@addOnMapClickListener true
                    }
                }

                if (app.prefs.showTrafficIncidents) {
                    val tappedIncident = st.incidents
                        .minByOrNull { GeoMath.distanceMeters(tapPt, it.point) }
                        ?.takeIf { GeoMath.distanceMeters(tapPt, it.point) <= 120.0 }
                    if (tappedIncident != null) {
                        showIncidentSheet(tappedIncident)
                        return@addOnMapClickListener true
                    }
                }
            }

            // Explore mode only: tap-on-map POI detection (never interrupts active navigation/preview)
            if (st.mode == NavMode.EXPLORE) {
                val tapScreen = runCatching { mlMap.projection.toScreenLocation(latLng) }.getOrNull()
                if (tapScreen != null) {
                    val hitHalfPx = dp(this, 18f).toFloat()
                    val hitBox = android.graphics.RectF(
                        tapScreen.x - hitHalfPx,
                        tapScreen.y - hitHalfPx,
                        tapScreen.x + hitHalfPx,
                        tapScreen.y + hitHalfPx
                    )
                    val features = runCatching { mlMap.queryRenderedFeatures(hitBox) }.getOrDefault(emptyList())
                    val preferArabic = Formatters.isArabic(this)
                    val tappedPoi = extractTappedPoi(features, tapPt, preferArabic)
                    rootContainer.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (tappedPoi != null) {
                        mlMap.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, tappedPoi.point) }
                        showTappedPoiDetailsSheet(tappedPoi, preferArabic)
                    } else {
                        mlMap.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, tapPt) }
                        lifecycleScope.launch {
                            val place = app.navEngine.reverseGeocode(tapPt.lat, tapPt.lon).getOrElse {
                                PlaceResult(
                                    id = "pin:${tapPt.lat},${tapPt.lon}",
                                    name = getString(R.string.dropped_pin_title),
                                    address = String.format(Locale.US, "%.5f, %.5f", tapPt.lat, tapPt.lon),
                                    point = tapPt
                                )
                            }
                            showPlaceActionSheet(place)
                        }
                    }
                    return@addOnMapClickListener true
                }
            }
            false
        }

        // Long-press anywhere on the map to drop an animated pin & reverse geocode
        mlMap.addOnMapLongClickListener { latLng ->
            rootContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            hideKeyboard()
            val pinPoint = GeoPoint(latLng.latitude, latLng.longitude)
            mlMap.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, pinPoint) }
            lifecycleScope.launch {
                val place = app.navEngine.reverseGeocode(pinPoint.lat, pinPoint.lon).getOrElse {
                    PlaceResult(
                        id = "pin:${pinPoint.lat},${pinPoint.lon}",
                        name = getString(R.string.dropped_pin_title),
                        address = "${"%.5f".format(pinPoint.lat)}, ${"%.5f".format(pinPoint.lon)}",
                        point = pinPoint
                    )
                }
                showPlaceActionSheet(place)
            }
            true
        }
    }

    internal fun refreshIncidentsForVisibleBounds(force: Boolean) {
        if (!isNetworkOnline) return
        val mlMap = map ?: return
        val bounds = runCatching { mlMap.projection.visibleRegion.latLngBounds }.getOrNull() ?: return
        app.navEngine.refreshIncidentsIfDue(
            minLon = bounds.longitudeWest,
            minLat = bounds.latitudeSouth,
            maxLon = bounds.longitudeEast,
            maxLat = bounds.latitudeNorth,
            force = force
        )
    }

    private fun scheduleAutoRecenterIfNavigating() {
        autoRecenterJob?.cancel()
        val st = app.navEngine.state.value
        if (st.mode == NavMode.NAVIGATING && !followUser && !isOverviewMode) {
            autoRecenterJob = lifecycleScope.launch {
                delay(AUTO_RECENTER_DELAY_MS)
                if (app.navEngine.state.value.mode == NavMode.NAVIGATING && !followUser && !isOverviewMode) {
                    recenterActiveCamera()
                }
            }
        }
    }

    internal fun hideKeyboard() {
        searchInput.clearFocus()
        searchOverlayInput.clearFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(rootContainer.windowToken, 0)
    }

    private fun setupControls() {
        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        listOf(
            btnAaCompanionSearch,
            btnAaCompanionSettings,
            btnAaCompanionShowMap,
            btnAaCompanionTripAction
        ).forEach { it.attachSahlPressSpring() }
        btnAaCompanionSearch.setOnClickListener {
            openSearchOverlay(SearchOverlayMode.NAVIGATE)
        }
        btnAaCompanionSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnAaCompanionShowMap.setOnClickListener {
            userOverridePhoneMapDuringCar = true
            syncPhoneMapCarCompanionState()
        }
        btnAaCompanionTripAction.setOnClickListener {
            when (app.navEngine.state.value.mode) {
                NavMode.PREVIEW -> app.navEngine.startNavigation()
                NavMode.NAVIGATING, NavMode.ARRIVED -> app.navEngine.stopNavigation()
                else -> Unit
            }
        }

        // Tactile press-spring on chips, dock buttons, FABs, and primary action button
        listOf(
            chipHome, chipWork, chipMyCar, chipMosque, chipFuel, chipCoffee, chipPharmacy, chipParking,
            btnVoiceSearch, btnClearSearch, btnSettings,
            btnMapLayers, btnTraffic, btnVoice, btnAddStop, btnOverview, btnReportHazard, btnMarkSpeedBump,
            fabCompass, fabRecenter, btnSimPill, btnRecenterPill,
            btnSimulateRoute, btnShareEta, btnStartOrEnd, btnEndNav,
            btnArrivedParkingNote, btnArrivedFindParking, btnArrivedSave, btnArrivedWalk, btnArrivedDone,
            btnSearchOverlayBack, btnSearchOverlayVoice
        ).forEach { it.attachSahlPressSpring() }

        // Tapping the Explore search pill opens the fluid full-screen Search Overlay
        val openSearchAction = View.OnClickListener {
            openSearchOverlay(SearchOverlayMode.NAVIGATE)
        }
        searchBarCard.setOnClickListener(openSearchAction)
        searchInput.setOnClickListener(openSearchAction)

        btnVoiceSearch.setOnClickListener {
            launchVoiceSearch()
        }

        btnClearSearch.setOnClickListener {
            searchJob?.cancel()
            searchInput.text.clear()
            searchResultsCard.visibility = View.GONE
            searchProgress.visibility = View.GONE
        }

        // Tapping the Explore sheet header cycles PEEK -> HALF -> COLLAPSED
        exploreHandleHeader.setOnClickListener {
            val behavior = exploreSheetBehavior ?: return@setOnClickListener
            behavior.state = if (behavior.state == BottomSheetBehavior.STATE_COLLAPSED) {
                BottomSheetBehavior.STATE_HALF_EXPANDED
            } else {
                BottomSheetBehavior.STATE_COLLAPSED
            }
        }

        // Swipe left/right on maneuver banner to preview upcoming steps; tap to return or open Turn List
        var bannerLongPressFired = false
        val bannerGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                val dx = (e2.x - (e1?.x ?: e2.x))
                val dy = (e2.y - (e1?.y ?: e2.y))
                if (kotlin.math.abs(dx) <= kotlin.math.abs(dy) || kotlin.math.abs(dx) < dp(this@MainActivity, 28f)) {
                    return false
                }
                val st = app.navEngine.state.value
                val steps = st.route?.steps ?: return false
                if (st.mode != NavMode.NAVIGATING || steps.isEmpty()) return false
                val maxOffset = (steps.lastIndex - st.currentStepIndex).coerceAtLeast(0)
                val nextOffset = if (dx < 0f) {
                    (previewStepOffset + 1).coerceAtMost(maxOffset)
                } else {
                    (previewStepOffset - 1).coerceAtLeast(0)
                }
                if (nextOffset == previewStepOffset) return true
                previewStepOffset = nextOffset
                maneuverBannerCard.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                if (previewStepOffset == 0) {
                    recenterActiveCamera()
                } else {
                    followUser = false
                    updateRecenterPillVisibility()
                    val previewStep = steps.getOrNull(st.currentStepIndex + previewStepOffset)
                    if (previewStep != null) {
                        centerOn(previewStep.point, zoom = 17.2, bearing = st.bearingDegrees, tiltOverride = 40.0)
                    }
                }
                renderState(app.navEngine.state.value)
                return true
            }
        })
        attachManeuverBannerTouchListener(
            bannerGesture = bannerGesture,
            onDown = { bannerLongPressFired = false },
            wasLongPressFired = { bannerLongPressFired }
        )
        maneuverBannerCard.setOnClickListener {
            if (previewStepOffset > 0) {
                previewStepOffset = 0
                recenterActiveCamera()
                renderState(app.navEngine.state.value)
            } else {
                showTurnListSheet()
            }
        }
        val triggerRepeatVoice: (View) -> Unit = { anchor ->
            anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            ivManeuverIcon.animate().cancel()
            ivManeuverIcon.animate()
                .scaleX(1.12f)
                .scaleY(1.12f)
                .setDuration(120L)
                .withEndAction {
                    ivManeuverIcon.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }
                .start()
            val repeated = app.navEngine.repeatCurrentInstruction()
            val toastRes = if (repeated) {
                R.string.nav_repeating_instruction
            } else if (app.navEngine.state.value.voiceMode == MapsPrefs.VoiceMode.MUTED) {
                R.string.voice_mode_muted
            } else {
                null
            }
            if (toastRes != null) {
                Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
            }
        }
        btnRepeatManeuverVoice.setOnClickListener { triggerRepeatVoice(it) }
        maneuverBannerCard.setOnLongClickListener {
            bannerLongPressFired = true
            triggerRepeatVoice(it)
            true
        }

        // Tappable Prayer-Aware ETA pill opens Mosques Now with Jama'ah catch estimates
        prayerEtaPillCard.setOnClickListener {
            showMosqueFinderSheet(onRouteMode = true)
        }

        // One-tap "Mosque on route" stop button adds minimal-detour mosque as an intermediate waypoint
        mosqueOnRouteCard.setOnClickListener {
            mosqueOnRouteCard.isEnabled = false
            Snackbar.make(rootContainer, R.string.mosque_on_route_searching, Snackbar.LENGTH_SHORT)
                .apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                .show()
            lifecycleScope.launch {
                val res = app.navEngine.addBestMosqueStopOnRoute()
                mosqueOnRouteCard.isEnabled = true
                res.onSuccess { place ->
                    Snackbar.make(
                        rootContainer,
                        getString(R.string.mosque_stop_added_fmt, place.name),
                        Snackbar.LENGTH_SHORT
                    ).apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }.show()
                }.onFailure {
                    Snackbar.make(rootContainer, R.string.mosque_on_route_none, Snackbar.LENGTH_SHORT)
                        .apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                        .show()
                }
            }
        }

        incidentBannerCard.setOnClickListener {
            incidentBannerCard.removeCallbacks(incidentAutoDismissRunnable)
            HudCraftAnimator.setAlertBannerVisible(
                incidentBannerCard,
                visible = false,
                slideOffsetPx = dp(this, 12f).toFloat()
            )
            app.navEngine.state.value.upcomingIncident?.let { showIncidentSheet(it) }
        }

        chipHome.setOnClickListener {
            val home = app.savedPlaces.home
            if (home != null) {
                app.navEngine.previewRouteTo(home)
            } else {
                openSearchOverlay(SearchOverlayMode.PICK_HOME)
            }
        }
        chipHome.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showEditSavedPlaceSheet(isHome = true)
            true
        }

        chipWork.setOnClickListener {
            val work = app.savedPlaces.work
            if (work != null) {
                app.navEngine.previewRouteTo(work)
            } else {
                openSearchOverlay(SearchOverlayMode.PICK_WORK)
            }
        }
        chipWork.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showEditSavedPlaceSheet(isHome = false)
            true
        }

        chipMyCar.setOnClickListener {
            val parked = app.savedPlaces.parkedCar ?: return@setOnClickListener
            showParkingSheet(parked)
        }
        chipMyCar.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            ArabicDialogBuilder(this)
                .setTitle(R.string.delete_parked_car_title)
                .setMessage(R.string.delete_parked_car_msg)
                .setPositiveButton(R.string.offline_delete) { _, _ ->
                    app.savedPlaces.parkedCar = null
                    refreshParkingChip()
                    Toast.makeText(this, R.string.parking_cleared_toast, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }

        chipMosque.setOnClickListener {
            showMosqueFinderSheet(onRouteMode = false)
        }

        chipFuel.setOnClickListener {
            runCategorySearch("petrol station")
        }

        chipCoffee.setOnClickListener {
            runCategorySearch("coffee")
        }

        chipPharmacy.setOnClickListener {
            runCategorySearch("pharmacy")
        }

        chipParking.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val parked = app.savedPlaces.parkedCar
            if (parked != null) {
                showParkingSheet(parked)
            } else {
                app.navEngine.saveParkedCarHere()
                refreshParkingChip()
                Toast.makeText(this, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
            }
        }

        syncTravelModeChips(app.prefs.travelMode)
        val modeChips = listOf(
            chipModeCar to TravelMode.CAR,
            chipModeWalk to TravelMode.WALK,
            chipModeBike to TravelMode.BICYCLE
        )
        modeChips.forEach { (chip, mode) ->
            chip.setOnClickListener {
                syncTravelModeChips(mode)
                app.navEngine.setTravelMode(mode)
                app.navEngine.recalculatePreviewIfActive()
            }
        }

        chipPreviewAvoidTolls.isChecked = app.prefs.avoidTolls
        chipPreviewAvoidHighways.isChecked = app.prefs.avoidHighways
        chipPreviewAvoidFerries.isChecked = app.prefs.avoidFerries
        chipPreviewAvoidUnpaved.isChecked = app.prefs.avoidUnpaved
        chipPreviewAvoidTolls.setOnCheckedChangeListener { _, checked ->
            if (app.prefs.avoidTolls != checked) {
                app.prefs.avoidTolls = checked
                app.navEngine.recalculatePreviewIfActive()
            }
            syncPreviewAvoidChips()
        }
        chipPreviewAvoidHighways.setOnCheckedChangeListener { _, checked ->
            if (app.prefs.avoidHighways != checked) {
                app.prefs.avoidHighways = checked
                app.navEngine.recalculatePreviewIfActive()
            }
            syncPreviewAvoidChips()
        }
        chipPreviewAvoidFerries.setOnCheckedChangeListener { _, checked ->
            if (app.prefs.avoidFerries != checked) {
                app.prefs.avoidFerries = checked
                app.navEngine.recalculatePreviewIfActive()
            }
            syncPreviewAvoidChips()
        }
        chipPreviewAvoidUnpaved.setOnCheckedChangeListener { _, checked ->
            if (app.prefs.avoidUnpaved != checked) {
                app.prefs.avoidUnpaved = checked
                app.navEngine.recalculatePreviewIfActive()
            }
            syncPreviewAvoidChips()
        }
        chipPreviewStops.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val stops = app.navEngine.state.value.route?.waypoints.orEmpty()
            if (stops.isNotEmpty()) showStopsManagerSheet() else showAddStopSheet(initialCategory = null)
        }
        chipPreviewTurns.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            showTurnListSheet()
        }
        chipPreviewShare.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val st = app.navEngine.state.value
            val route = st.route ?: return@setOnClickListener
            val isArabic = Formatters.isArabic(this)
            val origin = st.displayLocation.takeIf { st.hasLocationFix }
            val text = com.sahl.maps.nav.ShareRouteFormatter.formatRouteLink(
                route = route,
                origin = origin,
                isArabic = isArabic
            )
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }, getString(R.string.preview_share_route)))
        }

        fabCompass.setOnClickListener {
            val cur = map?.cameraPosition ?: return@setOnClickListener
            // Pause followUser so ChoreographerNavLoop doesn't immediately snap back to heading-up
            if (followUser && app.navEngine.state.value.mode == NavMode.NAVIGATING) {
                followUser = false
                updateRecenterPillVisibility()
                scheduleAutoRecenterIfNavigating()
            }
            val northPos = CameraPosition.Builder(cur).bearing(0.0).build()
            map?.easeCamera(CameraUpdateFactory.newCameraPosition(northPos), 450)
        }

        btnMapLayers.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            showMapLayersSheet()
        }
        btnMapLayers.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val nextMode = nextMapThemeMode(app.prefs.mapThemeMode)
            app.prefs.mapThemeMode = nextMode
            applyMapStyle(force = true)
            val labelRes = when (nextMode) {
                MapsPrefs.MapThemeMode.AUTO -> R.string.theme_auto
                MapsPrefs.MapThemeMode.DAY -> R.string.theme_day_short
                MapsPrefs.MapThemeMode.NIGHT -> R.string.theme_night_short
            }
            Toast.makeText(
                this,
                getString(R.string.theme_changed_fmt, getString(labelRes)),
                Toast.LENGTH_SHORT
            ).show()
            true
        }

        btnTraffic.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val on = app.navEngine.toggleTraffic()
            val mlMap = map
            if (mlMap != null) {
                mlMap.getStyle { style ->
                    val toggled = MapRouteRenderer.setTrafficLayerVisible(style, on)
                    if (!toggled) {
                        applyMapStyle(force = true)
                    }
                }
            } else {
                applyMapStyle(force = true)
            }
            if (on) refreshIncidentsForVisibleBounds(force = true)
            Toast.makeText(this, if (on) R.string.traffic_on else R.string.traffic_off, Toast.LENGTH_SHORT).show()
        }

        btnVoice.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val nextMode = app.navEngine.cycleVoiceMode()
            val msgRes = when (nextMode) {
                MapsPrefs.VoiceMode.ALL -> R.string.voice_mode_all
                MapsPrefs.VoiceMode.ALERTS_ONLY -> R.string.voice_mode_alerts_only
                MapsPrefs.VoiceMode.MUTED -> R.string.voice_mode_muted
            }
            Toast.makeText(this, msgRes, Toast.LENGTH_SHORT).show()
        }

        btnAddStop.setOnClickListener {
            val stops = app.navEngine.state.value.route?.waypoints.orEmpty()
            if (stops.isNotEmpty()) {
                showStopsManagerSheet()
            } else {
                showAddStopSheet(initialCategory = null)
            }
        }

        btnShareEta.setOnClickListener {
            shareActiveEta()
        }

        btnOverview.setOnClickListener {
            val st = app.navEngine.state.value
            val route = st.route ?: return@setOnClickListener
            autoRecenterJob?.cancel()
            isOverviewMode = !isOverviewMode
            if (isOverviewMode) {
                followUser = false
                fitRouteBounds(route.points)
            } else {
                recenterActiveCamera()
            }
            updateRecenterPillVisibility()
        }

        val recenterAction = View.OnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            recenterActiveCamera()
        }
        fabRecenter.setOnClickListener(recenterAction)
        fabRecenter.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val st = app.navEngine.state.value
            if (!st.hasLocationFix) {
                Toast.makeText(this, R.string.location_unavailable_toast, Toast.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }
            val pt = st.displayLocation
            val coordsUrl = "https://maps.google.com/?q=${String.format(Locale.US, "%.6f,%.6f", pt.lat, pt.lon)}"
            val shareText = getString(R.string.share_my_location_fmt, coordsUrl)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }, getString(R.string.share_my_location_title)))
            true
        }
        btnRecenterPill.setOnClickListener(recenterAction)

        btnReportHazard.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            showReportHazardSheet()
        }
        btnMarkSpeedBump.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val pt = app.navEngine.state.value.displayLocation
            val beforeCount = app.savedBumps.count()
            val saved = app.savedBumps.addBump(pt)
            if (saved == null) return@setOnClickListener
            val isNew = app.savedBumps.count() > beforeCount
            refreshMapSpeedBumps()
            if (isNew) {
                com.google.android.material.snackbar.Snackbar.make(
                    it,
                    R.string.speed_bump_saved,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                    .setAction(R.string.speed_bump_undo) {
                        app.savedBumps.removeById(saved.id)
                        refreshMapSpeedBumps()
                    }.show()
            } else {
                Toast.makeText(this, R.string.speed_bump_already_saved, Toast.LENGTH_SHORT).show()
            }
        }

        btnReportStillThere.setOnClickListener {
            app.navEngine.state.value.upcomingReport?.let { rep ->
                app.navEngine.confirmUpcomingReport(rep.id)
                Toast.makeText(this, R.string.report_thanks, Toast.LENGTH_SHORT).show()
            }
        }
        btnReportNotThere.setOnClickListener {
            app.navEngine.state.value.upcomingReport?.let { rep ->
                app.navEngine.dismissUpcomingReport(rep.id)
            }
        }
        btnFasterRouteSwitch.setOnClickListener { app.navEngine.acceptFasterRoute() }
        btnFasterRouteKeep.setOnClickListener { app.navEngine.dismissFasterRoute() }
        btnSimulateRoute.setOnClickListener {
            autoRecenterJob?.cancel()
            previewStepOffset = 0
            isOverviewMode = false
            followUser = true
            updateRecenterPillVisibility()
            app.navEngine.startSimulatedDrive()
        }
        btnSimPill.setOnClickListener {
            app.navEngine.endSimulationAndReturnToMyLocation()
            recenterActiveCamera()
        }
        btnArrivedDone.setOnClickListener { app.navEngine.stopNavigation() }

        btnCancelPreview.setOnClickListener {
            autoRecenterJob?.cancel()
            lastFittedRouteId = -1L
            isOverviewMode = false
            map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
            app.navEngine.stopNavigation()
        }

        btnEndNav.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            hideKeyboard()
            autoRecenterJob?.cancel()
            lastFittedRouteId = -1L
            isOverviewMode = false
            runCatching { app.navEngine.stopNavigation() }
        }

        btnStartOrEnd.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            hideKeyboard()
            autoRecenterJob?.cancel()
            when (app.navEngine.state.value.mode) {
                NavMode.PREVIEW -> {
                    isOverviewMode = false
                    followUser = true
                    updateRecenterPillVisibility()
                    runCatching { app.navEngine.startNavigation() }
                    if (!NavigationService.hasLocationPermission(this)) {
                        runCatching { requestLocationIfNeeded() }
                    }
                }
                NavMode.NAVIGATING, NavMode.ARRIVED -> {
                    lastFittedRouteId = -1L
                    isOverviewMode = false
                    runCatching { app.navEngine.stopNavigation() }
                }
                NavMode.EXPLORE -> Unit
            }
        }
    }

    private fun triggerNavCameraSwoop(
        durationMs: Long = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS,
        resetLiveCameraTarget: Boolean = false
    ): Boolean {
        val mlMap = map ?: return false
        val cp = mlMap.cameraPosition
        val target = cp.target ?: return false
        runCatching { mlMap.cancelTransitions() }
        navFrameLoop.startCameraSwoopFrom(
            currentTarget = GeoPoint(target.latitude, target.longitude),
            currentBearing = cp.bearing.toFloat(),
            currentZoom = cp.zoom,
            currentPitch = cp.tilt,
            durationMs = durationMs,
            resetLiveCameraTarget = resetLiveCameraTarget
        )
        return true
    }

    private fun recenterActiveCamera() {
        autoRecenterJob?.cancel()
        previewStepOffset = 0
        followUser = true
        isOverviewMode = false
        updateRecenterPillVisibility()
        val st = app.navEngine.state.value
        if (st.mode == NavMode.NAVIGATING) {
            // Ensure ChoreographerNavLoop is seeded with the current live vehicle position & active nav
            // mode even if waking from stationary 0 FPS sleep or returning from Overview / background.
            val useCompass = bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)
            val effectiveBearing = if (useCompass && lastCompassBearing != null) {
                lastCompassBearing!!
            } else {
                st.bearingDegrees
            }
            navFrameLoop.onLocationFix(
                target = st.displayLocation,
                targetBearing = effectiveBearing,
                targetAccuracy = st.accuracyMeters,
                speedKmh = st.speedKmh.toFloat(),
                routePoints = st.route?.points,
                hintSegmentIndex = st.traversedPointIndex,
                isActiveNav = true,
                distanceToNextStepMeters = st.distanceToNextStepMeters,
                upcomingManeuver = st.currentStep?.maneuver,
                speedMps = st.speedMps,
                fixElapsedNanos = st.lastFixElapsedNanos
            )
            if (!triggerNavCameraSwoop(durationMs = 680L, resetLiveCameraTarget = true)) {
                val (zoom, tilt) = MapRouteRenderer.navAdaptiveCamera(
                    speedKmh = st.speedKmh.toFloat(),
                    distanceToNextStepMeters = st.distanceToNextStepMeters,
                    upcomingManeuver = st.currentStep?.maneuver
                )
                navFrameLoop.snapCameraTo(
                    point = st.displayLocation,
                    bearing = effectiveBearing,
                    zoom = zoom,
                    pitch = tilt
                )
            }
        } else {
            navFrameLoop.cancelCameraSwoop()
            runCatching { map?.cancelTransitions() }
            centerOn(st.displayLocation, zoom = 15.0, bearing = 0f)
        }
    }

    private fun ensureJamAheadPill(): android.widget.TextView {
        jamAheadPill?.let { return it }
        val pill = android.widget.TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            val padH = dp(this@MainActivity, 14f)
            val padV = dp(this@MainActivity, 7f)
            setPadding(padH, padV, padH, padV)
            elevation = dp(this@MainActivity, 8f).toFloat()
        }
        val parent = findViewById<android.widget.LinearLayout>(R.id.navTopGroup)
        val lp = android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(this@MainActivity, 8f)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        parent.addView(pill, lp)
        jamAheadPill = pill
        return pill
    }

    internal fun snackbarAnchor(): View? {
        val candidate = if (app.navEngine.state.value.mode == NavMode.EXPLORE) {
            exploreBottomSheet
        } else {
            bottomOverlayContainer
        }
        return candidate.takeIf { it.isAttachedToWindow && it.visibility == View.VISIBLE }
    }

    private fun updateJamAheadPill(st: NavState) {
        val jam = if (st.mode == NavMode.NAVIGATING && st.upcomingCamera == null) {
            com.sahl.maps.nav.TrafficAheadPolicy.findJamAhead(st.route, st.traversedPointIndex)
        } else null
        val slidePx = dp(this, 10f).toFloat()
        if (jam == null) {
            jamAheadPill?.removeCallbacks(jamAheadAutoDismissRunnable)
            lastJamAheadKey = ""
            jamAheadPill?.let { HudCraftAnimator.setAlertBannerVisible(it, visible = false, slideOffsetPx = slidePx) }
            return
        }
        val jamKey = "${st.routeId}:${jam.distanceMeters / 100}:${jam.severity.name}"
        if (jamKey == jamAheadDismissedKey) {
            jamAheadPill?.let { HudCraftAnimator.setAlertBannerVisible(it, visible = false, slideOffsetPx = slidePx) }
            return
        }
        val pill = ensureJamAheadPill()
        if (jamKey != lastJamAheadKey) {
            lastJamAheadKey = jamKey
            pill.removeCallbacks(jamAheadAutoDismissRunnable)
            pill.postDelayed(jamAheadAutoDismissRunnable, 12_000L)
        }
        val isArabic = resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true) == true
        pill.text = com.sahl.maps.nav.TrafficAheadPolicy.formatJamAheadMessage(
            distanceMeters = jam.distanceMeters,
            delaySeconds = jam.delaySeconds,
            isArabic = isArabic
        )
        val fillColor = when {
            jam.isSevere -> android.graphics.Color.parseColor("#E6D50000")
            jam.severity == com.sahl.maps.data.CongestionLevel.HEAVY -> android.graphics.Color.parseColor("#E6FF3B30")
            else -> android.graphics.Color.parseColor("#E6B45309")
        }
        val strokeColor = when {
            jam.isSevere || jam.severity == com.sahl.maps.data.CongestionLevel.HEAVY -> android.graphics.Color.parseColor("#FFFFA39E")
            else -> android.graphics.Color.parseColor("#FFFFD54F")
        }
        pill.background = roundedDrawable(
            fillColor = fillColor,
            radiusDp = 999f,
            context = this,
            strokeColor = strokeColor,
            strokeDp = 1.4f
        )
        HudCraftAnimator.setAlertBannerVisible(pill, visible = true, slideOffsetPx = slidePx)
    }

    internal fun updateRecenterPillVisibility() {
        val st = app.navEngine.state.value
        // Single Recenter pill during active navigation when user has panned away or entered overview.
        // Always hidden immediately whenever camera follow is active.
        btnRecenterPill.visibility = if (shouldShowRecenterPill(st.mode, followUser, isOverviewMode)) {
            View.VISIBLE
        } else View.GONE
    }

    internal fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.search_hint))
        }
        if (intent.resolveActivity(packageManager) != null) {
            voiceSearchLauncher.launch(intent)
        } else {
            Toast.makeText(this, R.string.voice_search_unavailable, Toast.LENGTH_SHORT).show()
        }
    }


    private fun styleQuickChip(chip: Chip, pal: SahlUiPalette) {
        chip.setEnsureMinTouchTargetSize(false)
        chip.shapeAppearanceModel = chip.shapeAppearanceModel
            .toBuilder()
            .setAllCornerSizes(com.google.android.material.shape.RelativeCornerSize(0.5f))
            .build()
        chip.chipBackgroundColor = ColorStateList.valueOf(if (pal.isDark) 0xEB132520.toInt() else pal.glassSurface)
        chip.chipStrokeColor = ColorStateList.valueOf(if (pal.isDark) 0x4CE2C25B else pal.hairline)
        chip.chipStrokeWidth = dp(this, 1f).toFloat()
        chip.chipIconSize = dp(this, 17f).toFloat()
        chip.elevation = dp(this, 3f).toFloat()
        chip.fontFeatureSettings = "tnum"
        chip.setTextColor(pal.textPrimary)
        chip.chipIconTint = ColorStateList.valueOf(SahlDesignComponents.accentOf(pal))
    }

    internal fun refreshParkingChip() {
        val hasParked = app.savedPlaces.parkedCar != null
        chipMyCar.visibility = if (hasParked) View.VISIBLE else View.GONE
        chipParking.visibility = if (hasParked) View.GONE else View.VISIBLE
        chipParking.text = getString(if (hasParked) R.string.chip_parking else R.string.chip_save_parking)
        if (hasParked) {
            styleQuickChip(chipMyCar, palette())
            chipMyCar.requestLayout()
            chipMyCar.invalidate()
        }
    }

    private fun shareActiveEta() {
        val st = app.navEngine.state.value
        val dest = st.route?.destination ?: return
        val destName = dest.displayTitle.ifBlank { return }
        val arrivalClock = Formatters.formatArrivalClock(this, st.remainingTimeSeconds)
        val isArabic = Formatters.isArabic(this)
        val text = com.sahl.maps.nav.ShareEtaFormatter.format(
            isArabic = isArabic,
            destName = destName,
            arrivalClock = arrivalClock,
            remainingSeconds = st.remainingTimeSeconds,
            lat = dest.point.lat,
            lon = dest.point.lon,
            remainingDistanceMeters = st.remainingDistanceMeters,
            stopCount = st.route?.waypoints?.size ?: 0
        )
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }, getString(R.string.share_eta_btn)))
    }

    private fun maybeRefreshCommuteBadges(st: NavState) {
        if (st.mode != NavMode.EXPLORE || !st.hasLocationFix || !isNetworkOnline) return
        val tomtomKey = app.prefs.tomtomApiKey
        val googleKey = app.prefs.googlePlacesApiKey
        val engine = app.prefs.routingEngine
        if (tomtomKey.isBlank() && (engine != MapsPrefs.RoutingEngine.GOOGLE_ROUTES || googleKey.isBlank())) return
        val home = app.savedPlaces.home
        val work = app.savedPlaces.work
        if (home == null) {
            chipHome.text = getString(R.string.chip_home)
            chipSearchHome.text = getString(R.string.chip_home)
        }
        if (work == null) {
            chipWork.text = getString(R.string.chip_work)
            chipSearchWork.text = getString(R.string.chip_work)
        }
        if (home == null && work == null) return
        val now = System.currentTimeMillis()
        if (!commutePeekLimiter.shouldFetch(now)) return
        commutePeekLimiter.markFetched(now)
        val origin = st.displayLocation
        val lang = if (Formatters.isArabic(this)) "ar" else "en-US"
        lifecycleScope.launch {
            val client = TomTomClient()
            val googleClient = GoogleRoutesClient()
            val homeJob = home?.let { place ->
                async {
                    RoutingCoordinator.calculateRoutes(
                        requestedEngine = engine,
                        origin = origin,
                        destination = place,
                        language = lang,
                        tomtomApiKey = tomtomKey,
                        googleApiKey = googleKey,
                        avoidTolls = app.prefs.avoidTolls,
                        avoidHighways = app.prefs.avoidHighways,
                        avoidFerries = app.prefs.avoidFerries,
                        travelMode = TravelMode.CAR,
                        maxAlternatives = 0,
                        tomtomClient = client,
                        googleClient = googleClient
                    ).result.getOrNull()?.firstOrNull()
                }
            }
            val workJob = work?.let { place ->
                async {
                    RoutingCoordinator.calculateRoutes(
                        requestedEngine = engine,
                        origin = origin,
                        destination = place,
                        language = lang,
                        tomtomApiKey = tomtomKey,
                        googleApiKey = googleKey,
                        avoidTolls = app.prefs.avoidTolls,
                        avoidHighways = app.prefs.avoidHighways,
                        avoidFerries = app.prefs.avoidFerries,
                        travelMode = TravelMode.CAR,
                        maxAlternatives = 0,
                        tomtomClient = client,
                        googleClient = googleClient
                    ).result.getOrNull()?.firstOrNull()
                }
            }
            homeJob?.await()?.let { route ->
                val label = "${getString(R.string.chip_home)} · ${Formatters.formatDuration(this@MainActivity, route.travelTimeSeconds)}"
                chipHome.text = label
                chipSearchHome.text = label
            }
            workJob?.await()?.let { route ->
                val label = "${getString(R.string.chip_work)} · ${Formatters.formatDuration(this@MainActivity, route.travelTimeSeconds)}"
                chipWork.text = label
                chipSearchWork.text = label
            }
        }
    }

    private fun updateGentleRemembrance(st: NavState) {
        val enabled = app.prefs.gentleRemembranceEnabled
        if (st.mode != NavMode.NAVIGATING) gentleRemembrancePolicy.onNavigationEnded()
        if (!enabled) {
            dhikrSnackbar?.dismiss()
            dhikrSnackbar = null
            gentleRemembrancePolicy.updateDhikr(false, false, st.speedKmh, false, android.os.SystemClock.elapsedRealtime())
            lastRemembranceMode = st.mode
            lastRemembranceRouteId = st.routeId
            return
        }
        // Only a mode transition starts a trip; a routeId change while navigating is a reroute.
        val isNewNavigation = st.mode == NavMode.NAVIGATING &&
            lastRemembranceMode != NavMode.NAVIGATING
        if (isNewNavigation && !st.isSimulating &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            gentleRemembrancePolicy.shouldShowTravelDua(st.routeId, isSimulating = false)
        ) {
            Snackbar.make(topOverlayContainer, R.string.remembrance_travel_dua, 5_000)
                .apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                .setBackgroundTint(palette().glassSurface)
                .setTextColor(palette().textPrimary)
                .show()
        }
        val confirmedHeavyTraffic = st.route?.trafficSections?.any { section ->
            section.endPointIndex > st.traversedPointIndex &&
                section.level == CongestionLevel.HEAVY
        } == true
        val showDhikr = gentleRemembrancePolicy.updateDhikr(
            activeNavigation = st.mode == NavMode.NAVIGATING,
            isSimulating = st.isSimulating,
            speedKmh = st.speedKmh,
            confirmedHeavyTraffic = confirmedHeavyTraffic,
            nowMs = android.os.SystemClock.elapsedRealtime()
        )
        if (showDhikr && dhikrSnackbar == null) {
            dhikrSnackbar = Snackbar.make(topOverlayContainer, R.string.remembrance_dhikr, Snackbar.LENGTH_INDEFINITE)
                .apply { snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                .setBackgroundTint(palette().glassSurface)
                .setTextColor(palette().textPrimary)
                .also { it.show() }
        } else if (!showDhikr && dhikrSnackbar != null) {
            dhikrSnackbar?.dismiss()
            dhikrSnackbar = null
        }
        lastRemembranceMode = st.mode
        lastRemembranceRouteId = st.routeId
    }

    private fun observeNavState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                NavigationService.carSessionActiveFlow.collect {
                    if (!isFinishing && !isDestroyed) {
                        val cur = app.navEngine.state.value
                        updatePictureInPictureParams(cur)
                        if (dismissPictureInPictureIfNeeded(cur)) return@collect
                        syncPhoneMapCarCompanionState()
                    }
                }
            }
        }
        lifecycleScope.launch {
            app.navEngine.state.collectLatest { st ->
                if (isFinishing || isDestroyed) return@collectLatest
                if (dismissPictureInPictureIfNeeded(st)) return@collectLatest
                if (st.mode != lastPipMode ||
                    st.voiceMode != lastPipVoiceMode ||
                    NavigationService.carSessionActive != lastPipCarActive
                ) {
                    updatePictureInPictureParams(st)
                }
                if (isUiVisible) {
                    renderState(st)
                } else if (aaCompanionOverlay.visibility == View.VISIBLE) {
                    renderAaCompanionTripCard(st)
                }
            }
        }
        lifecycleScope.launch {
            app.cameraStore.camerasRevision.collectLatest { rev ->
                if (rev <= 0L || isFinishing || isDestroyed || !isUiVisible) return@collectLatest
                map?.getStyle { style ->
                    if (isFinishing || isDestroyed) return@getStyle
                    refreshMapCamerasAsync(style, force = true)
                    val camScale = app.prefs.cameraIconScale
                    if (camScale != lastResumedCamScale) {
                        lastResumedCamScale = camScale
                        MapRouteRenderer.updateCameraIconScale(style, camScale)
                    }
                    val overlayKey = "${app.prefs.showTrafficIncidents}|${app.prefs.showSpeedCameras}"
                    if (overlayKey != lastResumedOverlayVisKey) {
                        lastResumedOverlayVisKey = overlayKey
                        MapRouteRenderer.setOverlayVisibility(
                            style = style,
                            showIncidents = app.prefs.showTrafficIncidents,
                            showCameras = app.prefs.showSpeedCameras
                        )
                    }
                }
            }
        }
        lifecycleScope.launch {
            app.savedPlaces.placesRevision.collectLatest { rev ->
                if (rev <= 0L || isFinishing || isDestroyed || !isUiVisible) return@collectLatest
                map?.getStyle { style ->
                    if (isFinishing || isDestroyed) return@getStyle
                    MapRouteRenderer.updateSavedPins(
                        style = style,
                        home = app.savedPlaces.home,
                        work = app.savedPlaces.work,
                        parkedCar = app.savedPlaces.parkedCar,
                        favorites = if (app.prefs.showFavoritePins) app.savedPlaces.getFavorites() else emptyList()
                    )
                }
                recentsDirty = true
                if (app.navEngine.state.value.mode == NavMode.EXPLORE) {
                    refreshRecents()
                    recentsDirty = false
                }
            }
        }
        lifecycleScope.launch {
            app.navEngine.notices.collect { notice ->
                if (!isFinishing && !isDestroyed && isUiVisible && notice.isNotBlank()) {
                    Toast.makeText(this@MainActivity, notice, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderState(st: NavState) {
        if (dismissPictureInPictureIfNeeded(st)) return
        updateGentleRemembrance(st)
        if (aaCompanionOverlay.visibility == View.VISIBLE) {
            renderAaCompanionTripCard(st)
        }
        st.errorMessage?.let { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            app.navEngine.clearError()
        }

        val pal = palette()
        val activeTrafficTint = SahlDesignComponents.accentOf(pal)
        val trafficTint = if (st.showTraffic) activeTrafficTint else pal.textSecondary
        btnTraffic.imageTintList = ColorStateList.valueOf(trafficTint)
        btnTraffic.background = if (st.showTraffic) {
            SahlDesignComponents.tonalCircleDrawable(this, pal, activeTrafficTint)
        } else {
            android.util.TypedValue().let { tv ->
                theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
                if (tv.resourceId != 0) ContextCompat.getDrawable(this, tv.resourceId) else null
            }
        }

        val voiceMode = st.voiceMode
        btnVoice.setImageResource(
            when (voiceMode) {
                MapsPrefs.VoiceMode.MUTED -> R.drawable.ic_voice_off
                else -> R.drawable.ic_voice
            }
        )
        btnVoice.alpha = if (voiceMode == MapsPrefs.VoiceMode.ALERTS_ONLY) 0.72f else 1.0f
        btnVoice.contentDescription = getString(
            when (voiceMode) {
                MapsPrefs.VoiceMode.ALL -> R.string.voice_mode_all
                MapsPrefs.VoiceMode.ALERTS_ONLY -> R.string.voice_mode_alerts_only
                MapsPrefs.VoiceMode.MUTED -> R.string.voice_mode_muted
            }
        )
        val voiceTint = when (voiceMode) {
            MapsPrefs.VoiceMode.MUTED ->
                if (pal.isDark) ContextCompat.getColor(this, R.color.sahl_muted_dark)
                else ContextCompat.getColor(this, R.color.sahl_muted_light)
            MapsPrefs.VoiceMode.ALERTS_ONLY -> pal.gold
            MapsPrefs.VoiceMode.ALL -> if (pal.isDark) pal.gold else pal.emerald
        }
        btnVoice.imageTintList = ColorStateList.valueOf(voiceTint)
        btnVoice.background = if (voiceMode != MapsPrefs.VoiceMode.MUTED) {
            SahlDesignComponents.tonalCircleDrawable(this, pal, voiceTint)
        } else {
            android.util.TypedValue().let { tv ->
                theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
                if (tv.resourceId != 0) ContextCompat.getDrawable(this, tv.resourceId) else null
            }
        }

        val inPip = isInPictureInPictureMode
        val isActivelyNavigating = st.mode == NavMode.NAVIGATING
        val isNav = st.mode == NavMode.NAVIGATING || st.mode == NavMode.ARRIVED
        val isPreview = st.mode == NavMode.PREVIEW
        val isArrivedSummary = st.mode == NavMode.ARRIVED && st.tripSummary != null
        val modeChanged = st.mode != lastRenderedMode
        lastRenderedMode = st.mode
        if (st.mode != lastPipMode ||
            st.voiceMode != lastPipVoiceMode ||
            NavigationService.carSessionActive != lastPipCarActive
        ) {
            updatePictureInPictureParams(st)
        }

        if (modeChanged) {
            phoneCameraController.reset()
            if (isActivelyNavigating) {
                isOverviewMode = false
                followUser = true
            }
            NavHudTransitionHelper.beginSafeModeTransition(topOverlayContainer, bottomOverlayContainer)
        }
        if (st.routeId != lastCameraRouteId) {
            lastCameraRouteId = st.routeId
            phoneCameraController.reset()
        }

        // Auto-pan Explore map ONCE to the user's real GPS location (never leave users outside Doha stuck on Doha)
        if (st.mode == NavMode.EXPLORE && st.hasLocationFix && !hasAutoPannedToFirstFix) {
            hasAutoPannedToFirstFix = true
            centerOn(st.displayLocation, zoom = 15.0)
        }

        // Keep screen awake during Phone-only active navigation; never burn phone screen + double
        // OpenGL GPU when Android Auto is driving the car head-unit display.
        if (isActivelyNavigating && !NavigationService.carSessionActive) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (isActivelyNavigating) {
            stopPassiveLocation()
        } else {
            autoRecenterJob?.cancel()
            if (isUiVisible && !isPassiveLocationRunning) {
                startPassiveLocation()
            }
        }

        val cam = st.upcomingCamera
        val camDist = st.distanceToUpcomingCameraMeters
        val showCameraAlert = cam != null && camDist != null && !isPreview && st.mode != NavMode.ARRIVED

        exploreTopGroup.visibility = if (isNav) View.GONE else View.VISIBLE
        quickChipsScroll.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        mapControlDockCard.visibility = if (isPreview || st.mode == NavMode.ARRIVED) View.GONE else View.VISIBLE
        btnMapLayers.visibility = if (isActivelyNavigating) View.GONE else View.VISIBLE
        btnTraffic.visibility = if (isActivelyNavigating || isPreview || st.mode == NavMode.ARRIVED) View.GONE else View.VISIBLE
        btnReportHazard.visibility = if (isPreview || st.mode == NavMode.ARRIVED) View.GONE else View.VISIBLE
        btnMarkSpeedBump.visibility = if (isActivelyNavigating || isPreview || st.mode == NavMode.ARRIVED) View.GONE else View.VISIBLE
        fabRecenter.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        maneuverBannerCard.visibility = if (isActivelyNavigating) View.VISIBLE else View.GONE
        val showBumpAlertPrelim = !showCameraAlert &&
            app.prefs.speedBumpsEnabled &&
            st.upcomingSpeedBump != null &&
            st.distanceToUpcomingSpeedBumpMeters != null
        navTopGroup.visibility = if (isActivelyNavigating || showCameraAlert || showBumpAlertPrelim) View.VISIBLE else View.GONE
        NavHudTransitionHelper.setExploreSheetVisible(
            exploreBottomSheet,
            exploreSheetBehavior,
            st.mode == NavMode.EXPLORE && !st.isCalculatingRoute && !inPip
        )
        bottomCard.visibility = if (st.mode == NavMode.EXPLORE && !st.isCalculatingRoute) View.GONE else View.VISIBLE
        routeLoadingGroup.visibility = if (st.isCalculatingRoute && !isPreview && !isNav) View.VISIBLE else View.GONE
        if (st.isCalculatingRoute && !isPreview && !isNav) {
            tvRouteLoadingTitle.text = st.pendingDestination?.displayTitle.orEmpty()
        }
        arrivedSummaryGroup.visibility = if (isArrivedSummary) View.VISIBLE else View.GONE
        navBottomGroup.visibility = if ((isPreview || isNav) && !isArrivedSummary) View.VISIBLE else View.GONE
        previewOptionsScroll.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnVoice.visibility = if (isActivelyNavigating) View.VISIBLE else View.GONE
        btnAddStop.visibility = if (isActivelyNavigating) View.VISIBLE else View.GONE
        btnOverview.visibility = if (isActivelyNavigating) View.VISIBLE else View.GONE

        val alertSlidePx = dp(this, 12f).toFloat()
        val speedAlert = com.sahl.maps.nav.SpeedHudPolicy.alertLevel(st.speedKmh, st.currentSpeedLimitKmh)

        // Update phone Upcoming Camera alert banner (visible during both active nav & free-drive)
        if (showCameraAlert && !inPip) {
            val steppedCamDist = com.sahl.maps.nav.CameraAlertEngine.stepDistanceMeters(camDist!!)
            ivCameraAlertIcon.setImageResource(
                when (cam!!.type) {
                    com.sahl.maps.data.CameraType.RED_LIGHT -> R.drawable.ic_camera_red_light
                    com.sahl.maps.data.CameraType.SEATBELT_PHONE -> R.drawable.ic_camera_seatbelt
                    else -> R.drawable.ic_speed_camera
                }
            )
            tvCameraAlertTitle.text = app.navEngine.cameraTypeLabel(cam.type)
            tvCameraAlertDist.text = Formatters.formatDistance(this, steppedCamDist)
            val verifiedLimit = com.sahl.maps.data.CameraStore.verifiedSpeedLimitKmh(cam)
            if (verifiedLimit != null) {
                tvCameraAlertSpeedBadge.text = verifiedLimit.toString()
                tvCameraAlertSpeedBadge.visibility = View.VISIBLE
            } else {
                tvCameraAlertSpeedBadge.visibility = View.GONE
            }
            val leadRangeM = com.sahl.maps.nav.CameraAlertEngine
                .leadDistanceMetersForSpeed(st.speedKmh.toFloat())
                .toInt()
                .coerceAtLeast(300)
            cameraApproachProgress.max = leadRangeM
            cameraApproachProgress.progress = (leadRangeM - camDist.coerceIn(0, leadRangeM))
            val overCamLimit = verifiedLimit != null && st.speedKmh > verifiedLimit
            cameraApproachProgress.progressTintList = ColorStateList.valueOf(
                if (overCamLimit) 0xFFEF4444.toInt() else pal.gold
            )
            if (cam.id != lastHapticCameraId) {
                lastHapticCameraId = cam.id
                cameraAlertCard.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            HudCraftAnimator.setAlertBannerVisible(cameraAlertCard, visible = true, slideOffsetPx = alertSlidePx)
            cameraAlertPulseController?.setPulsing(
                HudCraftAnimator.shouldPulseCameraAlert(camDist, speedAlert) ||
                    (overCamLimit && camDist < HudCraftAnimator.CAMERA_PULSE_DISTANCE_METERS)
            )
        } else {
            lastHapticCameraId = null
            tvCameraAlertSpeedBadge.visibility = View.GONE
            cameraApproachProgress.progress = 0
            cameraAlertPulseController?.setPulsing(false)
            HudCraftAnimator.setAlertBannerVisible(cameraAlertCard, visible = false, slideOffsetPx = alertSlidePx)
        }
        tvTunnelDrPill.visibility = if (isActivelyNavigating && st.isInTunnelDeadReckoning && !inPip) {
            View.VISIBLE
        } else {
            View.GONE
        }
        val stopCount = st.route?.waypoints?.size ?: 0
        chipPreviewStops.text = if (stopCount > 0) {
            getString(R.string.stops_chip_label_fmt, stopCount)
        } else {
            getString(R.string.stops_chip_add)
        }
        // Auto-disable compass sensor while driving (>= 1.5 m/s) to save battery
        compassProvider.updateSpeedMps(st.speedKmh / 3.6f)

        divDock1.visibility = if (btnTraffic.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock2.visibility = if (btnVoice.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock3.visibility = if (btnAddStop.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock4.visibility = if (btnOverview.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock5.visibility = if (btnReportHazard.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock6.visibility = if (btnMarkSpeedBump.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        val bumpDist = st.distanceToUpcomingSpeedBumpMeters
        val showBumpAlert = !showCameraAlert &&
            app.prefs.speedBumpsEnabled &&
            st.upcomingSpeedBump != null &&
            bumpDist != null
        if (showBumpAlert) {
            tvSpeedBumpAlert.text = getString(
                R.string.speed_bump_ahead_fmt,
                Formatters.formatDistance(this, bumpDist!!)
            )
            speedBumpAlertPill.visibility = View.VISIBLE
        } else {
            speedBumpAlertPill.visibility = View.GONE
        }

        tripTrafficBar.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
        updateJamAheadPill(st)
        previewActionsRow.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnSimulateRoute.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnShareEta.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
        btnEndNav.visibility = if (isNav) View.VISIBLE else View.GONE
        val showSpeedHud = isNav || (st.travelMode == TravelMode.CAR && (st.speedKmh >= 5 || st.currentSpeedLimitKmh != null))
        speedCard.visibility = if (showSpeedHud) View.VISIBLE else View.GONE
        btnCancelPreview.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnSimPill.visibility = if (st.isSimulating) View.VISIBLE else View.GONE
        updateRecenterPillVisibility()
        updateRightRailTranslation()
        updateCompassTopMargin()

        val arrivedSummary = st.tripSummary
        if (isArrivedSummary && arrivedSummary != null) {
            tvArrivedTitle.text = getString(R.string.arrived_title_fmt, arrivedSummary.destinationName)
            tvArrivedDistance.text = Formatters.formatDistance(this, arrivedSummary.distanceMeters)
            tvArrivedDuration.text = Formatters.formatDuration(this, arrivedSummary.elapsedSeconds)
            val statsParts = mutableListOf<String>()
            if (arrivedSummary.averageSpeedKmh > 0 || arrivedSummary.maxSpeedKmh > 0) {
                statsParts.add(
                    getString(
                        R.string.trip_stats_avg_max_fmt,
                        arrivedSummary.averageSpeedKmh,
                        arrivedSummary.maxSpeedKmh
                    )
                )
            }
            if (arrivedSummary.timeSavedSeconds >= 60) {
                statsParts.add(getString(R.string.trip_stats_saved_fmt, arrivedSummary.timeSavedSeconds / 60))
            }
            tvArrivedStats.text = statsParts.joinToString(" · ")
            tvArrivedStats.visibility = if (statsParts.isNotEmpty()) View.VISIBLE else View.GONE
            val destPlace = st.route?.destination
            val alreadySaved = destPlace != null && app.savedPlaces.isFavorite(destPlace)
            btnArrivedSave.isEnabled = !alreadySaved
            btnArrivedSave.setText(if (alreadySaved) R.string.place_details_saved else R.string.arrived_save_favorite)
            val sideCue = st.arrivalSideCue
            if (!sideCue.isNullOrBlank()) {
                tvArrivedSideCue.text = sideCue
                tvArrivedSideCue.visibility = View.VISIBLE
            } else {
                tvArrivedSideCue.visibility = View.GONE
            }
            val showParked = st.travelMode == TravelMode.CAR && !st.isSimulating && app.savedPlaces.parkedCar != null
            tvArrivedParked.visibility = if (showParked) View.VISIBLE else View.GONE
            btnArrivedParkingNote.visibility = if (showParked) View.VISIBLE else View.GONE
            if (modeChanged && st.mode == NavMode.ARRIVED) {
                val destPt = st.route?.destination?.point
                val mlMap = map
                if (destPt != null && mlMap != null) {
                    val mid = com.sahl.maps.data.GeoPoint(
                        (st.displayLocation.lat + destPt.lat) * 0.5,
                        (st.displayLocation.lon + destPt.lon) * 0.5
                    )
                    runCatching {
                        mlMap.animateCamera(
                            CameraUpdateFactory.newCameraPosition(
                                org.maplibre.android.camera.CameraPosition.Builder()
                                    .target(LatLng(mid.lat, mid.lon))
                                    .zoom(18.0)
                                    .tilt(30.0)
                                    .build()
                            ),
                            800
                        )
                    }
                    mlMap.getStyle { style ->
                        MapRouteRenderer.updateSavedPins(
                            style = style,
                            home = app.savedPlaces.home,
                            work = app.savedPlaces.work,
                            parkedCar = app.savedPlaces.parkedCar,
                            favorites = if (app.prefs.showFavoritePins) app.savedPlaces.getFavorites() else emptyList()
                        )
                    }
                }
            }
        }

        if (st.mode == NavMode.EXPLORE && (modeChanged || recentsDirty)) {
            recentsDirty = false
            refreshRecents()
            refreshParkingChip()
        }

        if (isPreview || isNav) {
            val route = st.route
            tvDestinationTitle.setTextIfChanged(route?.destination?.name.orEmpty())
            tvEtaMain.setTextIfChanged(Formatters.formatDuration(this, st.remainingTimeSeconds))
            val badgeText = Formatters.formatTrafficBadge(this, st.trafficDelaySeconds)
            tvTrafficBadge.setTextIfChanged(badgeText)
            tvTrafficBadge.visibility = if (badgeText.isBlank()) View.GONE else View.VISIBLE
            applyEtaTrafficColors(st, pal)
            tvEtaSub.setTextIfChanged(
                getString(
                    R.string.eta_sub_fmt,
                    Formatters.formatDistance(this, st.remainingDistanceMeters),
                    Formatters.formatArrivalClock(this, st.remainingTimeSeconds)
                )
            )

            btnStartOrEnd.text = getString(if (isPreview) R.string.start_navigation else R.string.end_navigation)
            btnStartOrEnd.icon = if (isPreview) ContextCompat.getDrawable(this, R.drawable.ic_nav_arrow) else null
            btnStartOrEnd.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (isPreview) R.color.sahl_deep_emerald else R.color.sahl_traffic_red)
            )

            // Rich alternative route selector cards in Preview mode (cached to avoid 1 Hz recreation)
            if (isPreview && st.alternatives.size > 1) {
                altRoutesScroll.visibility = View.VISIBLE
                val renderKey = "${st.routeId}:${st.selectedRouteIndex}:${st.alternatives.size}:${pal.isDark}:${st.alternatives.joinToString(",") { it.travelTimeSeconds.toString() }}"
                val fastestSec = st.alternatives.minOf { it.travelTimeSeconds }
                val fastestIdx = st.alternatives.indexOfFirst { it.travelTimeSeconds == fastestSec }
                if (renderKey != lastAltRoutesRenderKey) {
                    lastAltRoutesRenderKey = renderKey
                    altRoutesContainer.removeAllViews()
                }
                if (altRoutesContainer.childCount == 0) st.alternatives.forEachIndexed { idx, alt ->
                    val selected = idx == st.selectedRouteIndex
                    val isFastest = idx == fastestIdx
                    val deltaMin = ((alt.travelTimeSeconds - fastestSec) / 60).coerceAtLeast(0)
                    val card = MaterialCardView(this).apply {
                        radius = dp(this@MainActivity, 16f).toFloat()
                        setCardBackgroundColor(if (selected) (if (pal.isDark) 0xFF14523E.toInt() else pal.emerald) else pal.innerBg)
                        strokeColor = if (selected) pal.gold else pal.hairline
                        strokeWidth = dp(this@MainActivity, if (selected) 1.6f else 1f)
                        cardElevation = if (selected) dp(this@MainActivity, 5f).toFloat() else 0f
                        attachSahlPressSpring()
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            app.navEngine.selectAlternativeRoute(idx)
                        }
                    }
                    val severityDotColor = when {
                        alt.trafficDelaySeconds >= 300 -> 0xFFEF4444.toInt()
                        alt.trafficDelaySeconds >= 120 -> 0xFFF59E0B.toInt()
                        else -> 0xFF10B981.toInt()
                    }
                    val inner = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(this@MainActivity, 13f), dp(this@MainActivity, 9f), dp(this@MainActivity, 13f), dp(this@MainActivity, 9f))
                        val topRow = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(View(this@MainActivity).apply {
                                background = roundedDrawable(severityDotColor, 99f, this@MainActivity)
                            }, LinearLayout.LayoutParams(dp(this@MainActivity, 7f), dp(this@MainActivity, 7f)).apply {
                                marginEnd = dp(this@MainActivity, 6f)
                            })
                            addView(TextView(this@MainActivity).apply {
                                text = Formatters.formatDuration(this@MainActivity, alt.travelTimeSeconds)
                                setTextColor(if (selected) 0xFFFFFFFF.toInt() else pal.textPrimary)
                                textSize = 15f
                                fontFeatureSettings = "tnum"
                                setTypeface(typeface, Typeface.BOLD)
                            })
                            val badgeText = if (isFastest) getString(R.string.route_fastest)
                            else if (deltaMin > 0) getString(R.string.route_slower_fmt, deltaMin)
                            else ""
                            if (badgeText.isNotEmpty()) {
                                addView(TextView(this@MainActivity).apply {
                                    text = badgeText
                                    fontFeatureSettings = "tnum"
                                    val fastestUnselectedFg = SahlDesignComponents.accentOf(pal)
                                    setTextColor(
                                        if (isFastest) (if (selected) 0xFFFCE28B.toInt() else fastestUnselectedFg)
                                        else if (selected) 0xFFE2EDE8.toInt() else pal.textSecondary
                                    )
                                    textSize = 10.5f
                                    setTypeface(typeface, Typeface.BOLD)
                                    background = roundedDrawable(
                                        fillColor = when {
                                            isFastest && (selected || pal.isDark) -> 0x26E2C25B
                                            isFastest -> 0x1A0B5D4B
                                            selected -> 0x1EFFFFFF
                                            pal.isDark -> 0x18FFFFFF
                                            else -> 0x141B2A26
                                        },
                                        radiusDp = 99f,
                                        context = this@MainActivity
                                    )
                                    setPadding(dp(this@MainActivity, 6f), dp(this@MainActivity, 2f), dp(this@MainActivity, 6f), dp(this@MainActivity, 2f))
                                }, LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { marginStart = dp(this@MainActivity, 6f) })
                            }
                        }
                        addView(topRow)
                        addView(TextView(this@MainActivity).apply {
                            val distStr = Formatters.formatDistance(this@MainActivity, alt.lengthMeters)
                            val delayStr = Formatters.formatShortTrafficDelay(this@MainActivity, alt.trafficDelaySeconds)
                            text = if (delayStr != null) "$distStr · $delayStr" else distStr
                            fontFeatureSettings = "tnum"
                            setTextColor(if (selected) 0xFFD6EAE2.toInt() else pal.textSecondary)
                            textSize = 12f
                            setPadding(0, dp(this@MainActivity, 3f), 0, 0)
                        })
                    }
                    card.addView(inner)
                    altRoutesContainer.addView(card, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(this@MainActivity, 8f) })
                }
            } else {
                altRoutesScroll.visibility = View.GONE
                lastAltRoutesRenderKey = ""
            }
        }

        if (showSpeedHud) {
            tvSpeed.setTextIfChanged(st.speedKmh.toString())
        }
        phoneSpeedCardController?.update(
            alertLevel = speedAlert,
            speedLimitKmh = st.currentSpeedLimitKmh,
            pal = pal,
            visible = showSpeedHud,
            animate = true
        )

        if (isNav) {
            tripTrafficBar.update(st.route, st.traversedPointIndex)

            val stepAdvanced = lastObservedStepIndex >= 0 && st.currentStepIndex != lastObservedStepIndex
            if (st.currentStepIndex != lastObservedStepIndex) {
                previewStepOffset = 0
                lastObservedStepIndex = st.currentStepIndex
            }
            val steps = st.route?.steps.orEmpty()
            val clampedOffset = if (steps.isNotEmpty()) {
                previewStepOffset.coerceIn(0, (steps.lastIndex - st.currentStepIndex).coerceAtLeast(0))
            } else 0
            previewStepOffset = clampedOffset

            val displayStep = if (clampedOffset > 0) {
                steps.getOrNull(st.currentStepIndex + clampedOffset) ?: st.currentStep
            } else {
                st.currentStep
            }
            ivManeuverIcon.setImageResource(
                Formatters.maneuverIconRes(displayStep?.maneuver, displayStep?.roundaboutExitNumber)
            )
            tvTurnDistance.setTextIfChanged(
                when {
                    clampedOffset > 0 -> getString(
                        R.string.preview_step_fmt,
                        st.currentStepIndex + clampedOffset + 1,
                        steps.size
                    )
                    st.mode == NavMode.ARRIVED -> getString(R.string.arrived)
                    st.isRerouting -> getString(R.string.rerouting_calm_title)
                    else -> Formatters.formatDistance(this, st.distanceToNextStepMeters)
                }
            )
            val isAr = resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true) == true
            val roundaboutExitNum = if (!st.isRerouting && st.mode != NavMode.ARRIVED && displayStep?.maneuver == ManeuverKind.ROUNDABOUT) {
                displayStep.roundaboutExitNumber?.takeIf { it > 0 }
            } else null
            val roundaboutBadgeText = roundaboutExitNum?.let {
                com.sahl.maps.nav.RoundaboutExitHelper.formatExitBadge(it, isAr)
            }
            val exitBadgeText = roundaboutBadgeText ?: if (!st.isRerouting && st.mode != NavMode.ARRIVED) {
                com.sahl.maps.nav.HighwayExitHelper.formatPhoneBadge(displayStep, isAr)
            } else null
            val roadShieldText = if (exitBadgeText.isNullOrBlank() && !st.isRerouting && st.mode != NavMode.ARRIVED) {
                com.sahl.maps.nav.HighwayExitHelper.formatRoadShield(displayStep)
            } else null
            val signpostTextForRow = if (roundaboutBadgeText != null || st.isRerouting || st.mode == NavMode.ARRIVED) {
                ""
            } else {
                com.sahl.maps.nav.HighwayExitHelper.resolveStepExitSignpost(displayStep)
            }
            val showSignpostWithoutExit = exitBadgeText.isNullOrBlank() &&
                !roadShieldText.isNullOrBlank() &&
                signpostTextForRow.isNotBlank() &&
                !signpostTextForRow.equals(roadShieldText, ignoreCase = true)
            val hasExitOrRoadShield = !exitBadgeText.isNullOrBlank() || !roadShieldText.isNullOrBlank()
            tvTurnInstruction.setTextIfChanged(
                when {
                    st.isRerouting -> getString(R.string.rerouting_calm_sub)
                    st.mode == NavMode.ARRIVED -> st.route?.destination?.name.orEmpty()
                    roundaboutBadgeText != null -> {
                        val formatted = Formatters.formatStepInstruction(this, displayStep)
                        val prefix = "$roundaboutBadgeText · "
                        if (formatted.startsWith(prefix, ignoreCase = true)) {
                            formatted.removePrefix(prefix).trim().ifBlank { displayStep?.street.orEmpty().ifBlank { formatted } }
                        } else if (formatted.equals(roundaboutBadgeText, ignoreCase = true)) {
                            displayStep?.street.orEmpty().ifBlank { formatted }
                        } else {
                            formatted
                        }
                    }
                    else -> Formatters.formatStepInstruction(this, displayStep)
                }
            )
            val nextExitRowVis = if (hasExitOrRoadShield) View.VISIBLE else View.GONE
            val curStepForAnim = st.currentStep
            val nextForAnim = st.nextStep
            val nextThenVis = if (
                nextForAnim != null &&
                curStepForAnim != null &&
                st.mode == NavMode.NAVIGATING &&
                !st.isRerouting &&
                com.sahl.maps.nav.LaneGuidancePolicy.shouldIncludeNextStep(curStepForAnim, nextForAnim, st.speedKmh.toDouble())
            ) View.VISIBLE else View.GONE
            val activeLanesPreview = if (
                st.mode == NavMode.NAVIGATING &&
                clampedOffset == 0 &&
                !st.isRerouting
            ) {
                com.sahl.maps.nav.LaneGuidancePolicy.resolveEffectiveLanes(
                    step = st.currentStep,
                    distanceToStepMeters = st.distanceToNextStepMeters,
                    speedKmh = st.speedKmh,
                    nextStep = st.nextStep
                )
            } else emptyList()
            val junctionSpec = if (
                st.mode == NavMode.NAVIGATING &&
                clampedOffset == 0 &&
                !st.isRerouting &&
                !inPip
            ) {
                com.sahl.maps.car.CarJunctionSignRenderer.resolveSpec(st, this)
            } else null
            val nextJunctionVis = if (junctionSpec != null) View.VISIBLE else View.GONE
            val nextLanesVis = if (activeLanesPreview.any { it.directions.isNotEmpty() }) View.VISIBLE else View.GONE
            val subRowVisKey = "$nextExitRowVis:$nextJunctionVis:$nextLanesVis:$nextThenVis"
            if (subRowVisKey != lastManeuverSubRowVisKey && maneuverBannerCard.isLaidOut && maneuverBannerCard.isAttachedToWindow) {
                lastManeuverSubRowVisKey = subRowVisKey
                runCatching {
                    android.transition.TransitionManager.beginDelayedTransition(
                        maneuverBannerCard,
                        android.transition.TransitionSet()
                            .addTransition(android.transition.ChangeBounds())
                            .addTransition(android.transition.Fade())
                            .setDuration(150L)
                    )
                }
            }
            if (!exitBadgeText.isNullOrBlank()) {
                tvHighwayExitBadge.setBackgroundResource(R.drawable.bg_highway_exit_badge)
                tvHighwayExitBadge.setTextColor(0xFF091E18.toInt())
                tvHighwayExitBadge.setTextIfChanged(exitBadgeText)
                tvHighwayExitBadge.visibility = View.VISIBLE
                if (signpostTextForRow.isNotBlank()) {
                    tvHighwayExitSignpost.setTextIfChanged(signpostTextForRow)
                    tvHighwayExitSignpost.visibility = View.VISIBLE
                } else {
                    tvHighwayExitSignpost.visibility = View.GONE
                }
                highwayExitRow.visibility = View.VISIBLE
            } else if (!roadShieldText.isNullOrBlank()) {
                tvHighwayExitBadge.background = roundedDrawable(
                    fillColor = 0x331E8A70,
                    radiusDp = 8f,
                    context = this,
                    strokeColor = 0x99E2C25B.toInt(),
                    strokeDp = 1f
                )
                tvHighwayExitBadge.setTextColor(0xFFFFFFFF.toInt())
                tvHighwayExitBadge.setTextIfChanged(roadShieldText)
                tvHighwayExitBadge.visibility = View.VISIBLE
                if (showSignpostWithoutExit) {
                    tvHighwayExitSignpost.setTextIfChanged(signpostTextForRow)
                    tvHighwayExitSignpost.visibility = View.VISIBLE
                } else {
                    tvHighwayExitSignpost.visibility = View.GONE
                }
                highwayExitRow.visibility = View.VISIBLE
            } else {
                highwayExitRow.visibility = View.GONE
                tvHighwayExitBadge.visibility = View.GONE
                tvHighwayExitSignpost.visibility = View.GONE
            }
            if (stepAdvanced) {
                HudCraftAnimator.animateManeuverStepAdvance(
                    maneuverContentRow,
                    slideOffsetPx = dp(this, 10f).toFloat()
                )
            }
            maneuverBannerCard.strokeColor = when {
                st.isRerouting -> 0xFFF59E0B.toInt()
                clampedOffset > 0 -> palette().gold
                else -> 0x70D4A359
            }

            tvIntermediateRoundaboutPill.visibility = if (
                st.mode == NavMode.NAVIGATING &&
                !st.isRerouting &&
                clampedOffset == 0 &&
                st.intermediateRoundaboutAhead
            ) View.VISIBLE else View.GONE

            val approachSideCue = st.arrivalSideCue?.trim()?.takeIf { it.isNotEmpty() }
            if (
                st.mode == NavMode.NAVIGATING &&
                !st.isRerouting &&
                clampedOffset == 0 &&
                approachSideCue != null &&
                st.remainingDistanceMeters in 1..100
            ) {
                tvArrivalSideBannerPill.setTextIfChanged(
                    getString(R.string.destination_side_banner_fmt, approachSideCue)
                )
                tvArrivalSideBannerPill.visibility = View.VISIBLE
            } else {
                tvArrivalSideBannerPill.visibility = View.GONE
            }

            if (clampedOffset == 0 && st.distanceToNextStepMeters in 1..300) {
                val wasHidden = turnApproachTrack.visibility != View.VISIBLE
                turnApproachTrack.visibility = View.VISIBLE
                val frac = HudCraftAnimator.computeApproachScaleX(st.distanceToNextStepMeters)
                val barColor = if (st.distanceToNextStepMeters <= 80) 0xFF00D69E.toInt() else palette().gold
                turnApproachProgress.setBackgroundColor(barColor)
                val shouldAnimate = wasHidden || stepAdvanced || kotlin.math.abs(frac - lastApproachTargetFrac) >= 0.002f
                if (shouldAnimate) {
                    lastApproachTargetFrac = frac
                    val applyScale = {
                        val trackW = turnApproachTrack.width.toFloat()
                        val isRtl = turnApproachTrack.layoutDirection == View.LAYOUT_DIRECTION_RTL
                        if (wasHidden || stepAdvanced) {
                            turnApproachProgress.scaleX = 0f
                        }
                        approachProgressAnimator = HudCraftAnimator.animateApproachProgress(
                            progressView = turnApproachProgress,
                            targetScaleX = frac,
                            widthPx = trackW,
                            isRtl = isRtl,
                            previousAnimator = approachProgressAnimator,
                            snapInitial = false
                        )
                    }
                    if (turnApproachTrack.width > 0) {
                        applyScale()
                    } else {
                        turnApproachTrack.post {
                            if (turnApproachTrack.visibility == View.VISIBLE && turnApproachTrack.width > 0) {
                                applyScale()
                            }
                        }
                    }
                }
            } else {
                approachProgressAnimator?.cancel()
                approachProgressAnimator = null
                lastApproachTargetFrac = -1f
                turnApproachProgress.scaleX = 0f
                turnApproachTrack.visibility = View.GONE
            }

            val curStep = st.currentStep
            val next = st.nextStep
            if (next != null && curStep != null && st.mode == NavMode.NAVIGATING && !st.isRerouting &&
                com.sahl.maps.nav.LaneGuidancePolicy.shouldIncludeNextStep(curStep, next, st.speedKmh.toDouble())
            ) {
                val gapMeters = if (curStep.routeOffsetMeters >= 0 && next.routeOffsetMeters > curStep.routeOffsetMeters) {
                    next.routeOffsetMeters - curStep.routeOffsetMeters
                } else {
                    com.sahl.maps.nav.GeoMath.distanceMeters(curStep.point, next.point).toInt()
                }
                val showGap = gapMeters in 1..600
                thenRow.visibility = View.VISIBLE
                findViewById<View?>(R.id.divThenRow)?.visibility = View.VISIBLE
                ivThenManeuverIcon.setImageResource(
                    Formatters.maneuverIconRes(next.maneuver, next.roundaboutExitNumber)
                )
                val nextText = Formatters.formatStepInstruction(this, next)
                tvThenInstruction.setTextIfChanged(
                    if (showGap) {
                        "${getString(R.string.then_prefix)} (${Formatters.formatDistance(this, gapMeters)}): $nextText"
                    } else {
                        "${getString(R.string.then_prefix)}: $nextText"
                    }
                )
            } else {
                thenRow.visibility = View.GONE
                findViewById<View?>(R.id.divThenRow)?.visibility = View.GONE
            }

            if (junctionSpec != null) {
                if (junctionSpec != lastPhoneJunctionSpec) {
                    lastPhoneJunctionSpec = junctionSpec
                    runCatching {
                        val bmp = com.sahl.maps.car.CarJunctionSignRenderer.buildSignBitmap(junctionSpec)
                        ivPhoneJunctionSign?.setImageBitmap(bmp)
                    }
                }
                ivPhoneJunctionSign?.visibility = View.VISIBLE
                divJunctionSign?.visibility = View.VISIBLE
            } else {
                lastPhoneJunctionSpec = null
                ivPhoneJunctionSign?.visibility = View.GONE
                divJunctionSign?.visibility = View.GONE
            }

            val isArLocale = resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true) == true
            val multiExit = if (
                st.mode == NavMode.NAVIGATING &&
                clampedOffset == 0 &&
                !st.isRerouting
            ) {
                com.sahl.maps.nav.LaneGuidancePolicy.resolveMultiExitGuidance(
                    step = st.currentStep,
                    nextStep = st.nextStep,
                    distanceToStepMeters = st.distanceToNextStepMeters,
                    speedKmh = st.speedKmh,
                    isArabic = isArLocale
                )
            } else {
                com.sahl.maps.nav.LaneGuidancePolicy.MultiExitGuidance(emptyList(), emptySet(), "", "", "", false)
            }
            val laneCueText = listOf(multiExit.exitOrdinalCue, multiExit.lanePositionCue)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            renderLaneGuidance(multiExit.lanes, curStep?.maneuver, multiExit.optimalLaneIndices, laneCueText)

            val dest = st.route?.destination?.point
            val prayerText = if (app.prefs.prayerEtaEnabled && dest != null && st.mode == NavMode.NAVIGATING) {
                Formatters.formatPrayerHint(this, dest, st.remainingTimeSeconds)
            } else null

            if (prayerText != null) {
                prayerEtaPillCard.visibility = View.VISIBLE
                tvPrayerEtaPill.setTextIfChanged(prayerText)
            } else {
                prayerEtaPillCard.visibility = View.GONE
            }

            val showMosquePrompt = app.prefs.prayerEtaEnabled &&
                dest != null &&
                st.mode == NavMode.NAVIGATING &&
                Formatters.shouldOfferMosqueOnRoute(dest, st.remainingTimeSeconds)
            mosqueOnRouteCard.visibility = if (showMosquePrompt) View.VISIBLE else View.GONE

            val inc = st.upcomingIncident
            activeIncidentForBanner = if (inc != null && st.mode == NavMode.NAVIGATING) inc else null
            if (inc != null && st.mode == NavMode.NAVIGATING) {
                val shouldShow = phoneIncidentDeduplicator.shouldShowIncident(
                    id = inc.id,
                    lat = inc.point.lat,
                    lon = inc.point.lon,
                    kind = inc.kind.name,
                    routeId = st.routeId
                )
                if (shouldShow) {
                    incidentBannerCard.removeCallbacks(incidentAutoDismissRunnable)
                    tvIncidentBanner.text = inc.description
                    HudCraftAnimator.setAlertBannerVisible(
                        incidentBannerCard,
                        visible = true,
                        slideOffsetPx = alertSlidePx
                    )
                    incidentBannerCard.postDelayed(
                        incidentAutoDismissRunnable,
                        com.sahl.maps.nav.IncidentAlertDeduplicator.BANNER_AUTO_DISMISS_MS
                    )
                }
            } else {
                incidentBannerCard.removeCallbacks(incidentAutoDismissRunnable)
                HudCraftAnimator.setAlertBannerVisible(
                    incidentBannerCard,
                    visible = false,
                    slideOffsetPx = alertSlidePx
                )
                if (st.mode == NavMode.EXPLORE || st.mode == NavMode.ARRIVED) {
                    phoneIncidentDeduplicator.resetTrip()
                }
            }

            val rep = st.upcomingReport
            if (rep != null && st.mode == NavMode.NAVIGATING) {
                ivReportAlertIcon.setImageResource(Formatters.hazardIconRes(rep.kind))
                tvReportAlertTitle.text = getString(
                    R.string.report_banner_fmt,
                    app.navEngine.hazardLabel(rep.kind),
                    st.distanceToUpcomingReportMeters ?: 0
                )
                HudCraftAnimator.setAlertBannerVisible(
                    reportAlertCard,
                    visible = true,
                    slideOffsetPx = alertSlidePx
                )
            } else {
                HudCraftAnimator.setAlertBannerVisible(
                    reportAlertCard,
                    visible = false,
                    slideOffsetPx = alertSlidePx
                )
            }

            val faster = st.fasterRoute
            if (faster != null && st.mode == NavMode.NAVIGATING) {
                tvFasterRouteLabel.text = faster.summaryLabel
                HudCraftAnimator.setAlertBannerVisible(
                    fasterRouteCard,
                    visible = true,
                    slideOffsetPx = alertSlidePx
                )
            } else {
                HudCraftAnimator.setAlertBannerVisible(
                    fasterRouteCard,
                    visible = false,
                    slideOffsetPx = alertSlidePx
                )
            }
        } else {
            lastObservedStepIndex = -1
            previewStepOffset = 0
            approachProgressAnimator?.cancel()
            approachProgressAnimator = null
            lastApproachTargetFrac = -1f
            turnApproachProgress.scaleX = 0f
            laneGuidanceRow.visibility = View.GONE
            tvLaneGuidanceCue?.visibility = View.GONE
            ivPhoneJunctionSign?.visibility = View.GONE
            divJunctionSign?.visibility = View.GONE
            lastPhoneJunctionSpec = null
            prayerEtaPillCard.visibility = View.GONE
            mosqueOnRouteCard.visibility = View.GONE
            highwayExitRow.visibility = View.GONE
            tvHighwayExitBadge.visibility = View.GONE
            tvHighwayExitSignpost.visibility = View.GONE
            HudCraftAnimator.setAlertBannerVisible(reportAlertCard, visible = false, slideOffsetPx = alertSlidePx)
            HudCraftAnimator.setAlertBannerVisible(fasterRouteCard, visible = false, slideOffsetPx = alertSlidePx)
            HudCraftAnimator.setAlertBannerVisible(incidentBannerCard, visible = false, slideOffsetPx = alertSlidePx)
        }

        if (inPip) {
            exploreTopGroup.visibility = View.GONE
            NavHudTransitionHelper.setExploreSheetVisible(exploreBottomSheet, exploreSheetBehavior, false)
            aaCompanionOverlay.visibility = View.GONE
            gpsOffBannerCard.visibility = View.GONE
            offlineBannerCard.visibility = View.GONE
            bgLocationBanner.visibility = View.GONE
            laneGuidanceRow.visibility = View.GONE
            tvLaneGuidanceCue?.visibility = View.GONE
            ivPhoneJunctionSign?.visibility = View.GONE
            divJunctionSign?.visibility = View.GONE
            thenRow.visibility = View.GONE
            tripTrafficBar.visibility = View.GONE
            cameraAlertCard.visibility = View.GONE
            speedBumpAlertPill.visibility = View.GONE
            tvTunnelDrPill.visibility = View.GONE
            prayerEtaPillCard.visibility = View.GONE
            mosqueOnRouteCard.visibility = View.GONE
            reportAlertCard.visibility = View.GONE
            incidentBannerCard.visibility = View.GONE
            fasterRouteCard.visibility = View.GONE
            jamAheadPill?.visibility = View.GONE
            rightActionRail.visibility = View.GONE
            bottomOverlayContainer.visibility = View.GONE
            bottomStartHudGroup.visibility = View.GONE
            speedCard.visibility = View.GONE
            fabCompass.visibility = View.GONE
        } else if (isNav) {
            val activeSlot = com.sahl.maps.nav.NavAlertPriorityQueue.selectActiveSlot(
                hasCamera = cameraAlertCard.visibility == View.VISIBLE,
                hasReport = reportAlertCard.visibility == View.VISIBLE,
                hasIncident = activeIncidentForBanner != null && incidentBannerCard.visibility == View.VISIBLE,
                hasFasterRoute = fasterRouteCard.visibility == View.VISIBLE,
                hasSpeedBump = speedBumpAlertPill.visibility == View.VISIBLE,
                hasJamAhead = jamAheadPill?.visibility == View.VISIBLE,
                hasPrayerEta = prayerEtaPillCard.visibility == View.VISIBLE,
                hasMosqueOnRoute = mosqueOnRouteCard.visibility == View.VISIBLE,
                hasGpsOff = isGpsOffBannerActive,
                hasOffline = isOfflineBannerActive
            )
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.CAMERA) cameraAlertCard.visibility = View.GONE
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.REPORT) reportAlertCard.visibility = View.GONE
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.INCIDENT) {
                incidentBannerCard.visibility = View.GONE
            } else if (activeIncidentForBanner != null) {
                tvIncidentBanner.text = activeIncidentForBanner!!.description
                incidentBannerCard.visibility = View.VISIBLE
            }
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.FASTER_ROUTE) fasterRouteCard.visibility = View.GONE
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.SPEED_BUMP) speedBumpAlertPill.visibility = View.GONE
            if (activeSlot != com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.JAM_AHEAD) jamAheadPill?.visibility = View.GONE
            // Mosque-on-route pill sits side-by-side horizontally beside Prayer ETA pill
            val allowPrayerRow = activeSlot == com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.PRAYER_ETA ||
                activeSlot == com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.MOSQUE_ON_ROUTE
            if (!allowPrayerRow) {
                prayerEtaPillCard.visibility = View.GONE
                mosqueOnRouteCard.visibility = View.GONE
            }
            gpsOffBannerCard.visibility = if (isGpsOffBannerActive && activeSlot == com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.GPS_OFF) {
                View.VISIBLE
            } else View.GONE
            offlineBannerCard.visibility = if (isOfflineBannerActive && activeSlot == com.sahl.maps.nav.NavAlertPriorityQueue.AlertSlot.OFFLINE) {
                View.VISIBLE
            } else View.GONE
        } else {
            gpsOffBannerCard.visibility = if (isGpsOffBannerActive) View.VISIBLE else View.GONE
            offlineBannerCard.visibility = if (isOfflineBannerActive) View.VISIBLE else View.GONE
        }

        val pulseActive = (isActivelyNavigating && st.remainingDistanceMeters in 1..300) || st.mode == NavMode.ARRIVED
        val pulsePhase = ((android.os.SystemClock.uptimeMillis() % 1800L) / 1800f)
        map?.getStyle { style ->
            if (!isFinishing && !isDestroyed) {
                MapRouteRenderer.updateDestinationPulse(style, pulseActive, pulsePhase)
            }
        }

        // Smooth 60fps puck interpolation + route, road report & incident layers update
        val allowCompass = st.mode != NavMode.NAVIGATING || st.travelMode == TravelMode.WALK
        val useCompass = allowCompass && bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)
        val compass = lastCompassBearing
        val effectiveBearing = if (useCompass && compass != null) {
            compass
        } else {
            st.bearingDegrees
        }
        val upcomingManeuverPoint = if (isNav) {
            st.currentStep?.takeIf {
                com.sahl.maps.nav.ManeuverZoomPolicy.isJunctionManeuver(it.maneuver)
            }?.point
        } else null
        HorizonHazePolicy.applyTilt(horizonHazeView, map?.cameraPosition?.tilt ?: 0.0)

        navFrameLoop.onLocationFix(
            target = st.displayLocation,
            targetBearing = effectiveBearing,
            targetAccuracy = st.accuracyMeters,
            speedKmh = st.speedKmh.toFloat(),
            routePoints = st.route?.points,
            hintSegmentIndex = st.traversedPointIndex,
            isActiveNav = isActivelyNavigating,
            distanceToNextStepMeters = st.distanceToNextStepMeters,
            upcomingManeuver = st.currentStep?.maneuver,
            speedMps = st.speedMps,
            fixElapsedNanos = st.lastFixElapsedNanos
        )
        if (modeChanged && isActivelyNavigating) {
            isOverviewMode = false
            followUser = true
            updateRecenterPillVisibility()
            updateMapPadding(isNav)
            triggerNavCameraSwoop(
                durationMs = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS,
                resetLiveCameraTarget = true
            )
        }
        runCatching {
            map?.let { mlMap ->
                val activeTurnOrSwoop = navFrameLoop.isSwoopActive ||
                    (isNav && st.distanceToNextStepMeters in 1..NavFrameThrottlePolicy.TURN_BOOST_DISTANCE_TO_STEP_M)
                applyPhoneMaxFps(mlMap, isActiveTurnOrSwoop = activeTurnOrSwoop)
            }
            map?.getStyle { style ->
                if (isFinishing || isDestroyed) return@getStyle
                if (st.incidents !== lastRenderedIncidentsRef) {
                    lastRenderedIncidentsRef = st.incidents
                    MapRouteRenderer.updateIncidents(style, st.incidents)
                }
                if (st.roadReports !== lastRenderedReportsRef) {
                    lastRenderedReportsRef = st.roadReports
                    MapRouteRenderer.updateRoadReports(style, st.roadReports)
                }
                val sigList = if (isPreview || isNav) st.routeTrafficSignals else emptyList()
                val sigKey = "${st.routeId}:${sigList.size}:${if (isPreview || isNav) 1 else 0}"
                if (sigKey != lastRenderedSignalsKey) {
                    lastRenderedSignalsKey = sigKey
                    MapRouteRenderer.updateTrafficSignals(style, sigList)
                }
                val bumps = currentMergedSpeedBumps(st)
                val bumpsKey = "${st.routeId}:${bumps.size}:${st.mode.name}"
                if (bumpsKey != lastRenderedBumpsKey) {
                    lastRenderedBumpsKey = bumpsKey
                    MapRouteRenderer.updateSpeedBumps(style, bumps)
                }
                MapRouteRenderer.updateRoute(
                    style = style,
                    route = st.route,
                    alternatives = if (isPreview || isNav) st.alternatives else emptyList(),
                    selectedIndex = st.selectedRouteIndex,
                    traversedPointIndex = st.traversedPointIndex,
                    snappedPoint = if (isNav) st.displayLocation else null,
                    isDark = palette().isDark,
                    activeRemainingTimeSeconds = if (isNav) st.remainingTimeSeconds else null
                )
                val puckStyle = app.prefs.vehiclePuckStyle
                val puckScale = app.prefs.puckSizeScale
                val puckKey = "${puckStyle.name}|$isNav|$puckScale"
                if (puckKey != lastRenderedPuckKey) {
                    lastRenderedPuckKey = puckKey
                    MapRouteRenderer.updateVehiclePuck(
                        style = style,
                        puckStyle = puckStyle,
                        isCarSurface = false,
                        isNavigating = isNav,
                        sizeScale = puckScale
                    )
                }
                MapRouteRenderer.updateAlternativeEtaPills(
                    style = style,
                    alternatives = if (isPreview || isNav) st.alternatives else emptyList(),
                    selectedIndex = st.selectedRouteIndex,
                    isDark = palette().isDark,
                    activeTraversedIndex = st.traversedPointIndex,
                    isNavigating = isNav,
                    snappedPoint = if (isNav) st.displayLocation else null,
                    activeRemainingTimeSeconds = if (isNav) st.remainingTimeSeconds else null
                ) { alt, _, isSelected ->
                    formatEtaPillLabel(st.alternatives, alt, isSelected)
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
            }
        }

        updateMapPadding(isNav)

        // Fit preview bounds ONCE per route selection (not on every GPS update)
        if (isPreview && st.route != null && st.route.points.size >= 2) {
            if (st.routeId != lastFittedRouteId) {
                lastFittedRouteId = st.routeId
                fitRouteBounds(st.route.points)
            }
        }
    }

    private fun applyPhoneMaxFps(mlMap: MapLibreMap, isActiveTurnOrSwoop: Boolean) {
        val targetFps = NavFrameThrottlePolicy.resolveMapMaxFps(
            highFrameRateMotion = app.prefs.highFrameRateMotion,
            isCarSurface = false,
            isCluster = false,
            isActiveTurnOrSwoop = isActiveTurnOrSwoop
        )
        if (targetFps == lastAppliedMaxFps) return
        lastAppliedMaxFps = targetFps
        runCatching { mapView.setMaximumFps(targetFps) }
    }

    private fun renderLaneGuidance(
        lanes: List<LaneHint>,
        maneuver: ManeuverKind? = null,
        optimalLaneIndices: Set<Int> = emptySet(),
        cueText: String = ""
    ) {
        if (lanes == lastRenderedLanes &&
            optimalLaneIndices == lastRenderedOptimalLanes &&
            cueText == lastRenderedLaneCue
        ) return
        lastRenderedLanes = lanes
        lastRenderedOptimalLanes = optimalLaneIndices
        lastRenderedLaneCue = cueText
        // Force physical LTR on highway lane guidance so Arabic RTL never mirrors real road lanes!
        laneGuidanceRow.layoutDirection = View.LAYOUT_DIRECTION_LTR
        laneGuidanceRow.removeAllViews()
        val valid = lanes.filter { it.directions.isNotEmpty() }.take(8)
        if (valid.isEmpty()) {
            laneGuidanceRow.visibility = View.GONE
            tvLaneGuidanceCue?.visibility = View.GONE
            findViewById<View?>(R.id.divLaneGuidance)?.visibility = View.GONE
            return
        }
        laneGuidanceRow.visibility = View.VISIBLE
        findViewById<View?>(R.id.divLaneGuidance)?.visibility = View.VISIBLE
        if (cueText.isNotBlank()) {
            tvLaneGuidanceCue?.setTextIfChanged(cueText)
            tvLaneGuidanceCue?.visibility = View.VISIBLE
        } else {
            tvLaneGuidanceCue?.visibility = View.GONE
        }
        val goldCol = 0xFFF2C95A.toInt()
        val whiteCol = 0xFFFFFFFF.toInt()
        val dimCol = 0x55FFFFFF
        val iconPx = dp(this, 30f)
        val padH = dp(this, 7f)
        val padV = dp(this, 7f)
        val marginPx = dp(this, 3f)
        val recCount = valid.count { it.recommended }
        val hasStrictOptimal = optimalLaneIndices.isNotEmpty() && optimalLaneIndices.size < recCount
        valid.forEachIndexed { idx, hint ->
            if (idx > 0) {
                val div = View(this).apply {
                    setBackgroundColor(0x30FFFFFF)
                }
                laneGuidanceRow.addView(div, LinearLayout.LayoutParams(dp(this, 1f), dp(this, 26f)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
            val dirs = hint.directions.distinct()
            val hasMatchingArrow = maneuver != null && dirs.any {
                com.sahl.maps.nav.LaneGuidancePolicy.matchesManeuverDirection(it, maneuver)
            }
            val isOptimal = hint.recommended && (!hasStrictOptimal || idx in optimalLaneIndices)
            val laneCell = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = roundedDrawable(
                    fillColor = when {
                        isOptimal -> 0xCC0D6E4D.toInt()
                        hint.recommended -> 0x5510B981
                        else -> 0x18FFFFFF
                    },
                    radiusDp = 10f,
                    context = this@MainActivity,
                    strokeColor = when {
                        isOptimal -> 0xFFF2C95A.toInt()
                        hint.recommended -> 0x70FFFFFF
                        else -> 0x22FFFFFF
                    },
                    strokeDp = if (isOptimal) 1.6f else 1f
                )
                setPadding(padH, padV, padH, padV)
            }
            dirs.forEach { arrow ->
                val iconRes = when (arrow) {
                    LaneArrow.LEFT -> R.drawable.ic_maneuver_left
                    LaneArrow.RIGHT -> R.drawable.ic_maneuver_right
                    LaneArrow.SLIGHT_LEFT -> R.drawable.ic_maneuver_slight_left
                    LaneArrow.SLIGHT_RIGHT -> R.drawable.ic_maneuver_slight_right
                    LaneArrow.UTURN -> R.drawable.ic_maneuver_uturn
                    LaneArrow.STRAIGHT -> R.drawable.ic_maneuver_straight
                }
                val isEmphasized = hint.recommended && (
                    !hasMatchingArrow || (maneuver != null && com.sahl.maps.nav.LaneGuidancePolicy.matchesManeuverDirection(arrow, maneuver))
                )
                val tint = when {
                    !hint.recommended -> dimCol
                    isEmphasized && isOptimal -> goldCol
                    isEmphasized -> whiteCol
                    else -> whiteCol
                }
                val iv = ImageView(this).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(tint)
                    alpha = when {
                        !hint.recommended -> 0.50f
                        !isEmphasized -> 0.65f
                        else -> 1.0f
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                laneCell.addView(iv, LinearLayout.LayoutParams(iconPx, iconPx))
            }
            laneGuidanceRow.addView(laneCell, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = if (idx == 0) 0 else marginPx
                marginEnd = if (idx == valid.lastIndex) 0 else marginPx
            })
        }
    }

    private fun updateMapPadding(isNav: Boolean) {
        val mlMap = map ?: return
        val st = app.navEngine.state.value
        val stableNavTopHeight = topOverlayContainer.paddingTop + dp(this, 108f)
        val pad = NavHudTransitionHelper.computeMapPadding(
            mode = st.mode,
            topOverlayHeight = topOverlayContainer.height,
            bottomOverlayHeight = bottomOverlayContainer.height,
            rootHeight = rootContainer.height,
            mapHeight = mapView.height,
            sheetTop = exploreBottomSheet.top,
            navBarBottomInset = navBarBottomInset,
            dp96 = dp(this, 96f),
            stableNavTopHeight = stableNavTopHeight
        )
        val safeViewportH = (mapView.height - pad[1] - pad[3]).coerceAtLeast(0)
        if (safeViewportH > 0) {
            val maxPuckOffsetPx = safeViewportH * (0.5 - com.sahl.maps.nav.ManeuverZoomPolicy.MIN_PUCK_BOTTOM_FRACTION)
            phoneCameraController.updateViewport(
                maxPuckOffsetPx = maxPuckOffsetPx.coerceAtLeast(0.0),
                density = resources.displayMetrics.density,
                latitudeDeg = st.displayLocation.lat
            )
        }
        val sheetState = exploreSheetBehavior?.state ?: -1
        val key = "$isNav:$sheetState:${pad[1]}:${pad[3]}"
        if (key == lastPaddingKey || navFrameLoop.isSwoopActive) return
        lastPaddingKey = key
        runCatching { mlMap.moveCamera(CameraUpdateFactory.paddingTo(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())) }
    }

    private fun isSystemDarkMode(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    internal fun applyMapStyle(force: Boolean = false) {
        val mlMap = map ?: return
        val themeMode = app.prefs.mapThemeMode
        val theme = app.prefs.mapTheme
        val navState = app.navEngine.state.value
        val solarLoc = navState.displayLocation.takeIf { navState.hasLocationFix } ?: com.sahl.maps.data.GeoPoint(25.2854, 51.5310)
        val resolvedDark = SahlMapStyles.resolveIsDarkSolar(themeMode, isSystemDarkMode(), solarLoc, followSystemDark = true)
        val labelLang = app.prefs.labelLanguage
        val freeDriveTraffic = navState.mode == NavMode.EXPLORE &&
            navState.travelMode == TravelMode.CAR &&
            com.sahl.maps.nav.CameraAlertEngine.isFreeDriveCoPilotSpeed(navState.speedKmh)
        val showTraffic = navState.showTraffic || freeDriveTraffic
        val key = app.prefs.tomtomApiKey
        val mapBaseEngine = app.prefs.mapBaseEngine
        val darkContrast = app.prefs.darkMapContrast
        val applyKey = MapStyleApplyKey(
            themeMode = themeMode.name,
            theme = theme.name,
            resolvedDark = resolvedDark,
            labelLanguage = labelLang.name,
            showTraffic = showTraffic,
            tomtomApiKey = key,
            mapBaseEngine = mapBaseEngine.name,
            darkContrast = darkContrast.name
        )
        if (!mapStyleApplyPolicy.shouldApply(applyKey, force)) return
        mapStyleApplyPolicy.markApplied(applyKey)

        applyUiPalette(resolvedDark)

        val effectiveStyleTheme = if (resolvedDark) {
            SahlMapStyles.MapTheme.DOHA_DUSK
        } else {
            SahlMapStyles.MapTheme.DAYLIGHT_CREAM
        }
        activeStyleChain = SahlMapStyles.buildStyleFallbackChain(
            theme = effectiveStyleTheme,
            showTraffic = showTraffic,
            tomtomApiKey = key,
            labelLanguage = labelLang,
            systemDarkMode = resolvedDark,
            mapBaseEngine = mapBaseEngine,
            darkContrast = darkContrast
        )
        activeStyleChainIndex = 0
        activeStyleChainIsDark = resolvedDark
        activeStyleLoadGen++
        loadActiveStyleCandidate(mlMap, activeStyleLoadGen)
    }

    private fun advanceMapStyleFallback() {
        val mlMap = map ?: return
        if (activeStyleChainIndex + 1 >= activeStyleChain.size) return
        activeStyleChainIndex++
        loadActiveStyleCandidate(mlMap, activeStyleLoadGen)
    }

    private fun loadActiveStyleCandidate(mlMap: MapLibreMap, generation: Int) {
        val candidate = activeStyleChain.getOrNull(activeStyleChainIndex) ?: return
        val resolvedDark = activeStyleChainIsDark
        val builder = when (candidate) {
            is SahlMapStyles.ResolvedStyleSource.VectorUri -> Style.Builder().fromUri(candidate.uri)
            is SahlMapStyles.ResolvedStyleSource.InlineJson -> Style.Builder().fromJson(candidate.json)
        }
        runCatching {
            mlMap.setStyle(builder) { style ->
                if (generation != activeStyleLoadGen || isFinishing || isDestroyed || !style.isFullyLoaded) return@setStyle
                runCatching {
                    if (candidate is SahlMapStyles.ResolvedStyleSource.VectorUri) {
                        MapRouteRenderer.polishTomTomVectorStyle(
                            style = style,
                            isDark = resolvedDark,
                            isCarSurface = false,
                            darkContrast = app.prefs.darkMapContrast,
                            labelLanguage = app.prefs.labelLanguage
                        )
                    } else {
                        MapRouteRenderer.applyLiveMapPalette(
                            style = style,
                            isDark = resolvedDark,
                            darkContrast = app.prefs.darkMapContrast,
                            isCarSurface = false
                        )
                    }
                    statusBarScrim.background = HorizonHazePolicy.createStatusBarScrimDrawable(resolvedDark)
                    horizonHazeView.background = HorizonHazePolicy.createDrawable(
                        isDark = resolvedDark,
                        isCarSurface = false,
                        darkContrast = app.prefs.darkMapContrast
                    )
                    HorizonHazePolicy.applyTilt(horizonHazeView, mlMap.cameraPosition.tilt)
                    val st = app.navEngine.state.value
                    val puckStyle = app.prefs.vehiclePuckStyle
                    val avStyle = puckStyle.toNavAvatarStyle()
                    val avColor = puckStyle.toNavAvatarColor()
                    lastAppliedAvatarStyle = avStyle
                    lastAppliedAvatarColor = avColor
                    val isNavMode = st.mode == NavMode.NAVIGATING
                    val puckScale = app.prefs.puckSizeScale
                    lastResumedPuckKey = "${puckStyle.name}|$isNavMode|$puckScale"
                    MapRouteRenderer.updateVehiclePuck(
                        style = style,
                        puckStyle = puckStyle,
                        isCarSurface = false,
                        isNavigating = isNavMode,
                        sizeScale = puckScale
                    )
                    MapRouteRenderer.updateIncidents(style, st.incidents)
                    MapRouteRenderer.updateRoadReports(style, st.roadReports)
                    refreshMapCamerasAsync(style, force = true)
                    val camScale = app.prefs.cameraIconScale
                    lastResumedCamScale = camScale
                    MapRouteRenderer.updateCameraIconScale(style, camScale)
                    val overlayKey = "${app.prefs.showTrafficIncidents}|${app.prefs.showSpeedCameras}"
                    lastResumedOverlayVisKey = overlayKey
                    MapRouteRenderer.setOverlayVisibility(
                        style = style,
                        showIncidents = app.prefs.showTrafficIncidents,
                        showCameras = app.prefs.showSpeedCameras
                    )
                    maybeRefreshCommuteBadges(st)
                    lastResumedSavedPinsKey = currentSavedPinsKey()
                    MapRouteRenderer.updateSavedPins(
                        style = style,
                        home = app.savedPlaces.home,
                        work = app.savedPlaces.work,
                        parkedCar = app.savedPlaces.parkedCar,
                        favorites = if (app.prefs.showFavoritePins) app.savedPlaces.getFavorites() else emptyList()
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
                    MapRouteRenderer.updateTrafficSignals(
                        style,
                        if (st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) st.routeTrafficSignals else emptyList()
                    )
                    MapRouteRenderer.updateSpeedBumps(style, currentMergedSpeedBumps(st))
                    MapRouteRenderer.updateRoute(
                        style = style,
                        route = st.route,
                        alternatives = if (st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) st.alternatives else emptyList(),
                        selectedIndex = st.selectedRouteIndex,
                        traversedPointIndex = st.traversedPointIndex,
                        snappedPoint = if (st.mode == NavMode.NAVIGATING) st.displayLocation else null,
                        isDark = resolvedDark,
                        activeRemainingTimeSeconds = if (st.mode == NavMode.NAVIGATING) st.remainingTimeSeconds else null
                    )
                    MapRouteRenderer.updateAlternativeEtaPills(
                        style = style,
                        alternatives = if (st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) st.alternatives else emptyList(),
                        selectedIndex = st.selectedRouteIndex,
                        isDark = resolvedDark,
                        activeTraversedIndex = st.traversedPointIndex,
                        isNavigating = st.mode == NavMode.NAVIGATING,
                        snappedPoint = if (st.mode == NavMode.NAVIGATING) st.displayLocation else null,
                        activeRemainingTimeSeconds = if (st.mode == NavMode.NAVIGATING) st.remainingTimeSeconds else null
                    ) { alt, _, isSelected ->
                        formatEtaPillLabel(st.alternatives, alt, isSelected)
                    }
                    val reloadManeuverPt = if (st.mode == NavMode.NAVIGATING) {
                        st.currentStep?.takeIf {
                            com.sahl.maps.nav.ManeuverZoomPolicy.isJunctionManeuver(it.maneuver)
                        }?.point
                    } else null
                    MapRouteRenderer.updateTurnArrow(
                        style = style,
                        maneuverPoint = reloadManeuverPt,
                        distanceToStepMeters = st.distanceToNextStepMeters,
                        hintSegmentIndex = st.traversedPointIndex,
                        maneuver = st.currentStep?.maneuver
                    )
                    MapRouteRenderer.ensureAltRouteLayersOrdered(style)
                    MapRouteRenderer.ensureRouteTrafficLayersOrdered(style)
                    MapRouteRenderer.ensureCameraLayerOnTop(style)
                    refreshIncidentsForVisibleBounds(force = false)
                }
            }
        }
    }

    private fun formatEtaPillLabel(
        alternatives: List<RoutePlan>,
        alt: RoutePlan,
        isSelected: Boolean
    ): String {
        val dur = Formatters.formatDuration(this, alt.travelTimeSeconds)
        if (isSelected) {
            return getString(R.string.eta_pill_fastest_fmt, dur)
        }
        val activeSec = alternatives.getOrNull(app.navEngine.state.value.selectedRouteIndex)?.travelTimeSeconds
            ?: alternatives.firstOrNull()?.travelTimeSeconds
            ?: alt.travelTimeSeconds
        val isArabic = Formatters.isArabic(this)
        return com.sahl.maps.nav.AlternativeRoutePolicy.formatForkGateDeltaLabel(
            altTravelSeconds = alt.travelTimeSeconds,
            activeTravelSeconds = activeSec,
            isArabic = isArabic
        )
    }

    internal fun centerOn(point: GeoPoint, zoom: Double, bearing: Float = 0f, tiltOverride: Double? = null) {
        if (!point.lat.isFinite() || !point.lon.isFinite() ||
            !zoom.isFinite() || !bearing.isFinite() || tiltOverride?.isFinite() == false
        ) return
        // Close-up views tilt gently so buildings read in 3D; wide views stay flat.
        val tilt = tiltOverride ?: if (zoom >= 15.0) EXPLORE_TILT_DEG else 0.0
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom(zoom)
            .bearing(bearing.toDouble())
            .tilt(tilt)
            .build()
        runCatching {
            map?.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
        }
    }

    private fun fitRouteBounds(points: List<GeoPoint>) {
        val builder = LatLngBounds.Builder()
        points.forEach { builder.include(LatLng(it.lat, it.lon)) }
        runCatching {
            val d = resources.displayMetrics.density
            val side = (48 * d).toInt()
            val top = (24 * d).toInt() + topOverlayContainer.height
            val bottom = (24 * d).toInt() + bottomOverlayContainer.height
            map?.easeCamera(
                CameraUpdateFactory.newLatLngBounds(builder.build(), side, top, side, bottom),
                650
            )
        }
    }

    internal fun jumpToBounds(bounds: LatLngBounds) {
        val mlMap = map
        if (mlMap == null) {
            pendingJumpBounds = bounds
            return
        }
        followUser = false
        updateRecenterPillVisibility()
        runCatching {
            val d = resources.displayMetrics.density
            val side = (32 * d).toInt()
            val top = (24 * d).toInt() + topOverlayContainer.height
            val bottom = (24 * d).toInt() + bottomOverlayContainer.height
            mlMap.easeCamera(
                CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom),
                650
            )
        }
    }


    private fun requestLocationIfNeeded() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED) {
            if (app.navEngine.state.value.mode != NavMode.NAVIGATING) {
                startPassiveLocation()
            }
        } else {
            runCatching {
                locationPermLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
        }
    }

    private fun startPassiveLocation() {
        if (isPassiveLocationRunning) return
        if (NavigationService.carSessionActive && NavigationService.serviceRunning) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        val last = runCatching {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull()
        if (last != null && last.latitude.isFinite() && last.longitude.isFinite()) {
            val hasB = last.hasBearing() && last.bearing.isFinite()
            val hasS = last.hasSpeed() && last.speed.isFinite()
            app.navEngine.submitLocationUpdate(
                point = GeoPoint(last.latitude, last.longitude),
                bearingDeg = if (hasB) last.bearing else 0f,
                speedMps = if (hasS) last.speed else -1f,
                accuracyMeters = if (last.hasAccuracy() && last.accuracy.isFinite()) last.accuracy else 60f,
                hasBearing = hasB
            )
        }
        val gpsOn = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        val netOn = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
        // Relax Phone-only Explore passive GPS to 3s/5m; keep active nav / AA GPS at 1s/0m.
        val isPhoneExploreOnly = app.navEngine.state.value.mode == NavMode.EXPLORE && !NavigationService.carSessionActive
        val passiveMinTimeMs = if (isPhoneExploreOnly) 3000L else 1000L
        val passiveMinDistM = if (isPhoneExploreOnly) 5f else 0f
        // Always listen to GPS (even when disabled) so onProviderEnabled fires and tracking recovers.
        val gpsReg = runCatching {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, passiveMinTimeMs, passiveMinDistM, this)
        }.isSuccess
        // Fall back to the network provider only while GPS is off.
        val netReg = !gpsOn && netOn && runCatching {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 10f, this)
        }.isSuccess
        isPassiveLocationRunning = gpsReg || netReg
        if (!gpsOn && !netOn) showGpsOffBanner() else dismissGpsOffBanner()
    }

    private fun stopPassiveLocation() {
        if (!isPassiveLocationRunning) return
        runCatching { locationManager?.removeUpdates(this) }
        isPassiveLocationRunning = false
    }

    private fun restartPassiveLocation() {
        stopPassiveLocation()
        startPassiveLocation()
    }

    private fun showGpsOffBanner() {
        if (isFinishing || isDestroyed) return
        if (!::gpsOffBannerCard.isInitialized) return
        if (gpsOffBannerCard.visibility != View.VISIBLE) {
            gpsOffBannerCard.visibility = View.VISIBLE
            updateCompassTopMargin()
        }
    }

    private fun dismissGpsOffBanner() {
        if (!::gpsOffBannerCard.isInitialized) return
        if (gpsOffBannerCard.visibility != View.GONE) {
            gpsOffBannerCard.visibility = View.GONE
            updateCompassTopMargin()
        }
    }

    private fun refreshGpsOffBannerState() {
        val enabled = com.sahl.maps.data.DeviceSetupEvaluator.isLocationServicesEnabled(this)
        isGpsOffBannerActive = !enabled
        if (enabled) {
            dismissGpsOffBanner()
        } else {
            showGpsOffBanner()
        }
    }

    private fun registerLocationProviderReceiver() {
        if (isLocationProviderReceiverRegistered) return
        val filter = android.content.IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                addAction(LocationManager.MODE_CHANGED_ACTION)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                locationProviderReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isLocationProviderReceiverRegistered = true
        }
    }

    private fun unregisterLocationProviderReceiver() {
        if (!isLocationProviderReceiverRegistered) return
        runCatching { unregisterReceiver(locationProviderReceiver) }
        isLocationProviderReceiverRegistered = false
    }

    override fun onProviderEnabled(provider: String) {
        refreshGpsOffBannerState()
        restartPassiveLocation()
    }

    override fun onProviderDisabled(provider: String) {
        refreshGpsOffBannerState()
        restartPassiveLocation()
    }

    override fun onLocationChanged(location: Location) {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        val hasB = location.hasBearing() && location.bearing.isFinite()
        val hasS = location.hasSpeed() && location.speed.isFinite()
        compassProvider.updateLocation(location.latitude, location.longitude)
        if (hasS) {
            compassProvider.updateSpeedMps(location.speed)
        }
        app.navEngine.submitLocationUpdate(
            point = GeoPoint(location.latitude, location.longitude),
            bearingDeg = if (hasB) location.bearing else 0f,
            speedMps = if (hasS) location.speed else -1f,
            accuracyMeters = if (location.hasAccuracy() && location.accuracy.isFinite()) location.accuracy else 60f,
            hasBearing = hasB,
            fixElapsedNanos = location.elapsedRealtimeNanos
        )
    }

    private fun registerNetworkCallback() {
        if (connectivityMonitor != null) return
        val monitor = NetworkConnectivityMonitor(this) { online ->
            isNetworkOnline = online
            isOfflineBannerActive = !online
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    offlineBannerCard.visibility = if (online) View.GONE else View.VISIBLE
                }
            }
        }
        connectivityMonitor = monitor
        monitor.start()
    }

    private fun unregisterNetworkCallback() {
        connectivityMonitor?.stop()
        connectivityMonitor = null
    }

    internal fun syncPreviewAvoidChips() {
        val pal = palette()
        val activeFill = if (pal.isDark) 0xFF14523E.toInt() else pal.emerald
        val activeStroke = if (pal.isDark) pal.gold else pal.emerald
        val pairs = listOf(
            chipPreviewAvoidTolls to app.prefs.avoidTolls,
            chipPreviewAvoidHighways to app.prefs.avoidHighways,
            chipPreviewAvoidFerries to app.prefs.avoidFerries,
            chipPreviewAvoidUnpaved to app.prefs.avoidUnpaved
        )
        pairs.forEach { (chip, checked) ->
            if (chip.isChecked != checked) chip.isChecked = checked
            chip.chipBackgroundColor = ColorStateList.valueOf(if (checked) activeFill else pal.innerBg)
            chip.chipStrokeColor = ColorStateList.valueOf(if (checked) activeStroke else pal.hairline)
            chip.setTextColor(if (checked) 0xFFFFFFFF.toInt() else pal.textPrimary)
        }
    }

    private fun syncTravelModeChips(mode: TravelMode) {
        val pal = palette()
        val activeFill = if (pal.isDark) 0xFF14523E.toInt() else pal.emerald
        val activeStroke = if (pal.isDark) pal.gold else pal.emerald
        if (previewOptionsScroll.visibility == View.VISIBLE) {
            (previewOptionsScroll as? ViewGroup)?.let { group ->
                TransitionManager.beginDelayedTransition(group, AutoTransition().setDuration(150))
            }
        }
        val pairs = listOf(
            chipModeCar to (mode == TravelMode.CAR),
            chipModeWalk to (mode == TravelMode.WALK),
            chipModeBike to (mode == TravelMode.BICYCLE)
        )
        pairs.forEach { (chip, selected) ->
            chip.isChecked = selected
            chip.chipBackgroundColor = ColorStateList.valueOf(if (selected) activeFill else pal.innerBg)
            chip.chipStrokeColor = ColorStateList.valueOf(if (selected) activeStroke else pal.hairline)
            chip.setTextColor(if (selected) 0xFFFFFFFF.toInt() else pal.textPrimary)
        }
        val avoidVis = if (mode == TravelMode.CAR) View.VISIBLE else View.GONE
        chipPreviewAvoidTolls.visibility = avoidVis
        chipPreviewAvoidHighways.visibility = avoidVis
        chipPreviewAvoidFerries.visibility = avoidVis
        chipPreviewAvoidUnpaved.visibility = avoidVis
    }

    override fun onStart() {
        super.onStart()
        NavigationService.setPhoneUiForeground(true)
        app.prefs.registerOnChangeListener(prefsChangeListener)
        mapView.onStart()
        registerNetworkCallback()
        registerLocationProviderReceiver()
    }

    private fun syncPhoneMapCarCompanionState() {
        if (!NavigationService.carSessionActive) {
            userOverridePhoneMapDuringCar = false
        }
        if (!activityResumed || isFinishing || isDestroyed) return

        val pm = getSystemService(android.os.PowerManager::class.java)
        val screenInteractive = pm?.isInteractive ?: true
        val pauseForCar = MapsPrefs.shouldPausePhoneMapForCar(
            carSessionActive = NavigationService.carSessionActive,
            pausePhoneMapPref = app.prefs.pausePhoneMapOnCar,
            userTemporarilyShowedMap = userOverridePhoneMapDuringCar
        )

        if (pauseForCar || !screenInteractive) {
            isUiVisible = false
            navFrameLoop.setHostActive(false)
            compassProvider.stop()
            if (phoneMapResumed) {
                mapView.onPause()
                phoneMapResumed = false
            }
            aaCompanionOverlay.visibility = if (pauseForCar) View.VISIBLE else View.GONE
            if (pauseForCar) {
                renderAaCompanionTripCard(app.navEngine.state.value)
            }
        } else {
            aaCompanionOverlay.visibility = View.GONE
            isUiVisible = true
            navFrameLoop.setHostActive(true)
            if (!phoneMapResumed) {
                mapView.onResume()
                phoneMapResumed = true
            }
            compassProvider.start()
            renderState(app.navEngine.state.value)
        }
    }

    private fun renderAaCompanionTripCard(st: NavState) {
        val route = st.route
        val showCard = (st.mode == NavMode.PREVIEW || st.mode == NavMode.NAVIGATING) && route != null
        if (!showCard || route == null) {
            aaCompanionTripCard.visibility = View.GONE
            return
        }
        aaCompanionTripCard.visibility = View.VISIBLE
        val destName = route.destination.displayTitle.ifBlank { route.destination.name }
        tvAaCompanionDest.text = destName

        val etaText = Formatters.formatDuration(this, st.remainingTimeSeconds)
        val distText = Formatters.formatDistance(this, st.remainingDistanceMeters)
        val arrivalClock = Formatters.formatArrivalClock(this, st.remainingTimeSeconds)
        tvAaCompanionEta.text = getString(R.string.aa_companion_eta_fmt, etaText, distText, arrivalClock)

        val pal = palette()
        if (st.mode == NavMode.PREVIEW) {
            btnAaCompanionTripAction.setText(R.string.aa_companion_start_on_car)
            btnAaCompanionTripAction.backgroundTintList = ColorStateList.valueOf(pal.emerald)
            btnAaCompanionTripAction.setTextColor(ContextCompat.getColor(this, android.R.color.white))
        } else {
            btnAaCompanionTripAction.setText(R.string.aa_companion_end_nav)
            btnAaCompanionTripAction.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.sahl_traffic_red)
            )
            btnAaCompanionTripAction.setTextColor(ContextCompat.getColor(this, android.R.color.white))
        }
    }

    private fun currentSavedPinsKey(): String {
        val parked = app.savedPlaces.parkedCar
        return "${app.savedPlaces.placesRevision.value}|${app.prefs.showFavoritePins}|${parked?.point?.lat}:${parked?.point?.lon}"
    }

    private fun refreshMapCamerasAsync(style: Style, force: Boolean = false) {
        val rev = app.cameraStore.camerasRevision.value
        if (!force && style === lastStyleCamerasRefreshed && rev == lastResumedCamerasRev) return
        cameraRefreshJob?.cancel()
        cameraRefreshJob = lifecycleScope.launch {
            val prepared = withContext(Dispatchers.Default) {
                val cams = app.cameraStore.getAllCamerasAsync()
                MapRouteRenderer.prepareCamerasForDisplay(cams)
            }
            if (isFinishing || isDestroyed || !style.isFullyLoaded) return@launch
            lastResumedCamerasRev = rev
            lastStyleCamerasRefreshed = style
            MapRouteRenderer.updateCamerasPrepared(style, prepared)
            MapRouteRenderer.ensureCameraLayerOnTop(style)
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        navFrameLoop.setBaseMinFrameIntervalMs(
            app.prefs.resolveBaseFrameIntervalMs(isCarSurface = false)
        )
        syncPhoneMapCarCompanionState()
        syncPreviewAvoidChips()
        syncTravelModeChips(app.prefs.travelMode)
        applyMapStyle()
        solarRecheckHandler.removeCallbacks(solarRecheckRunnable)
        solarRecheckHandler.postDelayed(solarRecheckRunnable, 60_000L)
        val puckStyle = app.prefs.vehiclePuckStyle
        val avStyle = puckStyle.toNavAvatarStyle()
        val avColor = puckStyle.toNavAvatarColor()
        lastAppliedAvatarStyle = avStyle
        lastAppliedAvatarColor = avColor
        val isNavMode = app.navEngine.state.value.mode == NavMode.NAVIGATING
        val puckScale = app.prefs.puckSizeScale
        val puckKey = "${puckStyle.name}|$isNavMode|$puckScale"
        val camScale = app.prefs.cameraIconScale
        val overlayKey = "${app.prefs.showTrafficIncidents}|${app.prefs.showSpeedCameras}"
        val savedPinsKey = currentSavedPinsKey()
        map?.getStyle { style ->
            if (puckKey != lastResumedPuckKey) {
                lastResumedPuckKey = puckKey
                MapRouteRenderer.updateVehiclePuck(
                    style = style,
                    puckStyle = puckStyle,
                    isCarSurface = false,
                    isNavigating = isNavMode,
                    sizeScale = puckScale
                )
            }
            refreshMapCamerasAsync(style)
            if (camScale != lastResumedCamScale) {
                lastResumedCamScale = camScale
                MapRouteRenderer.updateCameraIconScale(style, camScale)
            }
            if (overlayKey != lastResumedOverlayVisKey) {
                lastResumedOverlayVisKey = overlayKey
                MapRouteRenderer.setOverlayVisibility(
                    style = style,
                    showIncidents = app.prefs.showTrafficIncidents,
                    showCameras = app.prefs.showSpeedCameras
                )
            }
            if (savedPinsKey != lastResumedSavedPinsKey) {
                lastResumedSavedPinsKey = savedPinsKey
                MapRouteRenderer.updateSavedPins(
                    style = style,
                    home = app.savedPlaces.home,
                    work = app.savedPlaces.work,
                    parkedCar = app.savedPlaces.parkedCar,
                    favorites = if (app.prefs.showFavoritePins) app.savedPlaces.getFavorites() else emptyList()
                )
            }
        }
        if (recentsDirty && app.navEngine.state.value.mode == NavMode.EXPLORE) {
            refreshRecents()
            recentsDirty = false
        }
        if (app.navEngine.state.value.mode != NavMode.NAVIGATING) {
            startPassiveLocation()
        }
        refreshGpsOffBannerState()
        NavigationService.clearBackgroundLocationBlockedIfGranted(this)
        NavigationService.resumeIfCarSessionPending(this)
        val shouldShowBgBanner = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
            !bgLocBannerDismissed &&
            NavigationService.hasLocationPermission(this) &&
            !NavigationService.hasBackgroundLocationPermission(this)
        bgLocationBanner.visibility = if (shouldShowBgBanner) View.VISIBLE else View.GONE
        val camCenter = app.navEngine.state.value.takeIf { it.hasLocationFix }?.displayLocation
        if (camCenter != null) {
            lifecycleScope.launch {
                val res = app.cameraStore.autoSyncIfNeeded(camCenter)
                if (res?.isSuccess == true) {
                    map?.getStyle { style ->
                        refreshMapCamerasAsync(style, force = true)
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val inPip = isInPictureInPictureMode
        if (inPip && !dismissPictureInPictureIfNeeded(app.navEngine.state.value)) {
            // Keep live map rendering & HUD active inside Picture-in-Picture window
            return
        }
        isUiVisible = false
        activityResumed = false
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm?.isInteractive == false) {
            userOverridePhoneMapDuringCar = false
        }
        solarRecheckHandler.removeCallbacks(solarRecheckRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        compassProvider.stop()
        autoRecenterJob?.cancel()
        navFrameLoop.setHostActive(false)
        approachProgressAnimator?.cancel()
        approachProgressAnimator = null
        phoneSpeedCardController?.stopPulse()
        cameraAlertPulseController?.stop()
        if (phoneMapResumed) {
            mapView.onPause()
            phoneMapResumed = false
        }
    }

    override fun onStop() {
        super.onStop()
        isUiVisible = false
        NavigationService.setPhoneUiForeground(false)
        compassProvider.stop()
        navFrameLoop.setHostActive(false)
        app.prefs.unregisterOnChangeListener(prefsChangeListener)
        unregisterNetworkCallback()
        unregisterLocationProviderReceiver()
        stopPassiveLocation()
        mapView.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 15 = TRIM_MEMORY_RUNNING_CRITICAL; release map caches only under real pressure.
        if (level >= 15) mapView.onLowMemory()
    }

    private fun currentMergedSpeedBumps(st: NavState): List<GeoPoint> {
        if (!app.prefs.speedBumpsEnabled) return emptyList()
        val saved = app.savedBumps.getAll()
        var key = st.routeSpeedBumps.size.toLong() * 31L + saved.size.toLong()
        st.routeSpeedBumps.firstOrNull()?.let { key = key * 31L + (it.lat * 1e5).toLong() + (it.lon * 1e5).toLong() }
        saved.firstOrNull()?.let { key = key * 31L + it.id.hashCode().toLong() }
        saved.lastOrNull()?.let { key = key * 31L + it.id.hashCode().toLong() }
        if (key == lastMergedBumpsKey) return lastMergedBumpsCache
        val merged = com.sahl.maps.nav.RouteTrafficSignalEnricher.mergeBumps(
            st.routeSpeedBumps,
            saved.map { it.point }
        )
        lastMergedBumpsKey = key
        lastMergedBumpsCache = merged
        return merged
    }

    private fun refreshMapSpeedBumps() {
        val bumps = currentMergedSpeedBumps(app.navEngine.state.value)
        runCatching {
            map?.getStyle { style ->
                if (!isFinishing && !isDestroyed) {
                    MapRouteRenderer.updateSpeedBumps(style, bumps)
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            if (dismissPictureInPictureIfNeeded(app.navEngine.state.value)) return
            exploreTopGroup.visibility = View.GONE
            NavHudTransitionHelper.setExploreSheetVisible(exploreBottomSheet, exploreSheetBehavior, false)
            aaCompanionOverlay.visibility = View.GONE
            gpsOffBannerCard.visibility = View.GONE
            offlineBannerCard.visibility = View.GONE
            bgLocationBanner.visibility = View.GONE
            rightActionRail.visibility = View.GONE
            bottomOverlayContainer.visibility = View.GONE
            bottomStartHudGroup.visibility = View.GONE
            tripTrafficBar.visibility = View.GONE
            fabCompass.visibility = View.GONE
            cameraAlertCard.visibility = View.GONE
            reportAlertCard.visibility = View.GONE
            incidentBannerCard.visibility = View.GONE
            fasterRouteCard.visibility = View.GONE
            speedBumpAlertPill.visibility = View.GONE
            tvTunnelDrPill.visibility = View.GONE
            jamAheadPill?.visibility = View.GONE
            prayerEtaPillCard.visibility = View.GONE
            mosqueOnRouteCard.visibility = View.GONE
            laneGuidanceRow.visibility = View.GONE
            thenRow.visibility = View.GONE
        } else {
            rightActionRail.visibility = View.VISIBLE
            bottomOverlayContainer.visibility = View.VISIBLE
            bottomStartHudGroup.visibility = View.VISIBLE
            applyResponsiveOverlayLayout()
            renderState(app.navEngine.state.value)
            val bearing = map?.cameraPosition?.bearing ?: 0.0
            fabCompass.visibility = if (kotlin.math.abs(((bearing + 540.0) % 360.0) - 180.0) > 4.0) {
                View.VISIBLE
            } else View.GONE
        }
    }

    private fun registerPipActionReceiver() {
        if (isPipReceiverRegistered) return
        val filter = android.content.IntentFilter().apply {
            addAction(ACTION_PIP_TOGGLE_MUTE)
            addAction(ACTION_PIP_END_NAV)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                pipActionReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isPipReceiverRegistered = true
        }
    }

    private fun unregisterPipActionReceiver() {
        if (!isPipReceiverRegistered) return
        runCatching { unregisterReceiver(pipActionReceiver) }
        isPipReceiverRegistered = false
    }

    private fun dismissPictureInPictureIfNeeded(st: NavState = app.navEngine.state.value): Boolean {
        if (!shouldDismissPictureInPicture(isInPictureInPictureMode, st.mode, NavigationService.carSessionActive)) {
            return false
        }
        updatePictureInPictureParams(st)
        isUiVisible = false
        navFrameLoop.setHostActive(false)
        compassProvider.stop()
        if (phoneMapResumed) {
            mapView.onPause()
            phoneMapResumed = false
        }
        if (!isFinishing && !isDestroyed) {
            finish()
        }
        return true
    }

    private fun updatePictureInPictureParams(st: NavState) {
        lastPipMode = st.mode
        lastPipVoiceMode = st.voiceMode
        lastPipCarActive = NavigationService.carSessionActive
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        runCatching {
            val isMuted = st.voiceMode == MapsPrefs.VoiceMode.MUTED
            val muteIntent = android.app.PendingIntent.getBroadcast(
                this,
                101,
                Intent(ACTION_PIP_TOGGLE_MUTE).setPackage(packageName),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val endIntent = android.app.PendingIntent.getBroadcast(
                this,
                102,
                Intent(ACTION_PIP_END_NAV).setPackage(packageName),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val muteLabel = getString(if (isMuted) R.string.pip_action_unmute else R.string.pip_action_mute)
            val endLabel = getString(R.string.pip_action_end_nav)
            val actions = listOf(
                android.app.RemoteAction(
                    android.graphics.drawable.Icon.createWithResource(
                        this,
                        if (isMuted) R.drawable.ic_voice_off else R.drawable.ic_voice
                    ),
                    muteLabel,
                    muteLabel,
                    muteIntent
                ),
                android.app.RemoteAction(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stop),
                    endLabel,
                    endLabel,
                    endIntent
                )
            )
            val params = android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational(16, 10))
                .setAutoEnterEnabled(shouldAllowPictureInPicture(st.mode, NavigationService.carSessionActive))
                .setSeamlessResizeEnabled(true)
                .setActions(actions)
                .build()
            setPictureInPictureParams(params)
        }
    }

    private fun applyResponsiveOverlayLayout() {
        val inPip = isInPictureInPictureMode
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && !inPip
        val screenW = resources.displayMetrics.widthPixels
        val panelW = if (isLandscape) {
            minOf(dp(this, 380f), (screenW * 0.44f).toInt())
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        (topOverlayContainer.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams)?.let { lp ->
            lp.width = panelW
            lp.gravity = if (isLandscape) Gravity.TOP or Gravity.START else Gravity.TOP
            topOverlayContainer.layoutParams = lp
        }
        (bottomOverlayContainer.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams)?.let { lp ->
            lp.width = panelW
            lp.gravity = if (isLandscape) Gravity.BOTTOM or Gravity.START else Gravity.BOTTOM
            bottomOverlayContainer.layoutParams = lp
        }
    }

    override fun onDestroy() {
        solarRecheckHandler.removeCallbacks(solarRecheckRunnable)
        jamAheadPill?.removeCallbacks(jamAheadAutoDismissRunnable)
        hideOverlayLoadingSkeleton()
        approachProgressAnimator?.cancel()
        approachProgressAnimator = null
        phoneSpeedCardController?.cancelAll()
        cameraAlertPulseController?.stop()
        if (::incidentBannerCard.isInitialized) {
            incidentBannerCard.removeCallbacks(incidentAutoDismissRunnable)
        }
        activeOfflineDownload?.cancel()
        activeOfflineDownload = null
        app.prefs.unregisterOnChangeListener(prefsChangeListener)
        unregisterNetworkCallback()
        unregisterLocationProviderReceiver()
        unregisterPipActionReceiver()
        stopPassiveLocation()
        dismissGpsOffBanner()
        super.onDestroy()
        isUiVisible = false
        compassProvider.stop()
        autoRecenterJob?.cancel()
        navFrameLoop.setHostActive(false)
        mapView.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (app.prefs.mapThemeMode == MapsPrefs.MapThemeMode.AUTO) {
            applyMapStyle()
        }
        applyResponsiveOverlayLayout()
        updateCompassTopMargin()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (shouldAllowPictureInPicture(app.navEngine.state.value.mode, NavigationService.carSessionActive) &&
            !isFinishing && !isDestroyed
        ) {
            runCatching {
                val params = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("state_follow_user", followUser)
        outState.putBoolean("state_overview_mode", isOverviewMode)
        mapView.onSaveInstanceState(outState)
    }

    // performClick() is explicitly invoked on ACTION_UP when long-press did not fire.
    @SuppressLint("ClickableViewAccessibility")
    private fun attachManeuverBannerTouchListener(
        bannerGesture: GestureDetector,
        onDown: () -> Unit,
        wasLongPressFired: () -> Boolean
    ) {
        maneuverBannerCard.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onDown()
            }
            val handled = bannerGesture.onTouchEvent(event)
            if (handled) {
                view.isPressed = false
                return@setOnTouchListener true
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                view.isPressed = false
                if (!wasLongPressFired()) {
                    view.performClick()
                }
                return@setOnTouchListener true
            }
            false
        }
    }

    companion object {
        private const val EXPLORE_TILT_DEG = 40.0
        private const val AUTO_RECENTER_DELAY_MS = 8_000L
        private const val CAMERA_TAP_TOLERANCE_DP = 28f

        internal fun shouldAllowMapOverlayDetailSheet(mode: NavMode): Boolean =
            mode == NavMode.EXPLORE

        internal fun shouldAllowPuckAvatarSheet(mode: NavMode): Boolean =
            mode != NavMode.NAVIGATING

        internal fun shouldShowRecenterPill(
            mode: NavMode,
            isFollowing: Boolean,
            isOverviewMode: Boolean
        ): Boolean = mode == NavMode.NAVIGATING && (!isFollowing || isOverviewMode)

        internal fun shouldAllowPictureInPicture(
            mode: NavMode,
            carSessionActive: Boolean
        ): Boolean = mode == NavMode.NAVIGATING && !carSessionActive

        internal fun shouldDismissPictureInPicture(
            isInPip: Boolean,
            mode: NavMode,
            carSessionActive: Boolean
        ): Boolean = isInPip && (mode != NavMode.NAVIGATING || carSessionActive)
        const val EXTRA_JUMP_BOUNDS = "extra_jump_bounds"
        const val EXTRA_TEST_CAMERA_VISIBILITY = "extra_test_camera_visibility"
        private const val ACTION_PIP_TOGGLE_MUTE = "com.sahl.maps.ACTION_PIP_TOGGLE_MUTE"
        private const val ACTION_PIP_END_NAV = "com.sahl.maps.ACTION_PIP_END_NAV"
    }
}
