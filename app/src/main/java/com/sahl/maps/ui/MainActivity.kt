package com.sahl.maps.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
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
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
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

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var app: SahlMapsApp
    private lateinit var mapView: MapView
    private var map: MapLibreMap? = null
    private var locationManager: LocationManager? = null
    private var isPassiveLocationRunning = false
    private var gpsOffSnackbar: Snackbar? = null

    private var followUser = true
    private var isOverviewMode = false
    private var isExploreCollapsed = false
    private var lastFittedRouteId: Long = -1L
    private var lastRenderedMode: NavMode? = null
    private var recentsDirty = true
    private var lastPaddingKey: String? = null
    private var searchJob: Job? = null
    private var autoRecenterJob: Job? = null

    private var lastAppliedTheme: SahlMapStyles.MapTheme? = null
    private var lastAppliedLabelLang: MapsPrefs.LabelLanguage? = null
    private var lastAppliedTraffic: Boolean? = null
    private var lastAppliedKey: String? = null
    private var currentPalette: SahlUiPalette? = null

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

    private fun palette(): SahlUiPalette =
        currentPalette ?: SahlUiPalette.of(this, isSystemDarkMode()).also { currentPalette = it }

    private val puckAnimator = SmoothPuckAnimator { point, bearing, accuracy ->
        map?.getStyle { style ->
            MapRouteRenderer.updateUserLocation(style, point, bearing, accuracy)
        }
    }

    private lateinit var rootContainer: ViewGroup
    private lateinit var topOverlayContainer: View
    private lateinit var bottomOverlayContainer: View
    private lateinit var exploreTopGroup: View
    private lateinit var searchBarCard: MaterialCardView
    private lateinit var searchSettingsDivider: View
    private lateinit var btnSettings: ImageButton
    private lateinit var quickChipsScroll: View
    private lateinit var chipHome: Chip
    private lateinit var chipWork: Chip
    private lateinit var chipMosque: Chip
    private lateinit var chipFuel: Chip
    private lateinit var chipCoffee: Chip
    private lateinit var chipPharmacy: Chip
    private lateinit var navTopGroup: View
    private lateinit var maneuverBannerCard: View
    private lateinit var exploreBottomGroup: View
    private lateinit var exploreHandleHeader: View
    private lateinit var tvRecentTitle: TextView
    private lateinit var ivExploreChevron: ImageView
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
                searchInput.setText(spoken)
                searchInput.setSelection(spoken.length)
                runSearch(spoken, showErrorToast = true)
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
        compassProvider = CompassHeadingProvider(this) { heading ->
            lastCompassBearing = heading
            val st = app.navEngine.state.value
            if (bearingSelector.shouldUseCompass(st.speedKmh, st.isSimulating, compassFollowMode)) {
                puckAnimator.updateBearingImmediate(heading)
            }
        }
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mlMap ->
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

        setupControls()
        observeNavState()
        requestLocationIfNeeded()
        handleGeoIntent(intent)
        handleJumpIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleGeoIntent(intent)
        handleJumpIntent(intent)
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
        exploreBottomGroup = findViewById(R.id.exploreBottomGroup)
        exploreHandleHeader = findViewById(R.id.exploreHandleHeader)
        tvRecentTitle = findViewById(R.id.tvRecentTitle)
        ivExploreChevron = findViewById(R.id.ivExploreChevron)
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
    }

    private fun applyEdgeToEdgeInsets() {
        val dp14 = dp(this, 14f)
        val dp16 = dp(this, 16f)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topOverlayContainer.setPaddingRelative(bars.left + dp14, bars.top + dp14, bars.right + dp14, 0)
            bottomOverlayContainer.setPaddingRelative(
                bars.left + dp14, 0, bars.right + dp14, maxOf(bars.bottom, ime.bottom) + dp16
            )
            insets
        }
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
            pal.stroke
        }
        searchBarCard.setCardBackgroundColor(pal.glassSurface)
        searchBarCard.strokeColor = focusStroke
        searchSettingsDivider.setBackgroundColor(pal.divider)
        searchInput.setTextColor(pal.textPrimary)
        searchInput.setHintTextColor(pal.textSecondary)
        btnClearSearch.imageTintList = ColorStateList.valueOf(pal.textSecondary)
        btnSettings.imageTintList = ColorStateList.valueOf(pal.textSecondary)

        val quickChips = listOf(chipHome, chipWork, chipFuel, chipCoffee, chipPharmacy, chipParking)
        quickChips.forEach { chip ->
            chip.chipBackgroundColor = ColorStateList.valueOf(pal.chipBg)
            chip.chipStrokeColor = ColorStateList.valueOf(pal.stroke)
            chip.setTextColor(pal.textPrimary)
        }
        chipPreviewAvoidTolls.chipBackgroundColor = ColorStateList.valueOf(pal.innerBg)
        chipPreviewAvoidTolls.chipStrokeColor = ColorStateList.valueOf(pal.stroke)
        chipPreviewAvoidTolls.setTextColor(pal.textPrimary)
        chipPreviewAvoidHighways.chipBackgroundColor = ColorStateList.valueOf(pal.innerBg)
        chipPreviewAvoidHighways.chipStrokeColor = ColorStateList.valueOf(pal.stroke)
        chipPreviewAvoidHighways.setTextColor(pal.textPrimary)

        searchResultsCard.setCardBackgroundColor(pal.glassSurface)
        searchResultsCard.strokeColor = pal.stroke

        mapControlDockCard.setCardBackgroundColor(pal.glassSurface)
        mapControlDockCard.strokeColor = pal.stroke
        fabCompass.backgroundTintList = ColorStateList.valueOf(pal.glassSurface)
        listOf(divDock1, divDock2, divDock3, divDock4, divDock5).forEach {
            it.setBackgroundColor(pal.divider)
        }

        speedCard.setCardBackgroundColor(pal.glassSurface)
        speedUnitUpdate(pal)

        bottomCard.setCardBackgroundColor(pal.glassSurface)
        bottomCard.strokeColor = pal.stroke
        arrivedDistCard.setCardBackgroundColor(pal.innerBg)
        arrivedDistCard.strokeColor = pal.stroke
        arrivedTimeCard.setCardBackgroundColor(pal.innerBg)
        arrivedTimeCard.strokeColor = pal.stroke
        tvArrivedDistance.setTextColor(pal.textPrimary)
        tvArrivedDuration.setTextColor(pal.textPrimary)

        prayerEtaPillCard.setCardBackgroundColor(pal.glassSurface)
        prayerEtaPillCard.strokeColor = pal.stroke
        incidentBannerCard.setCardBackgroundColor(pal.glassSurface)
        offlineBannerCard.setCardBackgroundColor(pal.glassSurface)
        reportAlertCard.setCardBackgroundColor(pal.glassSurface)
        tvReportAlertTitle.setTextColor(pal.textPrimary)
        btnReportNotThere.setTextColor(pal.textSecondary)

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
            speedCard.strokeColor = pal.stroke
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
            }

            override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
            override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                scheduleAutoRecenterIfNavigating()
            }
        })

        mlMap.addOnCameraMoveListener {
            val bearing = mlMap.cameraPosition.bearing.toFloat()
            val showCompass = abs(bearing) > 2f && abs(bearing - 360f) > 2f
            fabCompass.visibility = if (showCompass) View.VISIBLE else View.GONE
            if (showCompass) {
                fabCompass.rotation = -bearing
            }
        }

        mlMap.addOnCameraIdleListener {
            refreshIncidentsForVisibleBounds(force = false)
        }

        // Tap an incident marker OR an inactive alternative route directly on the map
        mlMap.addOnMapClickListener { latLng ->
            hideKeyboard()
            val tapPt = GeoPoint(latLng.latitude, latLng.longitude)
            val st = app.navEngine.state.value

            // Check incident markers first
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

        // Long-press anywhere on the map to drop a pin & reverse geocode
        mlMap.addOnMapLongClickListener { latLng ->
            rootContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            hideKeyboard()
            val pinPoint = GeoPoint(latLng.latitude, latLng.longitude)
            mlMap.getStyle { style -> MapRouteRenderer.updateDroppedPin(style, pinPoint) }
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
        val bounds = mlMap.projection.visibleRegion.latLngBounds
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
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun setupControls() {
        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Gold focus glow on search pill
        searchInput.setOnFocusChangeListener { _, hasFocus ->
            searchBarCard.strokeColor = if (hasFocus) {
                ContextCompat.getColor(this, R.color.sahl_stroke_gold_strong)
            } else {
                palette().stroke
            }
            searchBarCard.strokeWidth = dp(this, if (hasFocus) 1.5f else 1f)
        }

        // Debounced (300ms) live typeahead search + clear button
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                btnClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                searchJob?.cancel()
                if (q.trim().length < 2) {
                    searchResultsCard.visibility = View.GONE
                    searchProgress.visibility = View.GONE
                    return
                }
                searchJob = lifecycleScope.launch {
                    delay(300L)
                    runSearch(q, showErrorToast = false)
                }
            }
        })

        btnVoiceSearch.setOnClickListener {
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

        btnClearSearch.setOnClickListener {
            searchJob?.cancel()
            searchInput.text.clear()
            searchResultsCard.visibility = View.GONE
            searchProgress.visibility = View.GONE
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchJob?.cancel()
                runSearch(searchInput.text.toString(), showErrorToast = true)
                true
            } else false
        }

        // Collapsible / peekable Explore bottom sheet with smooth transition
        exploreHandleHeader.setOnClickListener {
            TransitionManager.beginDelayedTransition(rootContainer, AutoTransition().apply { duration = 220L })
            isExploreCollapsed = !isExploreCollapsed
            recentsContainer.visibility = if (isExploreCollapsed) View.GONE else View.VISIBLE
            ivExploreChevron.animate().rotation(if (isExploreCollapsed) 180f else 0f).setDuration(200L).start()
            updateMapPadding(isNav = false)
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
            if (home != null) app.navEngine.previewRouteTo(home)
            else Toast.makeText(this, R.string.set_home_hint, Toast.LENGTH_LONG).show()
        }

        chipWork.setOnClickListener {
            val work = app.savedPlaces.work
            if (work != null) app.navEngine.previewRouteTo(work)
            else Toast.makeText(this, R.string.set_home_hint, Toast.LENGTH_LONG).show()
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
            if (app.prefs.avoidTolls != checked) {
                app.prefs.avoidTolls = checked
                app.navEngine.recalculatePreviewIfActive()
            }
        }
        chipPreviewAvoidHighways.setOnCheckedChangeListener { _, checked ->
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
        btnSimPill.setOnClickListener { app.navEngine.stopSimulation() }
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
                    app.navEngine.startNavigation()
                }
                NavMode.NAVIGATING, NavMode.ARRIVED -> {
                    lastFittedRouteId = -1L
                    isOverviewMode = false
                    app.navEngine.stopNavigation()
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
            val (zoom, tilt) = GeoMath.speedAdaptiveCamera(st.speedKmh)
            centerOn(st.displayLocation, zoom = zoom, bearing = st.bearingDegrees, tilt = tilt)
        } else {
            centerOn(st.displayLocation, zoom = 15.0, bearing = 0f, tilt = 0.0)
        }
    }

    private fun updateRecenterPillVisibility() {
        val st = app.navEngine.state.value
        btnRecenterPill.visibility = if (!followUser && (st.mode == NavMode.NAVIGATING || st.mode == NavMode.EXPLORE)) {
            View.VISIBLE
        } else View.GONE
    }

    private fun runSearch(query: String, showErrorToast: Boolean) {
        if (query.isBlank()) return
        if (!isNetworkOnline) {
            if (showErrorToast) Toast.makeText(this, R.string.offline_requires_internet, Toast.LENGTH_LONG).show()
            return
        }
        if (app.prefs.tomtomApiKey.isBlank()) {
            if (showErrorToast) Toast.makeText(this, R.string.missing_api_key, Toast.LENGTH_LONG).show()
            return
        }
        searchProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val res = app.navEngine.searchPlaces(query)
            searchProgress.visibility = View.GONE
            res.onSuccess { results ->
                showSearchResults(results, showEmptyToast = showErrorToast)
            }.onFailure {
                if (showErrorToast) Toast.makeText(this@MainActivity, R.string.search_error, Toast.LENGTH_SHORT).show()
            }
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
        if (results.isEmpty()) {
            searchResultsCard.visibility = View.GONE
            if (showEmptyToast) Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show()
            return
        }
        val pal = palette()
        searchResultsCard.visibility = View.VISIBLE
        val shown = results.take(6)
        shown.forEachIndexed { idx, place ->
            val row = buildPlaceRow(place, isFav = app.savedPlaces.isFavorite(place))
            row.setOnClickListener {
                hideKeyboard()
                searchResultsCard.visibility = View.GONE
                recentsDirty = true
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
            val empty = TextView(this).apply {
                text = getString(R.string.no_recent_places)
                setTextColor(pal.textSecondary)
                textSize = 13f
                setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 8f), dp(this@MainActivity, 4f), dp(this@MainActivity, 4f))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            recentsContainer.addView(empty)
            return
        }

        val combined = favorites.take(3).map { it to true } + recents.take(3).map { it to false }
        combined.forEachIndexed { idx, (place, isFav) ->
            val row = buildPlaceRow(place, isFav = isFav)
            row.setOnClickListener { app.navEngine.previewRouteTo(place) }
            row.setOnLongClickListener { showPlaceActionSheet(place); true }
            recentsContainer.addView(row)
            if (idx < combined.lastIndex) {
                recentsContainer.addView(buildHairlineDivider(this, pal, startMarginDp = 60f))
            }
        }
    }

    private fun buildPlaceRow(place: PlaceResult, isFav: Boolean): View {
        val distMeters = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        return buildPlaceRow(this, palette(), place, distMeters, isFav)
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
            (layoutParams as LinearLayout.LayoutParams).apply {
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
     * Navigate, Favorite, Save as Home / Work, and Share.
     */
    private fun showPlaceActionSheet(place: PlaceResult) {
        val sheet = BottomSheetDialog(this)
        val pal = palette()
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val distMeters = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        val isFav = app.savedPlaces.isFavorite(place)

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
                setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 16f))
            })

            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_navigate)
                setIconResource(R.drawable.ic_nav_arrow)
                iconTint = ColorStateList.valueOf(pal.gold)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@MainActivity, 14f)
                minHeight = dp(this@MainActivity, 48f)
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
                strokeColor = ColorStateList.valueOf(pal.stroke)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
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
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(this@MainActivity, 8f) })

            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_share)
                setBackgroundColor(pal.innerBg)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                strokeWidth = dp(this@MainActivity, 1f)
                cornerRadius = dp(this@MainActivity, 14f)
                setOnClickListener {
                    val shareText = "${place.name}\nhttps://maps.google.com/?q=${place.point.lat},${place.point.lon}"
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }, place.name))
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
                strokeColor = ColorStateList.valueOf(pal.stroke)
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
                strokeColor = ColorStateList.valueOf(pal.stroke)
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

        sheet.setOnDismissListener {
            map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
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
                renderState(st)
            }
        }
    }

    private fun renderState(st: NavState) {
        st.errorMessage?.let { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            app.navEngine.clearError()
        }

        val pal = palette()
        val trafficTint = if (st.showTraffic) R.color.sahl_traffic_green else {
            if (pal.isDark) R.color.sahl_muted_dark else R.color.sahl_muted_light
        }
        btnTraffic.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, trafficTint))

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
            TransitionManager.beginDelayedTransition(rootContainer, AutoTransition().apply { duration = 220L })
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
        fabRecenter.visibility = if (isPreview) View.GONE else View.VISIBLE
        navTopGroup.visibility = if (isNav) View.VISIBLE else View.GONE
        exploreBottomGroup.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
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

        if (isArrivedSummary) {
            val summary = st.tripSummary!!
            tvArrivedTitle.text = getString(R.string.arrived_title_fmt, summary.destinationName)
            tvArrivedDistance.text = Formatters.formatDistance(this, summary.distanceMeters)
            tvArrivedDuration.text = Formatters.formatDuration(this, summary.elapsedSeconds)
            tvArrivedStats.text = getString(
                R.string.arrived_stats_fmt,
                Formatters.formatDistance(this, summary.distanceMeters),
                Formatters.formatDuration(this, summary.elapsedSeconds)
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
                        strokeColor = if (selected) pal.gold else pal.stroke
                        strokeWidth = dp(this@MainActivity, if (selected) 1.5f else 1f)
                        cardElevation = if (selected) dp(this@MainActivity, 4f).toFloat() else 0f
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
                pal.stroke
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
        val effectiveBearing = if (useCompass && lastCompassBearing != null) {
            lastCompassBearing!!
        } else {
            st.bearingDegrees
        }
        puckAnimator.animateTo(st.displayLocation, effectiveBearing, st.accuracyMeters)
        map?.getStyle { style ->
            MapRouteRenderer.updateIncidents(style, st.incidents)
            MapRouteRenderer.updateRoadReports(style, st.roadReports)
            MapRouteRenderer.updateRoute(
                style = style,
                route = st.route,
                alternatives = if (isPreview) st.alternatives else emptyList(),
                selectedIndex = st.selectedRouteIndex,
                traversedPointIndex = st.traversedPointIndex
            )
        }

        updateMapPadding(isNav)

        // Fit preview bounds ONCE per route selection (not on every GPS update)
        if (isPreview && st.route != null && st.route.points.size >= 2) {
            if (st.routeId != lastFittedRouteId) {
                lastFittedRouteId = st.routeId
                fitRouteBounds(st.route.points)
            }
        } else if (followUser && isNav && !isOverviewMode) {
            val (zoom, tilt) = GeoMath.speedAdaptiveCamera(st.speedKmh)
            val lookAheadM = if (st.mode == NavMode.NAVIGATING) {
                (30.0 + st.speedKmh * 0.55).coerceIn(30.0, 85.0)
            } else 0.0
            val targetPt = GeoMath.projectPoint(st.displayLocation, st.bearingDegrees.toDouble(), lookAheadM)
            centerOn(targetPt, zoom = zoom, bearing = st.bearingDegrees, tilt = tilt)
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
        val topPad = topOverlayContainer.height.coerceAtLeast(180)
        val bottomPad = bottomOverlayContainer.height.coerceAtLeast(180)
        val extraLookAhead = if (isNav) (mapView.height * 0.22f).toInt() else 0
        val key = "$isNav:$isExploreCollapsed:$topPad:$bottomPad:$extraLookAhead"
        if (key == lastPaddingKey) return
        lastPaddingKey = key
        mlMap.setPadding(0, topPad + extraLookAhead, 0, bottomPad)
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
        mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            val st = app.navEngine.state.value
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

    private fun centerOn(point: GeoPoint, zoom: Double, bearing: Float = 0f, tilt: Double = 0.0) {
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom(zoom)
            .bearing(bearing.toDouble())
            .tilt(tilt)
            .build()
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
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

    private fun handleGeoIntent(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        if (!data.scheme.equals("geo", ignoreCase = true)) return
        app.navEngine.navigateToGeoUri(data, autoStart = false)
    }

    private fun requestLocationIfNeeded() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED) {
            if (app.navEngine.state.value.mode != NavMode.NAVIGATING) {
                startPassiveLocation()
            }
        } else {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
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
        if (last != null) {
            app.navEngine.onLocationUpdate(
                point = GeoPoint(last.latitude, last.longitude),
                bearingDeg = if (last.hasBearing()) last.bearing else 0f,
                speedMps = if (last.hasSpeed()) last.speed else 0f,
                accuracyMeters = if (last.hasAccuracy()) last.accuracy else 15f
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
        locationManager?.removeUpdates(this)
        isPassiveLocationRunning = false
    }

    private fun restartPassiveLocation() {
        stopPassiveLocation()
        if (app.navEngine.state.value.mode != NavMode.NAVIGATING) startPassiveLocation()
    }

    private fun showGpsOffBanner() {
        if (gpsOffSnackbar?.isShownOrQueued == true) return
        gpsOffSnackbar = Snackbar.make(
            findViewById(R.id.rootContainer), R.string.gps_off_banner, Snackbar.LENGTH_INDEFINITE
        ).setAction(R.string.gps_off_action) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        }.also { it.show() }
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
        app.navEngine.onLocationUpdate(
            point = GeoPoint(location.latitude, location.longitude),
            bearingDeg = if (location.hasBearing()) location.bearing else 0f,
            speedMps = if (location.hasSpeed()) location.speed else 0f,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else 15f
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
        puckAnimator.cancel()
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
        puckAnimator.cancel()
        mapView.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    companion object {
        private const val AUTO_RECENTER_DELAY_MS = 8_000L
        const val EXTRA_JUMP_BOUNDS = "extra_jump_bounds"
    }
}
