package com.sahl.maps.ui

import android.app.Application
import android.graphics.Color
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.ui.map.MapRouteBitmapFactory
import com.sahl.maps.ui.map.MapRouteGeometryMath
import com.sahl.maps.ui.map.MapRouteLayerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapVisualCraftPr4Test {

    @Test
    fun clampRouteCalloutFraction_keepsCalloutsInsideSafeCorridorAwayFromEndpoints() {
        assertEquals(0.22, MapRouteRenderer.clampRouteCalloutFraction(0.0), 1e-6)
        assertEquals(0.22, MapRouteRenderer.clampRouteCalloutFraction(-0.5), 1e-6)
        assertEquals(0.22, MapRouteRenderer.clampRouteCalloutFraction(0.10), 1e-6)
        assertEquals(0.50, MapRouteRenderer.clampRouteCalloutFraction(0.50), 1e-6)
        assertEquals(0.78, MapRouteRenderer.clampRouteCalloutFraction(0.90), 1e-6)
        assertEquals(0.78, MapRouteRenderer.clampRouteCalloutFraction(1.4), 1e-6)
        assertEquals(0.50, MapRouteRenderer.clampRouteCalloutFraction(Double.NaN), 1e-6)
        assertEquals(0.50, MapRouteRenderer.clampRouteCalloutFraction(Double.POSITIVE_INFINITY), 1e-6)

        val route = (0..10).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val anchor = MapRouteGeometryMath.pickEtaPillAnchor(route, emptyList())!!
        assertTrue(
            "Callout anchor must sit cleanly away from origin puck",
            anchor.lat >= route[2].lat
        )
        assertTrue(
            "Callout anchor must sit cleanly away from destination pin",
            anchor.lat <= route[8].lat
        )
    }

    @Test
    fun createRouteChevronBitmap_producesHighContrastVisibleWhiteChevron() {
        val bmp = MapRouteBitmapFactory.createRouteChevronBitmap()
        assertFalse(bmp.isRecycled)
        assertEquals(64, bmp.width)
        assertEquals(64, bmp.height)

        var brightWhitePixels = 0
        var darkOutlinePixels = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val px = bmp.getPixel(x, y)
                val a = Color.alpha(px)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                if (a >= 150 && r >= 230 && g >= 230 && b >= 230) brightWhitePixels++
                if (a >= 40 && r <= 40 && g <= 60 && b <= 50) darkOutlinePixels++
            }
        }
        assertTrue("Chevron must contain crisp high-contrast white fill pixels ($brightWhitePixels)", brightWhitePixels >= 60)
        assertTrue("Chevron must contain subtle dark-emerald outline/shadow pixels ($darkOutlinePixels)", darkOutlinePixels >= 40)
    }

    @Test
    fun createPuckGroundingShadowBitmap_rendersSoftRadialDarkEmeraldShadow() {
        val bmp = MapRouteBitmapFactory.createPuckGroundingShadowBitmap()
        assertFalse(bmp.isRecycled)
        assertEquals(144, bmp.width)
        assertEquals(144, bmp.height)
        assertEquals("Shadow corner must be transparent", 0, Color.alpha(bmp.getPixel(0, 0)))
        val centerAlpha = Color.alpha(bmp.getPixel(72, 76))
        assertTrue("Shadow center must have grounded dark emerald opacity ($centerAlpha)", centerAlpha >= 140)
        assertTrue(
            "Grounding shadow multiplier should give 3D SUV crisp separation above route",
            MapRouteRenderer.VEHICLE_SHADOW_SIZE_MULTIPLIER > 1.05f
        )
    }

    @Test
    fun statusBarScrim_presentNonInteractiveInLayoutAndMatchesThemeGradients() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val doc = factory.newDocumentBuilder().parse(File("src/main/res/layout/activity_main.xml"))
        val allElements = doc.getElementsByTagName("*")
        assertTrue(
            "activity_main.xml has ${allElements.length} views (must stay <= 80)",
            allElements.length <= 80
        )

        var scrimEl: Element? = null
        for (i in 0 until allElements.length) {
            val el = allElements.item(i) as Element
            if (el.getAttribute("android:id") == "@+id/statusBarScrim") {
                scrimEl = el
                break
            }
        }
        assertTrue("activity_main.xml must declare @+id/statusBarScrim", scrimEl != null)
        assertEquals("false", scrimEl!!.getAttribute("android:clickable"))
        assertEquals("false", scrimEl.getAttribute("android:focusable"))
        assertEquals("no", scrimEl.getAttribute("android:importantForAccessibility"))

        val dark = HorizonHazePolicy.statusBarScrimColors(isDark = true)
        assertEquals(0xD90A1814.toInt(), dark[0])
        assertEquals(0x000A1814, dark[1])

        val day = HorizonHazePolicy.statusBarScrimColors(isDark = false)
        assertEquals(0xC8F7F5EE.toInt(), day[0])
        assertEquals(0x00F7F5EE, day[1])
    }

    @Test
    fun cameraCollisionPolicy_decluttersOverviewAndProtectsAlertedActiveCameras() {
        val overview = MapRouteLayerPolicy.cameraCollisionPolicy(isAlertedActive = false)
        assertFalse("Overview camera layer must declutter stacked pins", overview.allowOverlap)
        assertFalse("Overview camera layer must participate in placement", overview.ignorePlacement)
        assertTrue("Overview camera layer must enforce icon padding", overview.iconPaddingDp >= 4f)

        val alerted = MapRouteLayerPolicy.cameraCollisionPolicy(isAlertedActive = true)
        assertTrue("Alerted/approaching camera must never be hidden", alerted.allowOverlap)
        assertTrue("Alerted/approaching camera must ignore placement", alerted.ignorePlacement)
        assertEquals(0f, alerted.iconPaddingDp, 0.001f)
    }
}
