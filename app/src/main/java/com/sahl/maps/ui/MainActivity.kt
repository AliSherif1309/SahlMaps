package com.sahl.maps.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PointF
import android.graphics.Typeface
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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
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
import androidx.lifecycle.lifecycleScope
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
import com.sahl.maps.nav.BearingSourceSelector
import com.sahl.maps.nav.CompassHeadingProvider
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.nav.NavigationService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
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

    private lateinit var app: SahlMapsApp
    private lateinit var mapView: MapView
    private var map: MapLibreMap? = null
    private var locationManager: LocationManager? = null
    private var isPassiveLocationRunning = false
    private var gpsOffSnackbar: Snackbar? = null

    private var followUser = true
    private var isOverviewMode = false
    private var lastFittedRouteId: Long = -1L
    private var lastRenderedMode: NavMode? = null
    private var recentsDirty = true
    private var lastPaddingKey: String? = null
    private var searchJob: Job? = null
    private var autoRecenterJob: Job? = null
    private var searchRequestSeq = 0L
    private var currentExactCoordPlace: PlaceResult? = null
    private val federatedSearch by lazy {
        FederatedSearchEngine.create(this, TomTomClient(), app.savedPlaces)
    }

    private var lastAppliedTheme: SahlMapStyles.MapTheme? = null
    private var lastAppliedLabelLang: MapsPrefs.LabelLanguage? = null
    private var lastAppliedTraffic: Boolean? = null
    private var lastAppliedKey: String? = null
    private var lastAppliedAvatarStyle: NavAvatarStyle? = null
    private var lastAppliedAvatarColor: NavAvatarColor? = null
    private var currentPalette: SahlUiPalette? = null

    private var exploreSheetBehavior: BottomSheetBehavior<View>? = null
    private var navBarBottomInset: Int = 0

    private enum class SearchOverlayMode { NAVIGATE, PICK_HOME, PICK_WORK }
    private var searchOverlayMode = SearchOverlayMode.NAVIGATE

    private var connectivityManager: ConnectivityManager? = null
    private var isNetworkCallbackRegistered = false
    private var isNetworkOnline = true
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var compassProvider: CompassHeadingProvider
    private val bearingSelector = BearingSourceSelector()
    private var lastCompassBearing: Float? = null
    private var compassFollowMode = false

    private var pendingJumpBounds: LatLngBounds? = null
    private var activeOfflineDownload: OfflineRegionManager.DownloadHandle? = null
    private var crashDialogChecked = false

    private fun palette(): SahlUiPalette =
        currentPalette ?: SahlUiPalette.of(this, isSystemDarkMode()).also { currentPalette = it }

    private val navFrameLoop = ChoreographerNavLoop { frame ->
        if (isFinishing || isDestroyed) return@ChoreographerNavLoop
        val mlMap = map ?: return@ChoreographerNavLoop
        runCatching {
            mlMap.getStyle { style ->
                if (!style.isFullyLoaded) return@getStyle
                MapRouteRenderer.updateUserLocation(
                    style,
                    frame.puckPoint,
                    frame.puckBearing,
                    frame.puckAccuracy
                )
                if (frame.isActiveNav) {
                    MapRouteRenderer.trimActiveRouteToPoint(
                        style,
                        frame.puckPoint,
                        frame.hintSegmentIndex
                    )
                }
            }
            if (frame.isActiveNav && followUser && !isOverviewMode) {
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
    private lateinit var maneuverBannerCard: View
    private lateinit var exploreBottomSheet: LinearLayout
    private lateinit var exploreBottomGroup: View
    private lateinit var exploreHandleHeader: View
    private lateinit var tvRecentTitle: TextView
    private lateinit var ivExploreChevron: ImageView
    private lateinit var rightActionRail: View
    private lateinit var bottomCard: MaterialCardView
    private lateinit var navBottomGroup: View
    private lateinit var previewOptionsScroll: View
    private lateinit var chipPreviewAvoidTolls: Chip
    private lateinit var chipPreviewAvoidHighways: Chip
    private lateinit var searchInput: EditText
    private lateinit var searchProgress: ProgressBar
    private lateinit var btnVoiceSearch: ImageButton
    private lateinit var btnClearSearch: ImageButton
    private lateinit var searchResultsCard: MaterialCardView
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
    private lateinit var incidentBannerCard: MaterialCardView
    private lateinit var tvIncidentBanner: TextView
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
    private lateinit var chipParking: Chip
    private lateinit var arrivedSummaryGroup: View
    private lateinit var arrivedDistCard: MaterialCardView
    private lateinit var arrivedTimeCard: MaterialCardView
    private lateinit var tvArrivedTitle: TextView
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
    private lateinit var btnSimPill: MaterialButton
    private lateinit var btnRecenterPill: MaterialButton
    private lateinit var fabCompass: FloatingActionButton
    private lateinit var mapControlDockCard: MaterialCardView
    private lateinit var btnMapLayers: ImageButton
    private lateinit var btnTraffic: ImageButton
    private lateinit var btnVoice: ImageButton
    private lateinit var btnAddStop: ImageButton
    private lateinit var btnOverview: ImageButton
    private lateinit var btnReportHazard: ImageButton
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
    private lateinit var tvSearchOverlayHint: TextView
    private lateinit var searchOverlayRecentsHeader: View
    private lateinit var tvSearchOverlayRecentsTitle: TextView
    private lateinit var btnClearAllRecents: TextView
    private lateinit var searchOverlayRecentsList: LinearLayout
    private lateinit var searchOverlayResultsList: LinearLayout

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
        setContentView(R.layout.activity_main)
        Updater.scheduleDaily(this)

        bindViews()
        applyEdgeToEdgeInsets()
        setupExploreBottomSheet()
        setupSearchOverlay()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (searchOverlay.visibility == View.VISIBLE) {
                    closeSearchOverlay()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        compassProvider = CompassHeadingProvider(this) { heading ->
            lastCompassBearing = heading
            val st = app.navEngine.state.value
            if (bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)) {
                navFrameLoop.updateBearingImmediate(heading)
            }
        }
        mapView.onCreate(savedInstanceState)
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
        observeNavState()
        requestLocationIfNeeded()
        handleIncomingIntent(intent)
        handleJumpIntent(intent)
        rootContainer.post { showPendingCrashReportIfNeeded() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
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
        topOverlayContainer = findViewById(R.id.topOverlayContainer)
        bottomOverlayContainer = findViewById(R.id.bottomOverlayContainer)
        exploreTopGroup = findViewById(R.id.exploreTopGroup)
        searchBarCard = findViewById(R.id.searchBarCard)
        searchSettingsDivider = findViewById(R.id.searchSettingsDivider)
        btnSettings = findViewById(R.id.btnSettings)
        navTopGroup = findViewById(R.id.navTopGroup)
        maneuverBannerCard = findViewById(R.id.maneuverBannerCard)
        exploreBottomSheet = findViewById(R.id.exploreBottomSheet)
        exploreBottomGroup = findViewById(R.id.exploreBottomGroup)
        exploreHandleHeader = findViewById(R.id.exploreHandleHeader)
        tvRecentTitle = findViewById(R.id.tvRecentTitle)
        ivExploreChevron = findViewById(R.id.ivExploreChevron)
        rightActionRail = findViewById(R.id.rightActionRail)
        bottomCard = findViewById(R.id.bottomCard)
        navBottomGroup = findViewById(R.id.navBottomGroup)
        previewOptionsScroll = findViewById(R.id.previewOptionsScroll)
        chipPreviewAvoidTolls = findViewById(R.id.chipPreviewAvoidTolls)
        chipPreviewAvoidHighways = findViewById(R.id.chipPreviewAvoidHighways)
        searchInput = findViewById(R.id.searchInput)
        searchProgress = findViewById(R.id.searchProgress)
        btnVoiceSearch = findViewById(R.id.btnVoiceSearch)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        searchResultsCard = findViewById(R.id.searchResultsCard)
        searchResultsList = findViewById(R.id.searchResultsList)
        recentsContainer = findViewById(R.id.recentsContainer)
        altRoutesScroll = findViewById(R.id.altRoutesScroll)
        altRoutesContainer = findViewById(R.id.altRoutesContainer)
        ivManeuverIcon = findViewById(R.id.ivManeuverIcon)
        tvTurnDistance = findViewById(R.id.tvTurnDistance)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        laneGuidanceRow = findViewById(R.id.laneGuidanceRow)
        thenRow = findViewById(R.id.thenRow)
        ivThenManeuverIcon = findViewById(R.id.ivThenManeuverIcon)
        tvThenInstruction = findViewById(R.id.tvThenInstruction)
        prayerEtaPillCard = findViewById(R.id.prayerEtaPillCard)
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
        arrivedSummaryGroup = findViewById(R.id.arrivedSummaryGroup)
        arrivedDistCard = findViewById(R.id.arrivedDistCard)
        arrivedTimeCard = findViewById(R.id.arrivedTimeCard)
        tvArrivedTitle = findViewById(R.id.tvArrivedTitle)
        tvArrivedDistance = findViewById(R.id.tvArrivedDistance)
        tvArrivedDuration = findViewById(R.id.tvArrivedDuration)
        tvArrivedStats = findViewById(R.id.tvArrivedStats)
        btnArrivedDone = findViewById(R.id.btnArrivedDone)
        tvDestinationTitle = findViewById(R.id.tvDestinationTitle)
        tvEtaMain = findViewById(R.id.tvEtaMain)
        tvTrafficBadge = findViewById(R.id.tvTrafficBadge)
        tvEtaSub = findViewById(R.id.tvEtaSub)
        btnSimulateRoute = findViewById(R.id.btnSimulateRoute)
        btnShareEta = findViewById(R.id.btnShareEta)
        btnStartOrEnd = findViewById(R.id.btnStartOrEnd)
        btnCancelPreview = findViewById(R.id.btnCancelPreview)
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
        tvSearchOverlayHint = findViewById(R.id.tvSearchOverlayHint)
        searchOverlayRecentsHeader = findViewById(R.id.searchOverlayRecentsHeader)
        tvSearchOverlayRecentsTitle = findViewById(R.id.tvSearchOverlayRecentsTitle)
        btnClearAllRecents = findViewById(R.id.btnClearAllRecents)
        searchOverlayRecentsList = findViewById(R.id.searchOverlayRecentsList)
        searchOverlayResultsList = findViewById(R.id.searchOverlayResultsList)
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
            topOverlayContainer.setPaddingRelative(bars.left + dp14, bars.top + dp14, bars.right + dp14, 0)
            bottomOverlayContainer.setPaddingRelative(
                bars.left + dp14, 0, bars.right + dp14, maxOf(bars.bottom, ime.bottom) + dp16
            )
            exploreBottomSheet.setPadding(
                bars.left + dp18, dp(this, 12f), bars.right + dp18, bars.bottom + dp16
            )
            exploreSheetBehavior?.peekHeight = dp(this, 96f) + bars.bottom
            searchOverlay.setPaddingRelative(
                bars.left + dp14, bars.top + dp14, bars.right + dp14, maxOf(bars.bottom, ime.bottom)
            )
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
        var offsetPx = NavHudTransitionHelper.computeRightRailOffsetPx(
            mode = mode,
            rootHeight = rootContainer.height,
            sheetTop = exploreBottomSheet.top,
            bottomOverlayHeight = bottomOverlayContainer.height,
            navBarBottomInset = navBarBottomInset,
            dp16 = dp(this, 16f),
            dp96 = dp(this, 96f),
            dp6 = dp(this, 6f)
        )
        if (mode == NavMode.NAVIGATING && fabCompass.visibility == View.VISIBLE && rightActionRail.top > 0) {
            val fabBottom = if (fabCompass.bottom > 0) {
                fabCompass.bottom
            } else {
                val lp = fabCompass.layoutParams as? ViewGroup.MarginLayoutParams
                (lp?.topMargin ?: 0) + fabCompass.measuredHeight
            }
            val minDockTop = fabBottom + dp(this, 10f)
            val maxOffset = (rightActionRail.top - minDockTop).coerceAtLeast(0)
            offsetPx = minOf(offsetPx, maxOffset)
        }
        rightActionRail.translationY = -offsetPx.toFloat()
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

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        tripTrafficBar.setDarkTheme(isDark)

        val focusStroke = if (searchInput.hasFocus()) {
            ContextCompat.getColor(this, R.color.sahl_stroke_gold_strong)
        } else {
            pal.hairline
        }
        searchBarCard.setCardBackgroundColor(pal.glassSurface)
        searchBarCard.strokeColor = focusStroke
        searchSettingsDivider.setBackgroundColor(pal.divider)
        searchInput.setTextColor(pal.textPrimary)
        searchInput.setHintTextColor(pal.textSecondary)
        btnClearSearch.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnSettings.imageTintList = ColorStateList.valueOf(if (pal.isDark) pal.gold else pal.emerald)

        val quickChips = listOf(chipHome, chipWork, chipFuel, chipCoffee, chipPharmacy, chipParking)
        quickChips.forEach { chip ->
            chip.chipBackgroundColor = ColorStateList.valueOf(pal.chipBg)
            chip.chipStrokeColor = ColorStateList.valueOf(pal.hairline)
            chip.setTextColor(pal.textPrimary)
        }
        chipPreviewAvoidTolls.chipBackgroundColor = ColorStateList.valueOf(pal.innerBg)
        chipPreviewAvoidTolls.chipStrokeColor = ColorStateList.valueOf(
            if (chipPreviewAvoidTolls.isChecked) pal.gold else pal.hairline
        )
        chipPreviewAvoidTolls.setTextColor(pal.textPrimary)
        chipPreviewAvoidHighways.chipBackgroundColor = ColorStateList.valueOf(pal.innerBg)
        chipPreviewAvoidHighways.chipStrokeColor = ColorStateList.valueOf(
            if (chipPreviewAvoidHighways.isChecked) pal.gold else pal.hairline
        )
        chipPreviewAvoidHighways.setTextColor(pal.textPrimary)

        searchResultsCard.setCardBackgroundColor(pal.glassSurface)
        searchResultsCard.strokeColor = pal.hairline

        mapControlDockCard.setCardBackgroundColor(pal.glassSurface)
        mapControlDockCard.strokeColor = pal.hairline
        fabCompass.backgroundTintList = ColorStateList.valueOf(pal.glassSurface)
        listOf(divDock1, divDock2, divDock3, divDock4, divDock5).forEach {
            it.setBackgroundColor(pal.divider)
        }

        speedCard.setCardBackgroundColor(pal.glassSurface)
        speedUnitUpdate(pal)

        exploreBottomSheet.background = topRoundedSheetDrawable(pal.cardSurface, pal.hairline, this)
        bottomCard.setCardBackgroundColor(pal.glassSurface)
        bottomCard.strokeColor = pal.hairline
        arrivedDistCard.setCardBackgroundColor(pal.innerBg)
        arrivedDistCard.strokeColor = pal.hairline
        arrivedTimeCard.setCardBackgroundColor(pal.innerBg)
        arrivedTimeCard.strokeColor = pal.hairline
        tvArrivedDistance.setTextColor(pal.textPrimary)
        tvArrivedDuration.setTextColor(pal.textPrimary)

        prayerEtaPillCard.setCardBackgroundColor(pal.glassSurface)
        prayerEtaPillCard.strokeColor = pal.hairline
        incidentBannerCard.setCardBackgroundColor(pal.glassSurface)
        offlineBannerCard.setCardBackgroundColor(pal.glassSurface)
        reportAlertCard.setCardBackgroundColor(pal.glassSurface)
        tvReportAlertTitle.setTextColor(pal.textPrimary)
        btnReportNotThere.setTextColor(pal.textSecondary)

        searchOverlay.setBackgroundColor(pal.innerBg)
        searchOverlayBarCard.setCardBackgroundColor(pal.cardSurface)
        searchOverlayInput.setTextColor(pal.textPrimary)
        searchOverlayInput.setHintTextColor(pal.textSecondary)
        btnSearchOverlayClear.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnSearchBluePlate.setCardBackgroundColor(pal.chipBg)
        btnSearchBluePlate.strokeColor = pal.hairline
        ivSearchBluePlateIcon.imageTintList = ColorStateList.valueOf(if (isDark) pal.gold else pal.emerald)
        tvSearchBluePlateLabel.setTextColor(pal.textPrimary)
        tvSearchOverlayRecentsTitle.setTextColor(if (isDark) pal.gold else pal.emerald)
        btnClearAllRecents.setTextColor(pal.textSecondary)

        tvRecentTitle.setTextColor(if (isDark) pal.gold else pal.emerald)
        ivExploreChevron.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        tvDestinationTitle.setTextColor(pal.textPrimary)
        tvEtaSub.setTextColor(pal.textSecondary)
        btnCancelPreview.setTextColor(pal.textSecondary)

        if (app.navEngine.state.value.mode == NavMode.EXPLORE) {
            refreshRecents()
        }
    }

    private fun speedUnitUpdate(pal: SahlUiPalette) {
        tvSpeedUnit.setTextColor(pal.textSecondary)
        if (!app.navEngine.state.value.isOverSpeedLimit) {
            speedCard.strokeColor = pal.hairline
            tvSpeed.setTextColor(pal.textPrimary)
        }
    }

    private fun setupMapListeners(mlMap: MapLibreMap) {
        mlMap.addOnMoveListener(object : MapLibreMap.OnMoveListener {
            override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                autoRecenterJob?.cancel()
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
            override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
        })

        mlMap.addOnScaleListener(object : MapLibreMap.OnScaleListener {
            override fun onScaleBegin(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) {
                autoRecenterJob?.cancel()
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
            override fun onScaleEnd(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) = Unit
        })

        mlMap.addOnCameraMoveListener {
            val bearing = mlMap.cameraPosition.bearing.toFloat()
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
            refreshIncidentsForVisibleBounds(force = false)
        }

        // Tap the location puck, an incident marker, OR an inactive alternative route directly on the map
        mlMap.addOnMapClickListener { latLng ->
            hideKeyboard()
            val tapPt = GeoPoint(latLng.latitude, latLng.longitude)
            val st = app.navEngine.state.value

            // Check if user tapped the location puck -> open Navigation Avatar Picker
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

            // Check incident markers next
            val tappedIncident = st.incidents
                .minByOrNull { GeoMath.distanceMeters(tapPt, it.point) }
                ?.takeIf { GeoMath.distanceMeters(tapPt, it.point) <= 120.0 }
            if (tappedIncident != null) {
                showIncidentSheet(tappedIncident)
                return@addOnMapClickListener true
            }

            if (st.mode == NavMode.PREVIEW && st.alternatives.size > 1) {
                var bestIdx = -1
                var bestDist = 140.0 // meters tap tolerance
                st.alternatives.forEachIndexed { idx, alt ->
                    val d = GeoMath.distanceToPolylineMeters(tapPt, alt.points)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = idx
                    }
                }
                if (bestIdx >= 0 && bestIdx != st.selectedRouteIndex) {
                    app.navEngine.selectAlternativeRoute(bestIdx)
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

    private fun refreshIncidentsForVisibleBounds(force: Boolean) {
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

        // Tactile press-spring on chips, dock buttons, FABs, and primary action button
        listOf(
            chipHome, chipWork, chipMyCar, chipMosque, chipFuel, chipCoffee, chipPharmacy, chipParking,
            btnMapLayers, btnTraffic, btnVoice, btnAddStop, btnOverview, btnReportHazard,
            fabCompass, fabRecenter, btnRecenterPill, btnStartOrEnd, btnArrivedDone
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

        // Tappable maneuver banner opens Turn List bottom sheet
        maneuverBannerCard.setOnClickListener {
            showTurnListSheet()
        }

        // Tappable Prayer-Aware ETA pill immediately opens Mosques along the active route
        prayerEtaPillCard.setOnClickListener {
            showAddStopSheet(initialCategory = "mosque")
        }

        incidentBannerCard.setOnClickListener {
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
            app.navEngine.previewRouteTo(
                PlaceResult(
                    id = "parked_car",
                    name = getString(R.string.chip_my_car),
                    address = parked.address,
                    point = parked.point
                )
            )
        }
        chipMyCar.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            app.savedPlaces.parkedCar = null
            refreshParkingChip()
            Toast.makeText(this, R.string.parking_cleared_toast, Toast.LENGTH_SHORT).show()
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

        chipPreviewAvoidTolls.isChecked = app.prefs.avoidTolls
        chipPreviewAvoidHighways.isChecked = app.prefs.avoidHighways
        chipPreviewAvoidTolls.setOnCheckedChangeListener { _, checked ->
            val pal = palette()
            chipPreviewAvoidTolls.chipStrokeColor = ColorStateList.valueOf(if (checked) pal.gold else pal.hairline)
            if (app.prefs.avoidTolls != checked) {
                app.prefs.avoidTolls = checked
                app.navEngine.recalculatePreviewIfActive()
            }
        }
        chipPreviewAvoidHighways.setOnCheckedChangeListener { _, checked ->
            val pal = palette()
            chipPreviewAvoidHighways.chipStrokeColor = ColorStateList.valueOf(if (checked) pal.gold else pal.hairline)
            if (app.prefs.avoidHighways != checked) {
                app.prefs.avoidHighways = checked
                app.navEngine.recalculatePreviewIfActive()
            }
        }

        fabCompass.setOnClickListener {
            val cur = map?.cameraPosition ?: return@setOnClickListener
            val northPos = CameraPosition.Builder(cur).bearing(0.0).build()
            map?.animateCamera(CameraUpdateFactory.newCameraPosition(northPos), 450)
        }

        btnMapLayers.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            showMapLayersSheet()
        }

        btnTraffic.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            val on = app.navEngine.toggleTraffic()
            applyMapStyle(force = true)
            if (on) refreshIncidentsForVisibleBounds(force = true)
            Toast.makeText(this, if (on) R.string.traffic_on else R.string.traffic_off, Toast.LENGTH_SHORT).show()
        }

        btnVoice.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            app.navEngine.toggleVoiceMute()
        }

        btnAddStop.setOnClickListener {
            showAddStopSheet(initialCategory = null)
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
        btnRecenterPill.setOnClickListener(recenterAction)

        btnReportHazard.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            showReportHazardSheet()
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
        btnSimulateRoute.setOnClickListener { app.navEngine.startSimulatedDrive() }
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

    private fun recenterActiveCamera() {
        autoRecenterJob?.cancel()
        followUser = true
        isOverviewMode = false
        updateRecenterPillVisibility()
        val st = app.navEngine.state.value
        if (st.mode == NavMode.NAVIGATING) {
            val (zoom, tilt) = MapRouteRenderer.navAdaptiveCamera(st.speedKmh.toFloat())
            navFrameLoop.snapCameraTo(
                point = st.displayLocation,
                bearing = st.bearingDegrees,
                zoom = zoom,
                pitch = tilt
            )
        } else {
            centerOn(st.displayLocation, zoom = 15.0, bearing = 0f)
        }
    }

    private fun updateRecenterPillVisibility() {
        val st = app.navEngine.state.value
        // Single Recenter pill during active navigation when user has panned away.
        // In Explore mode, fabRecenter is used instead.
        btnRecenterPill.visibility = if (!followUser && st.mode == NavMode.NAVIGATING) {
            View.VISIBLE
        } else View.GONE
    }

    private fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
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
        btnSearchOverlayClear.setOnClickListener {
            searchJob?.cancel()
            searchRequestSeq++
            currentExactCoordPlace = null
            searchOverlayInput.text.clear()
            searchOverlayProgress.visibility = View.GONE
            refreshOverlayRecents()
        }
        btnClearAllRecents.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            app.savedPlaces.clearRecents()
            refreshOverlayRecents()
            refreshRecents()
        }
        searchOverlayInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                btnSearchOverlayClear.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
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
                    searchOverlayResultsList.visibility = View.GONE
                    searchOverlayRecentsHeader.visibility = View.VISIBLE
                    searchOverlayRecentsList.visibility = View.VISIBLE
                    return
                }
                searchJob = lifecycleScope.launch {
                    delay(280L)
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
            runOverlaySearch(query, showErrorToast = true)
            true
        }
    }

    private fun openSearchOverlay(mode: SearchOverlayMode) {
        searchJob?.cancel()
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
        refreshOverlayRecents()

        searchOverlay.alpha = 0f
        searchOverlay.translationY = dp(this, 18f).toFloat()
        searchOverlay.visibility = View.VISIBLE
        searchOverlay.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(190L)
            .start()

        searchOverlayInput.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        searchOverlayInput.postDelayed({
            imm?.showSoftInput(searchOverlayInput, InputMethodManager.SHOW_IMPLICIT)
        }, 60L)
    }

    private fun closeSearchOverlay() {
        searchJob?.cancel()
        searchRequestSeq++
        currentExactCoordPlace = null
        hideKeyboard()
        searchOverlay.animate()
            .alpha(0f)
            .translationY(dp(this, 16f).toFloat())
            .setDuration(150L)
            .withEndAction {
                searchOverlay.visibility = View.GONE
                searchOverlay.translationY = 0f
                searchOverlayMode = SearchOverlayMode.NAVIGATE
            }
            .start()
    }

    private fun refreshOverlayRecents() {
        searchOverlayRecentsList.removeAllViews()
        val pal = palette()
        val recents = app.savedPlaces.getRecents()
        searchOverlayRecentsHeader.visibility = if (recents.isEmpty()) View.GONE else View.VISIBLE
        searchOverlayRecentsList.visibility = View.VISIBLE
        if (recents.isEmpty()) {
            searchOverlayRecentsList.addView(TextView(this).apply {
                text = getString(R.string.no_recent_places)
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(dp(this@MainActivity, 6f), dp(this@MainActivity, 12f), dp(this@MainActivity, 6f), dp(this@MainActivity, 8f))
            })
            return
        }
        recents.forEachIndexed { idx, place ->
            val row = buildPlaceRow(
                place = place,
                isFav = app.savedPlaces.isFavorite(place),
                onQuickRoute = {
                    closeSearchOverlay()
                    handleOverlayPlaceSelected(place)
                },
                onRemove = {
                    app.savedPlaces.removeRecent(place)
                    refreshOverlayRecents()
                    refreshRecents()
                }
            )
            row.setOnClickListener {
                closeSearchOverlay()
                handleOverlayPlaceSelected(place)
            }
            searchOverlayRecentsList.addView(row)
            if (idx < recents.lastIndex) {
                searchOverlayRecentsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun currentSearchBiasPoint(): GeoPoint {
        val cam = map?.cameraPosition?.target
        return if (cam != null) GeoPoint(cam.latitude, cam.longitude)
        else app.navEngine.state.value.displayLocation
    }

    private fun buildSearchContext(): SearchContext {
        val cam = map?.cameraPosition?.target?.let { GeoPoint(it.latitude, it.longitude) }
        return SearchContext(
            userLocation = app.navEngine.state.value.displayLocation,
            mapCenter = cam,
            tomtomApiKey = app.prefs.tomtomApiKey,
            googlePlacesApiKey = app.prefs.googlePlacesApiKey,
            exactCoordTitle = getString(R.string.exact_coords_title),
            isOnline = isNetworkOnline,
            isArabicUi = Locale.getDefault().language == "ar"
        )
    }

    private fun runOverlaySearch(query: String, showErrorToast: Boolean) {
        if (query.isBlank()) return
        val reqSeq = ++searchRequestSeq
        val ctx = buildSearchContext()
        val exactPoint = SearchCoordinateHelper.parseCoordinates(query, ctx.biasPoint)
        if (exactPoint != null) {
            val exactPlace = SearchCoordinateHelper.buildExactCoordPlace(exactPoint, ctx.exactCoordTitle)
            currentExactCoordPlace = exactPlace
        } else {
            currentExactCoordPlace = null
        }

        searchOverlayProgress.visibility = if (ctx.isOnline) View.VISIBLE else View.GONE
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
            if (finalUpdate.exactPlace != null) {
                currentExactCoordPlace = finalUpdate.exactPlace
            }
            if (!ctx.isOnline && finalUpdate.results.isEmpty() && showErrorToast) {
                Toast.makeText(this@MainActivity, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
                return@launch
            }
            showOverlayResults(finalUpdate.results, showEmptyToast = showErrorToast)
        }
    }

    private fun showOverlayResults(results: List<PlaceResult>, showEmptyToast: Boolean) {
        searchOverlayResultsList.removeAllViews()
        searchOverlayRecentsHeader.visibility = View.GONE
        searchOverlayRecentsList.visibility = View.GONE
        searchOverlayResultsList.visibility = View.VISIBLE

        val pal = palette()
        val deduped = SearchCoordinateHelper.deduplicatePlaces(results)
        if (deduped.isEmpty()) {
            if (showEmptyToast) Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show()
            searchOverlayResultsList.addView(TextView(this).apply {
                text = getString(R.string.no_results)
                setTextColor(pal.textSecondary)
                textSize = 13.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 14f), dp(this@MainActivity, 8f), dp(this@MainActivity, 8f))
            })
            return
        }
        val shown = deduped.take(8)
        shown.forEachIndexed { idx, place ->
            val row = buildPlaceRow(
                place = place,
                isFav = app.savedPlaces.isFavorite(place),
                onQuickRoute = {
                    closeSearchOverlay()
                    handleOverlayPlaceSelected(place)
                }
            )
            row.setOnClickListener {
                closeSearchOverlay()
                handleOverlayPlaceSelected(place)
            }
            row.setOnLongClickListener {
                closeSearchOverlay()
                showPlaceActionSheet(place)
                true
            }
            searchOverlayResultsList.addView(row)
            if (idx < shown.lastIndex) {
                searchOverlayResultsList.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun handleOverlayPlaceSelected(place: PlaceResult) {
        when (searchOverlayMode) {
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
                    closeSearchOverlay()
                    val formattedPlace = QatarInwaniClient.formatBluePlatePlace(record, isArabic)
                    searchOverlayInput.setText(formattedPlace.toString())
                    handleOverlayPlaceSelected(formattedPlace)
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
            val row = buildPlaceRow(place, isFav = app.savedPlaces.isFavorite(place))
            row.setOnClickListener {
                hideKeyboard()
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
        val pal = palette()
        val favorites = app.savedPlaces.getFavorites()
        val recents = app.savedPlaces.getRecents()
            .filterNot { r -> favorites.any { it.id == r.id } }

        if (favorites.isEmpty() && recents.isEmpty()) {
            val ctx = this
            val empty = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(pal.innerBg, 18f, ctx, pal.hairline, 1f)
                setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f))
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_pin)
                    imageTintList = ColorStateList.valueOf(if (pal.isDark) pal.gold else pal.emerald)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    background = roundedDrawable(
                        if (pal.isDark) 0x26D4A359 else 0x140E4D3B, 22f, ctx, pal.hairline, 1f
                    )
                    val p = dp(ctx, 11f)
                    setPadding(p, p, p, p)
                }, LinearLayout.LayoutParams(dp(ctx, 44f), dp(ctx, 44f)).apply { marginEnd = dp(ctx, 14f) })
                addView(TextView(ctx).apply {
                    text = getString(R.string.no_recent_places)
                    setTextColor(pal.textSecondary)
                    textSize = 13.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            recentsContainer.addView(empty, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 6f) })
            return
        }

        val combined = favorites.take(4).map { it to true } + recents.take(6).map { it to false }
        combined.forEachIndexed { idx, (place, isFav) ->
            val row = buildPlaceRow(
                place = place,
                isFav = isFav,
                onQuickRoute = {
                    app.navEngine.previewRouteTo(place)
                },
                onRemove = if (!isFav) {
                    {
                        app.savedPlaces.removeRecent(place)
                        refreshRecents()
                    }
                } else null
            )
            row.setOnClickListener {
                exploreSheetBehavior?.state = BottomSheetBehavior.STATE_COLLAPSED
                followUser = false
                updateRecenterPillVisibility()
                centerOn(place.point, zoom = 15.5)
                map?.getStyle { style -> MapRouteRenderer.animateDroppedPin(style, place.point) }
                showPlaceActionSheet(place)
            }
            row.setOnLongClickListener { showPlaceActionSheet(place); true }
            recentsContainer.addView(row)
            if (idx < combined.lastIndex) {
                recentsContainer.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun buildPlaceRow(
        place: PlaceResult,
        isFav: Boolean,
        onQuickRoute: (() -> Unit)? = null,
        onRemove: (() -> Unit)? = null
    ): View {
        val distMeters = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        return buildPlaceRow(this, palette(), place, distMeters, isFav, onQuickRoute, onRemove)
    }

    /**
     * Quick on-map Layers & Theme Sheet (Auto / Doha Dusk / Daylight Cream + Traffic + Route Avoids).
     */
    private fun showMapLayersSheet() {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val root = createSheetRoot(this, pal)

        root.addView(TextView(this).apply {
            text = getString(R.string.map_layers_title)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@MainActivity, 14f))
        })

        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(this@MainActivity, 14f))
        }
        val themes = listOf(
            Triple(SahlMapStyles.MapTheme.AUTO, getString(R.string.theme_auto), intArrayOf(0xFF0E4D3B.toInt(), 0xFFF3F0E6.toInt())),
            Triple(SahlMapStyles.MapTheme.DOHA_DUSK, getString(R.string.theme_doha_dusk), intArrayOf(0xFF131C19.toInt(), 0xFF0E4D3B.toInt())),
            Triple(SahlMapStyles.MapTheme.DAYLIGHT_CREAM, getString(R.string.theme_daylight_cream), intArrayOf(0xFFF3F0E6.toInt(), 0xFFDFD9C8.toInt()))
        )
        themes.forEachIndexed { idx, (theme, label, colors) ->
            val selected = app.prefs.mapTheme == theme
            val swatchCard = MaterialCardView(this).apply {
                radius = dp(this@MainActivity, 14f).toFloat()
                setCardBackgroundColor(if (selected) pal.emerald else pal.innerBg)
                strokeColor = if (selected) pal.gold else pal.stroke
                strokeWidth = dp(this@MainActivity, if (selected) 2f else 1f)
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    app.prefs.mapTheme = theme
                    applyMapStyle(force = true)
                    sheet.dismiss()
                }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f))
                val previewStrip = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    clipToOutline = true
                    background = roundedDrawable(colors[0], 8f, this@MainActivity, pal.gold, 1f)
                    addView(View(this@MainActivity).apply { setBackgroundColor(colors[0]) }, LinearLayout.LayoutParams(0, dp(this@MainActivity, 24f), 1f))
                    addView(View(this@MainActivity).apply { setBackgroundColor(colors[1]) }, LinearLayout.LayoutParams(0, dp(this@MainActivity, 24f), 1f))
                }
                addView(previewStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@MainActivity, 24f)))
                addView(TextView(this@MainActivity).apply {
                    text = label
                    setTextColor(if (selected) ContextCompat.getColor(this@MainActivity, R.color.sahl_text_dark) else pal.textPrimary)
                    textSize = 11.5f
                    setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setPadding(0, dp(this@MainActivity, 6f), 0, 0)
                })
            }
            swatchCard.addView(inner)
            themeRow.addView(swatchCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < themes.lastIndex) marginEnd = dp(this@MainActivity, 8f)
            })
        }
        root.addView(themeRow)
        root.addView(buildHairlineDivider(this, pal))

        fun layerToggle(label: String, checked: Boolean, onToggle: (Boolean) -> Unit): MaterialSwitch =
            MaterialSwitch(this).apply {
                text = label
                setTextColor(pal.textPrimary)
                isChecked = checked
                minHeight = dp(this@MainActivity, 48f)
                setOnCheckedChangeListener { _, v -> onToggle(v) }
            }

        root.addView(layerToggle(getString(R.string.settings_traffic_label), app.navEngine.state.value.showTraffic) { on ->
            if (app.navEngine.state.value.showTraffic != on) {
                app.navEngine.toggleTraffic()
                applyMapStyle(force = true)
                if (on) refreshIncidentsForVisibleBounds(force = true)
            }
        })
        root.addView(layerToggle(getString(R.string.settings_avoid_tolls), app.prefs.avoidTolls) { on ->
            app.prefs.avoidTolls = on
            chipPreviewAvoidTolls.isChecked = on
            app.navEngine.recalculatePreviewIfActive()
        })
        root.addView(layerToggle(getString(R.string.settings_avoid_highways), app.prefs.avoidHighways) { on ->
            app.prefs.avoidHighways = on
            chipPreviewAvoidHighways.isChecked = on
            app.navEngine.recalculatePreviewIfActive()
        })

        root.addView(buildHairlineDivider(this, pal))
        root.addView(MaterialButton(this).apply {
            text = getString(R.string.offline_manage_btn)
            setIconResource(R.drawable.ic_download)
            iconTint = ColorStateList.valueOf(pal.gold)
            setBackgroundColor(pal.innerBg)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            strokeColor = ColorStateList.valueOf(pal.stroke)
            strokeWidth = dp(this@MainActivity, 1f)
            cornerRadius = dp(this@MainActivity, 14f)
            minHeight = dp(this@MainActivity, 46f)
            setOnClickListener {
                sheet.dismiss()
                showOfflineMapsSheet()
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(this@MainActivity, 12f) })

        sheet.setContentView(root)
        sheet.show()
    }

    private fun showOfflineMapsSheet() {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val accent = if (pal.isDark) pal.gold else pal.emerald
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)

        val visibleBounds = map?.projection?.visibleRegion?.latLngBounds
        val fallbackCenter = app.navEngine.state.value.displayLocation
        val targetBounds = visibleBounds ?: LatLngBounds.Builder()
            .include(LatLng(fallbackCenter.lat + 0.12, fallbackCenter.lon + 0.12))
            .include(LatLng(fallbackCenter.lat - 0.12, fallbackCenter.lon - 0.12))
            .build()

        val root = createSheetRoot(this, pal)
        root.addView(TextView(this).apply {
            text = getString(R.string.offline_title)
            setTextColor(accent)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@MainActivity, 8f))
        })

        val statusView = TextView(this).apply {
            setTextColor(pal.textSecondary)
            textSize = 12.5f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            visibility = View.GONE
            setPadding(0, 0, 0, dp(this@MainActivity, 6f))
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(pal.gold)
            visibility = View.GONE
        }
        val cancelBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.offline_cancel_download)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
            strokeColor = ColorStateList.valueOf(pal.stroke)
            cornerRadius = dp(this@MainActivity, 14f)
            visibility = View.GONE
        }
        val downloadBtn = MaterialButton(this).apply {
            text = getString(R.string.offline_download_visible_btn)
            setIconResource(R.drawable.ic_download)
            iconTint = ColorStateList.valueOf(pal.gold)
            setBackgroundColor(pal.emerald)
            setTextColor(textDark)
            cornerRadius = dp(this@MainActivity, 14f)
            minHeight = dp(this@MainActivity, 48f)
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun refreshRegions() {
            OfflineRegionManager.listRegions(this) { regions ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    listContainer.removeAllViews()
                    if (regions.isEmpty()) {
                        listContainer.addView(TextView(this).apply {
                            text = getString(R.string.offline_empty)
                            setTextColor(pal.textSecondary)
                            textSize = 13f
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 4f))
                        })
                        return@runOnUiThread
                    }
                    regions.forEachIndexed { idx, info ->
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 10f))
                            setOnClickListener {
                                val b = info.bounds ?: return@setOnClickListener
                                sheet.dismiss()
                                jumpToBounds(b)
                            }
                        }
                        val metaCol = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(TextView(this@MainActivity).apply {
                                text = info.name
                                setTextColor(pal.textPrimary)
                                textSize = 14.5f
                                setTypeface(typeface, Typeface.BOLD)
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            })
                            val mb = OfflineRegionManager.bytesToMb(info.sizeBytes)
                            val sub = "${getString(R.string.offline_size_mb_fmt, mb)} · ${getString(R.string.offline_jump_hint)}"
                            addView(TextView(this@MainActivity).apply {
                                text = sub
                                setTextColor(pal.textSecondary)
                                textSize = 12f
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            })
                        }
                        row.addView(metaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        row.addView(TextView(this).apply {
                            text = getString(R.string.offline_delete)
                            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 6f), dp(this@MainActivity, 4f), dp(this@MainActivity, 6f))
                            setOnClickListener {
                                showDeleteOfflineConfirm(info, pal) {
                                    refreshRegions()
                                }
                            }
                        })
                        listContainer.addView(row)
                        if (idx < regions.lastIndex) {
                            listContainer.addView(buildHairlineDivider(this, pal))
                        }
                    }
                }
            }
        }

        cancelBtn.setOnClickListener {
            val handle = activeOfflineDownload ?: return@setOnClickListener
            activeOfflineDownload = null
            cancelBtn.isEnabled = false
            handle.cancel {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.visibility = View.GONE
                    cancelBtn.visibility = View.GONE
                    cancelBtn.isEnabled = true
                    downloadBtn.isEnabled = true
                    statusView.visibility = View.VISIBLE
                    statusView.text = getString(R.string.offline_cancelled)
                    refreshRegions()
                }
            }
        }

        downloadBtn.setOnClickListener {
            val tileCount = OfflineRegionManager.estimateTileCount(targetBounds)
            if (tileCount > OfflineRegionManager.MAX_TILES_PER_REGION) {
                statusView.visibility = View.VISIBLE
                statusView.text = getString(R.string.offline_area_too_large_fmt, tileCount)
                Toast.makeText(
                    this,
                    getString(R.string.offline_area_too_large_fmt, tileCount),
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
            val defaultName = getString(R.string.offline_default_area_fmt, stamp)
            val centerPt = GeoPoint(targetBounds.center.latitude, targetBounds.center.longitude)

            promptOfflineRegionName(defaultName, centerPt, pal) { regionName ->
                activeOfflineDownload?.cancel()
                downloadBtn.isEnabled = false
                statusView.visibility = View.VISIBLE
                statusView.text = getString(R.string.offline_downloading_mb_fmt, 0, 0.0)
                progressBar.progress = 0
                progressBar.visibility = View.VISIBLE
                cancelBtn.visibility = View.VISIBLE

                activeOfflineDownload = OfflineRegionManager.downloadBounds(
                    context = this,
                    name = regionName,
                    bounds = targetBounds,
                    onProgress = { pct, bytes ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            progressBar.progress = pct
                            statusView.text = getString(
                                R.string.offline_downloading_mb_fmt,
                                pct,
                                OfflineRegionManager.bytesToMb(bytes)
                            )
                        }
                    },
                    onComplete = { ok, msg ->
                        runOnUiThread {
                            activeOfflineDownload = null
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            progressBar.visibility = View.GONE
                            cancelBtn.visibility = View.GONE
                            downloadBtn.isEnabled = true
                            if (ok) {
                                statusView.text = getString(R.string.offline_saved_fmt, msg)
                            } else if (msg.isNotBlank()) {
                                statusView.text = msg
                            }
                            refreshRegions()
                        }
                    }
                )
            }
        }

        root.addView(statusView)
        root.addView(progressBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@MainActivity, 8f) })
        root.addView(downloadBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(cancelBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(this@MainActivity, 8f) })
        root.addView(buildHairlineDivider(this, pal).apply {
            (layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
                topMargin = dp(this@MainActivity, 14f)
                bottomMargin = dp(this@MainActivity, 4f)
            }
        })
        root.addView(ScrollView(this).apply {
            addView(listContainer)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this, 240f)))

        sheet.setContentView(root)
        sheet.show()
        refreshRegions()
    }

    private fun promptOfflineRegionName(
        defaultName: String,
        centerPoint: GeoPoint,
        pal: SahlUiPalette,
        onConfirm: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            setText(defaultName)
            setSelection(defaultName.length)
            hint = getString(R.string.offline_name_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = roundedDrawable(pal.innerBg, 12f, this@MainActivity, pal.stroke, 1f)
            setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 12f), dp(this@MainActivity, 14f), dp(this@MainActivity, 12f))
            setSingleLine()
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        var userEdited = false
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (count > 0 || before > 0) userEdited = true
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 12f), dp(this@MainActivity, 20f), dp(this@MainActivity, 4f))
            addView(input)
        }

        val dialog = ArabicDialogBuilder(this)
            .setTitle(R.string.offline_name_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.offline_download_action) { _, _ ->
                val chosen = input.text.toString().trim().ifBlank { defaultName }
                onConfirm(chosen)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
            val accent = if (pal.isDark) pal.gold else pal.emerald
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
        }
        dialog.show()

        if (isNetworkOnline && app.prefs.tomtomApiKey.isNotBlank()) {
            lifecycleScope.launch {
                val place = app.navEngine.reverseGeocode(centerPoint.lat, centerPoint.lon).getOrNull()
                val city = place?.name?.trim().orEmpty()
                if (dialog.isShowing && !userEdited && city.isNotBlank()) {
                    input.setText(city)
                    input.setSelection(city.length)
                    userEdited = false
                }
            }
        }
    }

    private fun showDeleteOfflineConfirm(
        info: OfflineRegionManager.RegionInfo,
        pal: SahlUiPalette,
        onDeleted: () -> Unit
    ) {
        val dialog = ArabicDialogBuilder(this)
            .setTitle(R.string.offline_delete_title)
            .setMessage(getString(R.string.offline_delete_confirm_fmt, info.name))
            .setPositiveButton(R.string.offline_delete) { _, _ ->
                OfflineRegionManager.deleteRegion(info.region) {
                    onDeleted()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
            val accent = if (pal.isDark) pal.gold else pal.emerald
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.sahl_traffic_red))
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
            dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(pal.textPrimary)
        }
        dialog.show()
    }

    /**
     * Sahl-styled BottomSheetDialog for dropped pins & long-pressed places:
     * 4 primary actions (Directions, Save/Unsave, Share Location, Park Here) + Save as Home/Work.
     */
    private fun showPlaceActionSheet(place: PlaceResult) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val distMeters = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        val isFav = app.savedPlaces.isFavorite(place)

        var bluePlateBadgeRow: LinearLayout? = null
        var bluePlateBadgeText: TextView? = null

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = place.name
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            addView(TextView(this@MainActivity).apply {
                val distStr = Formatters.formatDistance(this@MainActivity, distMeters)
                val showAddr = place.address.isNotBlank() &&
                    !place.address.trim().equals(place.name.trim(), ignoreCase = true)
                text = if (showAddr) "$distStr · ${place.address}" else distStr
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 10f))
            })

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
                text = getString(if (isFav) R.string.action_remove_favorite else R.string.action_save_favorite)
                setBackgroundColor(pal.innerBg)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                attachSahlPressSpring()
                setOnClickListener {
                    val added = app.savedPlaces.toggleFavorite(place)
                    Toast.makeText(
                        this@MainActivity,
                        if (added) R.string.saved_to_favorites else R.string.removed_from_favorites,
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshRecents()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 6f) })

            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_share)
                setBackgroundColor(pal.innerBg)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                attachSahlPressSpring()
                setOnClickListener {
                    val shareText = "${place.name}\nhttps://maps.google.com/?q=${place.point.lat},${place.point.lon}"
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }, place.name))
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 6f) })

            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_park_here)
                setBackgroundColor(pal.innerBg)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                attachSahlPressSpring()
                setOnClickListener {
                    app.savedPlaces.parkedCar = ParkedCar(
                        point = place.point,
                        savedAtMillis = System.currentTimeMillis(),
                        address = place.address.ifBlank { place.name }
                    )
                    refreshParkingChip()
                    Toast.makeText(this@MainActivity, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(row)

            val hwRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 2f), 0, 0)
            }
            hwRow.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.chip_home)
                setBackgroundColor(pal.innerBg)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
                    app.savedPlaces.home = place
                    Toast.makeText(this@MainActivity, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 8f) })

            hwRow.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.chip_work)
                setBackgroundColor(pal.innerBg)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
                    app.savedPlaces.work = place
                    Toast.makeText(this@MainActivity, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(hwRow)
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
            NavAvatarPickerUi.buildNavAvatarPickerContent(
                context = this,
                pal = pal,
                initialStyle = app.prefs.navAvatarStyle,
                initialColor = app.prefs.navAvatarColor
            ) { avatarStyle, avatarColor ->
                app.prefs.navAvatarStyle = avatarStyle
                app.prefs.navAvatarColor = avatarColor
                lastAppliedAvatarStyle = avatarStyle
                lastAppliedAvatarColor = avatarColor
                map?.getStyle { style ->
                    MapRouteRenderer.updateAvatarAppearance(style, avatarStyle, avatarColor)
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

            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.saved_place_use_current)
                setBackgroundColor(pal.innerBg)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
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
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@MainActivity, 8f)
            })

            if (existing != null) {
                addView(MaterialButton(this@MainActivity).apply {
                    text = getString(R.string.clear_search)
                    setBackgroundColor(pal.innerBg)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
                    strokeColor = ColorStateList.valueOf(pal.hairline)
                    strokeWidth = dp(this@MainActivity, 1f)
                    cornerRadius = dp(this@MainActivity, 14f)
                    setOnClickListener {
                        if (isHome) app.savedPlaces.home = null else app.savedPlaces.work = null
                        Toast.makeText(this@MainActivity, R.string.saved_place_cleared, Toast.LENGTH_SHORT).show()
                        sheet.dismiss()
                    }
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
     */
    private fun showTurnListSheet() {
        val st = app.navEngine.state.value
        val route = st.route ?: return
        val upcoming = route.steps.drop(st.currentStepIndex.coerceAtLeast(0))
        if (upcoming.isEmpty()) return

        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val root = createSheetRoot(this, pal)
        root.addView(TextView(this).apply {
            text = getString(R.string.turn_list_title)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@MainActivity, 12f))
        })

        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        upcoming.forEachIndexed { idx, step ->
            val isNext = idx == 0
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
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
                    if (step.street.isNotBlank()) {
                        addView(TextView(this@MainActivity).apply {
                            text = step.street
                            setTextColor(pal.textSecondary)
                            textSize = 12f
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
        root.addView(ScrollView(this).apply {
            addView(listCol)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this, 360f)))
        sheet.setContentView(root)
        sheet.show()
    }

    private fun showIncidentSheet(inc: TrafficIncident) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val amberCol = ContextCompat.getColor(this, R.color.sahl_traffic_amber)

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = if (inc.roadName.isNotBlank()) "${getString(R.string.incident_card_title)} · ${inc.roadName}"
                else getString(R.string.incident_card_title)
                setTextColor(amberCol)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            addView(TextView(this@MainActivity).apply {
                text = inc.description
                setTextColor(pal.textPrimary)
                textSize = 15f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 6f))
            })
            if (inc.delaySeconds >= 60) {
                addView(TextView(this@MainActivity).apply {
                    text = getString(R.string.incident_delay_fmt, inc.delaySeconds / 60)
                    setTextColor(pal.textSecondary)
                    textSize = 13f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
            }
        }
        sheet.setContentView(root)
        sheet.show()
    }

    private fun showAddStopSheet(initialCategory: String?) {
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

        fun loadCategory(query: String) {
            if (!isNetworkOnline) {
                statusText.text = getString(R.string.offline_requires_internet)
                resultsBox.removeAllViews()
                return
            }
            statusText.text = getString(R.string.update_checking)
            resultsBox.removeAllViews()
            lifecycleScope.launch {
                val res = app.navEngine.searchStopsAlongRoute(query)
                res.onSuccess { stops ->
                    resultsBox.removeAllViews()
                    if (stops.isEmpty()) {
                        statusText.text = getString(R.string.no_results)
                        return@onSuccess
                    }
                    statusText.text = ""
                    val shown = stops.take(6)
                    shown.forEachIndexed { idx, stop ->
                        val row = buildPlaceRow(stop, isFav = false)
                        row.setOnClickListener {
                            app.navEngine.addWaypointStop(stop)
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.stop_added_fmt, stop.name),
                                Toast.LENGTH_SHORT
                            ).show()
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

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.add_stop_title)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 12f))
            })

            val categories = listOf(
                getString(R.string.chip_mosque) to "mosque",
                getString(R.string.chip_fuel) to "petrol station",
                getString(R.string.stop_pharmacy) to "pharmacy",
                getString(R.string.stop_coffee) to "coffee"
            )
            val chipRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            categories.forEach { (label, query) ->
                chipRow.addView(Chip(this@MainActivity).apply {
                    text = label
                    setTextColor(textDark)
                    chipBackgroundColor = ColorStateList.valueOf(pal.emerald)
                    chipStrokeColor = ColorStateList.valueOf(pal.gold)
                    chipStrokeWidth = dp(this@MainActivity, 1f).toFloat()
                    setOnClickListener { loadCategory(query) }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(this@MainActivity, 8f) })
            }
            addView(android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            })
            addView(statusText)
            addView(ScrollView(this@MainActivity).apply { addView(resultsBox) })
        }

        sheet.setContentView(root)
        sheet.show()
        loadCategory(initialCategory ?: "mosque")
    }

    private fun showParkingSheet(parked: ParkedCar) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val dist = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, parked.point).toInt()
        val timeStr = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
            .format(java.util.Date(parked.savedAtMillis))

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.chip_parking)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            addView(TextView(this@MainActivity).apply {
                val distStr = Formatters.formatDistance(this@MainActivity, dist)
                val savedStr = getString(R.string.parking_saved_at_fmt, timeStr)
                text = if (parked.address.isNotBlank()) "$distStr · $savedStr · ${parked.address}"
                else "$distStr · $savedStr"
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 16f))
            })
            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.parking_route_back)
                setIconResource(R.drawable.ic_nav_arrow)
                iconTint = ColorStateList.valueOf(pal.gold)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@MainActivity, 14f)
                minHeight = dp(this@MainActivity, 48f)
                setOnClickListener {
                    sheet.dismiss()
                    app.navEngine.previewRouteTo(
                        PlaceResult(
                            id = "parked_car",
                            name = getString(R.string.chip_parking),
                            address = parked.address,
                            point = parked.point
                        )
                    )
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 10f), 0, 0)
            }
            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.parking_update_here)
                setBackgroundColor(pal.innerBg)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
                    app.navEngine.saveParkedCarHere()
                    refreshParkingChip()
                    Toast.makeText(this@MainActivity, R.string.parking_saved_toast, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 8f) })

            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.clear_search)
                setBackgroundColor(pal.innerBg)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_traffic_red))
                strokeColor = ColorStateList.valueOf(pal.stroke)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
                    app.savedPlaces.parkedCar = null
                    refreshParkingChip()
                    Toast.makeText(this@MainActivity, R.string.parking_cleared_toast, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(row)
        }
        sheet.setContentView(root)
        sheet.show()
    }

    private fun refreshParkingChip() {
        val hasParked = app.savedPlaces.parkedCar != null
        chipMyCar.visibility = if (hasParked) View.VISIBLE else View.GONE
        chipParking.text = getString(if (hasParked) R.string.chip_parking else R.string.chip_save_parking)
    }

    private fun shareActiveEta() {
        val st = app.navEngine.state.value
        val destName = st.route?.destination?.name ?: return
        val arrivalClock = Formatters.formatArrivalClock(st.remainingTimeSeconds)
        val durationStr = Formatters.formatDuration(this, st.remainingTimeSeconds)
        val text = getString(R.string.share_eta_text_fmt, destName, arrivalClock, durationStr)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }, getString(R.string.share_eta_btn)))
    }

    private fun observeNavState() {
        lifecycleScope.launch {
            app.navEngine.state.collectLatest { st ->
                if (!isFinishing && !isDestroyed) {
                    renderState(st)
                }
            }
        }
    }

    private fun renderState(st: NavState) {
        st.errorMessage?.let { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            app.navEngine.clearError()
        }

        val pal = palette()
        val trafficTint = if (st.showTraffic) pal.gold else pal.textSecondary
        btnTraffic.imageTintList = ColorStateList.valueOf(trafficTint)

        btnVoice.setImageResource(if (st.voiceMuted) R.drawable.ic_voice_off else R.drawable.ic_voice)
        val voiceTint = if (st.voiceMuted) {
            if (pal.isDark) R.color.sahl_muted_dark else R.color.sahl_muted_light
        } else {
            R.color.sahl_warm_gold
        }
        btnVoice.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, voiceTint))

        val isNav = st.mode == NavMode.NAVIGATING || st.mode == NavMode.ARRIVED
        val isPreview = st.mode == NavMode.PREVIEW
        val isArrivedSummary = st.mode == NavMode.ARRIVED && st.tripSummary != null
        val modeChanged = st.mode != lastRenderedMode
        lastRenderedMode = st.mode

        if (modeChanged) {
            NavHudTransitionHelper.beginSafeModeTransition(topOverlayContainer, bottomOverlayContainer)
        }

        // Keep screen awake during active turn-by-turn navigation
        if (st.mode == NavMode.NAVIGATING) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            stopPassiveLocation()
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            autoRecenterJob?.cancel()
            if (!isPassiveLocationRunning) {
                startPassiveLocation()
            }
        }

        exploreTopGroup.visibility = if (isNav) View.GONE else View.VISIBLE
        quickChipsScroll.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        // Keep the right-edge dock & recenter FAB off the route and destination pin while previewing.
        mapControlDockCard.visibility = if (isPreview) View.GONE else View.VISIBLE
        btnTraffic.visibility = if (isPreview) View.GONE else View.VISIBLE
        btnReportHazard.visibility = if (isPreview || st.mode == NavMode.ARRIVED) View.GONE else View.VISIBLE
        // Only show fabRecenter in EXPLORE mode; active navigation uses the single btnRecenterPill.
        fabRecenter.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        navTopGroup.visibility = if (isNav) View.VISIBLE else View.GONE
        NavHudTransitionHelper.setExploreSheetVisible(
            exploreBottomSheet,
            exploreSheetBehavior,
            st.mode == NavMode.EXPLORE
        )
        bottomCard.visibility = if (st.mode == NavMode.EXPLORE) View.GONE else View.VISIBLE
        arrivedSummaryGroup.visibility = if (isArrivedSummary) View.VISIBLE else View.GONE
        navBottomGroup.visibility = if ((isPreview || isNav) && !isArrivedSummary) View.VISIBLE else View.GONE
        previewOptionsScroll.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnVoice.visibility = if (isNav) View.VISIBLE else View.GONE
        btnAddStop.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
        btnOverview.visibility = if (isNav) View.VISIBLE else View.GONE

        divDock1.visibility = if (btnTraffic.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock2.visibility = if (btnVoice.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock3.visibility = if (btnAddStop.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock4.visibility = if (btnOverview.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        divDock5.visibility = if (btnReportHazard.visibility == View.VISIBLE) View.VISIBLE else View.GONE

        tripTrafficBar.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
        btnSimulateRoute.visibility = if (isPreview) View.VISIBLE else View.GONE
        btnShareEta.visibility = if (st.mode == NavMode.NAVIGATING) View.VISIBLE else View.GONE
        speedCard.visibility = if (isNav) View.VISIBLE else View.GONE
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
            tvArrivedStats.text = getString(
                R.string.arrived_stats_fmt,
                Formatters.formatDistance(this, arrivedSummary.distanceMeters),
                Formatters.formatDuration(this, arrivedSummary.elapsedSeconds)
            )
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
            val isDelayed = st.trafficDelaySeconds >= 120
            val delayColor = ContextCompat.getColor(
                this,
                if (isDelayed) R.color.sahl_traffic_amber else R.color.sahl_traffic_green
            )
            tvTrafficBadge.setTextColor(delayColor)
            tvTrafficBadge.background = roundedDrawable(
                fillColor = if (isDelayed) 0x22F59E0B else 0x2210B981,
                radiusDp = 10f,
                context = this
            )
            tvEtaSub.text = "${Formatters.formatDistance(this, st.remainingDistanceMeters)} · ${Formatters.formatArrivalClock(st.remainingTimeSeconds)}"

            btnStartOrEnd.text = getString(if (isPreview) R.string.start_navigation else R.string.end_navigation)
            btnStartOrEnd.icon = if (isPreview) ContextCompat.getDrawable(this, R.drawable.ic_nav_arrow) else null
            btnStartOrEnd.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (isPreview) R.color.sahl_deep_emerald else R.color.sahl_traffic_red)
            )

            // Rich alternative route selector cards in Preview mode
            if (isPreview && st.alternatives.size > 1) {
                altRoutesScroll.visibility = View.VISIBLE
                altRoutesContainer.removeAllViews()
                val fastestSec = st.alternatives.minOf { it.travelTimeSeconds }
                st.alternatives.forEachIndexed { idx, alt ->
                    val selected = idx == st.selectedRouteIndex
                    val deltaMin = ((alt.travelTimeSeconds - fastestSec) / 60).coerceAtLeast(0)
                    val card = MaterialCardView(this).apply {
                        radius = dp(this@MainActivity, 14f).toFloat()
                        setCardBackgroundColor(if (selected) pal.emerald else pal.innerBg)
                        strokeColor = if (selected) pal.gold else pal.hairline
                        strokeWidth = dp(this@MainActivity, if (selected) 1.5f else 1f)
                        cardElevation = if (selected) dp(this@MainActivity, 4f).toFloat() else 0f
                        attachSahlPressSpring()
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            app.navEngine.selectAlternativeRoute(idx)
                        }
                    }
                    val inner = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 8f), dp(this@MainActivity, 12f), dp(this@MainActivity, 8f))
                        val topRow = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(TextView(this@MainActivity).apply {
                                text = Formatters.formatDuration(this@MainActivity, alt.travelTimeSeconds)
                                setTextColor(if (selected) ContextCompat.getColor(this@MainActivity, R.color.sahl_text_dark) else pal.textPrimary)
                                textSize = 14.5f
                                setTypeface(typeface, Typeface.BOLD)
                            })
                            val badgeText = if (idx == 0) getString(R.string.route_fastest)
                            else if (deltaMin > 0) getString(R.string.route_slower_fmt, deltaMin)
                            else ""
                            if (badgeText.isNotEmpty()) {
                                addView(TextView(this@MainActivity).apply {
                                    text = badgeText
                                    setTextColor(if (idx == 0) pal.gold else pal.textSecondary)
                                    textSize = 11f
                                    setTypeface(typeface, Typeface.BOLD)
                                    setPadding(dp(this@MainActivity, 6f), 0, 0, 0)
                                })
                            }
                        }
                        addView(topRow)
                        addView(TextView(this@MainActivity).apply {
                            text = Formatters.formatDistance(this@MainActivity, alt.lengthMeters)
                            setTextColor(if (selected) 0xFFD6EAE2.toInt() else pal.textSecondary)
                            textSize = 12f
                            setPadding(0, dp(this@MainActivity, 2f), 0, 0)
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
            }
        }

        if (isNav) {
            tripTrafficBar.update(st.route, st.traversedPointIndex)
            tvSpeed.text = st.speedKmh.toString()
            tvSpeed.setTextColor(
                if (st.isOverSpeedLimit) ContextCompat.getColor(this, R.color.sahl_traffic_red) else pal.textPrimary
            )
            speedCard.strokeColor = if (st.isOverSpeedLimit) {
                ContextCompat.getColor(this, R.color.sahl_traffic_red)
            } else {
                pal.hairline
            }
            val limit = st.currentSpeedLimitKmh
            if (limit != null) {
                tvSpeedLimit.visibility = View.VISIBLE
                tvSpeedLimit.text = limit.toString()
            } else {
                tvSpeedLimit.visibility = View.GONE
            }

            val step = st.currentStep
            ivManeuverIcon.setImageResource(Formatters.maneuverIconRes(step?.maneuver))
            tvTurnDistance.text = if (st.mode == NavMode.ARRIVED) getString(R.string.arrived)
                else Formatters.formatDistance(this, st.distanceToNextStepMeters)
            tvTurnInstruction.text = when {
                st.isRerouting -> getString(R.string.rerouting)
                st.mode == NavMode.ARRIVED -> st.route?.destination?.name.orEmpty()
                else -> Formatters.formatStepInstruction(this, step)
            }

            val next = st.nextStep
            if (next != null && st.mode == NavMode.NAVIGATING) {
                thenRow.visibility = View.VISIBLE
                ivThenManeuverIcon.setImageResource(Formatters.maneuverIconRes(next.maneuver))
                tvThenInstruction.text = "${getString(R.string.then_prefix)}: ${Formatters.formatStepInstruction(this, next)}"
            } else {
                thenRow.visibility = View.GONE
            }

            renderLaneGuidance(if (st.mode == NavMode.NAVIGATING) step?.lanes.orEmpty() else emptyList())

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

            val inc = st.upcomingIncident
            if (inc != null && st.mode == NavMode.NAVIGATING) {
                incidentBannerCard.visibility = View.VISIBLE
                tvIncidentBanner.text = inc.description
            } else {
                incidentBannerCard.visibility = View.GONE
            }

            val rep = st.upcomingReport
            if (rep != null && st.mode == NavMode.NAVIGATING) {
                reportAlertCard.visibility = View.VISIBLE
                ivReportAlertIcon.setImageResource(hazardIconRes(rep.kind))
                tvReportAlertTitle.text = getString(
                    R.string.report_banner_fmt,
                    app.navEngine.hazardLabel(rep.kind),
                    st.distanceToUpcomingReportMeters ?: 0
                )
            } else {
                reportAlertCard.visibility = View.GONE
            }

            val faster = st.fasterRoute
            if (faster != null && st.mode == NavMode.NAVIGATING) {
                fasterRouteCard.visibility = View.VISIBLE
                tvFasterRouteLabel.text = faster.summaryLabel
            } else {
                fasterRouteCard.visibility = View.GONE
            }
        } else {
            laneGuidanceRow.visibility = View.GONE
            reportAlertCard.visibility = View.GONE
            fasterRouteCard.visibility = View.GONE
        }

        // Smooth 60fps puck interpolation + route, road report & incident layers update
        val useCompass = bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)
        val compass = lastCompassBearing
        val effectiveBearing = if (useCompass && compass != null) {
            compass
        } else {
            st.bearingDegrees
        }
        val upcomingManeuverPoint = if (isNav) {
            st.currentStep?.takeIf {
                it.maneuver != ManeuverKind.ARRIVE && it.maneuver != ManeuverKind.DEPART
            }?.point
        } else null
        navFrameLoop.onLocationFix(
            target = st.displayLocation,
            targetBearing = effectiveBearing,
            targetAccuracy = st.accuracyMeters,
            speedKmh = st.speedKmh.toFloat(),
            routePoints = st.route?.points,
            hintSegmentIndex = st.traversedPointIndex,
            isActiveNav = isNav
        )
        runCatching {
            map?.getStyle { style ->
                if (isFinishing || isDestroyed) return@getStyle
                MapRouteRenderer.updateIncidents(style, st.incidents)
                MapRouteRenderer.updateRoadReports(style, st.roadReports)
                MapRouteRenderer.updateRoute(
                    style = style,
                    route = st.route,
                    alternatives = if (isPreview) st.alternatives else emptyList(),
                    selectedIndex = st.selectedRouteIndex,
                    traversedPointIndex = st.traversedPointIndex
                )
                MapRouteRenderer.updateTurnArrow(
                    style = style,
                    maneuverPoint = upcomingManeuverPoint,
                    distanceToStepMeters = st.distanceToNextStepMeters,
                    hintSegmentIndex = st.traversedPointIndex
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

    private fun renderLaneGuidance(lanes: List<LaneHint>) {
        laneGuidanceRow.removeAllViews()
        if (lanes.isEmpty()) {
            laneGuidanceRow.visibility = View.GONE
            return
        }
        laneGuidanceRow.visibility = View.VISIBLE
        val goldCol = ContextCompat.getColor(this, R.color.sahl_warm_gold)
        val dimCol = 0x77FFFFFF
        val boxPx = dp(this, 28f)
        val padPx = dp(this, 4f)
        val marginPx = dp(this, 3f)
        lanes.forEach { hint ->
            val arrow = hint.directions.firstOrNull() ?: LaneArrow.STRAIGHT
            val iconRes = when (arrow) {
                LaneArrow.LEFT -> R.drawable.ic_maneuver_left
                LaneArrow.RIGHT -> R.drawable.ic_maneuver_right
                LaneArrow.SLIGHT_LEFT -> R.drawable.ic_maneuver_slight_left
                LaneArrow.SLIGHT_RIGHT -> R.drawable.ic_maneuver_slight_right
                LaneArrow.UTURN -> R.drawable.ic_maneuver_uturn
                LaneArrow.STRAIGHT -> R.drawable.ic_maneuver_straight
            }
            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (hint.recommended) goldCol else dimCol)
                background = roundedDrawable(
                    fillColor = if (hint.recommended) 0x33D4A359 else 0x16FFFFFF,
                    radiusDp = 8f,
                    context = this@MainActivity
                )
                setPadding(padPx, padPx, padPx, padPx)
            }
            laneGuidanceRow.addView(iv, LinearLayout.LayoutParams(boxPx, boxPx).apply {
                marginStart = marginPx
                marginEnd = marginPx
            })
        }
    }

    private fun hazardIconRes(kind: HazardKind): Int = when (kind) {
        HazardKind.ACCIDENT -> R.drawable.ic_warning
        HazardKind.TRAFFIC_JAM -> R.drawable.ic_traffic
        HazardKind.POLICE -> R.drawable.ic_police
        HazardKind.SPEED_CAMERA -> R.drawable.ic_speed_camera
        HazardKind.HAZARD -> R.drawable.ic_report
        HazardKind.ROADWORK -> R.drawable.ic_roadwork
    }

    private fun showReportHazardSheet() {
        val sheet = BottomSheetDialog(this)
        val pal = palette()

        val root = createSheetRoot(this, pal).apply {
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.report_hazard_title)
                setTextColor(if (pal.isDark) pal.gold else pal.emerald)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@MainActivity, 14f))
            })
        }

        val grid = GridLayout(this).apply {
            columnCount = 2
            rowCount = 3
        }
        val items = listOf(
            Triple(HazardKind.ACCIDENT, R.string.hazard_accident, 0x30EF4444),
            Triple(HazardKind.TRAFFIC_JAM, R.string.hazard_jam, 0x30F59E0B),
            Triple(HazardKind.POLICE, R.string.hazard_police, 0x302563EB),
            Triple(HazardKind.SPEED_CAMERA, R.string.hazard_speed_camera, 0x30DB2777),
            Triple(HazardKind.HAZARD, R.string.hazard_road, 0x30EA580C),
            Triple(HazardKind.ROADWORK, R.string.hazard_roadwork, 0x30D97706)
        )

        items.forEach { (kind, labelRes, haloColor) ->
            val tileCard = MaterialCardView(this).apply {
                radius = dp(this@MainActivity, 16f).toFloat()
                setCardBackgroundColor(pal.innerBg)
                strokeColor = pal.stroke
                strokeWidth = dp(this@MainActivity, 1f)
                cardElevation = 0f
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    app.navEngine.reportHazard(kind)
                    Toast.makeText(this@MainActivity, R.string.report_thanks, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 14f), dp(this@MainActivity, 10f), dp(this@MainActivity, 14f))
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(hazardIconRes(kind))
                    background = roundedDrawable(haloColor, 22f, this@MainActivity)
                    val p = dp(this@MainActivity, 10f)
                    setPadding(p, p, p, p)
                }, LinearLayout.LayoutParams(dp(this@MainActivity, 44f), dp(this@MainActivity, 44f)))
                addView(TextView(this@MainActivity).apply {
                    text = getString(labelRes)
                    setTextColor(pal.textPrimary)
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(this@MainActivity, 8f), 0, 0)
                })
            }
            tileCard.addView(inner)
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                val m = dp(this@MainActivity, 5f)
                setMargins(m, m, m, m)
            }
            grid.addView(tileCard, lp)
        }
        root.addView(grid)
        sheet.setContentView(root)
        sheet.show()
    }

    private fun updateMapPadding(isNav: Boolean) {
        val mlMap = map ?: return
        val st = app.navEngine.state.value
        val pad = NavHudTransitionHelper.computeMapPadding(
            mode = st.mode,
            topOverlayHeight = topOverlayContainer.height,
            bottomOverlayHeight = bottomOverlayContainer.height,
            rootHeight = rootContainer.height,
            mapHeight = mapView.height,
            sheetTop = exploreBottomSheet.top,
            navBarBottomInset = navBarBottomInset,
            dp96 = dp(this, 96f)
        )
        val sheetState = exploreSheetBehavior?.state ?: -1
        val key = "$isNav:$sheetState:${pad[1]}:${pad[3]}"
        if (key == lastPaddingKey) return
        lastPaddingKey = key
        runCatching { mlMap.moveCamera(CameraUpdateFactory.paddingTo(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())) }
    }

    private fun isSystemDarkMode(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun applyMapStyle(force: Boolean = false) {
        val mlMap = map ?: return
        val theme = app.prefs.mapTheme
        val labelLang = app.prefs.labelLanguage
        val showTraffic = app.navEngine.state.value.showTraffic
        val key = app.prefs.tomtomApiKey
        if (!force && theme == lastAppliedTheme && labelLang == lastAppliedLabelLang &&
            showTraffic == lastAppliedTraffic && key == lastAppliedKey
        ) return
        lastAppliedTheme = theme
        lastAppliedLabelLang = labelLang
        lastAppliedTraffic = showTraffic
        lastAppliedKey = key

        val resolvedDark = SahlMapStyles.resolveTheme(theme, isSystemDarkMode()) == SahlMapStyles.MapTheme.DOHA_DUSK
        applyUiPalette(resolvedDark)

        val styleJson = SahlMapStyles.buildStyleJson(
            theme = theme,
            showTraffic = showTraffic,
            tomtomApiKey = key,
            labelLanguage = labelLang,
            systemDarkMode = isSystemDarkMode()
        )
        runCatching {
            mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
                if (isFinishing || isDestroyed || !style.isFullyLoaded) return@setStyle
                runCatching {
                    val st = app.navEngine.state.value
                    val avStyle = app.prefs.navAvatarStyle
                    val avColor = app.prefs.navAvatarColor
                    lastAppliedAvatarStyle = avStyle
                    lastAppliedAvatarColor = avColor
                    MapRouteRenderer.updateAvatarAppearance(style, avStyle, avColor)
                    MapRouteRenderer.updateIncidents(style, st.incidents)
                    MapRouteRenderer.updateRoadReports(style, st.roadReports)
                    MapRouteRenderer.updateUserLocation(style, st.displayLocation, st.bearingDegrees, st.accuracyMeters)
                    MapRouteRenderer.updateRoute(
                        style = style,
                        route = st.route,
                        alternatives = if (st.mode == NavMode.PREVIEW) st.alternatives else emptyList(),
                        selectedIndex = st.selectedRouteIndex,
                        traversedPointIndex = st.traversedPointIndex
                    )
                    refreshIncidentsForVisibleBounds(force = false)
                }
            }
        }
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
            map?.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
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
            map?.animateCamera(
                CameraUpdateFactory.newLatLngBounds(builder.build(), side, top, side, bottom),
                650
            )
        }
    }

    private fun jumpToBounds(bounds: LatLngBounds) {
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
            mlMap.animateCamera(
                CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom),
                650
            )
        }
    }

    private fun handleJumpIntent(intent: Intent?) {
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
            if (SearchLinkResolver.looksLikeMapLink(urlText)) {
                resolveAndOpenSharedLocation(urlText)
                return
            }
        }
        if (action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ?: return
            intent.removeExtra(Intent.EXTRA_TEXT)
            resolveAndOpenSharedLocation(sharedText)
        }
    }

    private fun resolveAndOpenSharedLocation(rawText: String) {
        val ctx = buildSearchContext()
        val offlinePoint = SearchCoordinateHelper.parseCoordinates(rawText, ctx.biasPoint)
        if (offlinePoint != null) {
            val pinned = SearchCoordinateHelper.buildExactCoordPlace(offlinePoint, ctx.exactCoordTitle)
            openResolvedPlaceCard(pinned)
            return
        }
        if (SearchLinkResolver.looksLikeMapLink(rawText) || rawText.trim().length >= 2) {
            Toast.makeText(this, R.string.shared_link_resolving, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val resolved = SearchLinkResolver.resolve(rawText, ctx.biasPoint)
                val targetPlace = when (resolved) {
                    is LinkResolution.ExactCoordinate -> SearchCoordinateHelper.buildExactCoordPlace(
                        point = resolved.point,
                        title = resolved.label ?: ctx.exactCoordTitle
                    )
                    is LinkResolution.FallbackQuery -> {
                        val update = federatedSearch.search(resolved.query, ctx)
                        update.results.firstOrNull()
                    }
                    null -> {
                        val update = federatedSearch.search(rawText.trim(), ctx)
                        update.results.firstOrNull()
                    }
                }
                if (targetPlace != null) {
                    openResolvedPlaceCard(targetPlace)
                } else {
                    Toast.makeText(this@MainActivity, R.string.shared_link_unresolved, Toast.LENGTH_SHORT).show()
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
            app.navEngine.onLocationUpdate(
                point = GeoPoint(last.latitude, last.longitude),
                bearingDeg = if (last.hasBearing() && last.bearing.isFinite()) last.bearing else 0f,
                speedMps = if (last.hasSpeed() && last.speed.isFinite()) last.speed else 0f,
                accuracyMeters = if (last.hasAccuracy() && last.accuracy.isFinite()) last.accuracy else 15f
            )
        }
        val gpsOn = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        val netOn = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
        // Always listen to GPS (even when disabled) so onProviderEnabled fires and tracking recovers.
        val gpsReg = runCatching {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 3f, this)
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
        if (app.navEngine.state.value.mode != NavMode.NAVIGATING) startPassiveLocation()
    }

    private fun showGpsOffBanner() {
        if (isFinishing || isDestroyed) return
        if (gpsOffSnackbar?.isShownOrQueued == true) return
        runCatching {
            gpsOffSnackbar = Snackbar.make(
                rootContainer, R.string.gps_off_banner, Snackbar.LENGTH_INDEFINITE
            ).setAction(R.string.gps_off_action) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            }.also { it.show() }
        }
    }

    private fun dismissGpsOffBanner() {
        gpsOffSnackbar?.dismiss()
        gpsOffSnackbar = null
    }

    override fun onProviderEnabled(provider: String) {
        restartPassiveLocation()
    }

    override fun onProviderDisabled(provider: String) {
        restartPassiveLocation()
    }

    override fun onLocationChanged(location: Location) {
        if (app.navEngine.state.value.mode == NavMode.NAVIGATING) return
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        app.navEngine.onLocationUpdate(
            point = GeoPoint(location.latitude, location.longitude),
            bearingDeg = if (location.hasBearing() && location.bearing.isFinite()) location.bearing else 0f,
            speedMps = if (location.hasSpeed() && location.speed.isFinite()) location.speed else 0f,
            accuracyMeters = if (location.hasAccuracy() && location.accuracy.isFinite()) location.accuracy else 15f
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
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                offlineBannerCard.visibility = if (online) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
        registerNetworkCallback()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        compassProvider.start()
        chipPreviewAvoidTolls.isChecked = app.prefs.avoidTolls
        chipPreviewAvoidHighways.isChecked = app.prefs.avoidHighways
        applyMapStyle()
        val avStyle = app.prefs.navAvatarStyle
        val avColor = app.prefs.navAvatarColor
        if (avStyle != lastAppliedAvatarStyle || avColor != lastAppliedAvatarColor) {
            lastAppliedAvatarStyle = avStyle
            lastAppliedAvatarColor = avColor
            map?.getStyle { style ->
                MapRouteRenderer.updateAvatarAppearance(style, avStyle, avColor)
            }
        }
        recentsDirty = true
        if (app.navEngine.state.value.mode == NavMode.EXPLORE) {
            refreshRecents()
            recentsDirty = false
        }
        if (app.navEngine.state.value.mode != NavMode.NAVIGATING) {
            startPassiveLocation()
        }
    }

    override fun onPause() {
        super.onPause()
        compassProvider.stop()
        autoRecenterJob?.cancel()
        navFrameLoop.cancel()
        mapView.onPause()
    }

    override fun onStop() {
        super.onStop()
        unregisterNetworkCallback()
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

    override fun onDestroy() {
        activeOfflineDownload?.cancel()
        activeOfflineDownload = null
        unregisterNetworkCallback()
        stopPassiveLocation()
        dismissGpsOffBanner()
        super.onDestroy()
        autoRecenterJob?.cancel()
        navFrameLoop.cancel()
        mapView.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    companion object {
        private const val EXPLORE_TILT_DEG = 40.0
        private const val AUTO_RECENTER_DELAY_MS = 8_000L
        const val EXTRA_JUMP_BOUNDS = "extra_jump_bounds"
    }
}
