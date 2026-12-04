package com.discord.utilities.views

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.appbar.AppBarLayout

class ContentResizingCoordinatorLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : CoordinatorLayout(context, attrs, defStyleAttr) {
    private var appBarLayout: AppBarLayout? = null
    private var containerHeight = 0
    private var currentVerticalOffset = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        containerHeight = MeasureSpec.getSize(heightMeasureSpec)
        if (appBarLayout == null && childCount >= 2) {
            val appBar = getChildAt(0) as AppBarLayout
            appBarLayout = appBar
            appBar.addOnOffsetChangedListener { _, offset ->
                if (offset != currentVerticalOffset) {
                    currentVerticalOffset = offset
                    requestLayout()
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onMeasureChild(
        child: View,
        parentWidthMeasureSpec: Int,
        widthUsed: Int,
        parentHeightMeasureSpec: Int,
        heightUsed: Int,
    ) {
        // ScrollingViewBehavior measures its dependents after the app bar. Keep its positioning,
        // but give each page exactly the space below the currently visible part of the bar.
        val appBar = appBarLayout
        val heightSpec = if (appBar != null && child !== appBar) {
            val visibleHeader = (appBar.measuredHeight + currentVerticalOffset).coerceAtLeast(0)
            MeasureSpec.makeMeasureSpec((containerHeight - visibleHeader).coerceAtLeast(0), MeasureSpec.EXACTLY)
        } else {
            parentHeightMeasureSpec
        }
        super.onMeasureChild(child, parentWidthMeasureSpec, widthUsed, heightSpec, heightUsed)
    }
}
