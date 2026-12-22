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

    private val icons = ConcurrentHashMap<Long, CarIcon>()

    val EMERALD_BG: CarColor = CarColor.createCustom(
        Color.parseColor("#0A4D3C"),
        Color.parseColor("#112621")
    )

    val GOLD_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#A67514"),
        Color.parseColor("#F5CA5C")
    )

    val EMERALD_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#047857"),
        Color.parseColor("#2EE6AA")
    )

    val AMBER_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#B45309"),
        Color.parseColor("#FFB82E")
    )

    val RED_ACCENT: CarColor = CarColor.createCustom(
        Color.parseColor("#B91C1C"),
        Color.parseColor("#FF5247")
    )

    /**
     * Enforces standard Car App Library colors only for row icons and non-primary actions,
     * preventing host contrast / custom-color [IllegalArgumentException] crashes.
     */
    fun sanitizeStandardColor(color: CarColor): CarColor = when (color.type) {
        CarColor.TYPE_DEFAULT -> CarColor.DEFAULT
        CarColor.TYPE_PRIMARY -> CarColor.PRIMARY
        CarColor.TYPE_GREEN -> CarColor.GREEN
        CarColor.TYPE_YELLOW -> CarColor.YELLOW
        else -> CarColor.DEFAULT
    }

    /**
     * Returns a cached [CarIcon] tinted with a standard Car App Library color
     * ([CarColor.DEFAULT], [CarColor.PRIMARY], [CarColor.GREEN], or [CarColor.YELLOW])
     * so vector drawables stay crisp in both Android Auto Day and Night modes.
     */
    fun get(
        context: Context,
        @DrawableRes resId: Int,
        tint: CarColor = CarColor.DEFAULT
    ): CarIcon {
        val safeTint = sanitizeStandardColor(tint)
        val key = (resId.toLong() shl 16) or (safeTint.type.toLong() and 0xFFFFL)
        return icons.computeIfAbsent(key) {
            CarIcon.Builder(IconCompat.createWithResource(context.applicationContext, resId))
                .setTint(safeTint)
                .build()
        }
    }

    fun clear() {
        icons.clear()
    }
}
