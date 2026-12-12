package com.discord.utilities.textprocessing

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.EditText
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.utilities.icon.IconUtils
import com.facebook.common.executors.UiThreadImmediateExecutorService
import com.facebook.common.references.CloseableReference
import com.facebook.datasource.DataSource
import com.facebook.drawee.backends.pipeline.Fresco
import com.facebook.imagepipeline.datasource.BaseBitmapDataSubscriber
import com.facebook.imagepipeline.image.CloseableImage
import com.facebook.imagepipeline.request.ImageRequest

/**
 * Shows a custom emoji's `<:name:id>` text in an input as the emoji image, while the text itself
 * (what gets sent) stays unchanged underneath the span. Always the still image: an animated
 * request decodes to an animation, which a bitmap subscriber receives as null.
 */
object InputEmojiSpans {

    fun render(input: EditText, start: Int, end: Int, emoji: ModelEmojiCustom) {
        val replacement = input.text?.substring(start, end) ?: return
        // The CDN answers 400 to sizes outside its fixed set.
        val sizePx = IconUtils.getMediaProxySize((EMOJI_SIZE_DP * input.resources.displayMetrics.density).toInt())
        Fresco.getImagePipeline()
            .fetchDecodedImage(ImageRequest.fromUri(emoji.getImageUri(false, sizePx, input.context)), input)
            .subscribe(object : BaseBitmapDataSubscriber() {
                override fun onNewResultImpl(bitmap: Bitmap?) {
                    val editable = input.text ?: return
                    if (bitmap == null || editable.length < end || editable.substring(start, end) != replacement) return
                    // The pipeline recycles its bitmap after this callback, so the span keeps a copy.
                    val copy = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false) ?: return
                    val size = input.lineHeight
                    val drawable = BitmapDrawable(input.resources, copy).apply { setBounds(0, 0, size, size) }
                    editable.setSpan(ImageSpan(drawable, ImageSpan.ALIGN_BOTTOM), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    input.invalidate()
                }

                override fun onFailureImpl(dataSource: DataSource<CloseableReference<CloseableImage>>) = Unit
            }, UiThreadImmediateExecutorService.getInstance())
    }

    private const val EMOJI_SIZE_DP = 24
}
