package com.sahl.maps.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import com.sahl.maps.R
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.VehiclePuckStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UxAccessibilityAndDrawPerfWave3Test {

    private fun contextWithLocale(locale: Locale): Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration).apply { setLocale(locale) }
        return base.createConfigurationContext(cfg)
    }

    @Test
    fun touchTargetHelper_expandsMultipleSiblingsWithoutClobbering() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val parent = FrameLayout(activity)
        val btnA = ImageButton(activity)
        val btnB = ImageButton(activity)
        parent.addView(btnA)
        parent.addView(btnB)
        activity.setContentView(parent)

        parent.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, 300, 120)
        // Compact 32x32 px buttons positioned far apart
        btnA.layout(20, 44, 52, 76)
        btnB.layout(180, 44, 212, 76)

        TouchTargetHelper.ensureMinTouchTarget(btnA, btnB, minDp = 48f)
        val delegate = parent.touchDelegate as CompositeTouchDelegate
        assertEquals(2, delegate.targetCount())

        // Calling again with btnA must reuse the same CompositeTouchDelegate instead of replacing it
        TouchTargetHelper.ensureMinTouchTarget(btnA, minDp = 48f)
        assertSame(delegate, parent.touchDelegate)
        assertEquals(2, delegate.targetCount())

        val rectA = Rect()
        val rectB = Rect()
        assertTrue(delegate.hitRectFor(btnA, rectA))
        assertTrue(delegate.hitRectFor(btnB, rectB))
        assertTrue("Expected btnA width >= 48px, got ${rectA.width()}", rectA.width() >= 48)
        assertTrue("Expected btnA height >= 48px, got ${rectA.height()}", rectA.height() >= 48)
        assertTrue("Expected btnB width >= 48px, got ${rectB.width()}", rectB.width() >= 48)
        assertTrue("Expected btnB height >= 48px, got ${rectB.height()}", rectB.height() >= 48)

        var clicksA = 0
        var clicksB = 0
        btnA.setOnClickListener { clicksA++ }
        btnB.setOnClickListener { clicksB++ }

        // Tap inside btnA's expanded margin (outside visual [20..52, 44..76], inside expanded [12..60, 36..84])
        val now = SystemClock.uptimeMillis()
        val downA = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 14f, 60f, 0)
        val upA = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 14f, 60f, 0)
        assertTrue(delegate.onTouchEvent(downA))
        assertTrue(delegate.onTouchEvent(upA))
        downA.recycle()
        upA.recycle()

        // Tap inside btnB's expanded margin (outside visual [180..212, 44..76], inside expanded [172..220, 36..84])
        val downB = MotionEvent.obtain(now + 40, now + 40, MotionEvent.ACTION_DOWN, 218f, 60f, 0)
        val upB = MotionEvent.obtain(now + 40, now + 60, MotionEvent.ACTION_UP, 218f, 60f, 0)
        assertTrue(delegate.onTouchEvent(downB))
        assertTrue(delegate.onTouchEvent(upB))
        downB.recycle()
        upB.recycle()

        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, clicksA)
        assertEquals(1, clicksB)

        // GONE child must be ignored by CompositeTouchDelegate
        btnA.visibility = View.GONE
        assertFalse(delegate.hitRectFor(btnA, rectA))
    }

    @Test
    fun formatArrivalClock_respectsContextLocaleOverJvmDefault() {
        val original = Locale.getDefault()
        try {
            val arCtx = contextWithLocale(Locale("ar"))
            val enCtx = contextWithLocale(Locale.ENGLISH)

            Locale.setDefault(Locale.ENGLISH)
            val arOutput = Formatters.formatArrivalClock(arCtx, 600)
            val enOutput = Formatters.formatArrivalClock(enCtx, 600)
            assertNotEquals(
                "Expected Arabic and English arrival clocks to differ when JVM default is EN",
                enOutput,
                arOutput
            )

            Locale.setDefault(Locale("ar"))
            val enOutputUnderArDefault = Formatters.formatArrivalClock(enCtx, 600)
            val arOutputUnderArDefault = Formatters.formatArrivalClock(arCtx, 600)
            assertEquals(enOutput, enOutputUnderArDefault)
            assertEquals(arOutput, arOutputUnderArDefault)

            // Explicit overload with locale & is24Hour format
            val clock24 = Formatters.formatArrivalClock(600, locale = Locale.ENGLISH, is24Hour = true)
            assertTrue("Expected HH:mm format, got $clock24", Regex("^\\d{2}:\\d{2}$").matches(clock24))
            val clock12 = Formatters.formatArrivalClock(600, locale = Locale.ENGLISH, is24Hour = false)
            assertTrue(
                "Expected h:mm AM/PM format, got $clock12",
                Regex("^\\d{1,2}:\\d{2}\\s[AP]M$").matches(clock12)
            )
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun drawAllocationRefactoredViews_renderAcrossMultipleDrawsAndResizes() {
        val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_SahlMaps)
        val themes = listOf(
            SahlMapStyles.MapTheme.DOHA_DUSK,
            SahlMapStyles.MapTheme.DAYLIGHT_CREAM,
            SahlMapStyles.MapTheme.AUTO
        )
        for (theme in themes) {
            val view = SahlMiniMapPreviewView(ctx, theme, 0xFF2B8A65.toInt())
            drawTwiceWithResize(view)
        }

        val darkPalette = SahlMapStyles.darkPaletteFor(MapsPrefs.DarkMapContrast.BALANCED)
        val darkPreview = SahlDarkContrastPreviewView(ctx, darkPalette, 0xFF2B8A65.toInt())
        drawTwiceWithResize(darkPreview)

        val avatarPicker = NavAvatarPickerUi.buildVehiclePuckPickerContent(
            context = ctx,
            pal = SahlUiPalette.of(ctx, isDark = true),
            initialPuckStyle = VehiclePuckStyle.entries.first(),
            initialSizeScale = 1.0f,
            onPuckSelected = {}
        )
        drawTwiceWithResize(avatarPicker, w1 = 360, h1 = 640, w2 = 480, h2 = 720)
    }

    private fun drawTwiceWithResize(
        view: View,
        w1: Int = 120,
        h1: Int = 80,
        w2: Int = 200,
        h2: Int = 140
    ) {
        val bmp1 = Bitmap.createBitmap(w1, h1, Bitmap.Config.ARGB_8888)
        val canvas1 = Canvas(bmp1)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w1, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h1, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w1, h1)
        view.draw(canvas1)
        // Redraw at same dimensions (exercises cached shaders/rects)
        view.draw(canvas1)

        val bmp2 = Bitmap.createBitmap(w2, h2, Bitmap.Config.ARGB_8888)
        val canvas2 = Canvas(bmp2)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h2, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w2, h2)
        view.draw(canvas2)

        bmp1.recycle()
        bmp2.recycle()
    }
}
