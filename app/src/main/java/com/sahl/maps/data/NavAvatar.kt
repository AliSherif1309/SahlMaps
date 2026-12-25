package com.sahl.maps.data

import com.sahl.maps.R
import kotlin.math.abs
import kotlin.math.pow

/**
 * Legacy compatibility enum retained for CloudSync/Settings backward compatibility.
 */
enum class NavAvatarStyle(val labelRes: Int, val drawableRes3d: Int) {
    FLOATING_ARROW_3D(R.string.avatar_style_floating_arrow, R.drawable.puck_oem_white_arrow),
    SHARP_GOLD_ARROW(R.string.avatar_style_sharp_gold, R.drawable.puck_gold_chevron),
    CLASSIC_RING(R.string.avatar_style_classic_ring, R.drawable.puck_ceramic_blue_puck),
    SUV_4X4(R.string.avatar_style_suv, R.drawable.nav_car_white_4x4),
    SEDAN(R.string.avatar_style_sedan, R.drawable.nav_car_pearl_sedan),
    SPORT_COUPE(R.string.avatar_style_sport, R.drawable.nav_car_apex_gt),
    PICKUP_4X4(R.string.avatar_style_pickup, R.drawable.nav_car_desert_gold)
}

/**
 * Camera-pitch perspective bands for multi-angle 2.5D vehicle turntables:
 * - [CHASE_3D]: MapLibre tilt >= 35 deg (rear 3D chase perspective, 36 yaw frames).
 * - [BIRDSEYE_APPROACH]: MapLibre tilt in [15, 35) deg (turn-approach bird's-eye, 18 yaw frames).
 * - [TOP_DOWN_2D]: MapLibre tilt < 15 deg (overhead 2D explore/overview, 1 frame rotated on map plane).
 */
enum class VehiclePitchBand {
    CHASE_3D,
    BIRDSEYE_APPROACH,
    TOP_DOWN_2D
}

/**
 * Curated Navigation Arrows (6 high-contrast vector arrows) and 3D OEM Vehicles
 * shared across Phone and Android Auto. Vehicles with a non-null [turntableAssetDir]
 * use the multi-angle perspective-aware 2.5D turntable + grounded contact shadow pipeline.
 */
