package com.discord.widgets.chat.input.attachments

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoEditorCropTest {
    @Test fun cropUsesSourcePixelsAndKeepsTheFarEdge() {
        assertEquals(0 until 4032, cropPixelRange(4032, 0f, 1f))
        assertEquals(1008 until 3024, cropPixelRange(4032, 0.25f, 0.75f))
        assertEquals(99..99, cropPixelRange(100, 0.999f, 1f))
    }

    @Test fun cropStaysNonemptyAndInsideTheBitmap() {
        assertEquals(0..0, cropPixelRange(1, 0.3f, 0.4f))
        assertEquals(0..9, cropPixelRange(10, -0.01f, 1.01f))
        assertEquals(9..9, cropPixelRange(10, 1f, 1f))
    }
}
