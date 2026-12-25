package com.sahl.maps.ui

import android.app.Application
import android.graphics.Color
import android.util.DisplayMetrics
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.VehicleAtlasTracker
import com.sahl.maps.data.VehiclePitchBand
import com.sahl.maps.data.VehiclePuckStyle
import com.sahl.maps.data.VehicleTurntableCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.style.layers.Property
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VehicleTurntable25DV239Test {

    @Test
    fun relativeYawDeg_computesShortestSignedAngleAcrossWraparound() {
        assertEquals(0f, VehicleTurntableCatalog.computeRelativeYawDeg(0f, 0f), 0.01f)
        assertEquals(20f, VehicleTurntableCatalog.computeRelativeYawDeg(350f, 10f), 0.01f)
        assertEquals(-20f, VehicleTurntableCatalog.computeRelativeYawDeg(10f, 350f), 0.01f)
        assertEquals(90f, VehicleTurntableCatalog.computeRelativeYawDeg(270f, 0f), 0.01f)
        assertEquals(-90f, VehicleTurntableCatalog.computeRelativeYawDeg(0f, 270f), 0.01f)
        assertEquals(180f, VehicleTurntableCatalog.computeRelativeYawDeg(0f, 180f), 0.01f)
        assertEquals(180f, VehicleTurntableCatalog.computeRelativeYawDeg(180f, 0f), 0.01f)
        assertEquals(0f, VehicleTurntableCatalog.computeRelativeYawDeg(Float.NaN, 45f), 0.01f)
    }

    @Test
    fun turntableQuantization_coversFull360WithDense5DegChaseAnd20DegBirdseye() {
        assertEquals(36, VehicleTurntableCatalog.CHASE_YAW_ANGLES.size)
        assertEquals(18, VehicleTurntableCatalog.BIRDSEYE_YAW_ANGLES.size)

        // Chase 3D dense 5-degree window across -45..+45
        for (deg in -45..45 step 5) {
            assertEquals(deg, VehicleTurntableCatalog.quantizeYawDeg(deg.toFloat(), VehiclePitchBand.CHASE_3D))
            assertEquals(deg, VehicleTurntableCatalog.quantizeYawDeg(deg + 2.1f, VehiclePitchBand.CHASE_3D))
            assertEquals(deg, VehicleTurntableCatalog.quantizeYawDeg(deg - 2.1f, VehiclePitchBand.CHASE_3D))
        }
        // Chase 3D 15-degree outer circle + wraparound across +-180
        assertEquals(60, VehicleTurntableCatalog.quantizeYawDeg(55f, VehiclePitchBand.CHASE_3D))
        assertEquals(-60, VehicleTurntableCatalog.quantizeYawDeg(-55f, VehiclePitchBand.CHASE_3D))
        assertEquals(90, VehicleTurntableCatalog.quantizeYawDeg(94f, VehiclePitchBand.CHASE_3D))
        assertEquals(180, VehicleTurntableCatalog.quantizeYawDeg(-180f, VehiclePitchBand.CHASE_3D))
        assertEquals(180, VehicleTurntableCatalog.quantizeYawDeg(-174f, VehiclePitchBand.CHASE_3D))
        assertEquals(-165, VehicleTurntableCatalog.quantizeYawDeg(-171f, VehiclePitchBand.CHASE_3D))

        // Bird's-Eye 20-degree quantization across full 360
        for (deg in -160..180 step 20) {
            assertEquals(deg, VehicleTurntableCatalog.quantizeYawDeg(deg.toFloat(), VehiclePitchBand.BIRDSEYE_APPROACH))
        }
        assertEquals(20, VehicleTurntableCatalog.quantizeYawDeg(24f, VehiclePitchBand.BIRDSEYE_APPROACH))
        assertEquals(-20, VehicleTurntableCatalog.quantizeYawDeg(-26f, VehiclePitchBand.BIRDSEYE_APPROACH))
        assertEquals(180, VehicleTurntableCatalog.quantizeYawDeg(-175f, VehiclePitchBand.BIRDSEYE_APPROACH))

        // 2D Top-Down always quantizes to 0 (rotation handled by MapLibre iconRotate on map plane)
        assertEquals(0, VehicleTurntableCatalog.quantizeYawDeg(137f, VehiclePitchBand.TOP_DOWN_2D))
        assertEquals(0, VehicleTurntableCatalog.quantizeYawDeg(-42f, VehiclePitchBand.TOP_DOWN_2D))
    }

    @Test
    fun pitchBandTransitions_andViewportVsMapAlignmentSwitching() {
        assertEquals(VehiclePitchBand.CHASE_3D, VehicleTurntableCatalog.pitchBandFor(55.0))
        assertEquals(VehiclePitchBand.CHASE_3D, VehicleTurntableCatalog.pitchBandFor(35.0))
        assertEquals(VehiclePitchBand.BIRDSEYE_APPROACH, VehicleTurntableCatalog.pitchBandFor(34.9))
        assertEquals(VehiclePitchBand.BIRDSEYE_APPROACH, VehicleTurntableCatalog.pitchBandFor(25.0))
        assertEquals(VehiclePitchBand.BIRDSEYE_APPROACH, VehicleTurntableCatalog.pitchBandFor(15.0))
        assertEquals(VehiclePitchBand.TOP_DOWN_2D, VehicleTurntableCatalog.pitchBandFor(14.9))
        assertEquals(VehiclePitchBand.TOP_DOWN_2D, VehicleTurntableCatalog.pitchBandFor(0.0))

        // White 4x4 (3D) switches cleanly between VIEWPORT + BOTTOM anchor (>= 15 deg) and MAP + CENTER (< 15 deg)
        val suv = VehiclePuckStyle.CAR_WHITE_4X4
        assertTrue(suv.hasTurntable3D)
        for (pitch3d in listOf(55.0, 35.0, 25.0, 15.0)) {
            assertEquals(Property.ICON_PITCH_ALIGNMENT_VIEWPORT, MapRouteRenderer.studioPuckPitchAlignment(suv, pitch3d))
            assertEquals(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT, MapRouteRenderer.studioPuckRotationAlignment(suv, pitch3d))
            assertEquals(Property.ICON_ANCHOR_BOTTOM, MapRouteRenderer.studioPuckAnchor(suv, pitch3d))
            assertEquals(VehicleTurntableCatalog.ICON_OFFSET_Y_3D_DP, MapRouteRenderer.studioPuckOffset(suv, pitch3d)[1], 0.01f)
        }
        for (pitch2d in listOf(14.9, 5.0, 0.0)) {
            assertEquals(Property.ICON_PITCH_ALIGNMENT_MAP, MapRouteRenderer.studioPuckPitchAlignment(suv, pitch2d))
            assertEquals(Property.ICON_ROTATION_ALIGNMENT_MAP, MapRouteRenderer.studioPuckRotationAlignment(suv, pitch2d))
            assertEquals(Property.ICON_ANCHOR_CENTER, MapRouteRenderer.studioPuckAnchor(suv, pitch2d))
            assertEquals(0f, MapRouteRenderer.studioPuckOffset(suv, pitch2d)[1], 0.01f)
        }

        // All 6 Navigation Arrows stay strictly MAP-aligned at every pitch
        for (arrow in VehiclePuckStyle.arrows) {
            assertFalse(arrow.hasTurntable3D)
            for (pitch in listOf(0.0, 25.0, 55.0)) {
                assertEquals(Property.ICON_PITCH_ALIGNMENT_MAP, MapRouteRenderer.studioPuckPitchAlignment(arrow, pitch))
                assertEquals(Property.ICON_ROTATION_ALIGNMENT_MAP, MapRouteRenderer.studioPuckRotationAlignment(arrow, pitch))
                assertEquals(Property.ICON_ANCHOR_CENTER, MapRouteRenderer.studioPuckAnchor(arrow, pitch))
            }
        }
    }

    @Test
    fun styleAtlasTracker_registersOnlyActiveVehicleAndEvictsOldFramesOnSwitch() {
        val tracker = VehicleAtlasTracker()
        val liveAtlas = LinkedHashSet<String>()
        val removedLog = mutableListOf<String>()
        var loadCount = 0

        val loadIds: (VehiclePuckStyle) -> Collection<String> = { style ->
            loadCount++
            VehicleTurntableCatalog.allAtlasEntries(style).map { it.imageId }
        }

        // 1. Selecting White 4x4 registers exactly 56 images (36 chase + 18 bird's-eye + 1 top-down + 1 shadow)
        val uploaded1 = tracker.syncToVehicle(
            targetStyle = VehiclePuckStyle.CAR_WHITE_4X4,
            loadImageIds = loadIds,
            onUpload = { liveAtlas.addAll(it) },
            onRemove = { liveAtlas.remove(it); removedLog.add(it) }
        )
        assertEquals(56, uploaded1)
        assertEquals(56, liveAtlas.size)
        assertEquals(1, loadCount)
        assertEquals(VehiclePuckStyle.CAR_WHITE_4X4.storageId, tracker.activeVehicleKey)
        assertTrue(removedLog.isEmpty())

        // 2. Re-applying White 4x4 is a zero-cost no-op (no duplicate decode or GPU upload)
        val uploaded2 = tracker.syncToVehicle(
            targetStyle = VehiclePuckStyle.CAR_WHITE_4X4,
            loadImageIds = loadIds,
            onUpload = { liveAtlas.addAll(it) },
            onRemove = { liveAtlas.remove(it); removedLog.add(it) }
        )
        assertEquals(0, uploaded2)
        assertEquals(1, loadCount)
        assertEquals(56, liveAtlas.size)

        // 3. Switching to a Navigation Arrow evicts ALL 56 vehicle atlas frames cleanly
        val uploaded3 = tracker.syncToVehicle(
            targetStyle = VehiclePuckStyle.PEARL_WHITE,
            loadImageIds = loadIds,
            onUpload = { liveAtlas.addAll(it) },
            onRemove = { liveAtlas.remove(it); removedLog.add(it) }
        )
        assertEquals(0, uploaded3)
        assertEquals(56, removedLog.size)
        assertTrue("All old vehicle images must be removed from style atlas", liveAtlas.isEmpty())
        assertNull(tracker.activeVehicleKey)
        assertTrue(tracker.registeredImageIds.isEmpty())

        // 4. Switching directly to another 3D vehicle (Apex GT) cleanly uploads its 56 frames
        val uploaded4 = tracker.syncToVehicle(
            targetStyle = VehiclePuckStyle.CAR_APEX_GT,
            loadImageIds = loadIds,
            onUpload = { liveAtlas.addAll(it) },
            onRemove = { liveAtlas.remove(it); removedLog.add(it) }
        )
        assertEquals(56, uploaded4)
        assertEquals(56, liveAtlas.size)
        assertEquals(2, loadCount)
        assertEquals(VehiclePuckStyle.CAR_APEX_GT.storageId, tracker.activeVehicleKey)

        // 5. Switching from Apex GT to White 4x4 evicts all 56 Apex GT frames first
        val uploaded5 = tracker.syncToVehicle(
            targetStyle = VehiclePuckStyle.CAR_WHITE_4X4,
            loadImageIds = loadIds,
            onUpload = { liveAtlas.addAll(it) },
            onRemove = { liveAtlas.remove(it); removedLog.add(it) }
        )
        assertEquals(56, uploaded5)
        assertEquals(56, liveAtlas.size)
        assertEquals(112, removedLog.size)
        assertEquals(3, loadCount)
        assertEquals(VehiclePuckStyle.CAR_WHITE_4X4.storageId, tracker.activeVehicleKey)
    }

    @Test
    fun allSixVehicleTurntableAssets_decodeAll56FramesCrisplyAt144x144WithTransparentCorners() {
        val ctx = RuntimeEnvironment.getApplication()
        NavAvatarRenderer.init(ctx)

        assertEquals(6, VehiclePuckStyle.vehicles.size)
        for (style in VehiclePuckStyle.vehicles) {
            assertTrue("${style.name} must have turntableAssetDir configured", style.hasTurntable3D)
            val entries = VehicleTurntableCatalog.allAtlasEntries(style)
            assertEquals("${style.name} must enumerate 56 atlas entries", 56, entries.size)

            val pack = NavAvatarRenderer.loadVehicleTurntablePack(style)
            assertEquals("Expected all 56 ${style.storageId} WebP assets to decode", 56, pack.size)

            for ((id, bmp) in pack) {
                assertFalse("Bitmap $id must not be recycled", bmp.isRecycled)
                assertEquals("Bitmap $id width must be 144px", VehicleTurntableCatalog.SPRITE_SIZE_PX, bmp.width)
                assertEquals("Bitmap $id height must be 144px", VehicleTurntableCatalog.SPRITE_SIZE_PX, bmp.height)
                assertEquals("Bitmap $id density must be DENSITY_XHIGH for Phone/AA parity", DisplayMetrics.DENSITY_XHIGH, bmp.density)

                // Verify transparent corners
                assertEquals("Top-left corner of $id must be transparent", 0, Color.alpha(bmp.getPixel(0, 0)))
                assertEquals("Top-right corner of $id must be transparent", 0, Color.alpha(bmp.getPixel(bmp.width - 1, 0)))
                assertEquals("Bottom-left corner of $id must be transparent", 0, Color.alpha(bmp.getPixel(0, bmp.height - 1)))
                assertEquals("Bottom-right corner of $id must be transparent", 0, Color.alpha(bmp.getPixel(bmp.width - 1, bmp.height - 1)))

                // Verify non-empty visible content
                var visiblePixels = 0
                for (y in 16 until bmp.height - 16 step 4) {
                    for (x in 16 until bmp.width - 16 step 4) {
                        if (Color.alpha(bmp.getPixel(x, y)) > 20) visiblePixels++
                    }
                }
                assertTrue("Bitmap $id had too few visible pixels: $visiblePixels", visiblePixels >= 40)
            }

            // Settings preview bitmap should decode from chase_p30 to 256x256 with transparent corners
            val preview = NavAvatarRenderer.renderVehiclePuck(style)
            assertNotNull(preview)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, preview.width)
            assertEquals(NavAvatarRenderer.BITMAP_SIZE, preview.height)
            assertEquals(0, Color.alpha(preview.getPixel(0, 0)))
        }
    }

    @Test
    fun vehicleZoomScaling_scalesProportionallyAcrossManeuverZoomRangeAndLayerOrder() {
        val phoneStops = MapRouteRenderer.vehicleTurntableScaleStops(isCarSurface = false, userScale = 1.0f)
        val carStops = MapRouteRenderer.vehicleTurntableScaleStops(isCarSurface = true, userScale = 1.0f)
        assertTrue(phoneStops.size >= 5)
        for (i in 1 until phoneStops.size) {
            assertTrue("Zoom stops must be strictly increasing", phoneStops[i].first > phoneStops[i - 1].first)
            assertTrue("Scale stops must increase with zoom", phoneStops[i].second > phoneStops[i - 1].second)
        }
        val z15 = phoneStops.first { it.first == 15.0f }.second
        val z185 = phoneStops.first { it.first == 18.5f }.second
        assertTrue("Scale must grow meaningfully from zoom 15.0 ($z15) to 18.5 ($z185)", z185 > z15 * 1.5f)
        assertTrue("Android Auto surface scale should be slightly larger than phone", carStops.first().second > phoneStops.first().second)

        // LYR_USER_SHADOW must sit strictly below LYR_USER_CHEVRON inside PUCK_LAYER_IDS
        val shadowIdx = MapRouteRenderer.PUCK_LAYER_IDS.indexOf(MapRouteRenderer.LYR_USER_SHADOW)
        val chevronIdx = MapRouteRenderer.PUCK_LAYER_IDS.indexOf(MapRouteRenderer.LYR_USER_CHEVRON)
        assertTrue("LYR_USER_SHADOW must be registered in PUCK_LAYER_IDS", shadowIdx >= 0)
        assertTrue("LYR_USER_SHADOW ($shadowIdx) must sit directly below LYR_USER_CHEVRON ($chevronIdx)", shadowIdx < chevronIdx)
    }

    @Test
    fun turnInParallax_vehicleHeadingLeadsTrailingChaseCameraDuringTurn() {
        assertTrue(
            "Chase camera tau (${MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC}) must trail vehicle steering tau (${MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC})",
            MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC > MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC * 3f
        )

        // Simulate entering a right-hand turn: initial heading 0 deg -> route turns to 45 deg
        var puckBearing = 0f
        var camBearing = 0f
        var maxRelYaw = 0f
        val dt = 1f / 60f

        repeat(45) { // 0.75s into a right turn
            puckBearing = MapRouteRenderer.smoothPuckBearing(
                currentDeg = puckBearing,
                targetDeg = 45f,
                dtSec = dt,
                tauSec = MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC
            )
            camBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = camBearing,
                targetDeg = puckBearing,
                dtSec = dt,
                tauSec = MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC
            )
            val relYaw = VehicleTurntableCatalog.computeRelativeYawDeg(camBearing, puckBearing)
            if (relYaw > maxRelYaw) maxRelYaw = relYaw
        }

        assertTrue(
            "Expected natural 3D turn-in yaw separation in [12..32] deg, got $maxRelYaw",
            maxRelYaw in 12f..32f
        )

        // Continue straight for 2 seconds -> camera glides smoothly behind the car and relYaw returns near 0
        repeat(120) {
            puckBearing = MapRouteRenderer.smoothPuckBearing(puckBearing, 45f, dt, MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC)
            camBearing = MapRouteRenderer.smoothBearingCircular(camBearing, puckBearing, dt, MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC)
        }
        val settledYaw = abs(VehicleTurntableCatalog.computeRelativeYawDeg(camBearing, puckBearing))
        assertTrue("Expected camera to settle behind vehicle (< 1 deg), got $settledYaw", settledYaw < 1.0f)
    }

    @Test
    fun choreographerNavLoop_exposesRelativeYawAndCameraPitchOnFrameState() {
        val frames = mutableListOf<ChoreographerNavLoop.FrameState>()
        val loop = ChoreographerNavLoop { frames.add(it) }
        val start = GeoPoint(25.2854, 51.5310)
        loop.onLocationFix(
            target = start,
            targetBearing = 30f,
            speedKmh = 40f,
            isActiveNav = true
        )
        assertTrue(frames.isNotEmpty())
        val first = frames.first()
        assertEquals(0f, first.relativeYawDeg, 0.5f)
        assertTrue("Active nav pitch should be in 3D Chase band (>= 35 deg)", first.cameraPitch >= VehicleTurntableCatalog.CHASE_MIN_PITCH_DEG)
        loop.cancel()
    }
}
