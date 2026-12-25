package com.discord.widgets.user.profile

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.withSave
import androidx.core.graphics.drawable.DrawableCompat

/**
 * Thought-bubble background for a profile's custom status, drawn next to the avatar.
 *
 * Drawing the border pass before the opaque fill pass lets the medium dot overlap the top-left of
 * the pill without leaving an internal seam line between them.
 */
internal class CustomStatusThoughtBubbleDrawable(context: Context) : Drawable() {
    private val pixelsPerDp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fill = Color.TRANSPARENT
    private var border = Color.TRANSPARENT
    private var opacity = 255

    fun setColors(fillColor: Int, strokeColor: Int) {
        if (fill == fillColor && border == strokeColor) return
        fill = fillColor
        border = strokeColor
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val width = bounds.width() / pixelsPerDp
        val height = bounds.height() / pixelsPerDp
        if (width <= 11f || height <= 7.5f) return
        val rtl = DrawableCompat.getLayoutDirection(this) == View.LAYOUT_DIRECTION_RTL
        canvas.withSave {
            translate((if (rtl) bounds.right else bounds.left).toFloat(), bounds.top.toFloat())
            scale(if (rtl) -pixelsPerDp else pixelsPerDp, pixelsPerDp)
            drawBubble(width, height, border, 1f)
            drawBubble(width, height, fill, 0f)
        }
    }

    private fun Canvas.drawBubble(width: Float, height: Float, color: Int, outset: Float) {
        paint.color = color
        paint.alpha = Color.alpha(color) * opacity / 255
        val radius = 16f + outset
        drawRoundRect(10f - outset, 6.5f - outset, width - 1f + outset, height - 1f + outset, radius, radius, paint)
        drawCircle(17.5f, 7.5f, 6.5f + outset, paint)
        drawCircle(4.5f, 8f, 3.5f + outset, paint)
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
