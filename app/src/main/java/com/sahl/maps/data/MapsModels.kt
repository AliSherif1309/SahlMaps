package com.sahl.maps.data

data class GeoPoint(
    val lat: Double,
    val lon: Double
)

data class PlaceResult(
    val id: String,
    val name: String,
    val address: String,
    val point: GeoPoint,
    val distanceMeters: Double? = null,
    val category: String? = null
)

data class ParkedCar(
    val point: GeoPoint,
    val savedAtMillis: Long,
    val address: String = ""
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
    val roadName: String = ""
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
    ARRIVE,
    DEPART
}

data class NavStep(
    val point: GeoPoint,
    val routeOffsetMeters: Int,
    val maneuver: ManeuverKind,
    val instruction: String,
    val street: String = "",
    val roundaboutExitNumber: Int? = null
)

enum class CongestionLevel {
    CLEAR,
    MODERATE,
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

data class RoutePlan(
    val destination: PlaceResult,
    val points: List<GeoPoint>,
    val steps: List<NavStep>,
    val trafficSections: List<TrafficSection>,
    val lengthMeters: Int,
    val travelTimeSeconds: Int,
    val trafficDelaySeconds: Int,
    val speedLimitSections: List<SpeedLimitSection> = emptyList(),
    val waypoints: List<PlaceResult> = emptyList()
)

enum class NavMode {
    EXPLORE,
    PREVIEW,
    NAVIGATING,
    ARRIVED
}

data class NavState(
    val mode: NavMode = NavMode.EXPLORE,
    val currentLocation: GeoPoint = GeoPoint(25.2854, 51.5310), // Doha default until GPS lock
    val snappedLocation: GeoPoint? = null,
    val accuracyMeters: Float = 15f,
    val bearingDegrees: Float = 0f,
    val speedKmh: Int = 0,
    val currentSpeedLimitKmh: Int? = null,
    val isOverSpeedLimit: Boolean = false,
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
    val isRerouting: Boolean = false,
    val voiceMuted: Boolean = false,
    val showTraffic: Boolean = true,
    val errorMessage: String? = null
) {
    val displayLocation: GeoPoint
        get() = snappedLocation ?: currentLocation

    val currentStep: NavStep?
        get() = route?.steps?.getOrNull(currentStepIndex)

    val nextStep: NavStep?
        get() = route?.steps?.getOrNull(currentStepIndex + 1)
}
