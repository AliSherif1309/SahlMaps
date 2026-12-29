package com.sahl.maps.ui

import android.app.Application
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoutePreviewExploreSettingsErgonomicsTest {

    private fun parseLayout(name: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val file = File("src/main/res/layout/$name")
        assertTrue("Missing layout file: ${file.path}", file.exists())
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun indexById(root: Element): Map<String, Element> {
        val map = mutableMapOf<String, Element>()
        val nodes = root.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val id = el.getAttribute("android:id")
            if (id.isNotBlank()) map[id.substringAfter("/")] = el
        }
        return map
    }

    private fun parseDp(raw: String): Float =
        raw.trim().removeSuffix("dp").toFloatOrNull() ?: -1f

    @Test
    fun bottomOverlay_previewTwoTierAndThumbRowContracts() {
        val root = parseLayout("include_bottom_overlay.xml")
        val ids = indexById(root)

        val etaMain = ids["tvEtaMain"]
        assertNotNull("tvEtaMain missing", etaMain)
        assertEquals("1", etaMain!!.getAttribute("android:maxLines"))
        assertEquals("true", etaMain.getAttribute("android:singleLine"))

        val etaSub = ids["tvEtaSub"]
        assertNotNull("tvEtaSub missing", etaSub)
        assertEquals("1", etaSub!!.getAttribute("android:maxLines"))
        assertEquals("end", etaSub.getAttribute("android:ellipsize"))

        val badge = ids["tvTrafficBadge"]
        assertNotNull("tvTrafficBadge missing", badge)
        assertEquals("wrap_content", badge!!.getAttribute("android:layout_width"))
        assertEquals("0dp", badge.getAttribute("android:minWidth"))
        assertEquals("1", badge.getAttribute("android:maxLines"))

        val navEtaRow = ids["navEtaRow"]
        assertNotNull("navEtaRow missing", navEtaRow)
        val navEtaRowIds = indexById(navEtaRow!!)
        assertNotNull("btnShareEta should be in navEtaRow", navEtaRowIds["btnShareEta"])
        assertNotNull("btnEndNav should be in navEtaRow", navEtaRowIds["btnEndNav"])

        val previewActionsRow = ids["previewActionsRow"]
        assertNotNull("previewActionsRow missing", previewActionsRow)
        assertTrue(
            "previewActionsRow height should be >= 52dp",
            parseDp(previewActionsRow!!.getAttribute("android:layout_height")) >= 52f
        )
        val actionIds = indexById(previewActionsRow)
        listOf("btnSimulateRoute", "btnCancelPreview", "btnStartOrEnd").forEach { id ->
            val el = actionIds[id]
            assertNotNull("$id should be inside previewActionsRow", el)
            assertTrue(
                "$id height should be >= 52dp",
                parseDp(el!!.getAttribute("android:layout_height")) >= 52f
            )
        }
    }

    @Test
    fun searchOverlay_disablesScrollbars_andSimPillHas12dpGap() {
        val searchRoot = parseLayout("include_search_overlay.xml")
        val scrollViews = searchRoot.getElementsByTagName("ScrollView")
        assertTrue("Expected ScrollView in include_search_overlay.xml", scrollViews.length > 0)
        for (i in 0 until scrollViews.length) {
            val sv = scrollViews.item(i) as Element
            assertEquals("none", sv.getAttribute("android:scrollbars"))
        }

        val mainIds = indexById(parseLayout("activity_main.xml"))
        val simPill = mainIds["btnSimPill"]
        assertNotNull("btnSimPill missing in activity_main.xml", simPill)
        assertTrue(
            "btnSimPill bottom margin should be >= 12dp",
            parseDp(simPill!!.getAttribute("android:layout_marginBottom")) >= 12f
        )
    }

    @Test
    fun allLayoutXmls_stayWithinTooManyViewsBudget() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val layoutDir = File("src/main/res/layout")
        val files = layoutDir.listFiles { f -> f.extension == "xml" }.orEmpty()
        assertTrue("No layout XML files found", files.isNotEmpty())
        files.forEach { file ->
            val doc = factory.newDocumentBuilder().parse(file)
            val count = doc.getElementsByTagName("*").length
            assertTrue("${file.name} has $count elements (limit 80)", count <= 80)
        }
    }

    @Test
    fun exploreSheetExpandedOffset_reservesStatusBarPlusMargin() {
        assertEquals(136, NavHudTransitionHelper.computeExploreSheetExpandedOffsetPx(100, 36))
        assertEquals(36, NavHudTransitionHelper.computeExploreSheetExpandedOffsetPx(-10, 36))
        assertEquals(0, NavHudTransitionHelper.computeExploreSheetExpandedOffsetPx(0, 0))
    }

    @Test
    fun exploreSheetListVisibility_keepsSegmentedBarVisible_hidesHistoryAndRows() {
        val ctx = RuntimeEnvironment.getApplication()
        val container = LinearLayout(ctx)
        val segmentedBar = View(ctx)
        val clearHistoryRow = View(ctx)
        val recentRow = View(ctx)
        container.addView(segmentedBar)
        container.addView(clearHistoryRow)
        container.addView(recentRow)

        NavHudTransitionHelper.setExploreSheetListVisible(container, visible = false)
        assertEquals(View.VISIBLE, segmentedBar.visibility)
        assertEquals(View.GONE, clearHistoryRow.visibility)
        assertEquals(View.GONE, recentRow.visibility)

        NavHudTransitionHelper.setExploreSheetListVisible(container, visible = true)
        assertEquals(View.VISIBLE, segmentedBar.visibility)
        assertEquals(View.VISIBLE, clearHistoryRow.visibility)
        assertEquals(View.VISIBLE, recentRow.visibility)
    }

    @Test
    fun trafficBadgeStyle_hasHighContrastAcrossAllSeveritiesInDarkAndDay() {
        val darkCardBase = ColorUtils.compositeColors(SahlUiPalette.COLOR_GLASS_DARK, Color.BLACK)
        val dayCardBase = ColorUtils.compositeColors(0xF2FFFFFF.toInt(), Color.WHITE)

        for (severity in Formatters.TrafficEtaSeverity.values()) {
            val darkStyle = SahlUiPalette.resolveTrafficBadgeStyle(severity, isDark = true)
            val darkBg = ColorUtils.compositeColors(darkStyle.fillColor, darkCardBase)
            val darkContrast = ColorUtils.calculateContrast(darkStyle.textColor, darkBg)
            assertTrue(
                "Dark $severity contrast too low: $darkContrast",
                darkContrast >= 4.5
            )

            val dayStyle = SahlUiPalette.resolveTrafficBadgeStyle(severity, isDark = false)
            val dayBg = ColorUtils.compositeColors(dayStyle.fillColor, dayCardBase)
            val dayContrast = ColorUtils.calculateContrast(dayStyle.textColor, dayBg)
            assertTrue(
                "Day $severity contrast too low: $dayContrast",
                dayContrast >= 4.5
            )
        }
    }

    @Test
    fun themePreviewLabel_allowsTwoCenteredLinesWithoutSingleLineClipping() {
        val ctx = RuntimeEnvironment.getApplication()
        val label = TextView(ctx)
        SahlUiPalette.configureThemePreviewLabel(label)
        assertEquals(2, label.maxLines)
        assertEquals(Gravity.CENTER_HORIZONTAL, label.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertEquals(View.TEXT_ALIGNMENT_CENTER, label.textAlignment)
        assertEquals(TextUtils.TruncateAt.END, label.ellipsize)
    }
}