enum class VehiclePuckStyle(
    val storageId: String,
    val labelRes: Int,
    val drawableRes: Int,
    val isVehicle: Boolean,
    val turntableAssetDir: String? = null
) {
    // 6 High-Contrast Curated Arrows (designed to pop over #1FD199 emerald route)
    PEARL_WHITE("pearl_white", R.string.puck_style_pearl_white, R.drawable.puck_oem_white_arrow, isVehicle = false),
    SAHL_GOLD("sahl_gold", R.string.puck_style_sahl_gold, R.drawable.puck_gold_chevron, isVehicle = false),
    QATAR_MAROON("qatar_maroon", R.string.puck_style_qatar_maroon, R.drawable.puck_crimson_titanium_arrow, isVehicle = false),
    APEX_ORANGE("apex_orange", R.string.puck_style_apex_orange, R.drawable.puck_apex_orange_arrow, isVehicle = false),
    GLACIER_BLUE("glacier_blue", R.string.puck_style_glacier_blue, R.drawable.puck_ceramic_blue_puck, isVehicle = false),
    STEALTH_GOLD("stealth_gold", R.string.puck_style_stealth_gold, R.drawable.puck_carbon_gold_arrow, isVehicle = false),

    // 3D Vehicles (all 6 use multi-angle 2.5D perspective turntables + grounded contact shadows)
    CAR_WHITE_4X4(
        "car_white_4x4",
        R.string.puck_style_car_white_4x4,
        R.drawable.nav_car_white_4x4,
        isVehicle = true,
        turntableAssetDir = "vehicles/white_4x4"
    ),
    CAR_PEARL_SEDAN(
        "car_pearl_sedan",
        R.string.puck_style_car_pearl_sedan,
        R.drawable.nav_car_pearl_sedan,
        isVehicle = true,
        turntableAssetDir = "vehicles/pearl_sedan"
    ),
    CAR_QATAR_MAROON(
        "car_qatar_maroon",
        R.string.puck_style_car_qatar_maroon,
        R.drawable.nav_car_qatar_maroon,
        isVehicle = true,
        turntableAssetDir = "vehicles/qatar_maroon"
    ),
    CAR_DESERT_GOLD(
        "car_desert_gold",
        R.string.puck_style_car_desert_gold,
        R.drawable.nav_car_desert_gold,
        isVehicle = true,
        turntableAssetDir = "vehicles/desert_gold"
    ),
    CAR_APEX_GT(
        "car_apex_gt",
        R.string.puck_style_car_apex_gt,
        R.drawable.nav_car_apex_gt,
        isVehicle = true,
        turntableAssetDir = "vehicles/apex_gt"
    ),
    CAR_STEALTH_GOLD(
        "car_stealth_gold",
        R.string.puck_style_car_stealth_gold,
        R.drawable.nav_car_stealth_gold,
        isVehicle = true,
        turntableAssetDir = "vehicles/stealth_gold"
    );

    val hasTurntable3D: Boolean
        get() = isVehicle && !turntableAssetDir.isNullOrBlank()

    fun toNavAvatarStyle(): NavAvatarStyle = when (this) {
        PEARL_WHITE -> NavAvatarStyle.FLOATING_ARROW_3D
        SAHL_GOLD -> NavAvatarStyle.SHARP_GOLD_ARROW
        QATAR_MAROON -> NavAvatarStyle.SPORT_COUPE
        APEX_ORANGE -> NavAvatarStyle.SPORT_COUPE
        GLACIER_BLUE -> NavAvatarStyle.CLASSIC_RING
        STEALTH_GOLD -> NavAvatarStyle.SHARP_GOLD_ARROW
        CAR_WHITE_4X4 -> NavAvatarStyle.SUV_4X4
        CAR_PEARL_SEDAN -> NavAvatarStyle.SEDAN
        CAR_QATAR_MAROON -> NavAvatarStyle.SPORT_COUPE
        CAR_DESERT_GOLD -> NavAvatarStyle.PICKUP_4X4
        CAR_APEX_GT -> NavAvatarStyle.SPORT_COUPE
        CAR_STEALTH_GOLD -> NavAvatarStyle.SUV_4X4
    }

    fun toNavAvatarColor(): NavAvatarColor = when (this) {
        PEARL_WHITE -> NavAvatarColor.PEARL_WHITE
        SAHL_GOLD -> NavAvatarColor.WARM_GOLD
        QATAR_MAROON -> NavAvatarColor.MIDNIGHT_BLACK
        APEX_ORANGE -> NavAvatarColor.WARM_GOLD
        GLACIER_BLUE -> NavAvatarColor.METALLIC_SILVER
        STEALTH_GOLD -> NavAvatarColor.MIDNIGHT_BLACK
        CAR_WHITE_4X4 -> NavAvatarColor.PEARL_WHITE
        CAR_PEARL_SEDAN -> NavAvatarColor.PEARL_WHITE
        CAR_QATAR_MAROON -> NavAvatarColor.MIDNIGHT_BLACK
        CAR_DESERT_GOLD -> NavAvatarColor.WARM_GOLD
        CAR_APEX_GT -> NavAvatarColor.WARM_GOLD
        CAR_STEALTH_GOLD -> NavAvatarColor.MIDNIGHT_BLACK
    }

    companion object {
        val arrows: List<VehiclePuckStyle>
            get() = entries.filter { !it.isVehicle }

        val vehicles: List<VehiclePuckStyle>
            get() = entries.filter { it.isVehicle }

        fun fromStorage(raw: String?): VehiclePuckStyle {
            if (raw.isNullOrBlank()) return PEARL_WHITE
            val normalized = raw.trim()
            return entries.firstOrNull {
                it.name.equals(normalized, ignoreCase = true) ||
                    it.storageId.equals(normalized, ignoreCase = true)
            } ?: PEARL_WHITE
        }
    }
}

/**
 * Selectable primary body/fill color swatches retained for compatibility.
 */
