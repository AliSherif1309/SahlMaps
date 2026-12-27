package com.sahl.maps.ui

import android.app.Application
import com.sahl.maps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SahlIconsAndSettingsUiTest {

    @Test
    fun bespokeSahlIcons_existAndUseUnified24x24VectorViewport() {
        val requiredIcons = listOf(
            "ic_search.xml",
            "ic_settings.xml",
            "ic_layers.xml",
            "ic_mosque.xml",
            "ic_home.xml",
            "ic_work.xml",
            "ic_nav_arrow.xml",
            "ic_compass.xml",
            "ic_speed_camera.xml",
            "ic_sahl_appearance.xml",
            "ic_sahl_car.xml",
            "ic_sahl_highway.xml",
            "ic_sahl_toll.xml",
            "ic_sahl_ferry.xml",
            "ic_sahl_crescent.xml",
            "ic_sahl_map_engine.xml",
            "ic_sahl_info.xml",
            "ic_sahl_edit.xml",
            "ic_sahl_key.xml",
            "ic_sahl_check.xml"
        )
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val drawableDir = File("src/main/res/drawable")
        for (name in requiredIcons) {
            val f = File(drawableDir, name)
            assertTrue("Missing custom Sahl icon: $name", f.exists())
            val doc = factory.newDocumentBuilder().parse(f)
            val root = doc.documentElement
            assertEquals("Expected <vector> root in $name", "vector", root.tagName)
            assertEquals("24", root.getAttribute("android:viewportWidth"))
            assertEquals("24", root.getAttribute("android:viewportHeight"))
            assertTrue("Expected at least one <path> in $name", doc.getElementsByTagName("path").length >= 1)
        }
    }

    @Test
    fun sahlDesignComponents_adaptAccentBetweenDaylightCreamAndDohaDusk() {
        val ctx = RuntimeEnvironment.getApplication()
        val darkPal = SahlUiPalette.of(ctx, isDark = true)
        val lightPal = SahlUiPalette.of(ctx, isDark = false)

        assertEquals(darkPal.gold, SahlDesignComponents.accentOf(darkPal))
        assertEquals(lightPal.emerald, SahlDesignComponents.accentOf(lightPal))
        assertNotEquals(
            SahlDesignComponents.badgeFillOf(darkPal),
            SahlDesignComponents.badgeFillOf(lightPal)
        )

        var toggledTo: Boolean? = null
        val row = SahlDesignComponents.createToggleRow(
            context = ctx,
            pal = darkPal,
            iconRes = R.drawable.ic_sahl_crescent,
            label = "Gentle remembrance",
            subtitle = "Sub",
            checked = false
        ) { toggledTo = it }
        assertEquals(3, row.childCount)
        row.performClick()
        assertEquals(true, toggledTo)
    }
}
