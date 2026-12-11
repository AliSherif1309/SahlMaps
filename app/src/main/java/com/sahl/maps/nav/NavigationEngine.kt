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
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared navigation state machine powering both Phone UI and Android Auto simultaneously.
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

    private val _state = MutableStateFlow(
        NavState(
            voiceMuted = !prefs.voiceEnabled,
            showTraffic = prefs.showTraffic
        )
    )
    val state: StateFlow<NavState> = _state.asStateFlow()

    private var lastAnnouncedStepIndex: Int = -1
    private var lastRerouteTimeMs: Long = 0L

    fun apiLanguageTag(): String {
        return if (Locale.getDefault().language.equals("ar", ignoreCase = true)) "ar-SA" else "en-US"
    }

    fun toggleTraffic(): Boolean {
        val next = !_state.value.showTraffic
        prefs.showTraffic = next
        _state.update { it.copy(showTraffic = next) }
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

    suspend fun searchPlaces(query: String): Result<List<PlaceResult>> {
        return client.search(query, _state.value.currentLocation, apiLanguageTag(), prefs.tomtomApiKey)
    }

    suspend fun searchCategory(category: String): Result<List<PlaceResult>> {
        return client.searchCategory(category, _state.value.currentLocation, apiLanguageTag(), prefs.tomtomApiKey)
    }

    fun previewRouteTo(destination: PlaceResult, autoStart: Boolean = false) {
        val key = prefs.tomtomApiKey
        if (key.isBlank()) {
            _state.update { it.copy(errorMessage = appContext.getString(R.string.missing_api_key)) }
            return
        }
        savedPlaces.addRecent(destination)
        scope.launch {
            val result = client.calculateRoute(
                origin = _state.value.currentLocation,
                destination = destination,
                language = apiLanguageTag(),
                apiKey = key
            )
            result.onSuccess { plan ->
                lastAnnouncedStepIndex = -1
                val firstStepIdx = if (plan.steps.size > 1 && plan.steps[0].maneuver == ManeuverKind.DEPART) 1 else 0
                val distToStep = plan.steps.getOrNull(firstStepIdx)?.let {
                    GeoMath.distanceMeters(_state.value.currentLocation, it.point).roundToInt()
                } ?: plan.lengthMeters

                _state.update {
                    it.copy(
                        mode = if (autoStart) NavMode.NAVIGATING else NavMode.PREVIEW,
                        route = plan,
                        currentStepIndex = firstStepIdx,
                        distanceToNextStepMeters = distToStep,
                        remainingDistanceMeters = plan.lengthMeters,
                        remainingTimeSeconds = plan.travelTimeSeconds,
                        trafficDelaySeconds = plan.trafficDelaySeconds,
                        isRerouting = false,
                        errorMessage = null
                    )
                }
                if (autoStart) {
                    NavigationService.start(appContext)
                    announceCurrentStepIfNeeded()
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

    fun startNavigation() {
        val route = _state.value.route ?: return
        lastAnnouncedStepIndex = -1
        _state.update {
            it.copy(
                mode = NavMode.NAVIGATING,
                remainingDistanceMeters = route.lengthMeters,
                remainingTimeSeconds = route.travelTimeSeconds,
                trafficDelaySeconds = route.trafficDelaySeconds,
                errorMessage = null
            )
        }
        NavigationService.start(appContext)
        announceCurrentStepIfNeeded()
    }

    fun stopNavigation() {
        NavigationService.stop(appContext)
        lastAnnouncedStepIndex = -1
        _state.update {
            it.copy(
                mode = NavMode.EXPLORE,
                route = null,
                currentStepIndex = 0,
                distanceToNextStepMeters = 0,
                remainingDistanceMeters = 0,
                remainingTimeSeconds = 0,
                trafficDelaySeconds = 0,
                isRerouting = false,
                errorMessage = null
            )
        }
    }

    fun onLocationUpdate(point: GeoPoint, bearingDeg: Float, speedMps: Float) {
        val speedKmh = max(0, (speedMps * 3.6f).roundToInt())
        val cur = _state.value

        if (cur.mode != NavMode.NAVIGATING || cur.route == null) {
            _state.update {
                it.copy(
                    currentLocation = point,
                    bearingDegrees = if (bearingDeg > 0f) bearingDeg else it.bearingDegrees,
                    speedKmh = speedKmh
                )
            }
            return
        }

        val route = cur.route
        val distToDest = GeoMath.distanceMeters(point, route.destination.point)
        if (distToDest <= ARRIVAL_THRESHOLD_M) {
            _state.update {
                it.copy(
                    mode = NavMode.ARRIVED,
                    currentLocation = point,
                    speedKmh = speedKmh,
                    distanceToNextStepMeters = 0,
                    remainingDistanceMeters = 0,
                    remainingTimeSeconds = 0
                )
            }
            if (!cur.voiceMuted) voice?.speak(appContext.getString(R.string.arrived))
            NavigationService.stop(appContext)
            return
        }

        // Advance step when close to the current maneuver waypoint
        var stepIdx = cur.currentStepIndex.coerceIn(0, max(0, route.steps.lastIndex))
        while (stepIdx < route.steps.lastIndex) {
            val stepDist = GeoMath.distanceMeters(point, route.steps[stepIdx].point)
            if (stepDist <= STEP_ADVANCE_THRESHOLD_M) {
                stepIdx++
            } else {
                break
            }
        }

        val activeStep = route.steps.getOrNull(stepIdx)
        val distToStep = activeStep?.let { GeoMath.distanceMeters(point, it.point).roundToInt() }
            ?: distToDest.roundToInt()

        val remainingDist = max(distToStep, distToDest.roundToInt())
        val ratio = if (route.lengthMeters > 0) (remainingDist.toDouble() / route.lengthMeters).coerceIn(0.0, 1.0) else 0.0
        val remainingSec = (route.travelTimeSeconds * ratio).roundToInt()

        // Off-route detection
        val offRouteDist = GeoMath.distanceToPolylineMeters(point, route.points)
        val now = System.currentTimeMillis()
        val shouldReroute = offRouteDist > OFF_ROUTE_THRESHOLD_M &&
            !cur.isRerouting &&
            (now - lastRerouteTimeMs) > REROUTE_COOLDOWN_MS

        _state.update {
            it.copy(
                currentLocation = point,
                bearingDegrees = if (bearingDeg > 0f) bearingDeg else it.bearingDegrees,
                speedKmh = speedKmh,
                currentStepIndex = stepIdx,
                distanceToNextStepMeters = distToStep,
                remainingDistanceMeters = remainingDist,
                remainingTimeSeconds = remainingSec,
                isRerouting = it.isRerouting || shouldReroute
            )
        }

        if (shouldReroute) {
            lastRerouteTimeMs = now
            if (!cur.voiceMuted) voice?.speak(appContext.getString(R.string.rerouting))
            previewRouteTo(route.destination, autoStart = true)
        } else {
            announceCurrentStepIfNeeded()
        }
    }

    private fun announceCurrentStepIfNeeded() {
        val st = _state.value
        if (st.voiceMuted || st.mode != NavMode.NAVIGATING) return
        val step = st.currentStep ?: return
        if (st.currentStepIndex != lastAnnouncedStepIndex) {
            lastAnnouncedStepIndex = st.currentStepIndex
            voice?.speak(step.instruction)
        }
    }

    companion object {
        const val ARRIVAL_THRESHOLD_M = 35.0
        const val STEP_ADVANCE_THRESHOLD_M = 30.0
        const val OFF_ROUTE_THRESHOLD_M = 70.0
        const val REROUTE_COOLDOWN_MS = 12_000L
    }
}
