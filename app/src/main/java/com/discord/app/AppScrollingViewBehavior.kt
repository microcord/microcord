package com.discord.app

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.AppBarLayout

class AppScrollingViewBehavior(
    context: Context,
    attrs: AttributeSet,
) : AppBarLayout.ScrollingViewBehavior(context, attrs) {
    private var initialPadding: Rect? = null
    private var topInset: Int = 0
    private var imeBottomInset: Int = 0

    override fun onApplyWindowInsets(
        coordinatorLayout: CoordinatorLayout,
        child: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        ViewCompat.setOnApplyWindowInsetsListener(child, NO_OP_WINDOW_INSETS_LISTENER)
        val padding = initialPadding ?: Rect(
            child.paddingLeft,
            child.paddingTop,
            child.paddingRight,
            child.paddingBottom,
        ).also { initialPadding = it }

        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val newTopInset = systemBars.top
        val newImeBottom = ime.bottom
        val remainingNavBottom = resolveRemainingNavBottom(systemBars.bottom, newImeBottom)

        val measureInsetsChanged = topInset != newTopInset || imeBottomInset != newImeBottom
        topInset = newTopInset
        imeBottomInset = newImeBottom

        child.setPadding(
            padding.left + systemBars.left,
            padding.top,
            padding.right + systemBars.right,
            padding.bottom + remainingNavBottom,
        )
        if (measureInsetsChanged) child.requestLayout()
        return insets
    }

    override fun onMeasureChild(
        parent: CoordinatorLayout,
        child: View,
        parentWidthMeasureSpec: Int,
        widthUsed: Int,
        parentHeightMeasureSpec: Int,
        heightUsed: Int,
    ): Boolean {
        // When a scrolling child opts into fitsSystemWindows, CoordinatorLayout gives it the full
        // window height. Shrinking its measured height by the unconsumed top bar offset and the
        // IME inset (instead of applying the IME as bottom padding alone) lets NestedScrollView
        // detect the size change and auto-scroll focused inputs above the keyboard.
        val extraHeightUsed = if (child.fitsSystemWindows) {
            val header = parent.getDependencies(child).firstOrNull { it is AppBarLayout }
            resolveExtraHeightUsed(
                topInset = topInset,
                imeBottomInset = imeBottomInset,
                hasUninsetHeader = header != null && !header.fitsSystemWindows,
            )
        } else {
            0
        }
        return super.onMeasureChild(
            parent,
            child,
            parentWidthMeasureSpec,
            widthUsed,
            parentHeightMeasureSpec,
            heightUsed + extraHeightUsed,
        )
    }

    internal companion object {
        val NO_OP_WINDOW_INSETS_LISTENER = OnApplyWindowInsetsListener { _, insets -> insets }

        fun resolveRemainingNavBottom(systemBarBottom: Int, imeBottom: Int): Int =
            (systemBarBottom - imeBottom).coerceAtLeast(0)

        fun resolveExtraHeightUsed(
            topInset: Int,
            imeBottomInset: Int,
            hasUninsetHeader: Boolean,
        ): Int = (if (hasUninsetHeader) topInset else 0) + imeBottomInset
    }
}
