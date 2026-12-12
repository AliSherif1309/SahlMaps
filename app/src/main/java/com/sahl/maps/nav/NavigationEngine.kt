package com.sahl.maps.nav

import android.content.Context
import com.sahl.maps.R
import com.sahl.maps.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared navigation state machine powering both Phone UI and Android Auto simultaneously.
 * Features polyline snapping, true along-route remaining distance/ETA, distance-tiered
 * voice prompts (500m, 150m, maneuver), and automatic off-route rerouting.
 */
class NavigationEngine(
    private val appContext: Context,
    private val prefs: MapsPrefs,
    private val savedPlaces: SavedPlacesStore,
    private val client: TomTomClient = TomTomClient(),
    private val enableVoice: Boolean = true
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val voice: VoiceGuidance? = if (enableVoice) VoiceGuidance(appContext) else null
    private val routeIdCounter = AtomicLong(1L)

    private val _state = MutableStateFlow(
        NavState(
            voiceMuted = !prefs.voiceEnabled,
            showTraffic = prefs.showTraffic
        )
    )
    val state: StateFlow<NavState> = _state.asStateFlow()

    // Tracks which distance tiers have already been spoken for the current step index
    private var lastPromptStepIndex: Int = -1
    private val spokenTiersForStep = HashSet<Int>()
    private val announcedIncidentIds = HashSet<String>()
    private var lastIncidentsFetchMs: Long = 0L
    private var lastRerouteTimeMs: Long = 0L
    private var lastSpeedAlertTimeMs: Long = 0L

    fun apiLanguageTag(): String {
        return if (Locale.getDefault().language.equals("ar", ignoreCase = true)) "ar-SA" else "en-US"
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
        return client.search(query, _state.value.currentLocation, apiLanguageTag(), prefs.tomtomApiKey)
    }

    suspend fun searchCategory(category: String): Result<List<PlaceResult>> {
        return client.searchCategory(category, _state.value.currentLocation, apiLanguageTag(), prefs.tomtomApiKey)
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
        waypoints: List<PlaceResult> = emptyList()
    ) {
        val key = prefs.tomtomApiKey
        if (key.isBlank()) {
            _state.update { it.copy(errorMessage = appContext.getString(R.string.missing_api_key)) }
            return
        }
        savedPlaces.addRecent(destination)
        scope.launch {
            val result = client.calculateRoutes(
                origin = _state.value.currentLocation,
                destination = destination,
                language = apiLanguageTag(),
                apiKey = key,
                avoidTolls = prefs.avoidTolls,
                avoidHighways = prefs.avoidHighways,
                maxAlternatives = if (autoStart || waypoints.isNotEmpty()) 0 else 2,
                waypoints = waypoints.map { it.point }
            )
            result.onSuccess { plans ->
                val withWp = plans.map { it.copy(waypoints = waypoints) }
                applySelectedRoute(withWp, 0, autoStart, waypoints)
                if (autoStart) {
                    NavigationService.start(appContext)
                    announceTieredPromptIfNeeded()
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
        applySelectedRoute(cur.alternatives, index, autoStart = false, waypoints = cur.waypoints)
    }

    private fun applySelectedRoute(
        plans: List<RoutePlan>,
        index: Int,
        autoStart: Boolean,
        waypoints: List<PlaceResult>
    ) {
        val plan = plans[index]
        resetPromptTracking()
        val firstStepIdx = if (plan.steps.size > 1 && plan.steps[0].maneuver == ManeuverKind.DEPART) 1 else 0
        val distToStep = plan.steps.getOrNull(firstStepIdx)?.routeOffsetMeters
            ?.takeIf { it > 0 }
            ?: plan.steps.getOrNull(firstStepIdx)?.let {
                GeoMath.distanceMeters(_state.value.currentLocation, it.point).roundToInt()
            } ?: plan.lengthMeters

        _state.update {
            val upcoming = if (autoStart) GeoMath.findUpcomingIncident(it.incidents, plan.points, 0) else null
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
                currentSpeedLimitKmh = plan.speedLimitSections.firstOrNull()?.maxSpeedKmh,
                upcomingIncident = upcoming,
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
        _state.update {
            it.copy(
                mode = NavMode.NAVIGATING,
                traversedPointIndex = 0,
                remainingDistanceMeters = route.lengthMeters,
                remainingTimeSeconds = route.travelTimeSeconds,
                trafficDelaySeconds = route.trafficDelaySeconds,
                upcomingIncident = GeoMath.findUpcomingIncident(it.incidents, route.points, 0),
                errorMessage = null
            )
        }
        NavigationService.start(appContext)
        announceTieredPromptIfNeeded()
        announceUpcomingIncidentIfNeeded()
    }

    fun stopNavigation() {
        NavigationService.stop(appContext)
        resetPromptTracking()
        announcedIncidentIds.clear()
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
                isOverSpeedLimit = false,
                isRerouting = false,
                errorMessage = null
            )
        }
    }

    fun onLocationUpdate(
        point: GeoPoint,
        bearingDeg: Float,
        speedMps: Float,
        accuracyMeters: Float = 15f
    ) {
        val speedKmh = max(0, (speedMps * 3.6f).roundToInt())
        val cur = _state.value
        val hasValidBearing = speedKmh >= MIN_BEARING_SPEED_KMH && bearingDeg > 0f

        if (cur.mode != NavMode.NAVIGATING || cur.route == null) {
            _state.update {
                it.copy(
                    currentLocation = point,
                    snappedLocation = null,
                    accuracyMeters = accuracyMeters,
                    bearingDegrees = if (hasValidBearing) bearingDeg else it.bearingDegrees,
                    speedKmh = speedKmh
                )
            }
            return
        }

        val route = cur.route
        val distToDest = GeoMath.distanceMeters(point, route.destination.point)
        if (distToDest <= ARRIVAL_THRESHOLD_M) {
            // Auto-save parked car pin on arrival
            savedPlaces.parkedCar = ParkedCar(
                point = point,
                savedAtMillis = System.currentTimeMillis(),
                address = route.destination.name
            )
            _state.update {
                it.copy(
                    mode = NavMode.ARRIVED,
                    currentLocation = point,
                    snappedLocation = route.destination.point,
                    accuracyMeters = accuracyMeters,
                    traversedPointIndex = route.points.lastIndex.coerceAtLeast(0),
                    speedKmh = speedKmh,
                    isOverSpeedLimit = false,
                    upcomingIncident = null,
                    distanceToNextStepMeters = 0,
                    remainingDistanceMeters = 0,
                    remainingTimeSeconds = 0
                )
            }
            if (!cur.voiceMuted) voice?.speak(appContext.getString(R.string.arrived))
            NavigationService.stop(appContext)
            return
        }

        // Forward-biased polyline snap prevents backward jumps on U-turns / cloverleafs
        val snap = GeoMath.snapToPolyline(point, route.points, hintSegmentIndex = cur.traversedPointIndex)
        val isOnRoute = snap.distanceOffRouteMeters <= OFF_ROUTE_THRESHOLD_M
        val snappedPos = if (isOnRoute) snap.snappedPoint else point
        val alongDist = snap.distanceAlongRouteMeters
        val totalLen = snap.totalRouteLengthMeters.takeIf { it > 1.0 } ?: route.lengthMeters.toDouble().coerceAtLeast(1.0)
        val remainingDist = snap.remainingDistanceMeters.roundToInt()
        val ratio = (remainingDist.toDouble() / totalLen).coerceIn(0.0, 1.0)
        val remainingSec = (route.travelTimeSeconds * ratio).roundToInt()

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

        // Ignore low-speed GPS bearing noise (< 3 km/h); align to active route segment if moving slowly
        val effectiveBearing = when {
            hasValidBearing -> bearingDeg
            speedKmh < MIN_BEARING_SPEED_KMH -> cur.bearingDegrees
            snap.segmentIndex < route.points.lastIndex ->
                GeoMath.bearingDegrees(route.points[snap.segmentIndex], route.points[snap.segmentIndex + 1])
            else -> cur.bearingDegrees
        }

        // Live speed limit lookup from snapped segment index
        val speedLimit = route.speedLimitSections
            .firstOrNull { snap.segmentIndex in it.startPointIndex..it.endPointIndex }
            ?.maxSpeedKmh
        val overLimit = speedLimit != null && speedKmh > speedLimit + SPEED_ALERT_TOLERANCE_KMH

        val now = System.currentTimeMillis()
        if (overLimit && prefs.speedAlertsEnabled && !cur.voiceMuted &&
            (now - lastSpeedAlertTimeMs) > SPEED_ALERT_COOLDOWN_MS
        ) {
            lastSpeedAlertTimeMs = now
            voice?.speak(appContext.getString(R.string.speed_alert_spoken, speedLimit))
        }

        val shouldReroute = !isOnRoute &&
            !cur.isRerouting &&
            (now - lastRerouteTimeMs) > REROUTE_COOLDOWN_MS

        val upcomingIncident = GeoMath.findUpcomingIncident(cur.incidents, route.points, snap.segmentIndex)

        _state.update {
            it.copy(
                currentLocation = point,
                snappedLocation = snappedPos,
                accuracyMeters = accuracyMeters,
                bearingDegrees = effectiveBearing,
                speedKmh = speedKmh,
                currentSpeedLimitKmh = speedLimit,
                isOverSpeedLimit = overLimit,
                traversedPointIndex = snap.segmentIndex,
                currentStepIndex = stepIdx,
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = remainingDist,
                remainingTimeSeconds = remainingSec,
                upcomingIncident = upcomingIncident,
                isRerouting = it.isRerouting || shouldReroute
            )
        }

        if (shouldReroute) {
            lastRerouteTimeMs = now
            if (!cur.voiceMuted) voice?.speak(appContext.getString(R.string.rerouting))
            previewRouteTo(route.destination, autoStart = true, waypoints = cur.waypoints)
        } else {
            announceTieredPromptIfNeeded()
            announceUpcomingIncidentIfNeeded()
        }
    }

    private fun announceUpcomingIncidentIfNeeded() {
        val st = _state.value
        if (st.voiceMuted || st.mode != NavMode.NAVIGATING) return
        val inc = st.upcomingIncident ?: return
        if (announcedIncidentIds.add(inc.id)) {
            voice?.speak(appContext.getString(R.string.incident_ahead_spoken, inc.description))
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
            val prompt = when (tier) {
                TIER_500_M -> appContext.getString(R.string.voice_in_meters_fmt, 500, step.instruction)
                TIER_150_M -> appContext.getString(R.string.voice_in_meters_fmt, 150, step.instruction)
                else -> step.instruction
            }
            voice?.speak(prompt)
        }
    }

    companion object {
        const val ARRIVAL_THRESHOLD_M = 35.0
        const val STEP_ADVANCE_THRESHOLD_M = 28.0
        const val OFF_ROUTE_THRESHOLD_M = 70.0
        const val REROUTE_COOLDOWN_MS = 12_000L
        const val SPEED_ALERT_TOLERANCE_KMH = 5
        const val SPEED_ALERT_COOLDOWN_MS = 25_000L
        const val MIN_BEARING_SPEED_KMH = 3
        const val INCIDENTS_REFRESH_MS = 90_000L

        private const val TIER_INITIAL = 1000
        private const val TIER_500_M = 500
        private const val TIER_150_M = 150
        private const val TIER_NOW_M = 45
    }
}
