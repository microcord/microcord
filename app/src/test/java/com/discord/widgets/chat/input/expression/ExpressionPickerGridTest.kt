package com.discord.widgets.chat.input.expression

import org.junit.Assert.assertEquals
import org.junit.Test

class ExpressionPickerGridTest {
    @Test
    fun memberListToggleReflowsEmojiAndStickerTiles() {
        val paneWidths = listOf(288, 568, 288)
        assertEquals(listOf(6, 12, 6), paneWidths.map { pickerColumnCount(it, 44, 0, Int.MAX_VALUE) })
        assertEquals(listOf(3, 5, 3), paneWidths.map { pickerColumnCount(it, 96, 0, Int.MAX_VALUE) })
        assertEquals(2, pickerColumnCount(287, 96, 0, Int.MAX_VALUE))
        assertEquals(1, pickerColumnCount(30, 44, 0, Int.MAX_VALUE))
    }

    @Test
    fun anotherGifColumnNeedsRoomForBothTheTileAndItsGap() {
        assertEquals(1, pickerColumnCount(335, 164, 8, Int.MAX_VALUE))
        assertEquals(2, pickerColumnCount(336, 164, 8, Int.MAX_VALUE))
        assertEquals(3, pickerColumnCount(508, 164, 8, Int.MAX_VALUE))
        assertEquals(2, pickerColumnCount(508, 164, 8, 2))
    }
}
