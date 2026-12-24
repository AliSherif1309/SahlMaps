package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import java.util.Locale
import java.util.UUID

/**
 * Pure-JVM Firestore sync codec and Last-Write-Wins (LWW) merge engine for SahlMaps.
 *
 * Shared, future web-ready schema under `users/{uid}/`:
 * - `users/{uid}/places/{id}`:
 *   `{ id, label, type (HOME|WORK|FAVORITE), name, address, lat, lng, placeId, visitCount, updatedAt, deleted }`
 * - `users/{uid}/recents/{id}`:
 *   `{ id, name, address, lat, lng, placeId, lastUsedAt, visitCount, updatedAt, deleted }`
 * - `users/{uid}/cameras/{id}`:
 *   `{ id, type, lat, lng, bearing, speedLimit, monitorsBeltPhone, note, updatedAt, deleted }`
 * - `users/{uid}/preferences/map`:
 *   Non-sensitive UI/map preferences only (`darkMapContrast`, `cameraIconScale`, `searchProvider`,
 *   etc. + `updatedAt`). Never serializes API keys, tokens, or secrets.
 */
object CloudSyncEngine {
    const val COLLECTION_USERS = "users"
    const val COLLECTION_PLACES = "places"
    const val COLLECTION_RECENTS = "recents"
    const val COLLECTION_CAMERAS = "cameras"
    const val COLLECTION_PREFERENCES = "preferences"
    const val DOC_HOME = "home"
    const val DOC_WORK = "work"
    const val DOC_MAP_PREFERENCES = "map"

    private const val MAX_FAVORITES = 500
    private const val MAX_RECENTS = 20

    private val SAFE_DOC_ID_RE = Regex("""^[A-Za-z0-9._:@,\-]{1,120}$""")
    private val SPEED_NUM_RE = Regex("""\b(\d{2,3})\b""")
    private val SENSITIVE_KEY_TOKENS = listOf("apikey", "api_key", "secret", "token", "password", "credential", "tomtom_api", "google_places_api")

    val SYNCABLE_PREF_KEYS: Set<String> = setOf(
        "darkMapContrast",
        "cameraIconScale",
        "searchProvider",
        "mapThemeMode",
        "labelLanguage",
        "puckSizeScale",
        "vehiclePuckStyle",
        "showTraffic",
        "showTrafficIncidents",
        "showSpeedCameras",
        "voiceEnabled",
        "prayerEtaEnabled",
        "speedAlertsEnabled",
        "avoidTolls",
        "avoidHighways",
        "avoidFerries",
        "alwaysDarkOnCar",
        "autoSaveParkingOnCarDisconnect",
        "mapBaseEngine",
        "routingEngine",
        "updatedAt",
    )

    enum class PlaceType {
        HOME,
        WORK,
        FAVORITE,
    }

    data class RemotePlace(
        val id: String,
        val type: PlaceType,
        val label: String = "",
        val name: String = "",
        val address: String = "",
        val lat: Double = Double.NaN,
        val lng: Double = Double.NaN,
        val placeId: String = "",
        val visitCount: Int = 0,
        val updatedAt: Long = 0L,
        val deleted: Boolean = false,
        // Optional Android-preserving fields
        val customName: String? = null,
        val savedCategory: PlaceCategory = PlaceCategory.FAVORITES,
        val favoriteCategory: String = "",
        val note: String? = null,
        val category: String? = null,
        val phone: String? = null,
        val website: String? = null,
        val brand: String? = null,
        val lastVisitedAt: Long = 0L,
    )

    data class RemoteRecent(
        val id: String,
        val name: String = "",
        val address: String = "",
        val lat: Double = Double.NaN,
        val lng: Double = Double.NaN,
        val placeId: String = "",
        val lastUsedAt: Long = 0L,
        val visitCount: Int = 0,
        val updatedAt: Long = 0L,
        val deleted: Boolean = false,
        // Optional Android-preserving fields
        val customName: String? = null,
        val savedCategory: PlaceCategory = PlaceCategory.FAVORITES,
        val favoriteCategory: String = "",
        val note: String? = null,
        val category: String? = null,
    )

    data class RemoteCamera(
        val id: String,
        val type: CameraType = CameraType.SPEED,
        val lat: Double = Double.NaN,
        val lng: Double = Double.NaN,
        val bearing: Float? = null,
        val speedLimit: Int? = null,
        val monitorsBeltPhone: Boolean = false,
        val note: String = "",
        val updatedAt: Long = 0L,
        val deleted: Boolean = false,
        val createdAtMs: Long = 0L,
    )

    data class SyncedMapPreferences(
        val darkMapContrast: MapsPrefs.DarkMapContrast = MapsPrefs.DarkMapContrast.BALANCED,
        val cameraIconScale: Float = MapsPrefs.DEFAULT_CAMERA_ICON_SCALE,
        val searchProvider: MapsPrefs.SearchProvider = MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK,
        val mapThemeMode: MapsPrefs.MapThemeMode = MapsPrefs.MapThemeMode.AUTO,
        val labelLanguage: MapsPrefs.LabelLanguage = MapsPrefs.LabelLanguage.AUTO,
        val puckSizeScale: Float = MapsPrefs.DEFAULT_PUCK_SIZE_SCALE,
        val vehiclePuckStyle: VehiclePuckStyle = VehiclePuckStyle.OEM_WHITE_ARROW,
        val showTraffic: Boolean = true,
        val showTrafficIncidents: Boolean = true,
        val showSpeedCameras: Boolean = true,
        val voiceEnabled: Boolean = true,
        val prayerEtaEnabled: Boolean = true,
        val speedAlertsEnabled: Boolean = true,
        val avoidTolls: Boolean = false,
        val avoidHighways: Boolean = false,
        val avoidFerries: Boolean = false,
        val alwaysDarkOnCar: Boolean = true,
        val autoSaveParkingOnCarDisconnect: Boolean = true,
        val mapBaseEngine: MapsPrefs.MapBaseEngine = MapsPrefs.MapBaseEngine.OPEN_FREE_MAP,
        val routingEngine: MapsPrefs.RoutingEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING,
        val updatedAt: Long = 0L,
    )

