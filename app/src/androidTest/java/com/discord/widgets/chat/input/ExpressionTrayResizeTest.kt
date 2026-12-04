package com.discord.widgets.chat.input

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.discord.R
import com.discord.databinding.WidgetExpressionTrayBinding
import com.discord.databinding.WidgetEmojiPickerBinding
import com.discord.databinding.WidgetStickerPickerBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpressionTrayResizeTest {
    @Test
    fun narrowingAndWideningThePaneKeepsTilesWithinTheirColumns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme_Dark)
            val inflater = LayoutInflater.from(context)
            fun checkGrid(grid: RecyclerView, tileLayout: Int, tileSize: Int) {
                val manager = GridLayoutManager(context, 8)
                grid.layoutManager = manager
                grid.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount() = 20
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                        object : RecyclerView.ViewHolder(inflater.inflate(tileLayout, parent, false)) {}
                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
                }
                for (width in listOf(tileSize * 6, tileSize * 3 - 1, tileSize / 2, tileSize * 6)) {
                    val height = tileSize * 2
                    grid.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                    )
                    grid.layout(0, 0, width, height)
                    assertEquals((width / tileSize).coerceAtLeast(1), manager.spanCount)
                    val row = (0 until manager.spanCount).map { requireNotNull(manager.findViewByPosition(it)) }
                        .sortedBy(View::getLeft)
                    assertTrue(row.first().left >= 0 && row.last().right <= width)
                    assertTrue(row.zipWithNext().all { (left, right) -> left.right <= right.left })
                }
            }
            checkGrid(WidgetEmojiPickerBinding.inflate(inflater).chatInputEmojiPickerRecycler,
                R.layout.emoji_picker_emoji_item, context.resources.getDimensionPixelSize(R.dimen.chat_input_emoji_size))
            checkGrid(WidgetStickerPickerBinding.inflate(inflater).chatInputStickerPickerRecycler,
                R.layout.sticker_picker_sticker_item, context.resources.getDimensionPixelSize(R.dimen.chat_input_sticker_size))
        }
    }

    @Test
    fun openTrayFollowsPaneResizesAndToolbarCollapse() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme_Dark)
            val tray = WidgetExpressionTrayBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false)
            val density = context.resources.displayMetrics.density
            fun layout(widthDp: Int, heightDp: Int) {
                val width = (widthDp * density).toInt()
                val height = (heightDp * density).toInt()
                tray.root.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                tray.root.layout(0, 0, width, height)
            }

            fun assertContentFits() {
                val content = tray.expressionTrayContentContainer
                assertEquals(tray.root.width, content.width)
                assertEquals(tray.expressionTrayToolbarLayout.bottom, content.top)
                assertEquals(tray.expressionTrayLandingPage.height, content.bottom)
                for (index in 0 until content.childCount) {
                    assertEquals(content.width, content.getChildAt(index).width)
                }
            }

            layout(400, 280)
            assertContentFits()
            layout(740, 280)
            assertContentFits()
            layout(740, 480)
            assertContentFits()
            tray.expressionTrayToolbarLayout.setExpanded(false, false)
            layout(740, 480)
            layout(740, 480)
            assertContentFits()
            layout(400, 280)
            assertContentFits()
        }
    }
}
