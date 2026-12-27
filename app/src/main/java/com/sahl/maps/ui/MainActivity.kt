package com.sahl.maps.ui

import android.Manifest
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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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

    private var followUser = true
    private var isOverviewMode = false
    private var lastFittedRouteId: Long = -1L
    private var lastRenderedMode: NavMode? = null
    private var recentsDirty = true
    private var lastPaddingKey: String? = null
    private var searchJob: Job? = null
    private var resolvePlaceJob: Job? = null
    private var lastNotifiedGoogleErrorKey: String? = null
    private var autoRecenterJob: Job? = null
    private var searchSkeletonAnimator: ValueAnimator? = null
    private var searchRequestSeq = 0L
    private var currentExactCoordPlace: PlaceResult? = null
    private var suppressNextSearchTextChange = false
    private var lastHapticCameraId: String? = null
    private val doubleBackGuard = DoubleBackGuard()
    private val federatedSearch by lazy {
        FederatedSearchEngine.create(this, TomTomClient(), app.savedPlaces)
    }

    private var lastAppliedTheme: SahlMapStyles.MapTheme? = null
    private var lastAppliedThemeMode: MapsPrefs.MapThemeMode? = null
    private var lastAppliedDarkContrast: MapsPrefs.DarkMapContrast? = null
    private var lastAppliedResolvedDark: Boolean? = null
    private var lastAppliedLabelLang: MapsPrefs.LabelLanguage? = null
    private var lastAppliedTraffic: Boolean? = null
    private var lastAppliedKey: String? = null
    private var lastAppliedMapBaseEngine: MapsPrefs.MapBaseEngine? = null
    private var lastAppliedAvatarStyle: NavAvatarStyle? = null
    private var lastAppliedAvatarColor: NavAvatarColor? = null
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
                    updatePictureInPictureParams(app.navEngine.state.value)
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
                    lastAppliedDarkContrast = contrast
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

    private var exploreSheetBehavior: BottomSheetBehavior<View>? = null
    private var navBarBottomInset: Int = 0

    private enum class SearchOverlayMode { NAVIGATE, PICK_HOME, PICK_WORK }
    private var searchOverlayMode = SearchOverlayMode.NAVIGATE

    private var connectivityManager: ConnectivityManager? = null
    private var isNetworkCallbackRegistered = false
    internal var isNetworkOnline = true
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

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

    private lateinit var rootContainer: ViewGroup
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
    private lateinit var exploreBottomGroup: View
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
    private lateinit var searchProgress: ProgressBar
    private lateinit var btnVoiceSearch: ImageButton
    private lateinit var btnClearSearch: ImageButton
    private lateinit var searchResultsCard: MaterialCardView
    private lateinit var bgLocationBanner: MaterialCardView
    private lateinit var btnBgLocationSettings: MaterialButton
    private lateinit var btnDismissBgLocation: ImageButton
    private var bgLocBannerDismissed: Boolean = false
    private lateinit var searchResultsList: LinearLayout
    private lateinit var recentsContainer: LinearLayout
    private lateinit var altRoutesScroll: View
    private lateinit var altRoutesContainer: LinearLayout
    private lateinit var ivManeuverIcon: ImageView
    private lateinit var tvTurnDistance: TextView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var laneGuidanceRow: LinearLayout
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
    private lateinit var btnSimulateRoute: ImageButton
    private lateinit var btnShareEta: ImageButton
    private lateinit var btnStartOrEnd: MaterialButton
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
    private lateinit var searchOverlay: LinearLayout
    private lateinit var searchOverlayBarCard: MaterialCardView
    private lateinit var btnSearchOverlayBack: ImageButton
    private lateinit var searchOverlayInput: EditText
    private lateinit var searchOverlayProgress: ProgressBar
    private lateinit var btnSearchOverlayVoice: ImageButton
    private lateinit var btnSearchOverlayClear: ImageButton
    private lateinit var btnSearchBluePlate: MaterialCardView
    private lateinit var ivSearchBluePlateIcon: ImageView
    private lateinit var tvSearchBluePlateLabel: TextView
    private lateinit var btnSearchPasteLocation: MaterialCardView
    private lateinit var ivSearchPasteLocationIcon: ImageView
    private lateinit var tvSearchPasteLocationLabel: TextView
    private lateinit var tvSearchOverlayHint: TextView
    private lateinit var searchOverlayRecentsHeader: View
    private lateinit var searchOverlayQuickChipsRow: View
    private lateinit var chipSearchHome: com.google.android.material.chip.Chip
    private lateinit var chipSearchWork: com.google.android.material.chip.Chip
    private lateinit var tvSearchOverlayRecentsTitle: TextView
    private lateinit var btnClearAllRecents: TextView
    private lateinit var searchOverlayRecentsList: LinearLayout
    private lateinit var searchOverlayResultsList: LinearLayout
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

    private enum class PlacesTab { RECENT, FAVORITES, CATEGORIES }
    private var activePlacesTab: PlacesTab = PlacesTab.RECENT
    private var selectedCategoryFilter: PlaceCategory? = null
    private var selectedFavoriteCategoryFilter: String? = null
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
        exploreBottomGroup = findViewById(R.id.exploreBottomGroup)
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
        laneGuidanceRow = findViewById(R.id.laneGuidanceRow)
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
        btnSimulateRoute = findViewById(R.id.btnSimulateRoute)
        btnShareEta = findViewById(R.id.btnShareEta)
        btnStartOrEnd = findViewById(R.id.btnStartOrEnd)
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
            topOverlayContainer.setPadding(bars.left + dp14, bars.top + dp14, bars.right + dp14, 0)
            bottomOverlayContainer.setPadding(
                bars.left + dp14, 0, bars.right + dp14, maxOf(bars.bottom, ime.bottom) + dp16
            )
            exploreBottomSheet.setPadding(
                bars.left + dp18, dp(this, 12f), bars.right + dp18, bars.bottom + dp16
            )
            exploreSheetBehavior?.peekHeight = dp(this, 96f) + bars.bottom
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
        val badgeFill = when (severity) {
            Formatters.TrafficEtaSeverity.HEAVY -> if (pal.isDark) 0x26FF3B30 else 0x22DC2626
            Formatters.TrafficEtaSeverity.MODERATE -> if (pal.isDark) 0x22F59E0B else 0x22B45309
            Formatters.TrafficEtaSeverity.CLEAR -> if (pal.isDark) 0x221FD199 else 0x1F05664D
        }
        val badgeStroke = when (severity) {
            Formatters.TrafficEtaSeverity.HEAVY -> if (pal.isDark) 0x55FF3B30 else 0x44DC2626
            Formatters.TrafficEtaSeverity.MODERATE -> if (pal.isDark) 0x55F59E0B else 0x44B45309
            Formatters.TrafficEtaSeverity.CLEAR -> if (pal.isDark) 0x551FD199 else 0x3305664D
        }
        tvEtaMain.setTextColor(etaColor)
        tvTrafficBadge.setTextColor(etaColor)
        tvTrafficBadge.background = roundedDrawable(
            fillColor = badgeFill,
            radiusDp = 10f,
            context = this,
            strokeColor = badgeStroke,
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
                    val preferArabic = Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("ar")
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

    private fun hideKeyboard() {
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
            btnSimulateRoute, btnShareEta, btnStartOrEnd,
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
        maneuverBannerCard.setOnTouchListener { _, event ->
            bannerGesture.onTouchEvent(event)
            false
        }
        maneuverBannerCard.setOnClickListener {
            if (previewStepOffset > 0) {
                previewStepOffset = 0
                recenterActiveCamera()
                renderState(app.navEngine.state.value)
            } else {
                showTurnListSheet()
            }
        }
        maneuverBannerCard.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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
            true
        }

        // Tappable Prayer-Aware ETA pill immediately opens Mosques along the active route
        prayerEtaPillCard.setOnClickListener {
            showAddStopSheet(initialCategory = "mosque")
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
            runCategorySearch("mosque")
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
            val isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true)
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

    private fun snackbarAnchor(): View? {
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

    private fun updateRecenterPillVisibility() {
        val st = app.navEngine.state.value
        // Single Recenter pill during active navigation when user has panned away or entered overview.
        // Always hidden immediately whenever camera follow is active.
        btnRecenterPill.visibility = if (shouldShowRecenterPill(st.mode, followUser, isOverviewMode)) {
            View.VISIBLE
        } else View.GONE
    }

    private fun launchVoiceSearch() {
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

    private fun setupSearchOverlay() {
        btnSearchOverlayBack.setOnClickListener { closeSearchOverlay() }
        btnSearchOverlayVoice.setOnClickListener { launchVoiceSearch() }
        btnSearchBluePlate.attachSahlPressSpring()
        btnSearchBluePlate.setOnClickListener { showBluePlateDialog() }
        btnSearchPasteLocation.attachSahlPressSpring()
        btnSearchOverlayClear.setOnClickListener {
            searchJob?.cancel()
            resolvePlaceJob?.cancel()
            federatedSearch.clearSessionToken()
            searchRequestSeq++
            currentExactCoordPlace = null
            searchOverlayInput.text.clear()
            searchOverlayProgress.visibility = View.GONE
            hideOverlayLoadingSkeleton()
            refreshOverlayRecents()
        }
        btnClearAllRecents.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            confirmAndClearHistory()
        }
        searchOverlayInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                btnSearchOverlayClear.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                searchOverlayQuickChipsRow.visibility = if (q.isBlank()) View.VISIBLE else View.GONE
                if (suppressNextSearchTextChange) {
                    suppressNextSearchTextChange = false
                    return
                }
                searchJob?.cancel()
                val bias = currentSearchBiasPoint()
                val exactPoint = SearchCoordinateHelper.parseCoordinates(q, bias)
                if (exactPoint != null) {
                    val exactPlace = SearchCoordinateHelper.buildExactCoordPlace(
                        exactPoint,
                        getString(R.string.exact_coords_title)
                    )
                    currentExactCoordPlace = exactPlace
                    showOverlayResults(listOf(exactPlace), showEmptyToast = false)
                    searchJob = lifecycleScope.launch {
                        delay(280L)
                        runOverlaySearch(q, showErrorToast = false)
                    }
                    return
                }
                currentExactCoordPlace = null
                val isLink = SearchLinkResolver.looksLikeMapLink(q)
                val isBluePlate = QatarAddressParser.parse(q) != null
                if (!isLink && !isBluePlate && q.trim().length < 2) {
                    searchRequestSeq++
                    searchOverlayProgress.visibility = View.GONE
                    hideOverlayLoadingSkeleton()
                    searchOverlayResultsList.visibility = View.GONE
                    searchOverlayRecentsHeader.visibility = View.VISIBLE
                    searchOverlayRecentsList.visibility = View.VISIBLE
                    return
                }
                searchJob = lifecycleScope.launch {
                    delay(if (isLink) 120L else 280L)
                    runOverlaySearch(q, showErrorToast = false)
                }
            }
        })
        searchOverlayInput.setOnEditorActionListener { _, actionId, event ->
            val isSubmitAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (actionId == EditorInfo.IME_NULL &&
                    event?.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER)
            if (!isSubmitAction) return@setOnEditorActionListener false

            searchJob?.cancel()
            val query = searchOverlayInput.text.toString()
            val exactPoint = SearchCoordinateHelper.parseCoordinates(query, currentSearchBiasPoint())
            if (exactPoint != null) {
                val existing = currentExactCoordPlace
                val chosen = if (existing != null && existing.point == exactPoint) {
                    existing
                } else {
                    SearchCoordinateHelper.buildExactCoordPlace(
                        exactPoint,
                        getString(R.string.exact_coords_title)
                    )
                }
                closeSearchOverlay()
                handleOverlayPlaceSelected(chosen)
                return@setOnEditorActionListener true
            }
            if (SearchLinkResolver.looksLikeMapLink(query)) {
                closeSearchOverlay()
                resolveAndOpenSharedLocation(query)
                return@setOnEditorActionListener true
            }
            runOverlaySearch(query, showErrorToast = true)
            true
        }
    }

    private fun confirmAndClearHistory() {
        ArabicDialogBuilder(this)
            .setTitle(R.string.clear_history_confirm_title)
            .setMessage(R.string.clear_history_confirm_msg)
            .setPositiveButton(R.string.clear_history_short) { _, _ ->
                app.savedPlaces.clearHistory()
                Toast.makeText(this, R.string.history_cleared, Toast.LENGTH_SHORT).show()
                refreshRecents()
                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshClipboardPastePill() {
        val clipText = runCatching {
            val cm = getSystemService(ClipboardManager::class.java)
            if (cm?.hasPrimaryClip() == true) {
                cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            } else {
                null
            }
        }.getOrNull()
        val detected = ClipboardLocationDetector.detect(clipText, currentSearchBiasPoint())
        if (detected == null) {
            btnSearchPasteLocation.visibility = View.GONE
            btnSearchPasteLocation.setOnClickListener(null)
            return
        }
        val labelRes = when (detected.kind) {
            ClipboardLocationDetector.Kind.MAP_LINK -> R.string.search_paste_link
            ClipboardLocationDetector.Kind.COORDINATES -> R.string.search_paste_coords
            ClipboardLocationDetector.Kind.BLUE_PLATE -> R.string.search_paste_blue_plate
        }
        tvSearchPasteLocationLabel.setText(labelRes)
        ivSearchPasteLocationIcon.contentDescription = getString(labelRes)
        btnSearchPasteLocation.visibility = View.VISIBLE
        btnSearchPasteLocation.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            btnSearchPasteLocation.visibility = View.GONE
            if (detected.kind == ClipboardLocationDetector.Kind.MAP_LINK && searchOverlayMode == SearchOverlayMode.NAVIGATE) {
                closeSearchOverlay()
                resolveAndOpenSharedLocation(detected.text)
                return@setOnClickListener
            }
            searchJob?.cancel()
            suppressNextSearchTextChange = true
            searchOverlayInput.setText(detected.text)
            searchOverlayInput.setSelection(detected.text.length)
            runOverlaySearch(detected.text, showErrorToast = true)
        }
    }

    private fun openSearchOverlay(mode: SearchOverlayMode) {
        searchJob?.cancel()
        resolvePlaceJob?.cancel()
        federatedSearch.rotateSessionToken()
        searchRequestSeq++
        currentExactCoordPlace = null
        searchOverlayMode = mode
        tvSearchOverlayHint.visibility = when (mode) {
            SearchOverlayMode.PICK_HOME -> {
                tvSearchOverlayHint.text = getString(R.string.pick_home_hint)
                View.VISIBLE
            }
            SearchOverlayMode.PICK_WORK -> {
                tvSearchOverlayHint.text = getString(R.string.pick_work_hint)
                View.VISIBLE
            }
            SearchOverlayMode.NAVIGATE -> View.GONE
        }
        searchOverlayInput.setText("")
        searchOverlayResultsList.removeAllViews()
        searchOverlayResultsList.visibility = View.GONE
        refreshClipboardPastePill()
        refreshOverlayRecents()

        searchOverlay.alpha = 0f
        searchOverlay.translationY = dp(this, 18f).toFloat()
        searchOverlay.visibility = View.VISIBLE
        searchOverlay.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(210L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
            .start()

        searchOverlayInput.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        searchOverlayInput.postDelayed({
            imm?.showSoftInput(searchOverlayInput, InputMethodManager.SHOW_IMPLICIT)
        }, 60L)
    }

    private fun closeSearchOverlay() {
        searchOverlayProgress.visibility = View.GONE
        hideOverlayLoadingSkeleton()
        searchJob?.cancel()
        resolvePlaceJob?.cancel()
        federatedSearch.clearSessionToken()
        searchRequestSeq++
        currentExactCoordPlace = null
        hideKeyboard()
        searchOverlay.animate()
            .alpha(0f)
            .translationY(dp(this, 16f).toFloat())
            .setDuration(150L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
            .withEndAction {
                searchOverlay.visibility = View.GONE
                searchOverlay.translationY = 0f
                searchOverlayMode = SearchOverlayMode.NAVIGATE
            }
            .start()
    }

    private fun refreshOverlayRecents() {
        searchOverlayRecentsList.removeAllViews()
        val overlayRecents = SavedPlacesStore.filterExcludingHomeAndWork(
            app.savedPlaces.getRecents(),
            app.savedPlaces.home,
            app.savedPlaces.work
        )
        val hasRecents = overlayRecents.isNotEmpty()
        searchOverlayRecentsHeader.visibility =
            if (activePlacesTab == PlacesTab.RECENT && hasRecents) View.VISIBLE else View.GONE
        searchOverlayQuickChipsRow.visibility =
            if (searchOverlayInput.text?.toString().isNullOrBlank()) View.VISIBLE else View.GONE
        btnClearAllRecents.text = getString(R.string.clear_history_short)
        searchOverlayRecentsList.visibility = View.VISIBLE
        populatePlacesPanel(
            container = searchOverlayRecentsList,
            inOverlay = true,
            onSelectPlace = { place ->
                closeSearchOverlay()
                handleOverlayPlaceSelected(place)
            },
            onQuickRoute = { place ->
                closeSearchOverlay()
                handleOverlayPlaceSelected(place)
            }
        )
    }

    private fun currentSearchBiasPoint(): GeoPoint {
        val cam = map?.cameraPosition?.target
        return if (cam != null) GeoPoint(cam.latitude, cam.longitude)
        else app.navEngine.state.value.displayLocation
    }

    private fun buildSearchContext(isTypeahead: Boolean = false): SearchContext {
        val cam = map?.cameraPosition?.target?.let { GeoPoint(it.latitude, it.longitude) }
        return SearchContext(
            userLocation = app.navEngine.state.value.displayLocation,
            mapCenter = cam,
            tomtomApiKey = app.prefs.tomtomApiKey,
            googlePlacesApiKey = app.prefs.googlePlacesApiKey,
            exactCoordTitle = getString(R.string.exact_coords_title),
            isOnline = isNetworkOnline,
            isArabicUi = Locale.getDefault().language == "ar",
            countryCode = app.navEngine.currentCountryCode,
            isTypeahead = isTypeahead,
            searchProvider = app.prefs.searchProvider
        )
    }

    private fun runOverlaySearch(query: String, showErrorToast: Boolean) {
        if (query.isBlank()) return
        val reqSeq = ++searchRequestSeq
        val ctx = buildSearchContext(isTypeahead = !showErrorToast)
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query, ctx.biasPoint)
        if (exactPoint != null) {
            val exactPlace = SearchCoordinateHelper.buildExactCoordPlace(exactPoint, ctx.exactCoordTitle)
            currentExactCoordPlace = exactPlace
        } else {
            currentExactCoordPlace = null
        }

        searchOverlayProgress.visibility = if (ctx.isOnline) View.VISIBLE else View.GONE
        // Keep an already-rendered exact coordinate card visible while area reverse-geocoding runs
        // instead of wiping it with a loading skeleton.
        if (ctx.isOnline && exactPoint == null) showOverlayLoadingSkeleton()
        if (exactPoint != null && currentExactCoordPlace != null) {
            showOverlayResults(listOf(currentExactCoordPlace!!), showEmptyToast = false)
        }
        lifecycleScope.launch {
            val finalUpdate = federatedSearch.search(query, ctx) { partial ->
                if (reqSeq != searchRequestSeq) return@search
                if (partial.exactPlace != null) currentExactCoordPlace = partial.exactPlace
                if (partial.results.isNotEmpty()) {
                    showOverlayResults(partial.results, showEmptyToast = false)
                }
            }
            if (reqSeq != searchRequestSeq) return@launch
            searchOverlayProgress.visibility = View.GONE
            hideOverlayLoadingSkeleton()
            if (finalUpdate.exactPlace != null) {
                currentExactCoordPlace = finalUpdate.exactPlace
            }
            maybeNotifyGooglePlacesError(ctx.googlePlacesApiKey, finalUpdate.googleError)
            if (!ctx.isOnline && finalUpdate.results.isEmpty() && showErrorToast) {
                Toast.makeText(this@MainActivity, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
                return@launch
            }
            showOverlayResults(finalUpdate.results, showEmptyToast = showErrorToast)
        }
    }

    private fun maybeNotifyGooglePlacesError(apiKey: String, error: GooglePlacesError?) {
        if (error == null) return
        val noticeKey = "${apiKey.hashCode()}:${error.status.name}"
        if (lastNotifiedGoogleErrorKey == noticeKey) return
        val msgRes = when (error.status) {
            GooglePlacesDiagnosticStatus.INVALID_KEY -> R.string.google_places_notice_401
            GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED -> R.string.google_places_notice_403
            GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED -> R.string.google_places_notice_429
            else -> return
        }
        lastNotifiedGoogleErrorKey = noticeKey
        Toast.makeText(this, msgRes, Toast.LENGTH_LONG).show()
    }

    private fun resolveAndSelectOverlayPlace(place: PlaceResult, mode: SearchOverlayMode) {
        if (!place.needsCoordinatesLookup) {
            closeSearchOverlay()
            handleOverlayPlaceSelectedWithMode(place, mode)
            return
        }
        resolvePlaceJob?.cancel()
        searchOverlayProgress.visibility = View.VISIBLE
        val ctx = buildSearchContext(isTypeahead = false)
        resolvePlaceJob = lifecycleScope.launch {
            val resolved = federatedSearch.resolvePlaceDetails(place, ctx)
            searchOverlayProgress.visibility = View.GONE
            if (resolved != null) {
                closeSearchOverlay()
                handleOverlayPlaceSelectedWithMode(resolved, mode)
            } else {
                Toast.makeText(this@MainActivity, R.string.google_place_resolve_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showOverlayLoadingSkeleton() {
        hideOverlayLoadingSkeleton()
        val (skeleton, animator) = buildSearchSkeletonView(this, palette())
        searchSkeletonAnimator = animator
        searchOverlayRecentsHeader.visibility = View.GONE
        searchOverlayRecentsList.visibility = View.GONE
        searchOverlayResultsList.removeAllViews()
        searchOverlayResultsList.addView(skeleton)
        searchOverlayResultsList.visibility = View.VISIBLE
    }

    private fun hideOverlayLoadingSkeleton() {
        searchSkeletonAnimator?.cancel()
        searchSkeletonAnimator = null
    }

    private fun showOverlayResults(results: List<PlaceResult>, showEmptyToast: Boolean) {
        hideOverlayLoadingSkeleton()
        searchOverlayResultsList.removeAllViews()
        searchOverlayRecentsHeader.visibility = View.GONE
        searchOverlayRecentsList.visibility = View.GONE
        searchOverlayResultsList.visibility = View.VISIBLE

        val pal = palette()
        val deduped = SearchCoordinateHelper.deduplicatePlaces(results)
        if (deduped.isEmpty()) {
            searchOverlayResultsList.addView(
                buildSearchEmptyStateView(this, pal, getString(R.string.no_results))
            )
            return
        }
        val shown = deduped.take(8)
        shown.forEachIndexed { idx, place ->
            val rowCategory = place.category?.takeIf { cat ->
                cat.isNotBlank() &&
                    !place.address.contains(cat, ignoreCase = true) &&
                    !place.name.equals(cat, ignoreCase = true)
            }
            val selectedMode = searchOverlayMode
            val row = buildPlaceRow(
                place = place,
                isFav = app.savedPlaces.isFavorite(place),
                categoryLabel = rowCategory,
                onQuickRoute = {
                    resolveAndSelectOverlayPlace(place, selectedMode)
                }
            )
            row.setOnClickListener {
                resolveAndSelectOverlayPlace(place, selectedMode)
            }
            row.setOnLongClickListener {
                if (place.needsCoordinatesLookup) {
                    resolveAndSelectOverlayPlace(place, selectedMode)
                } else {
                    closeSearchOverlay()
                    showPlaceActionSheet(place)
                }
                true
            }
            searchOverlayResultsList.addView(row)
            if (idx < shown.lastIndex) {
                searchOverlayResultsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun handleOverlayPlaceSelected(place: PlaceResult) =
        handleOverlayPlaceSelectedWithMode(place, searchOverlayMode)

    private fun handleOverlayPlaceSelectedWithMode(place: PlaceResult, mode: SearchOverlayMode) {
        when (mode) {
            SearchOverlayMode.PICK_HOME -> {
                app.savedPlaces.home = place
                Toast.makeText(this, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
            }
            SearchOverlayMode.PICK_WORK -> {
                app.savedPlaces.work = place
                Toast.makeText(this, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
            }
            SearchOverlayMode.NAVIGATE -> {
                recentsDirty = true
                val isPinnedHit = SearchCoordinateHelper.isExactCoordPlace(place) ||
                    QatarInwaniClient.isBluePlatePlace(place)
                if (isPinnedHit) {
                    followUser = false
                    updateRecenterPillVisibility()
                    map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                    centerOn(place.point, zoom = if (QatarInwaniClient.isBluePlatePlace(place)) 16.5 else 16.0)
                }
                app.navEngine.previewRouteTo(place)
            }
        }
    }

    private fun showBluePlateDialog() {
        val pal = palette()
        fun makeField(hintRes: Int, maxLen: Int, imeAction: Int): EditText = EditText(this).apply {
            hint = getString(hintRes)
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = imeAction
            filters = arrayOf(InputFilter.LengthFilter(maxLen))
            setSingleLine()
            gravity = Gravity.CENTER
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = roundedDrawable(pal.innerBg, 12f, this@MainActivity, pal.stroke, 1f)
            setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 12f), dp(this@MainActivity, 8f), dp(this@MainActivity, 12f))
        }

        val zoneInput = makeField(R.string.blue_plate_zone, 2, EditorInfo.IME_ACTION_NEXT)
        val streetInput = makeField(R.string.blue_plate_street, 3, EditorInfo.IME_ACTION_NEXT)
        val buildingInput = makeField(R.string.blue_plate_building_opt, 3, EditorInfo.IME_ACTION_SEARCH)

        fun labeledColumn(labelRes: Int, input: EditText): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = getString(labelRes)
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(this@MainActivity, 4f))
            })
            addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(this@MainActivity, 18f), dp(this@MainActivity, 12f), dp(this@MainActivity, 18f), dp(this@MainActivity, 6f))
            addView(labeledColumn(R.string.blue_plate_zone, zoneInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@MainActivity, 8f)
            })
            addView(labeledColumn(R.string.blue_plate_street, streetInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@MainActivity, 8f)
            })
            addView(labeledColumn(R.string.blue_plate_building_opt, buildingInput), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f))
        }

        val dialog = ArabicDialogBuilder(this)
            .setTitle(R.string.blue_plate_dialog_title)
            .setView(row)
            .setPositiveButton(R.string.blue_plate_search_action, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        fun submitBluePlate() {
            val z = SearchCoordinateHelper.normalizeDigitsAndSeparators(zoneInput.text.toString()).trim().toIntOrNull()
            val s = SearchCoordinateHelper.normalizeDigitsAndSeparators(streetInput.text.toString()).trim().toIntOrNull()
            val bRaw = SearchCoordinateHelper.normalizeDigitsAndSeparators(buildingInput.text.toString()).trim()
            val b = if (bRaw.isEmpty()) null else bRaw.toIntOrNull()
            if (z == null || z !in 1..99 || s == null || s !in 1..999 || (bRaw.isNotEmpty() && (b == null || b !in 1..999))) {
                Toast.makeText(this, R.string.blue_plate_invalid_input, Toast.LENGTH_SHORT).show()
                return
            }
            dialog.dismiss()
            hideKeyboard()
            val query = QatarBluePlateQuery(zone = z, street = s, building = b)
            val isArabic = Locale.getDefault().language == "ar"
            searchOverlayProgress.visibility = View.VISIBLE
            lifecycleScope.launch {
                val record = QatarInwaniClient.lookup(query)
                searchOverlayProgress.visibility = View.GONE
                if (record != null) {
                    val formattedPlace = QatarInwaniClient.formatBluePlatePlace(record, isArabic)
                    val capturedMode = searchOverlayMode
                    closeSearchOverlay()
                    handleOverlayPlaceSelectedWithMode(formattedPlace, capturedMode)
                } else {
                    val fallback = query.toFallbackSearchQuery()
                    searchOverlayInput.setText(fallback)
                    searchOverlayInput.setSelection(fallback.length)
                    runOverlaySearch(fallback, showErrorToast = true)
                }
            }
        }

        buildingInput.setOnEditorActionListener { _, actionId, event ->
            val isSubmit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (actionId == EditorInfo.IME_NULL && event?.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER)
            if (isSubmit) {
                submitBluePlate()
                true
            } else {
                false
            }
        }

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
            val accent = if (pal.isDark) pal.gold else pal.emerald
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(accent)
                setOnClickListener { submitBluePlate() }
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
            zoneInput.requestFocus()
            val imm = getSystemService(InputMethodManager::class.java)
            zoneInput.postDelayed({ imm?.showSoftInput(zoneInput, InputMethodManager.SHOW_IMPLICIT) }, 80L)
        }
        dialog.show()
    }

    private fun runSearch(query: String, showErrorToast: Boolean) {
        if (query.isBlank()) return
        val reqSeq = ++searchRequestSeq
        val ctx = buildSearchContext()
        searchProgress.visibility = if (ctx.isOnline) View.VISIBLE else View.GONE
        lifecycleScope.launch {
            val finalUpdate = federatedSearch.search(query, ctx) { partial ->
                if (reqSeq != searchRequestSeq) return@search
                if (partial.results.isNotEmpty()) {
                    showSearchResults(partial.results, showEmptyToast = false)
                }
            }
            if (reqSeq != searchRequestSeq) return@launch
            searchProgress.visibility = View.GONE
            maybeNotifyGooglePlacesError(ctx.googlePlacesApiKey, finalUpdate.googleError)
            if (!ctx.isOnline && finalUpdate.results.isEmpty() && showErrorToast) {
                Toast.makeText(this@MainActivity, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
                return@launch
            }
            showSearchResults(finalUpdate.results, showEmptyToast = showErrorToast)
        }
    }

    private fun runCategorySearch(category: String) {
        if (!isNetworkOnline) {
            Toast.makeText(this, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
            return
        }
        if (app.prefs.tomtomApiKey.isBlank()) {
            Toast.makeText(this, R.string.missing_api_key, Toast.LENGTH_LONG).show()
            return
        }
        searchProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val res = app.navEngine.searchCategory(category)
            searchProgress.visibility = View.GONE
            res.onSuccess { results ->
                showSearchResults(results, showEmptyToast = true)
            }.onFailure {
                Toast.makeText(this@MainActivity, R.string.search_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSearchResults(results: List<PlaceResult>, showEmptyToast: Boolean) {
        searchResultsList.removeAllViews()
        val deduped = SearchCoordinateHelper.deduplicatePlaces(results)
        if (deduped.isEmpty()) {
            searchResultsCard.visibility = View.GONE
            if (showEmptyToast) Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show()
            return
        }
        val pal = palette()
        searchResultsCard.visibility = View.VISIBLE
        val shown = deduped.take(6)
        shown.forEachIndexed { idx, place ->
            val rowCategory = place.category?.takeIf { cat ->
                cat.isNotBlank() &&
                    !place.address.contains(cat, ignoreCase = true) &&
                    !place.name.equals(cat, ignoreCase = true)
            }
            val row = buildPlaceRow(
                place = place,
                isFav = app.savedPlaces.isFavorite(place),
                categoryLabel = rowCategory
            )
            row.setOnClickListener {
                hideKeyboard()
                if (place.needsCoordinatesLookup) {
                    resolvePlaceJob?.cancel()
                    searchProgress.visibility = View.VISIBLE
                    val ctx = buildSearchContext(isTypeahead = false)
                    resolvePlaceJob = lifecycleScope.launch {
                        val resolved = federatedSearch.resolvePlaceDetails(place, ctx)
                        searchProgress.visibility = View.GONE
                        if (resolved != null) {
                            searchResultsCard.visibility = View.GONE
                            recentsDirty = true
                            app.navEngine.previewRouteTo(resolved)
                        } else {
                            Toast.makeText(this@MainActivity, R.string.google_place_resolve_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@setOnClickListener
                }
                searchResultsCard.visibility = View.GONE
                recentsDirty = true
                val isPinnedHit = SearchCoordinateHelper.isExactCoordPlace(place) ||
                    QatarInwaniClient.isBluePlatePlace(place)
                if (isPinnedHit) {
                    followUser = false
                    updateRecenterPillVisibility()
                    map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                    centerOn(place.point, zoom = if (QatarInwaniClient.isBluePlatePlace(place)) 16.5 else 16.0)
                }
                app.navEngine.previewRouteTo(place)
            }
            row.setOnLongClickListener {
                hideKeyboard()
                showPlaceActionSheet(place)
                true
            }
            searchResultsList.addView(row)
            if (idx < shown.lastIndex) {
                searchResultsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun refreshRecents() {
        recentsContainer.removeAllViews()
        populatePlacesPanel(
            container = recentsContainer,
            inOverlay = false,
            onSelectPlace = { place ->
                exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
                followUser = false
                updateRecenterPillVisibility()
                centerOn(place.point, zoom = 15.5)
                map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                showPlaceActionSheet(place)
            },
            onQuickRoute = { place ->
                app.navEngine.previewRouteTo(place)
            }
        )
    }

    private fun populatePlacesPanel(
        container: LinearLayout,
        inOverlay: Boolean,
        onSelectPlace: (PlaceResult) -> Unit,
        onQuickRoute: (PlaceResult) -> Unit
    ) {
        val pal = palette()
        container.addView(buildSegmentedTabBar(pal, inOverlay))

        when (activePlacesTab) {
            PlacesTab.RECENT -> {
                val rawRecents = app.savedPlaces.getRecents()
                val recents = if (inOverlay) {
                    SavedPlacesStore.filterExcludingHomeAndWork(
                        rawRecents,
                        app.savedPlaces.home,
                        app.savedPlaces.work
                    )
                } else {
                    rawRecents
                }
                if (recents.isEmpty()) {
                    container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_pin, R.string.no_recent_places))
                    return
                }
                if (!inOverlay) {
                    val clearRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        setPadding(dp(this@MainActivity, 6f), dp(this@MainActivity, 2f), dp(this@MainActivity, 4f), dp(this@MainActivity, 2f))
                        addView(TextView(this@MainActivity).apply {
                            text = getString(R.string.clear_history_short)
                            setTextColor(pal.textSecondary)
                            textSize = 12f
                            setTypeface(typeface, Typeface.BOLD)
                            setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 4f), dp(this@MainActivity, 8f), dp(this@MainActivity, 4f))
                            attachSahlPressSpring()
                            setOnClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                confirmAndClearHistory()
                            }
                        })
                    }
                    container.addView(clearRow)
                }
                recents.forEachIndexed { idx, place ->
                    val saved = app.savedPlaces.findFavorite(place)
                    val displayPlace = saved ?: place
                    val row = buildPlaceRow(
                        place = displayPlace,
                        isFav = saved != null,
                        onQuickRoute = { onQuickRoute(displayPlace) },
                        onRemove = {
                            app.savedPlaces.removeRecent(place)
                            refreshRecents()
                            if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                            Snackbar.make(rootContainer, R.string.qol_recent_removed, Snackbar.LENGTH_LONG)
                                .setAction(R.string.qol_undo) {
                                    app.savedPlaces.addRecent(place)
                                    refreshRecents()
                                    if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                                }
                                .apply { if (!inOverlay) snackbarAnchor()?.let { anchor -> setAnchorView(anchor) } }
                                .show()
                        },
                        timestampLabel = formatRelativeTimestamp(place.lastVisitedAt),
                        onSaveToggle = {
                            showSaveEditPlaceSheet(displayPlace) {
                                refreshRecents()
                                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                            }
                        }
                    )
                    row.setOnClickListener { onSelectPlace(displayPlace) }
                    row.setOnLongClickListener { showPlaceActionSheet(displayPlace); true }
                    container.addView(row)
                    if (idx < recents.lastIndex) {
                        container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                    }
                }
            }

            PlacesTab.FAVORITES -> {
                if (!inOverlay) {
                    container.addView(buildHomeWorkPinnedRow(pal, onSelectPlace))
                }
                val rawFavorites = app.savedPlaces.getFavorites()
                val baseFavorites = if (inOverlay) {
                    SavedPlacesStore.filterExcludingHomeAndWork(
                        rawFavorites,
                        app.savedPlaces.home,
                        app.savedPlaces.work
                    )
                } else {
                    rawFavorites
                }
                val customCategoryCounts = linkedMapOf<String, Int>().apply {
                    val canonical = linkedMapOf<String, String>()
                    val byLower = linkedMapOf<String, Int>()
                    baseFavorites.forEach { fav ->
                        val cat = fav.effectiveFavoriteCategory
                        if (cat.isNotEmpty()) {
                            val key = cat.lowercase(Locale.ROOT)
                            canonical.putIfAbsent(key, cat)
                            byLower[key] = (byLower[key] ?: 0) + 1
                        }
                    }
                    canonical.entries
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
                        .forEach { (k, label) -> put(label, byLower[k] ?: 0) }
                }
                val activeCustomFilter = selectedFavoriteCategoryFilter
                if (activeCustomFilter != null &&
                    customCategoryCounts.keys.none { it.equals(activeCustomFilter, ignoreCase = true) }
                ) {
                    selectedFavoriteCategoryFilter = null
                }
                if (customCategoryCounts.isNotEmpty()) {
                    container.addView(
                        buildCustomFavoriteCategoryStrip(
                            pal = pal,
                            inOverlay = inOverlay,
                            categoryCounts = customCategoryCounts,
                            totalCount = baseFavorites.size
                        )
                    )
                }
                val favorites = selectedFavoriteCategoryFilter?.let { filter ->
                    baseFavorites.filter { it.effectiveFavoriteCategory.equals(filter, ignoreCase = true) }
                } ?: baseFavorites
                if (favorites.isEmpty()) {
                    val emptyMsg = if (selectedFavoriteCategoryFilter != null) {
                        R.string.fav_category_empty_filter
                    } else {
                        R.string.no_favorites_yet
                    }
                    container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_star, emptyMsg))
                    return
                }
                favorites.forEachIndexed { idx, place ->
                    val displayCategory = place.effectiveFavoriteCategory.ifBlank {
                        getString(placeCategoryLabelRes(place.savedCategory))
                    }
                    val row = buildPlaceRow(
                        place = place,
                        isFav = true,
                        onQuickRoute = { onQuickRoute(place) },
                        categoryIconRes = placeCategoryIconRes(place.savedCategory),
                        categoryLabel = displayCategory,
                        onEdit = {
                            showSaveEditPlaceSheet(place) {
                                refreshRecents()
                                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                            }
                        }
                    )
                    row.setOnClickListener { onSelectPlace(place) }
                    row.setOnLongClickListener { showPlaceActionSheet(place); true }
                    container.addView(row)
                    if (idx < favorites.lastIndex) {
                        container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                    }
                }
            }

            PlacesTab.CATEGORIES -> {
                container.addView(buildCategoryFilterStrip(pal, inOverlay))
                val rawFiltered = app.savedPlaces.getFavoritesByCategory(selectedCategoryFilter)
                val filtered = if (inOverlay) {
                    SavedPlacesStore.filterExcludingHomeAndWork(
                        rawFiltered,
                        app.savedPlaces.home,
                        app.savedPlaces.work
                    )
                } else {
                    rawFiltered
                }
                if (filtered.isEmpty()) {
                    container.addView(buildPlacesEmptyCard(pal, R.drawable.ic_pin, R.string.no_category_places))
                    return
                }
                filtered.forEachIndexed { idx, place ->
                    val displayCategory = place.effectiveFavoriteCategory.ifBlank {
                        getString(placeCategoryLabelRes(place.savedCategory))
                    }
                    val row = buildPlaceRow(
                        place = place,
                        isFav = true,
                        onQuickRoute = { onQuickRoute(place) },
                        categoryIconRes = placeCategoryIconRes(place.savedCategory),
                        categoryLabel = displayCategory,
                        onEdit = {
                            showSaveEditPlaceSheet(place) {
                                refreshRecents()
                                if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                            }
                        }
                    )
                    row.setOnClickListener { onSelectPlace(place) }
                    row.setOnLongClickListener { showPlaceActionSheet(place); true }
                    container.addView(row)
                    if (idx < filtered.lastIndex) {
                        container.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
                    }
                }
            }
        }
    }

    private fun buildSegmentedTabBar(pal: SahlUiPalette, inOverlay: Boolean): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0xFF1E2925.toInt() else 0xFFF9F7F2.toInt(),
                radiusDp = 16f,
                context = this@MainActivity,
                strokeColor = pal.hairline,
                strokeDp = 1f
            )
            val pad = dp(this@MainActivity, 4f)
            setPadding(pad, pad, pad, pad)
        }
        val tabs = listOf(
            PlacesTab.RECENT to R.string.tab_recent,
            PlacesTab.FAVORITES to R.string.tab_favorites,
            PlacesTab.CATEGORIES to R.string.tab_categories
        )
        tabs.forEach { (tab, labelRes) ->
            val selected = activePlacesTab == tab
            val tabView = TextView(this).apply {
                text = getString(labelRes)
                gravity = Gravity.CENTER
                textSize = 12.5f
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(
                    if (selected) 0xFFFFFFFF.toInt() else pal.textSecondary
                )
                background = if (selected) {
                    roundedDrawable(
                        fillColor = if (pal.isDark) 0xFF1E8A70.toInt() else 0xFF0B5D4B.toInt(),
                        radiusDp = 12f,
                        context = this@MainActivity
                    )
                } else {
                    null
                }
                setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 8f), dp(this@MainActivity, 8f), dp(this@MainActivity, 8f))
                attachSahlPressSpring()
                setOnClickListener {
                    if (activePlacesTab != tab) {
                        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        activePlacesTab = tab
                        TransitionManager.beginDelayedTransition(
                            recentsContainer,
                            AutoTransition().apply { duration = 180L }
                        )
                        refreshRecents()
                        if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                            TransitionManager.beginDelayedTransition(
                                searchOverlayRecentsList,
                                AutoTransition().apply { duration = 180L }
                            )
                            refreshOverlayRecents()
                        }
                    }
                }
            }
            bar.addView(tabView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(this@MainActivity, 4f)
                bottomMargin = dp(this@MainActivity, 8f)
            })
        }
    }

    private fun buildHomeWorkPinnedRow(
        pal: SahlUiPalette,
        onSelectPlace: (PlaceResult) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun pinnedCard(isHome: Boolean, place: PlaceResult?): View {
            val label = getString(if (isHome) R.string.chip_home else R.string.chip_work)
            val subtitle = place?.displayTitle ?: getString(if (isHome) R.string.set_home_prompt else R.string.set_work_prompt)
            val iconRes = if (isHome) R.drawable.ic_home else R.drawable.ic_work
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0xFF1E2925.toInt() else pal.innerBg,
                    radiusDp = 14f,
                    context = this@MainActivity,
                    strokeColor = if (place != null) 0x33E2C25B else pal.hairline,
                    strokeDp = 1f
                )
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 10f), dp(this@MainActivity, 10f), dp(this@MainActivity, 10f))
                attachSahlPressSpring()
                addView(
                    SahlDesignComponents.createIconBadge(
                        context = this@MainActivity,
                        pal = pal,
                        iconRes = iconRes,
                        sizeDp = 34f,
                        iconPadDp = 7.5f
                    ),
                    LinearLayout.LayoutParams(dp(this@MainActivity, 34f), dp(this@MainActivity, 34f)).apply {
                        marginEnd = dp(this@MainActivity, 10f)
                    }
                )
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = label
                        setTextColor(pal.textPrimary)
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = subtitle
                        setTextColor(pal.textSecondary)
                        textSize = 11.5f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener {
                    if (place != null) onSelectPlace(place)
                    else openSearchOverlay(if (isHome) SearchOverlayMode.PICK_HOME else SearchOverlayMode.PICK_WORK)
                }
                setOnLongClickListener {
                    openSearchOverlay(if (isHome) SearchOverlayMode.PICK_HOME else SearchOverlayMode.PICK_WORK)
                    true
                }
            }
        }
        row.addView(pinnedCard(true, app.savedPlaces.home), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@MainActivity, 6f)
        })
        row.addView(pinnedCard(false, app.savedPlaces.work), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(this@MainActivity, 6f)
        })
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(this@MainActivity, 8f)
            })
        }
    }

    private fun buildCustomFavoriteCategoryStrip(
        pal: SahlUiPalette,
        inOverlay: Boolean,
        categoryCounts: Map<String, Int>,
        totalCount: Int
    ): View {
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 8f))
        }
        fun addFilterChip(categoryValue: String?, label: String, count: Int) {
            val selected = if (categoryValue == null) {
                selectedFavoriteCategoryFilter == null
            } else {
                selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true
            }
            val fg = when {
                selected && pal.isDark -> 0xFF091E18.toInt()
                selected -> 0xFFFFFFFF.toInt()
                else -> pal.textPrimary
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = when {
                        selected && pal.isDark -> 0xFFE5BC54.toInt()
                        selected -> 0xFF0B5D4B.toInt()
                        pal.isDark -> 0xFF0E2A22.toInt()
                        else -> pal.innerBg
                    },
                    radiusDp = 16f,
                    context = this@MainActivity,
                    strokeColor = if (selected) 0x00000000 else pal.hairline,
                    strokeDp = 1f
                )
                setPadding(
                    dp(this@MainActivity, 11f),
                    dp(this@MainActivity, 6f),
                    dp(this@MainActivity, 11f),
                    dp(this@MainActivity, 6f)
                )
                attachSahlPressSpring()
                addView(TextView(this@MainActivity).apply {
                    text = "$label ($count)"
                    setTextColor(fg)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selectedFavoriteCategoryFilter = categoryValue
                    refreshRecents()
                    if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                        refreshOverlayRecents()
                    }
                }
                if (categoryValue != null) {
                    setOnLongClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        val options = arrayOf(
                            getString(R.string.saved_list_rename),
                            getString(R.string.saved_list_delete)
                        )
                        ArabicDialogBuilder(this@MainActivity)
                            .setTitle(categoryValue)
                            .setItems(options) { _, which ->
                                if (which == 0) {
                                    val input = EditText(this@MainActivity).apply {
                                        setText(categoryValue)
                                        setSelection(categoryValue.length)
                                        setTextColor(pal.textPrimary)
                                        setSingleLine()
                                    }
                                    ArabicDialogBuilder(this@MainActivity)
                                        .setTitle(R.string.saved_list_rename)
                                        .setView(input)
                                        .setPositiveButton(android.R.string.ok) { _, _ ->
                                            val newName = input.text.toString().trim()
                                            if (newName.isNotBlank() && !newName.equals(categoryValue, ignoreCase = true)) {
                                                app.savedPlaces.renameFavoriteCategory(categoryValue, newName)
                                                if (selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true) {
                                                    selectedFavoriteCategoryFilter = newName
                                                }
                                                refreshRecents()
                                                if (inOverlay || searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                                            }
                                        }
                                        .setNegativeButton(R.string.cancel, null)
                                        .show()
                                } else {
                                    ArabicDialogBuilder(this@MainActivity)
                                        .setTitle(R.string.saved_list_delete)
                                        .setMessage(getString(R.string.saved_list_delete_confirm, categoryValue))
                                        .setPositiveButton(R.string.offline_delete) { _, _ ->
                                            app.savedPlaces.deleteFavoriteCategory(categoryValue, deletePlaces = false)
                                            if (selectedFavoriteCategoryFilter?.equals(categoryValue, ignoreCase = true) == true) {
                                                selectedFavoriteCategoryFilter = null
                                            }
                                            refreshRecents()
                                            if (inOverlay || searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                                        }
                                        .setNegativeButton(R.string.cancel, null)
                                        .show()
                                }
                            }
                            .show()
                        true
                    }
                }
            }
            strip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@MainActivity, 6f)
            })
        }

        addFilterChip(null, getString(R.string.cat_all), totalCount)
        categoryCounts.forEach { (catName, count) ->
            addFilterChip(catName, catName, count)
        }
        scroll.addView(strip)
        return scroll
    }

    private fun buildCategoryFilterStrip(pal: SahlUiPalette, inOverlay: Boolean): View {
        val counts = app.savedPlaces.countByCategory()
        val total = counts.values.sum()
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 8f))
        }
        fun addChip(category: PlaceCategory?, label: String, count: Int, iconRes: Int?) {
            val selected = selectedCategoryFilter == category
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    fillColor = when {
                        selected && pal.isDark -> 0xFFE5BC54.toInt()
                        selected -> 0xFF0B5D4B.toInt()
                        pal.isDark -> 0xFF0E2A22.toInt()
                        else -> pal.innerBg
                    },
                    radiusDp = 18f,
                    context = this@MainActivity,
                    strokeColor = if (selected) 0x00000000 else pal.hairline,
                    strokeDp = 1f
                )
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 7f), dp(this@MainActivity, 10f), dp(this@MainActivity, 7f))
                attachSahlPressSpring()
                val fg = when {
                    selected && pal.isDark -> 0xFF091E18.toInt()
                    selected -> 0xFFFFFFFF.toInt()
                    else -> pal.textPrimary
                }
                if (iconRes != null) {
                    addView(ImageView(this@MainActivity).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(fg)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }, LinearLayout.LayoutParams(dp(this@MainActivity, 14f), dp(this@MainActivity, 14f)).apply {
                        marginEnd = dp(this@MainActivity, 5f)
                    })
                }
                addView(TextView(this@MainActivity).apply {
                    text = "$label ($count)"
                    setTextColor(fg)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selectedCategoryFilter = category
                    refreshRecents()
                    if (inOverlay || searchOverlay.visibility == View.VISIBLE) {
                        refreshOverlayRecents()
                    }
                }
            }
            strip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@MainActivity, 6f)
            })
        }
        addChip(null, getString(R.string.cat_all), total, null)
        PlaceCategory.entries.forEach { cat ->
            addChip(cat, getString(placeCategoryLabelRes(cat)), counts[cat] ?: 0, placeCategoryIconRes(cat))
        }
        scroll.addView(strip)
        return scroll
    }

    private fun buildPlacesEmptyCard(pal: SahlUiPalette, iconRes: Int, messageRes: Int): View {
        val ctx = this
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(pal.innerBg, 18f, ctx, pal.hairline, 1f)
            setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f))
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (pal.isDark) pal.gold else pal.emerald)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = roundedDrawable(
                    if (pal.isDark) 0x26D4A359 else 0x140E4D3B, 22f, ctx, pal.hairline, 1f
                )
                val p = dp(ctx, 11f)
                setPadding(p, p, p, p)
            }, LinearLayout.LayoutParams(dp(ctx, 44f), dp(ctx, 44f)).apply { marginEnd = dp(ctx, 14f) })
            addView(TextView(ctx).apply {
                text = getString(messageRes)
                setTextColor(pal.textSecondary)
                textSize = 13.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun formatRelativeTimestamp(millis: Long): String? {
        if (millis <= 0L) return null
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val sameYear = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR)
        val dayDiff = now.get(java.util.Calendar.DAY_OF_YEAR) - then.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> getString(R.string.time_today)
            sameYear && dayDiff == 1 -> getString(R.string.time_yesterday)
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(millis))
        }
    }

    /**
     * Sleek Sahl Bottom Sheet to save or edit a Favorite place with custom nickname,
     * custom list/category picker (existing categories or inline new category input),
     * category icon chips, and optional note. Never uses AlertDialog.
     */
    private fun showSaveEditPlaceSheet(place: PlaceResult, onSaved: (() -> Unit)? = null) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val existing = app.savedPlaces.findFavorite(place)
        val initial = existing ?: place
        var pickedCategory = initial.savedCategory
        var pickedCustomCategory = initial.effectiveFavoriteCategory
        var creatingNewCategory = false

        val existingCustomCategories = linkedSetOf<String>().apply {
            addAll(app.savedPlaces.getCustomCategories())
            if (pickedCustomCategory.isNotEmpty() && none { it.equals(pickedCustomCategory, ignoreCase = true) }) {
                add(pickedCustomCategory)
            }
        }.toList()

        val nameInput = EditText(this).apply {
            setText(initial.customName ?: "")
            hint = getString(R.string.custom_name_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            textSize = 14.5f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            background = roundedDrawable(pal.innerBg, 12f, this@MainActivity, pal.hairline, 1f)
            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 11f), dp(this@MainActivity, 12f), dp(this@MainActivity, 11f))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }

        val newCategoryInput = EditText(this).apply {
            hint = getString(R.string.fav_category_new_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            textSize = 14f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            background = roundedDrawable(pal.innerBg, 12f, this@MainActivity, pal.hairline, 1f)
            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 10f), dp(this@MainActivity, 12f), dp(this@MainActivity, 10f))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            visibility = View.GONE
        }

        val noteInput = EditText(this).apply {
            setText(initial.note ?: "")
            hint = getString(R.string.note_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            textSize = 14f
            maxLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = roundedDrawable(pal.innerBg, 12f, this@MainActivity, pal.hairline, 1f)
            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 10f), dp(this@MainActivity, 12f), dp(this@MainActivity, 10f))
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }

        val customCategoryStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 6f))
        }

        fun renderCustomCategoryChips() {
            customCategoryStrip.removeAllViews()
            fun addCustomChip(label: String, selected: Boolean, onTap: () -> Unit) {
                val fg = when {
                    selected && pal.isDark -> 0xFF091E18.toInt()
                    selected -> 0xFFFFFFFF.toInt()
                    else -> pal.textPrimary
                }
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedDrawable(
                        fillColor = when {
                            selected && pal.isDark -> 0xFFE5BC54.toInt()
                            selected -> 0xFF0B5D4B.toInt()
                            pal.isDark -> 0xFF0E2A22.toInt()
                            else -> pal.innerBg
                        },
                        radiusDp = 16f,
                        context = this@MainActivity,
                        strokeColor = if (selected) 0x00000000 else pal.hairline,
                        strokeDp = 1f
                    )
                    setPadding(dp(this@MainActivity, 11f), dp(this@MainActivity, 7f), dp(this@MainActivity, 11f), dp(this@MainActivity, 7f))
                    attachSahlPressSpring()
                    addView(TextView(this@MainActivity).apply {
                        text = label
                        setTextColor(fg)
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                    })
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onTap()
                    }
                }
                customCategoryStrip.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(this@MainActivity, 6f)
                })
            }

            addCustomChip(
                label = getString(R.string.fav_category_general),
                selected = !creatingNewCategory && pickedCustomCategory.isEmpty()
            ) {
                creatingNewCategory = false
                pickedCustomCategory = ""
                newCategoryInput.visibility = View.GONE
                renderCustomCategoryChips()
            }

            existingCustomCategories.forEach { catName ->
                addCustomChip(
                    label = catName,
                    selected = !creatingNewCategory && pickedCustomCategory.equals(catName, ignoreCase = true)
                ) {
                    creatingNewCategory = false
                    pickedCustomCategory = catName
                    newCategoryInput.visibility = View.GONE
                    renderCustomCategoryChips()
                }
            }

            addCustomChip(
                label = getString(R.string.fav_category_new),
                selected = creatingNewCategory
            ) {
                creatingNewCategory = true
                newCategoryInput.visibility = View.VISIBLE
                newCategoryInput.requestFocus()
                renderCustomCategoryChips()
            }
        }
        renderCustomCategoryChips()

        val categoryStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 6f))
        }

        fun renderCategoryChips() {
            categoryStrip.removeAllViews()
            PlaceCategory.entries.forEach { cat ->
                val selected = pickedCategory == cat
                val fg = when {
                    selected && pal.isDark -> 0xFF091E18.toInt()
                    selected -> 0xFFFFFFFF.toInt()
                    else -> pal.textPrimary
                }
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedDrawable(
                        fillColor = when {
                            selected && pal.isDark -> 0xFFE5BC54.toInt()
                            selected -> 0xFF0B5D4B.toInt()
                            pal.isDark -> 0xFF0E2A22.toInt()
                            else -> pal.innerBg
                        },
                        radiusDp = 16f,
                        context = this@MainActivity,
                        strokeColor = if (selected) 0x00000000 else pal.hairline,
                        strokeDp = 1f
                    )
                    setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f))
                    attachSahlPressSpring()
                    addView(ImageView(this@MainActivity).apply {
                        setImageResource(placeCategoryIconRes(cat))
                        imageTintList = ColorStateList.valueOf(fg)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }, LinearLayout.LayoutParams(dp(this@MainActivity, 15f), dp(this@MainActivity, 15f)).apply {
                        marginEnd = dp(this@MainActivity, 5f)
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = getString(placeCategoryLabelRes(cat))
                        setTextColor(fg)
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        maxLines = 1
                    })
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        pickedCategory = cat
                        renderCategoryChips()
                    }
                }
                categoryStrip.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(this@MainActivity, 6f)
                })
            }
        }
        renderCategoryChips()

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = getString(if (existing != null) R.string.edit_place_title else R.string.save_place_title)
                setTextColor(if (pal.isDark) 0xFFE5BC54.toInt() else 0xFF0B5D4B.toInt())
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
        }
        val formContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = place.name
                setTextColor(pal.textSecondary)
                textSize = 12.5f
                maxLines = 2
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 12f))
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.custom_name_label)
                setTextColor(pal.textPrimary)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 4f))
            })
            addView(nameInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@MainActivity, 12f)
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.car_lists_title)
                setTextColor(pal.textPrimary)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 4f))
            })
            addView(android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(customCategoryStrip)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@MainActivity, 8f)
            })
            addView(newCategoryInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@MainActivity, 12f)
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.category_label)
                setTextColor(pal.textPrimary)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 4f))
            })
            addView(android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(categoryStrip)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@MainActivity, 12f)
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.note_label)
                setTextColor(pal.textPrimary)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 4f))
            })
            addView(noteInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(this@MainActivity, 16f)
            })
            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_save)
                setBackgroundColor(if (pal.isDark) 0xFFE5BC54.toInt() else 0xFF0B5D4B.toInt())
                setTextColor(if (pal.isDark) 0xFF091E18.toInt() else 0xFFFFFFFF.toInt())
                cornerRadius = dp(this@MainActivity, 14f)
                minHeight = dp(this@MainActivity, 48f)
                attachSahlPressSpring()
                setOnClickListener {
                    val resolvedFavoriteCategory = if (creatingNewCategory) {
                        newCategoryInput.text?.toString()?.trim().orEmpty()
                    } else {
                        pickedCustomCategory.trim()
                    }
                    app.savedPlaces.saveOrUpdateFavorite(
                        place = initial,
                        customName = nameInput.text?.toString(),
                        category = pickedCategory,
                        note = noteInput.text?.toString(),
                        favoriteCategory = resolvedFavoriteCategory
                    )
                    Toast.makeText(this@MainActivity, R.string.saved_to_favorites, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                    onSaved?.invoke()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (existing != null) {
                addView(MaterialButton(this@MainActivity).apply {
                    text = getString(R.string.action_delete)
                    setBackgroundColor(pal.innerBg)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
                    strokeColor = ColorStateList.valueOf(pal.hairline)
                    strokeWidth = dp(this@MainActivity, 1f)
                    cornerRadius = dp(this@MainActivity, 14f)
                    minHeight = dp(this@MainActivity, 44f)
                    attachSahlPressSpring()
                    setOnClickListener {
                        app.savedPlaces.removeFavorite(existing)
                        Toast.makeText(this@MainActivity, R.string.removed_from_favorites, Toast.LENGTH_SHORT).show()
                        sheet.dismiss()
                        onSaved?.invoke()
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(this@MainActivity, 8f)
                })
            }
        }
        val scrollWrapper = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(formContent)
        }
        root.addView(scrollWrapper, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        sheet.setContentView(root)
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.window?.let { com.aly.typography.ArabicFonts.watch(it) }
        sheet.show()
    }

    private fun buildPlaceRow(
        place: PlaceResult,
        isFav: Boolean,
        onQuickRoute: (() -> Unit)? = null,
        onRemove: (() -> Unit)? = null,
        timestampLabel: String? = null,
        categoryIconRes: Int? = null,
        categoryLabel: String? = null,
        onSaveToggle: (() -> Unit)? = null,
        onEdit: (() -> Unit)? = null
    ): View {
        val distMeters = if (place.needsCoordinatesLookup) {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
        } else {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
                ?: GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        }
        return buildPlaceRow(
            context = this,
            palette = palette(),
            place = place,
            distanceMeters = distMeters,
            isFav = isFav,
            onQuickRoute = onQuickRoute,
            onRemove = onRemove,
            timestampLabel = timestampLabel,
            categoryIconRes = categoryIconRes,
            categoryLabel = categoryLabel,
            onSaveToggle = onSaveToggle,
            onEdit = onEdit
        )
    }

    /**
     * Quick on-map Layers & Theme Sheet (Auto / Doha Dusk / Daylight Cream + Traffic + Route Avoids).
     */
    private data class TappedPoi(
        val name: String,
        val category: String?,
        val point: GeoPoint
    )

    private fun extractTappedPoi(
        features: List<org.maplibre.geojson.Feature>,
        fallbackPoint: GeoPoint,
        preferArabic: Boolean
    ): TappedPoi? {
        for (feature in features) {
            val geom = feature.geometry()
            // Ignore non-point background polygons/lines when detecting POI symbols
            if (geom != null && geom.type() != "Point" && geom.type() != "MultiPoint") continue

            val props = feature.properties() ?: continue
            // Skip Sahl's internal overlay features
            if (props.has("routeIndex") || props.has("cameraType")) continue

            val nameAr = readPropString(props, "name:ar")
            val nameEn = readPropString(props, "name:en")
            val nameRaw = readPropString(props, "name")
            val chosenName = if (preferArabic) {
                nameAr ?: nameRaw ?: nameEn
            } else {
                nameEn ?: nameRaw ?: nameAr
            } ?: continue

            val rawCategory = readPropString(props, "subclass")
                ?: readPropString(props, "category")
                ?: readPropString(props, "amenity")
                ?: readPropString(props, "shop")
                ?: readPropString(props, "tourism")
                ?: readPropString(props, "poi_class")
                ?: readPropString(props, "class")

            // Require at least a POI-like category tag so bare city/neighborhood labels aren't treated as POIs
            val catLower = rawCategory?.lowercase(Locale.ROOT).orEmpty()
            val isPlaceLabelOnly = catLower in setOf(
                "city", "town", "village", "suburb", "neighbourhood", "neighborhood",
                "hamlet", "country", "state", "region", "continent", "ocean", "sea"
            )
            if (isPlaceLabelOnly || rawCategory == null) continue

            val pt = if (geom is org.maplibre.geojson.Point) {
                GeoPoint(geom.latitude(), geom.longitude())
            } else {
                fallbackPoint
            }
            val prettyCategory = rawCategory
                .replace('_', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

            return TappedPoi(name = chosenName, category = prettyCategory, point = pt)
        }
        return null
    }

    private fun readPropString(props: com.google.gson.JsonObject, key: String): String? {
        if (!props.has(key)) return null
        val el = props.get(key)
        if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
        return el.asString.trim().takeIf { it.isNotEmpty() }
    }

    private fun showTappedPoiDetailsSheet(poi: TappedPoi, preferArabic: Boolean) {
        val st = app.navEngine.state.value
        val distMeters = GeoMath.distanceMeters(st.displayLocation, poi.point).toInt()
        val initialPlace = PlaceResult(
            id = "poi:${String.format(Locale.US, "%.5f,%.5f", poi.point.lat, poi.point.lon)}",
            name = poi.name,
            address = String.format(Locale.US, "%.5f, %.5f", poi.point.lat, poi.point.lon),
            point = poi.point,
            category = poi.category
        )
        var fetchJob: kotlinx.coroutines.Job? = null
        lateinit var sheet: PlaceDetailsSheet
        sheet = PlaceDetailsSheet(
            context = this,
            initialName = poi.name,
            initialCategory = poi.category,
            initialDistanceMeters = distMeters,
            initialLat = poi.point.lat,
            initialLon = poi.point.lon,
            isSavedInitially = app.savedPlaces.isFavorite(initialPlace),
            onDirections = { place ->
                app.navEngine.previewRouteTo(place)
            },
            onSave = { place ->
                showSaveEditPlaceSheet(place) {
                    sheet.setSavedState(app.savedPlaces.isFavorite(place))
                    refreshRecents()
                    if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                }
            },
            onDismissCallback = {
                fetchJob?.cancel()
                map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
            }
        )
        sheet.show()

        fetchJob = lifecycleScope.launch {
            val details = app.placeDetailsRepository.fetchDetails(
                poiName = poi.name,
                lat = poi.point.lat,
                lon = poi.point.lon,
                categoryHint = poi.category,
                languageCode = if (preferArabic) "ar" else "en",
                googleApiKey = app.prefs.googlePlacesApiKey,
                isSimulating = app.navEngine.state.value.isSimulating
            )
            if (sheet.isShowing()) {
                sheet.updateDetails(details)
                sheet.setSavedState(app.savedPlaces.isFavorite(details.toPlaceResult()))
            }
        }
    }

    /**
     * Sahl-styled BottomSheetDialog for dropped pins & long-pressed places:
     * 4 primary actions (Directions, Save/Unsave, Share Location, Park Here) + Save as Home/Work.
     */
    private fun showPlaceActionSheet(place: PlaceResult) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val distMeters = if (place.needsCoordinatesLookup) {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
        } else {
            place.distanceMeters?.toInt()?.takeIf { it >= 0 }
                ?: GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        }
        val isFav = app.savedPlaces.isFavorite(place)

        var bluePlateBadgeRow: LinearLayout? = null
        var bluePlateBadgeText: TextView? = null

        val root = createSheetRoot(this, pal).apply {
            addView(
                SahlDesignComponents.createSheetHeader(
                    context = this@MainActivity,
                    pal = pal,
                    iconRes = R.drawable.ic_pin,
                    title = place.displayTitle,
                    subtitle = run {
                        val distStr = distMeters?.let { Formatters.formatDistance(this@MainActivity, it) }.orEmpty()
                        val showAddr = place.address.isNotBlank() &&
                            !place.address.trim().equals(place.name.trim(), ignoreCase = true)
                        when {
                            distStr.isNotEmpty() && showAddr -> "$distStr · ${place.address}"
                            showAddr -> place.address
                            else -> distStr
                        }
                    }.ifBlank { null }
                )
            )

            val openStatus = OpeningHoursFormatter.status(place.openingHours, System.currentTimeMillis())
            if (openStatus != OpenStatus.Unknown) {
                val timeFmt = android.text.format.DateFormat.getTimeFormat(this@MainActivity)
                val (statusText, statusColor) = when (openStatus) {
                    is OpenStatus.Open24H -> getString(R.string.place_open_24h) to
                        if (pal.isDark) ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_green) else pal.emerald
                    is OpenStatus.OpenClosesAt -> getString(
                        R.string.place_open_closes_fmt,
                        timeFmt.format(Date(openStatus.closesAtMillis))
                    ) to if (pal.isDark) ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_green) else pal.emerald
                    is OpenStatus.ClosedOpensAt -> getString(
                        R.string.place_closed_opens_fmt,
                        timeFmt.format(Date(openStatus.opensAtMillis))
                    ) to ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red)
                    OpenStatus.Unknown -> "" to pal.textSecondary
                }
                addView(TextView(this@MainActivity).apply {
                    text = statusText
                    setTextColor(statusColor)
                    textSize = 12.5f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, 0, 0, dp(this@MainActivity, 8f))
                })
            }

            val badgeText = TextView(this@MainActivity).apply {
                setTextColor(textDark)
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            bluePlateBadgeText = badgeText
            val badgeRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                background = roundedDrawable(0xFF1D4ED8.toInt(), 12f, this@MainActivity, 0xFF60A5FA.toInt(), 1f)
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 6f), dp(this@MainActivity, 12f), dp(this@MainActivity, 6f))
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_blue_plate)
                    imageTintList = ColorStateList.valueOf(textDark)
                }, LinearLayout.LayoutParams(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f)).apply {
                    marginEnd = dp(this@MainActivity, 8f)
                })
                addView(badgeText)
            }
            bluePlateBadgeRow = badgeRow
            addView(badgeRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(this@MainActivity, 12f)
            })

            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_directions)
                setIconResource(R.drawable.ic_nav_arrow)
                iconTint = ColorStateList.valueOf(pal.gold)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@MainActivity, 14f)
                minHeight = dp(this@MainActivity, 48f)
                attachSahlPressSpring()
                setOnClickListener {
                    sheet.dismiss()
                    app.navEngine.previewRouteTo(place)
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 6f))
            }
            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(if (isFav) R.string.action_edit else R.string.action_save_favorite)
                setBackgroundColor(pal.innerBg)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                attachSahlPressSpring()
                setOnClickListener {
                    sheet.dismiss()
                    showSaveEditPlaceSheet(place) {
                        refreshRecents()
                        if (searchOverlay.visibility == View.VISIBLE) refreshOverlayRecents()
                    }
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 6f) })

            row.addView(sahlOutlinedButton(getString(R.string.action_share), pal) {
                val coords = String.format(Locale.US, "%.6f,%.6f", place.point.lat, place.point.lon)
                val shareText = "${place.name}\ngeo:$coords\nhttps://maps.google.com/?q=$coords"
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }, place.name))
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 6f) })

            row.addView(sahlOutlinedButton(getString(R.string.action_park_here), pal) {
                app.savedPlaces.parkedCar = ParkedCar(
                    point = place.point,
                    savedAtMillis = System.currentTimeMillis(),
                    address = place.address.ifBlank { place.name }
                )
                refreshParkingChip()
                Toast.makeText(this@MainActivity, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(row)

            val hwRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 2f), 0, 0)
            }
            hwRow.addView(sahlOutlinedButton(getString(R.string.chip_home), pal) {
                app.savedPlaces.home = place
                Toast.makeText(this@MainActivity, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 8f) })

            hwRow.addView(sahlOutlinedButton(getString(R.string.chip_work), pal) {
                app.savedPlaces.work = place
                Toast.makeText(this@MainActivity, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(hwRow)

            val infoRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 6f), 0, 0)
            }
            val phone = place.phone?.takeIf { it.isNotBlank() }
            if (phone != null) {
                infoRow.addView(sahlOutlinedButton(getString(R.string.action_call), pal) {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    }
                    sheet.dismiss()
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(this@MainActivity, 6f)
                })
            }
            val website = place.website?.takeIf { it.isNotBlank() }
            if (website != null) {
                infoRow.addView(sahlOutlinedButton(getString(R.string.action_website), pal) {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(website)))
                    }
                    sheet.dismiss()
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(this@MainActivity, 6f)
                })
            }
            infoRow.addView(sahlOutlinedButton(getString(R.string.action_copy_coords), pal) {
                val coords = String.format(Locale.US, "%.6f, %.6f", place.point.lat, place.point.lon)
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(place.name, coords))
                Toast.makeText(this@MainActivity, R.string.coords_copied_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(infoRow)
        }

        val reverseBluePlateJob = if (
            isNetworkOnline &&
            QatarInwaniClient.isInsideQatar(place.point.lat, place.point.lon) &&
            !QatarInwaniClient.isBluePlatePlace(place)
        ) {
            lifecycleScope.launch {
                val record = QatarInwaniClient.reverseLookup(place.point.lat, place.point.lon) ?: return@launch
                if (!sheet.isShowing) return@launch
                val isArabic = Locale.getDefault().language == "ar"
                bluePlateBadgeText?.text = QatarInwaniClient.formatCompactLabel(record, isArabic)
                bluePlateBadgeRow?.visibility = View.VISIBLE
            }
        } else {
            null
        }

        sheet.setOnDismissListener {
            reverseBluePlateJob?.cancel()
            map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
        }
        com.aly.typography.ArabicFonts.watchRoot(root)
        sheet.setContentView(root)
        sheet.show()
    }

    private fun showNavAvatarPickerSheet() {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val root = createSheetRoot(this, pal)
        root.addView(TextView(this).apply {
            text = getString(R.string.settings_nav_avatar_title)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@MainActivity, 12f))
        })
        root.addView(
            NavAvatarPickerUi.buildVehiclePuckPickerContent(
                context = this,
                pal = pal,
                initialPuckStyle = app.prefs.vehiclePuckStyle,
                initialSizeScale = app.prefs.puckSizeScale,
                onSizeScaleChanged = { scale ->
                    app.prefs.puckSizeScale = scale
                    map?.getStyle { style ->
                        MapRouteRenderer.updateVehiclePuck(
                            style = style,
                            puckStyle = app.prefs.vehiclePuckStyle,
                            isCarSurface = false,
                            isNavigating = app.navEngine.state.value.mode == NavMode.NAVIGATING,
                            sizeScale = scale
                        )
                    }
                }
            ) { puckStyle ->
                app.prefs.vehiclePuckStyle = puckStyle
                val avStyle = puckStyle.toNavAvatarStyle()
                val avColor = puckStyle.toNavAvatarColor()
                app.prefs.navAvatarStyle = avStyle
                app.prefs.navAvatarColor = avColor
                lastAppliedAvatarStyle = avStyle
                lastAppliedAvatarColor = avColor
                map?.getStyle { style ->
                    MapRouteRenderer.updateVehiclePuck(
                        style = style,
                        puckStyle = puckStyle,
                        isCarSurface = false,
                        isNavigating = app.navEngine.state.value.mode == NavMode.NAVIGATING,
                        sizeScale = app.prefs.puckSizeScale
                    )
                }
            }
        )
        sheet.setContentView(root)
        sheet.show()
    }

    private fun showEditSavedPlaceSheet(isHome: Boolean) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val existing = if (isHome) app.savedPlaces.home else app.savedPlaces.work
        val titleRes = if (isHome) R.string.edit_home_title else R.string.edit_work_title

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = getString(titleRes)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (existing != null) {
                addView(TextView(this@MainActivity).apply {
                    text = existing.address.ifBlank { existing.name }
                    setTextColor(pal.textSecondary)
                    textSize = 13f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 14f))
                })
            } else {
                setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
            }

            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.saved_place_search_new)
                setIconResource(R.drawable.ic_search)
                iconTint = ColorStateList.valueOf(pal.gold)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@MainActivity, 14f)
                minHeight = dp(this@MainActivity, 48f)
                setOnClickListener {
                    sheet.dismiss()
                    openSearchOverlay(if (isHome) SearchOverlayMode.PICK_HOME else SearchOverlayMode.PICK_WORK)
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@MainActivity, 8f)
            })

            addView(sahlOutlinedButton(getString(R.string.saved_place_use_current), pal) {
                val pos = app.navEngine.state.value.displayLocation
                val place = PlaceResult(
                    id = if (isHome) "home:${pos.lat},${pos.lon}" else "work:${pos.lat},${pos.lon}",
                    name = getString(if (isHome) R.string.chip_home else R.string.chip_work),
                    address = "${"%.5f".format(pos.lat)}, ${"%.5f".format(pos.lon)}",
                    point = pos
                )
                if (isHome) app.savedPlaces.home = place else app.savedPlaces.work = place
                Toast.makeText(
                    this@MainActivity,
                    if (isHome) R.string.saved_as_home else R.string.saved_as_work,
                    Toast.LENGTH_SHORT
                ).show()
                sheet.dismiss()
            }.apply {
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@MainActivity, 8f)
            })

            if (existing != null) {
                addView(sahlOutlinedButton(getString(R.string.clear_search), pal) {
                    if (isHome) app.savedPlaces.home = null else app.savedPlaces.work = null
                    Toast.makeText(this@MainActivity, R.string.saved_place_cleared, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }.apply {
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(this@MainActivity, 8f)
                })
            }
        }
        sheet.setContentView(root)
        sheet.show()
    }

    /**
     * Tappable turn-list BottomSheetDialog showing all upcoming maneuvers with vector icons.
     * Works in both PREVIEW and NAVIGATING modes; tapping a row animates the map to that step.
     */
    private fun showTurnListSheet() {
        val st = app.navEngine.state.value
        val route = st.route ?: return
        val startIdx = if (st.mode == NavMode.NAVIGATING) st.currentStepIndex.coerceAtLeast(0) else 0
        val upcoming = route.steps.drop(startIdx)
        if (upcoming.isEmpty()) return

        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val root = createSheetRoot(this, pal)
        val basePadLeft = root.paddingLeft
        val basePadTop = root.paddingTop
        val basePadRight = root.paddingRight
        val basePadBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(basePadLeft + bars.left, basePadTop, basePadRight + bars.right, basePadBottom + bars.bottom)
            insets
        }
        root.addView(
            SahlDesignComponents.createSheetHeader(
                context = this,
                pal = pal,
                iconRes = R.drawable.ic_lists,
                title = getString(R.string.turn_list_title)
            )
        )

        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        upcoming.forEachIndexed { idx, step ->
            val isNext = idx == 0
            val nextStep = upcoming.getOrNull(idx + 1)
            val stepDistMeters = when {
                nextStep != null && step.routeOffsetMeters >= 0 && nextStep.routeOffsetMeters > step.routeOffsetMeters ->
                    nextStep.routeOffsetMeters - step.routeOffsetMeters
                nextStep != null ->
                    com.sahl.maps.nav.GeoMath.distanceMeters(step.point, nextStep.point).toInt()
                else -> 0
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                attachSahlPressSpring()
                setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f))
                if (isNext) {
                    background = roundedDrawable(
                        fillColor = if (pal.isDark) 0x330E4D3B else 0x180E4D3B,
                        radiusDp = 14f,
                        context = this@MainActivity,
                        strokeColor = pal.gold,
                        strokeDp = 1f
                    )
                }
                setOnClickListener {
                    sheet.dismiss()
                    if (st.mode == NavMode.NAVIGATING) {
                        followUser = false
                        updateRecenterPillVisibility()
                    }
                    centerOn(step.point, zoom = 17.0, bearing = st.bearingDegrees, tiltOverride = 35.0)
                    Toast.makeText(this@MainActivity, R.string.turn_list_step_preview_toast, Toast.LENGTH_SHORT).show()
                }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(Formatters.maneuverIconRes(step.maneuver))
                    imageTintList = ColorStateList.valueOf(if (isNext) pal.gold else pal.textPrimary)
                    background = roundedDrawable(
                        fillColor = if (isNext) pal.emerald else pal.innerBg,
                        radiusDp = 10f,
                        context = this@MainActivity
                    )
                    val p = dp(this@MainActivity, 7f)
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 36f), dp(this@MainActivity, 36f)).apply {
                        marginEnd = dp(this@MainActivity, 12f)
                    }
                })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = Formatters.formatStepInstruction(this@MainActivity, step)
                        setTextColor(pal.textPrimary)
                        textSize = 14f
                        setTypeface(typeface, if (isNext) Typeface.BOLD else Typeface.NORMAL)
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    val subParts = buildList {
                        if (step.street.isNotBlank()) add(step.street)
                        if (stepDistMeters > 0) add(Formatters.formatDistance(this@MainActivity, stepDistMeters))
                    }
                    if (subParts.isNotEmpty()) {
                        addView(TextView(this@MainActivity).apply {
                            text = subParts.joinToString(" · ")
                            setTextColor(pal.textSecondary)
                            textSize = 12f
                            fontFeatureSettings = "tnum"
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            listCol.addView(row)
            if (idx < upcoming.lastIndex && !isNext) {
                listCol.addView(buildHairlineDivider(this, pal, startMarginDp = 56f))
            }
        }
        val maxTurnListH = minOf(dp(this, 360f), (resources.displayMetrics.heightPixels * 0.55f).toInt())
        root.addView(ScrollView(this).apply {
            clipToPadding = false
            addView(listCol)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxTurnListH))
        com.aly.typography.ArabicFonts.watchRoot(root)
        sheet.setContentView(root)
        sheet.show()
    }

    internal fun showAddStopSheet(initialCategory: String?, directDestination: Boolean = false) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)

        val resultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(this@MainActivity, 10f), 0, 0)
        }
        val statusText = TextView(this).apply {
            setTextColor(pal.textSecondary)
            textSize = 13f
            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 4f))
        }

        fun formatStopSubtitle(stop: PlaceResult): String {
            val aheadMeters: Int? = stop.alongRouteMeters ?: stop.distanceMeters?.toInt()
            val aheadStr = if (aheadMeters != null && aheadMeters > 0) {
                Formatters.formatDistance(this@MainActivity, aheadMeters)
            } else null
            val detourMin = stop.detourSeconds?.let { (it / 60).coerceAtLeast(0) }
            return when {
                detourMin != null && detourMin > 0 && aheadStr != null ->
                    getString(R.string.stop_detour_fmt, detourMin, aheadStr)
                aheadStr != null ->
                    getString(R.string.stop_on_route_fmt, aheadStr)
                else -> stop.address
            }
        }

        fun loadCategory(query: String) {
            if (!isNetworkOnline) {
                statusText.text = getString(R.string.offline_requires_internet)
                resultsBox.removeAllViews()
                return
            }
            val clean = query.trim()
            if (clean.isEmpty()) return
            statusText.text = getString(R.string.searching_stops)
            resultsBox.removeAllViews()
            lifecycleScope.launch {
                val res = app.navEngine.searchStopsAlongRoute(clean)
                res.onSuccess { stops ->
                    resultsBox.removeAllViews()
                    if (stops.isEmpty()) {
                        statusText.text = getString(R.string.no_results)
                        return@onSuccess
                    }
                    statusText.text = ""
                    val shown = stops.take(8)
                    shown.forEachIndexed { idx, stop ->
                        val displayStop = stop.copy(
                            address = formatStopSubtitle(stop).ifBlank { stop.address }
                        )
                        val row = buildPlaceRow(displayStop, isFav = false)
                        row.setOnClickListener {
                            if (directDestination) {
                                app.navEngine.previewRouteTo(stop, autoStart = true)
                            } else {
                                app.navEngine.addWaypointStop(stop)
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.stop_added_fmt, stop.name),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            sheet.dismiss()
                        }
                        resultsBox.addView(row)
                        if (idx < shown.lastIndex) {
                            resultsBox.addView(buildHairlineDivider(this@MainActivity, pal, startMarginDp = 60f))
                        }
                    }
                }.onFailure {
                    statusText.text = getString(R.string.search_error)
                }
            }
        }

        val root = createSheetRoot(this, pal)
        val basePadLeft = root.paddingLeft
        val basePadTop = root.paddingTop
        val basePadRight = root.paddingRight
        val basePadBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(
                basePadLeft + bars.left,
                basePadTop,
                basePadRight + bars.right,
                basePadBottom + maxOf(bars.bottom, ime.bottom)
            )
            insets
        }

        root.apply {
            addView(
                SahlDesignComponents.createSheetHeader(
                    context = this@MainActivity,
                    pal = pal,
                    iconRes = if (directDestination) R.drawable.ic_parking else R.drawable.ic_add_stop,
                    title = if (directDestination) getString(R.string.find_parking) else getString(R.string.add_stop_title)
                )
            )

            val searchBox = EditText(this@MainActivity).apply {
                hint = getString(R.string.stop_search_custom_hint)
                setTextColor(pal.textPrimary)
                setHintTextColor(pal.textSecondary)
                textSize = 14f
                setSingleLine()
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                inputType = InputType.TYPE_CLASS_TEXT
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                background = roundedDrawable(pal.innerBg, 14f, this@MainActivity, pal.hairline, 1f)
                setPadding(
                    dp(this@MainActivity, 14f),
                    dp(this@MainActivity, 10f),
                    dp(this@MainActivity, 14f),
                    dp(this@MainActivity, 10f)
                )
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                        loadCategory(text.toString())
                        true
                    } else false
                }
            }
            addView(searchBox, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@MainActivity, 10f) })

            val categories = listOf(
                getString(R.string.chip_mosque) to "mosque",
                getString(R.string.chip_fuel) to "petrol station",
                getString(R.string.stop_coffee) to "coffee",
                getString(R.string.stop_pharmacy) to "pharmacy",
                getString(R.string.stop_parking) to "parking",
                getString(R.string.stop_ev_charging) to "ev charging",
                getString(R.string.stop_grocery) to "supermarket",
                getString(R.string.stop_restaurant) to "restaurant"
            )
            val chipRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            val chipViews = mutableListOf<Pair<String, Chip>>()
            var activeQuery = initialCategory ?: "mosque"
            fun syncStopChips(selectedQuery: String) {
                activeQuery = selectedQuery
                chipViews.forEach { (q, c) ->
                    val isSelected = q.equals(selectedQuery, ignoreCase = true)
                    c.chipBackgroundColor = ColorStateList.valueOf(
                        if (isSelected) (if (pal.isDark) 0xFF14523E.toInt() else pal.emerald) else pal.innerBg
                    )
                    c.chipStrokeColor = ColorStateList.valueOf(
                        if (isSelected) (if (pal.isDark) pal.gold else pal.emerald) else pal.hairline
                    )
                    c.setTextColor(if (isSelected) textDark else pal.textPrimary)
                }
            }
            categories.forEach { (label, query) ->
                val chip = Chip(this@MainActivity).apply {
                    text = label
                    chipStrokeWidth = dp(this@MainActivity, 1f).toFloat()
                    attachSahlPressSpring()
                    setOnClickListener {
                        searchBox.setText("")
                        syncStopChips(query)
                        loadCategory(query)
                    }
                }
                chipViews.add(query to chip)
                chipRow.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(this@MainActivity, 8f) })
            }
            syncStopChips(activeQuery)
            addView(android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            })
            addView(statusText)
            addView(ScrollView(this@MainActivity).apply { addView(resultsBox) })
        }

        com.aly.typography.ArabicFonts.watchRoot(root)
        sheet.setContentView(root)
        sheet.show()
        loadCategory(initialCategory ?: "mosque")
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
        val arrivalClock = Formatters.formatArrivalClock(st.remainingTimeSeconds)
        val isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true)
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
        val lang = if (Locale.getDefault().language.equals("ar", ignoreCase = true)) "ar" else "en-US"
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
                        syncPhoneMapCarCompanionState()
                    }
                }
            }
        }
        lifecycleScope.launch {
            app.navEngine.state.collectLatest { st ->
                if (isFinishing || isDestroyed) return@collectLatest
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

        val inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && isInPictureInPictureMode
        val isActivelyNavigating = st.mode == NavMode.NAVIGATING
        val isNav = st.mode == NavMode.NAVIGATING || st.mode == NavMode.ARRIVED
        val isPreview = st.mode == NavMode.PREVIEW
        val isArrivedSummary = st.mode == NavMode.ARRIVED && st.tripSummary != null
        val modeChanged = st.mode != lastRenderedMode
        lastRenderedMode = st.mode
        if (st.mode != lastPipMode || st.voiceMode != lastPipVoiceMode) {
            lastPipMode = st.mode
            lastPipVoiceMode = st.voiceMode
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
            st.mode == NavMode.EXPLORE && !st.isCalculatingRoute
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
        btnSimulateRoute.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnShareEta.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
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
            tvDestinationTitle.text = route?.destination?.name.orEmpty()
            tvEtaMain.text = Formatters.formatDuration(this, st.remainingTimeSeconds)
            tvTrafficBadge.text = Formatters.formatTrafficBadge(this, st.trafficDelaySeconds)
            applyEtaTrafficColors(st, pal)
            tvEtaSub.text = "${Formatters.formatDistance(this, st.remainingDistanceMeters)} · ${Formatters.formatArrivalClock(st.remainingTimeSeconds)}"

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
            tvSpeed.text = st.speedKmh.toString()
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
            ivManeuverIcon.setImageResource(Formatters.maneuverIconRes(displayStep?.maneuver))
            tvTurnDistance.text = when {
                clampedOffset > 0 -> getString(
                    R.string.preview_step_fmt,
                    st.currentStepIndex + clampedOffset + 1,
                    steps.size
                )
                st.mode == NavMode.ARRIVED -> getString(R.string.arrived)
                st.isRerouting -> "..."
                else -> Formatters.formatDistance(this, st.distanceToNextStepMeters)
            }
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
            tvTurnInstruction.text = when {
                st.isRerouting -> getString(R.string.rerouting)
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
            val nextLanesVis = if (activeLanesPreview.any { it.directions.isNotEmpty() }) View.VISIBLE else View.GONE
            val subRowVisKey = "$nextExitRowVis:$nextLanesVis:$nextThenVis"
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
                tvHighwayExitBadge.text = exitBadgeText
                tvHighwayExitBadge.visibility = View.VISIBLE
                if (signpostTextForRow.isNotBlank()) {
                    tvHighwayExitSignpost.text = signpostTextForRow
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
                tvHighwayExitBadge.text = roadShieldText
                tvHighwayExitBadge.visibility = View.VISIBLE
                if (showSignpostWithoutExit) {
                    tvHighwayExitSignpost.text = signpostTextForRow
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
            maneuverBannerCard.strokeColor = if (clampedOffset > 0) {
                palette().gold
            } else {
                0x70D4A359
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
                ivThenManeuverIcon.setImageResource(Formatters.maneuverIconRes(next.maneuver))
                val nextText = Formatters.formatStepInstruction(this, next)
                tvThenInstruction.text = if (showGap) {
                    "${getString(R.string.then_prefix)} (${Formatters.formatDistance(this, gapMeters)}): $nextText"
                } else {
                    "${getString(R.string.then_prefix)}: $nextText"
                }
            } else {
                thenRow.visibility = View.GONE
                findViewById<View?>(R.id.divThenRow)?.visibility = View.GONE
            }

            val activeLanes = if (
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
            } else {
                emptyList()
            }
            renderLaneGuidance(activeLanes, curStep?.maneuver)

            val dest = st.route?.destination?.point
            val prayerText = if (app.prefs.prayerEtaEnabled && dest != null && st.mode == NavMode.NAVIGATING) {
                Formatters.formatPrayerHint(this, dest, st.remainingTimeSeconds)
            } else null

            if (prayerText != null) {
                prayerEtaPillCard.visibility = View.VISIBLE
                tvPrayerEtaPill.text = prayerText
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
                ivReportAlertIcon.setImageResource(hazardIconRes(rep.kind))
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
            laneGuidanceRow.visibility = View.GONE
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
            map?.getStyle { style ->
                if (isFinishing || isDestroyed) return@getStyle
                MapRouteRenderer.updateIncidents(style, st.incidents)
                MapRouteRenderer.updateRoadReports(style, st.roadReports)
                MapRouteRenderer.updateTrafficSignals(
                    style,
                    if (isPreview || isNav) st.routeTrafficSignals else emptyList()
                )
                MapRouteRenderer.updateSpeedBumps(style, currentMergedSpeedBumps(st))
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
                MapRouteRenderer.updateVehiclePuck(
                    style = style,
                    puckStyle = app.prefs.vehiclePuckStyle,
                    isCarSurface = false,
                    isNavigating = isNav,
                    sizeScale = app.prefs.puckSizeScale
                )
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
                MapRouteRenderer.updateTurnArrow(
                    style = style,
                    maneuverPoint = upcomingManeuverPoint,
                    distanceToStepMeters = st.distanceToNextStepMeters,
                    hintSegmentIndex = st.traversedPointIndex,
                    maneuver = st.currentStep?.maneuver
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

    private fun renderLaneGuidance(lanes: List<LaneHint>, maneuver: ManeuverKind? = null) {
        if (lanes == lastRenderedLanes) return
        lastRenderedLanes = lanes
        // Force physical LTR on highway lane guidance so Arabic RTL never mirrors real road lanes!
        laneGuidanceRow.layoutDirection = View.LAYOUT_DIRECTION_LTR
        laneGuidanceRow.removeAllViews()
        val valid = lanes.filter { it.directions.isNotEmpty() }.take(8)
        if (valid.isEmpty()) {
            laneGuidanceRow.visibility = View.GONE
            findViewById<View?>(R.id.divLaneGuidance)?.visibility = View.GONE
            return
        }
        laneGuidanceRow.visibility = View.VISIBLE
        findViewById<View?>(R.id.divLaneGuidance)?.visibility = View.VISIBLE
        val goldCol = 0xFFE5BC54.toInt()
        val whiteCol = 0xFFFFFFFF.toInt()
        val dimCol = 0x66FFFFFF
        val iconPx = dp(this, 25f)
        val padH = dp(this, 6f)
        val padV = dp(this, 6f)
        val marginPx = dp(this, 3f)
        valid.forEachIndexed { idx, hint ->
            val dirs = hint.directions.distinct()
            val hasMatchingArrow = maneuver != null && dirs.any {
                com.sahl.maps.nav.LaneGuidancePolicy.matchesManeuverDirection(it, maneuver)
            }
            val laneCell = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = roundedDrawable(
                    fillColor = if (hint.recommended) 0x381E8A70 else 0x16FFFFFF,
                    radiusDp = 10f,
                    context = this@MainActivity,
                    strokeColor = if (hint.recommended) 0x80E5BC54.toInt() else 0x22FFFFFF,
                    strokeDp = 1f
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
                    isEmphasized -> goldCol
                    else -> whiteCol
                }
                val iv = ImageView(this).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(tint)
                    alpha = if (hint.recommended && !isEmphasized) 0.55f else 1.0f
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

    internal fun hazardIconRes(kind: HazardKind): Int = when (kind) {
        HazardKind.ACCIDENT -> R.drawable.ic_warning
        HazardKind.TRAFFIC_JAM -> R.drawable.ic_traffic
        HazardKind.POLICE -> R.drawable.ic_police
        HazardKind.SPEED_CAMERA -> R.drawable.ic_speed_camera
        HazardKind.HAZARD -> R.drawable.ic_report
        HazardKind.ROADWORK -> R.drawable.ic_roadwork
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
        if (!force && themeMode == lastAppliedThemeMode && theme == lastAppliedTheme &&
            resolvedDark == lastAppliedResolvedDark && labelLang == lastAppliedLabelLang &&
            showTraffic == lastAppliedTraffic && key == lastAppliedKey &&
            mapBaseEngine == lastAppliedMapBaseEngine && darkContrast == lastAppliedDarkContrast
        ) return
        lastAppliedThemeMode = themeMode
        lastAppliedTheme = theme
        lastAppliedResolvedDark = resolvedDark
        lastAppliedLabelLang = labelLang
        lastAppliedTraffic = showTraffic
        lastAppliedKey = key
        lastAppliedMapBaseEngine = mapBaseEngine
        lastAppliedDarkContrast = darkContrast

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
        val isArabic = java.util.Locale.getDefault().language.equals("ar", ignoreCase = true)
        return com.sahl.maps.nav.AlternativeRoutePolicy.formatForkGateDeltaLabel(
            altTravelSeconds = alt.travelTimeSeconds,
            activeTravelSeconds = activeSec,
            isArabic = isArabic
        )
    }

    private fun centerOn(point: GeoPoint, zoom: Double, bearing: Float = 0f, tiltOverride: Double? = null) {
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

    private fun handleJumpIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_TEST_CAMERA_VISIBILITY, false) == true) {
            intent.removeExtra(EXTRA_TEST_CAMERA_VISIBILITY)
            app.prefs.showSpeedCameras = true
            val allCams = app.cameraStore.getAllCameras()
            map?.getStyle { style ->
                MapRouteRenderer.updateCameras(style, allCams)
                MapRouteRenderer.setOverlayVisibility(
                    style = style,
                    showIncidents = app.prefs.showTrafficIncidents,
                    showCameras = true
                )
                MapRouteRenderer.ensureCameraLayerOnTop(style)
            }
            val refPt = app.navEngine.state.value.displayLocation
            val nearest = allCams.minByOrNull { GeoMath.distanceMeters(refPt, it.point) }
            if (nearest != null) {
                val pos = CameraPosition.Builder()
                    .target(LatLng(nearest.lat, nearest.lon))
                    .zoom(15.2)
                    .tilt(0.0)
                    .bearing(0.0)
                    .build()
                map?.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
            }
            return
        }
        val arr = intent?.getDoubleArrayExtra(EXTRA_JUMP_BOUNDS) ?: return
        if (arr.size != 4) return
        val bounds = runCatching {
            LatLngBounds.Builder()
                .include(LatLng(arr[0], arr[2]))
                .include(LatLng(arr[1], arr[3]))
                .build()
        }.getOrNull() ?: return
        intent.removeExtra(EXTRA_JUMP_BOUNDS)
        jumpToBounds(bounds)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val data: Uri? = intent.data
        if (action == Intent.ACTION_VIEW && data != null) {
            if (data.scheme.equals("geo", ignoreCase = true)) {
                app.navEngine.navigateToGeoUri(data, autoStart = false)
                return
            }
            val urlText = data.toString()
            if (data.scheme.equals("waze", ignoreCase = true) || SearchLinkResolver.looksLikeMapLink(urlText)) {
                resolveAndOpenSharedLocation(urlText)
                return
            }
        }
        if (action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val extraSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
            val sharedText = when {
                extraText.isNotEmpty() && extraSubject.isNotEmpty() && !extraText.contains(extraSubject, ignoreCase = true) ->
                    "$extraSubject\n$extraText"
                extraText.isNotEmpty() -> extraText
                extraSubject.isNotEmpty() -> extraSubject
                else -> return
            }
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_SUBJECT)
            resolveAndOpenSharedLocation(sharedText)
        }
    }

    private fun openOrRouteSharedPlace(place: PlaceResult) {
        if (isNetworkOnline) {
            followUser = false
            updateRecenterPillVisibility()
            map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
            app.navEngine.previewRouteTo(place, autoStart = false)
        } else {
            openResolvedPlaceCard(place)
        }
    }

    private fun resolveAndOpenSharedLocation(rawText: String) {
        val ctx = buildSearchContext()
        val offlinePoint = SearchCoordinateHelper.parseCoordinates(rawText, ctx.biasPoint)
        if (offlinePoint != null) {
            val pinned = SearchCoordinateHelper.buildExactCoordPlace(offlinePoint, ctx.exactCoordTitle)
            openOrRouteSharedPlace(pinned)
            return
        }
        if (SearchLinkResolver.looksLikeMapLink(rawText) || rawText.trim().length >= 2) {
            Toast.makeText(this, R.string.shared_link_resolving, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val resolved = SearchLinkResolver.resolve(rawText, ctx.biasPoint)
                when (resolved) {
                    is LinkResolution.ExactCoordinate -> {
                        val exact = SearchCoordinateHelper.buildExactCoordPlace(
                            point = resolved.point,
                            title = resolved.label ?: ctx.exactCoordTitle
                        )
                        openOrRouteSharedPlace(exact)
                    }
                    is LinkResolution.FallbackQuery -> {
                        val update = federatedSearch.search(resolved.query, ctx)
                        val top = update.results.firstOrNull()
                        if (top != null && SearchLinkResolver.shouldAutoRouteFallback(resolved.query, top, ctx.biasPoint)) {
                            openOrRouteSharedPlace(top)
                        } else if (update.results.isNotEmpty() || resolved.query.isNotBlank()) {
                            openSearchOverlay(SearchOverlayMode.NAVIGATE)
                            searchOverlayInput.setText(resolved.query)
                            searchOverlayInput.setSelection(resolved.query.length)
                            runOverlaySearch(resolved.query, showErrorToast = false)
                        } else {
                            Toast.makeText(this@MainActivity, R.string.shared_link_unresolved, Toast.LENGTH_SHORT).show()
                        }
                    }
                    null -> {
                        val q = rawText.trim()
                        val update = federatedSearch.search(q, ctx)
                        val top = update.results.firstOrNull()
                        if (top != null && SearchLinkResolver.shouldAutoRouteFallback(q, top, ctx.biasPoint)) {
                            openOrRouteSharedPlace(top)
                        } else if (q.isNotBlank()) {
                            openSearchOverlay(SearchOverlayMode.NAVIGATE)
                            searchOverlayInput.setText(q)
                            searchOverlayInput.setSelection(q.length)
                            runOverlaySearch(q, showErrorToast = false)
                        } else {
                            Toast.makeText(this@MainActivity, R.string.shared_link_unresolved, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun openResolvedPlaceCard(place: PlaceResult) {
        followUser = false
        updateRecenterPillVisibility()
        map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
        centerOn(place.point, zoom = 16.0)
        showPlaceActionSheet(place)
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
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        updateConnectivityState(cm)
        if (isNetworkCallbackRegistered) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateConnectivityState(cm)
            }

            override fun onLost(network: Network) {
                updateConnectivityState(cm)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                updateConnectivityState(cm)
            }
        }
        networkCallback = cb
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        isNetworkCallbackRegistered = runCatching {
            cm.registerNetworkCallback(req, cb)
            true
        }.getOrDefault(false)
    }

    private fun unregisterNetworkCallback() {
        if (!isNetworkCallbackRegistered) return
        val cb = networkCallback
        if (cb != null) {
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        isNetworkCallbackRegistered = false
        networkCallback = null
    }

    private fun updateConnectivityState(cm: ConnectivityManager) {
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        isNetworkOnline = online
        isOfflineBannerActive = !online
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                offlineBannerCard.visibility = if (online) View.GONE else View.VISIBLE
            }
        }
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
        val arrivalClock = Formatters.formatArrivalClock(st.remainingTimeSeconds)
        tvAaCompanionEta.text = "$etaText · $distText · $arrivalClock"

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
        val inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && isInPictureInPictureMode
        if (inPip) {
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

    private fun updatePictureInPictureParams(st: NavState) {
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
                .setAutoEnterEnabled(st.mode == NavMode.NAVIGATING)
                .setSeamlessResizeEnabled(true)
                .setActions(actions)
                .build()
            setPictureInPictureParams(params)
        }
    }

    private fun applyResponsiveOverlayLayout() {
        val inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && isInPictureInPictureMode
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
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            app.navEngine.state.value.mode == NavMode.NAVIGATING &&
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
        const val EXTRA_JUMP_BOUNDS = "extra_jump_bounds"
        const val EXTRA_TEST_CAMERA_VISIBILITY = "extra_test_camera_visibility"
        private const val ACTION_PIP_TOGGLE_MUTE = "com.sahl.maps.ACTION_PIP_TOGGLE_MUTE"
        private const val ACTION_PIP_END_NAV = "com.sahl.maps.ACTION_PIP_END_NAV"
    }
}