    data class LocalSnapshot(
        val home: PlaceResult? = null,
        val work: PlaceResult? = null,
        val favorites: List<PlaceResult> = emptyList(),
        val recents: List<PlaceResult> = emptyList(),
        val placeTombstones: Map<String, Long> = emptyMap(),
        val recentTombstones: Map<String, Long> = emptyMap(),
        val customCameras: List<CameraPin> = emptyList(),
        val cameraTombstones: Map<String, Long> = emptyMap(),
        val preferences: SyncedMapPreferences? = null,
    )

    data class RemoteSnapshot(
        val places: List<RemotePlace> = emptyList(),
        val recents: List<RemoteRecent> = emptyList(),
        val cameras: List<RemoteCamera> = emptyList(),
        val preferences: SyncedMapPreferences? = null,
    )

    data class MergePlan(
        val home: PlaceResult? = null,
        val work: PlaceResult? = null,
        val favorites: List<PlaceResult> = emptyList(),
        val recents: List<PlaceResult> = emptyList(),
        val placeTombstones: Map<String, Long> = emptyMap(),
        val recentTombstones: Map<String, Long> = emptyMap(),
        val customCameras: List<CameraPin> = emptyList(),
        val cameraTombstones: Map<String, Long> = emptyMap(),
        val preferences: SyncedMapPreferences? = null,
        val placesChangedLocally: Boolean = false,
        val camerasChangedLocally: Boolean = false,
        val preferencesChangedLocally: Boolean = false,
        val placesToPush: List<Pair<String, Map<String, Any?>>> = emptyList(),
        val recentsToPush: List<Pair<String, Map<String, Any?>>> = emptyList(),
        val camerasToPush: List<Pair<String, Map<String, Any?>>> = emptyList(),
        val preferencesToPush: Map<String, Any?>? = null,
    ) {
        val hasLocalChanges: Boolean
            get() = placesChangedLocally || camerasChangedLocally || preferencesChangedLocally
        val hasRemotePushes: Boolean
            get() = placesToPush.isNotEmpty() || recentsToPush.isNotEmpty() ||
                camerasToPush.isNotEmpty() || preferencesToPush != null
    }

    // ------------------------------------------------------------------ Doc IDs & helpers

    fun sanitizeDocId(rawId: String, prefix: String, fallbackSeed: String, reserved: Set<String> = emptySet()): String {
        val trimmed = rawId.trim()
        if (trimmed.isNotEmpty() &&
            trimmed != "." &&
            trimmed != ".." &&
            SAFE_DOC_ID_RE.matches(trimmed)
        ) {
            return if (trimmed.lowercase(Locale.ROOT) in reserved) "${prefix}_$trimmed" else trimmed
        }
        val seed = "$prefix:$trimmed:$fallbackSeed"
        return "${prefix}_${UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8))}"
    }

    fun favoriteDocId(place: PlaceResult): String {
        val seed = "${place.name.trim().lowercase(Locale.ROOT)}:${"%.5f".format(Locale.US, place.point.lat)},${"%.5f".format(Locale.US, place.point.lon)}"
        return sanitizeDocId(place.id, "fav", seed, reserved = setOf(DOC_HOME, DOC_WORK))
    }

    fun recentDocId(place: PlaceResult): String {
        val seed = "${place.name.trim().lowercase(Locale.ROOT)}:${"%.5f".format(Locale.US, place.point.lat)},${"%.5f".format(Locale.US, place.point.lon)}"
        return sanitizeDocId(place.id, "rec", seed)
    }

    fun cameraDocId(pin: CameraPin): String {
        val seed = "${pin.type.name}:${"%.5f".format(Locale.US, pin.lat)},${"%.5f".format(Locale.US, pin.lon)}"
        return sanitizeDocId(pin.id, "cam", seed)
    }

    fun effectivePlaceUpdatedAt(place: PlaceResult): Long =
        maxOf(place.updatedAt, place.lastVisitedAt).coerceAtLeast(0L)

    fun effectiveCameraUpdatedAt(pin: CameraPin): Long =
        maxOf(pin.updatedAtMs, pin.createdAtMs).coerceAtLeast(0L)

    fun extractSpeedLimitKmh(label: String?): Int? {
        if (label.isNullOrBlank()) return null
        if (label.contains('-') || label.contains('–')) return null
        val match = SPEED_NUM_RE.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return null
        return match.takeIf { it in 20..160 }
    }

    private fun isValidLatLng(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)

    private fun parseEpochMs(raw: Any?): Long = when (raw) {
        null -> 0L
        is Number -> raw.toLong().coerceAtLeast(0L)
        is String -> raw.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        else -> 0L
    }

