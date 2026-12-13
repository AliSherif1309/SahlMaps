package com.sahl.maps.data

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NavAvatarTest {

    @Test
    fun prefs_defaultAndRoundTripAllStylesAndColors() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, prefs.navAvatarStyle)
        assertEquals(NavAvatarColor.PEARL_WHITE, prefs.navAvatarColor)

        for (style in NavAvatarStyle.entries) {
            prefs.navAvatarStyle = style
            assertEquals(style, MapsPrefs(ctx).navAvatarStyle)
        }
        for (color in NavAvatarColor.entries) {
            prefs.navAvatarColor = color
            assertEquals(color, MapsPrefs(ctx).navAvatarColor)
        }
    }

    @Test
    fun prefs_corruptedValuesFallBackSafely() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit()
            .putString("nav_avatar_style", "UNKNOWN_STYLE_XYZ")
            .putString("nav_avatar_color", "UNKNOWN_COLOR_XYZ")
            .commit()

        val prefs = MapsPrefs(ctx)
        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, prefs.navAvatarStyle)
        assertEquals(NavAvatarColor.PEARL_WHITE, prefs.navAvatarColor)
    }

    @Test
    fun zoomScaleCurve_isMonotonicCompactAtLowZoomAndProminentAtHighZoom() {
        val z8 = NavPuckScale.scaleForZoom(8.0)
        val z11 = NavPuckScale.scaleForZoom(11.0)
        val z14_5 = NavPuckScale.scaleForZoom(14.5)
        val z17 = NavPuckScale.scaleForZoom(17.0)
        val z20_5 = NavPuckScale.scaleForZoom(20.5)
        val z22 = NavPuckScale.scaleForZoom(22.0)

        assertEquals(NavPuckScale.STOPS.first().second, z8, 0.0001f)
        assertEquals(NavPuckScale.STOPS.last().second, z22, 0.0001f)
        assertTrue(z11 < z14_5)
        assertTrue(z14_5 < z17)
        assertTrue(z17 < z20_5)
        assertTrue(z11 <= 0.36f)
        assertTrue(z14_5 in 0.50f..0.65f)
        assertTrue(z17 >= 0.80f)
    }

    @Test
    fun bespoke3dAssets_wiredOnlyForFlagshipFourStyles() {
        assertNotNull(NavAvatarStyle.FLOATING_ARROW_3D.drawableRes3d)
        assertNotNull(NavAvatarStyle.SEDAN.drawableRes3d)
        assertNotNull(NavAvatarStyle.SPORT_COUPE.drawableRes3d)
        assertNotNull(NavAvatarStyle.SUV_4X4.drawableRes3d)

        assertNull(NavAvatarStyle.SHARP_GOLD_ARROW.drawableRes3d)
        assertNull(NavAvatarStyle.CLASSIC_RING.drawableRes3d)
        assertNull(NavAvatarStyle.PICKUP_4X4.drawableRes3d)
    }
}
