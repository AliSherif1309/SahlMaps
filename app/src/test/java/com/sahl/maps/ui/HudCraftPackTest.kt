package com.sahl.maps.ui

import android.app.Application
import android.graphics.Color
import android.view.View
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.R
import com.sahl.maps.car.CarLaneGuidanceRenderer
import com.sahl.maps.car.CarSpeedHudView
import com.sahl.maps.data.LaneArrow
import com.sahl.maps.data.LaneHint
import com.sahl.maps.nav.SpeedAlertLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class HudCraftPackTest {

    private fun relativeLuminance(color: Int): Double {
        fun channel(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }

    private fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun daylightSunglassesContrastTokens_matchAuditSpecAndExceedWcagAa() {
        val ctx = RuntimeEnvironment.getApplication()
        val day = SahlUiPalette.of(ctx, isDark = false)
        val night = SahlUiPalette.of(ctx, isDark = true)

        assertEquals(0xFF05664D.toInt(), day.etaPrimary)
        assertEquals(0xFF1FD199.toInt(), night.etaPrimary)
        assertEquals(CarSpeedHudView.COLOR_TRAFFIC_MOD_LIGHT, day.trafficModText)
        assertEquals(0xFFB45309.toInt(), day.trafficModText)
        assertEquals(0xF7FFFFFF.toInt(), day.speedCardBg)
        assertEquals(0x38053328.toInt(), day.speedCardBorder)

        // Verify sunglasses daylight contrast >= 6.5:1 for tvEtaMain on daylight light glass
        val etaDayContrast = contrastRatio(day.etaPrimary, 0xFFFDFBF6.toInt())
        assertTrue("Expected Day ETA contrast >= 6.5:1, got $etaDayContrast", etaDayContrast >= 6.5)

        // Verify moderate traffic badge contrast >= 4.5:1 on light card
        val modDayContrast = contrastRatio(day.trafficModText, 0xFFFDFBF6.toInt())
        assertTrue("Expected Day traffic badge contrast >= 4.5:1, got $modDayContrast", modDayContrast >= 4.5)

        // Verify Night ETA contrast >= 8.0:1 on Doha Dusk dark glass
        val etaNightContrast = contrastRatio(night.etaPrimary, 0xFF0B1F19.toInt())
        assertTrue("Expected Night ETA contrast >= 8.0:1, got $etaNightContrast", etaNightContrast >= 8.0)

        // Verify OVER_RED text contrast on red-tinted surface in both Day and Night modes
        val redDayContrast = contrastRatio(day.speedCardRedText, 0xFFFEF2F2.toInt())
        assertTrue("Expected Day OVER_RED speed contrast >= 5.5:1, got $redDayContrast", redDayContrast >= 5.5)
        val redNightContrast = contrastRatio(night.speedCardRedText, 0xFF350C10.toInt())
        assertTrue("Expected Night OVER_RED speed contrast >= 9.0:1, got $redNightContrast", redNightContrast >= 9.0)
    }

    @Test
    fun tabularNumerals_enabledOnCarSpeedHudAndPhoneNumericViews() {
        val ctx = RuntimeEnvironment.getApplication()
        val carHud = CarSpeedHudView(ctx)
        assertEquals("tnum", carHud.speedTextFontFeatureSettings)

        val tvSpeed = TextView(ctx)
        val tvTurnDist = TextView(ctx)
        val tvEta = TextView(ctx)
        HudCraftAnimator.enableTabularNumerals(tvSpeed, tvTurnDist, tvEta)
        assertEquals("tnum", tvSpeed.fontFeatureSettings)
        assertEquals("tnum", tvTurnDist.fontFeatureSettings)
        assertEquals("tnum", tvEta.fontFeatureSettings)
    }

    @Test
    fun carSpeedHud_overspeedPulseStartsOnlyOnOverRedAndStopsCleanlyOnNormal() {
        val ctx = RuntimeEnvironment.getApplication()
        val hud = CarSpeedHudView(ctx)

        // Normal speed -> zero pulse running
        hud.update(speedKmh = 60, speedLimitKmh = 80, route = null, traversedPointIndex = 0, isNavigating = false)
        assertFalse("Pulse must not run on NORMAL speed", hud.isOverspeedPulseRunning)

        // Warning amber (+10 km/h) -> zero pulse running
        hud.update(speedKmh = 90, speedLimitKmh = 80, route = null, traversedPointIndex = 0, isNavigating = false)
        assertFalse("Pulse must not run on WARNING_AMBER", hud.isOverspeedPulseRunning)

        // Severe overspeed (> limit + 15 km/h -> OVER_RED) -> pulse starts
        hud.update(speedKmh = 105, speedLimitKmh = 80, route = null, traversedPointIndex = 0, isNavigating = false)
        assertTrue("Pulse must run while OVER_RED", hud.isOverspeedPulseRunning)

        // Host becomes inactive -> pulse stops to save battery
        hud.setHostActive(false)
        assertFalse("Pulse must stop when AA host is inactive", hud.isOverspeedPulseRunning)
        hud.setHostActive(true)
        assertTrue("Pulse resumes when AA host is active and still OVER_RED", hud.isOverspeedPulseRunning)

        // Back to normal -> pulse stops cleanly (zero idle battery cost)
        hud.update(speedKmh = 75, speedLimitKmh = 80, route = null, traversedPointIndex = 0, isNavigating = false)
        assertFalse("Pulse must stop cleanly when returning to NORMAL", hud.isOverspeedPulseRunning)
    }

    @Test
    fun phoneSpeedCardController_pulsesOnlyOnOverRedAndStopsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.setTheme(R.style.Theme_SahlMaps)
        val card = MaterialCardView(ctx)
        val tvSpeed = TextView(ctx)
        val tvLimit = TextView(ctx)
        val tvUnit = TextView(ctx)
        val day = SahlUiPalette.of(ctx, isDark = false)

        val controller = PhoneSpeedCardController(
            speedCard = card,
            tvSpeed = tvSpeed,
            tvSpeedLimit = tvLimit,
            tvSpeedUnit = tvUnit,
            baseStrokeWidthPx = 2,
            pulseMaxStrokeWidthPx = 4
        )

        controller.update(SpeedAlertLevel.NORMAL, speedLimitKmh = 80, pal = day, visible = true, animate = false)
        assertFalse(controller.isOverspeedPulseRunning)
        assertEquals(day.speedCardBg, card.cardBackgroundColor.defaultColor)
        assertEquals(day.speedCardBorder, card.strokeColor)
        assertEquals(View.VISIBLE, tvLimit.visibility)
        assertEquals("80", tvLimit.text.toString())

        controller.update(SpeedAlertLevel.OVER_RED, speedLimitKmh = 80, pal = day, visible = true, animate = true)
        assertTrue("Expected Phone speedCard pulse active on OVER_RED", controller.isOverspeedPulseRunning)

        controller.update(SpeedAlertLevel.NORMAL, speedLimitKmh = 80, pal = day, visible = true, animate = true)
        assertFalse("Expected Phone speedCard pulse stopped on NORMAL", controller.isOverspeedPulseRunning)

        // Hidden HUD also guarantees zero active pulse
        controller.update(SpeedAlertLevel.OVER_RED, speedLimitKmh = 80, pal = day, visible = true, animate = true)
        assertTrue(controller.isOverspeedPulseRunning)
        controller.update(SpeedAlertLevel.OVER_RED, speedLimitKmh = 80, pal = day, visible = false, animate = true)
        assertFalse(controller.isOverspeedPulseRunning)
    }

    @Test
    fun colorCrossfadeAndSinusoidalPulseMath_areSmoothAndBounded() {
        val start = 0xFF000000.toInt()
        val end = 0xFFFFFFFF.toInt()
        assertEquals(start, HudCraftAnimator.blendArgb(start, end, 0f))
        assertEquals(end, HudCraftAnimator.blendArgb(start, end, 1f))
        val mid = HudCraftAnimator.blendArgb(start, end, 0.5f)
        assertTrue(Color.red(mid) in 127..128)
        assertTrue(Color.green(mid) in 127..128)
        assertTrue(Color.blue(mid) in 127..128)

        assertEquals(0f, HudCraftAnimator.sinusoidalPulse01(0f), 1e-4f)
        assertEquals(1f, HudCraftAnimator.sinusoidalPulse01(0.5f), 1e-4f)
        assertEquals(0f, HudCraftAnimator.sinusoidalPulse01(1f), 1e-4f)

        val baseColor = 0xFFFF3B30.toInt()
        val minAlphaColor = HudCraftAnimator.pulseColorAlpha(baseColor, phase01 = 0f, minFraction = 0.45f)
        val peakAlphaColor = HudCraftAnimator.pulseColorAlpha(baseColor, phase01 = 0.5f, minFraction = 0.45f)
        assertEquals(255, Color.alpha(peakAlphaColor))
        assertTrue("Min breathed alpha should be ~115, got ${Color.alpha(minAlphaColor)}", Color.alpha(minAlphaColor) in 110..120)
    }

    @Test
    fun turnApproachProgress_usesGpuScaleXWithRtlAwarePivotAndZeroRelayout() {
        val ctx = RuntimeEnvironment.getApplication()
        val bar = View(ctx)
        bar.layoutParams = android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            8
        )

        assertEquals(0f, HudCraftAnimator.computeApproachPivotX(400f, isRtl = false), 1e-4f)
        assertEquals(400f, HudCraftAnimator.computeApproachPivotX(400f, isRtl = true), 1e-4f)
        assertEquals(0.5f, HudCraftAnimator.computeApproachScaleX(150, maxRangeMeters = 300), 1e-4f)
        assertEquals(0.05f, HudCraftAnimator.computeApproachScaleX(299, maxRangeMeters = 300), 1e-4f)
        assertEquals(1.0f, HudCraftAnimator.computeApproachScaleX(0, maxRangeMeters = 300), 1e-4f)

        val animLtr = HudCraftAnimator.animateApproachProgress(
            progressView = bar,
            targetScaleX = 0.65f,
            widthPx = 360f,
            isRtl = false,
            previousAnimator = null
        )
        assertNotNull(animLtr)
        assertEquals(HudCraftAnimator.APPROACH_PROGRESS_DURATION_MS, animLtr!!.duration)
        assertEquals(0f, bar.pivotX, 1e-4f)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, bar.layoutParams.width)

        val animRtl = HudCraftAnimator.animateApproachProgress(
            progressView = bar,
            targetScaleX = 0.85f,
            widthPx = 360f,
            isRtl = true,
            previousAnimator = animLtr
        )
        assertNotNull(animRtl)
        assertEquals(360f, bar.pivotX, 1e-4f)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, bar.layoutParams.width)
        animRtl!!.cancel()
    }

    @Test
    fun cameraAlertPulsePolicy_triggersOnlyBelow250mWhenOverspeeding() {
        assertFalse(HudCraftAnimator.shouldPulseCameraAlert(null, SpeedAlertLevel.OVER_RED))
        assertFalse(HudCraftAnimator.shouldPulseCameraAlert(0, SpeedAlertLevel.OVER_RED))
        assertFalse(HudCraftAnimator.shouldPulseCameraAlert(250, SpeedAlertLevel.OVER_RED))
        assertFalse(HudCraftAnimator.shouldPulseCameraAlert(300, SpeedAlertLevel.OVER_RED))
        assertFalse(HudCraftAnimator.shouldPulseCameraAlert(150, SpeedAlertLevel.NORMAL))
        assertTrue(HudCraftAnimator.shouldPulseCameraAlert(249, SpeedAlertLevel.WARNING_AMBER))
        assertTrue(HudCraftAnimator.shouldPulseCameraAlert(120, SpeedAlertLevel.OVER_RED))
    }

    @Test
    fun alertBannerAnimation_showsAndHidesIdempotently() {
        val ctx = RuntimeEnvironment.getApplication()
        val banner = View(ctx).apply { visibility = View.GONE }

        HudCraftAnimator.setAlertBannerVisible(banner, visible = true, slideOffsetPx = 24f)
        assertEquals(View.VISIBLE, banner.visibility)

        // Calling hide on un-laid-out view immediately hides cleanly without leaking
        HudCraftAnimator.setAlertBannerVisible(banner, visible = false, slideOffsetPx = 24f)
        assertEquals(View.GONE, banner.visibility)
    }

    @Test
    fun carLaneGuidanceRenderer_cachesBitmapBySignatureAndDrawsRecommendedPill() {
        CarLaneGuidanceRenderer.clearCache()
        assertEquals(0, CarLaneGuidanceRenderer.cacheSize())

        val lanesA = listOf(
            LaneHint(directions = listOf(LaneArrow.LEFT), recommended = false),
            LaneHint(directions = listOf(LaneArrow.STRAIGHT, LaneArrow.RIGHT), recommended = true)
        )
        // Reordered directions inside same lane must resolve to the exact same canonical signature
        val lanesASameOrderInvariant = listOf(
            LaneHint(directions = listOf(LaneArrow.LEFT), recommended = false),
            LaneHint(directions = listOf(LaneArrow.RIGHT, LaneArrow.STRAIGHT), recommended = true)
        )
        val lanesB = listOf(
            LaneHint(directions = listOf(LaneArrow.LEFT), recommended = true),
            LaneHint(directions = listOf(LaneArrow.STRAIGHT), recommended = false)
        )

        assertEquals(
            CarLaneGuidanceRenderer.computeLaneSignature(lanesA),
            CarLaneGuidanceRenderer.computeLaneSignature(lanesASameOrderInvariant)
        )

        val bmp1 = CarLaneGuidanceRenderer.buildLanesBitmap(lanesA)
        val bmp2 = CarLaneGuidanceRenderer.buildLanesBitmap(lanesASameOrderInvariant)
        val bmp3 = CarLaneGuidanceRenderer.buildLanesBitmap(lanesB)

        assertSame("Expected cache hit returning identical Bitmap for matching signature", bmp1, bmp2)
        assertNotSame("Different lane configuration must produce a distinct Bitmap", bmp1, bmp3)
        assertEquals(2, CarLaneGuidanceRenderer.cacheSize())

        // Verify recommended lane cell (lane index 1: x in 52..104) draws the rounded emerald/gold pill
        // while non-recommended lane cell (lane index 0: x in 0..52) draws no pill highlight.
        data class DrawnRoundRect(val rect: android.graphics.RectF, val color: Int, val style: android.graphics.Paint.Style)
        val drawnPills = ArrayList<DrawnRoundRect>()
        val recordingCanvas = object : android.graphics.Canvas() {
            override fun drawRoundRect(
                rect: android.graphics.RectF,
                rx: Float,
                ry: Float,
                paint: android.graphics.Paint
            ) {
                drawnPills.add(DrawnRoundRect(android.graphics.RectF(rect), paint.color, paint.style))
            }
        }
        CarLaneGuidanceRenderer.drawLanes(recordingCanvas, lanesA)
        assertEquals("Expected emerald fill + gold stroke pill for the 1 recommended lane", 2, drawnPills.size)
        assertTrue(drawnPills.all { it.rect.left >= 52f && it.rect.right <= 104f })
        assertTrue(drawnPills.any { it.color == CarLaneGuidanceRenderer.COLOR_RECOMMENDED_PILL_FILL && it.style == android.graphics.Paint.Style.FILL })
        assertTrue(drawnPills.any { it.color == CarLaneGuidanceRenderer.COLOR_RECOMMENDED_PILL_STROKE && it.style == android.graphics.Paint.Style.STROKE })

        CarLaneGuidanceRenderer.clearCache()
    }
}
