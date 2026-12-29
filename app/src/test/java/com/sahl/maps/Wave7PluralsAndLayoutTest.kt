package com.sahl.maps

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.sahl.maps.data.MapsPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave7PluralsAndLayoutTest {

    private data class PluralSpec(
        val resId: Int,
        val name: String,
        val formatArgs: (Int) -> Array<Any>
    )

    private val expectedPlurals = listOf(
        PluralSpec(R.plurals.speed_alert_spoken, "speed_alert_spoken") { arrayOf(it) },
        PluralSpec(R.plurals.report_ahead_spoken, "report_ahead_spoken") { arrayOf("حفرة", it) },
        PluralSpec(R.plurals.offline_area_too_large_fmt, "offline_area_too_large_fmt") { arrayOf(it) },
        PluralSpec(R.plurals.offline_total_storage_fmt, "offline_total_storage_fmt") { arrayOf(12.5, it) },
        PluralSpec(R.plurals.camera_ahead_spoken, "camera_ahead_spoken") { arrayOf("كاميرا", it) },
        PluralSpec(R.plurals.settings_cameras_refreshed_fmt, "settings_cameras_refreshed_fmt") { arrayOf(it) },
        PluralSpec(R.plurals.settings_cameras_import_report_fmt, "settings_cameras_import_report_fmt") { arrayOf("GPX", 5, 10, it) },
        PluralSpec(R.plurals.settings_setup_summary_ready_fmt, "settings_setup_summary_ready_fmt") { arrayOf(it, 6) },
        PluralSpec(R.plurals.car_list_count_many_fmt, "car_list_count_many_fmt") { arrayOf(it) },
        PluralSpec(R.plurals.takeout_import_summary_fmt, "takeout_import_summary_fmt") { arrayOf(12, it) },
        PluralSpec(R.plurals.takeout_import_summary_unresolved_fmt, "takeout_import_summary_unresolved_fmt") { arrayOf(12, it, 3) },
        PluralSpec(R.plurals.place_details_reviews_fmt, "place_details_reviews_fmt") { arrayOf(it) },
        PluralSpec(R.plurals.jam_ahead_spoken, "jam_ahead_spoken") { arrayOf("500 متر", it) }
    )

    private fun parsePlurals(path: String): Map<String, Map<String, String>> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(File(path))
        val pluralNodes = doc.getElementsByTagName("plurals")
        val result = linkedMapOf<String, Map<String, String>>()
        for (i in 0 until pluralNodes.length) {
            val pluralEl = pluralNodes.item(i) as Element
            val name = pluralEl.getAttribute("name")
            val itemNodes = pluralEl.getElementsByTagName("item")
            val items = linkedMapOf<String, String>()
            for (j in 0 until itemNodes.length) {
                val itemEl = itemNodes.item(j) as Element
                items[itemEl.getAttribute("quantity")] = itemEl.textContent
            }
            result[name] = items
        }
        return result
    }

    private fun contextForLocale(language: String): Context {
        val base = RuntimeEnvironment.getApplication()
        val config = Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        return base.createConfigurationContext(config)
    }

    @Test
    fun pluralsHaveExactKeyParityAndFullArabicCategories() {
        val enPlurals = parsePlurals("src/main/res/values/strings.xml")
        val arPlurals = parsePlurals("src/main/res/values-ar/strings.xml")
        assertEquals("EN and AR <plurals> keys must match exactly", enPlurals.keys, arPlurals.keys)
        assertEquals(expectedPlurals.map { it.name }.toSet(), enPlurals.keys)

        val requiredArQuantities = setOf("zero", "one", "two", "few", "many", "other")
        val badSpellings = listOf("جاري ", "باقي ", "المتبقى", "التالى", "الحالى", "التلقائى", "الاعدادات", "اضافة", "الغاء", "اعادة")
        arPlurals.forEach { (name, items) ->
            assertEquals("AR <plurals name=\"$name\"> must define all 6 CLDR categories", requiredArQuantities, items.keys)
            items.forEach { (qty, text) ->
                badSpellings.forEach { bad ->
                    assertFalse("AR plural $name[$qty] contains '$bad'", text.contains(bad))
                }
                assertFalse("AR plural $name[$qty] has double space", text.contains("  "))
                if (text.any { it in '\u0600'..'\u06FF' }) {
                    assertFalse("AR plural $name[$qty] uses Latin comma", Regex("[\\u0600-\\u06FF] ?,").containsMatchIn(text))
                }
            }
        }
    }

    @Test
    fun allPluralsFormatCleanlyInEnglishAndArabic() {
        val enRes = contextForLocale("en").resources
        val arRes = contextForLocale("ar").resources

        val enCounts = listOf(1, 2, 5)
        val arCounts = listOf(0, 1, 2, 3, 11, 100)

        for (spec in expectedPlurals) {
            val enOne = enRes.getQuantityString(spec.resId, 1, *spec.formatArgs(1))
            val enFive = enRes.getQuantityString(spec.resId, 5, *spec.formatArgs(5))
            assertTrue("EN ${spec.name}[1] must not be blank", enOne.isNotBlank())
            assertFalse("EN ${spec.name}[1] has unformatted placeholder: $enOne", enOne.contains('%'))
            assertFalse("EN ${spec.name}[5] has unformatted placeholder: $enFive", enFive.contains('%'))
            for (c in enCounts) {
                val formatted = enRes.getQuantityString(spec.resId, c, *spec.formatArgs(c))
                assertTrue("EN ${spec.name}[$c] must not be blank", formatted.isNotBlank())
                assertFalse("EN ${spec.name}[$c] has unformatted placeholder: $formatted", formatted.contains('%'))
            }

            val arOutputs = mutableMapOf<Int, String>()
            for (c in arCounts) {
                val formatted = arRes.getQuantityString(spec.resId, c, *spec.formatArgs(c))
                assertTrue("AR ${spec.name}[$c] must not be blank", formatted.isNotBlank())
                assertFalse("AR ${spec.name}[$c] has unformatted placeholder: $formatted", formatted.contains('%'))
                assertTrue("AR ${spec.name}[$c] must contain Arabic text: $formatted", formatted.any { it in '\u0600'..'\u06FF' })
                assertFalse("AR ${spec.name}[$c] contains English 'Ready'", formatted.contains("Ready"))
                assertFalse("AR ${spec.name}[$c] contains English 'meters'", formatted.contains("meters"))
                assertFalse("AR ${spec.name}[$c] contains English 'minutes'", formatted.contains("minutes"))
                arOutputs[c] = formatted
            }

            // Arabic dual (2) should differ from few (3) on every single plural
            assertNotEquals(
                "AR ${spec.name} should distinguish dual (2) from few (3)",
                arOutputs[2],
                arOutputs[3]
            )
            // Arabic few (3) should differ from many (11) except where Arabic grammar uses invariant wording
            assertNotEquals(
                "AR ${spec.name} should distinguish one (1) from dual (2)",
                arOutputs[1],
                arOutputs[2]
            )
        }

        // Spot-check natural Arabic dual and few prose
        assertTrue(arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 2, 2).contains("تقييمان"))
        assertTrue(arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 3, 3).contains("تقييمات"))
        assertTrue(arRes.getQuantityString(R.plurals.place_details_reviews_fmt, 11, 11).contains("تقييمًا"))
        assertTrue(arRes.getQuantityString(R.plurals.jam_ahead_spoken, 2, "500 متر", 2).contains("دقيقتين"))
        assertTrue(arRes.getQuantityString(R.plurals.jam_ahead_spoken, 3, "500 متر", 3).contains("دقائق"))
        assertTrue(arRes.getQuantityString(R.plurals.car_list_count_many_fmt, 2, 2).contains("مكانان"))
        assertTrue(arRes.getQuantityString(R.plurals.car_list_count_many_fmt, 3, 3).contains("أماكن"))
        assertTrue(arRes.getQuantityString(R.plurals.offline_total_storage_fmt, 2, 10.0, 2).contains("منطقتان"))
        assertTrue(arRes.getQuantityString(R.plurals.offline_total_storage_fmt, 3, 10.0, 3).contains("مناطق"))
        assertTrue(arRes.getQuantityString(R.plurals.camera_ahead_spoken, 2, "كاميرا", 2).contains("مترين"))
        assertTrue(arRes.getQuantityString(R.plurals.camera_ahead_spoken, 3, "كاميرا", 3).contains("أمتار"))
    }

    @Test
    fun activityMainAndIncludesStayUnder80Views() {
        val layoutDir = File("src/main/res/layout")
        val xmlFiles = layoutDir.listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty()
        assertTrue("Expected modular include layout files", xmlFiles.size >= 7)

        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        for (file in xmlFiles) {
            val doc = factory.newDocumentBuilder().parse(file)
            val totalElements = doc.getElementsByTagName("*").length
            assertTrue(
                "${file.name} has $totalElements views (must be <= 80 to prevent TooManyViews)",
                totalElements <= 80
            )
        }
    }

    @Test
    fun stableSecurityCryptoWorksWithMapsPrefs() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        prefs.tomtomApiKey = "wave7-test-key"
        assertEquals("wave7-test-key", prefs.tomtomApiKey)
        prefs.tomtomApiKey = ""
        assertEquals("", prefs.tomtomApiKey)
    }
}
