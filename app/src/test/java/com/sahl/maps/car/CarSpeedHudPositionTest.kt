package com.sahl.maps.car

import android.app.Application
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CarSpeedHudPositionTest {

    @Test
    fun resolveSafeHudArea_intersectsVisibleAndStableAreasAndClampsToSurface() {
        val visible = Rect(100, 80, 1240, 700)
        val stable = Rect(140, 100, 1200, 680)
        val safe = CarMapSurfaceRenderer.resolveSafeHudArea(visible, stable, 1280, 720)
        assertNotNull(safe)
        assertEquals(Rect(140, 100, 1200, 680), safe)

        // Visible area tighter on the right (e.g. map action strip inset)
        val tighterVisibleRight = Rect(100, 80, 1120, 700)
        val safeRight = CarMapSurfaceRenderer.resolveSafeHudArea(tighterVisibleRight, stable, 1280, 720)
        assertEquals(Rect(140, 100, 1120, 680), safeRight)

        // Out-of-bounds rect is clamped to surface dimensions
        val oversized = Rect(-20, -10, 1400, 800)
        val clamped = CarMapSurfaceRenderer.resolveSafeHudArea(oversized, null, 1280, 720)
        assertEquals(Rect(0, 0, 1280, 720), clamped)

        // Null rects return null
        assertNull(CarMapSurfaceRenderer.resolveSafeHudArea(null, null, 1280, 720))
    }

    @Test
    fun computeSpeedHudMargins_keepsPhysicalRightAndBottomClearance() {
        val safe = Rect(120, 80, 1160, 660)
        val (rightMargin, bottomMargin) = CarMapSurfaceRenderer.computeSpeedHudMargins(
            safe = safe,
            surfaceWidth = 1280,
            surfaceHeight = 720,
            marginPx = 24
        )
        assertEquals(144, rightMargin) // (1280 - 1160) + 24
        assertEquals(84, bottomMargin) // (720 - 660) + 24
    }

    @Test
    fun activityMainXml_separatesSpeedCardAtBottomStartFromEndActionRailForLtrAndRtl() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder()
        val byId = mutableMapOf<String, Element>()
        fun indexLayout(file: File) {
            val doc = builder.parse(file)
            val nodes = doc.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                if (el.tagName == "include") {
                    val ref = el.getAttribute("layout").removePrefix("@layout/")
                    if (ref.isNotBlank()) indexLayout(File(file.parentFile, "$ref.xml"))
                    continue
                }
                val id = el.getAttribute("android:id")
                if (id.isNotBlank()) byId[id.substringAfter("/")] = el
            }
        }
        indexLayout(File("src/main/res/layout/activity_main.xml"))

        val bottomStartHud = byId.getValue("bottomStartHudGroup")
        assertEquals("start|bottom", bottomStartHud.getAttribute("android:layout_gravity"))
        assertEquals("14dp", bottomStartHud.getAttribute("android:layout_marginStart"))

        val speedCard = byId.getValue("speedCard")
        assertEquals("start|bottom", speedCard.getAttribute("android:layout_gravity"))
        assertEquals("bottomStartHudGroup", (speedCard.parentNode as Element).getAttribute("android:id").substringAfter("/"))

        val rightRail = byId.getValue("rightActionRail")
        assertEquals("end|bottom", rightRail.getAttribute("android:layout_gravity"))
        assertEquals("14dp", rightRail.getAttribute("android:layout_marginEnd"))

        val simPillParent = byId.getValue("btnSimPill").parentNode as Element
        assertEquals("bottomStartHudGroup", simPillParent.getAttribute("android:id").substringAfter("/"))
    }

    @Test
    fun leftAaCardsPushingStableAreaRightward_keepsHudPinnedRightWithPuckClearance() {
        val marginDp = CarMapSurfaceRenderer.HUD_EDGE_MARGIN_DP
        org.junit.Assert.assertTrue("Expected edge margin in 8..10dp, got $marginDp", marginDp in 8f..10f)

        val surfaceW = 1280
        val surfaceH = 720
        val visible = Rect(0, 48, 1280, 680)
        // Left AA maneuver/ETA card pushes stableArea.left far rightward
        val stable = Rect(420, 48, 1280, 680)
        val safe = CarMapSurfaceRenderer.resolveSafeHudArea(visible, stable, surfaceW, surfaceH)!!
        assertEquals(1280, safe.right)
        assertEquals(680, safe.bottom)

        val marginPx = marginDp.toInt() // 1dp = 1px baseline check
        val (rightMargin, bottomMargin) = CarMapSurfaceRenderer.computeSpeedHudMargins(safe, surfaceW, surfaceH, marginPx)
        assertEquals(marginPx, rightMargin)
        assertEquals(40 + marginPx, bottomMargin)

        // Puck is centered horizontally inside visibleArea; compact HUD stays far to the right of it
        val puckCenterX = (visible.left + visible.right) / 2
        val hudLeftEdge = surfaceW - rightMargin - CarSpeedHudView.FIXED_WIDTH_DP.toInt()
        org.junit.Assert.assertTrue(
            "HUD left edge ($hudLeftEdge) must remain well right of puck center ($puckCenterX)",
            hudLeftEdge > puckCenterX + 100
        )
    }
}
