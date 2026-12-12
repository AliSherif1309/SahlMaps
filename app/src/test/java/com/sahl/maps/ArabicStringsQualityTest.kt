package com.sahl.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Pure-JDK quality gate for values-ar/strings.xml (see SahlHome ARABIC_STYLE_GUIDE.md). */
class ArabicStringsQualityTest {

    private fun load(path: String): Map<String, String> {
        val f = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val doc = f.newDocumentBuilder().parse(File(path))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate {
            val e = nodes.item(it) as Element
            e.getAttribute("name") to e.textContent
        }
    }

    private val en get() = load("src/main/res/values/strings.xml")
    private val ar get() = load("src/main/res/values-ar/strings.xml")
    private val placeholder = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")

    @Test
    fun keysMatchExactly() {
        assertEquals(en.keys, ar.keys)
    }

    @Test
    fun placeholdersAndEscapesMatch() {
        val e = en; val a = ar
        e.forEach { (k, v) ->
            val pe = placeholder.findAll(v).map { it.value }.sorted().toList()
            val pa = placeholder.findAll(a.getValue(k)).map { it.value }.sorted().toList()
            assertEquals("placeholder mismatch for $k", pe, pa)
        }
    }

    @Test
    fun noLatinPunctuationOrBadSpellingInArabicProse() {
        val bad = mapOf(
            "جاري " to "use جارٍ / يجري", "باقي " to "use باقٍ / المتبقي",
            "المتبقى" to "المتبقي", "التالى" to "التالي", "الحالى" to "الحالي",
            "التلقائى" to "التلقائي", "الاعدادات" to "الإعدادات", "اضافة" to "إضافة",
            "الغاء" to "إلغاء", "اعادة" to "إعادة", "←" to "use prose", "→" to "use prose"
        )
        ar.forEach { (k, v) ->
            bad.forEach { (w, hint) -> assertTrue("$k contains '$w' ($hint)", !v.contains(w)) }
            assertTrue("$k has double space", !v.contains("  "))
            if (v.any { it in '\u0600'..'\u06FF' }) {
                assertTrue("$k uses Latin comma in Arabic prose", !Regex("[\\u0600-\\u06FF] ?,").containsMatchIn(v))
                assertTrue("$k uses Latin question mark", !Regex("[\\u0600-\\u06FF] ?\\?").containsMatchIn(v))
                assertTrue("$k uses Latin semicolon", !Regex("[\\u0600-\\u06FF] ?;").containsMatchIn(v))
            }
        }
    }

    @Test
    fun unionTitleIsRenamed() {
        assertEquals("اتحاد سهل", ar.getValue("sahl_union_title"))
        assertEquals("Sahl Union", en.getValue("sahl_union_title"))
        assertTrue(!en.getValue("settings_auto_help").contains("→"))
    }
}
