package com.discord.widgets.chat.input.expression

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.discord.R
import com.discord.utilities.recycler.GridColumnSpaceItemDecoration

/** Fits the columns before RecyclerView measures or reuses any tiles for this chat pane. */
open class ExpressionPickerGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.recyclerview.R.attr.recyclerViewStyle,
) : RecyclerView(context, attrs, defStyleAttr) {
    private val tileWidth: Int
    private val gap: Int
    private val maxColumns: Int

    init {
        val values = context.obtainStyledAttributes(attrs, R.styleable.ExpressionPickerGridView)
        try {
            tileWidth = values.getDimensionPixelSize(R.styleable.ExpressionPickerGridView_android_columnWidth, 1).coerceAtLeast(1)
            gap = values.getDimensionPixelSize(R.styleable.ExpressionPickerGridView_android_horizontalSpacing, 0)
            maxColumns = values.getInt(R.styleable.ExpressionPickerGridView_android_numColumns, Int.MAX_VALUE)
        } finally {
            values.recycle()
        }
        if (gap > 0) addItemDecoration(GridColumnSpaceItemDecoration(gap))
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val available = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
        val columns = pickerColumnCount(available, tileWidth, gap, maxColumns)
        when (val manager = layoutManager) {
            is GridLayoutManager -> if (manager.spanCount != columns) {
                manager.spanCount = columns
                invalidateItemDecorations()
            }
            is StaggeredGridLayoutManager -> if (manager.spanCount != columns) {
                manager.spanCount = columns
                invalidateItemDecorations()
            }
        }
        onMeasureColumns(columns)
        super.onMeasure(widthSpec, heightSpec)
    }

    protected open fun onMeasureColumns(columns: Int) = Unit
}

internal fun pickerColumnCount(available: Int, tileWidth: Int, gap: Int, maxColumns: Int): Int =
    ((available + gap) / (tileWidth + gap)).coerceIn(1, maxColumns)
