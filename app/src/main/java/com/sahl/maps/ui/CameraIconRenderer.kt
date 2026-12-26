package com.sahl.maps.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType

/**
 * Pure Android Canvas/Path vector renderer for high-contrast speed & enforcement camera badges
 * shared across Phone and Android Auto MapLibre styles.
 *
 * Uses zero Unicode emojis — every glyph (fixed camera + lens, traffic light, average-speed
 * zone, seatbelt/phone, surveillance dome, and optional speed-limit sign) is drawn with
 * anti-aliased vector geometry and a crisp white outer ring for instant readability over
 * both Day and Dark Emerald maps.
 */
object CameraIconRenderer {

    const val IMG_CAM_SPEED = "sahl-cam-speed"
    const val IMG_CAM_REDLIGHT = "sahl-cam-redlight"
    const val IMG_CAM_AVERAGE = "sahl-cam-average"
    const val IMG_CAM_SEATBELT = "sahl-cam-seatbelt"
    const val IMG_CAM_SURV = "sahl-cam-surv"

    private const val ICON_PX = 120
    private val SPEED_LIMIT_REGEX = Regex("\\b(\\d{2,3})\\b")
    private val SPEED_RANGE_REGEX = Regex("\\b\\d{2,3}\\s*[-–—]\\s*\\d{2,3}\\b")

    /**
     * Extracts a clean numeric speed limit (e.g. 60, 80, 100, 120) from a camera label such as
     * `"80 km/h"`, `"100"`, or `"Speed camera 120 km/h"`. Rejects ambiguous variable ranges like
     * `"20-140"` and enforces regional legal bounds (e.g., Qatar: `20..120 km/h`).
     */
    fun extractSpeedLimitKmh(label: String?): Int? {
        if (label.isNullOrBlank()) return null
        if (SPEED_RANGE_REGEX.containsMatchIn(label)) return null
        val match = SPEED_LIMIT_REGEX.find(label) ?: return null
        val v = match.groupValues[1].toIntOrNull() ?: return null
        return v.takeIf { it in 20..160 }
    }

    fun extractSpeedLimitKmh(label: String?, lat: Double, lon: Double): Int? {
        val v = extractSpeedLimitKmh(label) ?: return null
        return com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(v, lat, lon)
    }

    private val speedSignCache = object : android.util.LruCache<String, Bitmap>(24) {}

