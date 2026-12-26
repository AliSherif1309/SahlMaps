package com.sahl.maps.data

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MapsPrefsMigrationTest {

    @Test
    fun migratesLegacyPlaintextApiKeysAndRemovesThemFromPlaintextPrefs() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val legacy = ctx.getSharedPreferences("test_legacy_prefs", Context.MODE_PRIVATE)
        val secure = ctx.getSharedPreferences("test_secure_prefs", Context.MODE_PRIVATE)
        legacy.edit().clear().commit()
        secure.edit().clear().commit()

        legacy.edit()
            .putString("tomtom_api_key", "tt_legacy_123")
            .putString("google_places_api_key", "gp_legacy_456")
            .putBoolean("show_traffic", true)
            .commit()

        MapsPrefs.migrateLegacyKeys(legacy, secure)

        assertEquals("tt_legacy_123", secure.getString("tomtom_api_key", null))
        assertEquals("gp_legacy_456", secure.getString("google_places_api_key", null))
        assertFalse(legacy.contains("tomtom_api_key"))
        assertFalse(legacy.contains("google_places_api_key"))
        // Non-sensitive preference stays untouched
        assertEquals(true, legacy.getBoolean("show_traffic", false))
    }

    @Test
    fun doesNotOverwriteExistingSecureKeyDuringMigration() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val legacy = ctx.getSharedPreferences("test_legacy_prefs_2", Context.MODE_PRIVATE)
        val secure = ctx.getSharedPreferences("test_secure_prefs_2", Context.MODE_PRIVATE)
        legacy.edit().clear().commit()
        secure.edit().clear().commit()

        secure.edit().putString("tomtom_api_key", "tt_new_999").commit()
        legacy.edit()
            .putString("tomtom_api_key", "tt_old_111")
            .putString("google_places_api_key", "gp_migrated_222")
            .commit()

        MapsPrefs.migrateLegacyKeys(legacy, secure)

        assertEquals("tt_new_999", secure.getString("tomtom_api_key", null))
        assertEquals("gp_migrated_222", secure.getString("google_places_api_key", null))
        assertFalse(legacy.contains("tomtom_api_key"))
        assertFalse(legacy.contains("google_places_api_key"))
    }
}
