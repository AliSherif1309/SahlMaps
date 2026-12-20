package com.sahl.maps.data

import com.sahl.maps.R
import kotlin.math.pow

/**
 * Legacy compatibility enum mapped strictly onto the 6 studio-rendered 256x256 PNG sprites.
 */
enum class NavAvatarStyle(val labelRes: Int, val drawableRes3d: Int) {
    FLOATING_ARROW_3D(R.string.avatar_style_floating_arrow, R.drawable.puck_emerald_arrow),
    SHARP_GOLD_ARROW(R.string.avatar_style_sharp_gold, R.drawable.puck_gold_chevron),
    CLASSIC_RING(R.string.avatar_style_classic_ring, R.drawable.puck_emerald_arrow),
    SUV_4X4(R.string.avatar_style_suv, R.drawable.puck_suv_3d),
    SEDAN(R.string.avatar_style_sedan, R.drawable.puck_hypercar_gold),
    SPORT_COUPE(R.string.avatar_style_sport, R.drawable.puck_stealth_coupe),
    PICKUP_4X4(R.string.avatar_style_pickup, R.drawable.puck_g_wagon)
}

/**
 * 9-pack Luxury Garage of studio-rendered 256x256 transparent RGBA 3D PNG sprites
 * shared across Phone and Android Auto.
 */
enum class VehiclePuckStyle(
    val labelRes: Int,
    val drawableRes: Int,
    val isVehicle: Boolean
) {
    GOLD_CHEVRON(R.string.puck_style_gold_chevron, R.drawable.puck_gold_chevron, isVehicle = false),
    EMERALD_ARROW(R.string.puck_style_emerald_arrow, R.drawable.puck_emerald_arrow, isVehicle = false),
    SUV_3D(R.string.puck_style_suv_3d, R.drawable.puck_suv_3d, isVehicle = true),
    VIP_4X4(R.string.puck_style_vip_4x4, R.drawable.puck_g_wagon, isVehicle = true),
    GOLD_HYPERCAR(R.string.puck_style_gold_hypercar, R.drawable.puck_hypercar_gold, isVehicle = true),
    STEALTH(R.string.puck_style_stealth, R.drawable.puck_stealth_coupe, isVehicle = true),
    F1_RACER(R.string.puck_style_f1_racer, R.drawable.puck_f1_racer, isVehicle = true),
    CRIMSON_GT(R.string.puck_style_crimson_gt, R.drawable.puck_crimson_gt, isVehicle = true),
    STEALTH_JET(R.string.puck_style_stealth_jet, R.drawable.puck_stealth_jet, isVehicle = true);

    fun toNavAvatarStyle(): NavAvatarStyle = when (this) {
        GOLD_CHEVRON -> NavAvatarStyle.SHARP_GOLD_ARROW
        EMERALD_ARROW -> NavAvatarStyle.FLOATING_ARROW_3D
        SUV_3D -> NavAvatarStyle.SUV_4X4
        VIP_4X4 -> NavAvatarStyle.PICKUP_4X4
        GOLD_HYPERCAR -> NavAvatarStyle.SEDAN
        STEALTH -> NavAvatarStyle.SPORT_COUPE
        F1_RACER -> NavAvatarStyle.SPORT_COUPE
        CRIMSON_GT -> NavAvatarStyle.SEDAN
        STEALTH_JET -> NavAvatarStyle.FLOATING_ARROW_3D
    }

    fun toNavAvatarColor(): NavAvatarColor = when (this) {
        GOLD_CHEVRON -> NavAvatarColor.WARM_GOLD
        EMERALD_ARROW -> NavAvatarColor.SAHL_EMERALD
        SUV_3D -> NavAvatarColor.PEARL_WHITE
        VIP_4X4 -> NavAvatarColor.MIDNIGHT_BLACK
        GOLD_HYPERCAR -> NavAvatarColor.WARM_GOLD
        STEALTH -> NavAvatarColor.MIDNIGHT_BLACK
        F1_RACER -> NavAvatarColor.METALLIC_SILVER
        CRIMSON_GT -> NavAvatarColor.WARM_GOLD
        STEALTH_JET -> NavAvatarColor.MIDNIGHT_BLACK
    }

    companion object {
        fun fromStorage(raw: String?): VehiclePuckStyle {
            if (raw.isNullOrBlank()) return GOLD_CHEVRON
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: GOLD_CHEVRON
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
