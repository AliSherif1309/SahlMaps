package com.sahl.maps.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure Android Canvas/Shader vector renderer for all 7 navigation avatar styles and 5 body color swatches.
 * Renders crisp 256x256 3D-shaded bitmaps with multi-layer grounded shadows, sculpted metallic gradients,
 * panoramic tinted glass with reflection sheen, LED taillights, and soft headlight cones.
 */
object NavAvatarRenderer {

    const val BITMAP_SIZE = 256
    private val cache = ConcurrentHashMap<Pair<NavAvatarStyle, NavAvatarColor>, Bitmap>()

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        cache.clear()
    }

    private val puckCache = ConcurrentHashMap<com.sahl.maps.data.VehiclePuckStyle, Bitmap>()

    fun renderVehiclePuck(style: com.sahl.maps.data.VehiclePuckStyle): Bitmap {
        val cached = puckCache[style]
        if (cached != null && !cached.isRecycled) return cached
        val spriteResId = when (style) {
            com.sahl.maps.data.VehiclePuckStyle.SUV_3D -> com.sahl.maps.R.drawable.puck_suv_3d
            com.sahl.maps.data.VehiclePuckStyle.GOLD_CHEVRON -> com.sahl.maps.R.drawable.puck_gold_chevron
            com.sahl.maps.data.VehiclePuckStyle.STEALTH -> com.sahl.maps.R.drawable.puck_stealth_coupe
        }
        val decoded = decodeStudioSprite(spriteResId)
        val bmp = decoded ?: run {
            val fallback = Bitmap.createBitmap(BITMAP_SIZE, BITMAP_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(fallback)
            when (style) {
                com.sahl.maps.data.VehiclePuckStyle.SUV_3D -> drawLuxurySuv3D(canvas)
                com.sahl.maps.data.VehiclePuckStyle.GOLD_CHEVRON -> drawGoldChevronPuck(canvas)
                com.sahl.maps.data.VehiclePuckStyle.STEALTH -> drawStealthDeltaPuck(canvas)
            }
            fallback
        }
        puckCache[style] = bmp
        return bmp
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

    private fun drawGoldHaloRing(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        // Subtle radial gold ground halo (low alpha 0.35, never clashing with the car body)
        canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(0x00E5BC54, 0x59E5BC54, 0x00E5BC54),
                floatArrayOf(0.50f, 0.80f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        canvas.drawCircle(cx, cy, radius * 0.82f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0x59E5BC54
        })
    }

    private fun drawLuxurySuv3D(canvas: Canvas) {
        val cx = 128f
        val cy = 132f

        // Realistic soft offset drop shadow underneath sleek ~1:2.05 SUV
        drawMultiLayerGroundShadow(canvas, cx, cy + 4f, 44f, 88f)

        // Soft warm-gold translucent headlight glow cone projecting ahead of front bumper
        val conePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, 54f, cx, 4f,
                0x8CF7D774.toInt(), 0x00F7D774,
                Shader.TileMode.CLAMP
            )
        }
        val cone = Path().apply {
            moveTo(98f, 56f)
            lineTo(60f, 4f)
            lineTo(196f, 4f)
            lineTo(158f, 56f)
            close()
        }
        canvas.drawPath(cone, conePaint)

        // Sleek sculpted dark-emerald luxury SUV silhouette (width ~86, length ~176 => 1:2.05 ratio)
        val bodyPath = Path().apply {
            moveTo(128f, 44f)
            cubicTo(152f, 44f, 166f, 51f, 168f, 68f)
            cubicTo(171f, 76f, 171f, 92f, 168f, 102f)
            lineTo(168f, 176f)
            cubicTo(171f, 186f, 170f, 204f, 165f, 212f)
            cubicTo(161f, 219f, 148f, 220f, 128f, 220f)
            cubicTo(108f, 220f, 95f, 219f, 91f, 212f)
            cubicTo(86f, 204f, 85f, 186f, 88f, 176f)
            lineTo(88f, 102f)
            cubicTo(85f, 92f, 85f, 76f, 88f, 68f)
            cubicTo(90f, 51f, 104f, 44f, 128f, 44f)
            close()
        }

        // Sleek side mirrors in deep metallic emerald
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A3328")
        }
        canvas.drawRoundRect(RectF(77f, 86f, 89f, 97f), 4f, 4f, mirrorPaint)
        canvas.drawRoundRect(RectF(167f, 86f, 179f, 97f), 4f, 4f, mirrorPaint)

        // Deep glossy metallic dark-emerald body gradient (#061B15 -> #0D4234 -> #145947)
        canvas.drawPath(bodyPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                88f, 44f, 168f, 220f,
                intArrayOf(
                    Color.parseColor("#145947"),
                    Color.parseColor("#0D4234"),
                    Color.parseColor("#061B15")
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        })

        // Subtle hood highlight sheen
        canvas.save()
        canvas.clipPath(bodyPath)
        canvas.drawOval(RectF(96f, 48f, 160f, 96f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                118f, 64f, 44f,
                intArrayOf(0x36FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        canvas.restore()

        // Crisp hairline #E5BC54 gold accent trim around body
        canvas.drawPath(bodyPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#E5BC54")
        })

        // Dark obsidian panoramic windshield & continuous glass roof (#040E0B) with specular reflection
        val cabinGlass = Path().apply {
            moveTo(96f, 86f)
            lineTo(160f, 86f)
            cubicTo(161f, 128f, 160f, 172f, 158f, 198f)
            lineTo(98f, 198f)
            cubicTo(96f, 172f, 95f, 128f, 96f, 86f)
            close()
        }
        canvas.drawPath(cabinGlass, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                96f, 86f, 160f, 198f,
                intArrayOf(
                    Color.parseColor("#0B1F19"),
                    Color.parseColor("#040E0B"),
                    Color.parseColor("#020806")
                ),
                floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        // Specular diagonal reflection across the windshield
        canvas.save()
        canvas.clipPath(cabinGlass)
        val sheen = Path().apply {
            moveTo(92f, 108f)
            lineTo(148f, 82f)
            lineTo(164f, 82f)
            lineTo(108f, 120f)
            close()
        }
        canvas.drawPath(sheen, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                92f, 82f, 164f, 120f,
                0x48FFFFFF, 0x05FFFFFF,
                Shader.TileMode.CLAMP
            )
        })
        canvas.restore()

        // Hairline brushed roof rails
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeCap = Paint.Cap.ROUND
            color = 0x80E5BC54.toInt()
        }
        canvas.drawLine(101f, 114f, 101f, 188f, railPaint)
        canvas.drawLine(155f, 114f, 155f, 188f, railPaint)

        // Crisp front LED headlight slivers
        val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFF8DC")
        }
        canvas.drawRoundRect(RectF(94f, 47f, 111f, 52f), 2.5f, 2.5f, lampPaint)
        canvas.drawRoundRect(RectF(145f, 47f, 162f, 52f), 2.5f, 2.5f, lampPaint)

        // Crisp thin red LED taillight bar (#EF4444) across rear
        canvas.drawRoundRect(RectF(95f, 214f, 161f, 220f), 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66EF4444
        })
        canvas.drawRoundRect(RectF(97f, 215.5f, 159f, 218.5f), 2f, 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EF4444")
        })
    }

    private fun drawGoldChevronPuck(canvas: Canvas) {
        val cx = 128f
        drawGoldHaloRing(canvas, cx, 128f, 106f)
        drawSharpGoldArrow(canvas, NavAvatarColor.WARM_GOLD)
    }

    private fun drawStealthDeltaPuck(canvas: Canvas) {
        val cx = 128f
        drawGoldHaloRing(canvas, cx, 128f, 104f)
        val delta = Path().apply {
            moveTo(cx, 32f)
            lineTo(206f, 200f)
            lineTo(cx, 164f)
            lineTo(50f, 200f)
            close()
        }
        drawElevationShadowPath(canvas, delta, 0f, 10f)
        canvas.drawPath(delta, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                50f, 32f, 206f, 200f,
                intArrayOf(Color.parseColor("#34D399"), Color.parseColor("#10B981"), Color.parseColor("#047857")),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        canvas.drawPath(delta, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#E5BC54")
        })
    }

    fun renderPuckBitmap(style: NavAvatarStyle, color: NavAvatarColor): Bitmap {
        val key = style to color
        val cached = cache[key]
        if (cached != null && !cached.isRecycled) return cached
        val fresh = renderInternal(style, color, BITMAP_SIZE)
        cache[key] = fresh
        return fresh
    }

    fun renderPreviewBitmap(
        style: NavAvatarStyle,
        color: NavAvatarColor,
        sizePx: Int = 160
    ): Bitmap {
        val safeSize = sizePx.coerceAtLeast(1)
        val base = renderPuckBitmap(style, color)
        if (base.isRecycled) {
            return renderInternal(style, color, safeSize)
        }
        return if (safeSize == BITMAP_SIZE) base else Bitmap.createScaledBitmap(base, safeSize, safeSize, true)
    }

    private fun renderInternal(
        style: NavAvatarStyle,
        color: NavAvatarColor,
        size: Int
    ): Bitmap {
        val decoded3d = load3dAssetBitmap(style, color, size)
        if (decoded3d != null) return decoded3d

        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = size / 256f
        canvas.save()
        canvas.scale(scale, scale)

        when (style) {
            NavAvatarStyle.FLOATING_ARROW_3D -> drawFloatingArrow3D(canvas, color)
            NavAvatarStyle.SHARP_GOLD_ARROW -> drawSharpGoldArrow(canvas, color)
            NavAvatarStyle.CLASSIC_RING -> drawClassicRing(canvas, color)
            NavAvatarStyle.SUV_4X4 -> drawSuv4x4(canvas, color)
            NavAvatarStyle.SEDAN -> drawSedan(canvas, color)
            NavAvatarStyle.SPORT_COUPE -> drawSportCoupe(canvas, color)
            NavAvatarStyle.PICKUP_4X4 -> drawPickup4x4(canvas, color)
        }

        canvas.restore()
        return bmp
    }

    private fun load3dAssetBitmap(
        style: NavAvatarStyle,
        color: NavAvatarColor,
        size: Int
    ): Bitmap? {
        val resId = style.drawableRes3d ?: return null
        val ctx = appContext ?: return null
        val opts = BitmapFactory.Options().apply { inScaled = false }
        val src = runCatching { BitmapFactory.decodeResource(ctx.resources, resId, opts) }.getOrNull()
            ?: return null
        if (src.width <= 0 || src.height <= 0 || src.isRecycled) return null

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        runCatching { out.density = android.util.DisplayMetrics.DENSITY_XHIGH }
        val canvas = Canvas(out)

        val dstRect = Rect(0, 0, size, size)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, null, dstRect, drawPaint)

        // Clean light-grey/white cutout fringe pixels and apply selective body-only paint tinting
        // so red LED taillights, black panoramic glass, and bright headlights remain photorealistic.
        val pixels = IntArray(size * size)
        out.getPixels(pixels, 0, size, 0, 0, size, size)
        val multMix = when (color) {
            NavAvatarColor.MIDNIGHT_BLACK -> 0.58f
            NavAvatarColor.METALLIC_SILVER -> 0.32f
            NavAvatarColor.SAHL_EMERALD -> 0.50f
            NavAvatarColor.WARM_GOLD -> 0.45f
            NavAvatarColor.PEARL_WHITE -> 0f
        }
        val tR = if (multMix > 0f) (255 + (Color.red(color.argb) - 255) * multMix) / 255f else 1f
        val tG = if (multMix > 0f) (255 + (Color.green(color.argb) - 255) * multMix) / 255f else 1f
        val tB = if (multMix > 0f) (255 + (Color.blue(color.argb) - 255) * multMix) / 255f else 1f
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = Color.alpha(px)
            if (a == 0) continue
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            // Strip noisy off-white matte fringe left around baked shadows
            if (a in 1..205 && (maxC - minC) < 28 && maxC > 175) {
                pixels[i] = 0
                continue
            }
            if (multMix > 0f) {
                val isTaillight = r > g + 35 && r > b + 35
                val isDarkGlass = maxC < 42
                val isBrightHeadlight = a > 235 && minC > 240
                if (!isTaillight && !isDarkGlass && !isBrightHeadlight) {
                    val nr = (r * tR).toInt().coerceIn(0, 255)
                    val ng = (g * tG).toInt().coerceIn(0, 255)
                    val nb = (b * tB).toInt().coerceIn(0, 255)
                    pixels[i] = Color.argb(a, nr, ng, nb)
                }
            }
        }
        out.setPixels(pixels, 0, size, 0, 0, size, size)

        if (src !== out && !src.isRecycled) {
            src.recycle()
        }
        return out
    }

    private fun darken(argb: Int, factor: Float): Int {
        val r = (Color.red(argb) * (1f - factor)).toInt().coerceIn(0, 255)
        val g = (Color.green(argb) * (1f - factor)).toInt().coerceIn(0, 255)
        val b = (Color.blue(argb) * (1f - factor)).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(argb), r, g, b)
    }

    private fun lighten(argb: Int, factor: Float): Int {
        val r = (Color.red(argb) + (255 - Color.red(argb)) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(argb) + (255 - Color.green(argb)) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(argb) + (255 - Color.blue(argb)) * factor).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(argb), r, g, b)
    }

    private fun rimColorFor(color: NavAvatarColor): Int =
        if (color.isDarkBody) Color.parseColor("#E6D4A359") else Color.parseColor("#CC0D1512")

    private fun drawMultiLayerGroundShadow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float
    ) {
        // Layer 1: Wide soft directional offset shadow
        val dirCx = cx + 4f
        val dirCy = cy + 11f
        val dirPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                dirCx, dirCy, maxOf(rx, ry) * 1.18f,
                intArrayOf(0x52000000, 0x24000000, 0x00000000),
                floatArrayOf(0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.scale(1f, ry / rx, dirCx, dirCy)
        canvas.drawCircle(dirCx, dirCy, rx * 1.16f, dirPaint)
        canvas.restore()

        // Layer 2: Tighter darker ambient-occlusion contact shadow
        val aoCy = cy + 3f
        val aoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, aoCy, maxOf(rx, ry) * 0.96f,
                intArrayOf(0x88000000.toInt(), 0x44000000, 0x00000000),
                floatArrayOf(0.35f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.scale(1f, ry / rx, cx, aoCy)
        canvas.drawCircle(cx, aoCy, rx * 0.94f, aoPaint)
        canvas.restore()
    }

    private fun drawElevationShadowPath(canvas: Canvas, path: Path, offsetX: Float, offsetY: Float) {
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x55000000
        })
        canvas.restore()

        canvas.save()
        canvas.translate(0f, 3f)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeJoin = Paint.Join.ROUND
            color = 0x38000000
        })
        canvas.restore()
    }

    private fun drawFloatingArrow3D(canvas: Canvas, color: NavAvatarColor) {
        val cx = 128f
        val chevron = Path().apply {
            moveTo(cx, 32f)
            lineTo(208f, 198f)
            lineTo(cx, 160f)
            lineTo(48f, 198f)
            close()
        }
        drawMultiLayerGroundShadow(canvas, cx, 134f, 68f, 74f)
        drawElevationShadowPath(canvas, chevron, 4f, 10f)

        // Subtle outer metallic bevel halo
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 12f
            strokeJoin = Paint.Join.ROUND
            this.color = if (color.isDarkBody) 0x55D4A359 else 0x38FFFFFF
        })

        // Left & right 3D metallic gradient facets
        val leftFacet = Path().apply {
            moveTo(cx, 32f)
            lineTo(cx, 160f)
            lineTo(48f, 198f)
            close()
        }
        val rightFacet = Path().apply {
            moveTo(cx, 32f)
            lineTo(208f, 198f)
            lineTo(cx, 160f)
            close()
        }
        canvas.drawPath(leftFacet, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                48f, 32f, cx, 198f,
                intArrayOf(lighten(color.argb, 0.30f), lighten(color.argb, 0.10f), color.argb),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        canvas.drawPath(rightFacet, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, 32f, 208f, 198f,
                intArrayOf(darken(color.argb, 0.12f), darken(color.argb, 0.26f), darken(color.argb, 0.36f)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        })

        // Luminous inner specular spine
        canvas.drawLine(cx, 38f, cx, 158f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                cx, 38f, cx, 158f,
                0xEEFFFFFF.toInt(), 0x33FFFFFF,
                Shader.TileMode.CLAMP
            )
        })

        // Crisp metallic bevel trim stroke
        canvas.drawPath(chevron, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            strokeJoin = Paint.Join.ROUND
            shader = LinearGradient(
                cx, 32f, cx, 198f,
                Color.parseColor("#F7DDA0"),
                Color.parseColor("#B88438"),
                Shader.TileMode.CLAMP
            )
        })
    }

    private fun drawSharpGoldArrow(canvas: Canvas, color: NavAvatarColor) {
        val cx = 128f
        val outerPath = Path().apply {
            moveTo(cx, 26f)
            lineTo(204f, 206f)
            lineTo(cx, 168f)
            lineTo(52f, 206f)
            close()
        }
        drawMultiLayerGroundShadow(canvas, cx, 136f, 66f, 76f)
        drawElevationShadowPath(canvas, outerPath, 4f, 10f)

        // Aerodynamic gold metallic bevel edge
        canvas.drawPath(outerPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeJoin = Paint.Join.MITER
            shader = LinearGradient(
                52f, 26f, 204f, 206f,
                Color.parseColor("#F6D68E"),
                Color.parseColor("#A8762E"),
                Shader.TileMode.CLAMP
            )
        })

        // Dual-tone metallic left/right body fill
        val leftHalf = Path().apply {
            moveTo(cx, 26f)
            lineTo(cx, 168f)
            lineTo(52f, 206f)
            close()
        }
        val rightHalf = Path().apply {
            moveTo(cx, 26f)
            lineTo(204f, 206f)
            lineTo(cx, 168f)
            close()
        }
        canvas.drawPath(leftHalf, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                52f, 26f, cx, 206f,
                lighten(color.argb, 0.24f),
                color.argb,
                Shader.TileMode.CLAMP
            )
        })
        canvas.drawPath(rightHalf, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, 26f, 204f, 206f,
                darken(color.argb, 0.14f),
                darken(color.argb, 0.34f),
                Shader.TileMode.CLAMP
            )
        })

        // Sharp inner gold-white specular spine
        canvas.drawLine(cx, 32f, cx, 166f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                cx, 32f, cx, 166f,
                Color.parseColor("#FFF4D2"),
                Color.parseColor("#D4A359"),
                Shader.TileMode.CLAMP
            )
        })
    }

    private fun drawClassicRing(canvas: Canvas, color: NavAvatarColor) {
        val cx = 128f
        val cy = 128f
        drawMultiLayerGroundShadow(canvas, cx, cy + 4f, 78f, 78f)

        // Sculpted emerald circular base with radial depth
        canvas.drawCircle(cx, cy, 74f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - 12f, cy - 16f, 84f,
                intArrayOf(Color.parseColor("#166E56"), Color.parseColor("#0E4D3B"), Color.parseColor("#072D22")),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        })

        // Metallic beveled warm-gold outer ring
        canvas.drawCircle(cx, cy, 74f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10.5f
            shader = LinearGradient(
                cx - 74f, cy - 74f, cx + 74f, cy + 74f,
                intArrayOf(Color.parseColor("#FFE4A8"), Color.parseColor("#D4A359"), Color.parseColor("#9C6C28")),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        })

        // Inner specular ring
        canvas.drawCircle(cx, cy, 61f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = 0x55FFFFFF
        })

        // Centered 3D beveled directional chevron tinted by selected color
        val leftArrow = Path().apply {
            moveTo(cx, cy - 42f)
            lineTo(cx, cy + 15f)
            lineTo(cx - 35f, cy + 32f)
            close()
        }
        val rightArrow = Path().apply {
            moveTo(cx, cy - 42f)
            lineTo(cx + 35f, cy + 32f)
            lineTo(cx, cy + 15f)
            close()
        }
        val fullArrow = Path().apply {
            moveTo(cx, cy - 42f)
            lineTo(cx + 35f, cy + 32f)
            lineTo(cx, cy + 15f)
            lineTo(cx - 35f, cy + 32f)
            close()
        }
        canvas.drawPath(leftArrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = lighten(color.argb, 0.16f)
        })
        canvas.drawPath(rightArrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = darken(color.argb, 0.18f)
        })
        canvas.drawLine(cx, cy - 38f, cx, cy + 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = 0x99FFFFFF.toInt()
        })
        canvas.drawPath(fullArrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeJoin = Paint.Join.ROUND
            this.color = if (color.isDarkBody) Color.parseColor("#E6B86A") else 0x55000000
        })
    }

    private fun drawHeadlightsAndTaillights(
        canvas: Canvas,
        leftX: Float,
        rightX: Float,
        frontY: Float,
        rearY: Float
    ) {
        // Soft warm-white headlight cones fading onto asphalt ahead
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                128f, frontY, 128f, frontY - 34f,
                0x94FFF6D6.toInt(), 0x00FFF6D6,
                Shader.TileMode.CLAMP
            )
        }
        val leftCone = Path().apply {
            moveTo(leftX - 5f, frontY)
            lineTo(leftX - 18f, frontY - 34f)
            lineTo(leftX + 18f, frontY - 34f)
            lineTo(leftX + 5f, frontY)
            close()
        }
        val rightCone = Path().apply {
            moveTo(rightX - 5f, frontY)
            lineTo(rightX - 18f, frontY - 34f)
            lineTo(rightX + 18f, frontY - 34f)
            lineTo(rightX + 5f, frontY)
            close()
        }
        canvas.drawPath(leftCone, glowPaint)
        canvas.drawPath(rightCone, glowPaint)

        // Crisp LED headlight lenses
        val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFBEF")
        }
        canvas.drawRoundRect(RectF(leftX - 8f, frontY - 3f, leftX + 8f, frontY + 5f), 4f, 4f, lampPaint)
        canvas.drawRoundRect(RectF(rightX - 8f, frontY - 3f, rightX + 8f, frontY + 5f), 4f, 4f, lampPaint)

        // Glowing red LED taillight bloom + bright ruby core
        for (tx in listOf(leftX, rightX)) {
            canvas.drawCircle(tx, rearY + 1f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    tx, rearY + 1f, 14f,
                    intArrayOf(0xAAFF2A2A.toInt(), 0x44EF4444, 0x00EF4444),
                    floatArrayOf(0.2f, 0.6f, 1f),
                    Shader.TileMode.CLAMP
                )
            })
            canvas.drawRoundRect(RectF(tx - 8f, rearY - 3f, tx + 8f, rearY + 3f), 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF3B3B")
            })
            canvas.drawRoundRect(RectF(tx - 5f, rearY - 1.5f, tx + 5f, rearY + 1.5f), 2f, 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFD2D2")
            })
        }
    }

    private fun drawMetallicBody(canvas: Canvas, path: Path, bounds: RectF, color: NavAvatarColor) {
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                intArrayOf(
                    lighten(color.argb, 0.22f),
                    color.argb,
                    darken(color.argb, 0.14f),
                    darken(color.argb, 0.24f)
                ),
                floatArrayOf(0f, 0.35f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(path, basePaint)

        // Radial crown highlight on hood/roof
        canvas.save()
        canvas.clipPath(path)
        canvas.drawCircle(
            bounds.centerX() - bounds.width() * 0.12f,
            bounds.top + bounds.height() * 0.28f,
            bounds.width() * 0.68f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    bounds.centerX() - bounds.width() * 0.12f,
                    bounds.top + bounds.height() * 0.28f,
                    bounds.width() * 0.68f,
                    intArrayOf(if (color.isDarkBody) 0x33FFFFFF else 0x52FFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )
        canvas.restore()

        // Crisp rim stroke
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeJoin = Paint.Join.ROUND
            this.color = rimColorFor(color)
        })
    }

    private fun drawGlassWithReflection(canvas: Canvas, glassPath: Path, bounds: RectF) {
        canvas.drawPath(glassPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                Color.parseColor("#0F171A"),
                Color.parseColor("#213036"),
                Shader.TileMode.CLAMP
            )
        })

        // Diagonal panoramic reflection sheen
        canvas.save()
        canvas.clipPath(glassPath)
        val sheen = Path().apply {
            moveTo(bounds.left - 8f, bounds.top + bounds.height() * 0.45f)
            lineTo(bounds.left + bounds.width() * 0.58f, bounds.top - 4f)
            lineTo(bounds.left + bounds.width() * 0.80f, bounds.top - 4f)
            lineTo(bounds.left + bounds.width() * 0.12f, bounds.bottom + 4f)
            close()
        }
        canvas.drawPath(sheen, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                0x48FFFFFF, 0x08FFFFFF,
                Shader.TileMode.CLAMP
            )
        })
        canvas.restore()
    }

    private fun drawSculptedRoof(canvas: Canvas, rect: RectF, radius: Float, color: NavAvatarColor) {
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                lighten(color.argb, 0.18f),
                darken(color.argb, 0.06f),
                Shader.TileMode.CLAMP
            )
        })
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            this.color = if (color.isDarkBody) 0x44FFFFFF else 0x33000000
        })
    }

    private fun drawSculptedMirrors(
        canvas: Canvas,
        leftInnerX: Float,
        rightInnerX: Float,
        y: Float,
        color: NavAvatarColor
    ) {
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                leftInnerX - 14f, y, leftInnerX, y + 14f,
                lighten(color.argb, 0.12f),
                darken(color.argb, 0.25f),
                Shader.TileMode.CLAMP
            )
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rightInnerX, y, rightInnerX + 14f, y + 14f,
                darken(color.argb, 0.25f),
                lighten(color.argb, 0.12f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(leftInnerX - 13f, y, leftInnerX + 1f, y + 12f), 4f, 4f, leftPaint)
        canvas.drawRoundRect(RectF(rightInnerX - 1f, y, rightInnerX + 13f, y + 12f), 4f, 4f, rightPaint)
    }

    private fun drawSuv4x4(canvas: Canvas, color: NavAvatarColor) {
        drawMultiLayerGroundShadow(canvas, 128f, 134f, 60f, 92f)
        drawHeadlightsAndTaillights(canvas, 96f, 160f, 44f, 212f)

        // Sculpted SUV silhouette with flared fenders
        val bodyPath = Path().apply {
            moveTo(128f, 40f)
            cubicTo(162f, 40f, 176f, 49f, 178f, 68f)
            cubicTo(182f, 76f, 182f, 92f, 178f, 102f)
            lineTo(178f, 166f)
            cubicTo(182f, 176f, 182f, 194f, 177f, 204f)
            cubicTo(174f, 214f, 158f, 216f, 128f, 216f)
            cubicTo(98f, 216f, 82f, 214f, 79f, 204f)
            cubicTo(74f, 194f, 74f, 176f, 78f, 166f)
            lineTo(78f, 102f)
            cubicTo(74f, 92f, 74f, 76f, 78f, 68f)
            cubicTo(80f, 49f, 94f, 40f, 128f, 40f)
            close()
        }
        drawSculptedMirrors(canvas, 77f, 179f, 88f, color)
        drawMetallicBody(canvas, bodyPath, RectF(74f, 40f, 182f, 216f), color)

        // Hood power-dome catch-lines
        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            this.color = if (color.isDarkBody) 0x44FFFFFF else 0x2E000000
        }
        canvas.drawLine(96f, 52f, 102f, 78f, specPaint)
        canvas.drawLine(160f, 52f, 154f, 78f, specPaint)

        // Panoramic windshield & rear glass with reflection sheen
        val windshield = Path().apply {
            moveTo(90f, 80f)
            lineTo(166f, 80f)
            lineTo(160f, 108f)
            lineTo(96f, 108f)
            close()
        }
        drawGlassWithReflection(canvas, windshield, RectF(90f, 80f, 166f, 108f))

        val rearGlass = Path().apply {
            moveTo(94f, 177f)
            lineTo(162f, 177f)
            lineTo(166f, 198f)
            lineTo(90f, 198f)
            close()
        }
        drawGlassWithReflection(canvas, rearGlass, RectF(90f, 177f, 166f, 198f))

        // Raised sculpted roof + metallic roof rails
        drawSculptedRoof(canvas, RectF(92f, 110f, 164f, 174f), 10f, color)
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
            this.color = Color.parseColor("#B4BFC4")
        }
        canvas.drawLine(97f, 104f, 97f, 188f, railPaint)
        canvas.drawLine(159f, 104f, 159f, 188f, railPaint)
    }

    private fun drawSedan(canvas: Canvas, color: NavAvatarColor) {
        drawMultiLayerGroundShadow(canvas, 128f, 134f, 56f, 94f)
        drawHeadlightsAndTaillights(canvas, 98f, 158f, 38f, 215f)

        // Sculpted luxury sedan silhouette
        val bodyPath = Path().apply {
            moveTo(128f, 35f)
            cubicTo(158f, 35f, 172f, 48f, 174f, 74f)
            cubicTo(177f, 84f, 176f, 98f, 174f, 110f)
            lineTo(174f, 168f)
            cubicTo(177f, 178f, 176f, 194f, 172f, 204f)
            cubicTo(168f, 216f, 152f, 219f, 128f, 219f)
            cubicTo(104f, 219f, 88f, 216f, 84f, 204f)
            cubicTo(80f, 194f, 79f, 178f, 82f, 168f)
            lineTo(82f, 110f)
            cubicTo(80f, 98f, 79f, 84f, 82f, 74f)
            cubicTo(84f, 48f, 98f, 35f, 128f, 35f)
            close()
        }
        drawSculptedMirrors(canvas, 81f, 175f, 91f, color)
        drawMetallicBody(canvas, bodyPath, RectF(80f, 35f, 176f, 219f), color)

        // Hood contour catch-lines
        val contourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            this.color = if (color.isDarkBody) 0x44FFFFFF else 0x2C000000
        }
        canvas.drawLine(98f, 47f, 104f, 78f, contourPaint)
        canvas.drawLine(158f, 47f, 152f, 78f, contourPaint)

        // Swept windshield & rear glass
        val windshield = Path().apply {
            moveTo(92f, 82f)
            lineTo(164f, 82f)
            lineTo(157f, 112f)
            lineTo(99f, 112f)
            close()
        }
        drawGlassWithReflection(canvas, windshield, RectF(92f, 82f, 164f, 112f))

        val rearGlass = Path().apply {
            moveTo(99f, 164f)
            lineTo(157f, 164f)
            lineTo(163f, 192f)
            lineTo(93f, 192f)
            close()
        }
        drawGlassWithReflection(canvas, rearGlass, RectF(93f, 164f, 163f, 192f))

        // Sleek sculpted roof
        drawSculptedRoof(canvas, RectF(97f, 114f, 159f, 162f), 12f, color)
    }

    private fun drawSportCoupe(canvas: Canvas, color: NavAvatarColor) {
        drawMultiLayerGroundShadow(canvas, 128f, 134f, 58f, 94f)
        drawHeadlightsAndTaillights(canvas, 97f, 159f, 36f, 216f)

        // Aerodynamic wide-hip coupe silhouette
        val bodyPath = Path().apply {
            moveTo(128f, 32f)
            cubicTo(164f, 32f, 178f, 56f, 177f, 96f)
            lineTo(180f, 180f)
            cubicTo(180f, 206f, 164f, 220f, 128f, 220f)
            cubicTo(92f, 220f, 76f, 206f, 76f, 180f)
            lineTo(79f, 96f)
            cubicTo(78f, 56f, 92f, 32f, 128f, 32f)
            close()
        }
        drawSculptedMirrors(canvas, 78f, 178f, 92f, color)
        drawMetallicBody(canvas, bodyPath, RectF(76f, 32f, 180f, 220f), color)

        // Center hood aero crease
        canvas.drawLine(128f, 42f, 128f, 78f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            strokeCap = Paint.Cap.ROUND
            this.color = if (color.isDarkBody) 0x48FFFFFF else 0x26FFFFFF
        })

        // Wrap-around dark tinted panoramic canopy
        val canopy = Path().apply {
            moveTo(128f, 81f)
            cubicTo(154f, 81f, 164f, 98f, 161f, 128f)
            lineTo(157f, 180f)
            cubicTo(150f, 192f, 106f, 192f, 99f, 180f)
            lineTo(95f, 128f)
            cubicTo(92f, 98f, 102f, 81f, 128f, 81f)
            close()
        }
        drawGlassWithReflection(canvas, canopy, RectF(94f, 81f, 162f, 190f))

        // Painted teardrop roof
        val roof = Path().apply {
            moveTo(128f, 108f)
            cubicTo(147f, 108f, 152f, 124f, 148f, 162f)
            lineTo(108f, 162f)
            cubicTo(104f, 124f, 109f, 108f, 128f, 108f)
            close()
        }
        canvas.drawPath(roof, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                108f, 108f, 148f, 162f,
                lighten(color.argb, 0.18f),
                darken(color.argb, 0.08f),
                Shader.TileMode.CLAMP
            )
        })

        // Sculpted rear carbon/body spoiler wing
        canvas.drawRoundRect(RectF(83f, 200f, 173f, 210f), 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = darken(color.argb, 0.34f)
        })
    }

    private fun drawPickup4x4(canvas: Canvas, color: NavAvatarColor) {
        drawMultiLayerGroundShadow(canvas, 128f, 134f, 62f, 96f)
        drawHeadlightsAndTaillights(canvas, 96f, 160f, 36f, 218f)

        // Rugged pickup silhouette with flared fenders
        val bodyPath = Path().apply {
            moveTo(128f, 34f)
            cubicTo(164f, 34f, 178f, 42f, 180f, 64f)
            cubicTo(185f, 74f, 185f, 92f, 181f, 102f)
            lineTo(181f, 174f)
            cubicTo(185f, 184f, 185f, 202f, 180f, 212f)
            cubicTo(176f, 220f, 162f, 222f, 128f, 222f)
            cubicTo(94f, 222f, 80f, 220f, 76f, 212f)
            cubicTo(71f, 202f, 71f, 184f, 75f, 174f)
            lineTo(75f, 102f)
            cubicTo(71f, 92f, 71f, 74f, 76f, 64f)
            cubicTo(78f, 42f, 92f, 34f, 128f, 34f)
            close()
        }
        drawSculptedMirrors(canvas, 74f, 182f, 83f, color)
        drawMetallicBody(canvas, bodyPath, RectF(72f, 34f, 184f, 222f), color)

        // Cab windshield + rear cab glass
        val windshield = Path().apply {
            moveTo(86f, 76f)
            lineTo(170f, 76f)
            lineTo(164f, 102f)
            lineTo(92f, 102f)
            close()
        }
        drawGlassWithReflection(canvas, windshield, RectF(86f, 76f, 170f, 102f))

        val rearCabGlass = Path().apply {
            moveTo(91f, 136f)
            lineTo(165f, 136f)
            lineTo(165f, 144f)
            lineTo(91f, 144f)
            close()
        }
        drawGlassWithReflection(canvas, rearCabGlass, RectF(91f, 136f, 165f, 144f))

        // Distinct sculpted cab roof
        drawSculptedRoof(canvas, RectF(89f, 104f, 167f, 134f), 8f, color)

        // Open dark lined cargo bed with ribbed floor
        val bedRect = RectF(86f, 152f, 170f, 212f)
        canvas.drawRoundRect(bedRect, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#181F1D")
        })
        val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 2.6f
            this.color = Color.parseColor("#2B3633")
        }
        for (x in listOf(100f, 114f, 128f, 142f, 156f)) {
            canvas.drawLine(x, 157f, x, 207f, ribPaint)
        }
    }
}
