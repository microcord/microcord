package com.discord.utilities.view

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullToShrinkLayoutTest {

    @Test
    fun `header vertical drags resize while taps and horizontal moves pass through`() {
        val slop = 12
        // Dragging up on the header expands a collapsed tray.
        assertTrue(PullToShrinkLayout.shouldInterceptDrag(false, true, 0f, -20f, slop, canScrollUp = true))
        // Dragging down on the header shrinks an expanded tray.
        assertTrue(PullToShrinkLayout.shouldInterceptDrag(true, true, 0f, 20f, slop, canScrollUp = true))
        // Dragging down while collapsed or up while expanded does not steal touches.
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(false, true, 0f, 20f, slop, canScrollUp = false))
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(true, true, 0f, -20f, slop, canScrollUp = false))
        // Taps (within touch slop) and horizontal swipes pass through to tab/search controls.
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(false, true, 0f, -10f, slop, canScrollUp = false))
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(false, true, 30f, -20f, slop, canScrollUp = false))
    }

    @Test
    fun `content area only intercepts pull-down when expanded and already scrolled to top`() {
        val slop = 12
        assertTrue(PullToShrinkLayout.shouldInterceptDrag(true, false, 0f, 20f, slop, canScrollUp = false))
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(true, false, 0f, 20f, slop, canScrollUp = true))
        assertFalse(PullToShrinkLayout.shouldInterceptDrag(false, false, 0f, -20f, slop, canScrollUp = false))
    }
}
