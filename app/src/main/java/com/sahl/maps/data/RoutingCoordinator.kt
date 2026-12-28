package com.sahl.maps.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Coordinates routing between the user's selected routing engine (TomTom Routing default
 * or Google Routes API v2) with automatic safe fallback to TomTom so navigation never
 * breaks mid-drive.
 */
object RoutingCoordinator {

    enum class FallbackReason {
        MISSING_GOOGLE_KEY,
        GOOGLE_QUOTA,
        GOOGLE_LOCAL_CAP,
        GOOGLE_AUTH,
        GOOGLE_BAD_REQUEST,
        GOOGLE_UNAVAILABLE
    }

    data class RouteOutcome(
        val result: Result<List<RoutePlan>>,
        val usedEngine: MapsPrefs.RoutingEngine,
        val fallbackReason: FallbackReason? = null,
        val localCapCount: Int? = null,
        val localCapLimit: Int? = null
    )

    suspend fun calculateRoutes(
        requestedEngine: MapsPrefs.RoutingEngine,
        origin: GeoPoint,
        destination: PlaceResult,
        language: String,
        tomtomApiKey: String,
        googleApiKey: String,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        avoidUnpaved: Boolean = false,
        travelMode: TravelMode = TravelMode.CAR,
        maxAlternatives: Int = 2,
        waypoints: List<GeoPoint> = emptyList(),
        vehicleHeadingDeg: Int? = null,
        tomtomClient: TomTomClient = TomTomClient(),
        googleClient: GoogleRoutesClient = GoogleRoutesClient()
    ): RouteOutcome {
        return calculateRoutesWithProviders(
            requestedEngine = requestedEngine,
            googleApiKey = googleApiKey,
            tomtomApiKey = tomtomApiKey,
            googleCall = {
                googleClient.calculateRoutes(
                    origin = origin,
                    destination = destination,
                    language = language,
                    apiKey = googleApiKey,
                    avoidTolls = avoidTolls,
                    avoidHighways = avoidHighways,
                    avoidFerries = avoidFerries,
                    avoidUnpaved = avoidUnpaved,
                    travelMode = travelMode,
                    maxAlternatives = maxAlternatives,
                    waypoints = waypoints,
                    vehicleHeadingDeg = vehicleHeadingDeg
                )
            },
            tomtomCall = {
                tomtomClient.calculateRoutes(
                    origin = origin,
                    destination = destination,
                    language = language,
                    apiKey = tomtomApiKey,
                    avoidTolls = avoidTolls,
                    avoidHighways = avoidHighways,
                    avoidFerries = avoidFerries,
                    avoidUnpaved = avoidUnpaved,
                    travelMode = travelMode,
                    maxAlternatives = maxAlternatives,
                    waypoints = waypoints,
                    vehicleHeadingDeg = vehicleHeadingDeg
                )
            }
        )
    }

    private const val PROVIDER_COOLDOWN_MS = 15 * 60 * 1_000L
    @Volatile private var googleCooldownUntilMs: Long = 0L
    @Volatile private var tomtomCooldownUntilMs: Long = 0L

    internal fun resetCircuitBreakers() {
        googleCooldownUntilMs = 0L
        tomtomCooldownUntilMs = 0L
    }

    suspend fun calculateRoutesWithProviders(
        requestedEngine: MapsPrefs.RoutingEngine,
        googleApiKey: String,
        tomtomApiKey: String,
        googleCall: suspend () -> Result<List<RoutePlan>>,
        tomtomCall: suspend () -> Result<List<RoutePlan>>,
        nowMs: Long = System.currentTimeMillis()
    ): RouteOutcome {
        if (requestedEngine == MapsPrefs.RoutingEngine.GOOGLE_ROUTES) {
            if (googleApiKey.isBlank()) {
                val fallback = tomtomCall()
                return RouteOutcome(
                    result = fallback,
                    usedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
                    fallbackReason = FallbackReason.MISSING_GOOGLE_KEY
                )
            }
            if (nowMs < googleCooldownUntilMs && tomtomApiKey.isNotBlank()) {
                val fallback = tomtomCall()
                return RouteOutcome(
                    result = fallback,
                    usedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
                    fallbackReason = FallbackReason.GOOGLE_QUOTA
                )
            }
            val googleRes = googleCall()
            googleRes.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (googleRes.isSuccess) {
                googleCooldownUntilMs = 0L
                return RouteOutcome(
                    result = googleRes,
                    usedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                    fallbackReason = null
                )
            }
            val err = googleRes.exceptionOrNull()
            val localCapErr = err as? GoogleRoutesLocalCapException
            val reason = when (err) {
                is GoogleRoutesLocalCapException -> FallbackReason.GOOGLE_LOCAL_CAP
                is GoogleRoutesQuotaException -> {
                    googleCooldownUntilMs = nowMs + PROVIDER_COOLDOWN_MS
                    FallbackReason.GOOGLE_QUOTA
                }
                is GoogleRoutesAuthException -> {
                    googleCooldownUntilMs = nowMs + PROVIDER_COOLDOWN_MS
                    FallbackReason.GOOGLE_AUTH
                }
                is GoogleRoutesBadRequestException -> FallbackReason.GOOGLE_BAD_REQUEST
                else -> FallbackReason.GOOGLE_UNAVAILABLE
            }
            if (tomtomApiKey.isNotBlank()) {
                currentCoroutineContext().ensureActive()
                val fallback = tomtomCall()
                fallback.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                return RouteOutcome(
                    result = fallback,
                    usedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
                    fallbackReason = reason,
                    localCapCount = localCapErr?.dailyCount,
                    localCapLimit = localCapErr?.dailyCap
                )
            }
            return RouteOutcome(
                result = googleRes,
                usedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                fallbackReason = reason,
                localCapCount = localCapErr?.dailyCount,
                localCapLimit = localCapErr?.dailyCap
            )
        }
        if (nowMs < tomtomCooldownUntilMs && googleApiKey.isNotBlank() && nowMs >= googleCooldownUntilMs) {
            currentCoroutineContext().ensureActive()
            val gFallback = googleCall()
            gFallback.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (gFallback.isSuccess) {
                return RouteOutcome(
                    result = gFallback,
                    usedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                    fallbackReason = null
                )
            }
        }
        val tomtomRes = tomtomCall()
        tomtomRes.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        if (tomtomRes.isFailure) {
            val err = tomtomRes.exceptionOrNull()
            val msg = err?.message.orEmpty()
            val isQuotaOrAuth = err is TomTomQuotaException || err is TomTomAuthException ||
                msg.contains("429") || msg.contains("403")
            if (isQuotaOrAuth) {
                tomtomCooldownUntilMs = nowMs + PROVIDER_COOLDOWN_MS
            }
            if (googleApiKey.isNotBlank() && nowMs >= googleCooldownUntilMs) {
                currentCoroutineContext().ensureActive()
                val gFallback = googleCall()
                gFallback.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                if (gFallback.isSuccess) {
                    return RouteOutcome(
                        result = gFallback,
                        usedEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES,
                        fallbackReason = null
                    )
                }
            }
        } else {
            tomtomCooldownUntilMs = 0L
        }
        return RouteOutcome(
            result = tomtomRes,
            usedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
            fallbackReason = null
        )
    }
}
