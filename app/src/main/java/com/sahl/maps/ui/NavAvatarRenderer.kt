package com.sahl.maps.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.VehiclePuckStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * Retina-crisp studio PNG renderer for the 6-pack Luxury Garage navigation pucks.
 * Decodes full 256x256 ARGB_8888 PNG assets with `inScaled = false` (zero pre-downscaling)
 * so MapLibre receives the full 4x supersampled sprite on Phone and Android Auto.
 */
object NavAvatarRenderer {

    const val BITMAP_SIZE = 256

    @Volatile
    private var appContext: Context? = null

    private val puckCache = ConcurrentHashMap<VehiclePuckStyle, Bitmap>()
    private val styleCache = ConcurrentHashMap<Int, Bitmap>()

    fun init(context: Context) {
        appContext = context.applicationContext
        puckCache.clear()
        styleCache.clear()
    }

    fun renderVehiclePuck(style: VehiclePuckStyle): Bitmap {
        val cached = puckCache[style]
        if (cached != null && !cached.isRecycled) return cached
        val decoded = decodeStudioSprite(style.drawableRes)
        val bmp = decoded ?: Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        puckCache[style] = bmp
        return bmp
    }

    fun renderPuckBitmap(style: NavAvatarStyle, @Suppress("UNUSED_PARAMETER") color: NavAvatarColor): Bitmap {
        val resId = style.drawableRes3d
        val cached = styleCache[resId]
        if (cached != null && !cached.isRecycled) return cached
        val decoded = decodeStudioSprite(resId)
        val bmp = decoded ?: Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        styleCache[resId] = bmp
        return bmp
    }

    fun renderPreviewBitmap(
        style: NavAvatarStyle,
        color: NavAvatarColor,
        sizePx: Int = BITMAP_SIZE
    ): Bitmap {
        val safeSize = sizePx.coerceAtLeast(1)
        val base = renderPuckBitmap(style, color)
        if (base.isRecycled || safeSize == base.width && safeSize == base.height) return base
        return Bitmap.createScaledBitmap(base, safeSize, safeSize, true)
    }

    private fun decodeStudioSprite(resId: Int): Bitmap? {
        val ctx = appContext ?: return null
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val src = runCatching { BitmapFactory.decodeResource(ctx.resources, resId, opts) }.getOrNull()
            ?: return null
        if (src.width <= 0 || src.height <= 0 || src.isRecycled) return null
        return if (src.config == Bitmap.Config.ARGB_8888) {
            src
        } else {
            val converted = src.copy(Bitmap.Config.ARGB_8888, false)
            if (converted != null && converted !== src && !src.isRecycled) src.recycle()
            converted ?: src
        }
    }
}
