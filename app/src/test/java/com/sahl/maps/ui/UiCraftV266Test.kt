package com.sahl.maps.ui

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class UiCraftV266Test {

    @Test
    fun glassSurfaceDrawable_hasTwoLayersWithSpecularRimForDarkAndLight() {
        val ctx = RuntimeEnvironment.getApplication()
        val darkPal = SahlUiPalette.of(ctx, isDark = true)
        val lightPal = SahlUiPalette.of(ctx, isDark = false)

        val darkGlass = glassSurfaceDrawable(darkPal.glassSurface, darkPal.hairline, 20f, ctx)
        val lightGlass = glassSurfaceDrawable(lightPal.glassSurface, lightPal.hairline, 20f, ctx)

        assertTrue(darkGlass is LayerDrawable)
        assertTrue(lightGlass is LayerDrawable)
        assertEquals(2, (darkGlass as LayerDrawable).numberOfLayers)
        assertEquals(2, (lightGlass as LayerDrawable).numberOfLayers)
    }

    @Test
    fun tonalCircleDrawable_adaptsBetweenDohaDuskAndDaylightCream() {
        val ctx = RuntimeEnvironment.getApplication()
        val darkPal = SahlUiPalette.of(ctx, isDark = true)
        val lightPal = SahlUiPalette.of(ctx, isDark = false)

        val darkCircle = SahlDesignComponents.tonalCircleDrawable(ctx, darkPal)
        val lightCircle = SahlDesignComponents.tonalCircleDrawable(ctx, lightPal)

        assertEquals(GradientDrawable.OVAL, darkCircle.shape)
        assertEquals(GradientDrawable.OVAL, lightCircle.shape)
        assertNotEquals(darkCircle.color?.defaultColor, lightCircle.color?.defaultColor)
    }

    @Test
    fun createSheetRoot_usesAdaptiveHandleColorDrawable() {
        val ctx = RuntimeEnvironment.getApplication()
        val darkPal = SahlUiPalette.of(ctx, isDark = true)
        val lightPal = SahlUiPalette.of(ctx, isDark = false)

        val darkRoot = createSheetRoot(ctx, darkPal)
        val lightRoot = createSheetRoot(ctx, lightPal)

        val darkHandle = darkRoot.getChildAt(0).background as GradientDrawable
        val lightHandle = lightRoot.getChildAt(0).background as GradientDrawable

        assertEquals(darkPal.handleColor, darkHandle.color?.defaultColor)
        assertEquals(lightPal.handleColor, lightHandle.color?.defaultColor)
        assertNotEquals(darkPal.handleColor, lightPal.handleColor)
    }

    @Test
    fun buildSearchSkeletonView_hasStaggeredWidthsAndDistancePlaceholder() {
        val ctx = RuntimeEnvironment.getApplication()
        val pal = SahlUiPalette.of(ctx, isDark = true)

        val (skeleton, animator) = buildSearchSkeletonView(ctx, pal, rows = 4)
        try {
            val container = skeleton as LinearLayout
            // 4 rows + 3 hairline dividers
            assertEquals(7, container.childCount)
            val row0 = container.getChildAt(0) as LinearLayout
            val row1 = container.getChildAt(2) as LinearLayout
            // Each row: avatar + textCol + distancePill placeholder
            assertEquals(3, row0.childCount)
            assertEquals(3, row1.childCount)
            val col0Title = (row0.getChildAt(1) as LinearLayout).getChildAt(0)
            val col1Title = (row1.getChildAt(1) as LinearLayout).getChildAt(0)
            assertNotEquals(col0Title.layoutParams.width, col1Title.layoutParams.width)
        } finally {
            animator.cancel()
        }
    }

    @Test
    fun paletteContrastTokenContracts_remainExact() {
        assertEquals(0xFF05664D.toInt(), SahlUiPalette.COLOR_ETA_DAY)
        assertEquals(0xFF1FD199.toInt(), SahlUiPalette.COLOR_ETA_NIGHT)
        assertEquals(0xFFB45309.toInt(), SahlUiPalette.COLOR_TRAFFIC_MOD_DAY)
        assertEquals(0xFFF59E0B.toInt(), SahlUiPalette.COLOR_TRAFFIC_MOD_NIGHT)
        assertEquals(0xF7FFFFFF.toInt(), SahlUiPalette.COLOR_SPEED_CARD_BG_DAY)
        assertEquals(0x38053328.toInt(), SahlUiPalette.COLOR_SPEED_CARD_BORDER_DAY)
        assertEquals(0xF7FEF2F2.toInt(), SahlUiPalette.COLOR_SPEED_CARD_RED_BG_DAY)
        assertEquals(0xEB350C10.toInt(), SahlUiPalette.COLOR_SPEED_CARD_RED_BG_NIGHT)
        assertEquals(0xFFB91C1C.toInt(), SahlUiPalette.COLOR_SPEED_RED_TEXT_DAY)
        assertEquals(0xFFFEE2E2.toInt(), SahlUiPalette.COLOR_SPEED_RED_TEXT_NIGHT)
        assertEquals(0xFFEF4444.toInt(), SahlUiPalette.COLOR_SPEED_RED_BORDER)
        assertEquals(0xFF007A5E.toInt(), SahlUiPalette.COLOR_SPEED_UNIT_DAY)
    }
}
