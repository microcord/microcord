package com.discord.utilities.view

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Holds content that [sizeHandle] resizes. While it is expanded, pulling down on content already
 * scrolled to its top shrinks it instead, as RN's sheets do; vertical drags started on [dragHeader]
 * resize it in either direction while leaving taps intact. Anywhere else the content scrolls (or
 * refreshes) as usual.
 */
class PullToShrinkLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var sizeHandle: HeightDragHandle? = null

    /**
     * Optional non-scrolling header region (e.g. the expression tray's tab/search bar) where a
     * vertical drag expands or shrinks [sizeHandle] while taps still pass through to its controls.
     */
    var dragHeader: View? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downInHeader = false
    private var dragging = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val handle = sizeHandle ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downInHeader = isPointInHeader(downX, downY)
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                val canScrollUp = if (downInHeader) false else canScrollUpAt(this, downX, downY)
                if (shouldInterceptDrag(handle.isExpanded, downInHeader, dx, dy, touchSlop, canScrollUp)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    // The drag starts here, not at the press, so the tray does not jump by the slop.
                    val start = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_DOWN }
                    handle.onDrag(start)
                    start.recycle()
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(event)
        sizeHandle?.onDrag(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) dragging = false
        return true
    }

    private fun isPointInHeader(x: Float, y: Float): Boolean {
        val header = dragHeader ?: return false
        if (!header.isShown || header.width <= 0 || header.height <= 0) return false
        var left = 0f
        var top = 0f
        var current: View? = header
        while (current != null && current !== this) {
            val parentView = current.parent as? View ?: return false
            left += current.x - parentView.scrollX
            top += current.y - parentView.scrollY
            current = parentView
        }
        if (current !== this) return false
        return x >= left && x < left + header.width && y >= top && y < top + header.height
    }

    /** Whether anything shown under ([x], [y]) can still scroll back towards its top. */
    private fun canScrollUpAt(view: View, x: Float, y: Float): Boolean {
        if (view !== this && view.canScrollVertically(-1)) return true
        if (view !is ViewGroup) return false
        for (i in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val cx = x + view.scrollX - child.left
            val cy = y + view.scrollY - child.top
            if (cx < 0 || cy < 0 || cx >= child.width || cy >= child.height) continue
            if (canScrollUpAt(child, cx, cy)) return true
        }
        return false
    }

    companion object {
        internal fun shouldInterceptDrag(
            isExpanded: Boolean,
            downInHeader: Boolean,
            dx: Float,
            dy: Float,
            touchSlop: Int,
            canScrollUp: Boolean,
        ): Boolean {
            if (abs(dy) <= touchSlop || abs(dy) <= abs(dx)) return false
            if (downInHeader) return if (isExpanded) dy > 0f else dy < 0f
            return isExpanded && dy > 0f && !canScrollUp
        }
    }
}
