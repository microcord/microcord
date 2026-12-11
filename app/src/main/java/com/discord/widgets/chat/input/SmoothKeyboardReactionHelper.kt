package com.discord.widgets.chat.input

import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Mirrors the live IME + navigation-bar bottom inset to [onBottomInsetChanged] on every frame of
 * the real system keyboard animation, instead of only its settled value — this is what turns an
 * instant layout jump into a smooth slide in lockstep with the actual keyboard motion.
 */
class SmoothKeyboardReactionHelper private constructor(
    private val view: View,
    private val onBottomInsetChanged: (Int) -> Unit,
) : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
    private val motion = ComposerImeMotion<WindowInsetsAnimationCompat>()

    override fun onPrepare(animation: WindowInsetsAnimationCompat) {
        if (view.hasWindowFocus() && animation.typeMask and WindowInsetsCompat.Type.ime() != 0) {
            motion.begin(animation)
        }
    }

    override fun onProgress(
        insets: WindowInsetsCompat,
        runningAnimations: MutableList<WindowInsetsAnimationCompat>,
    ): WindowInsetsCompat {
        if (view.hasWindowFocus() && runningAnimations.any { motion.isCurrent(it) }) {
            onBottomInsetChanged(bottomInset(insets))
        }
        return insets
    }

    override fun onEnd(animation: WindowInsetsAnimationCompat) {
        if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0) return
        if (!motion.isRunning || motion.finish(animation)) refresh()
    }

    fun refresh() {
        if (!view.hasWindowFocus() || motion.isRunning) return
        ViewCompat.getRootWindowInsets(view)?.let { onBottomInsetChanged(bottomInset(it)) }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) refresh() else motion.reset()
    }

    fun uninstall() {
        ViewCompat.setWindowInsetsAnimationCallback(view, null)
        motion.reset()
    }

    // ime()'s bottom inset overlaps the nav bar's own region, which is already reserved elsewhere
    // (see WidgetHome.applyPanelInsets); subtract it out here too.
    private fun bottomInset(insets: WindowInsetsCompat): Int =
        composerBottomInset(
            insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
            insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
        )

    companion object {
        fun install(view: View, onBottomInsetChanged: (Int) -> Unit = {}): SmoothKeyboardReactionHelper? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            return SmoothKeyboardReactionHelper(view, onBottomInsetChanged).also {
                ViewCompat.setWindowInsetsAnimationCallback(view, it)
            }
        }
    }
}

internal class ComposerImeMotion<Animation : Any> {
    private var current: Animation? = null
    val isRunning get() = current != null

    fun begin(animation: Animation) { current = animation }
    fun isCurrent(animation: Animation) = current === animation
    fun reset() { current = null }

    fun finish(animation: Animation): Boolean {
        if (!isCurrent(animation)) return false
        reset()
        return true
    }
}

internal fun composerBottomInset(ime: Int, navigation: Int) = (ime - navigation).coerceAtLeast(0)

internal fun smoothKeyboardMode(original: Int) =
    (original and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
