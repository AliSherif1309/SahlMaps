package com.sahl.maps.data

data class GeoPoint(
    val lat: Double,
    val lon: Double
)

data class OpeningRange(
    val startMillis: Long,
    val endMillis: Long
)

enum class PlaceCategory {
    FAVORITES,
    WORK,
    FOOD,
    FAMILY,
    TRAVEL,
    SERVICES
}

data class PlaceResult(
    val id: String,
    val name: String,
    val address: String,
    val point: GeoPoint,
    val distanceMeters: Double? = null,
    val category: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val openingHours: List<OpeningRange> = emptyList(),
    val brand: String? = null,
    val customName: String? = null,
    val savedCategory: PlaceCategory = PlaceCategory.FAVORITES,
    val favoriteCategory: String = "",
    val note: String? = null,
    val visitCount: Int = 0,
    val lastVisitedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val googlePlaceId: String? = null,
    val needsCoordinatesLookup: Boolean = false,
    /** Distance ahead along the active route to the closest corridor point, when searched along route. */
    val alongRouteMeters: Int? = null,
    /** Estimated extra round-trip / road-aware detour distance in meters, when searched along route. */
    val detourMeters: Int? = null,
    /** Estimated extra detour time in seconds, when searched along route. */
    val detourSeconds: Int? = null
) {
    val displayTitle: String
        get() = customName?.takeIf { it.isNotBlank() } ?: name

    val effectiveFavoriteCategory: String
        get() = favoriteCategory.trim()
}

data class ParkedCar(
    val point: GeoPoint,
    val savedAtMillis: Long,
    val address: String = "",
    val note: String = ""
)

enum class IncidentKind {
    ACCIDENT,
    ROADWORK,
    CLOSURE,
    JAM,
    OTHER
}

data class TrafficIncident(
    val id: String,
    val kind: IncidentKind,
    val point: GeoPoint,
    val description: String,
    val delaySeconds: Int,
    val roadName: String = "",
    val bearingDeg: Float? = null
)

enum class ManeuverKind {
    STRAIGHT,
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    UTURN,
    ROUNDABOUT,
    EXIT_RIGHT,
    EXIT_LEFT,
    WAYPOINT,
    ARRIVE,
    DEPART
}

enum class HazardKind {
    ACCIDENT,
    TRAFFIC_JAM,
    POLICE,
    SPEED_CAMERA,
    HAZARD,
    ROADWORK
}

data class RoadReport(
    val id: String,
    val kind: HazardKind,
    val point: GeoPoint,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
    val confirmations: Int = 1,
    val roadName: String = "",
    val bearingDeg: Float? = null
)

enum class LaneArrow {
    STRAIGHT,
    LEFT,
    RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    UTURN
}

data class LaneHint(
    val directions: List<LaneArrow>,
    val recommended: Boolean
)

data class NavStep(
    val point: GeoPoint,
    val routeOffsetMeters: Int,
    val maneuver: ManeuverKind,
    val instruction: String,
    val street: String = "",
    val roundaboutExitNumber: Int? = null,
    val lanes: List<LaneHint> = emptyList(),
    /** Seconds from route start to this instruction, or -1 when unknown. */
    val routeOffsetSeconds: Int = -1,
    val roadNumbers: List<String> = emptyList(),
    val signpostText: String = "",
    val exitNumber: String = "",
    val arrivalSideHint: DestinationSide? = null,
    val adjacentExitsBefore: Int = 0,
    val adjacentExitsAfter: Int = 0
)

enum class CongestionLevel {
    CLEAR,
    MODERATE,
    SLOW,
    HEAVY
}

data class TrafficSection(
    val startPointIndex: Int,
    val endPointIndex: Int,
    val level: CongestionLevel,
    val delaySeconds: Int
)

data class SpeedLimitSection(
    val startPointIndex: Int,
    val endPointIndex: Int,
    val maxSpeedKmh: Int
)

data class RouteLeg(
    val distanceMeters: Int,
    val durationSeconds: Int,
    /** Inclusive index into [RoutePlan.points] where this leg ends (or -1 if unknown). */
    val endPointIndex: Int = -1
)

data class RoutePlan(
    val destination: PlaceResult,
    val points: List<GeoPoint>,
    val steps: List<NavStep>,
    val trafficSections: List<TrafficSection>,
    val lengthMeters: Int,
    val travelTimeSeconds: Int,
    val trafficDelaySeconds: Int,
    val speedLimitSections: List<SpeedLimitSection> = emptyList(),
    val waypoints: List<PlaceResult> = emptyList(),
    val legs: List<RouteLeg> = emptyList()
)

