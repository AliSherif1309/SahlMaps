package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import com.sahl.maps.BuildConfig

class MapsPrefs(context: Context) {

    enum class LabelLanguage { AUTO, ARABIC, ENGLISH }

    private val prefs: SharedPreferences =
        context.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)

    var tomtomApiKey: String
        get() {
            val userKey = prefs.getString(KEY_TOMTOM_API, null)?.trim().orEmpty()
            return userKey.ifEmpty { BuildConfig.DEFAULT_TOMTOM_API_KEY }
        }
        set(value) {
            prefs.edit().putString(KEY_TOMTOM_API, value.trim()).apply()
        }

    var mapTheme: SahlMapStyles.MapTheme
        get() {
            val raw = prefs.getString(KEY_THEME, SahlMapStyles.MapTheme.DOHA_DUSK.name)
            return runCatching { SahlMapStyles.MapTheme.valueOf(raw ?: "") }
                .getOrDefault(SahlMapStyles.MapTheme.DOHA_DUSK)
        }
        set(value) {
            prefs.edit().putString(KEY_THEME, value.name).apply()
        }

    var labelLanguage: LabelLanguage
        get() {
            val raw = prefs.getString(KEY_LABEL_LANG, LabelLanguage.AUTO.name)
            return runCatching { LabelLanguage.valueOf(raw ?: "") }
                .getOrDefault(LabelLanguage.AUTO)
        }
        set(value) {
            prefs.edit().putString(KEY_LABEL_LANG, value.name).apply()
        }

    var showTraffic: Boolean
        get() = prefs.getBoolean(KEY_TRAFFIC, true)
        set(value) = prefs.edit().putBoolean(KEY_TRAFFIC, value).apply()

    var voiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE, value).apply()

    var prayerEtaEnabled: Boolean
        get() = prefs.getBoolean(KEY_PRAYER_ETA, true)
        set(value) = prefs.edit().putBoolean(KEY_PRAYER_ETA, value).apply()

    var avoidTolls: Boolean
        get() = prefs.getBoolean(KEY_AVOID_TOLLS, false)
        set(value) = prefs.edit().putBoolean(KEY_AVOID_TOLLS, value).apply()

    var avoidHighways: Boolean
        get() = prefs.getBoolean(KEY_AVOID_HIGHWAYS, false)
        set(value) = prefs.edit().putBoolean(KEY_AVOID_HIGHWAYS, value).apply()

    var speedAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_ALERTS, true)
        set(value) = prefs.edit().putBoolean(KEY_SPEED_ALERTS, value).apply()

    companion object {
        private const val KEY_TOMTOM_API = "tomtom_api_key"
        private const val KEY_THEME = "map_theme"
        private const val KEY_LABEL_LANG = "label_language"
        private const val KEY_TRAFFIC = "show_traffic"
        private const val KEY_VOICE = "voice_enabled"
        private const val KEY_PRAYER_ETA = "prayer_eta_enabled"
        private const val KEY_AVOID_TOLLS = "avoid_tolls"
        private const val KEY_AVOID_HIGHWAYS = "avoid_highways"
        private const val KEY_SPEED_ALERTS = "speed_alerts"
    }
}
