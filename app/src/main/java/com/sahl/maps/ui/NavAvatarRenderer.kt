package com.sahl.maps.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.DisplayMetrics
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.VehiclePitchBand
import com.sahl.maps.data.VehiclePuckStyle
import com.sahl.maps.data.VehicleTurntableCatalog
import java.util.concurrent.ConcurrentHashMap

/**
 * OEM-grade 256x256 ARGB_8888 renderer for the 6 curated high-contrast Navigation Arrows
 * and 6 photorealistic transparent top-down OEM 3D vehicle sprites (`drawable-nodpi`),
 * shared across Phone, Settings preview cards, and Android Auto.
 *
 * Every arrow is engineered to pop cleanly over the `#1FD199` emerald route line in both
 * Day Mode and High-Contrast Sunglasses Dark Mode.
 *
 * Route-line turn chevrons and maneuver arrows along the route polyline are intentionally
 * untouched.
 */
object NavAvatarRenderer {

    const val BITMAP_SIZE = 256

    // Curated high-contrast arrow palette constants
    const val ARROW_PEARL_WHITE_FILL = 0xFFFFFFFF.toInt()
    const val ARROW_PEARL_WHITE_SHADE = 0xFFE3EAE8.toInt()
    const val ARROW_SAHL_GOLD_LIGHT = 0xFFF5C542.toInt()
    const val ARROW_SAHL_GOLD_DARK = 0xFFC89B2E.toInt()
    const val ARROW_QATAR_MAROON_LIGHT = 0xFFB5233E.toInt()
    const val ARROW_QATAR_MAROON_DARK = 0xFF9B1B30.toInt()
    const val ARROW_APEX_ORANGE_LIGHT = 0xFFFF6B1A.toInt()
    const val ARROW_APEX_ORANGE_DARK = 0xFFE05206.toInt()
    const val ARROW_GLACIER_BLUE_LIGHT = 0xFF38BDF8.toInt()
    const val ARROW_GLACIER_BLUE_DARK = 0xFF0EA5E9.toInt()
    const val ARROW_STEALTH_CORE = 0xFF141A18.toInt()
    const val ARROW_STEALTH_CORE_SHADE = 0xFF202A26.toInt()
    const val ARROW_STEALTH_GOLD_RIM = 0xFFE5BC54.toInt()

    // Back-compat aliases used by older tests/callers
    const val ARROW_FILL_COLOR = ARROW_PEARL_WHITE_FILL
    const val ARROW_BORDER_COLOR = 0xFF071A14.toInt()
    const val ARROW_HALO_DARK_COLOR = 0x52071A14
    const val ARROW_HALO_LIGHT_COLOR = 0x55FFFFFF
    const val ARROW_STEALTH_GOLD_GLOW = 0x66E5BC54
    const val ARROW_GLACIER_RING_GLOW = 0x66FFFFFF
    const val ARROW_BORDER_STROKE_PX = 16f

    @Volatile
    private var appContext: Context? = null

    private val puckCache = ConcurrentHashMap<VehiclePuckStyle, Bitmap>()
    private val styleCache = ConcurrentHashMap<NavAvatarStyle, Bitmap>()
    private val turntableLock = Any()
    private var cachedTurntableStyle: VehiclePuckStyle? = null
    private var cachedTurntableBitmaps: Map<String, Bitmap> = emptyMap()

    fun init(context: Context) {
        appContext = context.applicationContext
        puckCache.clear()
        styleCache.clear()
        synchronized(turntableLock) {
            cachedTurntableStyle = null
            cachedTurntableBitmaps = emptyMap()
        }
    }

