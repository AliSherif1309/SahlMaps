package com.sahl.maps.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.VehiclePuckStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * High-contrast 256x256 ARGB_8888 renderer for the selectable Navigation Arrow pucks
 * shared across Phone and Android Auto.
 *
 * Renders ONLY the selectable user-location Navigation Arrow pucks in crisp pure white
 * (`#FFFFFF`) with a thick dark emerald border (`#071A14`, ~2.5–3dp at typical map scale)
 * and a subtle outer halo so the puck stays unmistakable against green, amber, red, and
 * dark map backgrounds in both Day Mode and High-Contrast Sunglasses Dark Mode.
 *
 * Route-line turn chevrons and maneuver arrows along the route polyline are intentionally
 * untouched.
 */
object NavAvatarRenderer {

    const val BITMAP_SIZE = 256
    const val ARROW_FILL_COLOR = 0xFFFFFFFF.toInt()
    const val ARROW_BORDER_COLOR = 0xFF071A14.toInt()
    const val ARROW_HALO_DARK_COLOR = 0x52071A14
    const val ARROW_HALO_LIGHT_COLOR = 0x55FFFFFF
    const val ARROW_BORDER_STROKE_PX = 16f

    @Volatile
    private var appContext: Context? = null

    private val puckCache = ConcurrentHashMap<VehiclePuckStyle, Bitmap>()
    private val styleCache = ConcurrentHashMap<NavAvatarStyle, Bitmap>()

    fun init(context: Context) {
        appContext = context.applicationContext
        puckCache.clear()
        styleCache.clear()
    }

    fun renderVehiclePuck(style: VehiclePuckStyle): Bitmap {
        val cached = puckCache[style]
        if (cached != null && !cached.isRecycled) return cached
        val bmp = renderWhiteArrowPuck(isDiscVariant = (style == VehiclePuckStyle.COMPASS_DISC_ARROW || style == VehiclePuckStyle.CERAMIC_BLUE_PUCK))
        puckCache[style] = bmp
        return bmp
    }

    fun renderPuckBitmap(style: NavAvatarStyle, @Suppress("UNUSED_PARAMETER") color: NavAvatarColor): Bitmap {
        val cached = styleCache[style]
        if (cached != null && !cached.isRecycled) return cached
        val bmp = renderWhiteArrowPuck(isDiscVariant = (style == NavAvatarStyle.CLASSIC_RING))
        styleCache[style] = bmp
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

    /**
     * Pure Canvas/Path 256x256 pure-white navigation arrow puck with a thick dark emerald
     * border (`#071A14`) and subtle dual halo for instant contrast on any traffic/map color.
     */
    internal fun renderWhiteArrowPuck(isDiscVariant: Boolean = false): Bitmap {
        val size = BITMAP_SIZE.toFloat()
        val cx = size / 2f
        val bmp = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        if (isDiscVariant) {
            val discR = size * 0.40f
            // Subtle outer halo ring behind disc
            canvas.drawCircle(
                cx, cx + 4f, discR + 10f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ARROW_HALO_DARK_COLOR
                    style = Paint.Style.FILL
                }
            )
            // Soft outer white rim so disc separates cleanly on dark/black backgrounds
            canvas.drawCircle(
                cx, cx, discR + 4f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ARROW_HALO_LIGHT_COLOR
                    style = Paint.Style.FILL
                }
            )
            // Dark emerald disc body
            canvas.drawCircle(
                cx, cx, discR,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ARROW_BORDER_COLOR
                    style = Paint.Style.FILL
                }
            )
            // Crisp pure white navigation arrow centered inside disc
            val discArrow = buildArrowPath(
                tipY = cx - discR * 0.62f,
                wingY = cx + discR * 0.46f,
                notchY = cx + discR * 0.16f,
                halfWidth = discR * 0.50f,
                centerX = cx
            )
            canvas.drawPath(
                discArrow,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ARROW_FILL_COLOR
                    style = Paint.Style.FILL
                }
            )
            return bmp
        }

        val arrow = buildArrowPath(
            tipY = 28f,
            wingY = 224f,
            notchY = 172f,
            halfWidth = 86f,
            centerX = cx
        )

        // 1. Subtle soft drop halo slightly offset downward for grounded depth
        canvas.save()
        canvas.translate(0f, 6f)
        canvas.drawPath(
            arrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_HALO_DARK_COLOR
                style = Paint.Style.STROKE
                strokeWidth = ARROW_BORDER_STROKE_PX + 18f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )
        canvas.restore()

        // 2. Subtle bright outer halo so the dark emerald border pops off dark emerald night roads
        canvas.drawPath(
            arrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_HALO_LIGHT_COLOR
                style = Paint.Style.STROKE
                strokeWidth = ARROW_BORDER_STROKE_PX + 7f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )

        // 3. Thick dark emerald border (#071A14, ~2.5-3dp at typical map icon scale)
        canvas.drawPath(
            arrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_BORDER_COLOR
                style = Paint.Style.STROKE
                strokeWidth = ARROW_BORDER_STROKE_PX
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )

        // 4. Crisp pure white (#FFFFFF) arrow fill
        canvas.drawPath(
            arrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_FILL_COLOR
                style = Paint.Style.FILL
            }
        )

        return bmp
    }

    private fun buildArrowPath(
        tipY: Float,
        wingY: Float,
        notchY: Float,
        halfWidth: Float,
        centerX: Float
    ): Path = Path().apply {
        moveTo(centerX, tipY)
        lineTo(centerX + halfWidth, wingY)
        lineTo(centerX, notchY)
        lineTo(centerX - halfWidth, wingY)
        close()
    }
}
