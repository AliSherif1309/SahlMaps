package com.sahl.maps.data

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.sahl.maps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.GeneralSecurityException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SecurityHardeningWave1Test {

    @Test
    fun mapsPrefsFallsBackToInMemoryWhenEncryptionFailsAndNeverWritesPlaintextDisk() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val legacy = ctx.getSharedPreferences("test_wave1_legacy_fail", Context.MODE_PRIVATE)
        legacy.edit().clear().commit()
        val fallback = MapsPrefs.InMemorySharedPreferences()

        var attempts = 0
        val result = MapsPrefs.createSecurePrefs(
            context = ctx,
            legacyPrefs = legacy,
            encryptedFactory = {
                attempts++
                throw GeneralSecurityException("simulated keystore corruption")
            },
            fallbackPrefs = fallback
        )

        assertEquals("Should retry exactly once after initial failure", 2, attempts)
        assertFalse(result.isEncrypted)
        assertSame(fallback, result.prefs)
        assertNotSame(legacy, result.prefs)

        result.prefs.edit()
            .putString("tomtom_api_key", "secret_tt_key")
            .putString("google_places_api_key", "secret_gp_key")
            .apply()

        assertEquals("secret_tt_key", result.prefs.getString("tomtom_api_key", null))
        assertEquals("secret_gp_key", result.prefs.getString("google_places_api_key", null))
        assertFalse(
            "API key must NEVER be written to plaintext legacyPrefs",
            legacy.contains("tomtom_api_key")
        )
        assertFalse(
            "API key must NEVER be written to plaintext legacyPrefs",
            legacy.contains("google_places_api_key")
        )
    }

    @Test
    fun mapsPrefsRecoversWhenRetryAfterCorruptedPrefsClearSucceeds() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val legacy = ctx.getSharedPreferences("test_wave1_legacy_retry", Context.MODE_PRIVATE)
        val encrypted = ctx.getSharedPreferences("test_wave1_encrypted_retry", Context.MODE_PRIVATE)
        legacy.edit().clear().putString("tomtom_api_key", "tt_migrated").commit()
        encrypted.edit().clear().commit()

        var attempts = 0
        val result = MapsPrefs.createSecurePrefs(
            context = ctx,
            legacyPrefs = legacy,
            encryptedFactory = {
                attempts++
                if (attempts == 1) {
                    throw GeneralSecurityException("corrupted keyset")
                }
                encrypted
            }
        )

        assertEquals(2, attempts)
        assertTrue(result.isEncrypted)
        assertSame(encrypted, result.prefs)
        assertEquals("tt_migrated", encrypted.getString("tomtom_api_key", null))
        assertFalse(legacy.contains("tomtom_api_key"))
    }

    @Test
    fun mapsPrefsRobolectricEndToEndNeverWritesApiKeysToPlaintextPrefs() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val plaintext = ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE)
        plaintext.edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        prefs.customTomtomApiKey = "byo_tt_test"
        prefs.googlePlacesApiKey = "byo_gp_test"

        assertEquals("byo_tt_test", prefs.customTomtomApiKey)
        assertEquals("byo_gp_test", prefs.googlePlacesApiKey)
        if (!prefs.isSecureStorageAvailable) {
            assertFalse(plaintext.contains("tomtom_api_key"))
            assertFalse(plaintext.contains("google_places_api_key"))
        }
    }

    @Test
    fun inMemorySharedPreferencesSupportsBasicCrudAndListener() {
        val mem = MapsPrefs.InMemorySharedPreferences()
        val changed = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changed.add(key) }
        mem.registerOnSharedPreferenceChangeListener(listener)

        mem.edit()
            .putString("k", "v")
            .putBoolean("b", true)
            .putInt("i", 7)
            .putLong("l", 42L)
            .putFloat("f", 1.5f)
            .putStringSet("s", mutableSetOf("a", "b"))
            .apply()

        assertEquals("v", mem.getString("k", null))
        assertEquals(true, mem.getBoolean("b", false))
        assertEquals(7, mem.getInt("i", 0))
        assertEquals(42L, mem.getLong("l", 0L))
        assertEquals(1.5f, mem.getFloat("f", 0f))
        assertEquals(setOf("a", "b"), mem.getStringSet("s", mutableSetOf()))
        assertTrue(changed.contains("k"))

        mem.edit().remove("k").apply()
        assertFalse(mem.contains("k"))

        mem.unregisterOnSharedPreferenceChangeListener(listener)
        changed.clear()
        mem.edit().clear().apply()
        assertTrue(mem.all.isEmpty())
        assertTrue(changed.isEmpty())
    }

    @Test
    fun cloudSyncManagerRetainsOnlyApplicationContext() {
        val app = RuntimeEnvironment.getApplication()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        val mgr = CloudSyncManager.get(activity)
        assertSame(app, mgr.retainedContext)
        assertNotSame(activity, mgr.retainedContext)
        assertTrue(mgr.retainedContext is Application)
    }

    @Test
    fun dataExtractionRulesResourceBlocksCloudBackupAndDeviceTransfer() {
        assertTrue("data_extraction_rules XML resource should exist", R.xml.data_extraction_rules != 0)
        val projectRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/res/xml/data_extraction_rules.xml").exists() }
            ?: File(".")
        val rulesFile = File(projectRoot, "app/src/main/res/xml/data_extraction_rules.xml")
        assertTrue("data_extraction_rules.xml must exist", rulesFile.exists())
        val rules = rulesFile.readText()
        assertTrue(rules.contains("<cloud-backup>"))
        assertTrue(rules.contains("<device-transfer>"))
        assertTrue(rules.contains("domain=\"sharedpref\""))
        assertTrue(rules.contains("domain=\"file\""))
        assertTrue(rules.contains("domain=\"database\""))

        val manifestFile = File(projectRoot, "app/src/main/AndroidManifest.xml")
        val manifest = manifestFile.readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }
}