    /**
     * Decodes a single 256x256 Retina HD transparent WebP frame from `assets/` at `DENSITY_XHIGH`
     * (`pixelRatio = 2.0`) so MapLibre renders crisp sub-pixel detail across all Phone
     * and Android Auto display densities (compensated by `144f / 256f` iconSize).
     */
    internal fun decodeTurntableAsset(assetPath: String): Bitmap? {
        val ctx = appContext ?: return null
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = true
        }
        val decoded = runCatching {
            ctx.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }.getOrNull() ?: return null
        val argb = if (decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            decoded.copy(Bitmap.Config.ARGB_8888, false) ?: decoded
        }
        runCatching { argb.density = DisplayMetrics.DENSITY_XHIGH }
        return argb
    }

    /**
     * Loads ONLY the currently selected turntable vehicle's 56-frame pack (36 chase +
     * 18 bird's-eye + 1 top-down + 1 contact shadow) into memory. Switching away clears
     * any previous vehicle's cached bitmaps so memory footprint stays ~2-4 MB.
     */
    fun loadVehicleTurntablePack(style: VehiclePuckStyle): Map<String, Bitmap> {
        if (!style.hasTurntable3D) {
            synchronized(turntableLock) {
                cachedTurntableStyle = null
                cachedTurntableBitmaps = emptyMap()
            }
            return emptyMap()
        }
        synchronized(turntableLock) {
            if (cachedTurntableStyle == style && cachedTurntableBitmaps.isNotEmpty() &&
                cachedTurntableBitmaps.values.none { it.isRecycled }
            ) {
                return cachedTurntableBitmaps
            }
        }
        val entries = VehicleTurntableCatalog.allAtlasEntries(style)
        val loaded = LinkedHashMap<String, Bitmap>(entries.size)
        for (entry in entries) {
            val bmp = decodeTurntableAsset(entry.assetPath)
            if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                loaded[entry.imageId] = bmp
            }
        }
        if (loaded.isEmpty()) return emptyMap()
        synchronized(turntableLock) {
            cachedTurntableStyle = style
            cachedTurntableBitmaps = loaded
        }
        return loaded
    }

    /**
     * Decodes a 30° 3/4-rear chase studio preview bitmap (`chase_p30.webp` -> 256x256 ARGB_8888)
     * for the Settings / map puck picker cards so users see each car's sculpted profile,
     * taillights, tinted glass, and alloy rims cleanly over the road stage.
     */
    internal fun decodeTurntablePreview(style: VehiclePuckStyle): Bitmap? {
        val dir = style.turntableAssetDir?.trimEnd('/') ?: return null
        val chase = decodeTurntableAsset(
            "$dir/${VehicleTurntableCatalog.assetFileName(VehiclePitchBand.CHASE_3D, 30)}"
        ) ?: decodeTurntableAsset(
            "$dir/${VehicleTurntableCatalog.assetFileName(VehiclePitchBand.CHASE_3D, 0)}"
        ) ?: return null
        val out = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        // Draw grounded contact shadow slightly beneath tires in preview card
        decodeTurntableAsset("$dir/${VehicleTurntableCatalog.shadowFileName()}")?.let { sh ->
            val shW = BITMAP_SIZE * 0.72f
            val shH = BITMAP_SIZE * 0.42f
            val shLeft = (BITMAP_SIZE - shW) / 2f
            val shTop = BITMAP_SIZE * 0.46f
            canvas.drawBitmap(sh, null, android.graphics.RectF(shLeft, shTop, shLeft + shW, shTop + shH), paint)
        }
        val dstSize = BITMAP_SIZE * 0.94f
        val left = (BITMAP_SIZE - dstSize) / 2f
        val top = (BITMAP_SIZE - dstSize) / 2f
        canvas.drawBitmap(chase, null, android.graphics.RectF(left, top, left + dstSize, top + dstSize), paint)
        return out
    }

    /**
     * Primary fill color for each curated arrow style (used for verification and metadata).
     */
    fun arrowPrimaryColor(style: VehiclePuckStyle): Int = when (style) {
        VehiclePuckStyle.PEARL_WHITE -> ARROW_PEARL_WHITE_FILL
        VehiclePuckStyle.SAHL_GOLD -> ARROW_SAHL_GOLD_LIGHT
        VehiclePuckStyle.QATAR_MAROON -> ARROW_QATAR_MAROON_LIGHT
        VehiclePuckStyle.APEX_ORANGE -> ARROW_APEX_ORANGE_LIGHT
        VehiclePuckStyle.GLACIER_BLUE -> ARROW_GLACIER_BLUE_LIGHT
        VehiclePuckStyle.STEALTH_GOLD -> ARROW_STEALTH_CORE
        else -> ARROW_PEARL_WHITE_FILL
    }

    fun renderVehiclePuck(style: VehiclePuckStyle): Bitmap {
        val cached = puckCache[style]
        if (cached != null && !cached.isRecycled) return cached

        val bmp = if (style.hasTurntable3D) {
            decodeTurntablePreview(style)
                ?: decodeVehicleSprite(style.drawableRes)
                ?: renderArrowPuck(VehiclePuckStyle.PEARL_WHITE)
        } else if (style.isVehicle) {
            decodeVehicleSprite(style.drawableRes) ?: renderArrowPuck(VehiclePuckStyle.PEARL_WHITE)
        } else {
            renderArrowPuck(style)
        }
        puckCache[style] = bmp
        return bmp
    }

    fun renderPuckBitmap(style: NavAvatarStyle, @Suppress("UNUSED_PARAMETER") color: NavAvatarColor): Bitmap {
        val cached = styleCache[style]
        if (cached != null && !cached.isRecycled) return cached

        val mapped = when (style) {
            NavAvatarStyle.FLOATING_ARROW_3D -> VehiclePuckStyle.PEARL_WHITE
            NavAvatarStyle.SHARP_GOLD_ARROW -> VehiclePuckStyle.SAHL_GOLD
            NavAvatarStyle.CLASSIC_RING -> VehiclePuckStyle.GLACIER_BLUE
            NavAvatarStyle.SUV_4X4 -> VehiclePuckStyle.CAR_WHITE_4X4
            NavAvatarStyle.SEDAN -> VehiclePuckStyle.CAR_PEARL_SEDAN
            NavAvatarStyle.SPORT_COUPE -> VehiclePuckStyle.CAR_APEX_GT
            NavAvatarStyle.PICKUP_4X4 -> VehiclePuckStyle.CAR_DESERT_GOLD
        }
        val bmp = renderVehiclePuck(mapped)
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
        if (base.isRecycled || (safeSize == base.width && safeSize == base.height)) return base
        return Bitmap.createScaledBitmap(base, safeSize, safeSize, true)
    }

    /**
     * Decodes a transparent 256x256 top-down OEM car PNG sprite from `drawable-nodpi`
     * with anti-aliased high-quality filtering and no density scaling distortion.
     */
    internal fun decodeVehicleSprite(drawableRes: Int): Bitmap? {
        val ctx = appContext ?: return null
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = true
        }
        val decoded = runCatching {
            BitmapFactory.decodeResource(ctx.resources, drawableRes, opts)
        }.getOrNull() ?: return null

        if (decoded.width == BITMAP_SIZE && decoded.height == BITMAP_SIZE &&
            decoded.config == Bitmap.Config.ARGB_8888
        ) {
            return decoded
        }

        // High-quality filtered redraw into 256x256 ARGB_8888 canvas (preserving aspect ratio)
        val out = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val scale = minOf(
            BITMAP_SIZE.toFloat() / decoded.width.coerceAtLeast(1),
            BITMAP_SIZE.toFloat() / decoded.height.coerceAtLeast(1)
        )
        val dstW = decoded.width * scale
        val dstH = decoded.height * scale
        val left = (BITMAP_SIZE - dstW) / 2f
        val top = (BITMAP_SIZE - dstH) / 2f
        canvas.drawBitmap(decoded, null, android.graphics.RectF(left, top, left + dstW, top + dstH), paint)
        return out
    }

    /**
     * Renders one of the 6 high-contrast curated navigation arrows at 256x256 ARGB_8888.
     */
    internal fun renderArrowPuck(style: VehiclePuckStyle): Bitmap {
        return when (style) {
            VehiclePuckStyle.PEARL_WHITE -> renderFacetedArrow(
                leftFill = ARROW_PEARL_WHITE_FILL,
                rightFill = ARROW_PEARL_WHITE_SHADE,
                borderColor = ARROW_BORDER_COLOR,
                borderStrokePx = ARROW_BORDER_STROKE_PX,
                darkHaloColor = ARROW_HALO_DARK_COLOR,
                lightHaloColor = ARROW_HALO_LIGHT_COLOR
            )
            VehiclePuckStyle.SAHL_GOLD -> renderFacetedArrow(
                leftFill = ARROW_SAHL_GOLD_LIGHT,
                rightFill = ARROW_SAHL_GOLD_DARK,
                borderColor = ARROW_BORDER_COLOR,
                borderStrokePx = ARROW_BORDER_STROKE_PX,
                darkHaloColor = ARROW_HALO_DARK_COLOR,
                lightHaloColor = 0x55F5C542,
                gradientTop = ARROW_SAHL_GOLD_LIGHT,
                gradientBottom = ARROW_SAHL_GOLD_DARK
            )
            VehiclePuckStyle.QATAR_MAROON -> renderFacetedArrow(
                leftFill = ARROW_QATAR_MAROON_LIGHT,
                rightFill = ARROW_QATAR_MAROON_DARK,
                borderColor = 0xFFFFFFFF.toInt(),
                borderStrokePx = ARROW_BORDER_STROKE_PX,
                darkHaloColor = 0x66071A14,
                lightHaloColor = 0x33FFFFFF
            )
            VehiclePuckStyle.APEX_ORANGE -> renderFacetedArrow(
                leftFill = ARROW_APEX_ORANGE_LIGHT,
                rightFill = ARROW_APEX_ORANGE_DARK,
                borderColor = 0xFFFFFFFF.toInt(),
                borderStrokePx = ARROW_BORDER_STROKE_PX,
                darkHaloColor = 0x66071A14,
                lightHaloColor = 0x33FFFFFF
            )
            VehiclePuckStyle.GLACIER_BLUE -> renderGlacierBlueDisc()
            VehiclePuckStyle.STEALTH_GOLD -> renderFacetedArrow(
                leftFill = ARROW_STEALTH_CORE,
                rightFill = ARROW_STEALTH_CORE_SHADE,
                borderColor = ARROW_STEALTH_GOLD_RIM,
                borderStrokePx = 18f,
                darkHaloColor = 0x66071A14,
                lightHaloColor = ARROW_STEALTH_GOLD_GLOW
            )
            else -> renderFacetedArrow(
                leftFill = ARROW_PEARL_WHITE_FILL,
                rightFill = ARROW_PEARL_WHITE_SHADE,
                borderColor = ARROW_BORDER_COLOR,
                borderStrokePx = ARROW_BORDER_STROKE_PX,
                darkHaloColor = ARROW_HALO_DARK_COLOR,
                lightHaloColor = ARROW_HALO_LIGHT_COLOR
            )
        }
    }

    /**
     * Dual-facet 3D chevron arrow with thick contrast border and soft grounded drop shadow.
     */
    private fun renderFacetedArrow(
        leftFill: Int,
        rightFill: Int,
        borderColor: Int,
        borderStrokePx: Float,
        darkHaloColor: Int,
        lightHaloColor: Int,
        gradientTop: Int? = null,
        gradientBottom: Int? = null
    ): Bitmap {
        val size = BITMAP_SIZE.toFloat()
        val cx = size / 2f
        val tipY = 28f
        val wingY = 224f
        val notchY = 172f
        val halfWidth = 86f

        val bmp = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val fullArrow = buildArrowPath(tipY, wingY, notchY, halfWidth, cx)
        val leftFacet = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx, notchY)
            lineTo(cx - halfWidth, wingY)
            close()
        }
        val rightFacet = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + halfWidth, wingY)
            lineTo(cx, notchY)
            close()
        }

        // 1. Subtle soft drop shadow offset downward for grounded depth
        canvas.save()
        canvas.translate(0f, 6f)
        canvas.drawPath(
            fullArrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = darkHaloColor
                style = Paint.Style.STROKE
                strokeWidth = borderStrokePx + 18f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )
        canvas.restore()

        // 2. Outer glow/halo so the border stays razor sharp against dark & green roads
        canvas.drawPath(
            fullArrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = lightHaloColor
                style = Paint.Style.STROKE
                strokeWidth = borderStrokePx + 8f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )

        // 3. Thick high-contrast outer border
        canvas.drawPath(
            fullArrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = borderColor
                style = Paint.Style.STROKE
                strokeWidth = borderStrokePx
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        )

        // 4. Dual-facet 3D body shading
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            if (gradientTop != null && gradientBottom != null) {
                shader = LinearGradient(
                    cx - halfWidth * 0.5f, tipY,
                    cx, wingY,
                    gradientTop, gradientBottom,
                    Shader.TileMode.CLAMP
                )
            } else {
                color = leftFill
            }
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            if (gradientTop != null && gradientBottom != null) {
                shader = LinearGradient(
                    cx, tipY,
                    cx + halfWidth * 0.6f, wingY,
                    gradientBottom, 0xFFB08420.toInt(),
                    Shader.TileMode.CLAMP
                )
            } else {
                color = rightFill
            }
        }
        canvas.drawPath(leftFacet, leftPaint)
        canvas.drawPath(rightFacet, rightPaint)

        // 5. Crisp center ridge highlight for subtle 3D facet separation
        canvas.drawLine(
            cx, tipY + 6f, cx, notchY - 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x33FFFFFF
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                strokeCap = Paint.Cap.ROUND
            }
        )

        return bmp
    }

    /**
     * Glacier Blue variant: vivid sky blue (`#38BDF8`) chevron centered inside a
     * crisp pure white glowing circular ring.
     */
    private fun renderGlacierBlueDisc(): Bitmap {
        val size = BITMAP_SIZE.toFloat()
        val cx = size / 2f
        val discR = size * 0.36f
        val bmp = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Soft drop shadow
        canvas.drawCircle(
            cx, cx + 5f, discR + 18f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_HALO_DARK_COLOR
                style = Paint.Style.FILL
            }
        )
        // Outer white glow ring
        canvas.drawCircle(
            cx, cx, discR + 14f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ARROW_GLACIER_RING_GLOW
                style = Paint.Style.FILL
            }
        )
        // Crisp pure white circular ring
        canvas.drawCircle(
            cx, cx, discR + 8f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                style = Paint.Style.FILL
            }
        )
        // Deep subtle inner contrast border
        canvas.drawCircle(
            cx, cx, discR - 3f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF0A2433.toInt()
                style = Paint.Style.FILL
            }
        )

        val tipY = cx - discR * 0.62f
        val wingY = cx + discR * 0.46f
        val notchY = cx + discR * 0.16f
        val halfWidth = discR * 0.50f

        val leftFacet = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx, notchY)
            lineTo(cx - halfWidth, wingY)
            close()
        }
        val rightFacet = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + halfWidth, wingY)
            lineTo(cx, notchY)
            close()
        }

        canvas.drawPath(leftFacet, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ARROW_GLACIER_BLUE_LIGHT
            style = Paint.Style.FILL
        })
        canvas.drawPath(rightFacet, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ARROW_GLACIER_BLUE_DARK
            style = Paint.Style.FILL
        })
        canvas.drawLine(
            cx, tipY + 4f, cx, notchY - 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x55FFFFFF
                style = Paint.Style.STROKE
                strokeWidth = 2f
                strokeCap = Paint.Cap.ROUND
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
