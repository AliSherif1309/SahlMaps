package com.sahl.maps.nav

import android.content.Context
import android.location.Geocoder
import android.net.Uri
import com.sahl.maps.R
import com.sahl.maps.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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
    private val cameraStore: CameraStore? = null,
    private val googleClient: GoogleRoutesClient = GoogleRoutesClient(),
    voiceOverride: VoiceGuidance? = null
) {

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val navDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val computeScope = CoroutineScope(SupervisorJob() + navDispatcher)
    private val voice: VoiceGuidance? = voiceOverride
        ?: if (enableVoice) runCatching { VoiceGuidance(appContext) }.getOrNull() else null
    private val routeIdCounter = AtomicLong(1L)
    private val routingGeneration = AtomicLong(0L)
    private var routingJob: Job? = null
    private var fasterRouteJob: Job? = null

    private fun isArabicLocale(): Boolean =
        appContext.resources.configuration.locales.get(0)?.language?.equals("ar", ignoreCase = true)
            ?: Locale.getDefault().language.equals("ar", ignoreCase = true)

    private fun speakSafely(text: String, priority: VoiceGuidance.Priority = VoiceGuidance.Priority.NORMAL) {
        val isAr = isArabicLocale()
        runCatching { voice?.speak(text, isArabic = isAr, priority = priority) }
    }

    fun isVoiceGuidanceReady(): Boolean = voice?.isReady() == true

    fun speakTestPrompt(text: String) {
        speakSafely(text, VoiceGuidance.Priority.HIGH)
    }

    /**
     * Repeats the current turn instruction at high priority on user request
     * (e.g., long-pressing the maneuver banner). Returns false if not actively
     * navigating, there is no current step, or voice is muted.
     */
    fun repeatCurrentInstruction(): Boolean {
        val st = _state.value
        if (st.mode != NavMode.NAVIGATING) return false
        if (st.voiceMode == MapsPrefs.VoiceMode.MUTED) return false
        val step = st.currentStep ?: return false
        val isArabic = isArabicLocale()
        val distanceMeters = st.distanceToNextStepMeters
        val rounded = roundVoiceDistance(distanceMeters)
        val spokenStep = formatSpokenStep(step, isArabic).trim()
        val tier = when {
            distanceMeters < IMMEDIATE_VOICE_DISTANCE_M -> TIER_NOW_M
            rounded >= 1000 -> TIER_FAR_M
            else -> TIER_500_M
        }
        val prompt = formatTurnPrompt(
            tier = tier,
            distanceMeters = distanceMeters,
            spokenStep = spokenStep,
            isArabic = isArabic
        ).ifBlank { com.sahl.maps.ui.Formatters.formatStepInstruction(appContext, step) }
        if (prompt.isBlank()) return false
        speakSafely(prompt, VoiceGuidance.Priority.HIGH)
        return true
    }

    private val _state = MutableStateFlow(
        NavState(
            voiceMuted = prefs.voiceMode == MapsPrefs.VoiceMode.MUTED,
            voiceMode = prefs.voiceMode,
            showTraffic = prefs.showTraffic,
            travelMode = prefs.travelMode,
            roadReports = roadReports?.getActiveReports().orEmpty()
        )
    )
    val state: StateFlow<NavState> = _state.asStateFlow()

    // Tracks which distance tiers have already been spoken for the current step index
    private val promptLock = Any()
    @Volatile private var lastPromptStepIndex: Int = -1
    private val spokenTiersForStep = ConcurrentHashMap.newKeySet<Int>()
    private val announcedIncidentIds = ConcurrentHashMap.newKeySet<String>()
    private val incidentAlertDeduplicator = IncidentAlertDeduplicator()
    private val speedBumpPolicy = SpeedBumpWarningPolicy()
    @Volatile var savedBumpsStore: com.sahl.maps.data.SavedBumpsStore? = null
    private val announcedReportIds = ConcurrentHashMap.newKeySet<String>()
    private val dismissedReportIds = ConcurrentHashMap.newKeySet<String>()
    private val cameraAlertCooldowns = ConcurrentHashMap<String, Long>()
    @Volatile private var activeCameraId: String? = null
    @Volatile private var activeCameraMinDistMeters: Int? = null
    private val altRouteTracker = AlternativeRoutePolicy.AutoAdoptTracker()
    private val precomputedGeoms = ConcurrentHashMap<Long, PrecomputedRouteGeometry>()
    @Volatile private var lastIncidentsFetchMs: Long = 0L
    @Volatile private var lastRerouteTimeMs: Long = 0L
    @Volatile private var rerouteFailureCount: Int = 0
    @Volatile private var lastSpeedAlertTimeMs: Long = 0L
    @Volatile private var wasOverSpeedLimit: Boolean = false
    @Volatile private var underLimitSinceMs: Long = 0L
    @Volatile private var lastFasterRouteCheckMs: Long = 0L
    @Volatile private var lastAltRefreshPos: GeoPoint? = null
    @Volatile private var fasterRouteOfferedAtMs: Long = 0L
    @Volatile private var navigationStartTimeMs: Long = 0L
    @Volatile private var tripMaxSpeedKmh: Int = 0
    @Volatile private var tripTimeSavedSeconds: Int = 0
    @Volatile private var consecutiveOffRouteFixes: Int = 0
    @Volatile private var offRouteSinceMs: Long = 0L
    @Volatile private var consecutiveWrongWayFixes: Int = 0
    @Volatile private var wrongWaySinceMs: Long = 0L
    @Volatile private var lastValidNavSpeedKmh: Float = 0f
    @Volatile private var lastValidNavFixWallMs: Long = 0L
    @Volatile private var lastValidNavAlongMeters: Double = -1.0
    @Volatile private var lastMovingBearingDeg: Float = Float.NaN
    @Volatile private var lastMovingBearingWallMs: Long = 0L
    @Volatile private var isTunnelDeadReckoning: Boolean = false
    @Volatile private var cachedActiveReports: List<RoadReport> = roadReports?.getActiveReports().orEmpty()
    @Volatile private var cachedMergedBumpsKey: Long = Long.MIN_VALUE
    @Volatile private var cachedMergedBumps: List<GeoPoint> = emptyList()
    private var simulationJob: Job? = null
    private var tunnelDrJob: Job? = null

    private data class RealFix(
        val point: GeoPoint,
        val bearingDeg: Float,
        val hasBearing: Boolean,
        val accuracyMeters: Float
    )
    private data class PendingLocationFix(
        val point: GeoPoint,
        val bearingDeg: Float,
        val hasBearing: Boolean,
        val speedMps: Float,
        val accuracyMeters: Float,
        val fromSimulation: Boolean,
        val fixElapsedNanos: Long = 0L
    )

    @Volatile private var lastRealFix: RealFix? = null
    @Volatile private var lastAcceptedFixElapsedNanos: Long = 0L
    @Volatile private var lastAcceptedFixWallMs: Long = 0L
    @Volatile private var lastSnappedAlongMeters: Double = -1.0
    @Volatile private var wasSnappedOnRoute: Boolean = false
    @Volatile private var prevNavFixPoint: GeoPoint? = null
    @Volatile private var prevNavFixBearingDeg: Float? = null
    @Volatile private var prevNavFixOffRouteMeters: Double = 0.0
    @Volatile private var prevNavFixWallMs: Long = 0L
    @Volatile private var prevNavSpeedMps: Float? = null
    @Volatile private var consecutiveSuppressedSpikes: Int = 0
    @Volatile private var smoothedSpeedKmh: Float? = null
    @Volatile private var lastFreeDriveSpeedLookupMs: Long = 0L
    @Volatile private var lastFreeDriveSpeedLookupPoint: GeoPoint? = null
    @Volatile private var lastCameraConfirmedLimitKmh: Int? = null
    @Volatile private var lastCameraConfirmedLimitMs: Long = 0L
    @Volatile private var lastCountryDetectPoint: GeoPoint? = null
    @Volatile private var lastCountryDetectFailMs: Long = 0L
    @Volatile private var arrivedDestinationPoint: GeoPoint? = null
    @Volatile private var arrivedDriveAwaySinceMs: Long = 0L
    private var arrivedAutoDismissJob: Job? = null

    @Volatile
    var currentCountryCode: String? = null
        private set

    fun msSinceLastFix(nowWallMs: Long = System.currentTimeMillis()): Long {
        val last = lastAcceptedFixWallMs
        return if (last <= 0L) Long.MAX_VALUE else (nowWallMs - last).coerceAtLeast(0L)
    }

    private val locationChannel = Channel<PendingLocationFix>(Channel.CONFLATED)

    init {
        computeScope.launch {
            for (fix in locationChannel) {
                onLocationUpdate(
                    point = fix.point,
                    bearingDeg = fix.bearingDeg,
                    speedMps = fix.speedMps,
                    accuracyMeters = fix.accuracyMeters,
                    fromSimulation = fix.fromSimulation,
                    hasBearing = fix.hasBearing,
                    fixElapsedNanos = fix.fixElapsedNanos
                )
            }
        }
    }

    /**
     * Coalesces rapid GPS updates and runs snapping/corridor calculations off the main thread
     * on the serialized navigation dispatcher.
     */
    fun submitLocationUpdate(
        point: GeoPoint,
        bearingDeg: Float,
        speedMps: Float,
        accuracyMeters: Float = 15f,
        fromSimulation: Boolean = false,
        hasBearing: Boolean = bearingDeg.isFinite() && bearingDeg != 0f,
        fixElapsedNanos: Long = 0L
    ) {
        if (!fromSimulation && !GpsFixDedupe.shouldAccept(fixElapsedNanos, lastAcceptedFixElapsedNanos)) {
            return
        }
        locationChannel.trySend(
            PendingLocationFix(point, bearingDeg, hasBearing, speedMps, accuracyMeters, fromSimulation, fixElapsedNanos)
        )
    }

    fun apiLanguageTag(): String {
        return if (isArabicLocale()) "ar-SA" else "en-US"
    }

    fun setTravelMode(mode: TravelMode) {
        prefs.travelMode = mode
        _state.update { it.copy(travelMode = mode) }
    }

    fun setTrafficVisible(visible: Boolean) {
        prefs.showTraffic = visible
        _state.update {
            it.copy(
                showTraffic = visible,
                incidents = if (visible) it.incidents else emptyList(),
                upcomingIncident = if (visible) it.upcomingIncident else null
            )
        }
    }

    fun toggleTraffic(): Boolean {
        val next = !_state.value.showTraffic
        setTrafficVisible(next)
        return next
    }

    fun setVoiceMode(mode: MapsPrefs.VoiceMode) {
        prefs.voiceMode = mode
        val muted = mode == MapsPrefs.VoiceMode.MUTED
        _state.update { it.copy(voiceMode = mode, voiceMuted = muted) }
        if (muted) {
            runCatching { voice?.stop() }
        }
    }

    fun cycleVoiceMode(): MapsPrefs.VoiceMode {
        val next = when (_state.value.voiceMode) {
            MapsPrefs.VoiceMode.ALL -> MapsPrefs.VoiceMode.ALERTS_ONLY
            MapsPrefs.VoiceMode.ALERTS_ONLY -> MapsPrefs.VoiceMode.MUTED
            MapsPrefs.VoiceMode.MUTED -> MapsPrefs.VoiceMode.ALL
        }
        setVoiceMode(next)
        return next
    }

    fun setVoiceMuted(muted: Boolean) {
        setVoiceMode(if (muted) MapsPrefs.VoiceMode.MUTED else MapsPrefs.VoiceMode.ALL)
    }

    fun toggleVoiceMute(): Boolean {
        val nextMuted = !_state.value.voiceMuted
        setVoiceMuted(nextMuted)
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
        CameraType.AVERAGE_SPEED -> appContext.getString(R.string.camera_average_speed)
        CameraType.SURVEILLANCE -> appContext.getString(R.string.camera_surveillance)
    }

    fun saveCustomCameraHere(type: CameraType, label: String = ""): CameraPin? {
        val store = cameraStore ?: return null
        val cur = _state.value
        val bearing = cur.bearingDegrees.takeIf { cur.hasValidBearing && it.isFinite() }
        val effectiveLabel = label.trim().ifBlank {
            if (type == CameraType.SPEED || type == CameraType.AVERAGE_SPEED) {
                SpeedHudPolicy.sanitizeSpeedLimitForLocation(cur.currentSpeedLimitKmh, cur.displayLocation)
                    ?.let { "$it km/h" }.orEmpty()
            } else ""
        }
        val pin = store.saveCustomCamera(type, cur.displayLocation, bearing, effectiveLabel)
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
        cachedActiveReports = updatedList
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
        cachedActiveReports = updated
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
        cachedActiveReports = updated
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
        tripTimeSavedSeconds += suggestion.savedSeconds.coerceAtLeast(0)
        val withWp = suggestion.route.copy(waypoints = cur.waypoints)
        fasterRouteOfferedAtMs = 0L
        val (retainedPlans, selectedIdx) = mergeLiveAlternatives(
            activeRoute = withWp,
            divergingCandidates = emptyList(),
            maxAlternatives = 2,
            existingAlternatives = cur.alternatives,
            existingSelectedIndex = -1,
            traversedPointIndex = 0
        )
        applySelectedRoute(retainedPlans, selectedIdx, autoStart = true, waypoints = cur.waypoints, preserveTripStart = true)
        _state.update { it.copy(fasterRoute = null) }
        lastFasterRouteCheckMs = System.currentTimeMillis()
        announceTieredPromptIfNeeded()
        if (wasSimulating) startSimulatedDrive()
    }

    fun dismissFasterRoute() {
        fasterRouteOfferedAtMs = 0L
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
        val parsed = parseGeoUri(uri) ?: return
        when (parsed) {
            is ParsedGeoTarget.Coordinates -> {
                val label = parsed.label?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.dropped_pin_title)
                val dest = PlaceResult(
                    id = "geo:${parsed.point.lat},${parsed.point.lon}",
                    name = label,
                    address = "",
                    point = parsed.point
                )
                previewRouteTo(dest, autoStart = autoStart)
            }
            is ParsedGeoTarget.Query -> {
                scope.launch {
                    searchPlaces(parsed.text).onSuccess { list ->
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
        // Cancel any in-flight live routing / alternative-route requests so simulation never burns API calls.
        routingJob?.cancel()
        routingJob = null
        fasterRouteJob?.cancel()
        fasterRouteJob = null
        _state.update { it.copy(isSimulating = true, isRerouting = false) }
        if (_state.value.mode != NavMode.NAVIGATING) {
            startNavigation(isSimulation = true)
        }
        _state.update { it.copy(isSimulating = true, isRerouting = false) }

        simulationJob = computeScope.launch {
            val pts = route.points
            val cumDist = DoubleArray(pts.size)
            for (i in 1 until pts.size) {
                cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(pts[i - 1], pts[i])
            }
            var segIdx = _state.value.traversedPointIndex.coerceIn(0, pts.lastIndex - 1)
            var segOffsetM = 0.0
            var currentSimSpeedKmh = -1f
            val tickMs = 400L

            while (isActive && _state.value.mode == NavMode.NAVIGATING && segIdx < pts.lastIndex) {
                val limitKmh = route.speedLimitSections
                    .firstOrNull { segIdx in it.startPointIndex..it.endPointIndex }
                    ?.maxSpeedKmh ?: 70
                val cruiseSpeedKmh = limitKmh.coerceIn(45, 95)
                val approxAlongM = cumDist[segIdx] + segOffsetM
                val nextTurnStep = route.steps.firstOrNull {
                    it.routeOffsetMeters > approxAlongM - 5.0 &&
                        it.maneuver != ManeuverKind.STRAIGHT &&
                        it.maneuver != ManeuverKind.DEPART &&
                        it.maneuver != ManeuverKind.ARRIVE
                }
                val distToNextTurnM = if (nextTurnStep != null) {
                    (nextTurnStep.routeOffsetMeters - approxAlongM).toInt().coerceAtLeast(0)
                } else {
                    Int.MAX_VALUE
                }
                val targetSpeedKmh = computeSimulatedSpeedKmh(
                    baseCruiseKmh = cruiseSpeedKmh,
                    distanceToNextTurnMeters = distToNextTurnM,
                    upcomingManeuver = nextTurnStep?.maneuver
                )
                currentSimSpeedKmh = if (currentSimSpeedKmh < 0f) {
                    targetSpeedKmh
                } else {
                    val delta = (targetSpeedKmh - currentSimSpeedKmh).coerceIn(-4.5f, 3.5f)
                    (currentSimSpeedKmh + delta).coerceIn(SIM_TURN_CORNER_SPEED_KMH, cruiseSpeedKmh.toFloat())
                }
                val speedMps = currentSimSpeedKmh / 3.6f
                val stepM = speedMps * (tickMs / 1000.0)

                segOffsetM += stepM
                while (segIdx < pts.lastIndex - 1) {
                    val segLen = GeoMath.distanceMeters(pts[segIdx], pts[segIdx + 1]).coerceAtLeast(1.0)
                    if (segOffsetM >= segLen) {
                        segOffsetM -= segLen
                        segIdx++
                    } else {
                        break
                    }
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
                onLocationUpdate(pos, bearing, speedMps, accuracyMeters = 4f, fromSimulation = true, hasBearing = true)

                if (segIdx >= pts.lastIndex - 1 && t >= 0.98) {
                    onLocationUpdate(route.destination.point, bearing, speedMps, accuracyMeters = 4f, fromSimulation = true, hasBearing = true)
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
                    hasValidBearing = real.hasBearing,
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
        if (!shouldAllowNetworkCallDuringNav(cur.isSimulating, fromSimulation = false)) return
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
            return searchCategory(category).recoverCatching {
                searchPlaces(category).getOrThrow()
            }
        }
        val startIdx = st.traversedPointIndex.coerceIn(0, route.points.lastIndex)
        val remaining = route.points.subList(startIdx, route.points.size)
        if (remaining.size < 2) {
            return searchCategory(category).recoverCatching {
                searchPlaces(category).getOrThrow()
            }
        }
        if (prefs.tomtomApiKey.isNotBlank()) {
            val ttRes = client.searchAlongRoute(category, remaining, apiLanguageTag(), prefs.tomtomApiKey)
            if (ttRes.isSuccess) {
                return ttRes.map { SearchCoordinateHelper.deduplicatePlaces(it) }
            }
        }
        // Graceful fallback to federated search around route midpoint/user location
        return runCatching {
            val anchor = remaining[remaining.size / 2]
            val fed = FederatedSearchEngine.create(appContext, client, savedPlaces)
            val update = fed.search(
                rawQuery = category,
                context = SearchContext(
                    userLocation = anchor,
                    mapCenter = anchor,
                    tomtomApiKey = prefs.tomtomApiKey,
                    googlePlacesApiKey = prefs.googlePlacesApiKey,
                    isArabicUi = isArabicLocale(),
                    countryCode = currentCountryCode
                )
            )
            val deduped = SearchCoordinateHelper.deduplicatePlaces(update.results)
            TomTomClient.rankAlongRouteCandidates(
                candidates = deduped,
                routePoints = remaining,
                maxDetourMeters = 4500,
                limit = 10
            )
        }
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

    fun recalculateActiveOrPreview() {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        when (cur.mode) {
            NavMode.PREVIEW -> previewRouteTo(dest, autoStart = false, waypoints = cur.waypoints)
            NavMode.NAVIGATING -> previewRouteTo(dest, autoStart = true, waypoints = cur.waypoints, isReroute = true)
            else -> Unit
        }
    }

    fun addWaypointStop(stop: PlaceResult) {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        val updatedWaypoints = cur.waypoints + stop
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        previewRouteTo(dest, autoStart = keepNavigating, waypoints = updatedWaypoints)
    }

    fun removeWaypoint(index: Int) {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        if (index !in cur.waypoints.indices) return
        val updatedWaypoints = cur.waypoints.filterIndexed { i, _ -> i != index }
        _state.update { it.copy(waypoints = updatedWaypoints) }
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        previewRouteTo(dest, autoStart = keepNavigating, waypoints = updatedWaypoints)
    }

    fun reorderWaypoints(fromIndex: Int, toIndex: Int) {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        if (fromIndex !in cur.waypoints.indices || toIndex !in cur.waypoints.indices || fromIndex == toIndex) return
        val mutable = cur.waypoints.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        _state.update { it.copy(waypoints = mutable) }
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        previewRouteTo(dest, autoStart = keepNavigating, waypoints = mutable)
    }

    fun clearWaypoints() {
        val cur = _state.value
        val dest = cur.route?.destination ?: return
        if (cur.waypoints.isEmpty()) return
        _state.update { it.copy(waypoints = emptyList()) }
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        previewRouteTo(dest, autoStart = keepNavigating, waypoints = emptyList())
    }

    /**
     * Queries mosques along the remaining route corridor using the active search provider,
     * scores them by minimal lateral detour, and inserts the best match as an intermediate
     * waypoint stop while preserving the original final destination.
     */
    suspend fun addBestMosqueStopOnRoute(): Result<PlaceResult> {
        val st = _state.value
        val route = st.route
            ?: return Result.failure(IllegalStateException("No active route"))
        if (st.mode != NavMode.NAVIGATING || route.points.size < 2) {
            return Result.failure(IllegalStateException("Not navigating"))
        }
        val startIdx = st.traversedPointIndex.coerceIn(0, route.points.lastIndex)
        val remaining = route.points.subList(startIdx, route.points.size)
        val candidatesResult = searchStopsAlongRoute("mosque")
        val candidates = candidatesResult.getOrElse { return Result.failure(it) }
        val best = MosqueOnRoutePolicy.pickBestMosque(candidates, remaining)
            ?: return Result.failure(NoSuchElementException(appContext.getString(R.string.mosque_on_route_none)))
        addWaypointStop(best.place)
        return Result.success(best.place)
    }

    fun previewRouteTo(
        destination: PlaceResult,
        autoStart: Boolean = false,
        waypoints: List<PlaceResult> = emptyList(),
        vehicleHeadingDeg: Int? = null,
        travelModeOverride: TravelMode? = null,
        isReroute: Boolean = false
    ) {
        if (isReroute && !shouldAllowNetworkCallDuringNav(_state.value.isSimulating, fromSimulation = false)) {
            _state.update { it.copy(isRerouting = false) }
            return
        }
        val tomtomKey = prefs.tomtomApiKey
        val googleKey = prefs.googlePlacesApiKey
        val requestedEngine = prefs.routingEngine
        if (!hasUsableRoutingKey(requestedEngine, tomtomKey, googleKey)) {
            _state.update {
                it.copy(
                    isRerouting = false,
                    errorMessage = appContext.getString(R.string.missing_api_key)
                )
            }
            return
        }
        val mode = travelModeOverride ?: prefs.travelMode
        if (!isReroute) {
            savedPlaces.addRecent(destination)
            _state.update {
                it.copy(
                    isCalculatingRoute = true,
                    pendingDestination = destination,
                    errorMessage = null
                )
            }
        }
        val effectiveHeadingDeg = vehicleHeadingDeg ?: resolveLiveHeadingForRouting()
        routingJob?.cancel()
        val reqGen = routingGeneration.incrementAndGet()
        val prevRouteId = _state.value.routeId
        routingJob = scope.launch {
            val outcome = if (isReroute) {
                withTimeoutOrNull(REROUTE_REQUEST_TIMEOUT_MS) {
                    RoutingCoordinator.calculateRoutes(
                        requestedEngine = requestedEngine,
                        origin = _state.value.currentLocation,
                        destination = destination,
                        language = apiLanguageTag(),
                        tomtomApiKey = tomtomKey,
                        googleApiKey = googleKey,
                        avoidTolls = prefs.avoidTolls,
                        avoidHighways = prefs.avoidHighways,
                        avoidFerries = prefs.avoidFerries,
                        avoidUnpaved = prefs.avoidUnpaved,
                        travelMode = mode,
                        maxAlternatives = if (waypoints.isNotEmpty()) 0 else 2,
                        waypoints = waypoints.map { it.point },
                        vehicleHeadingDeg = effectiveHeadingDeg,
                        tomtomClient = client,
                        googleClient = googleClient
                    )
                } ?: run {
                    if (reqGen == routingGeneration.get()) {
                        rerouteFailureCount = (rerouteFailureCount + 1).coerceAtMost(4)
                        _state.update { it.copy(isRerouting = false, isCalculatingRoute = false, pendingDestination = null) }
                    }
                    return@launch
                }
            } else {
                RoutingCoordinator.calculateRoutes(
                    requestedEngine = requestedEngine,
                    origin = _state.value.currentLocation,
                    destination = destination,
                    language = apiLanguageTag(),
                    tomtomApiKey = tomtomKey,
                    googleApiKey = googleKey,
                    avoidTolls = prefs.avoidTolls,
                    avoidHighways = prefs.avoidHighways,
                    avoidFerries = prefs.avoidFerries,
                    avoidUnpaved = prefs.avoidUnpaved,
                    travelMode = mode,
                    maxAlternatives = if (waypoints.isNotEmpty()) 0 else 2,
                    waypoints = waypoints.map { it.point },
                    vehicleHeadingDeg = effectiveHeadingDeg,
                    tomtomClient = client,
                    googleClient = googleClient
                )
            }
            // Drop stale response if a newer route request or stopNavigation() occurred
            if (reqGen != routingGeneration.get()) return@launch
            if (isReroute && (_state.value.mode != NavMode.NAVIGATING || _state.value.routeId != prevRouteId)) {
                return@launch
            }
            emitFallbackNoticeIfNeeded(outcome)
            outcome.result.onSuccess { plans ->
                rerouteFailureCount = 0
                val withWp = plans.map { it.copy(waypoints = waypoints) }
                applySelectedRoute(withWp, 0, autoStart, waypoints, mode, preserveTripStart = isReroute)
                _state.update { it.copy(isCalculatingRoute = false, pendingDestination = null) }
                if (autoStart) {
                    if (!isReroute) runCatching { NavigationService.start(appContext) }
                    runCatching { announceTieredPromptIfNeeded() }
                }
            }.onFailure { err ->
                if (isReroute) rerouteFailureCount = (rerouteFailureCount + 1).coerceAtMost(4)
                val friendlyMsg = when (err) {
                    is TomTomQuotaException -> appContext.getString(R.string.route_error_quota)
                    is TomTomAuthException -> appContext.getString(R.string.route_error_auth)
                    is GoogleRoutesQuotaException -> appContext.getString(R.string.route_error_quota)
                    is GoogleRoutesLocalCapException -> appContext.getString(
                        R.string.routing_fallback_google_local_cap,
                        err.dailyCount,
                        err.dailyCap
                    )
                    is GoogleRoutesAuthException -> appContext.getString(R.string.route_error_auth)
                    is GoogleRoutesBadRequestException -> appContext.getString(R.string.routing_fallback_google_bad_request)
                    else -> err.message ?: appContext.getString(R.string.route_error)
                }
                _state.update {
                    it.copy(
                        isRerouting = false,
                        isCalculatingRoute = false,
                        pendingDestination = null,
                        errorMessage = friendlyMsg
                    )
                }
            }
        }
    }

    private fun emitFallbackNoticeIfNeeded(outcome: RoutingCoordinator.RouteOutcome) {
        val reason = outcome.fallbackReason ?: return
        val msg = when (reason) {
            RoutingCoordinator.FallbackReason.MISSING_GOOGLE_KEY ->
                appContext.getString(R.string.routing_fallback_google_missing_key)
            RoutingCoordinator.FallbackReason.GOOGLE_QUOTA ->
                appContext.getString(R.string.routing_fallback_google_quota)
            RoutingCoordinator.FallbackReason.GOOGLE_LOCAL_CAP ->
                appContext.getString(
                    R.string.routing_fallback_google_local_cap,
                    outcome.localCapCount ?: 0,
                    outcome.localCapLimit ?: 0
                )
            RoutingCoordinator.FallbackReason.GOOGLE_AUTH ->
                appContext.getString(R.string.routing_fallback_google_auth)
            RoutingCoordinator.FallbackReason.GOOGLE_BAD_REQUEST ->
                appContext.getString(R.string.routing_fallback_google_bad_request)
            RoutingCoordinator.FallbackReason.GOOGLE_UNAVAILABLE ->
                appContext.getString(R.string.routing_fallback_google_unavailable)
        }
        _notices.tryEmit(msg)
    }

    fun selectAlternativeRoute(index: Int, silentAutoAdopt: Boolean = false) {
        val cur = _state.value
        if (index !in cur.alternatives.indices) return
        val keepNavigating = cur.mode == NavMode.NAVIGATING
        val wasSimulating = cur.isSimulating
        altRouteTracker.reset()
        applySelectedRoute(
            cur.alternatives,
            index,
            autoStart = keepNavigating,
            waypoints = cur.waypoints,
            travelMode = cur.travelMode,
            preserveTripStart = keepNavigating,
            snapImmediatelyPoint = if (keepNavigating) cur.displayLocation else null
        )
        if (wasSimulating && keepNavigating) {
            startSimulatedDrive()
        }
        if (silentAutoAdopt && cur.voiceMode == MapsPrefs.VoiceMode.ALL) {
            speakSafely(appContext.getString(R.string.route_switched_spoken), VoiceGuidance.Priority.NORMAL)
        }
    }

    fun cycleAlternativeRoute() {
        val cur = _state.value
        if (cur.alternatives.size < 2) return
        val nextIdx = (cur.selectedRouteIndex + 1) % cur.alternatives.size
        selectAlternativeRoute(nextIdx)
    }

    private fun resolveLiveHeadingForRouting(nowMs: Long = System.currentTimeMillis()): Int? {
        val st = _state.value
        if (st.hasValidBearing && st.speedKmh >= 5 && st.bearingDegrees.isFinite()) {
            return st.bearingDegrees.roundToInt()
        }
        val recent = lastMovingBearingDeg
        if (recent.isFinite() && lastMovingBearingWallMs > 0L && (nowMs - lastMovingBearingWallMs) <= RECENT_HEADING_MAX_AGE_MS) {
            return recent.roundToInt()
        }
        return null
    }

    private fun getCachedMergedBumps(routeBumps: List<GeoPoint>): List<GeoPoint> {
        val savedList = savedBumpsStore?.getAll().orEmpty()
        var key = routeBumps.size.toLong() * 31L + savedList.size.toLong()
        routeBumps.firstOrNull()?.let { key = key * 31L + (it.lat * 1e5).toLong() + (it.lon * 1e5).toLong() }
        savedList.firstOrNull()?.let { key = key * 31L + it.id.hashCode().toLong() }
        savedList.lastOrNull()?.let { key = key * 31L + it.id.hashCode().toLong() }
        if (key == cachedMergedBumpsKey) return cachedMergedBumps
        val merged = RouteTrafficSignalEnricher.mergeBumps(routeBumps, savedList.map { it.point })
        cachedMergedBumps = merged
        cachedMergedBumpsKey = key
        return merged
    }

    private fun applySelectedRoute(
        plans: List<RoutePlan>,
        index: Int,
        autoStart: Boolean,
        waypoints: List<PlaceResult>,
        travelMode: TravelMode = _state.value.travelMode,
        preserveTripStart: Boolean = false,
        snapImmediatelyPoint: GeoPoint? = null
    ) {
        val rawPlan = plans.getOrNull(index) ?: return
        val plan = RouteStepAligner.alignRoutePlan(rawPlan)
        val alignedPlans = plans.mapIndexed { i, p -> if (i == index) plan else p }
        resetPromptTracking()
        consecutiveOffRouteFixes = 0
        offRouteSinceMs = 0L
        consecutiveWrongWayFixes = 0
        wrongWaySinceMs = 0L
        _state.update { it.copy(isCalculatingRoute = false, pendingDestination = null) }
        isTunnelDeadReckoning = false
        lastValidNavAlongMeters = -1.0
        lastSnappedAlongMeters = -1.0
        wasSnappedOnRoute = snapImmediatelyPoint != null
        prevNavFixPoint = snapImmediatelyPoint
        prevNavFixBearingDeg = null
        prevNavFixOffRouteMeters = 0.0
        prevNavFixWallMs = 0L
        prevNavSpeedMps = null
        consecutiveSuppressedSpikes = 0
        lastCameraConfirmedLimitKmh = null
        lastCameraConfirmedLimitMs = 0L
        val newRouteId = routeIdCounter.incrementAndGet()
        val geom = GeoMath.precomputeRoute(plan.points)
        precomputedGeoms.clear()
        precomputedGeoms[newRouteId] = geom
        val destSide = computeDestinationSide(plan.points, plan.destination.point)

        var initialTraversed = 0
        var initialSnapped: GeoPoint? = null
        var firstStepIdx = if (
            plan.steps.size > 1 &&
            (plan.steps[0].maneuver == ManeuverKind.DEPART ||
                (plan.steps[0].routeOffsetMeters == 0 && plan.steps[0].maneuver == ManeuverKind.STRAIGHT))
        ) 1 else 0
        var remainingDist = plan.lengthMeters
        var remainingSec = plan.travelTimeSeconds
        if (snapImmediatelyPoint != null && plan.points.size >= 2) {
            val snap = GeoMath.snapToPolylineBearingAware(
                snapImmediatelyPoint, geom, 0, _state.value.bearingDegrees, _state.value.hasValidBearing
            )
            initialTraversed = snap.segmentIndex
            initialSnapped = snap.snappedPoint
            val scale = if (geom.totalLengthMeters > 1.0) plan.lengthMeters / geom.totalLengthMeters else 1.0
            val scaledAlong = snap.distanceAlongRouteMeters * scale
            remainingDist = snap.remainingDistanceMeters.roundToInt()
            remainingSec = EtaMath.remainingSeconds(plan.steps, scaledAlong, plan.lengthMeters.toDouble(), plan.travelTimeSeconds)
            while (firstStepIdx < plan.steps.lastIndex && plan.steps[firstStepIdx].routeOffsetMeters > 0 &&
                scaledAlong > plan.steps[firstStepIdx].routeOffsetMeters + 12.0
            ) {
                firstStepIdx++
            }
        }
        val distToStep = plan.steps.getOrNull(firstStepIdx)?.routeOffsetMeters
            ?.takeIf { it > 0 && snapImmediatelyPoint == null }
            ?: plan.steps.getOrNull(firstStepIdx)?.let {
                GeoMath.distanceMeters(snapImmediatelyPoint ?: _state.value.currentLocation, it.point).roundToInt()
            } ?: remainingDist

        if (autoStart && !preserveTripStart) {
            navigationStartTimeMs = System.currentTimeMillis()
            lastFasterRouteCheckMs = navigationStartTimeMs
            tripMaxSpeedKmh = 0
            tripTimeSavedSeconds = 0
        }
        _state.update {
            val upcoming = if (autoStart) GeoMath.findUpcomingIncident(it.incidents, plan.points, initialTraversed) else null
            val activeReports = cachedActiveReports
            val upcomingRep = if (autoStart) {
                GeoMath.findUpcomingReport(activeReports.filterNot { r -> r.id in dismissedReportIds }, plan.points, initialTraversed)
            } else null
            it.copy(
                mode = if (autoStart) NavMode.NAVIGATING else NavMode.PREVIEW,
                routeId = newRouteId,
                route = plan,
                alternatives = alignedPlans,
                selectedRouteIndex = index,
                waypoints = waypoints,
                traversedPointIndex = initialTraversed,
                snappedLocation = initialSnapped,
                currentStepIndex = firstStepIdx,
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = remainingDist,
                remainingTimeSeconds = remainingSec,
                trafficDelaySeconds = plan.trafficDelaySeconds,
                currentSpeedLimitKmh = if (travelMode == TravelMode.CAR) {
                    plan.speedLimitSections.firstOrNull { initialTraversed in it.startPointIndex..it.endPointIndex }?.maxSpeedKmh
                } else null,
                travelMode = travelMode,
                upcomingIncident = upcoming,
                roadReports = activeReports,
                upcomingReport = upcomingRep?.first,
                distanceToUpcomingReportMeters = upcomingRep?.second,
                fasterRoute = null,
                tripSummary = null,
                isOverSpeedLimit = false,
                speedAlertLevel = SpeedAlertLevel.NORMAL,
                isRerouting = false,
                isOffRoute = false,
                destinationSide = destSide,
                arrivalSideCue = null,
                routeTrafficSignals = RouteTrafficSignalEnricher.extractRedLightCameraSignals(
                    plan.points,
                    cameraStore?.getAllCameras().orEmpty()
                ),
                errorMessage = null
            )
        }
        if (autoStart) {
            startTunnelDeadReckoningLoop()
        }
        // Non-blocking OSM motorway_junction enrichment for exit/ramp/fork steps missing exit numbers
        if (OsmExitEnricher.findStepsNeedingExitEnrichment(plan.steps).isNotEmpty()) {
            val isAr = isArabicLocale()
            computeScope.launch {
                val enriched = runCatching { OsmExitEnricher.enrichRouteAsync(plan, preferArabic = isAr) }.getOrNull()
                    ?: return@launch
                _state.update { st ->
                    if (st.routeId != newRouteId || st.route == null) return@update st
                    val updatedAlts = st.alternatives.mapIndexed { i, r ->
                        if (i == st.selectedRouteIndex) enriched else r
                    }
                    st.copy(route = enriched, alternatives = updatedAlts)
                }
            }
        }
        // Non-blocking cached Overpass batch query for traffic signals + speed bumps along active route
        // (single Overpass request, zero extra network calls, zero Google Routes quota)
        val bundledCams = cameraStore?.getAllCameras().orEmpty()
        computeScope.launch {
            val infra = runCatching {
                RouteTrafficSignalEnricher.fetchInfrastructureForRouteAsync(plan, bundledCams)
            }.getOrNull() ?: return@launch
            _state.update { st ->
                if (st.routeId != newRouteId || st.route == null) return@update st
                st.copy(
                    routeTrafficSignals = infra.signals,
                    routeSpeedBumps = infra.speedBumps
                )
            }
        }
    }

    fun startNavigation(isSimulation: Boolean = false) {
        val route = _state.value.route ?: return
        resetPromptTracking()
        announcedIncidentIds.clear()
        incidentAlertDeduplicator.resetTrip()
        speedBumpPolicy.resetTrip()
        announcedReportIds.clear()
        activeCameraId = null
        activeCameraMinDistMeters = null
        offRouteSinceMs = 0L
        consecutiveWrongWayFixes = 0
        wrongWaySinceMs = 0L
        isTunnelDeadReckoning = false
        tripMaxSpeedKmh = 0
        tripTimeSavedSeconds = 0
        lastValidNavAlongMeters = -1.0
        lastSnappedAlongMeters = -1.0
        navigationStartTimeMs = System.currentTimeMillis()
        lastFasterRouteCheckMs = navigationStartTimeMs
        val destSide = computeDestinationSide(route.points, route.destination.point, finalStep = route.steps.lastOrNull())
        _state.update {
            val activeReports = roadReports?.getActiveReports() ?: it.roadReports
            val upcomingRep = GeoMath.findUpcomingReport(
                activeReports.filterNot { r -> r.id in dismissedReportIds },
                route.points,
                0
            )
            it.copy(
                mode = NavMode.NAVIGATING,
                isSimulating = isSimulation,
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
                destinationSide = destSide,
                arrivalSideCue = null,
                errorMessage = null
            )
        }
        if (!isSimulation) {
            startTunnelDeadReckoningLoop()
        }
        runCatching { NavigationService.start(appContext) }
        runCatching { announceTieredPromptIfNeeded() }
        runCatching { announceUpcomingIncidentIfNeeded() }
        runCatching { announceUpcomingReportIfNeeded() }
    }

    fun stopNavigation() {
        routingGeneration.incrementAndGet()
        routingJob?.cancel()
        routingJob = null
        fasterRouteJob?.cancel()
        fasterRouteJob = null
        tunnelDrJob?.cancel()
        tunnelDrJob = null
        stopSimulation()
        resetPromptTracking()
        announcedIncidentIds.clear()
        incidentAlertDeduplicator.resetTrip()
        speedBumpPolicy.resetTrip()
        announcedReportIds.clear()
        activeCameraId = null
        activeCameraMinDistMeters = null
        altRouteTracker.reset()
        precomputedGeoms.clear()
        consecutiveOffRouteFixes = 0
        offRouteSinceMs = 0L
        consecutiveWrongWayFixes = 0
        wrongWaySinceMs = 0L
        _state.update { it.copy(isCalculatingRoute = false, pendingDestination = null) }
        isTunnelDeadReckoning = false
        tripMaxSpeedKmh = 0
        tripTimeSavedSeconds = 0
        lastValidNavSpeedKmh = 0f
        lastValidNavFixWallMs = 0L
        lastValidNavAlongMeters = -1.0
        lastSnappedAlongMeters = -1.0
        wasSnappedOnRoute = false
        prevNavFixPoint = null
        prevNavFixBearingDeg = null
        prevNavFixOffRouteMeters = 0.0
        prevNavFixWallMs = 0L
        prevNavSpeedMps = null
        consecutiveSuppressedSpikes = 0
        rerouteFailureCount = 0
        wasOverSpeedLimit = false
        underLimitSinceMs = 0L
        fasterRouteOfferedAtMs = 0L
        lastCameraConfirmedLimitKmh = null
        lastCameraConfirmedLimitMs = 0L
        arrivedDestinationPoint = null
        arrivedDriveAwaySinceMs = 0L
        arrivedAutoDismissJob?.cancel()
        arrivedAutoDismissJob = null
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
                speedAlertLevel = SpeedAlertLevel.NORMAL,
                isRerouting = false,
                isOffRoute = false,
                isInTunnelDeadReckoning = false,
                destinationSide = DestinationSide.AHEAD,
                arrivalSideCue = null,
                routeTrafficSignals = emptyList(),
                routeSpeedBumps = emptyList(),
                upcomingSpeedBump = null,
                distanceToUpcomingSpeedBumpMeters = null,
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
        fromSimulation: Boolean = false,
        hasBearing: Boolean = bearingDeg.isFinite() && bearingDeg != 0f,
        fixElapsedNanos: Long = 0L
    ) {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return
        if (!fromSimulation) {
            if (!GpsFixDedupe.shouldAccept(fixElapsedNanos, lastAcceptedFixElapsedNanos)) {
                return
            }
            if (fixElapsedNanos > 0L) lastAcceptedFixElapsedNanos = fixElapsedNanos
            lastAcceptedFixWallMs = System.currentTimeMillis()
            lastRealFix = RealFix(
                point = point,
                bearingDeg = if (bearingDeg.isFinite()) bearingDeg else 0f,
                hasBearing = hasBearing && bearingDeg.isFinite(),
                accuracyMeters = if (accuracyMeters.isFinite()) accuracyMeters else 15f
            )
            detectCountryCodeIfNeeded(point)
        }
        if (_state.value.isSimulating && !fromSimulation) return
        val safeBearing = if (bearingDeg.isFinite()) bearingDeg else 0f
        val safeAccuracy = if (accuracyMeters.isFinite()) accuracyMeters else 15f

        val speedKmh = if (fromSimulation) {
            val safeSpeedMps = if (speedMps.isFinite() && speedMps >= 0f) speedMps else 0f
            max(0, (safeSpeedMps * 3.6f).roundToInt())
        } else if (speedMps < 0f || !speedMps.isFinite()) {
            // Preserve last smoothed speed when provider reports no speed rather than halving to 0
            (smoothedSpeedKmh ?: 0f).roundToInt().coerceAtLeast(0)
        } else {
            val smoothed = SpeedHudPolicy.smoothSpeedKmh(smoothedSpeedKmh, speedMps)
            smoothedSpeedKmh = smoothed
            smoothed.roundToInt().coerceAtLeast(0)
        }
        val effectiveFreeSpeedMps = if (fromSimulation) {
            if (speedMps.isFinite() && speedMps >= 0f) speedMps else 0f
        } else {
            ((smoothedSpeedKmh ?: speedKmh.toFloat()) / 3.6f).coerceAtLeast(0f)
        }
        val cur = _state.value
        val curRouteId = cur.routeId
        // Due-North (0.0f) is valid when the Location explicitly reports hasBearing == true
        val hasValidBearing = speedKmh >= MIN_BEARING_SPEED_KMH && hasBearing && safeBearing.isFinite()
        if (!fromSimulation && hasValidBearing && speedKmh >= 8) {
            lastMovingBearingDeg = safeBearing
            lastMovingBearingWallMs = System.currentTimeMillis()
        }

        if (cur.mode != NavMode.NAVIGATING || cur.route == null) {
            val isCarMode = cur.travelMode == TravelMode.CAR
            val effectiveFreeBearing = if (hasValidBearing) safeBearing else cur.bearingDegrees
            val hasFreeBearing = hasValidBearing || cur.hasValidBearing
            val nowMs = System.currentTimeMillis()
            if (cur.mode == NavMode.ARRIVED && !fromSimulation) {
                val destPt = arrivedDestinationPoint ?: cur.route?.destination?.point
                val (shouldDismiss, nextSince) = evaluateArrivedDriveAway(
                    currentPoint = point,
                    arrivedDestination = destPt,
                    speedKmh = speedKmh,
                    nowMs = nowMs,
                    driveAwaySinceMs = arrivedDriveAwaySinceMs
                )
                arrivedDriveAwaySinceMs = nextSince
                if (shouldDismiss) {
                    stopNavigation()
                }
            }
            val camEval = if (isCarMode && !fromSimulation && prefs.speedAlertsEnabled &&
                (CameraAlertEngine.isFreeDriveCoPilotSpeed(speedKmh) || activeCameraId != null)
            ) {
                evaluateApproachingCamera(
                    point = point,
                    bearingDeg = effectiveFreeBearing,
                    hasReliableBearing = hasFreeBearing,
                    speedKmh = speedKmh.toFloat(),
                    nowMs = nowMs,
                    voiceMuted = cur.voiceMuted,
                    routePoints = null,
                    traversedIndex = 0,
                    accuracyMeters = safeAccuracy
                )
            } else null
            val camAlert = camEval?.alert
            val alignedCamLimit = SpeedHudPolicy.extractAlignedCameraSpeedLimit(
                camera = camAlert?.camera,
                distanceMeters = camAlert?.distanceMeters,
                vehicleBearingDeg = effectiveFreeBearing,
                hasValidBearing = hasFreeBearing
            )
            val carriedCamLimit = updateAndGetCarriedCameraLimit(alignedCamLimit, speedKmh, nowMs)
            val freeLimit = if (isCarMode) {
                SpeedHudPolicy.resolveEffectiveSpeedLimit(
                    tomtomRouteLimitKmh = null,
                    approachingCameraLimitKmh = alignedCamLimit,
                    recentCameraConfirmedLimitKmh = carriedCamLimit,
                    currentSpeedKmh = speedKmh,
                    previousLimitKmh = cur.currentSpeedLimitKmh,
                    location = point
                )
            } else null
            val freeLevel = if (isCarMode) SpeedHudPolicy.alertLevel(speedKmh, freeLimit) else SpeedAlertLevel.NORMAL
            val freeOverLimit = freeLevel == SpeedAlertLevel.OVER_RED
            val freeBumpAlert = if (isCarMode && prefs.speedBumpsEnabled) {
                val mergedBumps = getCachedMergedBumps(cur.routeSpeedBumps)
                speedBumpPolicy.evaluate(
                    userPoint = point,
                    speedKmh = speedKmh.toDouble(),
                    bearingDeg = effectiveFreeBearing,
                    hasValidBearing = hasFreeBearing,
                    bumps = mergedBumps,
                    nowMs = nowMs,
                    enabled = true
                )
            } else null
            if (freeBumpAlert?.shouldAnnounce == true && !cur.voiceMuted && prefs.voiceEnabled) {
                speakSafely(appContext.getString(R.string.speed_bump_ahead_voice), VoiceGuidance.Priority.NORMAL)
            }
            _state.update {
                it.copy(
                    currentLocation = point,
                    snappedLocation = null,
                    accuracyMeters = safeAccuracy,
                    bearingDegrees = effectiveFreeBearing,
                    hasValidBearing = hasFreeBearing,
                    hasLocationFix = if (fromSimulation) it.hasLocationFix else true,
                    speedKmh = speedKmh,
                    speedMps = effectiveFreeSpeedMps,
                    lastFixElapsedNanos = fixElapsedNanos,
                    currentSpeedLimitKmh = freeLimit,
                    isOverSpeedLimit = freeOverLimit,
                    speedAlertLevel = freeLevel,
                    upcomingCamera = camAlert?.camera,
                    distanceToUpcomingCameraMeters = camAlert?.distanceMeters,
                    upcomingSpeedBump = freeBumpAlert?.bumpPoint,
                    distanceToUpcomingSpeedBumpMeters = freeBumpAlert?.distanceMeters
                )
            }
            if (isCarMode && !fromSimulation) {
                refreshFreeDriveSpeedLimitIfDue(point, speedKmh, nowMs, effectiveFreeBearing, hasFreeBearing)
            }
            return
        }

        val route = cur.route
        val geom = precomputedGeoms.getOrPut(curRouteId) { GeoMath.precomputeRoute(route.points) }
        // Drop stops already reached so a reroute never sends the driver back to them.
        var pendingStops = cur.waypoints
        while (pendingStops.isNotEmpty() &&
            GeoMath.distanceMeters(point, pendingStops.first().point) <= STOP_REACHED_M
        ) {
            pendingStops = pendingStops.drop(1)
            if (!cur.voiceMuted) speakSafely(appContext.getString(R.string.arrived_at_stop), VoiceGuidance.Priority.HIGH)
        }
        val destSide = computeDestinationSide(route.points, route.destination.point, finalStep = route.steps.lastOrNull())

        val wasTunnelDr = isTunnelDeadReckoning
        if (!fromSimulation) {
            isTunnelDeadReckoning = false
        }
        if (speedKmh > tripMaxSpeedKmh) {
            tripMaxSpeedKmh = speedKmh
        }

        // Distance-bounded, bearing-aware polyline snap prevents U-turn/roundabout/return-leg jumps
        val now = System.currentTimeMillis()
        val effectiveSpeedMps = if (speedMps.isFinite() && speedMps >= 0f) speedMps else (speedKmh / 3.6f)
        val dtSec = if (prevNavFixWallMs > 0L) ((now - prevNavFixWallMs) / 1000.0).coerceAtLeast(0.0) else 0.0
        val activeStepBeforeSnap = route.steps.getOrNull(cur.currentStepIndex.coerceIn(0, max(0, route.steps.lastIndex)))
        val prevStepBeforeSnap = route.steps.getOrNull((cur.currentStepIndex - 1).coerceAtLeast(0))
        val inRoundaboutZone = isInsideRoundaboutZone(
            point = point,
            activeStep = activeStepBeforeSnap,
            prevStep = prevStepBeforeSnap,
            distanceToNextStepMeters = cur.distanceToNextStepMeters,
            steps = route.steps
        )
        val inUturnZone = (activeStepBeforeSnap?.maneuver == ManeuverKind.UTURN &&
            GeoMath.distanceMeters(point, activeStepBeforeSnap.point) <= 50.0) ||
            (prevStepBeforeSnap?.maneuver == ManeuverKind.UTURN &&
                GeoMath.distanceMeters(point, prevStepBeforeSnap.point) <= 50.0)
        val baseWindow = if (inRoundaboutZone) ROUNDABOUT_SNAP_FORWARD_WINDOW_M else 260.0
        val fwdWindowM = maxOf(baseWindow, effectiveSpeedMps * dtSec * 1.4 + 80.0)
        val rawSnap = GeoMath.snapToPolylineBearingAware(
            point = point,
            geom = geom,
            hintSegmentIndex = cur.traversedPointIndex,
            bearingDeg = safeBearing,
            hasValidBearing = hasValidBearing,
            maxForwardWindowMeters = fwdWindowM,
            hintAlongMeters = lastSnappedAlongMeters.takeIf { it >= 0.0 },
            speedMps = effectiveSpeedMps,
            relaxForwardPenalty = dtSec > 3.0
        )
        val rawSegBearing = geom.segmentBearings.getOrNull(rawSnap.segmentIndex)?.takeIf { it.isFinite() }
        val spikeEval = if (!fromSimulation && route.points.size >= 2) {
            PuckAntiJumpFilter.evaluateNavFix(
                rawPoint = point,
                snap = rawSnap,
                segBearingDeg = rawSegBearing,
                accuracyMeters = safeAccuracy,
                speedMps = effectiveSpeedMps,
                bearingDeg = safeBearing,
                hasValidBearing = hasValidBearing,
                prevPoint = prevNavFixPoint,
                prevBearingDeg = prevNavFixBearingDeg,
                prevOffRouteMeters = prevNavFixOffRouteMeters,
                dtSec = dtSec,
                wasSnappedOnRoute = wasSnappedOnRoute,
                consecutiveSuppressedSpikes = consecutiveSuppressedSpikes
            )
        } else {
            PuckAntiJumpFilter.NavFixFilterResult(point, isSuppressedSpike = false, keepSnapped = false)
        }

        // Instant post-turn lock-on: within <= 25m of a turn vertex with bearing rotated within ±35°
        // of the post-turn leg, commit immediately onto the post-turn segment so the puck tracks
        // cleanly through corners without sticking to the old road and snapping late.
        // Disabled inside roundabouts so the puck glides smoothly around the roundabout arc.
        val postTurnLock = if (!spikeEval.isSuppressedSpike && !fromSimulation && !inRoundaboutZone && route.points.size >= 2) {
            findPostTurnLockSnap(
                point = point,
                geom = geom,
                activeStep = activeStepBeforeSnap,
                currentBearingDeg = safeBearing,
                hasValidBearing = hasValidBearing,
                speedMps = effectiveSpeedMps,
                hintSegmentIndex = cur.traversedPointIndex
            )
        } else null
        val snap = postTurnLock ?: rawSnap
        val segBearing = geom.segmentBearings.getOrNull(snap.segmentIndex)?.takeIf { it.isFinite() } ?: rawSegBearing

        val baseOffRouteLimit = (safeAccuracy * 1.5).coerceIn(OFF_ROUTE_THRESHOLD_M, MAX_OFF_ROUTE_THRESHOLD_M)
        val offRouteLimit = if (inRoundaboutZone) {
            maxOf(baseOffRouteLimit, ROUNDABOUT_OFF_ROUTE_THRESHOLD_M)
        } else {
            baseOffRouteLimit
        }
        val isOnRoute = postTurnLock != null || spikeEval.keepSnapped || snap.distanceOffRouteMeters <= offRouteLimit
        val isWrongWay = !spikeEval.isSuppressedSpike && !inRoundaboutZone && !inUturnZone && isOnRoute && hasValidBearing && speedKmh >= 15 && segBearing != null &&
            abs(GeoMath.shortestAngleDelta(safeBearing, segBearing)) > WRONG_WAY_ANGLE_DEG

        val snapAligned = if (postTurnLock != null || spikeEval.keepSnapped || (inRoundaboutZone && snap.distanceOffRouteMeters <= offRouteLimit)) {
            true
        } else {
            GeoMath.isSnapAligned(
                snap = snap,
                polyline = route.points,
                actualBearingDeg = safeBearing,
                hasValidBearing = hasValidBearing,
                wasSnapped = wasSnappedOnRoute
            )
        }
        val prevSpeedForTaper = prevNavSpeedMps
        if (spikeEval.isSuppressedSpike) {
            consecutiveSuppressedSpikes++
        } else {
            consecutiveSuppressedSpikes = 0
            wasSnappedOnRoute = snapAligned
            prevNavFixPoint = point
            prevNavFixBearingDeg = if (hasValidBearing) safeBearing else segBearing
            prevNavFixOffRouteMeters = snap.distanceOffRouteMeters
            prevNavFixWallMs = now
            prevNavSpeedMps = effectiveSpeedMps
        }

        val totalLen = snap.totalRouteLengthMeters.takeIf { it > 1.0 } ?: route.lengthMeters.toDouble().coerceAtLeast(1.0)
        val offsetScale = route.lengthMeters.toDouble() / totalLen

        // Keep snapped position directly on the true GPS-snapped anchor without a one-shot static
        // fixAgeSec forward jump (which caused latency-driven overshoot & monotonic clamp stalls).
        // Continuous velocity prediction & gentle error convergence now run per VSync frame inside
        // ChoreographerNavLoop using (snappedPos, speedMps, lastFixElapsedNanos).
        val alongDist = snap.distanceAlongRouteMeters
        val snappedPos = if (snapAligned) snap.snappedPoint else spikeEval.effectivePoint
        val effectiveSegIdx = snap.segmentIndex
        val effectiveSegBearing = segBearing
        val scaledAlong = alongDist * offsetScale
        val remainingDist = (totalLen - alongDist).coerceAtLeast(0.0).roundToInt()
        val remainingSec = EtaMath.remainingSeconds(
            steps = route.steps,
            alongMeters = scaledAlong,
            routeLengthMeters = route.lengthMeters.toDouble(),
            routeTravelSeconds = route.travelTimeSeconds
        )

        // Advance steps only when aligned with route and genuinely PAST the maneuver point
        // (never prematurely 22m before an intersection while approaching or stopped at a light!).
        var stepIdx = cur.currentStepIndex.coerceIn(0, max(0, route.steps.lastIndex))
        val lockedStepAdvanced = postTurnLock != null && stepIdx < route.steps.lastIndex
        if (lockedStepAdvanced) {
            stepIdx++
        }
        if (snapAligned || isOnRoute) {
            var advancesInLoop = 0
            while (stepIdx < route.steps.lastIndex) {
                val step = route.steps[stepIdx]
                val nextStepOutgoingBearing = outgoingBearingAfterStep(geom, step, stepIdx, cur.traversedPointIndex)
                val incomingStepBearing = incomingBearingBeforeStep(geom, step, cur.traversedPointIndex)
                val nextStepForRb = route.steps.getOrNull(stepIdx + 1)
                val shouldAdvance = shouldAdvanceStep(
                    step = step,
                    stepIndex = stepIdx,
                    scaledAlongMeters = scaledAlong,
                    snappedPos = snappedPos,
                    vehicleBearingDeg = safeBearing,
                    hasValidBearing = hasValidBearing,
                    incomingBearingDeg = incomingStepBearing,
                    outgoingBearingDeg = nextStepOutgoingBearing,
                    allowProximityAdvance = !(lockedStepAdvanced && advancesInLoop == 0),
                    nextStep = nextStepForRb
                )
                if (shouldAdvance) {
                    stepIdx++
                    advancesInLoop++
                } else {
                    break
                }
            }
        }

        val remainingRouteM = (totalLen - alongDist).coerceAtLeast(0.0)
        if (shouldTriggerArrival(
                remainingRouteMeters = remainingRouteM,
                steps = route.steps,
                currentStepIndex = stepIdx,
                vehicleHeadingDeg = safeBearing,
                hasValidBearing = hasValidBearing,
                speedMps = effectiveSpeedMps,
                finalLegBearingDeg = finalLegBearingDeg(route.points)
            )
        ) {
            routingGeneration.incrementAndGet()
            routingJob?.cancel()
            routingJob = null
            fasterRouteJob?.cancel()
            fasterRouteJob = null
            stopSimulation()
            tunnelDrJob?.cancel()
            tunnelDrJob = null
            isTunnelDeadReckoning = false
            wasSnappedOnRoute = false
            prevNavFixPoint = null
            prevNavFixBearingDeg = null
            prevNavFixOffRouteMeters = 0.0
            prevNavFixWallMs = 0L
            consecutiveSuppressedSpikes = 0
            arrivedDestinationPoint = route.destination.point
            arrivedDriveAwaySinceMs = 0L
            arrivedAutoDismissJob?.cancel()
            arrivedAutoDismissJob = scope.launch {
                delay(ARRIVED_AUTO_DISMISS_MS)
                if (_state.value.mode == NavMode.ARRIVED) {
                    stopNavigation()
                }
            }
            val elapsedSec = if (navigationStartTimeMs > 0L) {
                ((now - navigationStartTimeMs) / 1000L).toInt().coerceAtLeast(1)
            } else route.travelTimeSeconds
            if (cur.travelMode == TravelMode.CAR && !fromSimulation && !cur.isSimulating) {
                savedPlaces.parkedCar = ParkedCar(
                    point = point,
                    savedAtMillis = now,
                    address = route.destination.name
                )
            }
            val arrivalCue = localizedArrivalSideCue(destSide)
            _state.update {
                if (it.mode != NavMode.NAVIGATING || it.routeId != curRouteId) return@update it
                it.copy(
                    mode = NavMode.ARRIVED,
                    currentLocation = point,
                    snappedLocation = route.points.lastOrNull() ?: route.destination.point,
                    accuracyMeters = safeAccuracy,
                    hasLocationFix = if (fromSimulation) it.hasLocationFix else true,
                    traversedPointIndex = route.points.lastIndex.coerceAtLeast(0),
                    speedKmh = speedKmh,
                    isOverSpeedLimit = false,
                    speedAlertLevel = SpeedAlertLevel.NORMAL,
                    upcomingIncident = null,
                    upcomingReport = null,
                    distanceToUpcomingReportMeters = null,
                    upcomingCamera = null,
                    distanceToUpcomingCameraMeters = null,
                    fasterRoute = null,
                    isSimulating = false,
                    isInTunnelDeadReckoning = false,
                    destinationSide = destSide,
                    arrivalSideCue = arrivalCue,
                    tripSummary = TripSummary(
                        destinationName = route.destination.name,
                        distanceMeters = route.lengthMeters,
                        elapsedSeconds = elapsedSec,
                        arrivedAtMillis = now,
                        averageSpeedKmh = if (elapsedSec > 0) ((route.lengthMeters.toDouble() / elapsedSec) * 3.6).roundToInt().coerceAtLeast(0) else 0,
                        maxSpeedKmh = max(tripMaxSpeedKmh, speedKmh),
                        timeSavedSeconds = tripTimeSavedSeconds
                    ),
                    distanceToNextStepMeters = 0,
                    remainingDistanceMeters = 0,
                    remainingTimeSeconds = 0
                )
            }
            if (!cur.voiceMuted) {
                val arrivedSpoken = VoiceGuidance.appendArrivalSideCue(
                    appContext.getString(R.string.arrived),
                    arrivalCue,
                    isArabicLocale()
                )
                speakSafely(arrivedSpoken, VoiceGuidance.Priority.HIGH)
            }
            NavigationService.stopIfIdle(appContext, NavMode.ARRIVED)
            return
        }

        val activeStep = route.steps.getOrNull(stepIdx)
        val distToStep = if (activeStep != null && activeStep.routeOffsetMeters > 0) {
            (activeStep.routeOffsetMeters - scaledAlong).roundToInt().coerceAtLeast(0)
        } else {
            activeStep?.let { GeoMath.distanceMeters(snappedPos, it.point).roundToInt() } ?: remainingDist
        }

        val effectiveBearing = resolveEffectiveBearing(
            safeBearing = safeBearing,
            currentBearing = cur.bearingDegrees,
            hasValidBearing = hasValidBearing,
            speedKmh = speedKmh,
            snapAligned = snapAligned,
            segBearing = effectiveSegBearing
        )

        val routeSpeedLimit = route.speedLimitSections
            .firstOrNull { effectiveSegIdx in it.startPointIndex..it.endPointIndex }
            ?.maxSpeedKmh
            ?.let { SpeedHudPolicy.sanitizeSpeedLimitForLocation(it, snappedPos) }

        if (!fromSimulation) {
            lastValidNavFixWallMs = now
            lastValidNavSpeedKmh = if (speedMps >= 0f && speedMps.isFinite()) {
                (smoothedSpeedKmh ?: speedKmh.toFloat()).coerceAtLeast(0f)
            } else {
                speedKmh.toFloat().coerceAtLeast(0f)
            }
            if (snapAligned || isOnRoute) {
                lastValidNavAlongMeters = alongDist
            }
        }

        // Auto-adopt a displayed alternative route when driver physically turns onto it (~45m)
        if (!fromSimulation && cur.alternatives.size > 1) {
            val adoptedIdx = altRouteTracker.update(
                currentPos = point,
                activeRouteDistMeters = snap.distanceOffRouteMeters,
                alternatives = cur.alternatives,
                activeRouteIndex = cur.selectedRouteIndex,
                currentBearingDeg = if (hasValidBearing) safeBearing else null,
                accuracyMeters = safeAccuracy,
                activeRemainingSeconds = remainingSec
            )
            if (adoptedIdx != null) {
                selectAlternativeRoute(adoptedIdx, silentAutoAdopt = true)
                return
            }
        }

        // Heading-weighted off-route hysteresis + wrong-way detection
        if (!isOnRoute) {
            if (consecutiveOffRouteFixes == 0) offRouteSinceMs = now
            consecutiveOffRouteFixes++
        } else {
            consecutiveOffRouteFixes = 0
            offRouteSinceMs = 0L
        }
        if (isWrongWay) {
            if (consecutiveWrongWayFixes == 0) wrongWaySinceMs = now
            consecutiveWrongWayFixes++
        } else {
            consecutiveWrongWayFixes = 0
            wrongWaySinceMs = 0L
        }
        val offRouteSustainedMs = if (offRouteSinceMs > 0L) (now - offRouteSinceMs).coerceAtLeast(0L) else 0L
        val wrongWaySustainedMs = if (wrongWaySinceMs > 0L) (now - wrongWaySinceMs).coerceAtLeast(0L) else 0L
        val rerouteCooldownMs = when (rerouteFailureCount) {
            0 -> REROUTE_COOLDOWN_MS
            1 -> 20_000L
            else -> 30_000L
        }
        val allowNetwork = shouldAllowNetworkCallDuringNav(cur.isSimulating, fromSimulation)
        val isOffRouteNow = (!isOnRoute && (consecutiveOffRouteFixes >= 2 || snap.distanceOffRouteMeters > offRouteLimit * 1.35)) ||
            (isWrongWay && consecutiveWrongWayFixes >= 3 && wrongWaySustainedMs >= REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS)
        val offRouteTriggered = if (!allowNetwork || (wasTunnelDr && consecutiveOffRouteFixes <= 1 && consecutiveWrongWayFixes <= 1)) {
            false
        } else {
            shouldTriggerOffRouteReroute(
                distOffRouteMeters = snap.distanceOffRouteMeters,
                offRouteLimitMeters = offRouteLimit,
                hasValidBearing = hasValidBearing,
                bearingDeg = safeBearing,
                segBearingDeg = segBearing,
                consecutiveOffRouteFixes = consecutiveOffRouteFixes,
                offRouteSustainedMs = offRouteSustainedMs,
                consecutiveWrongWayFixes = if (wrongWaySustainedMs >= REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS) consecutiveWrongWayFixes else 0,
                inRoundaboutZone = inRoundaboutZone
            )
        }
        val shouldReroute = allowNetwork &&
            offRouteTriggered &&
            !cur.isRerouting &&
            (now - lastRerouteTimeMs) >= rerouteCooldownMs

        val effectiveTraversed = if (wasTunnelDr && snapAligned && isOnRoute) {
            snap.segmentIndex
        } else {
            advanceTraversedIndexMonotonic(
                currentIndex = cur.traversedPointIndex,
                snappedIndex = snap.segmentIndex,
                snapAligned = snapAligned,
                isOnRoute = isOnRoute,
                currentAlongMeters = lastSnappedAlongMeters,
                snappedAlongMeters = alongDist
            )
        }
        if (snapAligned && isOnRoute) {
            if (wasTunnelDr ||
                lastSnappedAlongMeters < 0.0 ||
                alongDist >= lastSnappedAlongMeters ||
                (lastSnappedAlongMeters - alongDist) > MAX_BACKWARD_PROGRESS_RESET_M
            ) {
                lastSnappedAlongMeters = alongDist
            }
        }
        val upcomingIncident = GeoMath.findUpcomingIncident(cur.incidents, route.points, effectiveTraversed)
        val activeReports = cachedActiveReports
        val upcomingReportPair = GeoMath.findUpcomingReport(
            activeReports.filterNot { it.id in dismissedReportIds },
            route.points,
            effectiveTraversed
        )

        val isCarMode = cur.travelMode == TravelMode.CAR
        val hasNavBearing = hasValidBearing || cur.hasValidBearing
        val camEval = if (isCarMode && !fromSimulation && prefs.speedAlertsEnabled) {
            val turnPoints = route.steps.drop(stepIdx).map { it.point }
            evaluateApproachingCamera(
                point = snappedPos,
                bearingDeg = effectiveBearing,
                hasReliableBearing = hasNavBearing,
                speedKmh = speedKmh.toFloat(),
                nowMs = now,
                voiceMuted = cur.voiceMuted,
                routePoints = route.points,
                traversedIndex = effectiveTraversed,
                accuracyMeters = safeAccuracy,
                upcomingTurnPoints = turnPoints,
                imminentTurnMeters = distToStep,
                deferVoice = true
            )
        } else null
        val camAlert = camEval?.alert

        val alignedCamLimit = SpeedHudPolicy.extractAlignedCameraSpeedLimit(
            camera = camAlert?.camera,
            distanceMeters = camAlert?.distanceMeters,
            vehicleBearingDeg = effectiveBearing,
            hasValidBearing = hasNavBearing
        )
        val carriedCamLimit = updateAndGetCarriedCameraLimit(alignedCamLimit, speedKmh, now)
        val speedLimit = if (isCarMode) {
            SpeedHudPolicy.resolveEffectiveSpeedLimit(
                tomtomRouteLimitKmh = routeSpeedLimit,
                approachingCameraLimitKmh = alignedCamLimit,
                recentCameraConfirmedLimitKmh = carriedCamLimit,
                currentSpeedKmh = speedKmh,
                previousLimitKmh = cur.currentSpeedLimitKmh,
                location = snappedPos
            )
        } else null
        val speedLevel = SpeedHudPolicy.alertLevel(speedKmh, speedLimit)
        val overLimit = SpeedHudPolicy.isOverSpeedLimit(speedKmh, speedLimit, SPEED_ALERT_TOLERANCE_KMH)

        // Per-episode hysteresis for speed limit voice alert (no repetitive 25s nagging)
        if (overLimit) {
            underLimitSinceMs = 0L
            if (!wasOverSpeedLimit && speedLimit != null && prefs.speedAlertsEnabled && !cur.voiceMuted &&
                (now - lastSpeedAlertTimeMs) > SPEED_ALERT_COOLDOWN_MS
            ) {
                wasOverSpeedLimit = true
                lastSpeedAlertTimeMs = now
                speakSafely(
                    appContext.resources.getQuantityString(R.plurals.speed_alert_spoken, speedLimit, speedLimit),
                    VoiceGuidance.Priority.LOW
                )
            }
        } else if (speedLimit != null && speedKmh <= speedLimit + 2) {
            if (underLimitSinceMs == 0L) underLimitSinceMs = now
            if (now - underLimitSinceMs > 10_000L) {
                wasOverSpeedLimit = false
            }
        }

        // Auto-dismiss stale faster-route suggestion after 90s
        val clearStaleFasterRoute = cur.fasterRoute != null &&
            fasterRouteOfferedAtMs > 0L && (now - fasterRouteOfferedAtMs) > 90_000L

        val arrivalSideCue = if (
            pendingStops.isEmpty() &&
            remainingDist in 1..ARRIVAL_SIDE_CALLOUT_MAX_M &&
            destSide != DestinationSide.AHEAD
        ) {
            localizedArrivalSideCue(destSide)
        } else null

        val emittedNavSpeedMps = if (fromSimulation) {
            if (speedMps.isFinite() && speedMps >= 0f) speedMps else 0f
        } else {
            ((smoothedSpeedKmh ?: (effectiveSpeedMps * 3.6f)) / 3.6f).coerceAtLeast(0f)
        }
        val navBumpAlert = if (isCarMode && prefs.speedBumpsEnabled) {
            val mergedBumps = getCachedMergedBumps(cur.routeSpeedBumps)
            speedBumpPolicy.evaluate(
                userPoint = snappedPos,
                speedKmh = speedKmh.toDouble(),
                bearingDeg = effectiveBearing,
                hasValidBearing = hasNavBearing,
                bumps = mergedBumps,
                nowMs = now,
                enabled = true,
                routePoints = route.points,
                traversedPointIndex = effectiveTraversed,
                recordCooldown = false
            )
        } else null
        val canSpeakTurns = cur.voiceMode == MapsPrefs.VoiceMode.ALL
        val canSpeakAlerts = cur.voiceMode != MapsPrefs.VoiceMode.MUTED
        _state.update {
            // Guard against overwriting stopNavigation() or a newer route switch!
            if (it.mode != NavMode.NAVIGATING || it.routeId != curRouteId) return@update it
            it.copy(
                currentLocation = point,
                snappedLocation = snappedPos,
                accuracyMeters = safeAccuracy,
                bearingDegrees = effectiveBearing,
                hasValidBearing = hasValidBearing || it.hasValidBearing,
                hasLocationFix = if (fromSimulation) it.hasLocationFix else true,
                speedKmh = speedKmh,
                speedMps = emittedNavSpeedMps,
                lastFixElapsedNanos = fixElapsedNanos,
                currentSpeedLimitKmh = if (isCarMode) speedLimit else null,
                isOverSpeedLimit = if (isCarMode) overLimit else false,
                speedAlertLevel = if (isCarMode) speedLevel else SpeedAlertLevel.NORMAL,
                traversedPointIndex = effectiveTraversed,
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
                upcomingSpeedBump = navBumpAlert?.bumpPoint,
                distanceToUpcomingSpeedBumpMeters = navBumpAlert?.distanceMeters,
                fasterRoute = if (clearStaleFasterRoute) null else it.fasterRoute,
                isRerouting = it.isRerouting || shouldReroute,
                isOffRoute = isOffRouteNow || shouldReroute,
                isInTunnelDeadReckoning = false,
                destinationSide = destSide,
                arrivalSideCue = arrivalSideCue
            )
        }

        if (isCarMode && routeSpeedLimit == null && !fromSimulation) {
            refreshFreeDriveSpeedLimitIfDue(snappedPos, speedKmh, now, effectiveBearing, hasNavBearing)
        }

        if (shouldReroute) {
            lastRerouteTimeMs = now
            consecutiveOffRouteFixes = 0
            offRouteSinceMs = 0L
            consecutiveWrongWayFixes = 0
            wrongWaySinceMs = 0L
            if (canSpeakTurns) speakSafely(appContext.getString(R.string.rerouting), VoiceGuidance.Priority.HIGH)
            previewRouteTo(
                route.destination,
                autoStart = true,
                waypoints = pendingStops,
                vehicleHeadingDeg = if (hasValidBearing) safeBearing.roundToInt() else null,
                travelModeOverride = cur.travelMode,
                isReroute = true
            )
        } else {
            val deferredCamCue = camEval?.voiceCue
            if (distToStep <= IMMINENT_TURN_DISTANCE_M) {
                // Imminent turn takes precedence; camera alert queues behind it via QUEUE_ADD.
                if (canSpeakTurns) announceTieredPromptIfNeeded()
                deferredCamCue?.let { if (canSpeakAlerts) speakSafely(it.text, it.priority) }
            } else {
                // Camera alert speaks first at HIGH; far turn/incident/report queue cleanly via QUEUE_ADD.
                deferredCamCue?.let { if (canSpeakAlerts) speakSafely(it.text, it.priority) }
                if (canSpeakTurns) announceTieredPromptIfNeeded()
                // Defer speed-bump speech behind reroutes, imminent turns, and camera alerts on the same tick.
                if (deferredCamCue == null && navBumpAlert?.shouldAnnounce == true && canSpeakAlerts) {
                    speedBumpPolicy.recordAnnounced(navBumpAlert.bumpPoint, now)
                    speakSafely(appContext.getString(R.string.speed_bump_ahead_voice), VoiceGuidance.Priority.NORMAL)
                }
                if (canSpeakAlerts) {
                    announceJamAheadIfNeeded(route, effectiveTraversed, cur.routeId)
                }
            }
            if (canSpeakAlerts) {
                announceUpcomingIncidentIfNeeded()
                announceUpcomingReportIfNeeded()
            }
            checkFasterRouteIfDue(now)
        }
    }

    private data class CameraVoiceCue(
        val text: String,
        val priority: VoiceGuidance.Priority
    )

    private data class CameraEvaluation(
        val alert: CameraAlertState?,
        val voiceCue: CameraVoiceCue? = null
    )

    private fun evaluateApproachingCamera(
        point: GeoPoint,
        bearingDeg: Float,
        hasReliableBearing: Boolean,
        speedKmh: Float,
        nowMs: Long,
        voiceMuted: Boolean,
        routePoints: List<GeoPoint>?,
        traversedIndex: Int,
        accuracyMeters: Float = 0f,
        upcomingTurnPoints: List<GeoPoint>? = null,
        imminentTurnMeters: Int? = null,
        deferVoice: Boolean = false
    ): CameraEvaluation? {
        val store = cameraStore ?: return null
        val allCameras = store.getAllCameras()
        if (allCameras.isEmpty()) return null
        // 1. Visual HUD tracking (no cooldown suppression -> banner stays visible & counts down smoothly!)
        val visibleAlert = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = allCameras,
            currentPos = point,
            currentBearingDeg = bearingDeg,
            hasReliableBearing = hasReliableBearing,
            speedKmh = speedKmh,
            routePoints = routePoints,
            traversedPointIndex = traversedIndex,
            activeCameraId = activeCameraId,
            activeCameraMinDistMeters = activeCameraMinDistMeters,
            accuracyMeters = accuracyMeters,
            upcomingTurnPoints = upcomingTurnPoints
        )
        if (visibleAlert == null) {
            activeCameraId = null
            activeCameraMinDistMeters = null
            return null
        }
        if (visibleAlert.camera.id == activeCameraId) {
            val prevMin = activeCameraMinDistMeters ?: visibleAlert.distanceMeters
            activeCameraMinDistMeters = min(prevMin, visibleAlert.distanceMeters)
        } else {
            activeCameraId = visibleAlert.camera.id
            activeCameraMinDistMeters = visibleAlert.distanceMeters
        }

        // 2. Voice cooldown gated separately so TTS speaks once per 90s while banner counts down
        var deferredCue: CameraVoiceCue? = null
        val lastSpoken = cameraAlertCooldowns[visibleAlert.camera.id]
        if (!voiceMuted && (lastSpoken == null || (nowMs - lastSpoken) >= CameraAlertEngine.DEFAULT_COOLDOWN_MS)) {
            cameraAlertCooldowns[visibleAlert.camera.id] = nowMs
            // Prune stale cooldown entries to prevent unbounded growth
            if (cameraAlertCooldowns.size > 200) {
                cameraAlertCooldowns.entries.removeIf { (nowMs - it.value) > CameraAlertEngine.DEFAULT_COOLDOWN_MS * 2 }
            }
            val camLabel = cameraTypeLabel(visibleAlert.camera.type)
            val verifiedLimit = CameraStore.verifiedSpeedLimitKmh(visibleAlert.camera)
            val spokenText = formatCameraSpokenAlert(
                context = appContext,
                camLabel = camLabel,
                distanceMeters = visibleAlert.distanceMeters,
                verifiedSpeedLimitKmh = verifiedLimit
            )
            val camPriority = cameraAlertPriority(
                isNavigating = routePoints != null,
                distanceToNextStepMeters = imminentTurnMeters
            )
            if (deferVoice) {
                deferredCue = CameraVoiceCue(spokenText, camPriority)
            } else {
                speakSafely(spokenText, camPriority)
            }
        }
        return CameraEvaluation(visibleAlert, deferredCue)
    }

    private fun detectCountryCodeIfNeeded(point: GeoPoint) {
        val now = System.currentTimeMillis()
        if (currentCountryCode == null && (now - lastCountryDetectFailMs) < COUNTRY_DETECT_FAIL_COOLDOWN_MS) {
            return
        }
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
            } else {
                lastCountryDetectFailMs = System.currentTimeMillis()
            }
        }
    }

    private fun updateAndGetCarriedCameraLimit(alignedCamLimit: Int?, speedKmh: Int, nowMs: Long): Int? {
        if (alignedCamLimit != null && alignedCamLimit >= SpeedHudPolicy.MOTORWAY_LIMIT_FLOOR_KMH) {
            lastCameraConfirmedLimitKmh = alignedCamLimit
            lastCameraConfirmedLimitMs = nowMs
            return alignedCamLimit
        }
        val existing = lastCameraConfirmedLimitKmh ?: return null
        if (speedKmh < 65 || (nowMs - lastCameraConfirmedLimitMs) > SpeedHudPolicy.CAMERA_LIMIT_CARRYOVER_MS) {
            lastCameraConfirmedLimitKmh = null
            lastCameraConfirmedLimitMs = 0L
            return null
        }
        return existing
    }

    private fun refreshFreeDriveSpeedLimitIfDue(
        point: GeoPoint,
        speedKmh: Int,
        nowMs: Long,
        bearingDeg: Float = 0f,
        hasValidBearing: Boolean = false
    ) {
        val apiKey = prefs.tomtomApiKey
        if (apiKey.isBlank()) return
        // Protect TomTom daily quota: never query speed limits while parked or barely moving
        if (speedKmh < 12) return
        val currentLimit = _state.value.currentSpeedLimitKmh
        val minInterval = if (speedKmh >= 95 && (currentLimit == null || currentLimit < SpeedHudPolicy.MOTORWAY_LIMIT_FLOOR_KMH)) {
            FREE_DRIVE_MOTORWAY_SPEED_REFRESH_MS
        } else {
            FREE_DRIVE_SPEED_LIMIT_MIN_INTERVAL_MS
        }
        val elapsed = nowMs - lastFreeDriveSpeedLookupMs
        val prevPt = lastFreeDriveSpeedLookupPoint
        val movedM = if (prevPt != null) GeoMath.distanceMeters(prevPt, point) else Double.MAX_VALUE
        if (elapsed < minInterval) return
        if (prevPt != null && movedM < FREE_DRIVE_SPEED_LIMIT_MIN_MOVE_M) return
        lastFreeDriveSpeedLookupMs = nowMs
        lastFreeDriveSpeedLookupPoint = point
        val headingParam = if (hasValidBearing && bearingDeg.isFinite()) bearingDeg.roundToInt() else null
        computeScope.launch(Dispatchers.IO) {
            client.reverseGeocodeDetails(
                lat = point.lat,
                lon = point.lon,
                language = apiLanguageTag(),
                apiKey = apiKey,
                headingDeg = headingParam,
                vehicleSpeedKmh = speedKmh
            ).onSuccess { details ->
                details.countryCode?.let { currentCountryCode = it }
                val limit = details.speedLimitKmh
                if (limit != null) {
                    val replyNow = System.currentTimeMillis()
                    _state.update { st ->
                        if (st.travelMode != TravelMode.CAR) return@update st
                        val activeRouteLimit = if (st.mode == NavMode.NAVIGATING) {
                            st.route?.speedLimitSections
                                ?.firstOrNull { st.traversedPointIndex in it.startPointIndex..it.endPointIndex }
                                ?.maxSpeedKmh
                        } else null
                        val activeCamLimit = SpeedHudPolicy.extractAlignedCameraSpeedLimit(
                            camera = st.upcomingCamera,
                            distanceMeters = st.distanceToUpcomingCameraMeters,
                            vehicleBearingDeg = st.bearingDegrees,
                            hasValidBearing = st.hasValidBearing
                        )
                        val carriedCam = lastCameraConfirmedLimitKmh?.takeIf {
                            (replyNow - lastCameraConfirmedLimitMs) <= SpeedHudPolicy.CAMERA_LIMIT_CARRYOVER_MS &&
                                st.speedKmh >= 75
                        }
                        val effectiveLimit = SpeedHudPolicy.resolveEffectiveSpeedLimit(
                            tomtomRouteLimitKmh = activeRouteLimit,
                            approachingCameraLimitKmh = activeCamLimit,
                            recentCameraConfirmedLimitKmh = carriedCam,
                            reverseGeocodeLimitKmh = limit,
                            reverseGeocodeRoadClass = details.roadClass,
                            currentSpeedKmh = st.speedKmh,
                            previousLimitKmh = st.currentSpeedLimitKmh,
                            location = st.displayLocation
                        )
                        val lvl = SpeedHudPolicy.alertLevel(st.speedKmh, effectiveLimit)
                        st.copy(
                            currentSpeedLimitKmh = effectiveLimit,
                            isOverSpeedLimit = lvl == SpeedAlertLevel.OVER_RED,
                            speedAlertLevel = lvl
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
            val spoken = if (dist < IMMEDIATE_VOICE_DISTANCE_M) {
                appContext.getString(R.string.report_ahead_now_spoken, hazardLabel(rep.kind))
            } else {
                val roundedDist = roundVoiceDistance(dist)
                appContext.resources.getQuantityString(
                    R.plurals.report_ahead_spoken,
                    roundedDist,
                    hazardLabel(rep.kind),
                    roundedDist
                )
            }
            speakSafely(spoken, VoiceGuidance.Priority.NORMAL)
        }
    }

    private fun checkFasterRouteIfDue(nowMs: Long) {
        val cur = _state.value
        if (cur.travelMode != TravelMode.CAR) return
        val route = cur.route ?: return
        if (cur.mode != NavMode.NAVIGATING || !shouldAllowNetworkCallDuringNav(cur.isSimulating, fromSimulation = false) || cur.isRerouting) return
        if (cur.waypoints.isNotEmpty()) return
        if (cur.remainingDistanceMeters < ALT_REFRESH_MIN_REMAINING_M) return
        if (!shouldPollAlternatives(cur.speedKmh.toFloat())) return
        if (!hasUsableRoutingKey(prefs.routingEngine, prefs.tomtomApiKey, prefs.googlePlacesApiKey)) return

        val origin = cur.displayLocation
        val elapsedMs = nowMs - lastFasterRouteCheckMs
        val drivenSinceLastM = lastAltRefreshPos?.let { GeoMath.distanceMeters(it, origin) } ?: Double.POSITIVE_INFINITY
        val dueByTime = elapsedMs >= FASTER_ROUTE_CHECK_INTERVAL_MS
        val dueByDist = drivenSinceLastM >= ALT_REFRESH_MIN_DRIVEN_M
        if (!dueByTime || !dueByDist) return

        val checkRouteId = cur.routeId
        val currentRemainingSec = cur.remainingTimeSeconds
        val heading = if (cur.hasValidBearing) cur.bearingDegrees.roundToInt() else null
        lastFasterRouteCheckMs = nowMs - (ALT_REFRESH_INTERVAL_MS - 45_000L)
        lastAltRefreshPos = origin
        fasterRouteJob?.cancel()
        fasterRouteJob = scope.launch {
            val outcome = RoutingCoordinator.calculateRoutes(
                requestedEngine = prefs.routingEngine,
                origin = origin,
                destination = route.destination,
                language = apiLanguageTag(),
                tomtomApiKey = prefs.tomtomApiKey,
                googleApiKey = prefs.googlePlacesApiKey,
                avoidTolls = prefs.avoidTolls,
                avoidHighways = prefs.avoidHighways,
                avoidFerries = prefs.avoidFerries,
                avoidUnpaved = prefs.avoidUnpaved,
                travelMode = TravelMode.CAR,
                maxAlternatives = 2,
                waypoints = emptyList(),
                vehicleHeadingDeg = heading,
                tomtomClient = client,
                googleClient = googleClient
            )
            val liveBeforeNotice = _state.value
            if (shouldEmitFasterRouteFallbackNotice(liveBeforeNotice.mode, liveBeforeNotice.routeId, checkRouteId)) {
                emitFallbackNoticeIfNeeded(outcome)
            }
            outcome.result.onSuccess { plans ->
                val doneAt = System.currentTimeMillis()
                lastFasterRouteCheckMs = doneAt
                lastAltRefreshPos = origin
                val live = _state.value
                if (live.mode != NavMode.NAVIGATING || live.routeId != checkRouteId) return@onSuccess
                val activeRoute = live.route ?: return@onSuccess

                // Refresh active route's live traffic bands from the matching corridor plan if traffic changed.
                val refreshedActive = refreshActiveRouteTraffic(
                    activeRoute = activeRoute,
                    polledPlans = plans,
                    traversedPointIndex = live.traversedPointIndex
                )

                // Keep active route intact while smoothly updating live upcoming alternative forks.
                val diverging = plans.filter { candidate ->
                    routeDivergesFrom(candidate.points, refreshedActive.points, live.traversedPointIndex)
                }
                val (mergedAlts, keptIdx) = mergeLiveAlternatives(
                    activeRoute = refreshedActive,
                    divergingCandidates = diverging,
                    maxAlternatives = 2,
                    existingAlternatives = live.alternatives,
                    existingSelectedIndex = live.selectedRouteIndex,
                    traversedPointIndex = live.traversedPointIndex
                )
                val shouldSuggestFaster = live.fasterRoute == null &&
                    live.remainingTimeSeconds >= FASTER_ROUTE_MIN_REMAINING_SEC
                val best = if (shouldSuggestFaster) pickFasterRouteCandidate(currentRemainingSec, diverging) else null

                if (best != null) {
                    val (candidate, savedSec) = best
                    val savedMin = (savedSec / 60).coerceAtLeast(1)
                    val label = appContext.getString(R.string.faster_route_saved_fmt, savedMin)
                    fasterRouteOfferedAtMs = doneAt
                    _state.update {
                        if (it.mode != NavMode.NAVIGATING || it.routeId != checkRouteId) return@update it
                        it.copy(
                            route = refreshedActive,
                            trafficDelaySeconds = refreshedActive.trafficDelaySeconds,
                            alternatives = mergedAlts,
                            selectedRouteIndex = keptIdx,
                            fasterRoute = FasterRouteSuggestion(candidate, savedSec, label)
                        )
                    }
                    if (!_state.value.voiceMuted) {
                        val durationText = formatMinutesSaved(savedMin, isArabicLocale())
                        speakSafely(
                            appContext.getString(R.string.faster_route_spoken_duration_fmt, durationText),
                            VoiceGuidance.Priority.NORMAL
                        )
                    }
                } else {
                    _state.update {
                        if (it.mode != NavMode.NAVIGATING || it.routeId != checkRouteId) return@update it
                        it.copy(
                            route = refreshedActive,
                            trafficDelaySeconds = refreshedActive.trafficDelaySeconds,
                            alternatives = mergedAlts,
                            selectedRouteIndex = keptIdx
                        )
                    }
                }
            }
        }
    }

    private fun announceUpcomingIncidentIfNeeded() {
        val st = _state.value
        if (st.travelMode != TravelMode.CAR) return
        if (st.voiceMode == MapsPrefs.VoiceMode.MUTED || st.mode != NavMode.NAVIGATING) return
        val inc = st.upcomingIncident ?: return
        val shouldAnnounce = incidentAlertDeduplicator.shouldShowIncident(
            id = inc.id,
            lat = inc.point.lat,
            lon = inc.point.lon,
            kind = inc.kind.name,
            routeId = st.routeId
        )
        if (shouldAnnounce) {
            announcedIncidentIds.add(inc.id)
            val isAr = isArabicLocale()
            val cleaned = sanitizeForSpeech(inc.description, isAr)
            val desc = cleaned.ifBlank {
                when (inc.kind) {
                    IncidentKind.ACCIDENT -> if (isAr) "حادث" else "accident"
                    IncidentKind.ROADWORK -> if (isAr) "أعمال طريق" else "roadwork"
                    IncidentKind.CLOSURE -> if (isAr) "إغلاق طريق" else "road closure"
                    IncidentKind.JAM -> if (isAr) "ازدحام مروري" else "traffic jam"
                    IncidentKind.OTHER -> if (isAr) "عائق مروري" else "traffic alert"
                }
            }
            speakSafely(appContext.getString(R.string.incident_ahead_spoken, desc), VoiceGuidance.Priority.NORMAL)
        }
    }

    private fun announceJamAheadIfNeeded(route: RoutePlan, traversedPointIndex: Int, routeId: Long) {
        val jam = TrafficAheadPolicy.findJamAhead(route, traversedPointIndex) ?: return
        if (jam.delaySeconds < 180 && !jam.isSevere) return
        val startPt = route.points.getOrNull(jam.startPointIndex)
        val shouldAnnounce = incidentAlertDeduplicator.shouldShowJam(
            routeId = routeId,
            startPointIndex = jam.startPointIndex,
            lat = startPt?.lat ?: Double.NaN,
            lon = startPt?.lon ?: Double.NaN
        )
        if (!shouldAnnounce) return
        val isAr = isArabicLocale()
        val roundedDist = roundVoiceDistance(jam.distanceMeters)
        val distText = if (roundedDist >= 1000) {
            formatSpokenKilometers(roundedDist, isAr)
        } else {
            if (isAr) "$roundedDist متر" else "$roundedDist meters"
        }
        val delayMin = (jam.delaySeconds / 60.0).roundToInt().coerceAtLeast(1)
        speakSafely(
            appContext.resources.getQuantityString(R.plurals.jam_ahead_spoken, delayMin, distText, delayMin),
            VoiceGuidance.Priority.NORMAL
        )
    }

    private fun localizedArrivalSideCue(side: DestinationSide): String? = when (side) {
        DestinationSide.RIGHT -> appContext.getString(R.string.arrival_side_right)
        DestinationSide.LEFT -> appContext.getString(R.string.arrival_side_left)
        DestinationSide.AHEAD -> null
    }

    private fun startTunnelDeadReckoningLoop() {
        tunnelDrJob?.cancel()
        tunnelDrJob = computeScope.launch {
            while (isActive) {
                val lastFixMs = lastValidNavFixWallMs
                val gapMs = if (lastFixMs > 0L) (System.currentTimeMillis() - lastFixMs).coerceAtLeast(0L) else 0L
                val sleepMs = if (gapMs < TUNNEL_DR_ACTIVATION_GAP_MS) {
                    (TUNNEL_DR_ACTIVATION_GAP_MS - gapMs + 100L).coerceIn(TUNNEL_DR_TICK_MS, TUNNEL_DR_ACTIVATION_GAP_MS)
                } else {
                    TUNNEL_DR_TICK_MS
                }
                delay(sleepMs)
                val st = _state.value
                if (st.mode != NavMode.NAVIGATING || st.route == null) break
                tickTunnelDeadReckoning()
            }
        }
    }

    internal fun tickTunnelDeadReckoning(nowWallMs: Long = System.currentTimeMillis()): Boolean {
        val cur = _state.value
        if (cur.mode != NavMode.NAVIGATING || cur.route == null || cur.isSimulating || cur.isRerouting) {
            isTunnelDeadReckoning = false
            return false
        }
        val lastFixMs = lastValidNavFixWallMs
        if (lastFixMs <= 0L || lastValidNavAlongMeters < 0.0) return false
        val gapMs = (nowWallMs - lastFixMs).coerceAtLeast(0L)
        val route = cur.route
        val curRouteId = cur.routeId
        val geom = precomputedGeoms.getOrPut(curRouteId) { GeoMath.precomputeRoute(route.points) }
        val ext = extrapolateTunnelPosition(
            activeRoute = route,
            geom = geom,
            baseAlongMeters = lastValidNavAlongMeters,
            lastValidSpeedKmh = lastValidNavSpeedKmh,
            elapsedGapMs = gapMs,
            fallbackBearingDeg = cur.bearingDegrees
        )
        if (ext == null) {
            if (gapMs > TUNNEL_DR_MAX_DURATION_MS && isTunnelDeadReckoning) {
                isTunnelDeadReckoning = false
                _state.update { st ->
                    if (st.isInTunnelDeadReckoning) st.copy(isInTunnelDeadReckoning = false) else st
                }
            }
            return false
        }
        isTunnelDeadReckoning = true
        lastSnappedAlongMeters = ext.distanceAlongRouteMeters
        val totalLen = geom.totalLengthMeters.takeIf { it > 1.0 } ?: route.lengthMeters.toDouble().coerceAtLeast(1.0)
        val offsetScale = route.lengthMeters.toDouble() / totalLen
        val scaledAlong = ext.distanceAlongRouteMeters * offsetScale
        val remainingDist = ext.remainingDistanceMeters.roundToInt()
        val remainingSec = EtaMath.remainingSeconds(
            steps = route.steps,
            alongMeters = scaledAlong,
            routeLengthMeters = route.lengthMeters.toDouble(),
            routeTravelSeconds = route.travelTimeSeconds
        )
        var nextStepIdx = cur.currentStepIndex
        while (nextStepIdx < route.steps.lastIndex) {
            val step = route.steps[nextStepIdx]
            val dStep = if (step.routeOffsetMeters > 0) {
                (step.routeOffsetMeters - scaledAlong).roundToInt()
            } else {
                GeoMath.distanceMeters(ext.point, step.point).roundToInt()
            }
            if (dStep <= 18 && nextStepIdx < route.steps.lastIndex) {
                nextStepIdx++
            } else {
                break
            }
        }
        val activeStep = route.steps.getOrNull(nextStepIdx)
        val distToStep = if (activeStep != null && activeStep.routeOffsetMeters > 0) {
            (activeStep.routeOffsetMeters - scaledAlong).roundToInt().coerceAtLeast(0)
        } else {
            activeStep?.let { GeoMath.distanceMeters(ext.point, it.point).roundToInt() } ?: remainingDist
        }
        _state.update { st ->
            if (st.mode != NavMode.NAVIGATING || st.routeId != curRouteId || st.isSimulating) return@update st
            st.copy(
                snappedLocation = ext.point,
                bearingDegrees = ext.bearingDeg,
                traversedPointIndex = max(st.traversedPointIndex, ext.segmentIndex),
                currentStepIndex = max(st.currentStepIndex, nextStepIdx),
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = remainingDist,
                remainingTimeSeconds = remainingSec,
                isInTunnelDeadReckoning = true
            )
        }
        return true
    }

    private fun resetPromptTracking() {
        synchronized(promptLock) {
            lastPromptStepIndex = -1
            spokenTiersForStep.clear()
        }
    }

    private fun announceTieredPromptIfNeeded() {
        val st = _state.value
        if (st.voiceMode != MapsPrefs.VoiceMode.ALL || st.mode != NavMode.NAVIGATING) return
        val step = st.currentStep ?: return
        synchronized(promptLock) {
            if (st.currentStepIndex != lastPromptStepIndex) {
                lastPromptStepIndex = st.currentStepIndex
                spokenTiersForStep.clear()
            }
        }
        val d = st.distanceToNextStepMeters
        val isHighway = st.speedKmh >= 75
        val isRoundabout = step.maneuver == ManeuverKind.ROUNDABOUT
        val isArrivalApproach = st.waypoints.isEmpty() &&
            st.destinationSide != DestinationSide.AHEAD &&
            st.remainingDistanceMeters in 1..ARRIVAL_SIDE_CALLOUT_MAX_M &&
            (step.maneuver == ManeuverKind.ARRIVE ||
                (st.route != null && st.currentStepIndex >= st.route.steps.lastIndex))
        val effectiveStepDist = if (isArrivalApproach) min(d, st.remainingDistanceMeters) else d
        val tier = selectPromptTier(
            distanceMeters = d,
            effectiveStepDistMeters = effectiveStepDist,
            isHighway = isHighway,
            isRoundabout = isRoundabout,
            isArrivalApproach = isArrivalApproach,
            spokenTiers = spokenTiersForStep,
            speedKmh = st.speedKmh
        ) ?: return

        val isArabic = isArabicLocale()
        val includeCompound = tier == TIER_500_M || tier == TIER_150_M || tier == TIER_NOW_M
        val baseSpoken = if (includeCompound && !isArrivalApproach) {
            formatCompoundSpokenStep(
                step = step,
                nextStep = st.nextStep,
                speedKmh = st.speedKmh,
                isArabic = isArabic
            )
        } else {
            formatSpokenStep(step, isArabic)
        }
        val spoken = if (isArrivalApproach) {
            VoiceGuidance.appendArrivalSideCue(baseSpoken, st.arrivalSideCue, isArabic)
        } else {
            baseSpoken
        }
        val prompt = formatTurnPrompt(
            tier = tier,
            distanceMeters = effectiveStepDist,
            spokenStep = spoken,
            isArabic = isArabic
        )
        val prio = turnPromptPriority(tier = tier, distanceMeters = effectiveStepDist)
        speakSafely(prompt, prio)
    }

    sealed class ParsedGeoTarget {
        data class Coordinates(val point: GeoPoint, val label: String?) : ParsedGeoTarget()
        data class Query(val text: String) : ParsedGeoTarget()
    }

    data class TunnelExtrapolation(
        val point: GeoPoint,
        val segmentIndex: Int,
        val bearingDeg: Float,
        val distanceAlongRouteMeters: Double,
        val remainingDistanceMeters: Double,
        val decayedSpeedKmh: Int,
        val elapsedGapMs: Long
    )

    companion object {
        /**
         * Safely parses opaque `geo:` URIs without calling `Uri.getQueryParameter()`
         * (which throws UnsupportedOperationException on non-hierarchical URIs).
         */
        internal fun parseGeoUri(uri: Uri?): ParsedGeoTarget? {
            if (uri == null) return null
            val ssp = uri.schemeSpecificPart ?: return null
            return parseGeoSsp(ssp)
        }

        internal fun parseGeoSsp(rawSsp: String): ParsedGeoTarget? {
            val ssp = SearchCoordinateHelper.normalizeDigitsAndSeparators(rawSsp.trim())
            if (ssp.isEmpty()) return null
            val coordsPart = ssp.substringBefore("?")
            val queryPart = if (ssp.contains("?")) ssp.substringAfter("?") else ""
            val params = queryPart.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null else {
                    val k = pair.substring(0, idx).trim().lowercase(Locale.ROOT)
                    val v = runCatching {
                        URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    }.getOrDefault(pair.substring(idx + 1))
                    k to v
                }
            }.toMap()
            val qVal = params["q"]?.let { SearchCoordinateHelper.normalizeDigitsAndSeparators(it).trim() }.orEmpty()

            val latLon = coordsPart.split(",").mapNotNull { s -> s.trim().toDoubleOrNull() }
            if (latLon.size >= 2) {
                val lat = latLon[0]
                val lon = latLon[1]
                if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
                    (lat != 0.0 || lon != 0.0)
                ) {
                    val label = qVal.substringAfter("(", "").substringBefore(")").trim().ifBlank { null }
                    return ParsedGeoTarget.Coordinates(GeoPoint(lat, lon), label)
                }
            }
            if (qVal.isNotBlank()) {
                val qCoords = qVal.substringBefore("(").split(",").mapNotNull { s -> s.trim().toDoubleOrNull() }
                if (qCoords.size >= 2 && qCoords[0] in -90.0..90.0 && qCoords[1] in -180.0..180.0 &&
                    (qCoords[0] != 0.0 || qCoords[1] != 0.0)
                ) {
                    val label = qVal.substringAfter("(", "").substringBefore(")").trim().ifBlank { null }
                    return ParsedGeoTarget.Coordinates(GeoPoint(qCoords[0], qCoords[1]), label)
                }
                return ParsedGeoTarget.Query(qVal)
            }
            return null
        }

        internal fun roundVoiceDistance(meters: Int): Int {
            val d = meters.coerceAtLeast(0)
            return when {
                d < 100 -> ((d + 5) / 10) * 10
                d < 1000 -> ((d + 25) / 50) * 50
                else -> ((d + 50) / 100) * 100
            }
        }

        internal fun routeDivergesFrom(
            candidate: List<GeoPoint>,
            current: List<GeoPoint>,
            traversedIndex: Int,
            minSeparationMeters: Double = 120.0
        ): Boolean {
            if (candidate.size < 2 || current.size < 2) return false
            val rem = current.subList(traversedIndex.coerceIn(0, current.lastIndex - 1), current.size)
            val samples = 12
            for (i in 1 until samples) {
                val idx = ((candidate.size - 1) * i / samples).coerceIn(0, candidate.lastIndex)
                val dist = GeoMath.distanceToPolylineMeters(candidate[idx], rem)
                if (dist >= minSeparationMeters) return true
            }
            return false
        }

        private val RAW_ENUM_INSTRUCTION_REGEX = Regex("""^[A-Z]+_[A-Z0-9_]+$""")
        private val ROUNDABOUT_ABBREV_REGEX = Regex("""\bR\s*/\s*A\b""", RegexOption.IGNORE_CASE)
        private val SPACED_SLASH_REGEX = Regex("""\s+/\s+""")
        private val TIGHT_WORD_SLASH_REGEX = Regex("""(\b\p{L}+)/(\p{L}+\b)""")
        private val AMPERSAND_REGEX = Regex("""\s*&\s*""")
        private val QATAR_RING_ROAD_REGEX = Regex("""\b([A-G])\s*-\s*Ring\b""", RegexOption.IGNORE_CASE)
        private val ST_ABBREV_REGEX = Regex(
            """\bSt\.?(?=$|\s*[,،;:]|\s+(?:to|toward|towards|for|via|then|and|or|north|south|east|west|onto|into|after|before|near|at|in|on)\b|\s+\d)""",
            RegexOption.IGNORE_CASE
        )
        private val DR_ABBREV_REGEX = Regex(
            """\bDr\.?(?=$|\s*[,،;:]|\s+(?:to|toward|towards|for|via|then|and|or|north|south|east|west|onto|into|after|before|near|at|in|on)\b|\s+\d)""",
            RegexOption.IGNORE_CASE
        )
        private val RD_ABBREV_REGEX = Regex("""\bRd\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val AVE_ABBREV_REGEX = Regex("""\bAve\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val BLVD_ABBREV_REGEX = Regex("""\bBlvd\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EXPY_ABBREV_REGEX = Regex("""\bExpy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val HWY_ABBREV_REGEX = Regex("""\bHwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val PKWY_ABBREV_REGEX = Regex("""\bPkwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val JCT_ABBREV_REGEX = Regex("""\bJct\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EN_CARDINAL_EXIT_REGEX = Regex("""\b(take)\s+exit\s+(\d+)\b""", RegexOption.IGNORE_CASE)
        private val AR_CARDINAL_EXIT_REGEX = Regex("""المخرج\s+(\d+)""")
        private val ROUNDABOUT_TEXT_HINT_REGEX = Regex("""(?i)\broundabout\b|\bR\s*/\s*A\b|دوار""")
        private val SECONDARY_CLAUSE_EN_REGEX = Regex("""(?i)(?<![,،.!?])\s+(?=(?:go through|pass by|destination will be)\b)""")
        private val SECONDARY_CLAUSE_AR_REGEX = Regex("""(?<![,،.!?؟])\s+(?=(?:المرور بـ|ستكون وجهتك))""")
        private val EN_INT_ABBREV_REGEX = Regex("""\bInt\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EN_FWY_ABBREV_REGEX = Regex("""\bFwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EN_SQ_ABBREV_REGEX = Regex("""\bSq\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EN_LN_ABBREV_REGEX = Regex("""\bLn\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val EN_TRAILING_CARDINAL_REGEX = Regex("""\b(Road|Street|Ring|Expressway|Boulevard|Avenue|Highway|Freeway)\s+([NSEW])\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
        private val AR_ST_ABBREV_REGEX = Regex("""(?<!\p{L})ش\.?(?=\s|$)""")
        private val AR_RD_ABBREV_REGEX = Regex("""(?<!\p{L})ط\.?(?=\s|$)""")
        private val EN_ARRIVE_VERB_REGEX = Regex("""(?i)\b(?:arrive|destination)\b""")
        private val AR_ARRIVE_VERB_REGEX = Regex("""(?:وصلت|ستصل|وجهتك)""")
        private val EN_CONTINUE_START_REGEX = Regex("""(?i)^continue\b""")
        private val AR_CONTINUE_START_REGEX = Regex("""^واصل السير""")
        private val EN_SIDE_RIGHT_TEXT_REGEX = Regex("""(?i)\bon\s+(?:the|your)\s+right\b""")
        private val EN_SIDE_LEFT_TEXT_REGEX = Regex("""(?i)\bon\s+(?:the|your)\s+left\b""")
        private val AR_SIDE_RIGHT_TEXT_REGEX = Regex("""على\s+(?:اليمين|يمينك)""")
        private val AR_SIDE_LEFT_TEXT_REGEX = Regex("""على\s+(?:اليسار|يسارك)""")

        private fun normalizeArabicIndicDigits(text: String): String {
            var changed = false
            val sb = StringBuilder(text.length)
            for (ch in text) {
                when (ch) {
                    in '\u0660'..'\u0669' -> {
                        sb.append('0' + (ch - '\u0660'))
                        changed = true
                    }
                    in '\u06F0'..'\u06F9' -> {
                        sb.append('0' + (ch - '\u06F0'))
                        changed = true
                    }
                    else -> sb.append(ch)
                }
            }
            return if (changed) sb.toString() else text
        }

        private fun arabicRingOrdinal(letter: String): String = when (letter.uppercase(Locale.ROOT)) {
            "A" -> "الدائري الأول"
            "B" -> "الدائري الثاني"
            "C" -> "الدائري الثالث"
            "D" -> "الدائري الرابع"
            "E" -> "الدائري الخامس"
            "F" -> "الدائري السادس"
            "G" -> "الدائري السابع"
            else -> letter
        }

        /**
         * Formats roundabout exits as natural ordinals (`2nd exit` / `المخرج الثاني`).
         */
        internal fun formatRoundaboutExitOrdinal(exit: Int, isArabic: Boolean): String {
            val n = exit.coerceAtLeast(1)
            if (isArabic) {
                return when (n) {
                    1 -> "المخرج الأول"
                    2 -> "المخرج الثاني"
                    3 -> "المخرج الثالث"
                    4 -> "المخرج الرابع"
                    5 -> "المخرج الخامس"
                    6 -> "المخرج السادس"
                    7 -> "المخرج السابع"
                    8 -> "المخرج الثامن"
                    9 -> "المخرج التاسع"
                    10 -> "المخرج العاشر"
                    else -> "المخرج رقم $n"
                }
            }
            val mod100 = n % 100
            val suffix = if (mod100 in 11..13) {
                "th"
            } else {
                when (n % 10) {
                    1 -> "st"
                    2 -> "nd"
                    3 -> "rd"
                    else -> "th"
                }
            }
            return "${n}${suffix} exit"
        }

        /**
         * Cleans navigation text for bilingual Arabic/English TTS with Qatar/GCC road
         * abbreviation expansion. Auto-detects roundabouts from text when [isRoundabout]
         * is not explicitly supplied.
         */
        internal fun sanitizeForSpeech(text: String, isArabic: Boolean): String =
            sanitizeForSpeech(
                text = text,
                isArabic = isArabic,
                isRoundabout = ROUNDABOUT_TEXT_HINT_REGEX.containsMatchIn(text)
            )

        internal fun sanitizeForSpeech(text: String, isArabic: Boolean, isRoundabout: Boolean): String {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return ""
            if (RAW_ENUM_INSTRUCTION_REGEX.matches(trimmed)) {
                return TomTomClient.humanizeManeuver(trimmed, isArabic)
            }
            val sep = if (isArabic) "، " else ", "
            var out = normalizeArabicIndicDigits(trimmed)
            // Turn newlines, middots, and unpunctuated secondary clauses into natural pauses.
            out = out.replace(Regex("""\r?\n+"""), sep)
                .replace("·", sep)
            out = if (isArabic) {
                SECONDARY_CLAUSE_AR_REGEX.replace(out, sep)
            } else {
                SECONDARY_CLAUSE_EN_REGEX.replace(out, sep)
            }
            // Expand R/A before generic slash cleanup.
            out = ROUNDABOUT_ABBREV_REGEX.replace(out, if (isArabic) "دوار" else "Roundabout")
            // Clean dual-name "/" separators without touching km/h or كم/س.
            out = SPACED_SLASH_REGEX.replace(out, sep)
            out = TIGHT_WORD_SLASH_REGEX.replace(out) { m ->
                val left = m.groupValues[1]
                val right = m.groupValues[2]
                if ((left.equals("km", ignoreCase = true) && right.equals("h", ignoreCase = true)) ||
                    (left == "كم" && right == "س")
                ) {
                    m.value
                } else {
                    "$left$sep$right"
                }
            }
            // Expand ampersands to spoken conjunctions.
            out = AMPERSAND_REGEX.replace(out, if (isArabic) " و " else " and ")
            // Branch road abbreviation expansion on language so Arabic TTS never reads English words.
            if (isArabic) {
                out = QATAR_RING_ROAD_REGEX.replace(out) { m -> arabicRingOrdinal(m.groupValues[1]) }
                out = AR_ST_ABBREV_REGEX.replace(out, "شارع")
                out = AR_RD_ABBREV_REGEX.replace(out, "طريق")
                out = ST_ABBREV_REGEX.replace(out, "شارع")
                out = RD_ABBREV_REGEX.replace(out, "طريق")
                out = BLVD_ABBREV_REGEX.replace(out, "بوليفارد")
                out = EXPY_ABBREV_REGEX.replace(out, "الطريق السريع")
                out = HWY_ABBREV_REGEX.replace(out, "الطريق السريع")
                out = EN_FWY_ABBREV_REGEX.replace(out, "الطريق السريع")
                out = EN_INT_ABBREV_REGEX.replace(out, "تقاطع")
                out = JCT_ABBREV_REGEX.replace(out, "تقاطع")
            } else {
                // Pronounce Doha ring roads cleanly ("D-Ring Rd" -> "D Ring Road").
                out = QATAR_RING_ROAD_REGEX.replace(out) { m ->
                    "${m.groupValues[1].uppercase(Locale.ROOT)} Ring"
                }
                out = ST_ABBREV_REGEX.replace(out, "Street")
                out = RD_ABBREV_REGEX.replace(out, "Road")
                out = AVE_ABBREV_REGEX.replace(out, "Avenue")
                out = BLVD_ABBREV_REGEX.replace(out, "Boulevard")
                out = EXPY_ABBREV_REGEX.replace(out, "Expressway")
                out = HWY_ABBREV_REGEX.replace(out, "Highway")
                out = EN_FWY_ABBREV_REGEX.replace(out, "Freeway")
                out = PKWY_ABBREV_REGEX.replace(out, "Parkway")
                out = DR_ABBREV_REGEX.replace(out, "Drive")
                out = EN_INT_ABBREV_REGEX.replace(out, "Interchange")
                out = JCT_ABBREV_REGEX.replace(out, "Junction")
                out = EN_SQ_ABBREV_REGEX.replace(out, "Square")
                out = EN_LN_ABBREV_REGEX.replace(out, "Lane")
                out = EN_TRAILING_CARDINAL_REGEX.replace(out) { m ->
                    val dir = when (m.groupValues[2].uppercase(Locale.ROOT)) {
                        "N" -> "North"
                        "S" -> "South"
                        "E" -> "East"
                        "W" -> "West"
                        else -> m.groupValues[2]
                    }
                    "${m.groupValues[1]} $dir"
                }
            }
            // Upgrade cardinal roundabout exits strictly for roundabouts (never highway exits!).
            if (isRoundabout) {
                out = if (isArabic) {
                    AR_CARDINAL_EXIT_REGEX.replace(out) { m ->
                        val n = m.groupValues[1].toIntOrNull()
                        if (n != null && n > 0) formatRoundaboutExitOrdinal(n, isArabic = true) else m.value
                    }
                } else {
                    EN_CARDINAL_EXIT_REGEX.replace(out) { m ->
                        val verb = m.groupValues[1]
                        val n = m.groupValues[2].toIntOrNull()
                        if (n != null && n > 0) "$verb the ${formatRoundaboutExitOrdinal(n, isArabic = false)}" else m.value
                    }
                }
            }
            return out
                .replace(Regex("""\s+"""), " ")
                .replace(Regex("""\s*([,،])\s*"""), sep)
                .replace(Regex("""(?:[,،]\s*){2,}"""), sep)
                .trim()
        }

        internal fun formatSpokenKilometers(roundedMeters: Int, isArabic: Boolean): String {
            val tenths = (roundedMeters.coerceAtLeast(1000) / 100)
            val whole = tenths / 10
            val frac = tenths % 10
            if (isArabic) {
                return when {
                    tenths == 10 -> "كيلومتر واحد"
                    tenths == 20 -> "كيلومترين"
                    frac == 0 && whole in 3..10 -> "$whole كيلومترات"
                    frac == 0 -> "$whole كيلومتر"
                    else -> "$whole.$frac كيلومتر"
                }
            }
            return when {
                tenths == 10 -> "1 kilometer"
                frac == 0 -> "$whole kilometers"
                else -> "$whole.$frac kilometers"
            }
        }

        internal fun formatMinutesSaved(minutes: Int, isArabic: Boolean): String {
            val m = minutes.coerceAtLeast(1)
            if (isArabic) {
                return when {
                    m == 1 -> "دقيقة واحدة"
                    m == 2 -> "دقيقتين"
                    m in 3..10 -> "$m دقائق"
                    else -> "$m دقيقة"
                }
            }
            return if (m == 1) "1 minute" else "$m minutes"
        }

        internal fun formatFasterRouteSpoken(minutes: Int, isArabic: Boolean): String {
            val dur = formatMinutesSaved(minutes, isArabic)
            return if (isArabic) {
                "يوجد مسار أسرع يوفّر $dur"
            } else {
                "Faster route found, saving $dur"
            }
        }

        internal fun formatTurnPrompt(
            tier: Int,
            distanceMeters: Int,
            spokenStep: String,
            isArabic: Boolean
        ): String {
            val step = spokenStep.trim()
            if (step.isEmpty()) return ""
            if (distanceMeters < IMMEDIATE_VOICE_DISTANCE_M) {
                return if (isArabic) "الآن، $step" else "Now, $step"
            }
            val rounded = roundVoiceDistance(distanceMeters)
            return when (tier) {
                TIER_NOW_M -> step
                TIER_150_M, TIER_500_M, TIER_FAR_M -> {
                    if (rounded >= 1000) {
                        val km = formatSpokenKilometers(rounded, isArabic)
                        if (isArabic) "بعد $km، $step" else "In $km, $step"
                    } else {
                        if (isArabic) "بعد $rounded متر، $step" else "In $rounded meters, $step"
                    }
                }
                TIER_INITIAL -> {
                    if (rounded >= 1000) {
                        val km = formatSpokenKilometers(rounded, isArabic)
                        val alreadyContinues = if (isArabic) {
                            AR_CONTINUE_START_REGEX.containsMatchIn(step)
                        } else {
                            EN_CONTINUE_START_REGEX.containsMatchIn(step)
                        }
                        if (alreadyContinues) {
                            step
                        } else if (isArabic) {
                            "واصل السير لمسافة $km، ثم $step"
                        } else {
                            "Continue for $km, then $step"
                        }
                    } else if (rounded >= 150) {
                        if (isArabic) "بعد $rounded متر، $step" else "In $rounded meters, $step"
                    } else {
                        step
                    }
                }
                else -> step
            }
        }

        internal fun turnPromptPriority(tier: Int, distanceMeters: Int): VoiceGuidance.Priority = when {
            tier == TIER_NOW_M -> VoiceGuidance.Priority.CRITICAL
            distanceMeters <= IMMINENT_TURN_DISTANCE_M || tier == TIER_150_M -> VoiceGuidance.Priority.HIGH
            else -> VoiceGuidance.Priority.NORMAL
        }

        /**
         * Formats spoken camera alert text including the verified speed limit when known
         * (`"Speed camera ahead, 80"` / `"كاميرا سرعة أمامك، السرعة 80"`), or cleanly
         * without any guessed number when unknown.
         */
        internal fun formatCameraSpokenAlert(
            context: Context,
            camLabel: String,
            distanceMeters: Int,
            verifiedSpeedLimitKmh: Int?
        ): String {
            return if (verifiedSpeedLimitKmh != null) {
                if (distanceMeters < IMMEDIATE_VOICE_DISTANCE_M) {
                    context.getString(R.string.camera_ahead_now_with_speed_spoken, camLabel, verifiedSpeedLimitKmh)
                } else {
                    context.getString(R.string.camera_ahead_with_speed_spoken, camLabel, verifiedSpeedLimitKmh)
                }
            } else {
                if (distanceMeters < IMMEDIATE_VOICE_DISTANCE_M) {
                    context.getString(R.string.camera_ahead_now_spoken, camLabel)
                } else {
                    val roundedDist = roundVoiceDistance(distanceMeters)
                    context.resources.getQuantityString(
                        R.plurals.camera_ahead_spoken,
                        roundedDist,
                        camLabel,
                        roundedDist
                    )
                }
            }
        }

        internal fun cameraAlertPriority(
            isNavigating: Boolean,
            distanceToNextStepMeters: Int?
        ): VoiceGuidance.Priority {
            if (isNavigating && distanceToNextStepMeters != null && distanceToNextStepMeters <= IMMINENT_TURN_DISTANCE_M) {
                return VoiceGuidance.Priority.NORMAL
            }
            return VoiceGuidance.Priority.HIGH
        }

        /**
         * Resolves the next voice prompt tier for the active step and marks suppressed tiers
         * so a step starting just outside `tierMid` (e.g. 650m) does not fire back-to-back
         * `TIER_INITIAL` and `TIER_500_M` prompts seconds apart.
         */
        internal fun selectPromptTier(
            distanceMeters: Int,
            effectiveStepDistMeters: Int,
            isHighway: Boolean,
            isRoundabout: Boolean,
            isArrivalApproach: Boolean,
            spokenTiers: MutableSet<Int>,
            speedKmh: Int = 0
        ): Int? {
            val fastMotorway = isHighway && speedKmh >= 95
            val tierNow = when {
                isArrivalApproach -> ARRIVAL_SIDE_CALLOUT_MAX_M
                fastMotorway -> 115
                isHighway -> 85
                else -> 55
            }
            val tierNear = when {
                fastMotorway -> 320
                isHighway || isRoundabout -> 250
                else -> 180
            }
            val tierMid = if (fastMotorway) 700 else if (isHighway) 600 else 500
            val tierFar = if (isHighway) 1500 else 900

            val tier = when {
                effectiveStepDistMeters <= tierNow -> TIER_NOW_M
                distanceMeters <= tierNear -> TIER_150_M
                distanceMeters <= tierMid -> TIER_500_M
                isHighway && distanceMeters <= tierFar -> TIER_FAR_M
                spokenTiers.isEmpty() -> TIER_INITIAL
                else -> return null
            }
            if (!spokenTiers.add(tier)) return null

            // Trim redundant back-to-back prompts when TIER_INITIAL is already close to the next tier,
            // and mark outer tiers covered whenever a closer tier fires first.
            when (tier) {
                TIER_INITIAL -> {
                    if (distanceMeters <= tierMid + INITIAL_SUPPRESS_MID_MARGIN_M) {
                        spokenTiers.add(TIER_500_M)
                    }
                    if (isHighway && distanceMeters <= tierFar + INITIAL_SUPPRESS_FAR_MARGIN_M) {
                        spokenTiers.add(TIER_FAR_M)
                    }
                }
                TIER_FAR_M -> {
                    spokenTiers.add(TIER_INITIAL)
                }
                TIER_500_M -> {
                    spokenTiers.add(TIER_INITIAL)
                    spokenTiers.add(TIER_FAR_M)
                }
                TIER_150_M -> {
                    spokenTiers.add(TIER_INITIAL)
                    spokenTiers.add(TIER_FAR_M)
                    spokenTiers.add(TIER_500_M)
                }
                TIER_NOW_M -> {
                    spokenTiers.add(TIER_INITIAL)
                    spokenTiers.add(TIER_FAR_M)
                    spokenTiers.add(TIER_500_M)
                    spokenTiers.add(TIER_150_M)
                }
            }
            return tier
        }

        internal fun formatSpokenStep(step: NavStep, isArabic: Boolean): String {
            val isRoundabout = step.maneuver == ManeuverKind.ROUNDABOUT
            val base = sanitizeForSpeech(step.instruction, isArabic, isRoundabout = isRoundabout)
            val sep = if (isArabic) "، " else ", "
            if (isRoundabout) {
                val exit = step.roundaboutExitNumber
                if (exit != null && exit > 0) {
                    val hasExitWord = base.contains("exit", ignoreCase = true) ||
                        base.contains("مخرج")
                    if (!hasExitWord) {
                        val ordinal = formatRoundaboutExitOrdinal(exit, isArabic)
                        val suffix = if (isArabic) {
                            "خذ $ordinal"
                        } else if (base.isNotBlank()) {
                            "take the $ordinal"
                        } else {
                            "Take the $ordinal"
                        }
                        return if (base.isNotBlank()) "$base$sep$suffix" else suffix
                    }
                }
            }
            if (step.maneuver == ManeuverKind.ARRIVE && base.isNotBlank()) {
                val hasArriveVerb = if (isArabic) {
                    AR_ARRIVE_VERB_REGEX.containsMatchIn(base)
                } else {
                    EN_ARRIVE_VERB_REGEX.containsMatchIn(base)
                }
                if (!hasArriveVerb) {
                    return if (isArabic) "ستصل إلى $base" else "you will arrive at $base"
                }
            }
            if (step.maneuver == ManeuverKind.SLIGHT_RIGHT && base.isBlank()) {
                return if (isArabic) "الزم اليمين" else "Keep right"
            }
            if (step.maneuver == ManeuverKind.SLIGHT_LEFT && base.isBlank()) {
                return if (isArabic) "الزم اليسار" else "Keep left"
            }
            // Weave OSM-enriched or structured highway exit numbers into voice guidance when
            // the provider instruction omitted the exit number.
            val exitNum = HighwayExitHelper.normalizeExitToken(step.exitNumber)
            if (exitNum.isNotEmpty() &&
                !isRoundabout &&
                HighwayExitHelper.extractFromInstruction(base, step.maneuver).isEmpty() &&
                !base.contains(exitNum, ignoreCase = true)
            ) {
                val exitPhrase = if (isArabic) "مخرج $exitNum" else "Exit $exitNum"
                return if (base.isNotBlank()) "$base$sep$exitPhrase" else exitPhrase
            }
            return base
        }

        const val COMPOUND_PROMPT_URBAN_MAX_GAP_M = 220
        const val COMPOUND_PROMPT_HIGHWAY_MAX_GAP_M = 400

        /**
         * Formats compound back-to-back maneuver voice prompts when [nextStep] follows closely
         * after [step] (e.g., `"Take exit 14, then turn left"` / `"اسلك مخرج 14، ثم انعطف يسارًا"`)
         * so drivers have advance warning to pick the right lane before the first turn.
         */
        internal fun formatCompoundSpokenStep(
            step: NavStep,
            nextStep: NavStep?,
            speedKmh: Int = 0,
            isArabic: Boolean
        ): String {
            val primary = formatSpokenStep(step, isArabic)
            if (primary.isBlank() || nextStep == null) return primary
            if (nextStep.maneuver == ManeuverKind.DEPART || nextStep.maneuver == ManeuverKind.STRAIGHT) {
                return primary
            }
            // Don't duplicate if provider already included a combined "then ..." clause
            if (primary.contains(" then ", ignoreCase = true) || primary.contains(" ثم ")) {
                return primary
            }
            val gapMeters = if (step.routeOffsetMeters >= 0 && nextStep.routeOffsetMeters > step.routeOffsetMeters) {
                nextStep.routeOffsetMeters - step.routeOffsetMeters
            } else {
                GeoMath.distanceMeters(step.point, nextStep.point).roundToInt()
            }
            val isHighwayOrExit = speedKmh >= 75 ||
                step.maneuver == ManeuverKind.EXIT_RIGHT ||
                step.maneuver == ManeuverKind.EXIT_LEFT
            val maxGap = if (isHighwayOrExit) COMPOUND_PROMPT_HIGHWAY_MAX_GAP_M else COMPOUND_PROMPT_URBAN_MAX_GAP_M
            if (gapMeters !in 1..maxGap) return primary

            val secondary = formatSpokenStep(nextStep, isArabic).trim()
            if (secondary.isBlank()) return primary
            return if (isArabic) {
                "$primary، ثم $secondary"
            } else {
                val lowered = secondary.replaceFirstChar { it.lowercase(Locale.ROOT) }
                "$primary, then $lowered"
            }
        }

        internal const val RECENT_HEADING_MAX_AGE_MS = 30_000L

        internal fun incomingBearingBeforeStep(
            geom: PrecomputedRouteGeometry,
            step: NavStep,
            hintSegIdx: Int
        ): Float? {
            if (geom.points.size < 2) return null
            val snap = GeoMath.snapToPolyline(step.point, geom.points, hintSegmentIndex = hintSegIdx)
            val preIdx = (snap.segmentIndex - 1).coerceAtLeast(0)
            return geom.segmentBearings.getOrNull(preIdx)?.takeIf { it.isFinite() }
                ?: geom.segmentBearings.getOrNull(snap.segmentIndex)?.takeIf { it.isFinite() }
        }

        internal fun outgoingBearingAfterStep(
            geom: PrecomputedRouteGeometry,
            step: NavStep,
            stepIndex: Int,
            hintSegIdx: Int
        ): Float? {
            if (geom.points.size < 2) return null
            val snap = GeoMath.snapToPolyline(step.point, geom.points, hintSegmentIndex = hintSegIdx)
            val segCount = geom.points.size - 1
            val vIdx = snap.segmentIndex.coerceIn(0, segCount - 1)
            val nearEnd = (geom.cumulativeDistances[vIdx + 1] - snap.distanceAlongRouteMeters) <= 3.0
            val outIdx = if (nearEnd && vIdx < segCount - 1) vIdx + 1 else (vIdx + 1).coerceAtMost(segCount - 1)
            return geom.segmentBearings.getOrNull(outIdx)?.takeIf { it.isFinite() }
        }

        /**
         * Strict post-maneuver step progression preventing premature advances 22m BEFORE a turn:
         * - `DEPART` / 0-offset initial `STRAIGHT`: advances after moving > 20m along route.
         * - Offset-based advance: advances cleanly once `scaledAlong >= routeOffsetMeters + 12m`.
         * - Proximity advance: ONLY fires once at or past `routeOffsetMeters - 3m` (never 22m early!),
         *   and for actual turns requires vehicle heading to already align with the outgoing leg
         *   (`<= 35°` and closer to outgoing than incoming).
         */
        internal fun shouldAdvanceStep(
            step: NavStep,
            stepIndex: Int,
            scaledAlongMeters: Double,
            snappedPos: GeoPoint,
            vehicleBearingDeg: Float,
            hasValidBearing: Boolean,
            incomingBearingDeg: Float?,
            outgoingBearingDeg: Float?,
            allowProximityAdvance: Boolean = true,
            nextStep: NavStep? = null
        ): Boolean {
            val passedDepart = stepIndex == 0 &&
                (step.maneuver == ManeuverKind.DEPART ||
                    (step.routeOffsetMeters == 0 && step.maneuver == ManeuverKind.STRAIGHT)) &&
                scaledAlongMeters > 20.0
            if (passedDepart) return true

            // For roundabouts, retain the ROUNDABOUT step through the arc until exiting past exitOffset + 10m
            // (bounded by nextStep.routeOffsetMeters) or outgoing heading aligns past the arc.
            if (step.maneuver == ManeuverKind.ROUNDABOUT && step.routeOffsetMeters > 0) {
                val estExitOffset = if (nextStep != null && nextStep.routeOffsetMeters > step.routeOffsetMeters) {
                    minOf(nextStep.routeOffsetMeters.toDouble(), step.routeOffsetMeters + 85.0)
                } else {
                    step.routeOffsetMeters + 50.0
                }
                if (scaledAlongMeters >= estExitOffset + 10.0) return true
                if (scaledAlongMeters < step.routeOffsetMeters + 10.0) return false
                if (hasValidBearing && vehicleBearingDeg.isFinite() &&
                    outgoingBearingDeg != null && outgoingBearingDeg.isFinite() &&
                    abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, outgoingBearingDeg)) <= POST_TURN_LOCK_BEARING_TOL_DEG &&
                    scaledAlongMeters >= estExitOffset - 15.0
                ) {
                    return true
                }
                return false
            }

            val passedByOffset = step.routeOffsetMeters > 0 &&
                scaledAlongMeters >= (step.routeOffsetMeters + STEP_ADVANCE_AFTER_M)
            if (passedByOffset) return true

            if (!allowProximityAdvance) return false
            if (step.maneuver == ManeuverKind.ARRIVE) return false

            val reachedManeuverOffset = step.routeOffsetMeters <= 0 || scaledAlongMeters >= (step.routeOffsetMeters - 3.0)
            if (!reachedManeuverOffset) return false

            val distToStepPt = GeoMath.distanceMeters(snappedPos, step.point)
            if (distToStepPt > STEP_PROXIMITY_ADVANCE_M) return false

            val isNonTurning = step.maneuver == ManeuverKind.STRAIGHT || step.maneuver == ManeuverKind.DEPART
            if (isNonTurning) return true

            if (hasValidBearing && vehicleBearingDeg.isFinite() && outgoingBearingDeg != null && outgoingBearingDeg.isFinite()) {
                val outDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, outgoingBearingDeg))
                if (outDelta <= POST_TURN_LOCK_BEARING_TOL_DEG) {
                    if (incomingBearingDeg != null && incomingBearingDeg.isFinite()) {
                        val turnAngle = abs(GeoMath.shortestAngleDelta(incomingBearingDeg, outgoingBearingDeg))
                        if (turnAngle >= 25f) {
                            val inDelta = abs(GeoMath.shortestAngleDelta(vehicleBearingDeg, incomingBearingDeg))
                            return outDelta < inDelta
                        }
                    }
                    return true
                }
            }
            return false
        }

        const val ARRIVAL_THRESHOLD_M = 40.0
        const val ARRIVAL_REMAINING_ROUTE_MAX_M = 45.0
        const val ARRIVAL_OPPOSITE_HEADING_MAX_DEG = 115f
        const val ARRIVAL_OPPOSITE_HEADING_MIN_SPEED_MPS = 2.5f
        const val ARRIVED_DRIVE_AWAY_DIST_M = 120.0
        const val ARRIVED_DRIVE_AWAY_MIN_SPEED_KMH = 15
        const val ARRIVED_DRIVE_AWAY_HOLD_MS = 4_000L
        internal const val ARRIVED_AUTO_DISMISS_MS = 120_000L

        internal fun shouldAutoDismissArrived(
            mode: NavMode,
            elapsedSinceArrivalMs: Long,
            timeoutMs: Long = ARRIVED_AUTO_DISMISS_MS
        ): Boolean = mode == NavMode.ARRIVED && elapsedSinceArrivalMs >= timeoutMs
        const val STEP_ADVANCE_THRESHOLD_M = 28.0

        internal fun isBlockingArrivalManeuver(maneuver: ManeuverKind): Boolean = when (maneuver) {
            ManeuverKind.UTURN,
            ManeuverKind.ROUNDABOUT,
            ManeuverKind.TURN_LEFT,
            ManeuverKind.TURN_RIGHT,
            ManeuverKind.SHARP_LEFT,
            ManeuverKind.SHARP_RIGHT,
            ManeuverKind.EXIT_LEFT,
            ManeuverKind.EXIT_RIGHT -> true
            ManeuverKind.STRAIGHT,
            ManeuverKind.SLIGHT_LEFT,
            ManeuverKind.SLIGHT_RIGHT,
            ManeuverKind.DEPART,
            ManeuverKind.ARRIVE,
            ManeuverKind.WAYPOINT -> false
        }

        internal fun finalLegBearingDeg(routePoints: List<GeoPoint>): Float? {
            if (routePoints.size < 2) return null
            val end = routePoints.last()
            for (i in routePoints.lastIndex - 1 downTo 0) {
                val p = routePoints[i]
                if (GeoMath.distanceMeters(p, end) >= 12.0) {
                    return GeoMath.bearingDegrees(p, end).toFloat()
                }
            }
            val prev = routePoints[routePoints.lastIndex - 1]
            return if (GeoMath.distanceMeters(prev, end) >= 1.0) {
                GeoMath.bearingDegrees(prev, end).toFloat()
            } else null
        }

        internal fun shouldTriggerArrival(
            remainingRouteMeters: Double,
            steps: List<NavStep>,
            currentStepIndex: Int,
            vehicleHeadingDeg: Float,
            hasValidBearing: Boolean,
            speedMps: Float,
            finalLegBearingDeg: Float?
        ): Boolean {
            if (!remainingRouteMeters.isFinite() || remainingRouteMeters > ARRIVAL_REMAINING_ROUTE_MAX_M) {
                return false
            }
            if (steps.isNotEmpty()) {
                val startIdx = currentStepIndex.coerceIn(0, steps.lastIndex)
                for (i in startIdx..steps.lastIndex) {
                    if (isBlockingArrivalManeuver(steps[i].maneuver)) {
                        return false
                    }
                }
            }
            if (speedMps.isFinite() &&
                speedMps >= ARRIVAL_OPPOSITE_HEADING_MIN_SPEED_MPS &&
                hasValidBearing &&
                vehicleHeadingDeg.isFinite() &&
                finalLegBearingDeg != null &&
                finalLegBearingDeg.isFinite()
            ) {
                val delta = abs(GeoMath.shortestAngleDelta(vehicleHeadingDeg, finalLegBearingDeg))
                if (delta > ARRIVAL_OPPOSITE_HEADING_MAX_DEG) {
                    return false
                }
            }
            return true
        }

        internal fun evaluateArrivedDriveAway(
            currentPoint: GeoPoint,
            arrivedDestination: GeoPoint?,
            speedKmh: Int,
            nowMs: Long,
            driveAwaySinceMs: Long
        ): Pair<Boolean, Long> {
            if (arrivedDestination == null) return false to 0L
            val distM = GeoMath.distanceMeters(currentPoint, arrivedDestination)
            if (distM > ARRIVED_DRIVE_AWAY_DIST_M && speedKmh >= ARRIVED_DRIVE_AWAY_MIN_SPEED_KMH) {
                val since = if (driveAwaySinceMs > 0L) driveAwaySinceMs else nowMs
                val elapsed = (nowMs - since).coerceAtLeast(0L)
                return (elapsed >= ARRIVED_DRIVE_AWAY_HOLD_MS) to since
            }
            return false to 0L
        }
        const val STEP_ADVANCE_AFTER_M = 12.0
        const val STEP_PROXIMITY_ADVANCE_M = 22.0
        const val OFF_ROUTE_THRESHOLD_M = 30.0
        const val MAX_OFF_ROUTE_THRESHOLD_M = 120.0
        const val OFF_ROUTE_CONSECUTIVE_FIXES = 2
        const val IMMEDIATE_OFF_ROUTE_DIST_M = 22.0
        const val IMMEDIATE_OFF_ROUTE_HEADING_DEG = 55f
        const val PARALLEL_OFF_ROUTE_MIN_M = 25.0
        const val PARALLEL_OFF_ROUTE_MAX_M = 55.0
        const val PARALLEL_HEADING_ALIGN_DEG = 35f
        const val PARALLEL_HOLD_DURATION_MS = 4_000L
        const val PARALLEL_CONSECUTIVE_FIXES = 3
        const val GENUINE_TURN_OFF_ROUTE_DIST_M = 28.0
        const val GENUINE_TURN_HEADING_DIV_DEG = 45f
        const val SEVERE_OFF_ROUTE_DIST_M = 60.0
        const val WRONG_WAY_ANGLE_DEG = 110f
        const val STOP_REACHED_M = 80.0
        const val REROUTE_COOLDOWN_MS = 15_000L
        const val REROUTE_REQUEST_TIMEOUT_MS = 12_000L
        const val REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS = 3_000L
        const val TUNNEL_DR_MIN_SPEED_KMH = 20f
        const val TUNNEL_DR_ACTIVATION_GAP_MS = 2_500L
        const val TUNNEL_DR_MAX_DURATION_MS = 90_000L
        const val TUNNEL_DR_TICK_MS = 500L
        private const val TUNNEL_DR_STEADY_DURATION_MS = 30_000L
        private const val TUNNEL_DR_DECAY_RATE_PER_SEC = 0.035
        const val ARRIVAL_SIDE_MIN_LATERAL_M = 4.0
        const val ARRIVAL_SIDE_CALLOUT_MAX_M = 80
        const val ROUNDABOUT_GUARD_RADIUS_M = 65.0
        const val ROUNDABOUT_OFF_ROUTE_THRESHOLD_M = 55.0
        const val ROUNDABOUT_OFF_ROUTE_CONSECUTIVE_FIXES = 3
        const val ROUNDABOUT_SNAP_FORWARD_WINDOW_M = 70.0

        internal fun isInsideRoundaboutZone(
            point: GeoPoint,
            activeStep: NavStep?,
            prevStep: NavStep?,
            distanceToNextStepMeters: Int,
            steps: List<NavStep>
        ): Boolean {
            if (activeStep?.maneuver == ManeuverKind.ROUNDABOUT) {
                val activeIdx = steps.indexOf(activeStep)
                val nextStep = if (activeIdx >= 0) steps.getOrNull(activeIdx + 1) else null
                val entryOffset = activeStep.routeOffsetMeters
                val exitSpan = if (nextStep != null && entryOffset > 0 && nextStep.routeOffsetMeters > entryOffset) {
                    (nextStep.routeOffsetMeters - entryOffset).coerceAtMost(95)
                } else 55
                if (distanceToNextStepMeters in -exitSpan - 25..ROUNDABOUT_GUARD_RADIUS_M.toInt()) return true
                if (GeoMath.distanceMeters(point, activeStep.point) <= ROUNDABOUT_GUARD_RADIUS_M + 25.0) return true
            }
            if (prevStep?.maneuver == ManeuverKind.ROUNDABOUT &&
                GeoMath.distanceMeters(point, prevStep.point) <= ROUNDABOUT_GUARD_RADIUS_M
            ) {
                return true
            }
            for (s in steps) {
                if (s.maneuver == ManeuverKind.ROUNDABOUT &&
                    GeoMath.distanceMeters(point, s.point) <= 50.0
                ) {
                    return true
                }
            }
            return false
        }

        internal fun shouldTriggerImmediateOffRoute(
            distOffRouteMeters: Double,
            hasValidBearing: Boolean,
            bearingDeg: Float,
            segBearingDeg: Float?
        ): Boolean {
            if (!hasValidBearing || segBearingDeg == null || !bearingDeg.isFinite() || !segBearingDeg.isFinite()) {
                return false
            }
            if (distOffRouteMeters <= IMMEDIATE_OFF_ROUTE_DIST_M) return false
            return abs(GeoMath.shortestAngleDelta(bearingDeg, segBearingDeg)) > IMMEDIATE_OFF_ROUTE_HEADING_DEG
        }

        internal const val SIM_TURN_DECEL_START_M = 60
        internal const val SIM_TURN_CORNER_HOLD_M = 15
        internal const val SIM_TURN_CORNER_SPEED_KMH = 30f

        /**
         * Smoothly slows simulated driving speed when approaching a non-straight turn within
         * [SIM_TURN_DECEL_START_M] so 90° residential corners glide realistically instead of
         * hitting them at full cruise speed.
         */
        internal fun computeSimulatedSpeedKmh(
            baseCruiseKmh: Int,
            distanceToNextTurnMeters: Int,
            upcomingManeuver: ManeuverKind?
        ): Float {
            val cruise = baseCruiseKmh.coerceAtLeast(SIM_TURN_CORNER_SPEED_KMH.toInt()).toFloat()
            val isTurn = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART &&
                upcomingManeuver != ManeuverKind.ARRIVE
            if (!isTurn || distanceToNextTurnMeters !in 0..SIM_TURN_DECEL_START_M) return cruise
            if (distanceToNextTurnMeters <= SIM_TURN_CORNER_HOLD_M) return SIM_TURN_CORNER_SPEED_KMH
            val frac = ((distanceToNextTurnMeters - SIM_TURN_CORNER_HOLD_M).toFloat() /
                (SIM_TURN_DECEL_START_M - SIM_TURN_CORNER_HOLD_M).toFloat()).coerceIn(0f, 1f)
            val smooth = frac * frac * (3f - 2f * frac)
            return SIM_TURN_CORNER_SPEED_KMH + (cruise - SIM_TURN_CORNER_SPEED_KMH) * smooth
        }

        /**
         * Strictly blocks all live routing, traffic, speed-limit, and alternative-route network
         * calls while route simulation is active.
         */
        internal fun shouldEmitFasterRouteFallbackNotice(
            liveMode: NavMode,
            liveRouteId: Long,
            checkRouteId: Long
        ): Boolean = liveMode == NavMode.NAVIGATING && liveRouteId == checkRouteId

        internal fun shouldAllowNetworkCallDuringNav(
            isSimulating: Boolean,
            fromSimulation: Boolean = false
        ): Boolean = !isSimulating && !fromSimulation

        /**
         * Heading-weighted off-route hysteresis for overpasses, parallel service roads, and roundabouts:
         * - Requires sustained off-route confirmation (>= 3s) before ANY automatic off-route reroute
         *   so a single GPS glitch or roundabout arc never burns a Google Routes API call.
         * - Inside a roundabout zone: suppresses heading-divergence reroutes and requires sustained
         *   off-route (> 55m, >= 3 consecutive fixes, and >= 3s sustained).
         * - Wrong-way driving requires >= 3 consecutive wrong-way fixes (~3s at 1 Hz GPS).
         * - Moderate off-route (25-55m) with heading aligned <= 35 deg holds off rerouting until
         *   sustained >= 4s and >= 3 consecutive fixes.
         */
        internal fun shouldTriggerOffRouteReroute(
            distOffRouteMeters: Double,
            offRouteLimitMeters: Double = OFF_ROUTE_THRESHOLD_M,
            hasValidBearing: Boolean,
            bearingDeg: Float,
            segBearingDeg: Float?,
            consecutiveOffRouteFixes: Int,
            offRouteSustainedMs: Long = 0L,
            consecutiveWrongWayFixes: Int = 0,
            inRoundaboutZone: Boolean = false
        ): Boolean {
            if (!distOffRouteMeters.isFinite() || distOffRouteMeters < 0.0) return false
            if (inRoundaboutZone) {
                val rbLimit = maxOf(offRouteLimitMeters, ROUNDABOUT_OFF_ROUTE_THRESHOLD_M)
                return distOffRouteMeters > rbLimit &&
                    consecutiveOffRouteFixes >= ROUNDABOUT_OFF_ROUTE_CONSECUTIVE_FIXES &&
                    offRouteSustainedMs >= REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS
            }
            if (consecutiveWrongWayFixes >= ROUNDABOUT_OFF_ROUTE_CONSECUTIVE_FIXES) return true

            // Sustained off-route debounce (>= 3s): a single GPS or roundabout glitch never burns a route call.
            if (offRouteSustainedMs < REROUTE_MIN_SUSTAINED_OFF_ROUTE_MS) return false

            val headingDeltaDeg: Float? = if (
                hasValidBearing && segBearingDeg != null && bearingDeg.isFinite() && segBearingDeg.isFinite()
            ) {
                abs(GeoMath.shortestAngleDelta(bearingDeg, segBearingDeg))
            } else {
                null
            }

            // Genuine turn away from the active route (already confirmed >= 3s sustained)
            if (headingDeltaDeg != null &&
                ((headingDeltaDeg > GENUINE_TURN_HEADING_DIV_DEG && distOffRouteMeters > GENUINE_TURN_OFF_ROUTE_DIST_M) ||
                    (headingDeltaDeg > IMMEDIATE_OFF_ROUTE_HEADING_DEG && distOffRouteMeters > IMMEDIATE_OFF_ROUTE_DIST_M))
            ) {
                return true
            }

            // Severe off-route (> 60m) with >= 3s sustained confirmation
            if (distOffRouteMeters > SEVERE_OFF_ROUTE_DIST_M) {
                return consecutiveOffRouteFixes >= OFF_ROUTE_CONSECUTIVE_FIXES
            }

            // Parallel service-road / stacked-highway hysteresis zone (25-55m and heading <= 35 deg)
            if (distOffRouteMeters in PARALLEL_OFF_ROUTE_MIN_M..PARALLEL_OFF_ROUTE_MAX_M &&
                headingDeltaDeg != null &&
                headingDeltaDeg <= PARALLEL_HEADING_ALIGN_DEG
            ) {
                if (distOffRouteMeters <= offRouteLimitMeters && consecutiveOffRouteFixes < PARALLEL_CONSECUTIVE_FIXES) {
                    return false
                }
                return offRouteSustainedMs >= PARALLEL_HOLD_DURATION_MS &&
                    consecutiveOffRouteFixes >= PARALLEL_CONSECUTIVE_FIXES
            }

            return distOffRouteMeters > offRouteLimitMeters &&
                consecutiveOffRouteFixes >= OFF_ROUTE_CONSECUTIVE_FIXES
        }

        /**
         * Tunnel dead-reckoning along the active route polyline.
         * Activates ONLY when active navigation is running, last valid speed >= 20 km/h,
         * and no fresh GPS fix has arrived for > 2.5s (up to 90s max, with gentle speed
         * decay starting after 30s so projected position doesn't overshoot in traffic).
         */
        internal fun extrapolateTunnelPosition(
            activeRoute: RoutePlan?,
            geom: PrecomputedRouteGeometry? = null,
            baseAlongMeters: Double,
            lastValidSpeedKmh: Float,
            elapsedGapMs: Long,
            fallbackBearingDeg: Float = 0f
        ): TunnelExtrapolation? {
            if (activeRoute == null || activeRoute.points.size < 2) return null
            if (!lastValidSpeedKmh.isFinite() || lastValidSpeedKmh < TUNNEL_DR_MIN_SPEED_KMH) return null
            if (!baseAlongMeters.isFinite() || baseAlongMeters < 0.0) return null
            if (elapsedGapMs <= TUNNEL_DR_ACTIVATION_GAP_MS || elapsedGapMs > TUNNEL_DR_MAX_DURATION_MS) return null

            val routeGeom = geom ?: GeoMath.precomputeRoute(activeRoute.points)
            if (routeGeom.points.size < 2 || routeGeom.totalLengthMeters <= 1.0) return null

            val activeDtSec = (elapsedGapMs - TUNNEL_DR_ACTIVATION_GAP_MS) / 1000.0
            val steadySec = (TUNNEL_DR_STEADY_DURATION_MS / 1000.0)
            val v0Mps = lastValidSpeedKmh / 3.6
            val (deltaMeters, decay) = if (activeDtSec <= steadySec) {
                (v0Mps * activeDtSec) to 1.0
            } else {
                val decayDt = activeDtSec - steadySec
                val d = exp(-TUNNEL_DR_DECAY_RATE_PER_SEC * decayDt)
                val steadyDist = v0Mps * steadySec
                val decayDist = (v0Mps / TUNNEL_DR_DECAY_RATE_PER_SEC) * (1.0 - d)
                (steadyDist + decayDist) to d
            }
            val maxSafeAlong = (routeGeom.totalLengthMeters - ARRIVAL_THRESHOLD_M - 5.0)
                .coerceAtLeast(baseAlongMeters.coerceAtMost(routeGeom.totalLengthMeters))
            val targetAlong = (baseAlongMeters + deltaMeters).coerceIn(0.0, maxSafeAlong)

            val (point, segIdx) = GeoMath.pointAtDistanceAlongRoute(routeGeom, targetAlong) ?: return null
            val segBearing = routeGeom.segmentBearings.getOrNull(segIdx)?.takeIf { it.isFinite() }
                ?: if (fallbackBearingDeg.isFinite()) fallbackBearingDeg else 0f
            val decayedKmh = (lastValidSpeedKmh * decay).roundToInt().coerceAtLeast(0)
            val remaining = (routeGeom.totalLengthMeters - targetAlong).coerceAtLeast(0.0)
            return TunnelExtrapolation(
                point = point,
                segmentIndex = segIdx,
                bearingDeg = ((segBearing % 360f) + 360f) % 360f,
                distanceAlongRouteMeters = targetAlong,
                remainingDistanceMeters = remaining,
                decayedSpeedKmh = decayedKmh,
                elapsedGapMs = elapsedGapMs
            )
        }

        /**
         * 2D cross-product geometry comparing the final route segment vector against the exact
         * destination coordinate. Requires >= 4m lateral offset to report LEFT or RIGHT.
         */
        internal fun computeDestinationSide(
            routePoints: List<GeoPoint>,
            destination: GeoPoint,
            minLateralOffsetMeters: Double = ARRIVAL_SIDE_MIN_LATERAL_M,
            finalStep: NavStep? = null
        ): DestinationSide {
            if (finalStep?.arrivalSideHint != null && finalStep.arrivalSideHint != DestinationSide.AHEAD) {
                return finalStep.arrivalSideHint
            }
            val instr = finalStep?.instruction.orEmpty()
            if (instr.isNotBlank()) {
                when {
                    EN_SIDE_RIGHT_TEXT_REGEX.containsMatchIn(instr) || AR_SIDE_RIGHT_TEXT_REGEX.containsMatchIn(instr) ->
                        return DestinationSide.RIGHT
                    EN_SIDE_LEFT_TEXT_REGEX.containsMatchIn(instr) || AR_SIDE_LEFT_TEXT_REGEX.containsMatchIn(instr) ->
                        return DestinationSide.LEFT
                }
            }
            if (routePoints.size < 2) return DestinationSide.AHEAD
            if (!destination.lat.isFinite() || !destination.lon.isFinite()) return DestinationSide.AHEAD
            val endPt = routePoints.last()
            if (!endPt.lat.isFinite() || !endPt.lon.isFinite()) return DestinationSide.AHEAD

            // Walk backward to find a non-degenerate final approach segment (>= 3m)
            var startPt: GeoPoint? = null
            for (i in routePoints.lastIndex - 1 downTo 0) {
                val cand = routePoints[i]
                if (!cand.lat.isFinite() || !cand.lon.isFinite()) continue
                if (GeoMath.distanceMeters(cand, endPt) >= 3.0) {
                    startPt = cand
                    break
                }
            }
            if (startPt == null) {
                val first = routePoints.first()
                if (!first.lat.isFinite() || !first.lon.isFinite() || GeoMath.distanceMeters(first, endPt) < 0.5) {
                    return DestinationSide.AHEAD
                }
                startPt = first
            }

            val cosLat = cos(Math.toRadians(endPt.lat))
            if (!cosLat.isFinite() || abs(cosLat) < 1e-6) return DestinationSide.AHEAD
            val metersPerDegLat = 111_195.0
            val metersPerDegLon = metersPerDegLat * cosLat

            val vx = (endPt.lon - startPt.lon) * metersPerDegLon
            val vy = (endPt.lat - startPt.lat) * metersPerDegLat
            val lenV = hypot(vx, vy)
            if (lenV < 0.5) return DestinationSide.AHEAD

            val wx = (destination.lon - startPt.lon) * metersPerDegLon
            val wy = (destination.lat - startPt.lat) * metersPerDegLat
            // 2D cross product (East=+X, North=+Y): positive = LEFT of travel vector, negative = RIGHT
            val signedLateralMeters = (vx * wy - vy * wx) / lenV
            return when {
                signedLateralMeters >= minLateralOffsetMeters -> DestinationSide.LEFT
                signedLateralMeters <= -minLateralOffsetMeters -> DestinationSide.RIGHT
                else -> DestinationSide.AHEAD
            }
        }
        const val SPEED_ALERT_TOLERANCE_KMH = 5
        const val SPEED_ALERT_COOLDOWN_MS = 90_000L
        const val MIN_BEARING_SPEED_KMH = 3
        const val INCIDENTS_REFRESH_MS = 90_000L
        const val FASTER_ROUTE_CHECK_INTERVAL_MS = 210_000L // ~3.5 minutes
        const val ALT_REFRESH_INTERVAL_MS = 90_000L // 1.5 minutes
        const val ALT_REFRESH_MIN_DRIVEN_M = 1_200.0 // 1.2 km driven
        const val ALT_REFRESH_MIN_REMAINING_M = 1_000.0 // > 1.0 km remaining
        const val ALT_REFRESH_MIN_SPEED_KMH = 8f

        internal fun shouldPollAlternatives(speedKmh: Float): Boolean =
            speedKmh.isFinite() && speedKmh >= ALT_REFRESH_MIN_SPEED_KMH

        internal fun hasUsableRoutingKey(
            requestedEngine: MapsPrefs.RoutingEngine,
            tomtomApiKey: String,
            googleApiKey: String
        ): Boolean = tomtomApiKey.isNotBlank() ||
            (requestedEngine == MapsPrefs.RoutingEngine.GOOGLE_ROUTES && googleApiKey.isNotBlank())

        const val FASTER_ROUTE_MIN_SAVINGS_SEC = 180
        const val FASTER_ROUTE_MIN_REMAINING_SEC = 480

        /**
         * Refreshes the active route's live traffic bands and traffic delay from a periodic
         * mid-trip route poll by projecting the matching (non-diverging) polled plan's traffic
         * sections onto [activeRoute.points] ahead of [traversedPointIndex].
         *
         * Returns [activeRoute] unchanged if no matching corridor plan was returned or traffic
         * conditions have not changed.
         */
        internal fun refreshActiveRouteTraffic(
            activeRoute: RoutePlan,
            polledPlans: List<RoutePlan>,
            traversedPointIndex: Int,
            corridorToleranceMeters: Double = 85.0
        ): RoutePlan {
            val activePts = activeRoute.points
            if (activePts.size < 2 || polledPlans.isEmpty()) return activeRoute
            val safeTraversed = traversedPointIndex.coerceIn(0, activePts.lastIndex)
            val matching = polledPlans.firstOrNull { cand ->
                cand.points.size >= 2 && !routeDivergesFrom(cand.points, activePts, safeTraversed)
            } ?: return activeRoute

            val remainingActive = activePts.subList(safeTraversed, activePts.size)
            if (remainingActive.size < 2) return activeRoute

            val projected = ArrayList<TrafficSection>(matching.trafficSections.size)
            var searchHint = 0
            for (sec in matching.trafficSections) {
                if (sec.level == CongestionLevel.CLEAR) continue
                val sRaw = sec.startPointIndex.coerceIn(0, matching.points.lastIndex)
                val eRaw = sec.endPointIndex.coerceIn(sRaw, matching.points.lastIndex)
                if (eRaw <= sRaw) continue

                val startGeo = matching.points[sRaw]
                val endGeo = matching.points[eRaw]
                val startSnap = GeoMath.snapToPolyline(startGeo, remainingActive, searchHint)
                if (startSnap.distanceOffRouteMeters > corridorToleranceMeters) continue
                val endSnap = GeoMath.snapToPolyline(endGeo, remainingActive, startSnap.segmentIndex)
                if (endSnap.distanceOffRouteMeters > corridorToleranceMeters) continue

                val localStart = startSnap.segmentIndex.coerceIn(0, remainingActive.lastIndex - 1)
                val endVertexOffset = if (endSnap.segmentIndex < remainingActive.lastIndex) {
                    val distToA = GeoMath.distanceMeters(endSnap.snappedPoint, remainingActive[endSnap.segmentIndex])
                    val distToB = GeoMath.distanceMeters(endSnap.snappedPoint, remainingActive[endSnap.segmentIndex + 1])
                    if (distToB <= distToA) endSnap.segmentIndex + 1 else endSnap.segmentIndex
                } else {
                    remainingActive.lastIndex
                }
                val localEnd = max(localStart + 1, endVertexOffset).coerceAtMost(remainingActive.lastIndex)
                if (localEnd <= localStart) continue
                searchHint = localStart

                projected.add(
                    TrafficSection(
                        startPointIndex = safeTraversed + localStart,
                        endPointIndex = safeTraversed + localEnd,
                        level = sec.level,
                        delaySeconds = sec.delaySeconds
                    )
                )
            }
            projected.sortBy { it.startPointIndex }

            val delayChanged = matching.trafficDelaySeconds != activeRoute.trafficDelaySeconds
            val sectionsChanged = projected != activeRoute.trafficSections
            if (!delayChanged && !sectionsChanged) return activeRoute

            return activeRoute.copy(
                trafficSections = projected,
                trafficDelaySeconds = matching.trafficDelaySeconds
            )
        }

        /**
         * Merges newly polled diverging alternative routes behind [activeRoute] while retaining
         * any still-diverging existing alternatives when a mid-trip poll returns fewer/no fresh
         * branches (supporting both TomTom Routing and Google Routes seamlessly).
         */
        internal fun mergeLiveAlternatives(
            activeRoute: RoutePlan,
            divergingCandidates: List<RoutePlan>,
            maxAlternatives: Int = 2,
            existingAlternatives: List<RoutePlan> = emptyList(),
            existingSelectedIndex: Int = 0,
            traversedPointIndex: Int = 0
        ): Pair<List<RoutePlan>, Int> {
            val safeMax = maxAlternatives.coerceAtLeast(0)
            val merged = ArrayList<RoutePlan>(safeMax)
            for (cand in divergingCandidates) {
                if (merged.size >= safeMax) break
                if (cand.points.size >= 2) merged.add(cand)
            }
            if (merged.size < safeMax && existingAlternatives.isNotEmpty()) {
                for (i in existingAlternatives.indices) {
                    if (merged.size >= safeMax) break
                    if (i == existingSelectedIndex) continue
                    val prev = existingAlternatives[i]
                    if (prev.points.size < 2) continue
                    if (prev === activeRoute) continue
                    val stillDiverges = routeDivergesFrom(
                        candidate = prev.points,
                        current = activeRoute.points,
                        traversedIndex = traversedPointIndex,
                        minSeparationMeters = AlternativeRoutePolicy.FORK_DIVERGENCE_THRESHOLD_M
                    )
                    if (!stillDiverges) continue
                    val duplicateOfFresh = merged.any { fresh ->
                        !routeDivergesFrom(prev.points, fresh.points, 0, minSeparationMeters = 45.0)
                    }
                    if (!duplicateOfFresh) merged.add(prev)
                }
            }
            return (listOf(activeRoute) + merged) to 0
        }

        const val MAX_FIX_AGE_SEC = 1.0
        const val DR_MIN_SPEED_MPS = 1.5f
        const val DR_MAX_LEAD_SEC = 1.2
        const val DR_MAX_LEAD_METERS = 30.0
        const val DR_TURN_STOP_MARGIN_M = 15.0
        const val DR_CONVERGENCE_MS = 200L
        const val POST_TURN_LOCK_MAX_DIST_M = 25.0
        const val POST_TURN_LOCK_BEARING_TOL_DEG = 35f

        /**
         * Computes clamped GPS fix age in seconds (`0.0..1.0s`).
         * Returns `0.0` if monotonic timestamps are unavailable.
         */
        internal fun computeFixAgeSec(fixElapsedNanos: Long, nowElapsedNanos: Long): Double {
            if (fixElapsedNanos <= 0L || nowElapsedNanos <= 0L) return 0.0
            val ageSec = (nowElapsedNanos - fixElapsedNanos) / 1_000_000_000.0
            return ageSec.coerceIn(0.0, MAX_FIX_AGE_SEC)
        }

        /**
         * Route-snapped forward extrapolation distance (meters) compensating for GPS fix age
         * and short-horizon dead reckoning:
         * - Zero when stopped/slow (`speedMps < 1.5f`).
         * - Capped cleanly at `<= 1.2s` and `<= 30m` past the last fix.
         * - Tapered smoothly when decelerating/braking (`decel > 1.0 m/s`).
         * - Clamped so the puck stops at least `15m` before the next turn vertex (zero overshoot).
         */
        internal fun computeForwardExtrapolationMeters(
            speedMps: Float,
            prevSpeedMps: Float? = null,
            ageSec: Double,
            dtExtraSec: Double = 0.0,
            distToNextTurnMeters: Double? = null
        ): Double {
            if (!speedMps.isFinite() || speedMps < DR_MIN_SPEED_MPS) return 0.0
            val safeAge = if (ageSec.isFinite()) ageSec.coerceAtLeast(0.0) else 0.0
            val safeExtra = if (dtExtraSec.isFinite()) dtExtraSec.coerceAtLeast(0.0) else 0.0
            val leadSec = (safeAge + safeExtra).coerceIn(0.0, DR_MAX_LEAD_SEC)
            if (leadSec <= 0.0) return 0.0

            var brakingFactor = 1.0
            if (prevSpeedMps != null && prevSpeedMps.isFinite()) {
                val deltaV = speedMps - prevSpeedMps
                if (deltaV < -1.0f) {
                    val decel = (-deltaV - 1.0f).toDouble()
                    brakingFactor = (1.0 - decel / 3.0).coerceIn(0.0, 1.0)
                }
            }
            if (brakingFactor <= 0.0) return 0.0

            var meters = (speedMps.toDouble() * leadSec * brakingFactor).coerceIn(0.0, DR_MAX_LEAD_METERS)
            if (distToNextTurnMeters != null && distToNextTurnMeters.isFinite()) {
                if (distToNextTurnMeters <= DR_TURN_STOP_MARGIN_M) return 0.0
                val maxBeforeTurn = (distToNextTurnMeters - DR_TURN_STOP_MARGIN_M).coerceAtLeast(0.0)
                if (meters > maxBeforeTurn) meters = maxBeforeTurn
            }
            return meters
        }

        /**
         * Instant post-turn lock-on: when the vehicle is within `<= 25m` of an upcoming turn vertex
         * and its bearing has rotated within `±35°` of the post-turn leg, immediately commits the
         * snapped position onto the post-turn segment so it never sticks to the old road.
         */
        internal fun findPostTurnLockSnap(
            point: GeoPoint,
            geom: PrecomputedRouteGeometry,
            activeStep: NavStep?,
            currentBearingDeg: Float,
            hasValidBearing: Boolean,
            speedMps: Float,
            hintSegmentIndex: Int? = null
        ): PolylineSnap? {
            if (activeStep == null || !hasValidBearing || !currentBearingDeg.isFinite()) return null
            if (!speedMps.isFinite() || speedMps < DR_MIN_SPEED_MPS) return null
            if (activeStep.maneuver == ManeuverKind.STRAIGHT ||
                activeStep.maneuver == ManeuverKind.DEPART ||
                activeStep.maneuver == ManeuverKind.ARRIVE ||
                activeStep.maneuver == ManeuverKind.WAYPOINT ||
                activeStep.maneuver == ManeuverKind.ROUNDABOUT
            ) return null
            if (geom.points.size < 2) return null

            val distToVertex = GeoMath.distanceMeters(point, activeStep.point)
            if (distToVertex > POST_TURN_LOCK_MAX_DIST_M) return null

            val vertexSnap = GeoMath.snapToPolyline(activeStep.point, geom.points, hintSegmentIndex = hintSegmentIndex)
            val segCount = geom.points.size - 1
            val vIdx = vertexSnap.segmentIndex.coerceIn(0, segCount - 1)
            val vSegStart = geom.cumulativeDistances[vIdx]
            val vSegEnd = geom.cumulativeDistances[vIdx + 1]
            val nearEndOfVIdx = (vSegEnd - vertexSnap.distanceAlongRouteMeters) <= 2.0
            val postStartIdx = if (nearEndOfVIdx && vIdx < segCount - 1) vIdx + 1 else vIdx
            val preIdx = if (postStartIdx > 0) postStartIdx - 1 else -1
            val preBearing = if (preIdx >= 0) geom.segmentBearings.getOrNull(preIdx)?.takeIf { it.isFinite() } else null
            // Never trigger on the incoming leg if the route doesn't have a segment past the turn vertex
            if (postStartIdx == preIdx || (nearEndOfVIdx && vIdx >= segCount - 1)) return null

            // Scan up to 4 segments starting at the post-turn leg
            val endIdx = (postStartIdx + 4).coerceAtMost(segCount - 1)
            val cosLat = cos(Math.toRadians(point.lat))
            for (segIdx in postStartIdx..endIdx) {
                val segBearing = geom.segmentBearings.getOrNull(segIdx)?.takeIf { it.isFinite() } ?: continue
                val bearingDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, segBearing))
                if (bearingDelta > POST_TURN_LOCK_BEARING_TOL_DEG) continue
                // Require the turn to actually be distinct from the incoming leg and closer to the post-turn bearing
                if (preBearing != null) {
                    val turnAngle = abs(GeoMath.shortestAngleDelta(preBearing, segBearing))
                    if (turnAngle >= 25f) {
                        val preDelta = abs(GeoMath.shortestAngleDelta(currentBearingDeg, preBearing))
                        if (bearingDelta >= preDelta) continue
                    } else {
                        continue
                    }
                }

                val a = geom.points[segIdx]
                val b = geom.points[segIdx + 1]
                val ax = a.lon * cosLat
                val ay = a.lat
                val bx = b.lon * cosLat
                val by = b.lat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val px = point.lon * cosLat
                val py = point.lat
                val t = if (lenSq > 0.0) (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                val proj = GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
                val offDist = GeoMath.distanceMeters(point, proj)
                if (offDist > POST_TURN_LOCK_MAX_DIST_M) continue
                val segLen = geom.cumulativeDistances[segIdx + 1] - geom.cumulativeDistances[segIdx]
                val along = geom.cumulativeDistances[segIdx] + segLen * t
                return PolylineSnap(
                    snappedPoint = proj,
                    segmentIndex = segIdx,
                    distanceOffRouteMeters = offDist,
                    distanceAlongRouteMeters = along,
                    totalRouteLengthMeters = geom.totalLengthMeters
                )
            }
            return null
        }

        const val MAX_BACKWARD_PROGRESS_RESET_M = 35.0

        internal fun advanceTraversedIndexMonotonic(
            currentIndex: Int,
            snappedIndex: Int,
            snapAligned: Boolean,
            isOnRoute: Boolean,
            currentAlongMeters: Double,
            snappedAlongMeters: Double,
            maxBackwardResetMeters: Double = MAX_BACKWARD_PROGRESS_RESET_M
        ): Int {
            if (!snapAligned || !isOnRoute) return currentIndex
            if (snappedIndex >= currentIndex) return snappedIndex
            if (currentAlongMeters >= 0.0 && (currentAlongMeters - snappedAlongMeters) > maxBackwardResetMeters) {
                return snappedIndex
            }
            return currentIndex
        }

        internal fun resolveEffectiveBearing(
            safeBearing: Float,
            currentBearing: Float,
            hasValidBearing: Boolean,
            speedKmh: Int,
            snapAligned: Boolean,
            segBearing: Float?
        ): Float = when {
            snapAligned && segBearing != null && segBearing.isFinite() -> ((segBearing % 360f) + 360f) % 360f
            hasValidBearing -> safeBearing
            speedKmh < 5 -> currentBearing
            else -> currentBearing
        }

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
        const val FREE_DRIVE_SPEED_LIMIT_MIN_INTERVAL_MS = 45_000L
        const val FREE_DRIVE_MOTORWAY_SPEED_REFRESH_MS = 15_000L
        const val FREE_DRIVE_SPEED_LIMIT_MAX_AGE_MS = 60_000L
        const val FREE_DRIVE_SPEED_LIMIT_MIN_MOVE_M = 250.0
        const val COUNTRY_DETECT_MIN_MOVE_M = 5_000.0
        const val COUNTRY_DETECT_FAIL_COOLDOWN_MS = 60_000L

        internal const val IMMINENT_TURN_DISTANCE_M = 200
        internal const val IMMEDIATE_VOICE_DISTANCE_M = 15
        internal const val INITIAL_SUPPRESS_MID_MARGIN_M = 350
        internal const val INITIAL_SUPPRESS_FAR_MARGIN_M = 400
        internal const val TIER_INITIAL = 1000
        internal const val TIER_FAR_M = 1500
        internal const val TIER_500_M = 500
        internal const val TIER_150_M = 150
        internal const val TIER_NOW_M = 45
    }
}
