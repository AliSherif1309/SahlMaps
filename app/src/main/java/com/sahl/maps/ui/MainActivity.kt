package com.sahl.maps.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var app: SahlMapsApp
    private lateinit var mapView: MapView
    private var map: MapLibreMap? = null
    private var locationManager: LocationManager? = null
    private var followUser = true
    private var lastAppliedTheme: SahlMapStyles.MapTheme? = null
    private var lastAppliedLabelLang: MapsPrefs.LabelLanguage? = null
    private var lastAppliedTraffic: Boolean? = null
    private var lastAppliedKey: String? = null

    private lateinit var exploreTopGroup: View
    private lateinit var navTopGroup: View
    private lateinit var exploreBottomGroup: View
    private lateinit var navBottomGroup: View
    private lateinit var searchInput: EditText
    private lateinit var searchResultsCard: View
    private lateinit var searchResultsList: LinearLayout
    private lateinit var recentsContainer: LinearLayout
    private lateinit var altRoutesScroll: View
    private lateinit var altRoutesContainer: LinearLayout
    private lateinit var tvManeuverArrow: TextView
    private lateinit var tvTurnDistance: TextView
    private lateinit var tvTurnInstruction: TextView
    private lateinit var tvThenInstruction: TextView
    private lateinit var tvPrayerEtaPill: TextView
    private lateinit var tvDestinationTitle: TextView
    private lateinit var tvEtaMain: TextView
    private lateinit var tvTrafficBadge: TextView
    private lateinit var tvEtaSub: TextView
    private lateinit var btnStartOrEnd: MaterialButton
    private lateinit var btnCancelPreview: MaterialButton
    private lateinit var fabTraffic: FloatingActionButton
    private lateinit var fabVoice: FloatingActionButton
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
        app = application as SahlMapsApp
        setContentView(R.layout.activity_main)
        Updater.scheduleDaily(this)

        bindViews()
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mlMap ->
            map = mlMap
            mlMap.uiSettings.isAttributionEnabled = false
            mlMap.uiSettings.isLogoEnabled = false
            applyMapStyle(force = true)
            centerOn(app.navEngine.state.value.currentLocation, zoom = 13.5)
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
        exploreTopGroup = findViewById(R.id.exploreTopGroup)
        navTopGroup = findViewById(R.id.navTopGroup)
        exploreBottomGroup = findViewById(R.id.exploreBottomGroup)
        navBottomGroup = findViewById(R.id.navBottomGroup)
        searchInput = findViewById(R.id.searchInput)
        searchResultsCard = findViewById(R.id.searchResultsCard)
        searchResultsList = findViewById(R.id.searchResultsList)
        recentsContainer = findViewById(R.id.recentsContainer)
        altRoutesScroll = findViewById(R.id.altRoutesScroll)
        altRoutesContainer = findViewById(R.id.altRoutesContainer)
        tvManeuverArrow = findViewById(R.id.tvManeuverArrow)
        tvTurnDistance = findViewById(R.id.tvTurnDistance)
        tvTurnInstruction = findViewById(R.id.tvTurnInstruction)
        tvThenInstruction = findViewById(R.id.tvThenInstruction)
        tvPrayerEtaPill = findViewById(R.id.tvPrayerEtaPill)
        tvDestinationTitle = findViewById(R.id.tvDestinationTitle)
        tvEtaMain = findViewById(R.id.tvEtaMain)
        tvTrafficBadge = findViewById(R.id.tvTrafficBadge)
        tvEtaSub = findViewById(R.id.tvEtaSub)
        btnStartOrEnd = findViewById(R.id.btnStartOrEnd)
        btnCancelPreview = findViewById(R.id.btnCancelPreview)
        fabTraffic = findViewById(R.id.fabTraffic)
        fabVoice = findViewById(R.id.fabVoice)
        fabRecenter = findViewById(R.id.fabRecenter)
        speedCard = findViewById(R.id.speedCard)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvSpeedLimit = findViewById(R.id.tvSpeedLimit)
    }

    private fun setupControls() {
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(searchInput.text.toString())
                true
            } else false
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

        fabTraffic.setOnClickListener {
            val on = app.navEngine.toggleTraffic()
            applyMapStyle(force = true)
            Toast.makeText(this, if (on) R.string.traffic_on else R.string.traffic_off, Toast.LENGTH_SHORT).show()
        }

        fabVoice.setOnClickListener {
            app.navEngine.toggleVoiceMute()
        }

        fabRecenter.setOnClickListener {
            followUser = true
            val st = app.navEngine.state.value
            centerOn(st.currentLocation, zoom = if (st.mode == NavMode.NAVIGATING) 16.5 else 14.5, bearing = st.bearingDegrees)
        }

        btnCancelPreview.setOnClickListener {
            app.navEngine.stopNavigation()
        }

        btnStartOrEnd.setOnClickListener {
            when (app.navEngine.state.value.mode) {
                NavMode.PREVIEW -> app.navEngine.startNavigation()
                NavMode.NAVIGATING, NavMode.ARRIVED -> app.navEngine.stopNavigation()
                NavMode.EXPLORE -> Unit
            }
        }
    }

    private fun runSearch(query: String) {
        if (query.isBlank()) return
        if (app.prefs.tomtomApiKey.isBlank()) {
            Toast.makeText(this, R.string.missing_api_key, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            app.navEngine.searchPlaces(query).onSuccess { results ->
                showSearchResults(results)
            }.onFailure {
                Toast.makeText(this@MainActivity, R.string.search_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun runCategorySearch(category: String) {
        if (app.prefs.tomtomApiKey.isBlank()) {
            Toast.makeText(this, R.string.missing_api_key, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            app.navEngine.searchCategory(category).onSuccess { results ->
                showSearchResults(results)
            }.onFailure {
                Toast.makeText(this@MainActivity, R.string.search_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSearchResults(results: List<PlaceResult>) {
        searchResultsList.removeAllViews()
        if (results.isEmpty()) {
            searchResultsCard.visibility = View.GONE
            Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show()
            return
        }
        searchResultsCard.visibility = View.VISIBLE
        results.take(6).forEach { place ->
            val row = buildPlaceRow(place)
            row.setOnClickListener {
                searchResultsCard.visibility = View.GONE
                app.navEngine.previewRouteTo(place)
            }
            row.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle(place.name)
                    .setItems(arrayOf(getString(R.string.chip_home), getString(R.string.chip_work))) { _, which ->
                        if (which == 0) {
                            app.savedPlaces.home = place
                            Toast.makeText(this, R.string.saved_as_home, Toast.LENGTH_SHORT).show()
                        } else {
                            app.savedPlaces.work = place
                            Toast.makeText(this, R.string.saved_as_work, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .show()
                true
            }
            searchResultsList.addView(row)
        }
    }

    private fun refreshRecents() {
        recentsContainer.removeAllViews()
        val recents = app.savedPlaces.getRecents()
        if (recents.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.no_recent_places)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_muted_dark))
                textSize = 13f
            }
            recentsContainer.addView(empty)
            return
        }
        recents.take(4).forEach { place ->
            val row = buildPlaceRow(place)
            row.setOnClickListener { app.navEngine.previewRouteTo(place) }
            recentsContainer.addView(row)
        }
    }

    private fun buildPlaceRow(place: PlaceResult): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 14, 16, 14)
            addView(TextView(this@MainActivity).apply {
                text = place.name
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_text_dark))
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (place.address.isNotBlank()) {
                addView(TextView(this@MainActivity).apply {
                    text = place.address
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.sahl_muted_dark))
                    textSize = 12f
                    maxLines = 1
                })
            }
        }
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

        val voiceTint = if (st.voiceMuted) R.color.sahl_muted_dark else R.color.sahl_warm_gold
        fabVoice.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, voiceTint))

        val isNav = st.mode == NavMode.NAVIGATING || st.mode == NavMode.ARRIVED
        val isPreview = st.mode == NavMode.PREVIEW

        exploreTopGroup.visibility = if (isNav) View.GONE else View.VISIBLE
        navTopGroup.visibility = if (isNav) View.VISIBLE else View.GONE
        exploreBottomGroup.visibility = if (st.mode == NavMode.EXPLORE) View.VISIBLE else View.GONE
        navBottomGroup.visibility = if (isPreview || isNav) View.VISIBLE else View.GONE
        fabVoice.visibility = if (isNav) View.VISIBLE else View.GONE
        speedCard.visibility = if (isNav) View.VISIBLE else View.GONE
        btnCancelPreview.visibility = if (isPreview) View.VISIBLE else View.GONE

        if (st.mode == NavMode.EXPLORE) {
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
            tvManeuverArrow.text = maneuverArrow(step?.maneuver)
            tvTurnDistance.text = if (st.mode == NavMode.ARRIVED) getString(R.string.arrived)
                else Formatters.formatDistance(this, st.distanceToNextStepMeters)
            tvTurnInstruction.text = when {
                st.isRerouting -> getString(R.string.rerouting)
                st.mode == NavMode.ARRIVED -> st.route?.destination?.name.orEmpty()
                else -> step?.instruction.orEmpty()
            }

            val next = st.nextStep
            if (next != null && st.mode == NavMode.NAVIGATING) {
                tvThenInstruction.visibility = View.VISIBLE
                tvThenInstruction.text = "${getString(R.string.then_prefix)}: ${next.instruction}"
            } else {
                tvThenInstruction.visibility = View.GONE
            }

            val dest = st.route?.destination?.point
            val prayerText = if (app.prefs.prayerEtaEnabled && dest != null && st.mode == NavMode.NAVIGATING) {
                Formatters.formatPrayerHint(this, dest, st.remainingTimeSeconds)
            } else null

            if (prayerText != null) {
                tvPrayerEtaPill.visibility = View.VISIBLE
                tvPrayerEtaPill.text = "🕌 $prayerText"
            } else {
                tvPrayerEtaPill.visibility = View.GONE
            }
        }

        // Update MapLibre layers
        map?.getStyle { style ->
            MapRouteRenderer.updateUserLocation(style, st.currentLocation)
            MapRouteRenderer.updateRoute(style, st.route)
        }

        if (isPreview && st.route != null && st.route.points.size >= 2) {
            fitRouteBounds(st.route.points)
        } else if (followUser && isNav) {
            centerOn(st.currentLocation, zoom = 16.5, bearing = st.bearingDegrees, tilt = 45.0)
        }
    }

    private fun maneuverArrow(kind: ManeuverKind?): String = when (kind) {
        ManeuverKind.TURN_LEFT, ManeuverKind.SHARP_LEFT -> "↰"
        ManeuverKind.TURN_RIGHT, ManeuverKind.SHARP_RIGHT -> "↱"
        ManeuverKind.SLIGHT_LEFT, ManeuverKind.EXIT_LEFT -> "↖"
        ManeuverKind.SLIGHT_RIGHT, ManeuverKind.EXIT_RIGHT -> "↗"
        ManeuverKind.UTURN -> "↶"
        ManeuverKind.ROUNDABOUT -> "↻"
        ManeuverKind.ARRIVE -> "★"
        else -> "↑"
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

        val styleJson = SahlMapStyles.buildStyleJson(theme, showTraffic, key, labelLang)
        mlMap.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            val st = app.navEngine.state.value
            MapRouteRenderer.updateUserLocation(style, st.currentLocation)
            MapRouteRenderer.updateRoute(style, st.route)
        }
    }

    private fun centerOn(point: GeoPoint, zoom: Double, bearing: Float = 0f, tilt: Double = 0.0) {
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom(zoom)
            .bearing(bearing.toDouble())
            .tilt(tilt)
            .build()
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 600)
    }

    private fun fitRouteBounds(points: List<GeoPoint>) {
        val builder = LatLngBounds.Builder()
        points.forEach { builder.include(LatLng(it.lat, it.lon)) }
        runCatching {
            map?.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 120), 700)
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
                runSearch(q)
            }
        }
    }

    private fun requestLocationIfNeeded() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED) {
            startPassiveLocation()
        } else {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    private fun startPassiveLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        if (last != null) {
            app.navEngine.onLocationUpdate(GeoPoint(last.latitude, last.longitude), last.bearing, last.speed)
        }
        if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2500L, 5f, this)
        }
    }

    override fun onLocationChanged(location: Location) {
        app.navEngine.onLocationUpdate(
            GeoPoint(location.latitude, location.longitude),
            location.bearing,
            location.speed
        )
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        applyMapStyle()
        refreshRecents()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onStop() {
        super.onStop()
        locationManager?.removeUpdates(this)
        mapView.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onDestroy() {
        super.onDestroy()
        mapView.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
