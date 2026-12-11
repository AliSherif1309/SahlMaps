package com.sahl.maps.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.*
import com.sahl.maps.nav.GeoMath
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

    private val puckAnimator = SmoothPuckAnimator { point, bearing, accuracy ->
        map?.getStyle { style ->
            MapRouteRenderer.updateUserLocation(style, point, bearing, accuracy)
        }
    }

    private lateinit var topOverlayContainer: View
    private lateinit var bottomOverlayContainer: View
    private lateinit var exploreTopGroup: View
    private lateinit var navTopGroup: View
    private lateinit var maneuverBannerCard: View
    private lateinit var exploreBottomGroup: View
    private lateinit var exploreHandleHeader: View
    private lateinit var navBottomGroup: View
    private lateinit var previewOptionsScroll: View
    private lateinit var chipPreviewAvoidTolls: Chip
    private lateinit var chipPreviewAvoidHighways: Chip
    private lateinit var searchInput: EditText
    private lateinit var searchProgress: ProgressBar
    private lateinit var btnClearSearch: ImageButton
    private lateinit var searchResultsCard: View
    private lateinit var searchResultsList: LinearLayout
    private lateinit var recentsContainer: LinearLayout
    private lateinit var altRoutesScroll: View
    private lateinit var altRoutesContainer: LinearLayout
    private lateinit var ivManeuverIcon: ImageView
    private lateinit var tvTurnDistance: TextView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var tvThenInstruction: TextView
    private lateinit var prayerEtaPillCard: View
    private lateinit var tvPrayerEtaPill: TextView
    private lateinit var tvDestinationTitle: TextView
    private lateinit var tvEtaMain: TextView
    private lateinit var tvTrafficBadge: TextView
    private lateinit var tvEtaSub: TextView
    private lateinit var btnStartOrEnd: MaterialButton
    private lateinit var btnCancelPreview: MaterialButton
    private lateinit var btnRecenterPill: MaterialButton
    private lateinit var fabCompass: FloatingActionButton
    private lateinit var fabTraffic: FloatingActionButton
    private lateinit var fabVoice: FloatingActionButton
    private lateinit var fabOverview: FloatingActionButton
    private lateinit var fabRecenter: FloatingActionButton
    private lateinit var speedCard: View
    private lateinit var tvSpeed: TextView
    private lateinit var tvSpeedLimit: TextView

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
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mlMap ->
            map = mlMap
            mlMap.uiSettings.isAttributionEnabled = false
            mlMap.uiSettings.isLogoEnabled = false
            mlMap.uiSettings.isCompassEnabled = false
            setupMapListeners(mlMap)
            applyMapStyle(force = true)
            centerOn(app.navEngine.state.value.displayLocation, zoom = 13.8)
        }

        setupControls()
        observeNavState()
        requestLocationIfNeeded()
        handleGeoIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleGeoIntent(intent)
    }

    private fun bindViews() {
        mapView = findViewById(R.id.mapView)
        topOverlayContainer = findViewById(R.id.topOverlayContainer)
        bottomOverlayContainer = findViewById(R.id.bottomOverlayContainer)
        exploreTopGroup = findViewById(R.id.exploreTopGroup)
        navTopGroup = findViewById(R.id.navTopGroup)
        maneuverBannerCard = findViewById(R.id.maneuverBannerCard)
        exploreBottomGroup = findViewById(R.id.exploreBottomGroup)
        exploreHandleHeader = findViewById(R.id.exploreHandleHeader)
        navBottomGroup = findViewById(R.id.navBottomGroup)
        previewOptionsScroll = findViewById(R.id.previewOptionsScroll)
        chipPreviewAvoidTolls = findViewById(R.id.chipPreviewAvoidTolls)
        chipPreviewAvoidHighways = findViewById(R.id.chipPreviewAvoidHighways)
        searchInput = findViewById(R.id.searchInput)
        searchProgress = findViewById(R.id.searchProgress)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        searchResultsCard = findViewById(R.id.searchResultsCard)
        searchResultsList = findViewById(R.id.searchResultsList)
        recentsContainer = findViewById(R.id.recentsContainer)
        altRoutesScroll = findViewById(R.id.altRoutesScroll)
        altRoutesContainer = findViewById(R.id.altRoutesContainer)
        ivManeuverIcon = findViewById(R.id.ivManeuverIcon)
        tvTurnDistance = findViewById(R.id.tvTurnDistance)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        tvThenInstruction = findViewById(R.id.tvThenInstruction)
        prayerEtaPillCard = findViewById(R.id.prayerEtaPillCard)
        tvPrayerEtaPill = findViewById(R.id.tvPrayerEtaPill)
        tvDestinationTitle = findViewById(R.id.tvDestinationTitle)
        tvEtaMain = findViewById(R.id.tvEtaMain)
        tvTrafficBadge = findViewById(R.id.tvTrafficBadge)
        tvEtaSub = findViewById(R.id.tvEtaSub)
        btnStartOrEnd = findViewById(R.id.btnStartOrEnd)
        btnCancelPreview = findViewById(R.id.btnCancelPreview)
        btnRecenterPill = findViewById(R.id.btnRecenterPill)
        fabCompass = findViewById(R.id.fabCompass)
        fabTraffic = findViewById(R.id.fabTraffic)
        fabVoice = findViewById(R.id.fabVoice)
        fabOverview = findViewById(R.id.fabOverview)
        fabRecenter = findViewById(R.id.fabRecenter)
        speedCard = findViewById(R.id.speedCard)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvSpeedLimit = findViewById(R.id.tvSpeedLimit)
    }

    private fun applyEdgeToEdgeInsets() {
        val dp12 = (12 * resources.displayMetrics.density).toInt()
        val dp16 = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topOverlayContainer.setPaddingRelative(dp12, bars.top + dp12, dp12, 0)
            bottomOverlayContainer.setPaddingRelative(dp12, 0, dp12, bars.bottom + dp16)
            insets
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

        // Tap an inactive alternative route directly on the map in Preview mode
        mlMap.addOnMapClickListener { latLng ->
            hideKeyboard()
            val st = app.navEngine.state.value
            if (st.mode == NavMode.PREVIEW && st.alternatives.size > 1) {
                val tapPt = GeoPoint(latLng.latitude, latLng.longitude)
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
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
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

        // Collapsible / peekable Explore bottom sheet
        exploreHandleHeader.setOnClickListener {
            isExploreCollapsed = !isExploreCollapsed
            recentsContainer.visibility = if (isExploreCollapsed) View.GONE else View.VISIBLE
            updateMapPadding(isNav = false)
        }

        // Tappable maneuver banner opens Turn List bottom sheet
        maneuverBannerCard.setOnClickListener {
            showTurnListSheet()
        }

        findViewById<Chip>(R.id.chipHome).setOnClickListener {
            val home = app.savedPlaces.home
            if (home != null) app.navEngine.previewRouteTo(home)
            else Toast.makeText(this, R.string.set_home_hint, Toast.LENGTH_LONG).show()
        }

        findViewById<Chip>(R.id.chipWork).setOnClickListener {
            val work = app.savedPlaces.work
            if (work != null) app.navEngine.previewRouteTo(work)
            else Toast.makeText(this, R.string.set_home_hint, Toast.LENGTH_LONG).show()
        }

        findViewById<Chip>(R.id.chipMosque).setOnClickListener {
            runCategorySearch("mosque")
        }

        findViewById<Chip>(R.id.chipFuel).setOnClickListener {
            runCategorySearch("petrol station")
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

        fabTraffic.setOnClickListener {
            val on = app.navEngine.toggleTraffic()
            applyMapStyle(force = true)
            Toast.makeText(this, if (on) R.string.traffic_on else R.string.traffic_off, Toast.LENGTH_SHORT).show()
        }

        fabVoice.setOnClickListener {
            app.navEngine.toggleVoiceMute()
        }

        fabOverview.setOnClickListener {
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

        val recenterAction = View.OnClickListener { recenterActiveCamera() }
        fabRecenter.setOnClickListener(recenterAction)
        btnRecenterPill.setOnClickListener(recenterAction)

        btnCancelPreview.setOnClickListener {
            autoRecenterJob?.cancel()
            lastFittedRouteId = -1L
            isOverviewMode = false
            map?.getStyle { MapRouteRenderer.updateDroppedPin(it, null) }
            app.navEngine.stopNavigation()
        }

        btnStartOrEnd.setOnClickListener {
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
        searchResultsCard.visibility = View.VISIBLE
        results.take(6).forEach { place ->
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
        }
    }

    private fun refreshRecents() {
        recentsContainer.removeAllViews()
        val favorites = app.savedPlaces.getFavorites()
        val recents = app.savedPlaces.getRecents()
            .filterNot { r -> favorites.any { it.id == r.id } }

        if (favorites.isEmpty() && recents.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.no_recent_places)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_muted_dark))
                textSize = 13f
            }
            recentsContainer.addView(empty)
            return
        }

        favorites.take(3).forEach { place ->
            val row = buildPlaceRow(place, isFav = true)
            row.setOnClickListener { app.navEngine.previewRouteTo(place) }
            row.setOnLongClickListener { showPlaceActionSheet(place); true }
            recentsContainer.addView(row)
        }
        recents.take(3).forEach { place ->
            val row = buildPlaceRow(place, isFav = false)
            row.setOnClickListener { app.navEngine.previewRouteTo(place) }
            row.setOnLongClickListener { showPlaceActionSheet(place); true }
            recentsContainer.addView(row)
        }
    }

    private fun buildPlaceRow(place: PlaceResult, isFav: Boolean): View {
        val textCol = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val mutedCol = ContextCompat.getColor(this, R.color.sahl_muted_dark)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 12, 12, 12)
            if (isFav) {
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_star)
                    layoutParams = LinearLayout.LayoutParams(42, 42).apply { marginEnd = 16 }
                })
            }
            val textColWrap = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = place.name
                    setTextColor(textCol)
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    maxLines = 1
                })
                if (place.address.isNotBlank()) {
                    addView(TextView(this@MainActivity).apply {
                        text = place.address
                        setTextColor(mutedCol)
                        textSize = 12f
                        maxLines = 1
                    })
                }
            }
            addView(textColWrap, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /**
     * Sahl-styled BottomSheetDialog for dropped pins & long-pressed places:
     * Navigate, Favorite, Save as Home / Work, and Share.
     */
    private fun showPlaceActionSheet(place: PlaceResult) {
        val sheet = BottomSheetDialog(this)
        val bg = ContextCompat.getColor(this, R.color.sahl_surface_dark)
        val textCol = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val mutedCol = ContextCompat.getColor(this, R.color.sahl_muted_dark)
        val goldCol = ContextCompat.getColor(this, R.color.sahl_warm_gold)
        val emeraldCol = ContextCompat.getColor(this, R.color.sahl_deep_emerald)

        val distMeters = GeoMath.distanceMeters(app.navEngine.state.value.displayLocation, place.point).toInt()
        val isFav = app.savedPlaces.isFavorite(place)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(44, 36, 44, 48)

            addView(TextView(this@MainActivity).apply {
                text = place.name
                setTextColor(goldCol)
                textSize = 18f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                val distStr = Formatters.formatDistance(this@MainActivity, distMeters)
                text = if (place.address.isNotBlank()) "$distStr · ${place.address}" else distStr
                setTextColor(mutedCol)
                textSize = 13f
                setPadding(0, 6, 0, 24)
            })

            addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_navigate)
                setBackgroundColor(emeraldCol)
                setTextColor(textCol)
                setOnClickListener {
                    sheet.dismiss()
                    app.navEngine.previewRouteTo(place)
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 16, 0, 8)
            }
            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(if (isFav) R.string.action_remove_favorite else R.string.action_save_favorite)
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_bg_dark))
                setTextColor(goldCol)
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
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 10 })

            row.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.action_share)
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_bg_dark))
                setTextColor(textCol)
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
                setPadding(0, 6, 0, 0)
            }
            hwRow.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.chip_home)
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_bg_dark))
                setTextColor(textCol)
                setOnClickListener {
                    app.savedPlaces.home = place
                    Toast.makeText(this@MainActivity, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
                    sheet.dismiss()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 10 })

            hwRow.addView(MaterialButton(this@MainActivity).apply {
                text = getString(R.string.chip_work)
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_bg_dark))
                setTextColor(textCol)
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
        val bg = ContextCompat.getColor(this, R.color.sahl_surface_dark)
        val textCol = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val mutedCol = ContextCompat.getColor(this, R.color.sahl_muted_dark)
        val goldCol = ContextCompat.getColor(this, R.color.sahl_warm_gold)

        val scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 32, 40, 48)
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.turn_list_title)
                setTextColor(goldCol)
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, 18)
            })
        }

        upcoming.forEach { step ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 14, 0, 14)
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(Formatters.maneuverIconRes(step.maneuver))
                    imageTintList = ColorStateList.valueOf(goldCol)
                    layoutParams = LinearLayout.LayoutParams(56, 56).apply { marginEnd = 24 }
                })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = Formatters.formatStepInstruction(this@MainActivity, step)
                        setTextColor(textCol)
                        textSize = 14f
                    })
                    if (step.street.isNotBlank()) {
                        addView(TextView(this@MainActivity).apply {
                            text = step.street
                            setTextColor(mutedCol)
                            textSize = 12f
                        })
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            col.addView(row)
        }
        scroll.addView(col)
        sheet.setContentView(scroll)
        sheet.show()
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

        val trafficTint = if (st.showTraffic) R.color.sahl_traffic_green else R.color.sahl_muted_dark
        fabTraffic.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, trafficTint))

        fabVoice.setImageResource(if (st.voiceMuted) R.drawable.ic_voice_off else R.drawable.ic_voice)
        val voiceTint = if (st.voiceMuted) R.color.sahl_muted_dark else R.color.sahl_warm_gold
        fabVoice.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, voiceTint))

        val isNav = st.mode == NavMode.NAVIGATING || st.mode == NavMode.ARRIVED
        val isPreview = st.mode == NavMode.PREVIEW
        val modeChanged = st.mode != lastRenderedMode
        lastRenderedMode = st.mode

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
        navTopGroup.visibility = if (isNav) View.VISIBLE else View.GONE
        exploreBottomGroup.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        navBottomGroup.visibility = if (isPreview || isNav) View.VISIBLE else View.GONE
        previewOptionsScroll.visibility = if (isPreview) View.VISIBLE else View.GONE
        fabVoice.visibility = if (isNav) View.VISIBLE else View.GONE
        fabOverview.visibility = if (isNav) View.VISIBLE else View.GONE
        speedCard.visibility = if (isNav) View.VISIBLE else View.GONE
        btnCancelPreview.visibility = if (isPreview) View.VISIBLE else View.GONE
        updateRecenterPillVisibility()

        if (st.mode == NavMode.EXPLORE && (modeChanged || recentsDirty)) {
            recentsDirty = false
            refreshRecents()
        }

        if (isPreview || isNav) {
            val route = st.route
            tvDestinationTitle.text = route?.destination?.name.orEmpty()
            tvEtaMain.text = Formatters.formatDuration(this, st.remainingTimeSeconds)
            tvTrafficBadge.text = Formatters.formatTrafficBadge(this, st.trafficDelaySeconds)
            val delayColor = if (st.trafficDelaySeconds >= 120) R.color.sahl_traffic_amber else R.color.sahl_traffic_green
            tvTrafficBadge.setTextColor(ContextCompat.getColor(this, delayColor))
            tvEtaSub.text = "${Formatters.formatDistance(this, st.remainingDistanceMeters)} · ${Formatters.formatArrivalClock(st.remainingTimeSeconds)}"

            btnStartOrEnd.text = getString(if (isPreview) R.string.start_navigation else R.string.end_navigation)
            btnStartOrEnd.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (isPreview) R.color.sahl_deep_emerald else R.color.sahl_traffic_red)
            )

            // Alternative route chips in Preview mode
            if (isPreview && st.alternatives.size > 1) {
                altRoutesScroll.visibility = View.VISIBLE
                altRoutesContainer.removeAllViews()
                st.alternatives.forEachIndexed { idx, alt ->
                    val selected = idx == st.selectedRouteIndex
                    val chip = Chip(this).apply {
                        text = "${Formatters.formatDuration(this@MainActivity, alt.travelTimeSeconds)} · ${Formatters.formatDistance(this@MainActivity, alt.lengthMeters)}"
                        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_text_dark))
                        chipBackgroundColor = ColorStateList.valueOf(
                            ContextCompat.getColor(this@MainActivity, if (selected) R.color.sahl_deep_emerald else R.color.sahl_bg_dark)
                        )
                        chipStrokeColor = ColorStateList.valueOf(
                            ContextCompat.getColor(this@MainActivity, if (selected) R.color.sahl_warm_gold else R.color.sahl_muted_dark)
                        )
                        chipStrokeWidth = 2f
                        setOnClickListener { app.navEngine.selectAlternativeRoute(idx) }
                    }
                    altRoutesContainer.addView(chip, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 12 })
                }
            } else {
                altRoutesScroll.visibility = View.GONE
            }
        }

        if (isNav) {
            tvSpeed.text = st.speedKmh.toString()
            tvSpeed.setTextColor(
                ContextCompat.getColor(this, if (st.isOverSpeedLimit) R.color.sahl_traffic_red else R.color.sahl_text_dark)
            )
            val limit = st.currentSpeedLimitKmh
            if (limit != null) {
                tvSpeedLimit.visibility = View.VISIBLE
                tvSpeedLimit.text = getString(R.string.speed_limit_fmt, limit)
                tvSpeedLimit.setTextColor(
                    ContextCompat.getColor(this, if (st.isOverSpeedLimit) R.color.sahl_traffic_red else R.color.sahl_warm_gold)
                )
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
                tvThenInstruction.visibility = View.VISIBLE
                tvThenInstruction.text = "${getString(R.string.then_prefix)}: ${Formatters.formatStepInstruction(this, next)}"
            } else {
                tvThenInstruction.visibility = View.GONE
            }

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
        }

        // Smooth 60fps puck interpolation + route layers update
        puckAnimator.animateTo(st.displayLocation, st.bearingDegrees, st.accuracyMeters)
        map?.getStyle { style ->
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
            centerOn(st.displayLocation, zoom = zoom, bearing = st.bearingDegrees, tilt = tilt)
        }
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

        val styleJson = SahlMapStyles.buildStyleJson(
            theme = theme,
            showTraffic = showTraffic,
            tomtomApiKey = key,
            labelLanguage = labelLang,
            systemDarkMode = isSystemDarkMode()
        )
        mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            val st = app.navEngine.state.value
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
            map?.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 120), 650)
        }
    }

    private fun handleGeoIntent(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        if (data.scheme != "geo") return
        val ssp = data.schemeSpecificPart.orEmpty()
        val coordsPart = ssp.substringBefore("?")
        val parts = coordsPart.split(",")
        val lat = parts.getOrNull(0)?.toDoubleOrNull()
        val lon = parts.getOrNull(1)?.toDoubleOrNull()
        if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
            val label = Uri.decode(ssp.substringAfter("q=", "")).ifBlank { "$lat, $lon" }
            app.navEngine.previewRouteTo(
                PlaceResult(id = "geo:$lat,$lon", name = label, address = "", point = GeoPoint(lat, lon))
            )
        } else {
            val q = Uri.decode(ssp.substringAfter("q=", ""))
            if (q.isNotBlank()) {
                searchInput.setText(q)
                runSearch(q, showErrorToast = true)
            }
        }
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
        val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        if (last != null) {
            app.navEngine.onLocationUpdate(
                point = GeoPoint(last.latitude, last.longitude),
                bearingDeg = if (last.hasBearing()) last.bearing else 0f,
                speedMps = if (last.hasSpeed()) last.speed else 0f,
                accuracyMeters = if (last.hasAccuracy()) last.accuracy else 15f
            )
        }
        if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 3f, this)
            isPassiveLocationRunning = true
        }
    }

    private fun stopPassiveLocation() {
        if (!isPassiveLocationRunning) return
        locationManager?.removeUpdates(this)
        isPassiveLocationRunning = false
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

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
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
        autoRecenterJob?.cancel()
        puckAnimator.cancel()
        mapView.onPause()
    }

    override fun onStop() {
        super.onStop()
        stopPassiveLocation()
        mapView.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onDestroy() {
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
    }
}
