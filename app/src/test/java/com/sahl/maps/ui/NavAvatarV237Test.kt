package com.sahl.maps.ui

import android.app.Application
import android.graphics.Color
import com.sahl.maps.data.VehiclePuckStyle
import com.sahl.maps.nav.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.style.layers.Property
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavAvatarV237Test {

    @Test
    fun all6Arrows_renderDistinctPrimaryColorsNeverAllWhite() {
        val ctx = RuntimeEnvironment.getApplication()
        NavAvatarRenderer.init(ctx)

        val arrows = VehiclePuckStyle.arrows
        assertEquals(6, arrows.size)

        val primaryColors = mutableSetOf<Int>()
        for (arrow in arrows) {
            val expectedPrimary = NavAvatarRenderer.arrowPrimaryColor(arrow)
            primaryColors.add(expectedPrimary)

            val bmp = NavAvatarRenderer.renderVehiclePuck(arrow)
            assertFalse(bmp.isRecycled)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.width)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.height)

            // Verify the rendered bitmap actually contains its expected primary fill color
            var foundPrimary = false
            for (y in 20 until bmp.height - 20 step 2) {
                for (x in 20 until bmp.width - 20 step 2) {
                    val px = bmp.getPixel(x, y)
                    if (Color.alpha(px) > 200 && colorsClose(px, expectedPrimary, tol = 28)) {
                        foundPrimary = true
                        break
                    }
                }
                if (foundPrimary) break
            }
            assertTrue(
                "Arrow ${arrow.storageId} did not contain expected primary color #${Integer.toHexString(expectedPrimary)}",
                foundPrimary
            )
        }
        assertEquals("All 6 curated arrows must have distinct primary colors", 6, primaryColors.size)
    }

    @Test
    fun all6OemVehicleSprites_existLoadWithTransparentCorners() {
        val ctx = RuntimeEnvironment.getApplication()
        NavAvatarRenderer.init(ctx)

        val vehicles = VehiclePuckStyle.vehicles
        assertEquals(6, vehicles.size)

        for (vehicle in vehicles) {
            assertTrue("${vehicle.name} must have a valid drawableRes", vehicle.drawableRes != 0)
            val bmp = NavAvatarRenderer.decodeVehicleSprite(vehicle.drawableRes)
            assertNotNull("Failed to decode ${vehicle.storageId}", bmp)
            bmp!!
            assertTrue("Width must be > 0 for ${vehicle.storageId}", bmp.width > 0)
            assertTrue("Height must be > 0 for ${vehicle.storageId}", bmp.height > 0)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.width)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, bmp.height)

            // All 4 corners must be transparent
            val corners = listOf(
                bmp.getPixel(0, 0),
                bmp.getPixel(bmp.width - 1, 0),
                bmp.getPixel(0, bmp.height - 1),
                bmp.getPixel(bmp.width - 1, bmp.height - 1)
            )
            for (c in corners) {
                assertEquals(
                    "Corner pixel for ${vehicle.storageId} must be transparent (alpha=0), got alpha=${Color.alpha(c)}",
                    0,
                    Color.alpha(c)
                )
            }
        }
    }

    @Test
    fun legacySavedAvatarIds_migrateCleanlyToPearlWhite() {
        val legacyIds = listOf(
            "",
            "   ",
            "OEM_WHITE_ARROW",
            "CERAMIC_BLUE_PUCK",
            "COMPASS_DISC_ARROW",
            "GOLD_CHEVRON",
            "EMERALD_ARROW",
            "CARBON_GOLD_ARROW",
            "GOLD_IVORY_CHEVRON",
            "CRIMSON_TITANIUM_ARROW",
            "APEX_ORANGE_ARROW",
            "SUV_3D",
            "VIP_4X4",
            "GOLD_HYPERCAR",
            "STEALTH",
            "F1_RACER",
            "CRIMSON_GT",
            "STEALTH_JET",
            "TOTALLY_UNKNOWN_FUTURE_ID"
        )
        for (raw in legacyIds) {
            assertEquals(VehiclePuckStyle.PEARL_WHITE, VehiclePuckStyle.fromStorage(raw))
        }
    }

    @Test
    fun shortestArcHeadingInterpolation_handles355To5WraparoundCleanly() {
        assertEquals(0.14f, MapRouteRenderer.PUCK_BEARING_SMOOTH_TAU_SEC, 1e-4f)

        // Shortest delta check
        assertEquals(10f, GeoMath.shortestAngleDelta(355f, 5f), 0.01f)
        assertEquals(-10f, GeoMath.shortestAngleDelta(5f, 355f), 0.01f)

        // Forward wraparound: 355° -> 5° must stay near north (355..360 or 0..5), never crossing 180°
        var heading = 355f
        repeat(20) {
            val next = MapRouteRenderer.smoothPuckBearing(heading, 5f, dtSec = 0.033f)
            assertTrue(
                "355->5 wraparound jumped away from north: $next",
                next >= 355f || next <= 5.01f
            )
            heading = next
        }
        assertTrue("Expected heading to converge near 5°, was $heading",
            kotlin.math.abs(GeoMath.shortestAngleDelta(heading, 5f)) < 1.0f
        )

        // Reverse wraparound: 5° -> 355° must stay near north (0..5 or 355..360)
        heading = 5f
        repeat(20) {
            val next = MapRouteRenderer.smoothPuckBearing(heading, 355f, dtSec = 0.033f)
            assertTrue(
                "5->355 wraparound jumped away from north: $next",
                next <= 5f || next >= 354.99f
            )
            heading = next
        }
        assertTrue("Expected heading to converge near 355°, was $heading",
            kotlin.math.abs(GeoMath.shortestAngleDelta(heading, 355f)) < 1.0f
        )
    }

    @Test
    fun allPucksAndVehicles_useTrue3DRoadPlanePitchAlignment() {
        for (style in VehiclePuckStyle.entries) {
            assertEquals(
                "Style ${style.storageId} must lie flat on the road plane",
                Property.ICON_PITCH_ALIGNMENT_MAP,
                MapRouteRenderer.studioPuckPitchAlignment(style)
            )
        }
    }

    private fun colorsClose(c1: Int, c2: Int, tol: Int): Boolean {
        return kotlin.math.abs(Color.red(c1) - Color.red(c2)) <= tol &&
            kotlin.math.abs(Color.green(c1) - Color.green(c2)) <= tol &&
            kotlin.math.abs(Color.blue(c1) - Color.blue(c2)) <= tol
    }
}
