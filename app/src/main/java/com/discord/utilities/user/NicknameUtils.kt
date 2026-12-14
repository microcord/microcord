package com.discord.utilities.user

import com.discord.api.channel.isPrivate
import com.discord.models.user.User
import com.discord.stores.StoreStream
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.api.user.User as ApiUser

/**
 * Resolves the name to show for a user in a given context, matching React Native:
 *
 * - Guild context: guild nickname, then account display name (`global_name`), then username.
 *   Friend nicknames never apply inside a guild, even when the member has no guild nickname.
 * - Private channel (DM or GROUP_DM): friend nickname, then account display name, then username.
 * - Guildless/global surfaces: friend nickname, then account display name, then username.
 *
 * "Disable Server Profiles" strips the guild nickname through `GuildMember.identityNick()`; friend
 * nicknames are not server profiles and stay visible in private and guildless contexts.
 *
 * Callers that already hold the relevant nickname or an observed nickname map should use
 * [UserUtils.getDisplayName] directly; this is for the ones that only have ids.
 */
object NicknameUtils {

    fun getNickname(guildId: Long?, channelId: Long?, userId: Long): String? {
        // A private channel's `guildId` is 0, not null. Treating that as a guild skipped the
        // friend-nickname branch for every caller that passes `channel.guildId` straight through.
        if (guildId != null && guildId != 0L) return StoreStream.getGuilds().getMember(guildId, userId)?.identityNick()
        if (channelId != null) {
            val channel = StoreStream.getChannels().getChannel(channelId) ?: return null
            if (channel.isPrivate()) return StoreStream.getUserRelationships().getNickname(userId)
        }
        return null
    }

    fun getNickname(guildId: Long?, channelId: Long?, user: User?): String? =
        user?.let { getNickname(guildId, channelId, it.id) }

    /** The nickname for this context, else the account display name, else the username. */
    fun getName(guildId: Long?, channelId: Long?, user: User?): String =
        user?.getDisplayName(getNickname(guildId, channelId, user)).orEmpty()

    fun getName(guildId: Long?, channelId: Long?, user: ApiUser?): String =
        user?.getDisplayName(getNickname(guildId, channelId, user.id)).orEmpty()

    /**
     * The friend nickname alone, for a row that belongs to no guild and no channel — a friends or
     * blocked list, an invite picker, a search result.
     *
     * [getNickname] needs a private channel to key off, which those surfaces do not have; the
     * reference gates them on there being no guild instead.
     */
    fun getFriendNickname(userId: Long): String? =
        StoreStream.getUserRelationships().getNickname(userId)

    /** The friend nickname if one is set, else the account display name. */
    fun getFriendName(user: User?): String =
        user?.getDisplayName(getFriendNickname(user.id)).orEmpty()
}