enum class NavAvatarColor(
    val hex: String,
    val argb: Int,
    val isDarkBody: Boolean,
    val labelRes: Int
) {
    PEARL_WHITE("#F6F4EE", 0xFFF6F4EE.toInt(), false, R.string.avatar_color_pearl_white),
    MIDNIGHT_BLACK("#1C2220", 0xFF1C2220.toInt(), true, R.string.avatar_color_midnight_black),
    METALLIC_SILVER("#C7CED1", 0xFFC7CED1.toInt(), false, R.string.avatar_color_metallic_silver),
    SAHL_EMERALD("#0E6B53", 0xFF0E6B53.toInt(), false, R.string.avatar_color_sahl_emerald),
    WARM_GOLD("#D4A359", 0xFFD4A359.toInt(), false, R.string.avatar_color_warm_gold)
}

/**
 * Zoom-responsive icon scaling curve shared between MapLibre SymbolLayer expression
 * and unit tests so the navigation puck scales naturally when pinching/zooming.
 */
object NavPuckScale {
    const val EXPONENTIAL_BASE = 1.4f

    val STOPS: List<Pair<Float, Float>> = listOf(
        10f to 0.28f,
        12f to 0.38f,
        14.5f to 0.56f,
        16.5f to 0.78f,
        18.5f to 1.00f,
        20.5f to 1.18f
    )

    /**
     * Evaluates the exact exponential interpolation curve used by MapLibre at [zoom].
     */
    fun scaleForZoom(zoom: Double): Float {
        if (zoom <= STOPS.first().first) return STOPS.first().second
        if (zoom >= STOPS.last().first) return STOPS.last().second

        val z = zoom.toFloat()
        for (i in 0 until STOPS.lastIndex) {
            val (z0, s0) = STOPS[i]
            val (z1, s1) = STOPS[i + 1]
            if (z <= z1) {
                val range = z1 - z0
                if (range <= 0f) return s1
                val progress = z - z0
                val t = if (EXPONENTIAL_BASE == 1f) {
                    progress / range
                } else {
                    ((EXPONENTIAL_BASE.pow(progress) - 1f) / (EXPONENTIAL_BASE.pow(range) - 1f))
                }
                return s0 + (s1 - s0) * t
            }
        }
        return STOPS.last().second
    }
}

/**
 * Pure turntable geometry & atlas-ID catalog shared between Phone, Android Auto,
 * and unit tests for perspective-aware 2.5D vehicles.
 *
 * Frame layout matches `tools/render_vehicle_turntables.py`:
 * - Chase 3D (`cameraPitch >= 35°`): 36 yaw frames (`5°` steps across `-45°..+45°`,
 *   `15°` steps across the remainder of the `360°` circle).
 * - Bird's-Eye Approach (`15° <= cameraPitch < 35°`): 18 yaw frames (`20°` steps).
 * - 2D Top-Down (`cameraPitch < 15°`): 1 overhead frame rotated on the map plane.
 * - Grounded Contact Shadow: 1 north-up elliptical shadow rotated on the map plane.
 */
object VehicleTurntableCatalog {
    const val CHASE_MIN_PITCH_DEG = 35.0
    const val BIRDSEYE_MIN_PITCH_DEG = 15.0

    const val SPRITE_SIZE_PX = 256
    const val GROUND_CENTER_Y_3D_PX = 164

    /**
     * All turntable WebP bitmaps are decoded at `DENSITY_XHIGH` (`pixelRatio = 2.0`),
     * so the Retina HD `256x256` sprite is scaled by `144f / 256f` in `MapRouteRenderer`
     * to maintain the exact same `72x72` MapLibre logical footprint at nearly 2x sharpness.
     * With `ICON_ANCHOR_BOTTOM`, shifting down by `(256 - 164) / 2 = 46f` (scaled by `144/256`
     * -> `25.875f`) locks pixel `y=164` (the exact 4-tire ground contact center) squarely onto
     * `(lat, lon)` and `LYR_USER_SHADOW`.
     */
    const val ICON_OFFSET_Y_3D_DP = (SPRITE_SIZE_PX - GROUND_CENTER_Y_3D_PX) / 2f // 46f

    val CHASE_YAW_ANGLES: IntArray = intArrayOf(
        -165, -150, -135, -120, -105, -90, -75, -60,
        -45, -40, -35, -30, -25, -20, -15, -10, -5,
        0,
        5, 10, 15, 20, 25, 30, 35, 40, 45,
        60, 75, 90, 105, 120, 135, 150, 165, 180
    )

