package com.sahl.maps.nav

import android.content.Context
import android.location.Geocoder
import android.net.Uri
import com.sahl.maps.R
import com.sahl.maps.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared navigation state machine powering both Phone UI and Android Auto simultaneously.
 * Features off-main-thread coalesced polyline snapping, true along-route remaining distance/ETA,
 * distance-tiered voice prompts (500m, 150m, maneuver), Waze-style road reports, dynamic
 * faster-route checking, interactive drive simulation, throttled free-drive speed-limit & country
 * detection, and automatic off-route rerouting.
 */
class NavigationEngine(
    private val appContext: Context,
    private val prefs: MapsPrefs,
    private val savedPlaces: SavedPlacesStore,
    private val client: TomTomClient = TomTomClient(),
    private val enableVoice: Boolean = true,
    private val roadReports: RoadReportsStore? = null,
    private val cameraStore: CameraStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val computeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val voice: VoiceGuidance? = if (enableVoice) runCatching { VoiceGuidance(appContext) }.getOrNull() else null
    private val routeIdCounter = AtomicLong(1L)

    private fun speakSafely(text: String) {
        runCatching { voice?.speak(text) }
    }

    private val _state = MutableStateFlow(
        NavState(
            voiceMuted = !prefs.voiceEnabled,
            showTraffic = prefs.showTraffic,
            travelMode = prefs.travelMode,
            roadReports = roadReports?.getActiveReports().orEmpty()
        )
    )
    val state: StateFlow<NavState> = _state.asStateFlow()

    // Tracks which distance tiers have already been spoken for the current step index
    private var lastPromptStepIndex: Int = -1
    private val spokenTiersForStep = HashSet<Int>()
    private val announcedIncidentIds = HashSet<String>()
    private val announcedReportIds = HashSet<String>()
    private val dismissedReportIds = HashSet<String>()
    private val cameraAlertCooldowns = HashMap<String, Long>()
    private val altRouteTracker = AlternativeRoutePolicy.AutoAdoptTracker()
    private var lastIncidentsFetchMs: Long = 0L
    private var lastRerouteTimeMs: Long = 0L
    private var lastSpeedAlertTimeMs: Long = 0L
    private var lastFasterRouteCheckMs: Long = 0L
    private var navigationStartTimeMs: Long = 0L
    private var simulationJob: Job? = null

    private data class RealFix(val point: GeoPoint, val bearingDeg: Float, val accuracyMeters: Float)
    private data class PendingLocationFix(
        val point: GeoPoint,
        val bearingDeg: Float,
        val speedMps: Float,
        val accuracyMeters: Float,
        val fromSimulation: Boolean
    )

    private var lastRealFix: RealFix? = null
    private var smoothedSpeedKmh: Float? = null
    private var lastFreeDriveSpeedLookupMs: Long = 0L
    private var lastFreeDriveSpeedLookupPoint: GeoPoint? = null
    private var lastCountryDetectPoint: GeoPoint? = null

    @Volatile
    var currentCountryCode: String? = null
        private set

    private val locationChannel = Channel<PendingLocationFix>(Channel.CONFLATED)

    init {
        computeScope.launch {
            for (fix in locationChannel) {
                onLocationUpdate(
                    point = fix.point,
                    bearingDeg = fix.bearingDeg,
                    speedMps = fix.speedMps,
                    accuracyMeters = fix.accuracyMeters,
                    fromSimulation = fix.fromSimulation
                )
            }
        }
    }

    /**
     * Coalesces rapid GPS updates and runs snapping/corridor calculations off the main thread
     * on [Dispatchers.Default].
     */
    fun submitLocationUpdate(
        point: GeoPoint,
        bearingDeg: Float,
        speedMps: Float,
        accuracyMeters: Float = 15f,
        fromSimulation: Boolean = false
    ) {
        locationChannel.trySend(
            PendingLocationFix(point, bearingDeg, speedMps, accuracyMeters, fromSimulation)
        )
    }

    fun apiLanguageTag(): String {
        return if (Locale.getDefault().language.equals("ar", ignoreCase = true)) "ar-SA" else "en-US"
    }

    fun setTravelMode(mode: TravelMode) {
        prefs.travelMode = mode
        _state.update { it.copy(travelMode = mode) }
    }

    fun toggleTraffic(): Boolean {
        val next = !_state.value.showTraffic
        prefs.showTraffic = next
        _state.update { it.copy(showTraffic = next, incidents = if (next) it.incidents else emptyList(), upcomingIncident = if (next) it.upcomingIncident else null) }
        return next
    }

    fun toggleVoiceMute(): Boolean {
        val nextMuted = !_state.value.voiceMuted
        prefs.voiceEnabled = !nextMuted
        _state.update { it.copy(voiceMuted = nextMuted) }
        return nextMuted
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun saveParkedCarHere(address: String = "") {
        val pos = _state.value.displayLocation
        savedPlaces.parkedCar = ParkedCar(pos, System.currentTimeMillis(), address)
    }

    fun cameraTypeLabel(type: CameraType): String = when (type) {
        CameraType.SPEED -> appContext.getString(R.string.camera_speed)
        CameraType.SEATBELT_PHONE -> appContext.getString(R.string.camera_seatbelt_phone)
        CameraType.RED_LIGHT -> appContext.getString(R.string.camera_red_light)
        CameraType.SURVEILLANCE -> appContext.getString(R.string.camera_surveillance)
    }

    fun saveCustomCameraHere(type: CameraType, label: String = ""): CameraPin? {
        val store = cameraStore ?: return null
        val cur = _state.value
        val bearing = cur.bearingDegrees.takeIf { it.isFinite() && it != 0f }
        val pin = store.saveCustomCamera(type, cur.displayLocation, bearing, label)
        // Avoid immediately alerting for the camera we just pinned
        cameraAlertCooldowns[pin.id] = System.currentTimeMillis()
        return pin
    }

    fun reportHazard(kind: HazardKind): RoadReport {
        val cur = _state.value
        val pos = cur.displayLocation
        val roadName = cur.currentStep?.street.orEmpty()
        val now = System.currentTimeMillis()
        val saved = roadReports?.addReport(kind, pos, roadName, now) ?: RoadReport(
            id = "rep_${UUID.randomUUID().toString().take(8)}",
            kind = kind,
            point = pos,
            createdAtMillis = now,
            expiresAtMillis = now + RoadReportsStore.defaultTtlMs(kind),
            roadName = roadName
        )
        announcedReportIds.add(saved.id)
        val updatedList = roadReports?.getActiveReports(now) ?: (cur.roadReports.filterNot { it.id == saved.id } + saved)
        _state.update { st ->
            val upcomingPair = if (st.mode == NavMode.NAVIGATING && st.route != null) {
                GeoMath.findUpcomingReport(
                    updatedList.filterNot { it.id in dismissedReportIds },
                    st.route.points,
                    st.traversedPointIndex
                )
            } else null
            st.copy(
                roadReports = updatedList,
                upcomingReport = upcomingPair?.first,
                distanceToUpcomingReportMeters = upcomingPair?.second
            )
        }
        if (!cur.voiceMuted) {
            speakSafely(appContext.getString(R.string.report_logged_spoken, hazardLabel(kind)))
        }
        return saved
    }

    fun confirmUpcomingReport(reportId: String) {
        val updated = roadReports?.confirmReport(reportId)
            ?: _state.value.roadReports.map { if (it.id == reportId) it.copy(confirmations = it.confirmations + 1) else it }
        announcedReportIds.add(reportId)
        dismissedReportIds.add(reportId)
        _state.update { st ->
            st.copy(
                roadReports = updated,
                upcomingReport = if (st.upcomingReport?.id == reportId) null else st.upcomingReport,
                distanceToUpcomingReportMeters = if (st.upcomingReport?.id == reportId) null else st.distanceToUpcomingReportMeters
            )
        }
    }

    fun dismissUpcomingReport(reportId: String) {
        val updated = roadReports?.dismissReport(reportId)
            ?: _state.value.roadReports.filterNot { it.id == reportId }
        dismissedReportIds.add(reportId)
        _state.update { st ->
            st.copy(
                roadReports = updated,
                upcomingReport = if (st.upcomingReport?.id == reportId) null else st.upcomingReport,
                distanceToUpcomingReportMeters = if (st.upcomingReport?.id == reportId) null else st.distanceToUpcomingReportMeters
            )
        }
    }

    fun acceptFasterRoute() {
        val cur = _state.value
        val suggestion = cur.fasterRoute ?: return
        val wasSimulating = cur.isSimulating
        if (wasSimulating) stopSimulation()
        val withWp = suggestion.route.copy(waypoints = cur.waypoints)
        applySelectedRoute(listOf(withWp), 0, autoStart = true, waypoints = cur.waypoints)
        _state.update { it.copy(fasterRoute = null) }
        lastFasterRouteCheckMs = System.currentTimeMillis()
        announceTieredPromptIfNeeded()
        if (wasSimulating) startSimulatedDrive()
    }

    fun dismissFasterRoute() {
        lastFasterRouteCheckMs = System.currentTimeMillis()
        _state.update { it.copy(fasterRoute = null) }
    }

    fun hazardLabel(kind: HazardKind): String = when (kind) {
        HazardKind.ACCIDENT -> appContext.getString(R.string.hazard_accident)
        HazardKind.TRAFFIC_JAM -> appContext.getString(R.string.hazard_jam)
        HazardKind.POLICE -> appContext.getString(R.string.hazard_police)
        HazardKind.SPEED_CAMERA -> appContext.getString(R.string.hazard_speed_camera)
        HazardKind.HAZARD -> appContext.getString(R.string.hazard_road)
        HazardKind.ROADWORK -> appContext.getString(R.string.hazard_roadwork)
    }

    fun navigateToGeoUri(uri: Uri, autoStart: Boolean = true) {
        val ssp = uri.schemeSpecificPart ?: return
        val coordsPart = ssp.substringBefore("?")
        val queryPart = uri.getQueryParameter("q")
        val latLon = coordsPart.split(",").mapNotNull { it.trim().toDoubleOrNull() }

        if (latLon.size >= 2 && (latLon[0] != 0.0 || latLon[1] != 0.0)) {
            val label = queryPart?.substringAfter("(", "")?.substringBefore(")")
                ?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.dropped_pin_title)
            val dest = PlaceResult(
                id = "geo:${latLon[0]},${latLon[1]}",
                name = label,
                address = "",
                point = GeoPoint(latLon[0], latLon[1])
            )
            previewRouteTo(dest, autoStart = autoStart)
            return
        }

        if (!queryPart.isNullOrBlank()) {
            val qCoords = queryPart.substringBefore("(").split(",").mapNotNull { it.trim().toDoubleOrNull() }
            if (qCoords.size >= 2) {
                val label = queryPart.substringAfter("(", "").substringBefore(")")
                    .takeIf { it.isNotBlank() } ?: appContext.getString(R.string.dropped_pin_title)
                val dest = PlaceResult(
                    id = "geo:${qCoords[0]},${qCoords[1]}",
                    name = label,
                    address = "",
                    point = GeoPoint(qCoords[0], qCoords[1])
                )
                previewRouteTo(dest, autoStart = autoStart)
            } else {
                scope.launch {
                    searchPlaces(queryPart).onSuccess { list ->
                        list.firstOrNull()?.let { previewRouteTo(it, autoStart = autoStart) }
                    }
                }
            }
        }
    }

    fun startSimulatedDrive() {
        val route = _state.value.route ?: return
        if (route.points.size < 2) return
        stopSimulation()
        if (_state.value.mode != NavMode.NAVIGATING) {
            startNavigation()
        }
        _state.update { it.copy(isSimulating = true) }

        simulationJob = scope.launch {
            val pts = route.points
            var segIdx = _state.value.traversedPointIndex.coerceIn(0, pts.lastIndex - 1)
            var segOffsetM = 0.0
            val tickMs = 400L

            while (isActive && _state.value.mode == NavMode.NAVIGATING && segIdx < pts.lastIndex) {
                val a = pts[segIdx]
                val b = pts[segIdx + 1]
                val segLen = GeoMath.distanceMeters(a, b).coerceAtLeast(1.0)
                val limitKmh = route.speedLimitSections
                    .firstOrNull { segIdx in it.startPointIndex..it.endPointIndex }
                    ?.maxSpeedKmh ?: 70
                val simSpeedKmh = limitKmh.coerceIn(45, 95)
                val speedMps = simSpeedKmh / 3.6f
                val stepM = speedMps * (tickMs / 1000.0)

                segOffsetM += stepM
                while (segOffsetM >= segLen && segIdx < pts.lastIndex - 1) {
                    segOffsetM -= segLen
                    segIdx++
                }
                val curA = pts[segIdx]
                val curB = pts[segIdx + 1]
                val curLen = GeoMath.distanceMeters(curA, curB).coerceAtLeast(1.0)
                val t = (segOffsetM / curLen).coerceIn(0.0, 1.0)
                val pos = GeoPoint(
                    lat = curA.lat + (curB.lat - curA.lat) * t,
                    lon = curA.lon + (curB.lon - curA.lon) * t
                )
                val bearing = GeoMath.bearingDegrees(curA, curB)
                onLocationUpdate(pos, bearing, speedMps, accuracyMeters = 4f, fromSimulation = true)

                if (segIdx >= pts.lastIndex - 1 && t >= 0.98) {
                    onLocationUpdate(route.destination.point, bearing, speedMps, accuracyMeters = 4f, fromSimulation = true)
                    break
                }
                delay(tickMs)
            }
            _state.update { it.copy(isSimulating = false) }
        }
    }

    /**
     * Ends a simulated drive completely: navigation stops and the map returns to the
     * phone's real position (the last real GPS fix) instead of staying on the fake route.
     */
    fun endSimulationAndReturnToMyLocation() {
        val real = lastRealFix
        stopNavigation()
        if (real != null) {
            _state.update {
                it.copy(
                    currentLocation = real.point,
                    snappedLocation = null,
                    accuracyMeters = real.accuracyMeters,
                    bearingDegrees = real.bearingDeg,
                    speedKmh = 0
                )
            }
        }
    }

    fun stopSimulation() {
        simulationJob?.cancel()
        simulationJob = null
        if (_state.value.isSimulating) {
            _state.update { it.copy(isSimulating = false) }
        }
    }

    fun refreshIncidentsIfDue(minLon: Double, minLat: Double, maxLon: Double, maxLat: Double, force: Boolean = false) {
        val cur = _state.value
        if (!cur.showTraffic || prefs.tomtomApiKey.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastIncidentsFetchMs) < INCIDENTS_REFRESH_MS) return
        lastIncidentsFetchMs = now
        scope.launch {
            client.fetchTrafficIncidents(minLon, minLat, maxLon, maxLat, apiLanguageTag(), prefs.tomtomApiKey)
                .onSuccess { list ->
                    _state.update { st ->
                        val upcoming = if (st.mode == NavMode.NAVIGATING && st.route != null) {
                            GeoMath.findUpcomingIncident(list, st.route.points, st.traversedPointIndex)
                        } else null
                        st.copy(incidents = list, upcomingIncident = upcoming)
                    }
                    announceUpcomingIncidentIfNeeded()
                }
        }
    }

    suspend fun searchPlaces(query: String): Result<List<PlaceResult>> {
        return client.search(
            query = query,
            near = _state.value.currentLocation,
            language = apiLanguageTag(),
            apiKey = prefs.tomtomApiKey,
            countrySet = currentCountryCode
        ).map { SearchCoordinateHelper.deduplicatePlaces(it) }
    }

    suspend fun searchCategory(category: String): Result<List<PlaceResult>> {
        return client.searchCategory(category, _state.value.currentLocation, apiLanguageTag(), prefs.tomtomApiKey)
            .map { SearchCoordinateHelper.deduplicatePlaces(it) }
    }

    suspend fun searchStopsAlongRoute(category: String): Result<List<PlaceResult>> {
        val st = _state.value
        val route = st.route
        if (route == null || route.points.size < 2) {
            return searchCategory(category)
        }
        val startIdx = st.traversedPointIndex.coerceIn(0, route.points.lastIndex)
        val remaining = route.points.subList(startIdx, route.points.size)
        return client.searchAlongRoute(category, remaining, apiLanguageTag(), prefs.tomtomApiKey)
            .map { SearchCoordinateHelper.deduplicatePlaces(it) }
    }

    suspend fun reverseGeocode(lat: Double, lon: Double): Result<PlaceResult> {
        return client.reverseGeocode(lat, lon, apiLanguageTag(), prefs.tomtomApiKey)
    }

    fun recalculatePreviewIfActive() {
        val cur = _state.value
        if (cur.mode == NavMode.PREVIEW && cur.route != null) {
            previewRouteTo(cur.route.destination, autoStart = false, waypoints = cur.waypoints)
        }
    }

    fun addWaypointStop(stop: PlaceResult) {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        val updatedWaypoints = cur.waypoints + stop
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        previewRouteTo(dest, autoStart = keepNavigating, waypoints = updatedWaypoints)
    }

    fun previewRouteTo(
        destination: PlaceResult,
        autoStart: Boolean = false,
        waypoints: List<PlaceResult> = emptyList(),
        vehicleHeadingDeg: Int? = null,
        travelModeOverride: TravelMode? = null
    ) {
        val key = prefs.tomtomApiKey
        if (key.isBlank()) {
            _state.update { it.copy(errorMessage = appContext.getString(R.string.missing_api_key)) }
            return
        }
        val mode = travelModeOverride ?: prefs.travelMode
        savedPlaces.addRecent(destination)
        scope.launch {
            val result = client.calculateRoutes(
                origin = _state.value.currentLocation,
                destination = destination,
                language = apiLanguageTag(),
                apiKey = key,
                avoidTolls = prefs.avoidTolls,
                avoidHighways = prefs.avoidHighways,
                avoidFerries = prefs.avoidFerries,
                travelMode = mode,
                maxAlternatives = if (waypoints.isNotEmpty()) 0 else 2,
                waypoints = waypoints.map { it.point },
                vehicleHeadingDeg = vehicleHeadingDeg
            )
            result.onSuccess { plans ->
                val withWp = plans.map { it.copy(waypoints = waypoints) }
                applySelectedRoute(withWp, 0, autoStart, waypoints, mode)
                if (autoStart) {
                    runCatching { NavigationService.start(appContext) }
                    runCatching { announceTieredPromptIfNeeded() }
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isRerouting = false,
                        errorMessage = err.message ?: appContext.getString(R.string.route_error)
                    )
                }
            }
        }
    }

    fun selectAlternativeRoute(index: Int) {
        val cur = _state.value
        if (index !in cur.alternatives.indices) return
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        altRouteTracker.reset()
        applySelectedRoute(
            cur.alternatives,
            index,
            autoStart = keepNavigating,
            waypoints = cur.waypoints,
            travelMode = cur.travelMode
        )
    }

    fun cycleAlternativeRoute() {
        val cur = _state.value
        if (cur.alternatives.size < 2) return
        val nextIdx = (cur.selectedRouteIndex + 1) % cur.alternatives.size
        selectAlternativeRoute(nextIdx)
    }

    private fun applySelectedRoute(
        plans: List<RoutePlan>,
        index: Int,
        autoStart: Boolean,
        waypoints: List<PlaceResult>,
        travelMode: TravelMode = _state.value.travelMode
    ) {
        val plan = plans.getOrNull(index) ?: return
        resetPromptTracking()
        val firstStepIdx = if (plan.steps.size > 1 && plan.steps[0].maneuver == ManeuverKind.DEPART) 1 else 0
        val distToStep = plan.steps.getOrNull(firstStepIdx)?.routeOffsetMeters
            ?.takeIf { it > 0 }
            ?: plan.steps.getOrNull(firstStepIdx)?.let {
                GeoMath.distanceMeters(_state.value.currentLocation, it.point).roundToInt()
            } ?: plan.lengthMeters

        if (autoStart) {
            navigationStartTimeMs = System.currentTimeMillis()
            lastFasterRouteCheckMs = navigationStartTimeMs
        }
        _state.update {
            val upcoming = if (autoStart) GeoMath.findUpcomingIncident(it.incidents, plan.points, 0) else null
            val activeReports = roadReports?.getActiveReports() ?: it.roadReports
            val upcomingRep = if (autoStart) {
                GeoMath.findUpcomingReport(activeReports.filterNot { r -> r.id in dismissedReportIds }, plan.points, 0)
            } else null
            it.copy(
                mode = if (autoStart) NavMode.NAVIGATING else NavMode.PREVIEW,
                routeId = routeIdCounter.incrementAndGet(),
                route = plan,
                alternatives = plans,
                selectedRouteIndex = index,
                waypoints = waypoints,
                traversedPointIndex = 0,
                snappedLocation = null,
                currentStepIndex = firstStepIdx,
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = plan.lengthMeters,
                remainingTimeSeconds = plan.travelTimeSeconds,
                trafficDelaySeconds = plan.trafficDelaySeconds,
                currentSpeedLimitKmh = if (travelMode == TravelMode.CAR) {
                    plan.speedLimitSections.firstOrNull()?.maxSpeedKmh
                } else null,
                travelMode = travelMode,
                upcomingIncident = upcoming,
                roadReports = activeReports,
                upcomingReport = upcomingRep?.first,
                distanceToUpcomingReportMeters = upcomingRep?.second,
                fasterRoute = null,
                tripSummary = null,
                isOverSpeedLimit = false,
                isRerouting = false,
                errorMessage = null
            )
        }
    }

    fun startNavigation() {
        val route = _state.value.route ?: return
        resetPromptTracking()
        announcedIncidentIds.clear()
        announcedReportIds.clear()
        navigationStartTimeMs = System.currentTimeMillis()
        lastFasterRouteCheckMs = navigationStartTimeMs
        _state.update {
            val activeReports = roadReports?.getActiveReports() ?: it.roadReports
            val upcomingRep = GeoMath.findUpcomingReport(
                activeReports.filterNot { r -> r.id in dismissedReportIds },
                route.points,
                0
            )
            it.copy(
                mode = NavMode.NAVIGATING,
                traversedPointIndex = 0,
                remainingDistanceMeters = route.lengthMeters,
                remainingTimeSeconds = route.travelTimeSeconds,
                trafficDelaySeconds = route.trafficDelaySeconds,
                upcomingIncident = GeoMath.findUpcomingIncident(it.incidents, route.points, 0),
                roadReports = activeReports,
                upcomingReport = upcomingRep?.first,
                distanceToUpcomingReportMeters = upcomingRep?.second,
                fasterRoute = null,
                tripSummary = null,
                errorMessage = null
            )
        }
        runCatching { NavigationService.start(appContext) }
        runCatching { announceTieredPromptIfNeeded() }
        runCatching { announceUpcomingIncidentIfNeeded() }
        runCatching { announceUpcomingReportIfNeeded() }
    }

    fun stopNavigation() {
        stopSimulation()
        resetPromptTracking()
        announcedIncidentIds.clear()
        announcedReportIds.clear()
        altRouteTracker.reset()
        _state.update {
            it.copy(
                mode = NavMode.EXPLORE,
                route = null,
                alternatives = emptyList(),
                selectedRouteIndex = 0,
                waypoints = emptyList(),
                traversedPointIndex = 0,
                snappedLocation = null,
                currentStepIndex = 0,
                distanceToNextStepMeters = 0,
                remainingDistanceMeters = 0,
                remainingTimeSeconds = 0,
                trafficDelaySeconds = 0,
                currentSpeedLimitKmh = null,
                upcomingIncident = null,
                upcomingReport = null,
                distanceToUpcomingReportMeters = null,
                upcomingCamera = null,
                distanceToUpcomingCameraMeters = null,
                fasterRoute = null,
                isSimulating = false,
                tripSummary = null,
                isOverSpeedLimit = false,
                isRerouting = false,
                errorMessage = null
            )
        }
        // Only stop Foreground Service when BOTH Car Session is disconnected AND navigation is idle.
        NavigationService.stopIfIdle(appContext, NavMode.EXPLORE)
    }

    fun onLocationUpdate(
        point: GeoPoint,
        bearingDeg: Float,
        speedMps: Float,
        accuracyMeters: Float = 15f,
        fromSimulation: Boolean = false
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        // Remember where the phone really is, even while a simulation hides real fixes,
        // so stopping the simulation can return the user to their true position.
        if (!fromSimulation) {
            lastRealFix = RealFix(
                point = point,
                bearingDeg = if (bearingDeg.isFinite()) bearingDeg else 0f,
                accuracyMeters = if (accuracyMeters.isFinite()) accuracyMeters else 15f
            )
            detectCountryCodeIfNeeded(point)
        }
        // While a simulated drive runs, real GPS fixes (phone, car, foreground service) must not
        // mix with simulated ones: they made the car jump, read 0 km/h and trigger false reroutes.
        if (_state.value.isSimulating && !fromSimulation) return
        val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
        val safeSpeedMps = if (speedMps.isFinite() && speedMps >= 0f) speedMps else 0f
        val safeAccuracy = if (accuracyMeters.isFinite()) accuracyMeters else 15f

        val speedKmh = if (fromSimulation) {
            max(0, (safeSpeedMps * 3.6f).roundToInt())
        } else {
            val smoothed = SpeedHudPolicy.smoothSpeedKmh(smoothedSpeedKmh, safeSpeedMps)
            smoothedSpeedKmh = smoothed
            smoothed.roundToInt().coerceAtLeast(0)
        }
        val cur = _state.value
        val hasValidBearing = speedKmh >= MIN_BEARING_SPEED_KMH && safeBearing > 0f

        if (cur.mode != NavMode.NAVIGATING || cur.route == null) {
            val isCarMode = cur.travelMode == TravelMode.CAR
            val freeLimit = if (isCarMode) cur.currentSpeedLimitKmh else null
            val freeOverLimit = if (isCarMode) SpeedHudPolicy.isOverSpeedLimit(speedKmh, freeLimit) else false
            val effectiveFreeBearing = if (hasValidBearing) safeBearing else cur.bearingDegrees
            val nowMs = System.currentTimeMillis()
            val camAlert = if (isCarMode && !fromSimulation && prefs.speedAlertsEnabled) {
                evaluateApproachingCamera(point, effectiveFreeBearing, hasValidBearing, nowMs, cur.voiceMuted)
            } else null
            _state.update {
                it.copy(
                    currentLocation = point,
                    snappedLocation = null,
                    accuracyMeters = safeAccuracy,
                    bearingDegrees = effectiveFreeBearing,
                    speedKmh = speedKmh,
                    isOverSpeedLimit = freeOverLimit,
                    upcomingCamera = camAlert?.camera,
                    distanceToUpcomingCameraMeters = camAlert?.distanceMeters
                )
            }
            if (isCarMode && !fromSimulation) {
                refreshFreeDriveSpeedLimitIfDue(point, nowMs)
            }
            return
        }

        val route = cur.route
        // Drop stops already reached so a reroute never sends the driver back to them.
        var pendingStops = cur.waypoints
        while (pendingStops.isNotEmpty() &&
            GeoMath.distanceMeters(point, pendingStops.first().point) <= STOP_REACHED_M
        ) {
            pendingStops = pendingStops.drop(1)
        }
        val distToDest = GeoMath.distanceMeters(point, route.destination.point)
        if (distToDest <= ARRIVAL_THRESHOLD_M) {
            stopSimulation()
            val now = System.currentTimeMillis()
            val elapsedSec = if (navigationStartTimeMs > 0L) {
                ((now - navigationStartTimeMs) / 1000L).toInt().coerceAtLeast(1)
            } else route.travelTimeSeconds
            // Auto-save parked car pin on arrival
            savedPlaces.parkedCar = ParkedCar(
                point = point,
                savedAtMillis = now,
                address = route.destination.name
            )
            _state.update {
                it.copy(
                    mode = NavMode.ARRIVED,
                    currentLocation = point,
                    snappedLocation = route.destination.point,
                    accuracyMeters = safeAccuracy,
                    traversedPointIndex = route.points.lastIndex.coerceAtLeast(0),
                    speedKmh = speedKmh,
                    isOverSpeedLimit = false,
                    upcomingIncident = null,
                    upcomingReport = null,
                    distanceToUpcomingReportMeters = null,
                    upcomingCamera = null,
                    distanceToUpcomingCameraMeters = null,
                    fasterRoute = null,
                    isSimulating = false,
                    tripSummary = TripSummary(
                        destinationName = route.destination.name,
                        distanceMeters = route.lengthMeters,
                        elapsedSeconds = elapsedSec,
                        arrivedAtMillis = now
                    ),
                    distanceToNextStepMeters = 0,
                    remainingDistanceMeters = 0,
                    remainingTimeSeconds = 0
                )
            }
            if (!cur.voiceMuted) speakSafely(appContext.getString(R.string.arrived))
            NavigationService.stopIfIdle(appContext, NavMode.ARRIVED)
            return
        }

        // Forward-biased polyline snap prevents backward jumps on U-turns / cloverleafs
        val snap = GeoMath.snapToPolyline(point, route.points, hintSegmentIndex = cur.traversedPointIndex)
        // A weak GPS fix (towers, tunnels, parking) widens the margin to avoid false reroutes.
        val offRouteLimit = (safeAccuracy * 1.5).coerceIn(OFF_ROUTE_THRESHOLD_M, MAX_OFF_ROUTE_THRESHOLD_M)
        val isOnRoute = snap.distanceOffRouteMeters <= offRouteLimit
        // Strict road-snap: only snap when within 18m AND GPS bearing is within 45 deg of segment.
        // Otherwise show the driver's real filtered GPS position and heading immediately.
        val snapAligned = GeoMath.isSnapAligned(
            snap = snap,
            polyline = route.points,
            actualBearingDeg = safeBearing,
            hasValidBearing = hasValidBearing
        )
        val snappedPos = if (snapAligned) snap.snappedPoint else point
        val alongDist = snap.distanceAlongRouteMeters
        val totalLen = snap.totalRouteLengthMeters.takeIf { it > 1.0 } ?: route.lengthMeters.toDouble().coerceAtLeast(1.0)
        val remainingDist = snap.remainingDistanceMeters.roundToInt()
        val remainingSec = EtaMath.remainingSeconds(
            steps = route.steps,
            alongMeters = alongDist * (route.lengthMeters / totalLen),
            routeLengthMeters = route.lengthMeters.toDouble(),
            routeTravelSeconds = route.travelTimeSeconds
        )

        // Reliable along-route step progression
        var stepIdx = cur.currentStepIndex.coerceIn(0, max(0, route.steps.lastIndex))
        while (stepIdx < route.steps.lastIndex) {
            val step = route.steps[stepIdx]
            val passedByOffset = step.routeOffsetMeters > 0 && alongDist >= (step.routeOffsetMeters - STEP_ADVANCE_THRESHOLD_M)
            val passedByProximity = GeoMath.distanceMeters(snappedPos, step.point) <= STEP_ADVANCE_THRESHOLD_M
            if (passedByOffset || passedByProximity) {
                stepIdx++
            } else {
                break
            }
        }

        val activeStep = route.steps.getOrNull(stepIdx)
        val distToStep = if (activeStep != null && activeStep.routeOffsetMeters > 0) {
            (activeStep.routeOffsetMeters - alongDist).roundToInt().coerceAtLeast(0)
        } else {
            activeStep?.let { GeoMath.distanceMeters(snappedPos, it.point).roundToInt() } ?: remainingDist
        }

        // Ignore low-speed GPS bearing noise (< 3 km/h); never snap bearing if misaligned
        val effectiveBearing = when {
            hasValidBearing -> safeBearing
            speedKmh < MIN_BEARING_SPEED_KMH -> cur.bearingDegrees
            snapAligned && snap.segmentIndex < route.points.lastIndex ->
                GeoMath.bearingDegrees(route.points[snap.segmentIndex], route.points[snap.segmentIndex + 1])
            else -> cur.bearingDegrees
        }

        // Live speed limit lookup from snapped segment index
        val routeSpeedLimit = route.speedLimitSections
            .firstOrNull { snap.segmentIndex in it.startPointIndex..it.endPointIndex }
            ?.maxSpeedKmh
        val speedLimit = routeSpeedLimit ?: cur.currentSpeedLimitKmh
        val overLimit = SpeedHudPolicy.isOverSpeedLimit(speedKmh, speedLimit, SPEED_ALERT_TOLERANCE_KMH)

        val now = System.currentTimeMillis()
        if (overLimit && speedLimit != null && prefs.speedAlertsEnabled && !cur.voiceMuted &&
            (now - lastSpeedAlertTimeMs) > SPEED_ALERT_COOLDOWN_MS
        ) {
            lastSpeedAlertTimeMs = now
            speakSafely(appContext.getString(R.string.speed_alert_spoken, speedLimit))
        }

        // Auto-adopt a displayed alternative route when the driver physically turns onto it (~45m)
        if (!fromSimulation && cur.alternatives.size > 1) {
            val adoptedIdx = altRouteTracker.update(
                currentPos = point,
                activeRouteDistMeters = snap.distanceOffRouteMeters,
                alternatives = cur.alternatives,
                activeRouteIndex = cur.selectedRouteIndex
            )
            if (adoptedIdx != null) {
                selectAlternativeRoute(adoptedIdx)
                return
            }
        }

        val shouldReroute = !isOnRoute &&
            !cur.isRerouting &&
            (now - lastRerouteTimeMs) > REROUTE_COOLDOWN_MS

        val upcomingIncident = GeoMath.findUpcomingIncident(cur.incidents, route.points, snap.segmentIndex)
        val activeReports = roadReports?.getActiveReports(now) ?: cur.roadReports
        val upcomingReportPair = GeoMath.findUpcomingReport(
            activeReports.filterNot { it.id in dismissedReportIds },
            route.points,
            snap.segmentIndex
        )

        val isCarMode = cur.travelMode == TravelMode.CAR
        val camAlert = if (isCarMode && !fromSimulation && prefs.speedAlertsEnabled) {
            evaluateApproachingCamera(snappedPos, effectiveBearing, hasValidBearing, now, cur.voiceMuted)
        } else null
        _state.update {
            it.copy(
                currentLocation = point,
                snappedLocation = snappedPos,
                accuracyMeters = safeAccuracy,
                bearingDegrees = effectiveBearing,
                speedKmh = speedKmh,
                currentSpeedLimitKmh = if (isCarMode) speedLimit else null,
                isOverSpeedLimit = if (isCarMode) overLimit else false,
                traversedPointIndex = snap.segmentIndex,
                waypoints = pendingStops,
                currentStepIndex = stepIdx,
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = remainingDist,
                remainingTimeSeconds = remainingSec,
                upcomingIncident = upcomingIncident,
                roadReports = activeReports,
                upcomingReport = upcomingReportPair?.first,
                distanceToUpcomingReportMeters = upcomingReportPair?.second,
                upcomingCamera = camAlert?.camera,
                distanceToUpcomingCameraMeters = camAlert?.distanceMeters,
                isRerouting = it.isRerouting || shouldReroute
            )
        }

        if (isCarMode && routeSpeedLimit == null && !fromSimulation) {
            refreshFreeDriveSpeedLimitIfDue(point, now)
        }

        if (shouldReroute) {
            lastRerouteTimeMs = now
            if (!cur.voiceMuted) speakSafely(appContext.getString(R.string.rerouting))
            previewRouteTo(
                route.destination,
                autoStart = true,
                waypoints = pendingStops,
                vehicleHeadingDeg = if (hasValidBearing) safeBearing.roundToInt() else null,
                travelModeOverride = cur.travelMode
            )
        } else {
            announceTieredPromptIfNeeded()
            announceUpcomingIncidentIfNeeded()
            announceUpcomingReportIfNeeded()
            checkFasterRouteIfDue(now)
        }
    }

    private fun evaluateApproachingCamera(
        point: GeoPoint,
        bearingDeg: Float,
        hasReliableBearing: Boolean,
        nowMs: Long,
        voiceMuted: Boolean
    ): CameraAlertState? {
        val store = cameraStore ?: return null
        val allCameras = store.getAllCameras()
        if (allCameras.isEmpty()) return null
        val alert = CameraAlertEngine.findApproachingCamera(
            cameras = allCameras,
            currentPos = point,
            currentBearingDeg = bearingDeg,
            hasReliableBearing = hasReliableBearing,
            cooldownMap = cameraAlertCooldowns,
            nowMs = nowMs
        ) ?: return null
        cameraAlertCooldowns[alert.camera.id] = nowMs
        if (!voiceMuted) {
            speakSafely(
                appContext.getString(
                    R.string.camera_ahead_spoken,
                    cameraTypeLabel(alert.camera.type),
                    alert.distanceMeters
                )
            )
        }
        return alert
    }

    private fun detectCountryCodeIfNeeded(point: GeoPoint) {
        val prev = lastCountryDetectPoint
        if (prev != null && currentCountryCode != null && GeoMath.distanceMeters(prev, point) < COUNTRY_DETECT_MIN_MOVE_M) {
            return
        }
        lastCountryDetectPoint = point
        computeScope.launch(Dispatchers.IO) {
            val code = runCatching {
                if (!Geocoder.isPresent()) return@runCatching null
                @Suppress("DEPRECATION")
                val list = Geocoder(appContext, Locale.US).getFromLocation(point.lat, point.lon, 1)
                list?.firstOrNull()?.countryCode?.trim()?.uppercase(Locale.ROOT)
                    ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
            }.getOrNull()
            if (code != null) {
                currentCountryCode = code
            }
        }
    }

    private fun refreshFreeDriveSpeedLimitIfDue(point: GeoPoint, nowMs: Long) {
        val apiKey = prefs.tomtomApiKey
        if (apiKey.isBlank()) return
        val elapsed = nowMs - lastFreeDriveSpeedLookupMs
        val prevPt = lastFreeDriveSpeedLookupPoint
        val movedM = if (prevPt != null) GeoMath.distanceMeters(prevPt, point) else Double.MAX_VALUE
        if (elapsed < FREE_DRIVE_SPEED_LIMIT_MIN_INTERVAL_MS) return
        if (prevPt != null && movedM < FREE_DRIVE_SPEED_LIMIT_MIN_MOVE_M && elapsed < FREE_DRIVE_SPEED_LIMIT_MAX_AGE_MS) {
            return
        }
        lastFreeDriveSpeedLookupMs = nowMs
        lastFreeDriveSpeedLookupPoint = point
        computeScope.launch(Dispatchers.IO) {
            client.reverseGeocodeDetails(point.lat, point.lon, apiLanguageTag(), apiKey)
                .onSuccess { details ->
                    details.countryCode?.let { currentCountryCode = it }
                    val limit = details.speedLimitKmh
                    if (limit != null) {
                        _state.update { st ->
                            if (st.travelMode != TravelMode.CAR) return@update st
                            val activeRouteLimit = if (st.mode == NavMode.NAVIGATING) {
                                st.route?.speedLimitSections
                                    ?.firstOrNull { st.traversedPointIndex in it.startPointIndex..it.endPointIndex }
                                    ?.maxSpeedKmh
                            } else null
                            val effectiveLimit = activeRouteLimit ?: limit
                            st.copy(
                                currentSpeedLimitKmh = effectiveLimit,
                                isOverSpeedLimit = SpeedHudPolicy.isOverSpeedLimit(
                                    st.speedKmh,
                                    effectiveLimit,
                                    SPEED_ALERT_TOLERANCE_KMH
                                )
                            )
                        }
                    }
                }
        }
    }

    private fun announceUpcomingReportIfNeeded() {
        val st = _state.value
        if (st.voiceMuted || st.mode != NavMode.NAVIGATING) return
        val rep = st.upcomingReport ?: return
        val dist = st.distanceToUpcomingReportMeters ?: return
        if (announcedReportIds.add(rep.id)) {
            speakSafely(appContext.getString(R.string.report_ahead_spoken, hazardLabel(rep.kind), dist))
        }
    }

    private fun checkFasterRouteIfDue(nowMs: Long) {
        val cur = _state.value
        if (cur.travelMode != TravelMode.CAR) return
        val route = cur.route ?: return
        if (cur.mode != NavMode.NAVIGATING || cur.isSimulating || cur.isRerouting || cur.fasterRoute != null) return
        if (cur.remainingTimeSeconds < FASTER_ROUTE_MIN_REMAINING_SEC) return
        if (prefs.tomtomApiKey.isBlank()) return
        if ((nowMs - lastFasterRouteCheckMs) < FASTER_ROUTE_CHECK_INTERVAL_MS) return

        lastFasterRouteCheckMs = nowMs
        val origin = cur.displayLocation
        val currentRemainingSec = cur.remainingTimeSeconds
        scope.launch {
            client.calculateRoutes(
                origin = origin,
                destination = route.destination,
                language = apiLanguageTag(),
                apiKey = prefs.tomtomApiKey,
                avoidTolls = prefs.avoidTolls,
                avoidHighways = prefs.avoidHighways,
                avoidFerries = prefs.avoidFerries,
                travelMode = TravelMode.CAR,
                maxAlternatives = 2,
                waypoints = cur.waypoints.map { it.point }
            ).onSuccess { plans ->
                val best = pickFasterRouteCandidate(currentRemainingSec, plans) ?: return@onSuccess
                val (candidate, savedSec) = best
                if (_state.value.mode == NavMode.NAVIGATING) {
                    val savedMin = (savedSec / 60).coerceAtLeast(1)
                    val label = appContext.getString(R.string.faster_route_saved_fmt, savedMin)
                    _state.update {
                        it.copy(fasterRoute = FasterRouteSuggestion(candidate, savedSec, label))
                    }
                    if (!_state.value.voiceMuted) {
                        speakSafely(appContext.getString(R.string.faster_route_spoken, savedMin))
                    }
                }
            }
        }
    }

    private fun announceUpcomingIncidentIfNeeded() {
        val st = _state.value
        if (st.travelMode != TravelMode.CAR) return
        if (st.voiceMuted || st.mode != NavMode.NAVIGATING) return
        val inc = st.upcomingIncident ?: return
        if (announcedIncidentIds.add(inc.id)) {
            speakSafely(appContext.getString(R.string.incident_ahead_spoken, inc.description))
        }
    }

    private fun resetPromptTracking() {
        lastPromptStepIndex = -1
        spokenTiersForStep.clear()
    }

    private fun announceTieredPromptIfNeeded() {
        val st = _state.value
        if (st.voiceMuted || st.mode != NavMode.NAVIGATING) return
        val step = st.currentStep ?: return
        if (st.currentStepIndex != lastPromptStepIndex) {
            lastPromptStepIndex = st.currentStepIndex
            spokenTiersForStep.clear()
        }
        val d = st.distanceToNextStepMeters
        val tier = when {
            d <= TIER_NOW_M -> TIER_NOW_M
            d <= TIER_150_M -> TIER_150_M
            d <= TIER_500_M -> TIER_500_M
            spokenTiersForStep.isEmpty() -> TIER_INITIAL
            else -> return
        }
        if (spokenTiersForStep.add(tier)) {
            val isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true)
            val spoken = formatSpokenStep(step, isArabic)
            val prompt = when (tier) {
                TIER_500_M -> appContext.getString(R.string.voice_in_meters_fmt, 500, spoken)
                TIER_150_M -> appContext.getString(R.string.voice_in_meters_fmt, 150, spoken)
                else -> spoken
            }
            speakSafely(prompt)
        }
    }

    companion object {
        internal fun formatSpokenStep(step: NavStep, isArabic: Boolean): String {
            val base = step.instruction.trim()
            if (step.maneuver == ManeuverKind.ROUNDABOUT) {
                val exit = step.roundaboutExitNumber
                if (exit != null && exit > 0) {
                    val hasExitWord = base.contains("exit", ignoreCase = true) ||
                        base.contains("مخرج")
                    if (!hasExitWord) {
                        val suffix = if (isArabic) "خذ المخرج $exit" else "Take exit $exit"
                        return if (base.isNotBlank()) "$base، $suffix" else suffix
                    }
                }
            }
            if (step.maneuver == ManeuverKind.SLIGHT_RIGHT) {
                val hasCue = base.contains("right", ignoreCase = true) || base.contains("اليمين") || base.contains("يمين")
                if (!hasCue) return if (isArabic) "الزم اليمين" else "Keep right"
            }
            if (step.maneuver == ManeuverKind.SLIGHT_LEFT) {
                val hasCue = base.contains("left", ignoreCase = true) || base.contains("اليسار") || base.contains("يسار")
                if (!hasCue) return if (isArabic) "الزم اليسار" else "Keep left"
            }
            return base
        }

        const val ARRIVAL_THRESHOLD_M = 35.0
        const val STEP_ADVANCE_THRESHOLD_M = 28.0
        const val OFF_ROUTE_THRESHOLD_M = 70.0
        const val MAX_OFF_ROUTE_THRESHOLD_M = 150.0
        const val STOP_REACHED_M = 80.0
        const val REROUTE_COOLDOWN_MS = 12_000L
        const val SPEED_ALERT_TOLERANCE_KMH = 5
        const val SPEED_ALERT_COOLDOWN_MS = 25_000L
        const val MIN_BEARING_SPEED_KMH = 3
        const val INCIDENTS_REFRESH_MS = 90_000L
        const val FASTER_ROUTE_CHECK_INTERVAL_MS = 210_000L // ~3.5 minutes
        const val FASTER_ROUTE_MIN_SAVINGS_SEC = 180
        const val FASTER_ROUTE_MIN_REMAINING_SEC = 480

        internal fun pickFasterRouteCandidate(
            currentRemainingSec: Int,
            candidates: List<RoutePlan>,
            minSavingsSec: Int = FASTER_ROUTE_MIN_SAVINGS_SEC
        ): Pair<RoutePlan, Int>? {
            val best = candidates
                .filter { it.points.size >= 2 && it.travelTimeSeconds > 0 }
                .minByOrNull { it.travelTimeSeconds }
                ?: return null
            val savedSec = currentRemainingSec - best.travelTimeSeconds
            return if (savedSec >= minSavingsSec) best to savedSec else null
        }
        const val FREE_DRIVE_SPEED_LIMIT_MIN_INTERVAL_MS = 15_000L
        const val FREE_DRIVE_SPEED_LIMIT_MAX_AGE_MS = 35_000L
        const val FREE_DRIVE_SPEED_LIMIT_MIN_MOVE_M = 150.0
        const val COUNTRY_DETECT_MIN_MOVE_M = 5_000.0

        private const val TIER_INITIAL = 1000
        private const val TIER_500_M = 500
        private const val TIER_150_M = 150
        private const val TIER_NOW_M = 45
    }
}
