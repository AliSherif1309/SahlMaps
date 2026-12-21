package com.sahl.maps.data

import com.sahl.maps.R
import kotlin.math.pow

/**
 * Legacy compatibility enum mapped strictly onto the 9 studio-rendered 256x256 arrow PNG sprites.
 */
enum class NavAvatarStyle(val labelRes: Int, val drawableRes3d: Int) {
    FLOATING_ARROW_3D(R.string.avatar_style_floating_arrow, R.drawable.puck_emerald_arrow),
    SHARP_GOLD_ARROW(R.string.avatar_style_sharp_gold, R.drawable.puck_gold_chevron),
    CLASSIC_RING(R.string.avatar_style_classic_ring, R.drawable.puck_compass_disc_arrow),
    SUV_4X4(R.string.avatar_style_suv, R.drawable.puck_oem_white_arrow),
    SEDAN(R.string.avatar_style_sedan, R.drawable.puck_ceramic_blue_puck),
    SPORT_COUPE(R.string.avatar_style_sport, R.drawable.puck_apex_orange_arrow),
    PICKUP_4X4(R.string.avatar_style_pickup, R.drawable.puck_carbon_gold_arrow)
}

/**
 * 9-pack Pro Navigation Arrows of studio-rendered 256x256 transparent RGBA PNG sprites
 * shared across Phone and Android Auto.
 */
enum class VehiclePuckStyle(
    val labelRes: Int,
    val drawableRes: Int,
    val isVehicle: Boolean
) {
    OEM_WHITE_ARROW(R.string.puck_style_oem_white_arrow, R.drawable.puck_oem_white_arrow, isVehicle = false),
    CERAMIC_BLUE_PUCK(R.string.puck_style_ceramic_blue_puck, R.drawable.puck_ceramic_blue_puck, isVehicle = false),
    COMPASS_DISC_ARROW(R.string.puck_style_compass_disc_arrow, R.drawable.puck_compass_disc_arrow, isVehicle = false),
    GOLD_CHEVRON(R.string.puck_style_gold_chevron, R.drawable.puck_gold_chevron, isVehicle = false),
    EMERALD_ARROW(R.string.puck_style_emerald_arrow, R.drawable.puck_emerald_arrow, isVehicle = false),
    CARBON_GOLD_ARROW(R.string.puck_style_carbon_gold_arrow, R.drawable.puck_carbon_gold_arrow, isVehicle = false),
    GOLD_IVORY_CHEVRON(R.string.puck_style_gold_ivory_chevron, R.drawable.puck_gold_ivory_chevron, isVehicle = false),
    CRIMSON_TITANIUM_ARROW(R.string.puck_style_crimson_titanium_arrow, R.drawable.puck_crimson_titanium_arrow, isVehicle = false),
    APEX_ORANGE_ARROW(R.string.puck_style_apex_orange_arrow, R.drawable.puck_apex_orange_arrow, isVehicle = false);

    fun toNavAvatarStyle(): NavAvatarStyle = when (this) {
        OEM_WHITE_ARROW -> NavAvatarStyle.SUV_4X4
        CERAMIC_BLUE_PUCK -> NavAvatarStyle.SEDAN
        COMPASS_DISC_ARROW -> NavAvatarStyle.CLASSIC_RING
        GOLD_CHEVRON -> NavAvatarStyle.SHARP_GOLD_ARROW
        EMERALD_ARROW -> NavAvatarStyle.FLOATING_ARROW_3D
        CARBON_GOLD_ARROW -> NavAvatarStyle.PICKUP_4X4
        GOLD_IVORY_CHEVRON -> NavAvatarStyle.SHARP_GOLD_ARROW
        CRIMSON_TITANIUM_ARROW -> NavAvatarStyle.SEDAN
        APEX_ORANGE_ARROW -> NavAvatarStyle.SPORT_COUPE
    }

    fun toNavAvatarColor(): NavAvatarColor = when (this) {
        OEM_WHITE_ARROW -> NavAvatarColor.PEARL_WHITE
        CERAMIC_BLUE_PUCK -> NavAvatarColor.METALLIC_SILVER
        COMPASS_DISC_ARROW -> NavAvatarColor.SAHL_EMERALD
        GOLD_CHEVRON -> NavAvatarColor.WARM_GOLD
        EMERALD_ARROW -> NavAvatarColor.SAHL_EMERALD
        CARBON_GOLD_ARROW -> NavAvatarColor.MIDNIGHT_BLACK
        GOLD_IVORY_CHEVRON -> NavAvatarColor.WARM_GOLD
        CRIMSON_TITANIUM_ARROW -> NavAvatarColor.MIDNIGHT_BLACK
        APEX_ORANGE_ARROW -> NavAvatarColor.WARM_GOLD
    }

    companion object {
        fun fromStorage(raw: String?): VehiclePuckStyle {
            if (raw.isNullOrBlank()) return OEM_WHITE_ARROW
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: OEM_WHITE_ARROW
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