    val BIRDSEYE_YAW_ANGLES: IntArray = intArrayOf(
        -160, -140, -120, -100, -80, -60, -40, -20,
        0,
        20, 40, 60, 80, 100, 120, 140, 160, 180
    )

    data class TurntableAtlasEntry(
        val imageId: String,
        val assetPath: String
    )

    /**
     * Shortest signed angular delta in `(-180, +180]` from [cameraBearingDeg] to [puckBearingDeg].
     * Positive means the vehicle nose is rotated clockwise (right) relative to the camera view.
     */
    fun computeRelativeYawDeg(cameraBearingDeg: Float, puckBearingDeg: Float): Float {
        if (!cameraBearingDeg.isFinite() || !puckBearingDeg.isFinite()) return 0f
        var diff = ((puckBearingDeg - cameraBearingDeg) % 360f + 540f) % 360f - 180f
        if (diff <= -180f) diff += 360f
        return diff
    }

    fun pitchBandFor(cameraPitchDeg: Double): VehiclePitchBand {
        val pitch = if (cameraPitchDeg.isFinite()) cameraPitchDeg else 0.0
        return when {
            pitch >= CHASE_MIN_PITCH_DEG -> VehiclePitchBand.CHASE_3D
            pitch >= BIRDSEYE_MIN_PITCH_DEG -> VehiclePitchBand.BIRDSEYE_APPROACH
            else -> VehiclePitchBand.TOP_DOWN_2D
        }
    }

    fun is3DPerspectivePitch(cameraPitchDeg: Double): Boolean =
        pitchBandFor(cameraPitchDeg) != VehiclePitchBand.TOP_DOWN_2D

    /**
     * Quantizes any signed relative yaw in `[-180, +180]` (or arbitrary degrees) onto the
     * nearest circular angle in the specified [band]'s turntable table.
     */
    fun quantizeYawDeg(relativeYawDeg: Float, band: VehiclePitchBand): Int {
        if (band == VehiclePitchBand.TOP_DOWN_2D) return 0
        val table = when (band) {
            VehiclePitchBand.CHASE_3D -> CHASE_YAW_ANGLES
            VehiclePitchBand.BIRDSEYE_APPROACH -> BIRDSEYE_YAW_ANGLES
            VehiclePitchBand.TOP_DOWN_2D -> return 0
        }
        val norm = if (relativeYawDeg.isFinite()) {
            var d = ((relativeYawDeg % 360f) + 540f) % 360f - 180f
            if (d <= -180f) d += 360f
            d
        } else {
            0f
        }
        var bestAngle = 0
        var bestDist = Float.POSITIVE_INFINITY
        for (candidate in table) {
            var delta = abs(norm - candidate.toFloat())
            if (delta > 180f) delta = 360f - delta
            if (delta < bestDist || (delta == bestDist && abs(candidate) < abs(bestAngle))) {
                bestDist = delta
                bestAngle = candidate
            }
        }
        return bestAngle
    }

    fun yawFileTag(quantizedYawDeg: Int): String = when {
        quantizedYawDeg == 0 -> "0"
        quantizedYawDeg > 0 -> "p$quantizedYawDeg"
        else -> "m${abs(quantizedYawDeg)}"
    }

    fun assetFileName(band: VehiclePitchBand, quantizedYawDeg: Int): String = when (band) {
        VehiclePitchBand.CHASE_3D -> "chase_${yawFileTag(quantizedYawDeg)}.webp"
        VehiclePitchBand.BIRDSEYE_APPROACH -> "birdseye_${yawFileTag(quantizedYawDeg)}.webp"
        VehiclePitchBand.TOP_DOWN_2D -> "topdown.webp"
    }

    fun shadowFileName(): String = "shadow.webp"

    fun atlasImageId(style: VehiclePuckStyle, band: VehiclePitchBand, quantizedYawDeg: Int): String =
        atlasImageId(style.storageId, band, quantizedYawDeg)

    fun atlasImageId(vehicleKey: String, band: VehiclePitchBand, quantizedYawDeg: Int): String = when (band) {
        VehiclePitchBand.CHASE_3D -> "sahl-veh-$vehicleKey-chase-${yawFileTag(quantizedYawDeg)}"
        VehiclePitchBand.BIRDSEYE_APPROACH -> "sahl-veh-$vehicleKey-be-${yawFileTag(quantizedYawDeg)}"
        VehiclePitchBand.TOP_DOWN_2D -> "sahl-veh-$vehicleKey-topdown"
    }

