package com.sahl.maps.car

import android.content.Context
import android.graphics.Color
import androidx.annotation.DrawableRes
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Caches [CarIcon] instances by drawable resource ID so Android Auto template rebuilds
 * do not allocate new [IconCompat] / [CarIcon] objects on every update tick.
 */
internal object CarIconCache {

    private val icons = ConcurrentHashMap<Int, CarIcon>()

    val EMERALD_BG: CarColor = CarColor.createCustom(
        Color.parseColor("#091E18"),
        Color.parseColor("#091E18")
    )

    val GOLD_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#E5BC54"),
        Color.parseColor("#E5BC54")
    )

    val EMERALD_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#10B981"),
        Color.parseColor("#10B981")
    )

    fun get(context: Context, @DrawableRes resId: Int): CarIcon =
        icons.computeIfAbsent(resId) {
            CarIcon.Builder(IconCompat.createWithResource(context.applicationContext, resId)).build()
        }

    fun clear() {
        icons.clear()
    }
}