    private fun parseDouble(raw: Any?): Double = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }

    private fun parseInt(raw: Any?): Int? = when (raw) {
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }

    private fun parseBool(raw: Any?, default: Boolean): Boolean = when (raw) {
        is Boolean -> raw
        is Number -> raw.toInt() != 0
        is String -> when (raw.trim().lowercase(Locale.ROOT)) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> default
        }
        else -> default
    }

    private fun isSensitiveKey(key: String): Boolean {
        val lower = key.lowercase(Locale.ROOT)
        return SENSITIVE_KEY_TOKENS.any { lower.contains(it) }
    }

    /**
     * Strips any unknown or sensitive keys (API keys, secrets, tokens) from a preferences map
     * so private credentials can never be serialized to Firestore.
     */
    fun filterNonSensitivePreferenceMap(raw: Map<String, Any?>): Map<String, Any?> {
        val clean = linkedMapOf<String, Any?>()
        for ((key, value) in raw) {
            if (isSensitiveKey(key)) continue
            if (key !in SYNCABLE_PREF_KEYS) continue
            clean[key] = value
        }
        return clean
    }

    // ------------------------------------------------------------------ Local -> Firestore maps

    fun placeToFirestoreMap(docId: String, type: PlaceType, place: PlaceResult): Map<String, Any?> {
        val updated = effectivePlaceUpdatedAt(place).coerceAtLeast(1L)
        return linkedMapOf(
            "id" to docId,
            "label" to place.displayTitle,
            "type" to type.name,
            "name" to place.name,
            "address" to place.address,
            "lat" to place.point.lat,
            "lng" to place.point.lon,
            "placeId" to place.id,
            "visitCount" to place.visitCount.coerceAtLeast(0),
            "updatedAt" to updated,
            "deleted" to false,
            // Optional Android-preserving fields
            "customName" to place.customName,
            "savedCategory" to place.savedCategory.name,
            "favoriteCategory" to place.effectiveFavoriteCategory,
            "note" to place.note,
            "category" to place.effectiveFavoriteCategory.ifBlank { place.category.orEmpty() },
            "poiCategory" to place.category,
            "phone" to place.phone,
            "website" to place.website,
            "brand" to place.brand,
            "lastVisitedAt" to place.lastVisitedAt.coerceAtLeast(0L),
        )
    }

    fun placeTombstoneToFirestoreMap(docId: String, type: PlaceType, deletedAtMs: Long): Map<String, Any?> =
        linkedMapOf(
            "id" to docId,
            "type" to type.name,
            "updatedAt" to deletedAtMs.coerceAtLeast(1L),
            "deleted" to true,
        )

    fun recentToFirestoreMap(docId: String, place: PlaceResult): Map<String, Any?> {
        val lastUsed = maxOf(place.lastVisitedAt, place.updatedAt).coerceAtLeast(0L)
        val updated = effectivePlaceUpdatedAt(place).coerceAtLeast(1L)
        return linkedMapOf(
            "id" to docId,
            "name" to place.name,
            "address" to place.address,
            "lat" to place.point.lat,
            "lng" to place.point.lon,
            "placeId" to place.id,
            "lastUsedAt" to lastUsed,
            "visitCount" to place.visitCount.coerceAtLeast(0),
            "updatedAt" to updated,
            "deleted" to false,
            // Optional Android-preserving fields
            "customName" to place.customName,
            "savedCategory" to place.savedCategory.name,
            "favoriteCategory" to place.effectiveFavoriteCategory,
            "note" to place.note,
            "category" to place.category,
        )
    }

    fun recentTombstoneToFirestoreMap(docId: String, deletedAtMs: Long): Map<String, Any?> =
        linkedMapOf(
            "id" to docId,
            "updatedAt" to deletedAtMs.coerceAtLeast(1L),
            "deleted" to true,
        )

    fun cameraToFirestoreMap(docId: String, pin: CameraPin): Map<String, Any?> {
        val updated = effectiveCameraUpdatedAt(pin).coerceAtLeast(1L)
        val isSpeedType = pin.type == CameraType.SPEED || pin.type == CameraType.AVERAGE_SPEED
        val speedLimit = if (isSpeedType) {
            com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(pin.speedLimitKmh, pin.lat, pin.lon)
                ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(
                    extractSpeedLimitKmh(pin.label), pin.lat, pin.lon
                )
        } else null
        val monitorsBeltPhone = pin.monitorsBeltPhone || pin.type == CameraType.SEATBELT_PHONE
        return linkedMapOf(
            "id" to docId,
            "type" to pin.type.name,
            "lat" to pin.lat,
            "lng" to pin.lon,
            "bearing" to pin.bearingDeg?.takeIf { it.isFinite() }?.toDouble(),
            "speedLimit" to speedLimit,
            "monitorsBeltPhone" to monitorsBeltPhone,
            "note" to pin.label,
            "updatedAt" to updated,
            "deleted" to false,
            "createdAtMs" to pin.createdAtMs.coerceAtLeast(0L),
        )
    }

    fun cameraTombstoneToFirestoreMap(docId: String, deletedAtMs: Long): Map<String, Any?> =
        linkedMapOf(
            "id" to docId,
            "updatedAt" to deletedAtMs.coerceAtLeast(1L),
            "deleted" to true,
        )

    fun preferencesToFirestoreMap(prefs: SyncedMapPreferences): Map<String, Any?> {
        val raw = linkedMapOf<String, Any?>(
            "darkMapContrast" to prefs.darkMapContrast.name,
            "cameraIconScale" to MapsPrefs.clampCameraIconScale(prefs.cameraIconScale).toDouble(),
            "searchProvider" to prefs.searchProvider.name,
            "mapThemeMode" to prefs.mapThemeMode.name,
            "labelLanguage" to prefs.labelLanguage.name,
            "puckSizeScale" to MapsPrefs.clampPuckSizeScale(prefs.puckSizeScale).toDouble(),
            "vehiclePuckStyle" to prefs.vehiclePuckStyle.name,
            "showTraffic" to prefs.showTraffic,
            "showTrafficIncidents" to prefs.showTrafficIncidents,
            "showSpeedCameras" to prefs.showSpeedCameras,
            "voiceEnabled" to prefs.voiceEnabled,
            "prayerEtaEnabled" to prefs.prayerEtaEnabled,
            "speedAlertsEnabled" to prefs.speedAlertsEnabled,
            "avoidTolls" to prefs.avoidTolls,
            "avoidHighways" to prefs.avoidHighways,
            "avoidFerries" to prefs.avoidFerries,
            "alwaysDarkOnCar" to prefs.alwaysDarkOnCar,
            "autoSaveParkingOnCarDisconnect" to prefs.autoSaveParkingOnCarDisconnect,
            "mapBaseEngine" to prefs.mapBaseEngine.name,
            "routingEngine" to prefs.routingEngine.name,
            "updatedAt" to prefs.updatedAt.coerceAtLeast(1L),
        )
        return filterNonSensitivePreferenceMap(raw)
    }

    // ------------------------------------------------------------------ Firestore maps -> remote models

    fun parseRemotePlace(docId: String, data: Map<String, Any?>): RemotePlace? {
        val rawId = (data["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: docId.trim()
        if (rawId.isEmpty()) return null
        val deleted = parseBool(data["deleted"], false)
        val rawType = (data["type"] as? String)?.trim()?.uppercase(Locale.ROOT)
        val type = when {
            rawType == PlaceType.HOME.name || docId.equals(DOC_HOME, ignoreCase = true) -> PlaceType.HOME
            rawType == PlaceType.WORK.name || docId.equals(DOC_WORK, ignoreCase = true) -> PlaceType.WORK
            else -> PlaceType.FAVORITE
        }
        val canonicalId = when (type) {
            PlaceType.HOME -> DOC_HOME
            PlaceType.WORK -> DOC_WORK
            PlaceType.FAVORITE -> sanitizeDocId(rawId, "fav", docId, reserved = setOf(DOC_HOME, DOC_WORK))
        }
        val updatedAt = maxOf(parseEpochMs(data["updatedAt"]), parseEpochMs(data["deletedAt"]))
        if (deleted) {
            return RemotePlace(
                id = canonicalId,
                type = type,
                updatedAt = updatedAt,
                deleted = true,
            )
        }
        val lat = parseDouble(data["lat"])
        val lng = parseDouble(data["lng"] ?: data["lon"])
        val name = (data["name"] as? String)?.trim().orEmpty()
        val label = (data["label"] as? String)?.trim().orEmpty()
        val resolvedName = name.ifBlank { label }
        if (!isValidLatLng(lat, lng) || resolvedName.isBlank()) return null

        val explicitCustom = (data["customName"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val customName = explicitCustom ?: label.takeIf { it.isNotBlank() && it != resolvedName }
        val rawSavedCat = (data["savedCategory"] as? String)?.trim().orEmpty()
        val savedCategory = PlaceCategory.entries.firstOrNull { it.name == rawSavedCat }
            ?: if (type == PlaceType.WORK) PlaceCategory.WORK else PlaceCategory.FAVORITES
        val hasExplicitFavCat = data.containsKey("favoriteCategory")
        val favoriteCategory = (data["favoriteCategory"] as? String)?.trim().orEmpty()
        val poiCategory = (data["poiCategory"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (hasExplicitFavCat) {
                (data["category"] as? String)?.trim()?.takeIf { it.isNotEmpty() && it != favoriteCategory }
            } else {
                (data["category"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }
        val placeId = (data["placeId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: canonicalId
        return RemotePlace(
            id = canonicalId,
            type = type,
            label = label.ifBlank { resolvedName },
            name = resolvedName,
            address = (data["address"] as? String)?.trim().orEmpty(),
            lat = lat,
            lng = lng,
            placeId = placeId,
            visitCount = (parseInt(data["visitCount"]) ?: 0).coerceAtLeast(0),
            updatedAt = updatedAt,
            deleted = false,
            customName = customName,
            savedCategory = savedCategory,
            favoriteCategory = favoriteCategory,
            note = (data["note"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            category = poiCategory,
            phone = (data["phone"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            website = (data["website"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            brand = (data["brand"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            lastVisitedAt = parseEpochMs(data["lastVisitedAt"]),
        )
    }

    fun parseRemoteRecent(docId: String, data: Map<String, Any?>): RemoteRecent? {
        val rawId = (data["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: docId.trim()
        if (rawId.isEmpty() || rawId == "parked_car") return null
        val canonicalId = sanitizeDocId(rawId, "rec", docId)
        val deleted = parseBool(data["deleted"], false)
        val updatedAt = maxOf(parseEpochMs(data["updatedAt"]), parseEpochMs(data["deletedAt"]))
        if (deleted) {
            return RemoteRecent(
                id = canonicalId,
                updatedAt = updatedAt,
                deleted = true,
            )
        }
        val lat = parseDouble(data["lat"])
        val lng = parseDouble(data["lng"] ?: data["lon"])
        val name = (data["name"] as? String)?.trim().orEmpty()
        if (!isValidLatLng(lat, lng) || name.isBlank()) return null

        val lastUsedAt = maxOf(parseEpochMs(data["lastUsedAt"]), parseEpochMs(data["lastVisitedAt"]))
        val rawSavedCat = (data["savedCategory"] as? String)?.trim().orEmpty()
        val savedCategory = PlaceCategory.entries.firstOrNull { it.name == rawSavedCat }
            ?: PlaceCategory.FAVORITES
        val placeId = (data["placeId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: canonicalId
        return RemoteRecent(
            id = canonicalId,
            name = name,
            address = (data["address"] as? String)?.trim().orEmpty(),
            lat = lat,
            lng = lng,
            placeId = placeId,
            lastUsedAt = if (lastUsedAt > 0L) lastUsedAt else updatedAt,
            visitCount = (parseInt(data["visitCount"]) ?: 1).coerceAtLeast(0),
            updatedAt = maxOf(updatedAt, lastUsedAt),
            deleted = false,
            customName = (data["customName"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            savedCategory = savedCategory,
            favoriteCategory = (data["favoriteCategory"] as? String)?.trim().orEmpty(),
            note = (data["note"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            category = (data["category"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    fun parseRemoteCamera(docId: String, data: Map<String, Any?>): RemoteCamera? {
        val rawId = (data["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: docId.trim()
        if (rawId.isEmpty()) return null
        val canonicalId = sanitizeDocId(rawId, "cam", docId)
        val deleted = parseBool(data["deleted"], false)
        val updatedAt = maxOf(parseEpochMs(data["updatedAt"]), parseEpochMs(data["deletedAt"]))
        if (deleted) {
            return RemoteCamera(
                id = canonicalId,
                updatedAt = updatedAt,
                deleted = true,
            )
        }
        val lat = parseDouble(data["lat"])
        val lng = parseDouble(data["lng"] ?: data["lon"])
        if (!isValidLatLng(lat, lng)) return null
        val typeName = (data["type"] as? String)?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val type = runCatching { CameraType.valueOf(typeName) }.getOrDefault(CameraType.SPEED)
        val bearingRaw = parseDouble(data["bearing"] ?: data["bearingDeg"])
        val bearing = if (bearingRaw.isFinite()) {
            (((bearingRaw.toFloat() % 360f) + 360f) % 360f)
        } else null
        val note = ((data["note"] ?: data["label"]) as? String)?.trim().orEmpty()
        val isSpeedType = type == CameraType.SPEED || type == CameraType.AVERAGE_SPEED
        val speedLimit = if (isSpeedType) {
            com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(parseInt(data["speedLimit"]), lat, lng)
                ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(
                    extractSpeedLimitKmh(note), lat, lng
                )
        } else null
        val monitorsBeltPhone = parseBool(data["monitorsBeltPhone"], type == CameraType.SEATBELT_PHONE)
        val createdAtMs = parseEpochMs(data["createdAtMs"]).takeIf { it > 0L } ?: updatedAt
        return RemoteCamera(
            id = canonicalId,
            type = type,
            lat = lat,
            lng = lng,
            bearing = bearing,
            speedLimit = speedLimit,
            monitorsBeltPhone = monitorsBeltPhone,
            note = note,
            updatedAt = updatedAt,
            deleted = false,
            createdAtMs = createdAtMs,
        )
    }

    fun parseRemotePreferences(
        data: Map<String, Any?>,
        base: SyncedMapPreferences = SyncedMapPreferences(),
    ): SyncedMapPreferences? {
        val clean = filterNonSensitivePreferenceMap(data)
        if (clean.isEmpty()) return null
        val updatedAt = parseEpochMs(clean["updatedAt"])
        val darkMapContrast = (clean["darkMapContrast"] as? String)?.let { raw ->
            runCatching { MapsPrefs.DarkMapContrast.valueOf(raw) }.getOrNull()
        } ?: base.darkMapContrast
        val cameraIconScale = parseDouble(clean["cameraIconScale"])
            .takeIf { it.isFinite() }
            ?.let { MapsPrefs.clampCameraIconScale(it.toFloat()) }
            ?: base.cameraIconScale
        val searchProvider = (clean["searchProvider"] as? String)?.let { raw ->
            runCatching { MapsPrefs.SearchProvider.valueOf(raw) }.getOrNull()
        } ?: base.searchProvider
        val mapThemeMode = (clean["mapThemeMode"] as? String)?.let { raw ->
            runCatching { MapsPrefs.MapThemeMode.valueOf(raw) }.getOrNull()
        } ?: base.mapThemeMode
        val labelLanguage = (clean["labelLanguage"] as? String)?.let { raw ->
            runCatching { MapsPrefs.LabelLanguage.valueOf(raw) }.getOrNull()
        } ?: base.labelLanguage
        val puckSizeScale = parseDouble(clean["puckSizeScale"])
            .takeIf { it.isFinite() }
            ?.let { MapsPrefs.clampPuckSizeScale(it.toFloat()) }
            ?: base.puckSizeScale
        val vehiclePuckStyle = (clean["vehiclePuckStyle"] as? String)?.let { raw ->
            VehiclePuckStyle.fromStorage(raw)
        } ?: base.vehiclePuckStyle
        val mapBaseEngine = (clean["mapBaseEngine"] as? String)?.let { raw ->
            runCatching { MapsPrefs.MapBaseEngine.valueOf(raw) }.getOrNull()
        } ?: base.mapBaseEngine
        val routingEngine = (clean["routingEngine"] as? String)?.let { raw ->
            runCatching { MapsPrefs.RoutingEngine.valueOf(raw) }.getOrNull()
        } ?: base.routingEngine

        return SyncedMapPreferences(
            darkMapContrast = darkMapContrast,
            cameraIconScale = cameraIconScale,
            searchProvider = searchProvider,
            mapThemeMode = mapThemeMode,
            labelLanguage = labelLanguage,
            puckSizeScale = puckSizeScale,
            vehiclePuckStyle = vehiclePuckStyle,
            showTraffic = parseBool(clean["showTraffic"], base.showTraffic),
            showTrafficIncidents = parseBool(clean["showTrafficIncidents"], base.showTrafficIncidents),
            showSpeedCameras = parseBool(clean["showSpeedCameras"], base.showSpeedCameras),
            voiceEnabled = parseBool(clean["voiceEnabled"], base.voiceEnabled),
            prayerEtaEnabled = parseBool(clean["prayerEtaEnabled"], base.prayerEtaEnabled),
            speedAlertsEnabled = parseBool(clean["speedAlertsEnabled"], base.speedAlertsEnabled),
            avoidTolls = parseBool(clean["avoidTolls"], base.avoidTolls),
            avoidHighways = parseBool(clean["avoidHighways"], base.avoidHighways),
            avoidFerries = parseBool(clean["avoidFerries"], base.avoidFerries),
            alwaysDarkOnCar = parseBool(clean["alwaysDarkOnCar"], base.alwaysDarkOnCar),
            autoSaveParkingOnCarDisconnect = parseBool(
                clean["autoSaveParkingOnCarDisconnect"],
                base.autoSaveParkingOnCarDisconnect,
            ),
            mapBaseEngine = mapBaseEngine,
            routingEngine = routingEngine,
            updatedAt = updatedAt,
        )
    }

    // ------------------------------------------------------------------ LWW merge

    private enum class Winner { LOCAL, REMOTE, EQUAL }

    private fun resolveLww(
        localUpdatedAt: Long,
        localDeleted: Boolean,
        remoteUpdatedAt: Long,
        remoteDeleted: Boolean,
    ): Winner {
        if (remoteUpdatedAt > localUpdatedAt) return Winner.REMOTE
        if (localUpdatedAt > remoteUpdatedAt) return Winner.LOCAL
        if (remoteDeleted && !localDeleted) return Winner.REMOTE
        if (localDeleted && !remoteDeleted) return Winner.LOCAL
        return Winner.EQUAL
    }

    private fun toLocalPlace(remote: RemotePlace, existing: PlaceResult?): PlaceResult {
        val resolvedCustomName = remote.customName?.trim()?.takeIf { it.isNotEmpty() }
            ?: remote.label.trim().takeIf { it.isNotEmpty() && it != remote.name }
        return PlaceResult(
            id = remote.placeId.ifBlank { existing?.id ?: remote.id },
            name = remote.name,
            address = remote.address,
            point = GeoPoint(remote.lat, remote.lng),
            category = remote.category ?: existing?.category,
            phone = remote.phone ?: existing?.phone,
            website = remote.website ?: existing?.website,
            brand = remote.brand ?: existing?.brand,
            customName = resolvedCustomName,
            savedCategory = remote.savedCategory,
            favoriteCategory = remote.favoriteCategory,
            note = remote.note,
            visitCount = maxOf(remote.visitCount, existing?.visitCount ?: 0),
            lastVisitedAt = maxOf(remote.lastVisitedAt, existing?.lastVisitedAt ?: 0L),
            updatedAt = remote.updatedAt,
        )
    }

    private fun toLocalRecent(remote: RemoteRecent, existing: PlaceResult?): PlaceResult = PlaceResult(
        id = remote.placeId.ifBlank { existing?.id ?: remote.id },
        name = remote.name,
        address = remote.address,
        point = GeoPoint(remote.lat, remote.lng),
        category = remote.category ?: existing?.category,
        phone = existing?.phone,
        website = existing?.website,
        brand = existing?.brand,
        customName = remote.customName ?: existing?.customName,
        savedCategory = remote.savedCategory,
        favoriteCategory = remote.favoriteCategory.ifBlank { existing?.favoriteCategory.orEmpty() },
        note = remote.note ?: existing?.note,
        visitCount = maxOf(remote.visitCount, existing?.visitCount ?: 0),
        lastVisitedAt = maxOf(remote.lastUsedAt, existing?.lastVisitedAt ?: 0L),
        updatedAt = remote.updatedAt,
    )

    private fun toLocalCamera(remote: RemoteCamera, existing: CameraPin?): CameraPin {
        val label = remote.note.ifBlank {
            remote.speedLimit?.let { "$it km/h" } ?: ""
        }
        return CameraPin(
            id = remote.id,
            type = remote.type,
            lat = remote.lat,
            lon = remote.lng,
            bearingDeg = remote.bearing,
            isCustom = true,
            label = label,
            createdAtMs = remote.createdAtMs.takeIf { it > 0L } ?: existing?.createdAtMs ?: remote.updatedAt,
            updatedAtMs = remote.updatedAt,
            speedLimitKmh = remote.speedLimit,
            monitorsBeltPhone = remote.monitorsBeltPhone || remote.type == CameraType.SEATBELT_PHONE,
        )
    }

    private fun samePlaceApprox(a: PlaceResult, b: PlaceResult): Boolean {
        if (a.id == b.id && a.id.isNotBlank()) return true
        val normA = a.name.trim().lowercase(Locale.ROOT)
        val normB = b.name.trim().lowercase(Locale.ROOT)
        return normA.isNotEmpty() && normA == normB && GeoMath.distanceMeters(a.point, b.point) <= 35.0
    }

    /**
     * Merges local state with remote Firestore documents using Last-Write-Wins (`updatedAt`).
     *
     * @param pushAllLocal When `true` (initial sign-in / manual full sync), every local-only active
     *   record and every local-winning conflict is queued for push to Firestore. When `false`
     *   (incremental real-time snapshot update), only remote-winning changes are applied locally
     *   and local-only records not present in the incremental batch are preserved untouched.
     */
    fun merge(
        local: LocalSnapshot,
        remote: RemoteSnapshot,
        pushAllLocal: Boolean = true,
    ): MergePlan {
        val placesToPush = mutableListOf<Pair<String, Map<String, Any?>>>()
        val recentsToPush = mutableListOf<Pair<String, Map<String, Any?>>>()
        val camerasToPush = mutableListOf<Pair<String, Map<String, Any?>>>()

        val nextPlaceTombstones = local.placeTombstones.toMutableMap()
        val nextRecentTombstones = local.recentTombstones.toMutableMap()
        val nextCameraTombstones = local.cameraTombstones.toMutableMap()

        var placesChanged = false
        var camerasChanged = false
        var prefsChanged = false

        // ---- 1. Home & Work (canonical slots in users/{uid}/places/) ----
        val remoteHome = remote.places.filter { it.type == PlaceType.HOME }.maxByOrNull { it.updatedAt }
        val remoteWork = remote.places.filter { it.type == PlaceType.WORK }.maxByOrNull { it.updatedAt }

        fun mergePinnedSlot(
            docId: String,
            type: PlaceType,
            localPlace: PlaceResult?,
            remotePlace: RemotePlace?,
        ): PlaceResult? {
            val localTomb = nextPlaceTombstones[docId] ?: 0L
            val localActiveUpdated = localPlace?.let { effectivePlaceUpdatedAt(it) } ?: 0L
            val localIsDeleted = localPlace == null && localTomb > 0L
            val localEffectiveUpdated = if (localPlace != null) maxOf(localActiveUpdated, localTomb) else localTomb

            return when {
                remotePlace != null && (localPlace != null || localIsDeleted) -> {
                    when (resolveLww(localEffectiveUpdated, localIsDeleted, remotePlace.updatedAt, remotePlace.deleted)) {
                        Winner.REMOTE -> {
                            if (remotePlace.deleted) {
                                if (localPlace != null || nextPlaceTombstones[docId] != remotePlace.updatedAt) {
                                    placesChanged = true
                                }
                                nextPlaceTombstones[docId] = remotePlace.updatedAt.coerceAtLeast(1L)
                                null
                            } else {
                                val merged = toLocalPlace(remotePlace, localPlace)
                                nextPlaceTombstones.remove(docId)
                                if (merged != localPlace) placesChanged = true
                                merged
                            }
                        }
                        Winner.LOCAL -> {
                            if (pushAllLocal) {
                                if (localPlace != null) {
                                    placesToPush.add(docId to placeToFirestoreMap(docId, type, localPlace))
                                } else if (localIsDeleted) {
                                    placesToPush.add(docId to placeTombstoneToFirestoreMap(docId, type, localTomb))
                                }
                            }
                            localPlace
                        }
                        Winner.EQUAL -> localPlace
                    }
                }
                remotePlace != null && localPlace == null && !localIsDeleted -> {
                    if (remotePlace.deleted) {
                        val ts = remotePlace.updatedAt.coerceAtLeast(1L)
                        if (nextPlaceTombstones[docId] != ts) {
                            nextPlaceTombstones[docId] = ts
                            placesChanged = true
                        }
                        null
                    } else {
                        nextPlaceTombstones.remove(docId)
                        placesChanged = true
                        toLocalPlace(remotePlace, null)
                    }
                }
                remotePlace == null && localPlace != null -> {
                    if (pushAllLocal) {
                        placesToPush.add(docId to placeToFirestoreMap(docId, type, localPlace))
                    }
                    localPlace
                }
                else -> null
            }
        }

        val mergedHome = mergePinnedSlot(DOC_HOME, PlaceType.HOME, local.home, remoteHome)
        val mergedWork = mergePinnedSlot(DOC_WORK, PlaceType.WORK, local.work, remoteWork)

        // ---- 2. Favorites (users/{uid}/places/{id} with type == FAVORITE) ----
        val localFavMap = linkedMapOf<String, PlaceResult>()
        for (fav in local.favorites) {
            localFavMap[favoriteDocId(fav)] = fav
        }
        val remoteFavMap = remote.places
            .filter { it.type == PlaceType.FAVORITE }
            .associateBy { it.id }

        val mergedFavMap = LinkedHashMap<String, PlaceResult>(localFavMap)
        val favIds = linkedSetOf<String>().apply {
            addAll(remoteFavMap.keys)
            if (pushAllLocal) {
                addAll(localFavMap.keys)
                addAll(local.placeTombstones.keys.filter { it != DOC_HOME && it != DOC_WORK })
            }
        }

        for (id in favIds) {
            val loc = localFavMap[id]
            val locTomb = nextPlaceTombstones[id] ?: 0L
            val locDeleted = loc == null && locTomb > 0L
            val locUpd = if (loc != null) effectivePlaceUpdatedAt(loc) else locTomb
            val rem = remoteFavMap[id]

            when {
                rem != null && (loc != null || locDeleted) -> {
                    when (resolveLww(locUpd, locDeleted, rem.updatedAt, rem.deleted)) {
                        Winner.REMOTE -> {
                            if (rem.deleted) {
                                if (mergedFavMap.remove(id) != null || nextPlaceTombstones[id] != rem.updatedAt) {
                                    placesChanged = true
                                }
                                nextPlaceTombstones[id] = rem.updatedAt.coerceAtLeast(1L)
                            } else {
                                val converted = toLocalPlace(rem, loc)
                                nextPlaceTombstones.remove(id)
                                if (mergedFavMap[id] != converted) {
                                    mergedFavMap[id] = converted
                                    placesChanged = true
                                }
                            }
                        }
                        Winner.LOCAL -> {
                            if (pushAllLocal) {
                                if (loc != null) {
                                    placesToPush.add(id to placeToFirestoreMap(id, PlaceType.FAVORITE, loc))
                                } else if (locDeleted) {
                                    placesToPush.add(id to placeTombstoneToFirestoreMap(id, PlaceType.FAVORITE, locTomb))
                                }
                            }
                        }
                        Winner.EQUAL -> Unit
                    }
                }
                rem != null && loc == null && !locDeleted -> {
                    if (rem.deleted) {
                        val ts = rem.updatedAt.coerceAtLeast(1L)
                        if (nextPlaceTombstones[id] != ts) {
                            nextPlaceTombstones[id] = ts
                            placesChanged = true
                        }
                    } else {
                        val converted = toLocalPlace(rem, null)
                        val dupKey = mergedFavMap.entries.firstOrNull { samePlaceApprox(it.value, converted) }?.key
                        if (dupKey != null && dupKey != id) {
                            val existingDup = mergedFavMap[dupKey]!!
                            if (rem.updatedAt >= effectivePlaceUpdatedAt(existingDup)) {
                                mergedFavMap.remove(dupKey)
                                mergedFavMap[id] = converted
                                nextPlaceTombstones.remove(id)
                                placesChanged = true
                            }
                        } else {
                            mergedFavMap[id] = converted
                            nextPlaceTombstones.remove(id)
                            placesChanged = true
                        }
                    }
                }
                rem == null && loc != null -> {
                    if (pushAllLocal) {
                        placesToPush.add(id to placeToFirestoreMap(id, PlaceType.FAVORITE, loc))
                    }
                }
            }
        }
        val mergedFavorites = mergedFavMap.values
            .sortedByDescending { effectivePlaceUpdatedAt(it) }
            .take(MAX_FAVORITES)

        // ---- 3. Recents (users/{uid}/recents/{id}) ----
        val localRecentMap = linkedMapOf<String, PlaceResult>()
        for (rec in local.recents) {
            if (rec.id == "parked_car") continue
            localRecentMap[recentDocId(rec)] = rec
        }
        val remoteRecentMap = remote.recents.associateBy { it.id }

        val mergedRecentMap = LinkedHashMap<String, PlaceResult>(localRecentMap)
        val recentIds = linkedSetOf<String>().apply {
            addAll(remoteRecentMap.keys)
            if (pushAllLocal) {
                addAll(localRecentMap.keys)
                addAll(local.recentTombstones.keys)
            }
        }

        for (id in recentIds) {
            val loc = localRecentMap[id]
            val locTomb = nextRecentTombstones[id] ?: 0L
            val locDeleted = loc == null && locTomb > 0L
            val locUpd = if (loc != null) effectivePlaceUpdatedAt(loc) else locTomb
            val rem = remoteRecentMap[id]

            when {
                rem != null && (loc != null || locDeleted) -> {
                    when (resolveLww(locUpd, locDeleted, rem.updatedAt, rem.deleted)) {
                        Winner.REMOTE -> {
                            if (rem.deleted) {
                                if (mergedRecentMap.remove(id) != null || nextRecentTombstones[id] != rem.updatedAt) {
                                    placesChanged = true
                                }
                                nextRecentTombstones[id] = rem.updatedAt.coerceAtLeast(1L)
                            } else {
                                val converted = toLocalRecent(rem, loc)
                                nextRecentTombstones.remove(id)
                                if (mergedRecentMap[id] != converted) {
                                    mergedRecentMap[id] = converted
                                    placesChanged = true
                                }
                            }
                        }
                        Winner.LOCAL -> {
                            if (pushAllLocal) {
                                if (loc != null) {
                                    recentsToPush.add(id to recentToFirestoreMap(id, loc))
                                } else if (locDeleted) {
                                    recentsToPush.add(id to recentTombstoneToFirestoreMap(id, locTomb))
                                }
                            }
                        }
                        Winner.EQUAL -> Unit
                    }
                }
                rem != null && loc == null && !locDeleted -> {
                    if (rem.deleted) {
                        val ts = rem.updatedAt.coerceAtLeast(1L)
                        if (nextRecentTombstones[id] != ts) {
                            nextRecentTombstones[id] = ts
                            placesChanged = true
                        }
                    } else {
                        val converted = toLocalRecent(rem, null)
                        val dupKey = mergedRecentMap.entries.firstOrNull { samePlaceApprox(it.value, converted) }?.key
                        if (dupKey != null && dupKey != id) {
                            val existingDup = mergedRecentMap[dupKey]!!
                            if (rem.updatedAt >= effectivePlaceUpdatedAt(existingDup)) {
                                mergedRecentMap.remove(dupKey)
                                mergedRecentMap[id] = converted
                                nextRecentTombstones.remove(id)
                                placesChanged = true
                            }
                        } else {
                            mergedRecentMap[id] = converted
                            nextRecentTombstones.remove(id)
                            placesChanged = true
                        }
                    }
                }
                rem == null && loc != null -> {
                    if (pushAllLocal) {
                        recentsToPush.add(id to recentToFirestoreMap(id, loc))
                    }
                }
            }
        }
        val mergedRecents = mergedRecentMap.values
            .sortedByDescending { maxOf(it.lastVisitedAt, it.updatedAt) }
            .take(MAX_RECENTS)

        // ---- 4. User-reported & upgraded cameras (users/{uid}/cameras/{id}) ----
        val localCamMap = linkedMapOf<String, CameraPin>()
        for (cam in local.customCameras) {
            localCamMap[cameraDocId(cam)] = cam
        }
        val remoteCamMap = remote.cameras.associateBy { it.id }

        val mergedCamMap = LinkedHashMap<String, CameraPin>(localCamMap)
        val camIds = linkedSetOf<String>().apply {
            addAll(remoteCamMap.keys)
            if (pushAllLocal) {
                addAll(localCamMap.keys)
                addAll(local.cameraTombstones.keys)
            }
        }

        for (id in camIds) {
            val loc = localCamMap[id]
            val locTomb = nextCameraTombstones[id] ?: 0L
            val locDeleted = loc == null && locTomb > 0L
            val locUpd = if (loc != null) effectiveCameraUpdatedAt(loc) else locTomb
            val rem = remoteCamMap[id]

            when {
                rem != null && (loc != null || locDeleted) -> {
                    when (resolveLww(locUpd, locDeleted, rem.updatedAt, rem.deleted)) {
                        Winner.REMOTE -> {
                            if (rem.deleted) {
                                if (mergedCamMap.remove(id) != null || nextCameraTombstones[id] != rem.updatedAt) {
                                    camerasChanged = true
                                }
                                nextCameraTombstones[id] = rem.updatedAt.coerceAtLeast(1L)
                            } else {
                                val converted = toLocalCamera(rem, loc)
                                nextCameraTombstones.remove(id)
                                if (mergedCamMap[id] != converted) {
                                    mergedCamMap[id] = converted
                                    camerasChanged = true
                                }
                            }
                        }
                        Winner.LOCAL -> {
                            if (pushAllLocal) {
                                if (loc != null) {
                                    camerasToPush.add(id to cameraToFirestoreMap(id, loc))
                                } else if (locDeleted) {
                                    camerasToPush.add(id to cameraTombstoneToFirestoreMap(id, locTomb))
                                }
                            }
                        }
                        Winner.EQUAL -> Unit
                    }
                }
                rem != null && loc == null && !locDeleted -> {
                    if (rem.deleted) {
                        val ts = rem.updatedAt.coerceAtLeast(1L)
                        if (nextCameraTombstones[id] != ts) {
                            nextCameraTombstones[id] = ts
                            camerasChanged = true
                        }
                    } else {
                        mergedCamMap[id] = toLocalCamera(rem, null)
                        nextCameraTombstones.remove(id)
                        camerasChanged = true
                    }
                }
                rem == null && loc != null -> {
                    if (pushAllLocal) {
                        camerasToPush.add(id to cameraToFirestoreMap(id, loc))
                    }
                }
            }
        }
        val mergedCameras = mergedCamMap.values.sortedByDescending { effectiveCameraUpdatedAt(it) }

        // ---- 5. Non-sensitive UI/map preferences (users/{uid}/preferences/map) ----
        var mergedPrefs = local.preferences
        var prefsToPush: Map<String, Any?>? = null
        val locPref = local.preferences
        val remPref = remote.preferences
        when {
            remPref != null && locPref != null -> {
                if (remPref.updatedAt > locPref.updatedAt) {
                    mergedPrefs = remPref
                    if (remPref != locPref) prefsChanged = true
                } else if (locPref.updatedAt > remPref.updatedAt && pushAllLocal) {
                    prefsToPush = preferencesToFirestoreMap(locPref)
                }
            }
            remPref != null && locPref == null -> {
                mergedPrefs = remPref
                prefsChanged = true
            }
            remPref == null && locPref != null -> {
                if (pushAllLocal && locPref.updatedAt > 0L) {
                    prefsToPush = preferencesToFirestoreMap(locPref)
                }
            }
        }

        return MergePlan(
            home = mergedHome,
            work = mergedWork,
            favorites = mergedFavorites,
            recents = mergedRecents,
            placeTombstones = nextPlaceTombstones,
            recentTombstones = nextRecentTombstones,
            customCameras = mergedCameras,
            cameraTombstones = nextCameraTombstones,
            preferences = mergedPrefs,
            placesChangedLocally = placesChanged,
            camerasChangedLocally = camerasChanged,
            preferencesChangedLocally = prefsChanged,
            placesToPush = placesToPush,
            recentsToPush = recentsToPush,
            camerasToPush = camerasToPush,
            preferencesToPush = prefsToPush,
        )
    }
}
