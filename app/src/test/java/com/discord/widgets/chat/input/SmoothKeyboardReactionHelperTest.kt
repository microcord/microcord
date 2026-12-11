package com.discord.widgets.chat.input

import android.view.WindowManager.LayoutParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothKeyboardReactionHelperTest {
    @Test fun keyboardSpaceExcludesTheNavigationBar() {
        assertEquals(0, composerBottomInset(0, 96))
        assertEquals(0, composerBottomInset(96, 96))
        assertEquals(712, composerBottomInset(808, 96))
        assertEquals(808, composerBottomInset(808, 0))
    }

    @Test fun manualAdjustmentPreservesTheManifestKeyboardState() {
        val original = LayoutParams.SOFT_INPUT_ADJUST_RESIZE or LayoutParams.SOFT_INPUT_STATE_HIDDEN
        assertEquals(
            LayoutParams.SOFT_INPUT_ADJUST_NOTHING or LayoutParams.SOFT_INPUT_STATE_HIDDEN,
            smoothKeyboardMode(original),
        )
    }

    @Test fun anInterruptedAnimationCannotSettleItsReplacement() {
        val motion = ComposerImeMotion<Any>()
        val opening = Any()
        val closing = Any()
        motion.begin(opening)
        motion.begin(closing)
        assertFalse(motion.finish(opening))
        assertTrue(motion.isRunning)
        assertTrue(motion.isCurrent(closing))
        assertTrue(motion.finish(closing))
        assertFalse(motion.isRunning)
    }

    @Test fun losingFocusAllowsFreshInsetsWithoutAnAnimationEnd() {
        val motion = ComposerImeMotion<Any>()
        val opening = Any()
        motion.begin(opening)
        motion.reset()
        assertFalse(motion.isRunning)
        assertFalse(motion.isCurrent(opening))
        assertFalse(motion.finish(opening))
    }
}
