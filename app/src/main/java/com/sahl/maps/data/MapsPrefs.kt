package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.sahl.maps.BuildConfig
import com.sahl.maps.ui.NavFrameThrottlePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

class MapsPrefs(context: Context) {

    enum class LabelLanguage { AUTO, ARABIC, ENGLISH, BILINGUAL }

    enum class VoiceMode { ALL, ALERTS_ONLY, MUTED }

    enum class MapThemeMode { AUTO, DAY, NIGHT }

    enum class DarkMapContrast {
        DEEP_NIGHT,
        BALANCED,
        HIGH_CONTRAST
    }

    enum class MapBaseEngine {
        OPEN_FREE_MAP,
        TOMTOM_MAPS,
        SATELLITE_HYBRID
    }

    enum class RoutingEngine {
        TOMTOM_ROUTING,
        GOOGLE_ROUTES
    }

    enum class SearchProvider {
        GOOGLE_AUTO_FALLBACK,
        TOMTOM_SEARCH,
        FREE_OSM,
        ALL_COMBINED
    }

    private val appContext: Context = context.applicationContext ?: context

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)

    /**
     * Encrypted storage for BYO API keys with one-shot recovery on corrupted Keystore state.
     * If encryption still fails, falls back strictly to process-lifetime in-memory storage
     * (never writes BYO API keys to plaintext disk prefs).
     */
    private val securePrefsResult: SecurePrefsResult by lazy {
        createSecurePrefs(appContext, prefs)
    }

    private val securePrefs: SharedPreferences
        get() = securePrefsResult.prefs

    /** True when BYO API keys are backed by hardware/keystore-encrypted SharedPreferences. */
    val isSecureStorageAvailable: Boolean
        get() = securePrefsResult.isEncrypted

    fun warmUpSecurePrefsAsync(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            runCatching { securePrefs.contains(KEY_TOMTOM_API) }
        }
    }

    @Volatile var onSyncablePrefChanged: (() -> Unit)? = null
    @Volatile private var suppressSyncCallback = false

    private fun markSyncablePrefChanged() {
        if (suppressSyncCallback) return
        prefs.edit().putLong(KEY_PREFS_UPDATED_AT, System.currentTimeMillis()).apply()
        onSyncablePrefChanged?.invoke()
    }

    var preferencesUpdatedAt: Long
        get() = prefs.getLong(KEY_PREFS_UPDATED_AT, 0L)
        private set(value) {
            prefs.edit().putLong(KEY_PREFS_UPDATED_AT, value.coerceAtLeast(0L)).apply()
        }

    /** Reads only non-sensitive UI/map preferences for cloud sync (never includes API keys). */
    fun readSyncedPreferences(): CloudSyncEngine.SyncedMapPreferences =
        CloudSyncEngine.SyncedMapPreferences(
            darkMapContrast = darkMapContrast,
            cameraIconScale = cameraIconScale,
            searchProvider = searchProvider,
            mapThemeMode = mapThemeMode,
            labelLanguage = labelLanguage,
            puckSizeScale = puckSizeScale,
            vehiclePuckStyle = vehiclePuckStyle,
            showTraffic = showTraffic,
            showTrafficIncidents = showTrafficIncidents,
            showSpeedCameras = showSpeedCameras,
            voiceEnabled = voiceEnabled,
            prayerEtaEnabled = prayerEtaEnabled,
            speedAlertsEnabled = speedAlertsEnabled,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            avoidFerries = avoidFerries,
            alwaysDarkOnCar = alwaysDarkOnCar,
            autoSaveParkingOnCarDisconnect = autoSaveParkingOnCarDisconnect,
            mapBaseEngine = mapBaseEngine,
            routingEngine = routingEngine,
            updatedAt = preferencesUpdatedAt
        )

    /** Applies merged non-sensitive UI/map preferences without touching API keys or echo-pushing. */
    fun applySyncedPreferences(synced: CloudSyncEngine.SyncedMapPreferences) {
        suppressSyncCallback = true
        try {
            val legacyTheme = when (synced.mapThemeMode) {
                MapThemeMode.AUTO -> SahlMapStyles.MapTheme.AUTO
                MapThemeMode.DAY -> SahlMapStyles.MapTheme.DAYLIGHT_CREAM
                MapThemeMode.NIGHT -> SahlMapStyles.MapTheme.DOHA_DUSK
            }
            prefs.edit()
                .putString(KEY_DARK_MAP_CONTRAST, synced.darkMapContrast.name)
                .putFloat(KEY_CAMERA_ICON_SCALE, clampCameraIconScale(synced.cameraIconScale))
                .putString(KEY_SEARCH_PROVIDER, synced.searchProvider.name)
                .putString(KEY_MAP_THEME_MODE, synced.mapThemeMode.name)
                .putString(KEY_THEME, legacyTheme.name)
                .putString(KEY_LABEL_LANG, synced.labelLanguage.name)
                .putFloat(KEY_PUCK_SIZE_SCALE, clampPuckSizeScale(synced.puckSizeScale))
                .putString(KEY_VEHICLE_PUCK_STYLE, synced.vehiclePuckStyle.name)
                .putString(KEY_AVATAR_STYLE, synced.vehiclePuckStyle.toNavAvatarStyle().name)
                .putString(KEY_AVATAR_COLOR, synced.vehiclePuckStyle.toNavAvatarColor().name)
                .putBoolean(KEY_TRAFFIC, synced.showTraffic)
                .putBoolean(KEY_TRAFFIC_INCIDENTS, synced.showTrafficIncidents)
                .putBoolean(KEY_SPEED_CAMERAS, synced.showSpeedCameras)
                .putBoolean(KEY_VOICE, synced.voiceEnabled)
                .putBoolean(KEY_PRAYER_ETA, synced.prayerEtaEnabled)
                .putBoolean(KEY_SPEED_ALERTS, synced.speedAlertsEnabled)
                .putBoolean(KEY_AVOID_TOLLS, synced.avoidTolls)
                .putBoolean(KEY_AVOID_HIGHWAYS, synced.avoidHighways)
                .putBoolean(KEY_AVOID_FERRIES, synced.avoidFerries)
                .putBoolean(KEY_ALWAYS_DARK_ON_CAR, synced.alwaysDarkOnCar)
                .putBoolean(KEY_AUTO_SAVE_PARKING_CAR, synced.autoSaveParkingOnCarDisconnect)
                .putString(KEY_MAP_BASE_ENGINE, synced.mapBaseEngine.name)
                .putString(KEY_ROUTING_ENGINE, synced.routingEngine.name)
                .putLong(KEY_PREFS_UPDATED_AT, synced.updatedAt.coerceAtLeast(1L))
                .apply()
        } finally {
            suppressSyncCallback = false
        }
    }

    fun registerOnChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterOnChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    var tomtomApiKey: String
        get() {
            val userKey = securePrefs.getString(KEY_TOMTOM_API, null)?.trim().orEmpty()
            return userKey.ifEmpty { BuildConfig.DEFAULT_TOMTOM_API_KEY }
        }
        set(value) {
            securePrefs.edit().putString(KEY_TOMTOM_API, value.trim()).apply()
        }

    /** User-provided TomTom API key override only (never exposes bundled default key). */
    var customTomtomApiKey: String
        get() = securePrefs.getString(KEY_TOMTOM_API, null)?.trim().orEmpty()
        set(value) {
            securePrefs.edit().putString(KEY_TOMTOM_API, value.trim()).apply()
        }

    var googlePlacesApiKey: String
        get() = securePrefs.getString(KEY_GOOGLE_PLACES_API, null)?.trim().orEmpty()
        set(value) {
            securePrefs.edit().putString(KEY_GOOGLE_PLACES_API, value.trim()).apply()
        }

    var mapThemeMode: MapThemeMode
        get() {
            val raw = prefs.getString(KEY_MAP_THEME_MODE, null)
            if (raw != null) {
                return runCatching { MapThemeMode.valueOf(raw) }.getOrDefault(MapThemeMode.AUTO)
            }
            val legacy = prefs.getString(KEY_THEME, null)
            return when (legacy) {
                SahlMapStyles.MapTheme.DAYLIGHT_CREAM.name -> MapThemeMode.DAY
                SahlMapStyles.MapTheme.DOHA_DUSK.name -> MapThemeMode.NIGHT
                else -> MapThemeMode.AUTO
            }
        }
        set(value) {
            val legacyTheme = when (value) {
                MapThemeMode.AUTO -> SahlMapStyles.MapTheme.AUTO
                MapThemeMode.DAY -> SahlMapStyles.MapTheme.DAYLIGHT_CREAM
                MapThemeMode.NIGHT -> SahlMapStyles.MapTheme.DOHA_DUSK
            }
            prefs.edit()
                .putString(KEY_MAP_THEME_MODE, value.name)
                .putString(KEY_THEME, legacyTheme.name)
                .putBoolean(KEY_ALWAYS_DARK_ON_CAR, value == MapThemeMode.NIGHT)
                .apply()
            markSyncablePrefChanged()
        }

    var mapTheme: SahlMapStyles.MapTheme
        get() {
            val raw = prefs.getString(KEY_THEME, SahlMapStyles.MapTheme.AUTO.name)
            return runCatching { SahlMapStyles.MapTheme.valueOf(raw ?: "") }
                .getOrDefault(SahlMapStyles.MapTheme.AUTO)
        }
        set(value) {
            val mode = when (value) {
                SahlMapStyles.MapTheme.AUTO -> MapThemeMode.AUTO
                SahlMapStyles.MapTheme.DAYLIGHT_CREAM -> MapThemeMode.DAY
                SahlMapStyles.MapTheme.DOHA_DUSK -> MapThemeMode.NIGHT
            }
            prefs.edit()
                .putString(KEY_THEME, value.name)
                .putString(KEY_MAP_THEME_MODE, mode.name)
                .apply()
            markSyncablePrefChanged()
        }

    var darkMapContrast: DarkMapContrast
        get() {
            val raw = prefs.getString(KEY_DARK_MAP_CONTRAST, DarkMapContrast.BALANCED.name)
            return runCatching { DarkMapContrast.valueOf(raw ?: "") }
                .getOrDefault(DarkMapContrast.BALANCED)
        }
        set(value) {
            prefs.edit().putString(KEY_DARK_MAP_CONTRAST, value.name).apply()
            markSyncablePrefChanged()
        }

    var labelLanguage: LabelLanguage
        get() {
            val raw = prefs.getString(KEY_LABEL_LANG, LabelLanguage.AUTO.name)
            return runCatching { LabelLanguage.valueOf(raw ?: "") }
                .getOrDefault(LabelLanguage.AUTO)
        }
        set(value) {
            prefs.edit().putString(KEY_LABEL_LANG, value.name).apply()
            markSyncablePrefChanged()
        }

    var showTraffic: Boolean
        get() = prefs.getBoolean(KEY_TRAFFIC, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TRAFFIC, value).apply()
            markSyncablePrefChanged()
        }

    var voiceMode: VoiceMode
        get() {
            val raw = prefs.getString(KEY_VOICE_MODE, null)
            if (raw != null) {
                return runCatching { VoiceMode.valueOf(raw) }.getOrDefault(VoiceMode.ALL)
            }
            return if (prefs.getBoolean(KEY_VOICE, true)) VoiceMode.ALL else VoiceMode.MUTED
        }
        set(value) {
            prefs.edit()
                .putString(KEY_VOICE_MODE, value.name)
                .putBoolean(KEY_VOICE, value != VoiceMode.MUTED)
                .apply()
            markSyncablePrefChanged()
        }

    var voiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE, true)
        set(value) {
            val mode = if (value) {
                val cur = runCatching { VoiceMode.valueOf(prefs.getString(KEY_VOICE_MODE, "") ?: "") }.getOrNull()
                if (cur == null || cur == VoiceMode.MUTED) VoiceMode.ALL else cur
            } else {
                VoiceMode.MUTED
            }
            prefs.edit()
                .putBoolean(KEY_VOICE, value)
                .putString(KEY_VOICE_MODE, mode.name)
                .apply()
            markSyncablePrefChanged()
        }

    var prayerEtaEnabled: Boolean
        get() = prefs.getBoolean(KEY_PRAYER_ETA, true)
        set(value) {
            prefs.edit().putBoolean(KEY_PRAYER_ETA, value).apply()
            markSyncablePrefChanged()
        }

    /** Local-only preference; enabled by default and intentionally excluded from cloud sync. */
    var gentleRemembranceEnabled: Boolean
        get() = prefs.getBoolean(KEY_GENTLE_REMEMBRANCE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_GENTLE_REMEMBRANCE, value).apply()
        }

    var avoidTolls: Boolean
        get() = prefs.getBoolean(KEY_AVOID_TOLLS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AVOID_TOLLS, value).apply()
            markSyncablePrefChanged()
        }

    var avoidHighways: Boolean
        get() = prefs.getBoolean(KEY_AVOID_HIGHWAYS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AVOID_HIGHWAYS, value).apply()
            markSyncablePrefChanged()
        }

    var avoidFerries: Boolean
        get() = prefs.getBoolean(KEY_AVOID_FERRIES, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AVOID_FERRIES, value).apply()
            markSyncablePrefChanged()
        }

    var avoidUnpaved: Boolean
        get() = prefs.getBoolean(KEY_AVOID_UNPAVED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AVOID_UNPAVED, value).apply()
            markSyncablePrefChanged()
        }

    var showFavoritePins: Boolean
        get() = prefs.getBoolean(KEY_SHOW_FAVORITE_PINS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_FAVORITE_PINS, value).apply()
            markSyncablePrefChanged()
        }

    var travelMode: TravelMode
        get() {
            val raw = prefs.getString(KEY_TRAVEL_MODE, TravelMode.CAR.name)
            return runCatching { TravelMode.valueOf(raw ?: "") }.getOrDefault(TravelMode.CAR)
        }
        set(value) {
            prefs.edit().putString(KEY_TRAVEL_MODE, value.name).apply()
        }

    var speedAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_ALERTS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SPEED_ALERTS, value).apply()
            markSyncablePrefChanged()
        }

    var alwaysDarkOnCar: Boolean
        get() = prefs.getBoolean(KEY_ALWAYS_DARK_ON_CAR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ALWAYS_DARK_ON_CAR, value).apply()
            markSyncablePrefChanged()
        }

    var navAvatarStyle: NavAvatarStyle
        get() {
            val raw = prefs.getString(KEY_AVATAR_STYLE, NavAvatarStyle.SUV_4X4.name)
            return runCatching { NavAvatarStyle.valueOf(raw ?: "") }
                .getOrDefault(NavAvatarStyle.SUV_4X4)
        }
        set(value) {
            prefs.edit().putString(KEY_AVATAR_STYLE, value.name).apply()
        }

    var navAvatarColor: NavAvatarColor
        get() {
            val raw = prefs.getString(KEY_AVATAR_COLOR, NavAvatarColor.SAHL_EMERALD.name)
            return runCatching { NavAvatarColor.valueOf(raw ?: "") }
                .getOrDefault(NavAvatarColor.SAHL_EMERALD)
        }
        set(value) {
            prefs.edit().putString(KEY_AVATAR_COLOR, value.name).apply()
        }

    var vehiclePuckStyle: VehiclePuckStyle
        get() = VehiclePuckStyle.fromStorage(prefs.getString(KEY_VEHICLE_PUCK_STYLE, VehiclePuckStyle.PEARL_WHITE.name))
        set(value) {
            prefs.edit()
                .putString(KEY_VEHICLE_PUCK_STYLE, value.name)
                .putString(KEY_AVATAR_STYLE, value.toNavAvatarStyle().name)
                .putString(KEY_AVATAR_COLOR, value.toNavAvatarColor().name)
                .apply()
            markSyncablePrefChanged()
        }

    var showTrafficIncidents: Boolean
        get() = prefs.getBoolean(KEY_TRAFFIC_INCIDENTS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TRAFFIC_INCIDENTS, value).apply()
            markSyncablePrefChanged()
        }

    var showSpeedCameras: Boolean
        get() = prefs.getBoolean(KEY_SPEED_CAMERAS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SPEED_CAMERAS, value).apply()
            markSyncablePrefChanged()
        }

    var autoSaveParkingOnCarDisconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SAVE_PARKING_CAR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_SAVE_PARKING_CAR, value).apply()
            markSyncablePrefChanged()
        }

    var puckSizeScale: Float
        get() = clampPuckSizeScale(prefs.getFloat(KEY_PUCK_SIZE_SCALE, DEFAULT_PUCK_SIZE_SCALE))
        set(value) {
            prefs.edit().putFloat(KEY_PUCK_SIZE_SCALE, clampPuckSizeScale(value)).apply()
            markSyncablePrefChanged()
        }

    var cameraIconScale: Float
        get() = clampCameraIconScale(prefs.getFloat(KEY_CAMERA_ICON_SCALE, DEFAULT_CAMERA_ICON_SCALE))
        set(value) {
            prefs.edit().putFloat(KEY_CAMERA_ICON_SCALE, clampCameraIconScale(value)).apply()
            markSyncablePrefChanged()
        }

    var speedBumpsEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_BUMPS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SPEED_BUMPS, value).apply()
            markSyncablePrefChanged()
        }

    var highFrameRateMotion: Boolean
        get() = prefs.getBoolean(KEY_HIGH_FPS_MOTION, false)
        set(value) {
            prefs.edit().putBoolean(KEY_HIGH_FPS_MOTION, value).apply()
            markSyncablePrefChanged()
        }

    var pausePhoneMapOnCar: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_PHONE_MAP_ON_CAR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_PAUSE_PHONE_MAP_ON_CAR, value).apply()
            markSyncablePrefChanged()
        }

    fun resolveBaseFrameIntervalMs(isCarSurface: Boolean): Long {
        if (highFrameRateMotion) {
            return NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS
        }
        return if (isCarSurface) {
            NavFrameThrottlePolicy.CAR_MIN_FRAME_INTERVAL_MS
        } else {
            NavFrameThrottlePolicy.PHONE_CRUISE_FRAME_INTERVAL_MS
        }
    }

    var mapBaseEngine: MapBaseEngine
        get() {
            val raw = prefs.getString(KEY_MAP_BASE_ENGINE, MapBaseEngine.OPEN_FREE_MAP.name)
            return runCatching { MapBaseEngine.valueOf(raw ?: "") }
                .getOrDefault(MapBaseEngine.OPEN_FREE_MAP)
        }
        set(value) {
            prefs.edit().putString(KEY_MAP_BASE_ENGINE, value.name).apply()
            markSyncablePrefChanged()
        }

    var routingEngine: RoutingEngine
        get() {
            val raw = prefs.getString(KEY_ROUTING_ENGINE, RoutingEngine.TOMTOM_ROUTING.name)
            return runCatching { RoutingEngine.valueOf(raw ?: "") }
                .getOrDefault(RoutingEngine.TOMTOM_ROUTING)
        }
        set(value) {
            prefs.edit().putString(KEY_ROUTING_ENGINE, value.name).apply()
            markSyncablePrefChanged()
        }

    var searchProvider: SearchProvider
        get() {
            val raw = prefs.getString(KEY_SEARCH_PROVIDER, SearchProvider.GOOGLE_AUTO_FALLBACK.name)
            return runCatching { SearchProvider.valueOf(raw ?: "") }
                .getOrDefault(SearchProvider.GOOGLE_AUTO_FALLBACK)
        }
        set(value) {
            prefs.edit().putString(KEY_SEARCH_PROVIDER, value.name).apply()
            markSyncablePrefChanged()
        }

    /**
     * Process-lifetime in-memory SharedPreferences used only when Keystore-backed
     * EncryptedSharedPreferences cannot be initialized. Prevents writing BYO API keys
     * to plaintext SharedPreferences on disk.
     */
    internal class InMemorySharedPreferences : SharedPreferences {
        private val values = ConcurrentHashMap<String, Any>()
        private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? =
            if (key == null) defValue else (values[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (key == null) return defValues
            val set = values[key] as? Set<String> ?: return defValues
            return HashSet(set)
        }

        override fun getInt(key: String?, defValue: Int): Int =
            if (key == null) defValue else (values[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            if (key == null) defValue else (values[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            if (key == null) defValue else (values[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key == null) defValue else (values[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = InMemoryEditor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            if (listener != null) listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            if (listener != null) listeners.remove(listener)
        }

        private inner class InMemoryEditor : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.let { HashSet(it) }
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
            }

            override fun commit(): Boolean {
                val changedKeys = LinkedHashSet<String>()
                synchronized(values) {
                    if (clearAll) {
                        changedKeys.addAll(values.keys)
                        values.clear()
                    }
                    for ((k, v) in pending) {
                        if (v == null) {
                            if (values.remove(k) != null) changedKeys.add(k)
                        } else {
                            values[k] = v
                            changedKeys.add(k)
                        }
                    }
                    clearAll = false
                    pending.clear()
                }
                for (k in changedKeys) {
                    listeners.forEach { it.onSharedPreferenceChanged(this@InMemorySharedPreferences, k) }
                }
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }

    companion object {
        const val KEY_MAP_BASE_ENGINE = "map_base_engine"
        const val KEY_ROUTING_ENGINE = "routing_engine"
        const val KEY_SEARCH_PROVIDER = "search_provider"
        const val KEY_MAP_THEME_MODE = "map_theme_mode"
        const val KEY_DARK_MAP_CONTRAST = "dark_map_contrast"
        const val KEY_THEME = "map_theme"
        const val KEY_LABEL_LANG = "label_language"
        const val KEY_ALWAYS_DARK_ON_CAR = "always_dark_on_car"
        private const val TAG = "MapsPrefs"
        private const val SECURE_PREFS_NAME = "sahl_maps_secure_prefs"
        private const val KEY_TOMTOM_API = "tomtom_api_key"
        private const val KEY_GOOGLE_PLACES_API = "google_places_api_key"

        private val SENSITIVE_API_KEYS = listOf(KEY_TOMTOM_API, KEY_GOOGLE_PLACES_API)
        private val processFallbackPrefs: SharedPreferences = InMemorySharedPreferences()

        internal data class SecurePrefsResult(
            val prefs: SharedPreferences,
            val isEncrypted: Boolean
        )

        private fun defaultEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                SECURE_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        private fun clearCorruptedSecurePrefs(context: Context) {
            runCatching {
                context.deleteSharedPreferences(SECURE_PREFS_NAME)
            }.onFailure {
                runCatching {
                    context.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().clear().commit()
                }
            }
        }

        internal fun createSecurePrefs(
            context: Context,
            legacyPrefs: SharedPreferences,
            encryptedFactory: (Context) -> SharedPreferences = ::defaultEncryptedPrefs,
            fallbackPrefs: SharedPreferences = processFallbackPrefs
        ): SecurePrefsResult {
            val encrypted = runCatching { encryptedFactory(context) }
                .recoverCatching { firstErr ->
                    Log.w(TAG, "EncryptedSharedPreferences init failed; clearing corrupted file and retrying once", firstErr)
                    clearCorruptedSecurePrefs(context)
                    encryptedFactory(context)
                }
                .onFailure { retryErr ->
                    Log.w(TAG, "EncryptedSharedPreferences unavailable after retry; using in-memory fallback (no plaintext disk writes)", retryErr)
                }
                .getOrNull()

            if (encrypted != null) {
                migrateLegacyKeys(legacyPrefs, encrypted)
                return SecurePrefsResult(encrypted, isEncrypted = true)
            }

            return SecurePrefsResult(fallbackPrefs, isEncrypted = false)
        }

        internal fun migrateLegacyKeys(
            legacyPrefs: SharedPreferences,
            securePrefs: SharedPreferences
        ) {
            val legacyEditor = legacyPrefs.edit()
            val secureEditor = securePrefs.edit()
            var changedLegacy = false
            var changedSecure = false

            for (key in SENSITIVE_API_KEYS) {
                if (legacyPrefs.contains(key)) {
                    val legacyVal = legacyPrefs.getString(key, null)?.trim().orEmpty()
                    val existingSecure = securePrefs.getString(key, null)?.trim().orEmpty()
                    if (legacyVal.isNotEmpty() && existingSecure.isEmpty()) {
                        secureEditor.putString(key, legacyVal)
                        changedSecure = true
                    }
                    legacyEditor.remove(key)
                    changedLegacy = true
                }
            }
            if (changedSecure) secureEditor.apply()
            if (changedLegacy) legacyEditor.apply()
        }
        private const val KEY_TRAFFIC = "show_traffic"
        const val KEY_TRAFFIC_INCIDENTS = "show_traffic_incidents"
        const val KEY_SPEED_CAMERAS = "show_speed_cameras"
        private const val KEY_AUTO_SAVE_PARKING_CAR = "auto_save_parking_car_disconnect"
        private const val KEY_VOICE = "voice_enabled"
        const val KEY_VOICE_MODE = "voice_mode"
        private const val KEY_PRAYER_ETA = "prayer_eta_enabled"
        private const val KEY_GENTLE_REMEMBRANCE = "gentle_remembrance_enabled"
        const val KEY_SPEED_BUMPS = "speed_bumps_enabled"
        const val KEY_HIGH_FPS_MOTION = "high_fps_motion"
        const val KEY_PAUSE_PHONE_MAP_ON_CAR = "pause_phone_map_on_car"

        fun shouldPausePhoneMapForCar(
            carSessionActive: Boolean,
            pausePhoneMapPref: Boolean,
            userTemporarilyShowedMap: Boolean
        ): Boolean = carSessionActive && pausePhoneMapPref && !userTemporarilyShowedMap
        private const val KEY_AVOID_TOLLS = "avoid_tolls"
        private const val KEY_AVOID_HIGHWAYS = "avoid_highways"
        private const val KEY_AVOID_FERRIES = "avoid_ferries"
        private const val KEY_AVOID_UNPAVED = "avoid_unpaved"
        const val KEY_SHOW_FAVORITE_PINS = "show_favorite_pins"
        private const val KEY_TRAVEL_MODE = "travel_mode"
        private const val KEY_SPEED_ALERTS = "speed_alerts"
        private const val KEY_AVATAR_STYLE = "nav_avatar_style"
        private const val KEY_AVATAR_COLOR = "nav_avatar_color"
        const val KEY_VEHICLE_PUCK_STYLE = "vehicle_puck_style"
        const val KEY_PUCK_SIZE_SCALE = "puck_size_scale"
        const val KEY_CAMERA_ICON_SCALE = "camera_icon_scale"
        private const val KEY_PREFS_UPDATED_AT = "prefs_updated_at"

        const val DEFAULT_PUCK_SIZE_SCALE = 1.0f
        const val MIN_PUCK_SIZE_SCALE = 0.7f
        const val MAX_PUCK_SIZE_SCALE = 1.6f

        const val DEFAULT_CAMERA_ICON_SCALE = 0.75f
        const val MIN_CAMERA_ICON_SCALE = 0.60f
        const val MAX_CAMERA_ICON_SCALE = 1.30f
        const val STEP_CAMERA_ICON_SCALE = 0.05f

        fun clampPuckSizeScale(value: Float): Float {
            if (!value.isFinite()) return DEFAULT_PUCK_SIZE_SCALE
            return value.coerceIn(MIN_PUCK_SIZE_SCALE, MAX_PUCK_SIZE_SCALE)
        }

        fun clampCameraIconScale(value: Float): Float {
            if (!value.isFinite()) return DEFAULT_CAMERA_ICON_SCALE
            val clamped = value.coerceIn(MIN_CAMERA_ICON_SCALE, MAX_CAMERA_ICON_SCALE)
            val steps = kotlin.math.round((clamped - MIN_CAMERA_ICON_SCALE) / STEP_CAMERA_ICON_SCALE).toInt()
            val snapped = MIN_CAMERA_ICON_SCALE + steps * STEP_CAMERA_ICON_SCALE
            return (kotlin.math.round(snapped * 100f) / 100f)
                .coerceIn(MIN_CAMERA_ICON_SCALE, MAX_CAMERA_ICON_SCALE)
        }

        fun cameraIconScaleToPercent(scale: Float): Int =
            kotlin.math.round(clampCameraIconScale(scale) * 100f).toInt()
    }
}
