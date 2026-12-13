package com.sahl.maps.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure Android Canvas/Path vector renderer for all 7 navigation avatar styles and 5 body color swatches.
 * Renders crisp >=160px bitmaps with soft ground shadows, outer contrast halos, and realistic vehicle details.
 */
object NavAvatarRenderer {

    const val BITMAP_SIZE = 192
    private val cache = ConcurrentHashMap<Pair<NavAvatarStyle, NavAvatarColor>, Bitmap>()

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
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = size / 192f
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

    private fun contrastHaloPaint(cx: Float, cy: Float, radius: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(0x55000000, 0x26000000, 0x00000000),
                floatArrayOf(0.45f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }

    private fun drawGroundShadowOval(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, maxOf(rx, ry),
                intArrayOf(0x70000000, 0x35000000, 0x00000000),
                floatArrayOf(0.35f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.scale(1f, ry / rx, cx, cy)
        canvas.drawCircle(cx, cy, rx, p)
        canvas.restore()
    }

    private fun drawFloatingArrow3D(canvas: Canvas, color: NavAvatarColor) {
        val cx = 96f
        val cy = 96f
        // Soft radial ground shadow
        canvas.drawCircle(cx, cy + 8f, 64f, contrastHaloPaint(cx, cy + 8f, 64f))

        val chevron = Path().apply {
            moveTo(cx, 26f)
            lineTo(154f, 148f)
            lineTo(cx, 120f)
            lineTo(38f, 148f)
            close()
        }

        // Subtle outer contrast halo
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeJoin = Paint.Join.ROUND
            this.color = if (color.isDarkBody) 0x55D4A359 else 0x33FFFFFF
        }
        canvas.drawPath(chevron, haloPaint)

        // Left & right 3D facets
        val leftFacet = Path().apply {
            moveTo(cx, 26f)
            lineTo(cx, 120f)
            lineTo(38f, 148f)
            close()
        }
        val rightFacet = Path().apply {
            moveTo(cx, 26f)
            lineTo(154f, 148f)
            lineTo(cx, 120f)
            close()
        }
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = lighten(color.argb, 0.14f)
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = darken(color.argb, 0.18f)
        }
        canvas.drawPath(leftFacet, leftPaint)
        canvas.drawPath(rightFacet, rightPaint)

        // Crisp trim stroke
        val trimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeJoin = Paint.Join.ROUND
            this.color = if (color.isDarkBody) Color.parseColor("#E6D4A359") else Color.parseColor("#D4A359")
        }
        canvas.drawPath(chevron, trimPaint)
    }

    private fun drawSharpGoldArrow(canvas: Canvas, color: NavAvatarColor) {
        val cx = 96f
        val cy = 96f
        canvas.drawCircle(cx, cy + 7f, 62f, contrastHaloPaint(cx, cy + 7f, 62f))

        val outerPath = Path().apply {
            moveTo(cx, 20f)
            lineTo(152f, 154f)
            lineTo(cx, 126f)
            lineTo(40f, 154f)
            close()
        }

        // Aerodynamic metallic outer edge
        val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeJoin = Paint.Join.MITER
            this.color = Color.parseColor("#D4A359")
        }
        canvas.drawPath(outerPath, edgePaint)

        // Dual-tone left/right body fill
        val leftHalf = Path().apply {
            moveTo(cx, 20f)
            lineTo(cx, 126f)
            lineTo(40f, 154f)
            close()
        }
        val rightHalf = Path().apply {
            moveTo(cx, 20f)
            lineTo(152f, 154f)
            lineTo(cx, 126f)
            close()
        }
        canvas.drawPath(leftHalf, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.argb
        })
        canvas.drawPath(rightHalf, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = darken(color.argb, 0.22f)
        })

        // Sharp inner gold spine
        val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            this.color = Color.parseColor("#F5D08A")
        }
        canvas.drawLine(cx, 26f, cx, 124f, spinePaint)
    }

    private fun drawClassicRing(canvas: Canvas, color: NavAvatarColor) {
        val cx = 96f
        val cy = 96f
        canvas.drawCircle(cx, cy + 6f, 70f, contrastHaloPaint(cx, cy + 6f, 70f))

        // Emerald circular base
        canvas.drawCircle(cx, cy, 56f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#0E4D3B")
        })

        // Warm gold outer ring
        canvas.drawCircle(cx, cy, 56f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            this.color = Color.parseColor("#E6B86A")
        })

        // Inner contrast ring
        canvas.drawCircle(cx, cy, 46f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            this.color = 0x44FFFFFF
        })

        // Centered directional chevron tinted by selected color
        val arrow = Path().apply {
            moveTo(cx, cy - 32f)
            lineTo(cx + 26f, cy + 24f)
            lineTo(cx, cy + 11f)
            lineTo(cx - 26f, cy + 24f)
            close()
        }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.argb
        })
        if (color.isDarkBody) {
            canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                strokeJoin = Paint.Join.ROUND
                this.color = Color.parseColor("#E6B86A")
            })
        }
    }

    private fun drawHeadlightsAndTaillights(
        canvas: Canvas,
        leftX: Float,
        rightX: Float,
        frontY: Float,
        rearY: Float
    ) {
        // Soft warm headlight glow cones
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                96f, frontY, 96f, frontY - 22f,
                0x88FFF6D1.toInt(), 0x00FFF6D1,
                Shader.TileMode.CLAMP
            )
        }
        val leftCone = Path().apply {
            moveTo(leftX - 4f, frontY)
            lineTo(leftX - 11f, frontY - 20f)
            lineTo(leftX + 11f, frontY - 20f)
            lineTo(leftX + 4f, frontY)
            close()
        }
        val rightCone = Path().apply {
            moveTo(rightX - 4f, frontY)
            lineTo(rightX - 11f, frontY - 20f)
            lineTo(rightX + 11f, frontY - 20f)
            lineTo(rightX + 4f, frontY)
            close()
        }
        canvas.drawPath(leftCone, glowPaint)
        canvas.drawPath(rightCone, glowPaint)

        // Crisp headlight lenses
        val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFF8DC")
        }
        canvas.drawRoundRect(RectF(leftX - 6f, frontY - 2f, leftX + 6f, frontY + 4f), 3f, 3f, lampPaint)
        canvas.drawRoundRect(RectF(rightX - 6f, frontY - 2f, rightX + 6f, frontY + 4f), 3f, 3f, lampPaint)

        // Ruby tail lights
        val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EF4444")
        }
        canvas.drawRoundRect(RectF(leftX - 6f, rearY - 3f, leftX + 6f, rearY + 2f), 2f, 2f, tailPaint)
        canvas.drawRoundRect(RectF(rightX - 6f, rearY - 3f, rightX + 6f, rearY + 2f), 2f, 2f, tailPaint)
    }

    private fun drawSuv4x4(canvas: Canvas, color: NavAvatarColor) {
        drawGroundShadowOval(canvas, 96f, 102f, 46f, 70f)
        drawHeadlightsAndTaillights(canvas, 73f, 119f, 34f, 158f)

        val bodyRect = RectF(58f, 32f, 134f, 160f)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                58f, 32f, 134f, 160f,
                lighten(color.argb, 0.10f),
                darken(color.argb, 0.14f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(bodyRect, 20f, 22f, bodyPaint)
        canvas.drawRoundRect(bodyRect, 20f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = rimColorFor(color)
        })

        // Side mirrors
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = darken(color.argb, 0.15f) }
        canvas.drawRoundRect(RectF(50f, 66f, 60f, 76f), 3f, 3f, mirrorPaint)
        canvas.drawRoundRect(RectF(132f, 66f, 142f, 76f), 3f, 3f, mirrorPaint)

        // Tinted cabin glass (windshield + rear glass)
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#182226")
        }
        val windshield = Path().apply {
            moveTo(67f, 60f)
            lineTo(125f, 60f)
            lineTo(120f, 80f)
            lineTo(72f, 80f)
            close()
        }
        canvas.drawPath(windshield, glassPaint)
        canvas.drawRoundRect(RectF(69f, 133f, 123f, 149f), 5f, 5f, glassPaint)

        // Roof panel + subtle roof rails
        val roofRect = RectF(69f, 82f, 123f, 131f)
        canvas.drawRoundRect(roofRect, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = lighten(color.argb, 0.06f)
        })
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeCap = Paint.Cap.ROUND
            this.color = Color.parseColor("#9AA5A9")
        }
        canvas.drawLine(72f, 78f, 72f, 142f, railPaint)
        canvas.drawLine(120f, 78f, 120f, 142f, railPaint)
    }

    private fun drawSedan(canvas: Canvas, color: NavAvatarColor) {
        drawGroundShadowOval(canvas, 96f, 102f, 42f, 72f)
        drawHeadlightsAndTaillights(canvas, 74f, 118f, 30f, 161f)

        val bodyRect = RectF(61f, 28f, 131f, 163f)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                61f, 28f, 131f, 163f,
                lighten(color.argb, 0.12f),
                darken(color.argb, 0.15f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(bodyRect, 24f, 28f, bodyPaint)
        canvas.drawRoundRect(bodyRect, 24f, 28f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = rimColorFor(color)
        })

        // Side mirrors
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = darken(color.argb, 0.12f) }
        canvas.drawRoundRect(RectF(53f, 68f, 62f, 77f), 3f, 3f, mirrorPaint)
        canvas.drawRoundRect(RectF(130f, 68f, 139f, 77f), 3f, 3f, mirrorPaint)

        // Subtle hood contour lines
        val contourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            this.color = if (color.isDarkBody) 0x33FFFFFF else 0x22000000
        }
        canvas.drawLine(74f, 36f, 78f, 58f, contourPaint)
        canvas.drawLine(118f, 36f, 114f, 58f, contourPaint)

        // Tinted windshield + rear window
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#182226")
        }
        val windshield = Path().apply {
            moveTo(69f, 62f)
            lineTo(123f, 62f)
            lineTo(118f, 84f)
            lineTo(74f, 84f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(74f, 124f)
            lineTo(118f, 124f)
            lineTo(122f, 143f)
            lineTo(70f, 143f)
            close()
        }
        canvas.drawPath(windshield, glassPaint)
        canvas.drawPath(rearGlass, glassPaint)

        // Sleek cabin roof
        canvas.drawRoundRect(RectF(73f, 86f, 119f, 122f), 10f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = lighten(color.argb, 0.08f)
        })
    }

    private fun drawSportCoupe(canvas: Canvas, color: NavAvatarColor) {
        drawGroundShadowOval(canvas, 96f, 102f, 44f, 72f)
        drawHeadlightsAndTaillights(canvas, 73f, 119f, 29f, 161f)

        // Aerodynamic tapered coupe silhouette
        val bodyPath = Path().apply {
            moveTo(96f, 26f)
            cubicTo(124f, 26f, 134f, 46f, 133f, 78f)
            lineTo(135f, 138f)
            cubicTo(135f, 156f, 123f, 164f, 96f, 164f)
            cubicTo(69f, 164f, 57f, 156f, 57f, 138f)
            lineTo(59f, 78f)
            cubicTo(58f, 46f, 68f, 26f, 96f, 26f)
            close()
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                58f, 26f, 134f, 164f,
                lighten(color.argb, 0.14f),
                darken(color.argb, 0.18f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, bodyPaint)
        canvas.drawPath(bodyPath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = rimColorFor(color)
        })

        // Wrap-around dark tinted canopy
        val canopy = Path().apply {
            moveTo(96f, 62f)
            cubicTo(116f, 62f, 123f, 76f, 121f, 96f)
            lineTo(118f, 136f)
            cubicTo(112f, 144f, 80f, 144f, 74f, 136f)
            lineTo(71f, 96f)
            cubicTo(69f, 76f, 76f, 62f, 96f, 62f)
            close()
        }
        canvas.drawPath(canopy, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#162024")
        })

        // Painted roof teardrop
        val roof = Path().apply {
            moveTo(96f, 82f)
            cubicTo(110f, 82f, 114f, 94f, 111f, 122f)
            lineTo(81f, 122f)
            cubicTo(78f, 94f, 82f, 82f, 96f, 82f)
            close()
        }
        canvas.drawPath(roof, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = lighten(color.argb, 0.08f)
        })

        // Subtle rear spoiler wing
        canvas.drawRoundRect(RectF(62f, 150f, 130f, 157f), 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = darken(color.argb, 0.30f)
        })
    }

    private fun drawPickup4x4(canvas: Canvas, color: NavAvatarColor) {
        drawGroundShadowOval(canvas, 96f, 102f, 46f, 74f)
        drawHeadlightsAndTaillights(canvas, 72f, 120f, 29f, 164f)

        val bodyRect = RectF(56f, 27f, 136f, 166f)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                56f, 27f, 136f, 166f,
                lighten(color.argb, 0.10f),
                darken(color.argb, 0.14f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(bodyRect, 15f, 16f, bodyPaint)
        canvas.drawRoundRect(bodyRect, 15f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            this.color = rimColorFor(color)
        })

        // Rugged side mirrors
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = darken(color.argb, 0.2f) }
        canvas.drawRoundRect(RectF(47f, 62f, 58f, 73f), 3f, 3f, mirrorPaint)
        canvas.drawRoundRect(RectF(134f, 62f, 145f, 73f), 3f, 3f, mirrorPaint)

        // Cab windshield + rear cab glass
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#182226")
        }
        val windshield = Path().apply {
            moveTo(64f, 58f)
            lineTo(128f, 58f)
            lineTo(123f, 77f)
            lineTo(69f, 77f)
            close()
        }
        canvas.drawPath(windshield, glassPaint)
        canvas.drawRoundRect(RectF(68f, 102f, 124f, 108f), 2f, 2f, glassPaint)

        // Distinct cab roof
        canvas.drawRoundRect(RectF(66f, 78f, 126f, 101f), 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = lighten(color.argb, 0.08f)
        })

        // Open dark lined cargo bed
        val bedRect = RectF(65f, 114f, 127f, 159f)
        canvas.drawRoundRect(bedRect, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor("#1C2321")
        })
        // Ribbed bed floor texture
        val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 2f
            this.color = Color.parseColor("#2B3532")
        }
        for (x in listOf(76f, 86f, 96f, 106f, 116f)) {
            canvas.drawLine(x, 118f, x, 155f, ribPaint)
        }
    }
}