enum class NavMode {
    EXPLORE,
    PREVIEW,
    NAVIGATING,
    ARRIVED
}

enum class TravelMode {
    CAR,
    WALK,
    BICYCLE
}

data class FasterRouteSuggestion(
    val route: RoutePlan,
    val savedSeconds: Int,
    val summaryLabel: String
)

enum class DestinationSide {
    LEFT,
    RIGHT,
    AHEAD
}

data class TripSummary(
    val destinationName: String,
    val distanceMeters: Int,
    val elapsedSeconds: Int,
    val arrivedAtMillis: Long,
    val averageSpeedKmh: Int = 0,
    val maxSpeedKmh: Int = 0,
    val timeSavedSeconds: Int = 0
)

data class NavState(
    val mode: NavMode = NavMode.EXPLORE,
    val currentLocation: GeoPoint = GeoPoint(25.2854, 51.5310), // Doha default until GPS lock
    val snappedLocation: GeoPoint? = null,
    val accuracyMeters: Float = 15f,
    val bearingDegrees: Float = 0f,
    val hasValidBearing: Boolean = false,
    val hasLocationFix: Boolean = false,
    val speedKmh: Int = 0,
    val speedMps: Float = 0f,
    val lastFixElapsedNanos: Long = 0L,
    val currentSpeedLimitKmh: Int? = null,
    val isOverSpeedLimit: Boolean = false,
    val speedAlertLevel: com.sahl.maps.nav.SpeedAlertLevel = com.sahl.maps.nav.SpeedAlertLevel.NORMAL,
    val routeId: Long = 0L,
    val route: RoutePlan? = null,
    val alternatives: List<RoutePlan> = emptyList(),
    val selectedRouteIndex: Int = 0,
    val waypoints: List<PlaceResult> = emptyList(),
    val traversedPointIndex: Int = 0,
    val currentStepIndex: Int = 0,
    val distanceToNextStepMeters: Int = 0,
    val remainingDistanceMeters: Int = 0,
    val remainingTimeSeconds: Int = 0,
    val trafficDelaySeconds: Int = 0,
    val incidents: List<TrafficIncident> = emptyList(),
    val upcomingIncident: TrafficIncident? = null,
    val roadReports: List<RoadReport> = emptyList(),
    val upcomingReport: RoadReport? = null,
    val distanceToUpcomingReportMeters: Int? = null,
    val upcomingCamera: CameraPin? = null,
    val distanceToUpcomingCameraMeters: Int? = null,
    val fasterRoute: FasterRouteSuggestion? = null,
    val isSimulating: Boolean = false,
    val tripSummary: TripSummary? = null,
    val isRerouting: Boolean = false,
    val isCalculatingRoute: Boolean = false,
    val pendingDestination: PlaceResult? = null,
    val isOffRoute: Boolean = false,
    val voiceMuted: Boolean = false,
    val voiceMode: MapsPrefs.VoiceMode = MapsPrefs.VoiceMode.ALL,
    val showTraffic: Boolean = true,
    val travelMode: TravelMode = TravelMode.CAR,
    val destinationSide: DestinationSide = DestinationSide.AHEAD,
    val arrivalSideCue: String? = null,
    val intermediateRoundaboutAhead: Boolean = false,
    val routeTrafficSignals: List<GeoPoint> = emptyList(),
    val routeSpeedBumps: List<GeoPoint> = emptyList(),
    val upcomingSpeedBump: GeoPoint? = null,
    val distanceToUpcomingSpeedBumpMeters: Int? = null,
    val isInTunnelDeadReckoning: Boolean = false,
    val errorMessage: String? = null
) {
    val displayLocation: GeoPoint
        get() = snappedLocation ?: currentLocation

    val currentStep: NavStep?
        get() {
            val step = route?.steps?.getOrNull(currentStepIndex) ?: return null
            val cue = arrivalSideCue?.takeIf { it.isNotBlank() } ?: return step
            val isFinalStep = route.steps.isNotEmpty() && currentStepIndex >= route.steps.lastIndex
            if (!isFinalStep && step.maneuver != ManeuverKind.ARRIVE) return step
            val isArabic = cue.any { it in '\u0600'..'\u06FF' }
            val updated = com.sahl.maps.nav.VoiceGuidance.appendArrivalSideCue(step.instruction, cue, isArabic)
            return if (updated == step.instruction) step else step.copy(instruction = updated)
        }

    val nextStep: NavStep?
        get() = route?.steps?.getOrNull(currentStepIndex + 1)
}
