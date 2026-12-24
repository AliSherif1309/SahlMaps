package com.sahl.maps.data

import com.sahl.maps.R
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
 * Curated Navigation Arrows (6 high-contrast vector arrows) and 3D OEM Vehicles
 * (6 photorealistic transparent 256x256 PNG sprites) shared across Phone and Android Auto.
 */
enum class VehiclePuckStyle(
    val storageId: String,
    val labelRes: Int,
    val drawableRes: Int,
    val isVehicle: Boolean
) {
    // 6 High-Contrast Curated Arrows (designed to pop over #1FD199 emerald route)
    PEARL_WHITE("pearl_white", R.string.puck_style_pearl_white, R.drawable.puck_oem_white_arrow, isVehicle = false),
    SAHL_GOLD("sahl_gold", R.string.puck_style_sahl_gold, R.drawable.puck_gold_chevron, isVehicle = false),
    QATAR_MAROON("qatar_maroon", R.string.puck_style_qatar_maroon, R.drawable.puck_crimson_titanium_arrow, isVehicle = false),
    APEX_ORANGE("apex_orange", R.string.puck_style_apex_orange, R.drawable.puck_apex_orange_arrow, isVehicle = false),
    GLACIER_BLUE("glacier_blue", R.string.puck_style_glacier_blue, R.drawable.puck_ceramic_blue_puck, isVehicle = false),
    STEALTH_GOLD("stealth_gold", R.string.puck_style_stealth_gold, R.drawable.puck_carbon_gold_arrow, isVehicle = false),

    // 6 Photorealistic Transparent OEM 3D Vehicle Sprites (drawable-nodpi)
    CAR_WHITE_4X4("car_white_4x4", R.string.puck_style_car_white_4x4, R.drawable.nav_car_white_4x4, isVehicle = true),
    CAR_PEARL_SEDAN("car_pearl_sedan", R.string.puck_style_car_pearl_sedan, R.drawable.nav_car_pearl_sedan, isVehicle = true),
    CAR_QATAR_MAROON("car_qatar_maroon", R.string.puck_style_car_qatar_maroon, R.drawable.nav_car_qatar_maroon, isVehicle = true),
    CAR_DESERT_GOLD("car_desert_gold", R.string.puck_style_car_desert_gold, R.drawable.nav_car_desert_gold, isVehicle = true),
    CAR_APEX_GT("car_apex_gt", R.string.puck_style_car_apex_gt, R.drawable.nav_car_apex_gt, isVehicle = true),
    CAR_STEALTH_GOLD("car_stealth_gold", R.string.puck_style_car_stealth_gold, R.drawable.nav_car_stealth_gold, isVehicle = true);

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
