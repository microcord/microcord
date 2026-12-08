package com.discord.widgets.servers

import org.junit.Assert.assertEquals
import org.junit.Test

class StickerSettingsUtilsTest {
    @Test
    fun levelsAddTheirOwnBlocksOfSlots() {
        assertEquals(listOf(5, 10, 15, 30), StickerSettingsUtils.TIERS.map(StickerSettingsUtils::incrementalCount))
        assertEquals(listOf(5, 15, 30, 60), StickerSettingsUtils.TIERS.map(StickerSettingsUtils::totalCount))
        assertEquals(listOf(0, 2, 7, 14), StickerSettingsUtils.TIERS.map(StickerSettingsUtils::boostsRequired))
    }

    @Test
    fun moreStickersCountsAsLevelThreeWithTheOverrideCap() {
        assertEquals(3, StickerSettingsUtils.guildTier(premiumTier = 1, hasMoreStickers = true))
        assertEquals(120, StickerSettingsUtils.maxSlots(3, hasMoreStickers = true))
        assertEquals(15, StickerSettingsUtils.maxSlots(1, hasMoreStickers = false))
    }

    @Test
    fun stickersFillTheLevelsOldestFirst() {
        val stickers = (1..8).toList()
        assertEquals(listOf(1, 2, 3, 4, 5), StickerSettingsUtils.stickersInTier(stickers, 0))
        assertEquals(listOf(6, 7, 8), StickerSettingsUtils.stickersInTier(stickers, 1))
        assertEquals(emptyList<Int>(), StickerSettingsUtils.stickersInTier(stickers, 2))
        assertEquals(listOf(0, 7, 15, 30), StickerSettingsUtils.TIERS.map { StickerSettingsUtils.availableInTier(8, it) })
    }
}