    /**
     * Renders a crisp red-bordered circular white speed-limit sign badge (e.g. `80`, `100`, `120`)
     * for Android Auto speed camera alert banners.
     */
    fun renderSpeedLimitSignIcon(speedLimitKmh: Int, sizePx: Int = 128): Bitmap {
        val safeSize = sizePx.coerceAtLeast(48)
        val cacheKey = "${speedLimitKmh}_$safeSize"
        synchronized(speedSignCache) {
            speedSignCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        }
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = safeSize / 2f
        val cy = safeSize / 2f
        val outerR = safeSize * 0.44f
        val ringStroke = (safeSize * 0.11f).coerceAtLeast(6f)

        canvas.drawCircle(cx, cy + 2f, outerR + 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, outerR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, cy, outerR - ringStroke / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D92D20")
            style = Paint.Style.STROKE
            strokeWidth = ringStroke
        })
        val label = speedLimitKmh.toString()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = if (label.length >= 3) safeSize * 0.31f else safeSize * 0.38f
        }
        val fm = textPaint.fontMetrics
        canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        synchronized(speedSignCache) {
            speedSignCache.put(cacheKey, bmp)
        }
        return bmp
    }

    /**
     * Resolves the deterministic MapLibre style image ID for [cam].
     * Fixed speed and average-speed cameras with a numeric speed limit receive a dedicated
     * badged image key (e.g. `sahl-cam-speed-80`, `sahl-cam-average-100`).
     */
    fun iconIdFor(cam: CameraPin): String {
        val validLimit = if (cam.type == CameraType.SPEED || cam.type == CameraType.AVERAGE_SPEED) {
            extractSpeedLimitKmh(cam.label, cam.lat, cam.lon)
                ?: com.sahl.maps.nav.SpeedHudPolicy.sanitizeSpeedLimitForLocation(cam.speedLimitKmh, cam.lat, cam.lon)
        } else null
        return iconIdFor(cam.type, validLimit)
    }

    fun iconIdFor(type: CameraType, speedLimitKmh: Int?): String = when (type) {
        CameraType.SPEED -> if (speedLimitKmh != null) "${IMG_CAM_SPEED}_$speedLimitKmh" else IMG_CAM_SPEED
        CameraType.AVERAGE_SPEED -> if (speedLimitKmh != null) "${IMG_CAM_AVERAGE}_$speedLimitKmh" else IMG_CAM_AVERAGE
        CameraType.RED_LIGHT -> IMG_CAM_REDLIGHT
        CameraType.SEATBELT_PHONE -> IMG_CAM_SEATBELT
        CameraType.SURVEILLANCE -> IMG_CAM_SURV
    }

    fun renderCameraIcon(type: CameraType, speedLimitKmh: Int? = null): Bitmap = when (type) {
        CameraType.SPEED -> renderFixedSpeedCamera(speedLimitKmh)
        CameraType.RED_LIGHT -> renderRedLightCamera()
        CameraType.AVERAGE_SPEED -> renderAverageSpeedCamera(speedLimitKmh)
        CameraType.SEATBELT_PHONE -> renderSeatbeltCamera()
        CameraType.SURVEILLANCE -> renderSurveillanceCamera()
    }

    private fun drawBaseBadge(
        canvas: Canvas,
        topColor: Int,
        bottomColor: Int,
        cx: Float,
        cy: Float,
        radius: Float
    ) {
        // Soft elevation drop shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + 4.5f, radius + 3.5f, shadowPaint)

        // Crisp high-contrast white outer ring
        val outerWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius + 5.5f, outerWhite)

        // Subtle dark outer hairline so white ring pops even on light/daylight roads
        val outerHairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x440F172A
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
        }
        canvas.drawCircle(cx, cy, radius + 5.5f, outerHairline)

        // Rich gradient disc fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, cy - radius, cx, cy + radius,
                topColor, bottomColor,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)
    }

    private fun drawSpeedLimitMiniBadge(canvas: Canvas, speedKmh: Int, size: Float) {
        val r = size * 0.215f
        val bx = size - r - 4f
        val by = size - r - 4f

        // Shadow behind pill
        canvas.drawCircle(bx, by + 2f, r + 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55000000
            style = Paint.Style.FILL
        })
        // White sign background
        canvas.drawCircle(bx, by, r + 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        })
        // Classic red speed-limit border ring
        canvas.drawCircle(bx, by, r - 2.2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DC2626")
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        })
        // Crisp dark bold speed numeral
        val label = speedKmh.toString()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = if (label.length >= 3) r * 0.88f else r * 1.08f
        }
        val fm = textPaint.fontMetrics
        canvas.drawText(label, bx, by - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    /**
     * Fixed Speed Camera: vibrant crimson badge with crisp white vector camera silhouette,
     * dark optical lens + specular highlight, and optional red-ringed speed limit mini-badge.
     */
    private fun renderFixedSpeedCamera(speedLimitKmh: Int?): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val hasBadge = speedLimitKmh != null
        val cx = if (hasBadge) ICON_PX * 0.45f else ICON_PX * 0.50f
        val cy = if (hasBadge) ICON_PX * 0.45f else ICON_PX * 0.50f
        val radius = if (hasBadge) ICON_PX * 0.36f else ICON_PX * 0.40f

        drawBaseBadge(
            canvas,
            topColor = Color.parseColor("#F43F5E"),
            bottomColor = Color.parseColor("#BE123C"),
            cx = cx,
            cy = cy,
            radius = radius
        )

        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val darkLens = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#881337")
            style = Paint.Style.FILL
        }
        val darkCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            style = Paint.Style.FILL
        }

        // Camera body rounded rectangle
        val bw = radius * 1.18f
        val bh = radius * 0.78f
        val bodyRect = RectF(cx - bw * 0.5f, cy - bh * 0.38f, cx + bw * 0.5f, cy + bh * 0.62f)
        canvas.drawRoundRect(bodyRect, radius * 0.16f, radius * 0.16f, whiteFill)

        // Top viewfinder trapezoid hump
        val topPath = Path().apply {
            moveTo(cx - bw * 0.28f, bodyRect.top + 1f)
            lineTo(cx - bw * 0.18f, bodyRect.top - bh * 0.28f)
            lineTo(cx + bw * 0.18f, bodyRect.top - bh * 0.28f)
            lineTo(cx + bw * 0.28f, bodyRect.top + 1f)
            close()
        }
        canvas.drawPath(topPath, whiteFill)

        // Small flash indicator dot on top-right of camera body
        canvas.drawCircle(bodyRect.right - bw * 0.16f, bodyRect.top + bh * 0.22f, radius * 0.06f, darkLens)

        // Centered optical lens
        val lensCy = bodyRect.centerY() + bh * 0.03f
        canvas.drawCircle(cx, lensCy, radius * 0.28f, darkLens)
        canvas.drawCircle(cx, lensCy, radius * 0.20f, whiteFill)
        canvas.drawCircle(cx, lensCy, radius * 0.14f, darkCore)
        // Specular reflection glint
        canvas.drawCircle(cx - radius * 0.05f, lensCy - radius * 0.05f, radius * 0.045f, whiteFill)

        if (speedLimitKmh != null) {
            drawSpeedLimitMiniBadge(canvas, speedLimitKmh, ICON_PX.toFloat())
        }
        return bmp
    }

    /**
     * Red-Light Camera: high-contrast crimson badge with a bold dark traffic-light housing
     * and bright glowing red top signal lamp, dimmed amber middle, and dimmed green bottom.
     */
    private fun renderRedLightCamera(): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = ICON_PX * 0.50f
        val cy = ICON_PX * 0.50f
        val radius = ICON_PX * 0.40f

        drawBaseBadge(
            canvas,
            topColor = Color.parseColor("#EF4444"),
            bottomColor = Color.parseColor("#991B1B"),
            cx = cx,
            cy = cy,
            radius = radius
        )

        val housingW = radius * 0.72f
        val housingH = radius * 1.38f
        val housing = RectF(cx - housingW * 0.5f, cy - housingH * 0.5f, cx + housingW * 0.5f, cy + housingH * 0.5f)

        // White inner outline around the dark traffic-light body
        canvas.drawRoundRect(
            RectF(housing.left - 2.5f, housing.top - 2.5f, housing.right + 2.5f, housing.bottom + 2.5f),
            radius * 0.22f,
            radius * 0.22f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        )
        canvas.drawRoundRect(
            housing,
            radius * 0.18f,
            radius * 0.18f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A"); style = Paint.Style.FILL }
        )

        val lampR = housingW * 0.29f
        val yRed = housing.top + housingH * 0.22f
        val yAmber = housing.centerY()
        val yGreen = housing.bottom - housingH * 0.22f

        // Glowing red top lamp
        canvas.drawCircle(cx, yRed, lampR * 1.35f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FF3B30
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx, yRed, lampR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF2D55")
            style = Paint.Style.FILL
        })
        canvas.drawCircle(cx - lampR * 0.28f, yRed - lampR * 0.28f, lampR * 0.28f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt()
            style = Paint.Style.FILL
        })

        // Dimmed amber middle lamp
        canvas.drawCircle(cx, yAmber, lampR * 0.90f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B")
            alpha = 140
            style = Paint.Style.FILL
        })

        // Dimmed green bottom lamp
        canvas.drawCircle(cx, yGreen, lampR * 0.90f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            alpha = 115
            style = Paint.Style.FILL
        })

        return bmp
    }

    /**
     * Average Speed / Zone Camera: distinct royal-blue badge with dual camera nodes connected
     * by a measured speed-zone bar and directional arrow, plus optional speed-limit mini-badge.
     */
    private fun renderAverageSpeedCamera(speedLimitKmh: Int?): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val hasBadge = speedLimitKmh != null
        val cx = if (hasBadge) ICON_PX * 0.45f else ICON_PX * 0.50f
        val cy = if (hasBadge) ICON_PX * 0.45f else ICON_PX * 0.50f
        val radius = if (hasBadge) ICON_PX * 0.36f else ICON_PX * 0.40f

        drawBaseBadge(
            canvas,
            topColor = Color.parseColor("#3B82F6"),
            bottomColor = Color.parseColor("#1D4ED8"),
            cx = cx,
            cy = cy,
            radius = radius
        )

        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val blueDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E3A8A")
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.11f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        // Upper compact camera icon
        val bw = radius * 0.96f
        val bh = radius * 0.62f
        val camY = cy - radius * 0.18f
        val body = RectF(cx - bw * 0.5f, camY - bh * 0.45f, cx + bw * 0.5f, camY + bh * 0.55f)
        canvas.drawRoundRect(body, radius * 0.14f, radius * 0.14f, whiteFill)
        val hump = Path().apply {
            moveTo(cx - bw * 0.25f, body.top + 1f)
            lineTo(cx - bw * 0.15f, body.top - bh * 0.28f)
            lineTo(cx + bw * 0.15f, body.top - bh * 0.28f)
            lineTo(cx + bw * 0.25f, body.top + 1f)
            close()
        }
        canvas.drawPath(hump, whiteFill)
        canvas.drawCircle(cx, body.centerY() + 1f, radius * 0.21f, blueDark)
        canvas.drawCircle(cx, body.centerY() + 1f, radius * 0.12f, whiteFill)

        // Lower measured zone bar with start/end gate markers (<--->)
        val barY = cy + radius * 0.44f
        val xLeft = cx - radius * 0.52f
        val xRight = cx + radius * 0.52f
        canvas.drawLine(xLeft, barY, xRight, barY, strokePaint)
        canvas.drawCircle(xLeft, barY, radius * 0.11f, whiteFill)
        canvas.drawCircle(xRight, barY, radius * 0.11f, whiteFill)
        // Small tick posts indicating zone interval
        val tickPaint = Paint(strokePaint).apply { strokeWidth = radius * 0.08f }
        canvas.drawLine(xLeft, barY - radius * 0.15f, xLeft, barY + radius * 0.15f, tickPaint)
        canvas.drawLine(xRight, barY - radius * 0.15f, xRight, barY + radius * 0.15f, tickPaint)

        if (speedLimitKmh != null) {
            drawSpeedLimitMiniBadge(canvas, speedLimitKmh, ICON_PX.toFloat())
        }
        return bmp
    }

    /**
     * Seatbelt & Phone Camera: royal purple badge with clean vector camera + diagonal belt sash.
     */
    private fun renderSeatbeltCamera(): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = ICON_PX * 0.50f
        val cy = ICON_PX * 0.50f
        val radius = ICON_PX * 0.40f

        drawBaseBadge(
            canvas,
            topColor = Color.parseColor("#9333EA"),
            bottomColor = Color.parseColor("#6B21A8"),
            cx = cx,
            cy = cy,
            radius = radius
        )

        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val sashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.18f
            strokeCap = Paint.Cap.ROUND
        }
        val darkStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#581C87")
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.07f
            strokeCap = Paint.Cap.ROUND
        }

        // Driver head + torso silhouette
        canvas.drawCircle(cx, cy - radius * 0.34f, radius * 0.21f, whiteFill)
        val torso = RectF(cx - radius * 0.42f, cy - radius * 0.05f, cx + radius * 0.42f, cy + radius * 0.54f)
        canvas.drawRoundRect(torso, radius * 0.22f, radius * 0.22f, whiteFill)

        // High-contrast diagonal seatbelt strap across torso
        canvas.drawLine(
            cx - radius * 0.34f, cy - radius * 0.02f,
            cx + radius * 0.34f, cy + radius * 0.48f,
            darkStroke.apply { strokeWidth = radius * 0.16f }
        )
        canvas.drawLine(
            cx - radius * 0.32f, cy,
            cx + radius * 0.32f, cy + radius * 0.46f,
            sashPaint.apply { strokeWidth = radius * 0.06f; color = Color.parseColor("#FDE047") }
        )

        return bmp
    }

    /**
     * Surveillance / Traffic Monitoring Camera: cool slate badge with angled CCTV bullet camera silhouette.
     */
    private fun renderSurveillanceCamera(): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = ICON_PX * 0.50f
        val cy = ICON_PX * 0.50f
        val radius = ICON_PX * 0.40f

        drawBaseBadge(
            canvas,
            topColor = Color.parseColor("#64748B"),
            bottomColor = Color.parseColor("#334155"),
            cx = cx,
            cy = cy,
            radius = radius
        )

        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.12f
            strokeCap = Paint.Cap.ROUND
        }

        // Angled CCTV housing
        canvas.save()
        canvas.rotate(-22f, cx, cy)
        val body = RectF(cx - radius * 0.52f, cy - radius * 0.24f, cx + radius * 0.34f, cy + radius * 0.18f)
        canvas.drawRoundRect(body, radius * 0.10f, radius * 0.10f, whiteFill)
        // Hood / lens cone on right
        val hood = Path().apply {
            moveTo(body.right - 2f, body.top + 3f)
            lineTo(body.right + radius * 0.24f, body.top - 2f)
            lineTo(body.right + radius * 0.20f, body.bottom - 2f)
            lineTo(body.right - 2f, body.bottom - 3f)
            close()
        }
        canvas.drawPath(hood, whiteFill)
        canvas.restore()

        // Mounting arm + base plate on bottom-left
        canvas.drawLine(cx - radius * 0.12f, cy + radius * 0.16f, cx - radius * 0.44f, cy + radius * 0.44f, stroke)
        canvas.drawLine(cx - radius * 0.52f, cy + radius * 0.24f, cx - radius * 0.52f, cy + radius * 0.54f, stroke)

        return bmp
    }
}