    fun shadowAtlasImageId(style: VehiclePuckStyle): String = shadowAtlasImageId(style.storageId)

    fun shadowAtlasImageId(vehicleKey: String): String = "sahl-veh-$vehicleKey-shadow"

    fun resolveAtlasImageId(
        style: VehiclePuckStyle,
        relativeYawDeg: Float,
        cameraPitchDeg: Double
    ): String {
        val band = pitchBandFor(cameraPitchDeg)
        val qYaw = quantizeYawDeg(relativeYawDeg, band)
        return atlasImageId(style, band, qYaw)
    }

    /**
     * Enumerates all 56 atlas entries (36 chase + 18 bird's-eye + 1 top-down + 1 shadow)
     * for a turntable-enabled [VehiclePuckStyle].
     */
    fun allAtlasEntries(style: VehiclePuckStyle): List<TurntableAtlasEntry> {
        val dir = style.turntableAssetDir?.trimEnd('/') ?: return emptyList()
        val entries = ArrayList<TurntableAtlasEntry>(CHASE_YAW_ANGLES.size + BIRDSEYE_YAW_ANGLES.size + 2)
        for (yaw in CHASE_YAW_ANGLES) {
            entries.add(
                TurntableAtlasEntry(
                    imageId = atlasImageId(style, VehiclePitchBand.CHASE_3D, yaw),
                    assetPath = "$dir/${assetFileName(VehiclePitchBand.CHASE_3D, yaw)}"
                )
            )
        }
        for (yaw in BIRDSEYE_YAW_ANGLES) {
            entries.add(
                TurntableAtlasEntry(
                    imageId = atlasImageId(style, VehiclePitchBand.BIRDSEYE_APPROACH, yaw),
                    assetPath = "$dir/${assetFileName(VehiclePitchBand.BIRDSEYE_APPROACH, yaw)}"
                )
            )
        }
        entries.add(
            TurntableAtlasEntry(
                imageId = atlasImageId(style, VehiclePitchBand.TOP_DOWN_2D, 0),
                assetPath = "$dir/${assetFileName(VehiclePitchBand.TOP_DOWN_2D, 0)}"
            )
        )
        entries.add(
            TurntableAtlasEntry(
                imageId = shadowAtlasImageId(style),
                assetPath = "$dir/${shadowFileName()}"
            )
        )
        return entries
    }
}

/**
 * Per-MapLibre-Style atlas lifecycle tracker ensuring ONLY the currently selected
 * turntable vehicle's frames are resident in GPU VRAM, and removing all previous
 * vehicle images cleanly on avatar switch.
 */
class VehicleAtlasTracker {
    var activeVehicleKey: String? = null
        private set
    private val registeredIds: MutableSet<String> = LinkedHashSet()

    val registeredImageIds: Set<String>
        get() = registeredIds.toSet()

    /**
     * Synchronizes the atlas to [targetStyle]. Returns the number of newly uploaded
     * images (0 when already registered or when switching to a non-turntable puck).
     */
    fun syncToVehicle(
        targetStyle: VehiclePuckStyle,
        loadImageIds: (VehiclePuckStyle) -> Collection<String>,
        onUpload: (Collection<String>) -> Unit,
        onRemove: (String) -> Unit
    ): Int {
        val targetKey = if (targetStyle.hasTurntable3D) targetStyle.storageId else null
        if (targetKey == activeVehicleKey && (targetKey == null || registeredIds.isNotEmpty())) {
            return 0
        }
        // Evict every image belonging to the previously loaded turntable vehicle first.
        if (registeredIds.isNotEmpty()) {
            for (oldId in registeredIds) {
                onRemove(oldId)
            }
            registeredIds.clear()
        }
        activeVehicleKey = null
        if (targetKey == null) return 0

        val newIds = loadImageIds(targetStyle)
        if (newIds.isEmpty()) return 0
        onUpload(newIds)
        registeredIds.addAll(newIds)
        activeVehicleKey = targetKey
        return newIds.size
    }

    fun clear() {
        registeredIds.clear()
        activeVehicleKey = null
    }
}
