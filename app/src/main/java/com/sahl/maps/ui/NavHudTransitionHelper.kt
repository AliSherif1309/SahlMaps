package com.sahl.maps.ui

import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.sahl.maps.data.NavMode

/**
 * Defensive helpers for CoordinatorLayout HUD transitions, BottomSheetBehavior state changes,
 * Compass margin updates, and MapLibre viewport padding clamping across Explore, Preview,
 * Navigating, and Arrived modes.
 */
object NavHudTransitionHelper {

    fun configureExploreBottomSheet(
        sheet: View,
        peekHeightPx: Int
    ): BottomSheetBehavior<View>? {
        if (sheet.layoutParams !is CoordinatorLayout.LayoutParams) return null
        return runCatching {
            BottomSheetBehavior.from(sheet).apply {
                isHideable = false
                isFitToContents = false
                halfExpandedRatio = 0.44f
                peekHeight = peekHeightPx.coerceAtLeast(0)
                state = BottomSheetBehavior.STATE_COLLAPSED
            }
        }.getOrNull()
    }

    fun computeExploreSheetExpandedOffsetPx(
        statusBarTopInset: Int,
        topMarginPx: Int
    ): Int = statusBarTopInset.coerceAtLeast(0) + topMarginPx.coerceAtLeast(0)

    fun setExploreSheetListVisible(
        container: ViewGroup,
        visible: Boolean
    ) {
        val targetVis = if (visible) View.VISIBLE else View.GONE
        for (i in 1 until container.childCount) {
            val child = container.getChildAt(i)
            if (child.visibility != targetVis) {
                child.visibility = targetVis
            }
        }
    }

    fun setExploreSheetVisible(
        sheet: View,
        behavior: BottomSheetBehavior<*>?,
        visible: Boolean
    ) {
        if (visible) {
            sheet.visibility = View.VISIBLE
            if (behavior != null && behavior.state == BottomSheetBehavior.STATE_HIDDEN) {
                runCatching { behavior.state = BottomSheetBehavior.STATE_COLLAPSED }
            }
        } else {
            if (behavior != null && behavior.state != BottomSheetBehavior.STATE_COLLAPSED) {
                runCatching { behavior.state = BottomSheetBehavior.STATE_COLLAPSED }
            }
            sheet.visibility = View.GONE
        }
    }

    fun applyCompassTopMargin(
        fabCompass: View,
        topOverlayBottom: Int,
        gapPx: Int
    ) {
        val lp = fabCompass.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val desiredTop = (topOverlayBottom + gapPx).coerceAtLeast(0)
        if (lp.topMargin != desiredTop) {
            lp.topMargin = desiredTop
            if (fabCompass.isInLayout) {
                fabCompass.post { fabCompass.requestLayout() }
            } else {
                fabCompass.layoutParams = lp
            }
        }
    }

    fun computeBottomFloatingHudOffsetPx(
        mode: NavMode,
        rootHeight: Int,
        sheetTop: Int,
        bottomOverlayHeight: Int,
        navBarBottomInset: Int,
        dp16: Int,
        dp96: Int,
        dp6: Int,
        sheetGapPx: Int = 0
    ): Int {
        return if (mode == NavMode.EXPLORE) {
            if (rootHeight > 0 && sheetTop in 1..rootHeight) {
                (rootHeight - sheetTop - dp16 + sheetGapPx).coerceAtLeast(0)
            } else {
                (dp96 + navBarBottomInset - dp16 + sheetGapPx).coerceAtLeast(0)
            }
        } else {
            (bottomOverlayHeight - dp6).coerceAtLeast(0)
        }
    }

    fun clampHudOffsetBelowTopFloor(
        desiredOffsetPx: Int,
        viewTopWithoutTranslation: Int,
        topFloorPx: Int
    ): Int {
        if (viewTopWithoutTranslation <= 0) return desiredOffsetPx.coerceAtLeast(0)
        val maxOffset = (viewTopWithoutTranslation - topFloorPx).coerceAtLeast(0)
        return desiredOffsetPx.coerceIn(0, maxOffset)
    }

    fun computeRightRailOffsetPx(
        mode: NavMode,
        rootHeight: Int,
        sheetTop: Int,
        bottomOverlayHeight: Int,
        navBarBottomInset: Int,
        dp16: Int,
        dp96: Int,
        dp6: Int
    ): Int = computeBottomFloatingHudOffsetPx(
        mode = mode,
        rootHeight = rootHeight,
        sheetTop = sheetTop,
        bottomOverlayHeight = bottomOverlayHeight,
        navBarBottomInset = navBarBottomInset,
        dp16 = dp16,
        dp96 = dp96,
        dp6 = dp6,
        sheetGapPx = 0
    )

    fun computeMapPadding(
        mode: NavMode,
        topOverlayHeight: Int,
        bottomOverlayHeight: Int,
        rootHeight: Int,
        mapHeight: Int,
        sheetTop: Int,
        navBarBottomInset: Int,
        dp96: Int,
        stableNavTopHeight: Int = 0
    ): IntArray {
        val isNav = mode == NavMode.NAVIGATING || mode == NavMode.ARRIVED
        val topPad = if (mode == NavMode.NAVIGATING && stableNavTopHeight > 0) {
            stableNavTopHeight.coerceAtLeast(180)
        } else {
            topOverlayHeight.coerceAtLeast(180)
        }
        var bottomPad = if (isNav || mode == NavMode.PREVIEW) {
            bottomOverlayHeight.coerceAtLeast(180)
        } else {
            if (rootHeight > 0 && sheetTop > 0) {
                val minSheetPad = dp96.coerceAtLeast(0)
                val maxSheetPad = (rootHeight / 2).coerceAtLeast(minSheetPad)
                (rootHeight - sheetTop).coerceIn(minSheetPad, maxSheetPad)
            } else {
                (dp96 + navBarBottomInset).coerceAtLeast(0)
            }
        }
        // Lower puck gently (~20-24% above bottom card) for noticeably more forward road view
        // while keeping strict safe bottom clearance above the bottom overlay.
        val extraLookAhead = if (isNav && mapHeight > 0) (mapHeight * 0.30f).toInt() else 0
        var topTotal = topPad + extraLookAhead

        if (mapHeight > 0) {
            val maxCombined = (mapHeight * 0.78f).toInt().coerceAtLeast(0)
            val combined = topTotal + bottomPad
            if (combined > maxCombined && combined > 0) {
                val scale = maxCombined.toFloat() / combined.toFloat()
                topTotal = (topTotal * scale).toInt()
                bottomPad = (bottomPad * scale).toInt()
            }
        }
        return intArrayOf(0, topTotal.coerceAtLeast(0), 0, bottomPad.coerceAtLeast(0))
    }

    fun beginSafeModeTransition(
        topOverlay: ViewGroup,
        bottomOverlay: ViewGroup
    ) {
        listOf(topOverlay, bottomOverlay).forEach { container ->
            if (container.isLaidOut && container.isAttachedToWindow) {
                runCatching {
                    TransitionManager.beginDelayedTransition(
                        container,
                        AutoTransition().apply {
                            duration = 220L
                            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                        }
                    )
                }
            }
        }
    }
}
