package com.sahl.maps.data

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
                    travelMode = travelMode,
                    maxAlternatives = maxAlternatives,
                    waypoints = waypoints,
                    vehicleHeadingDeg = vehicleHeadingDeg
                )
            }
        )
    }

    suspend fun calculateRoutesWithProviders(
        requestedEngine: MapsPrefs.RoutingEngine,
        googleApiKey: String,
        tomtomApiKey: String,
        googleCall: suspend () -> Result<List<RoutePlan>>,
        tomtomCall: suspend () -> Result<List<RoutePlan>>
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
            val googleRes = googleCall()
            if (googleRes.isSuccess) {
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
                is GoogleRoutesQuotaException -> FallbackReason.GOOGLE_QUOTA
                is GoogleRoutesAuthException -> FallbackReason.GOOGLE_AUTH
                is GoogleRoutesBadRequestException -> FallbackReason.GOOGLE_BAD_REQUEST
                else -> FallbackReason.GOOGLE_UNAVAILABLE
            }
            if (tomtomApiKey.isNotBlank()) {
                val fallback = tomtomCall()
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
        return RouteOutcome(
            result = tomtomCall(),
            usedEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
            fallbackReason = null
        )
    }
}
