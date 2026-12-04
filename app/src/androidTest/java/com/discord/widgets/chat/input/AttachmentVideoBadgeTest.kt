package com.discord.widgets.chat.input

import android.text.format.DateUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.discord.R
import com.discord.databinding.WidgetChatInputGridImageBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttachmentVideoBadgeTest {
    @Test
    fun badgeShowsDurationOrVideoAndDisappearsWhenReboundToAPhoto() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme_Dark)
            val tile = WidgetChatInputGridImageBinding.inflate(LayoutInflater.from(context))
            val badge = tile.itemVideoIndicator
            val params = badge.layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.END or Gravity.BOTTOM, params.gravity)
            assertEquals((3 * context.resources.displayMetrics.density + 0.5f).toInt(), params.marginEnd)
            val labelSize = context.resources.getDimensionPixelSize(R.dimen.attachment_grid_badge_text_size)
            assertEquals(labelSize.toFloat(), badge.textSize, 0.01f)
            assertNotNull(badge.compoundDrawablesRelative[0])
            assertEquals(context.getColor(R.color.black_alpha_60), badge.backgroundTintList?.defaultColor)
            assertFalse(badge.isClickable)

            tile.bindMediaType(true, 65_900L)
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals(DateUtils.formatElapsedTime(65), badge.text.toString())
            tile.bindMediaType(true, 0L)
            assertEquals(context.getString(R.string.video), badge.text.toString())
            tile.bindMediaType(false, 0L)
            assertEquals(View.GONE, badge.visibility)
            assertEquals(context.getString(R.string.image), tile.contentIv.contentDescription)
        }
    }
}
