package com.discord.utilities.view.text

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.Spanned
import android.text.SpannedString
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.AndroidRuntimeException
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.TextView.BufferType
import com.discord.R
import com.discord.app.AppToast
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.textprocessing.CodeCopySpan
import com.discord.utilities.textprocessing.spans.SpoilerSpan
import java.util.concurrent.atomic.AtomicBoolean

class LinkifiedTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : SimpleDraweeSpanTextView(context, attrs, defStyleAttr) {
    private val spanTouchListener = ClickableSpanOnTouchListener(urlSpanClickHandler)

    init {
        setOnTouchListener(spanTouchListener)
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        // Setting a movement method on the immutable text below makes TextView set that same text
        // again; letting it through detaches the drawee spans and leaves custom emoji as blank gaps.
        // Links go through the touch listener, so nothing is lost by skipping it. Empty text is
        // let through: the TextView constructor sets the same interned "" it starts with, and
        // before Android 9 skipping that leaves its transformed text null and measuring crashes.
        if (!text.isNullOrEmpty() && text === getText()) return
        // A Spannable makes TextView lay text out with DynamicLayout, which on bind costs ~20 ms
        // for a long message. Links are found by the touch listener and spoilers flip state on the
        // span objects themselves, so an immutable copy holding the same spans behaves identically
        // and lays out with the far cheaper StaticLayout.
        val immutable = text is Spanned && !isTextSelectable && autoLinkMask == 0
        val content = if (immutable) SpannedString(text) else text
        val bufferType = if (immutable) BufferType.NORMAL else type
        setTextSafely(content, bufferType)
    }

    private fun setTextSafely(text: CharSequence?, type: BufferType?) {
        try {
            super.setText(text, type)
        } catch (error: AndroidRuntimeException) {
            if (error.cause is PackageManager.NameNotFoundException) {
                autoLinkMask = 0
                super.setText(text, type)
            } else {
                Log.w(LinkifiedTextView::class.java.toString(), "could not setText()", error)
                super.setText(null, type)
            }
        } catch (error: Exception) {
            Log.w(LinkifiedTextView::class.java.toString(), "Unable to linkify text", error)
            if (Build.VERSION.SDK_INT !in 24..25) super.setText(null, type)
        } finally {
            movementMethod = null
        }
    }

    private class ClickableSpanOnTouchListener(
        private val urlClickHandler: ((View, String) -> Unit)?,
    ) : OnTouchListener {
        private val isClickHandled = AtomicBoolean(false)
        private var pendingLongPress: Runnable? = null

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val textView = view as? LinkifiedTextView ?: return false
            val span = touchedSpan(textView, event)
            if (span == null) {
                cancelLongPress(view)
                return false
            }

            return when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isClickHandled.set(false)
                    cancelLongPress(view)
                    if (span is com.discord.utilities.spans.ClickableSpan) {
                        val runnable = Runnable {
                            if (isClickHandled.compareAndSet(false, true)) {
                                span.onLongPress?.invoke(view)
                            }
                            pendingLongPress = null
                        }
                        pendingLongPress = runnable
                        view.postDelayed(runnable, 500L)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress(view)
                    if (isClickHandled.compareAndSet(false, true)) {
                        if (span is URLSpan && urlClickHandler != null) {
                            urlClickHandler.invoke(view, span.url)
                        } else {
                            span.onClick(view)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress(view)
                    true
                }
                else -> false
            }
        }

        private fun cancelLongPress(view: View) {
            pendingLongPress?.let(view::removeCallbacks)
            pendingLongPress = null
        }

        private fun touchedSpan(view: LinkifiedTextView, event: MotionEvent): ClickableSpan? {
            val spanned = view.text as? Spanned ?: return null
            val textLayout = view.layout ?: return null
            val x = view.scrollX + event.x.toInt() - view.totalPaddingLeft
            val y = view.scrollY + event.y.toInt() - view.totalPaddingTop
            return try {
                val line = textLayout.getLineForVertical(y)
                val insideText = x >= textLayout.getLineLeft(line) && x <= textLayout.getLineRight(line)
                val offset = if (insideText) textLayout.getOffsetForHorizontal(line, x.toFloat()) else -1
                val existing = if (insideText) {
                    spanned.getSpans(offset, offset, ClickableSpan::class.java).firstOrNull()
                } else null
                if (view.id == R.id.chat_list_adapter_item_text && (existing == null || existing is URLSpan) &&
                    y in 0 until textLayout.height && x in 0 until textLayout.width
                ) {
                    val start = textLayout.getLineStart(line)
                    val end = textLayout.getLineEnd(line)
                    val code = spanned.getSpans(start, end, CodeCopySpan::class.java).firstOrNull {
                        it.isBlock || offset in spanned.getSpanStart(it)..spanned.getSpanEnd(it)
                    }
                    if (code != null) return codeAction(spanned, code) ?: existing
                }
                existing
            } catch (error: IndexOutOfBoundsException) {
                Log.w(javaClass.name, "failed to get touched clickable spans", error)
                null
            }
        }

        private fun codeAction(text: Spanned, code: CodeCopySpan): ClickableSpan? {
            if (!FeatureFlags.copyInlineCodeEnabled()) return null
            val start = text.getSpanStart(code)
            val end = text.getSpanEnd(code)
            if (start < 0 || end <= start || text.getSpans(start, end, SpoilerSpan::class.java).any { !it.isRevealed }) {
                return null
            }
            return com.discord.utilities.spans.ClickableSpan(null, false, onLongPress = { view ->
                generateSequence(view.parent) { it.parent }.filterIsInstance<View>()
                    .firstOrNull { it.isLongClickable }?.performLongClick()
            }) { view ->
                AppToast.copyToClipboard(view.context, code.source ?: text.subSequence(start, end).toString())
            }
        }
    }

    companion object {
        private var urlSpanClickHandler: ((View, String) -> Unit)? = null

        @JvmStatic
        fun `init`(handler: ((View, String) -> Unit)? = null): Unit? {
            if (handler == null) return null
            urlSpanClickHandler = handler
            return Unit
        }
    }
}
