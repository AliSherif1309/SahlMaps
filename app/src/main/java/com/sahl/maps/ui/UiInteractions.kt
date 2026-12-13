package com.sahl.maps.ui

import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Attaches a subtle tactile press-spring (scale 0.96f on press, spring back to 1.0f on release)
 * and crisp haptic tick without interfering with click or scroll gestures.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.attachSahlPressSpring(haptic: Int = HapticFeedbackConstants.CLOCK_TICK) {
    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.performHapticFeedback(haptic)
                v.animate()
                    .scaleX(0.96f)
                    .scaleY(0.96f)
                    .setDuration(90L)
                    .setInterpolator(null)
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(180L)
                    .setInterpolator(OvershootInterpolator(1.6f))
                    .start()
            }
        }
        false
    }
}
