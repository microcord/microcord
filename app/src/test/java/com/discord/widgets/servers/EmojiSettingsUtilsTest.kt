package com.discord.widgets.servers

import com.discord.utilities.premium.PremiumUtils
import org.junit.Assert.assertEquals
import org.junit.Test

class EmojiSettingsUtilsTest {
    @Test
    fun namesAreStrippedCutAndPaddedLikeReactNative() {
        assertEquals("partyparrot", EmojiSettingsUtils.sanitizeName("party-parrot!"))
        assertEquals("a_", EmojiSettingsUtils.sanitizeName("á a"))
        assertEquals("__", EmojiSettingsUtils.sanitizeName("🎉"))
        assertEquals("x".repeat(32), EmojiSettingsUtils.sanitizeName("x".repeat(40)))
    }

    @Test
    fun eachPoolCountsOnlyItsOwnEmojiAndNeverGoesNegative() {
        val max = PremiumUtils.getGuildEmojiMaxCount(guildPremiumTier = 0, hasMoreEmoji = false)
        assertEquals(50, max)
        assertEquals(47, EmojiSettingsUtils.availableSlots(max, used = 3))
        assertEquals(0, EmojiSettingsUtils.availableSlots(max, used = 60))
    }

    @Test
    fun slotsGrowWithBoostLevel() {
        assertEquals(listOf(50, 100, 150, 250), (0..3).map { PremiumUtils.getGuildEmojiMaxCount(it, false) })
        assertEquals(200, PremiumUtils.getGuildEmojiMaxCount(1, hasMoreEmoji = true))
        assertEquals(listOf(5, 15, 30, 60), (0..3).map { PremiumUtils.getGuildStickerMaxCount(it, false) })
    }
}
