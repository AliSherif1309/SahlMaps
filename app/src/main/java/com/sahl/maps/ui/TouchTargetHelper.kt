package com.sahl.maps.ui

import android.graphics.Rect
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View

/**
 * Expands touch hit regions for compact interactive controls to at least [minDp] (default 48dp)
 * without altering their visual size, using a [CompositeTouchDelegate] so multiple sibling
 * controls inside the same parent never clobber one another's [TouchDelegate].
 */
object TouchTargetHelper {

    const val MIN_TOUCH_TARGET_DP = 48f

    /**
     * Ensures each provided [views] has a hit rect of at least [minDp] x [minDp] inside its parent.
     * Views are automatically grouped by their direct parent [View].
     */
    fun ensureMinTouchTarget(vararg views: View, minDp: Float = MIN_TOUCH_TARGET_DP) {
        if (views.isEmpty()) return
        val grouped = LinkedHashMap<View, MutableList<View>>()
        for (view in views) {
            val parent = view.parent as? View ?: continue
            grouped.getOrPut(parent) { mutableListOf() }.add(view)
        }
        for ((parent, children) in grouped) {
            val density = parent.resources.displayMetrics.density
            val minPx = (minDp * density + 0.5f).toInt().coerceAtLeast(1)
            val delegate = (parent.touchDelegate as? CompositeTouchDelegate)
                ?: CompositeTouchDelegate(parent).also { parent.touchDelegate = it }
            for (child in children) {
                delegate.addTarget(child, minPx)
            }
            parent.post {
                if (parent.touchDelegate !== delegate) {
                    parent.touchDelegate = delegate
                }
            }
        }
    }

    /**
     * Computes an expanded hit rect centered on [childRect] so that both width and height are
     * at least [minSizePx].
     */
    internal fun computeExpandedHitRect(childRect: Rect, minSizePx: Int, outRect: Rect) {
        outRect.set(childRect)
        val extraW = (minSizePx - outRect.width()).coerceAtLeast(0)
        val extraH = (minSizePx - outRect.height()).coerceAtLeast(0)
        if (extraW > 0) {
            val padLeft = extraW / 2
            val padRight = extraW - padLeft
            outRect.left -= padLeft
            outRect.right += padRight
        }
        if (extraH > 0) {
            val padTop = extraH / 2
            val padBottom = extraH - padTop
            outRect.top -= padTop
            outRect.bottom += padBottom
        }
    }
}

/**
 * A [TouchDelegate] that dispatches touch events to multiple child views within the same parent,
 * dynamically computing each child's expanded hit rect so layout shifts and sibling visibility
 * changes are always respected.
 */
class CompositeTouchDelegate(
    private val parent: View
) : TouchDelegate(Rect(), parent) {

    private data class Target(val view: View, var minSizePx: Int)

    private val targets = mutableListOf<Target>()
    private val childRect = Rect()
    private val expandedRect = Rect()
    private var activeTarget: View? = null

    fun targetCount(): Int = targets.size

    fun addTarget(view: View, minSizePx: Int) {
        val existing = targets.firstOrNull { it.view === view }
        if (existing != null) {
            existing.minSizePx = minSizePx
        } else {
            targets.add(Target(view, minSizePx))
        }
    }

    fun hitRectFor(view: View, outRect: Rect): Boolean {
        val target = targets.firstOrNull { it.view === view } ?: return false
        if (view.visibility != View.VISIBLE || !view.isEnabled) return false
        if (view.parent !== parent) return false
        view.getHitRect(childRect)
        TouchTargetHelper.computeExpandedHitRect(childRect, target.minSizePx, outRect)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.toInt()
        val y = event.y.toInt()

        var targetView: View? = null
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTarget = null
                for (target in targets) {
                    val v = target.view
                    if (v.visibility != View.VISIBLE || !v.isEnabled || v.parent !== parent) continue
                    v.getHitRect(childRect)
                    TouchTargetHelper.computeExpandedHitRect(childRect, target.minSizePx, expandedRect)
                    if (expandedRect.contains(x, y)) {
                        targetView = v
                        activeTarget = v
                        break
                    }
                }
            }
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                targetView = activeTarget
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    activeTarget = null
                }
            }
            else -> targetView = activeTarget
        }

        val dispatched = targetView ?: return false
        if (dispatched.visibility != View.VISIBLE || !dispatched.isEnabled) {
            activeTarget = null
            return false
        }

        val localEvent = MotionEvent.obtain(event)
        return try {
            val centeredX = (dispatched.width / 2f).coerceAtLeast(0f)
            val centeredY = (dispatched.height / 2f).coerceAtLeast(0f)
            localEvent.setLocation(centeredX, centeredY)
            dispatched.dispatchTouchEvent(localEvent)
        } finally {
            localEvent.recycle()
        }
    }
}
