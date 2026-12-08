package com.discord.widgets.servers

import com.discord.api.guild.GuildFeature
import com.discord.models.guild.Guild

/**
 * Manticord: React Native's sticker slots (`GuildPremiumUtils`, `IncrementalStickerCountsByTier`).
 * Each boost level adds its own block of slots, and stickers fill the blocks oldest first.
 */
object StickerSettingsUtils {
    /** RN `MAX_STICKER_FILE_SIZE` (512 KiB). */
    const val MAX_FILE_SIZE = 512L * 1024

    const val TIER_NONE = 0
    const val TIER_3 = 3
    val TIERS = TIER_NONE..TIER_3

    /** Slots each level adds. */
    private val INCREMENTAL = intArrayOf(5, 10, 15, 30)

    /** RN `AppliedGuildBoostsRequiredForBoostedGuildTier`. */
    private val BOOSTS_REQUIRED = intArrayOf(0, 2, 7, 14)

    /** RN `PremiumGuildOverrides.MAX_STICKER_SLOTS`, for `MORE_STICKERS` guilds. */
    private const val MORE_STICKERS_MAX = 120

    fun incrementalCount(tier: Int): Int = INCREMENTAL[tier]

    /** Slots up to and including [tier]. */
    fun totalCount(tier: Int): Int = INCREMENTAL.take(tier + 1).sum()

    fun boostsRequired(tier: Int): Int = BOOSTS_REQUIRED[tier]

    /** RN treats a `MORE_STICKERS` guild as level 3. */
    fun guildTier(premiumTier: Int, hasMoreStickers: Boolean): Int =
        if (hasMoreStickers) TIER_3 else premiumTier.coerceIn(TIERS)

    fun guildTier(guild: Guild): Int = guildTier(guild.premiumTier, guild.hasFeature(GuildFeature.MORE_STICKERS))

    /** Slots the guild has in all, which gates the Create button. */
    fun maxSlots(guildTier: Int, hasMoreStickers: Boolean): Int =
        if (hasMoreStickers && guildTier == TIER_3) MORE_STICKERS_MAX else totalCount(guildTier)

    /** The stickers that sit in [tier]'s block, oldest first. */
    fun <T> stickersInTier(stickers: List<T>, tier: Int): List<T> {
        val from = if (tier == TIER_NONE) 0 else totalCount(tier - 1)
        return stickers.drop(from).take(incrementalCount(tier))
    }

    /** RN `getAvailableStickerSlotCount`. */
    fun availableInTier(stickerCount: Int, tier: Int): Int {
        val from = if (tier == TIER_NONE) 0 else totalCount(tier - 1)
        val inTier = (stickerCount - from).coerceIn(0, incrementalCount(tier))
        return incrementalCount(tier) - inTier
    }
}
