package com.sahl.maps.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.sahl.maps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FormattersLocalizationParityTest {

    private fun contextWithLocale(locale: Locale): Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration).apply { setLocale(locale) }
        return base.createConfigurationContext(cfg)
    }

    @Test
    fun appLocaleAndIsArabic_followContextConfigurationOverJvmDefault() {
        val original = Locale.getDefault()
        try {
            val arCtx = contextWithLocale(Locale("ar"))
            val enCtx = contextWithLocale(Locale.ENGLISH)

            Locale.setDefault(Locale.ENGLISH)
            assertEquals("ar", Formatters.appLocale(arCtx).language)
            assertTrue(Formatters.isArabic(arCtx))
            assertFalse(Formatters.isArabic(enCtx))

            Locale.setDefault(Locale("ar"))
            assertEquals("en", Formatters.appLocale(enCtx).language)
            assertFalse(Formatters.isArabic(enCtx))
            assertTrue(Formatters.isArabic(arCtx))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun formatDuration_usesLocalizedHourResourceInEnAndAr() {
        val original = Locale.getDefault()
        try {
            val arCtx = contextWithLocale(Locale("ar"))
            val enCtx = contextWithLocale(Locale.ENGLISH)

            Locale.setDefault(Locale.ENGLISH)
            assertEquals(arCtx.getString(R.string.eta_hr_fmt, 1), Formatters.formatDuration(arCtx, 3600))
            assertEquals(arCtx.getString(R.string.eta_hr_fmt, 2), Formatters.formatDuration(arCtx, 7200))
            assertEquals(enCtx.getString(R.string.eta_hr_fmt, 1), Formatters.formatDuration(enCtx, 3600))

            Locale.setDefault(Locale("ar"))
            assertEquals(enCtx.getString(R.string.eta_hr_fmt, 2), Formatters.formatDuration(enCtx, 7200))
            assertEquals(enCtx.getString(R.string.eta_hr_min_fmt, 1, 15), Formatters.formatDuration(enCtx, 4500))
            assertEquals(arCtx.getString(R.string.eta_hr_min_fmt, 1, 15), Formatters.formatDuration(arCtx, 4500))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun normalizeInstructionText_handlesArabicAndEnglishSecondaryClauses() {
        assertEquals(
            "Turn left onto Al Mansour St · Go through 1 roundabout",
            Formatters.normalizeInstructionText("Turn left onto Al Mansour St Go through 1 roundabout")
        )
        assertEquals(
            "انعطف يسارًا نحو شارع المنصور · المرور بـ الدوار الأول",
            Formatters.normalizeInstructionText("انعطف يسارًا نحو شارع المنصور المرور بـ الدوار الأول")
        )
        assertEquals(
            "واصل السير · ستكون وجهتك على اليمين",
            Formatters.normalizeInstructionText("واصل السير ستكون وجهتك على اليمين")
        )
        // Existing punctuation should not gain a redundant separator
        assertEquals(
            "واصل السير، ستكون وجهتك على اليمين",
            Formatters.normalizeInstructionText("واصل السير، ستكون وجهتك على اليمين")
        )
    }

    @Test
    fun cameraImportFallbackErrors_areLocalizedWithoutStrayEnglishInArabic() {
        val enCtx = contextWithLocale(Locale.ENGLISH)
        val arCtx = contextWithLocale(Locale("ar"))

        assertEquals("Unsupported format", enCtx.getString(R.string.settings_cameras_import_unsupported))
        assertEquals("Read error", enCtx.getString(R.string.settings_cameras_import_read_error))

        val arUnsupported = arCtx.getString(R.string.settings_cameras_import_unsupported)
        val arReadError = arCtx.getString(R.string.settings_cameras_import_read_error)
        assertTrue(arUnsupported.any { it in '\u0600'..'\u06FF' })
        assertTrue(arReadError.any { it in '\u0600'..'\u06FF' })
        assertFalse(arUnsupported.contains("Unsupported", ignoreCase = true))
        assertFalse(arReadError.contains("Read error", ignoreCase = true))
    }
}
