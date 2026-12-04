package com.discord.utilities.recycler

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

class GridColumnSpaceItemDecoration(
    private val columnSpacePx: Int,
) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        super.getItemOffsets(outRect, view, parent, state)
        // A staggered grid puts each item in whichever column is shortest, so the position says
        // nothing about the column; going by it overlapped tiles from the second row on.
        val manager = parent.layoutManager
        val columnCount: Int
        val columnFromLeft: Int
        when (manager) {
            is StaggeredGridLayoutManager -> {
                val params = view.layoutParams as StaggeredGridLayoutManager.LayoutParams
                if (params.isFullSpan) return
                columnCount = manager.spanCount
                columnFromLeft = params.spanIndex
            }
            is GridLayoutManager -> {
                val params = view.layoutParams as GridLayoutManager.LayoutParams
                columnCount = manager.spanCount
                columnFromLeft = if (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    columnCount - 1 - params.spanIndex
                } else params.spanIndex
            }
            else -> return
        }
        if (columnFromLeft !in 0 until columnCount) return
        outRect.left = columnFromLeft * columnSpacePx / columnCount
        outRect.right = columnSpacePx - (columnFromLeft + 1) * columnSpacePx / columnCount
    }
}
