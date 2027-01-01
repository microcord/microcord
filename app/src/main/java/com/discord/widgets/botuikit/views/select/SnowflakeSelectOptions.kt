package com.discord.widgets.botuikit.views.select

import com.discord.api.botuikit.SelectItem
import com.discord.api.channel.Channel
import com.discord.api.channel.getDisplayName
import com.discord.api.permission.Permission
import com.discord.stores.StoreStream
import com.discord.utilities.user.UserUtils.displayName
import com.discord.utilities.permissions.PermissionUtils

/** Choices for user, role and channel selects, which declare none: they are whatever the guild holds. */
object SnowflakeSelectOptions {

    fun roles(guildId: Long): List<SelectItem> =
        StoreStream.getGuilds().getRoles()[guildId].orEmpty().values
            .sortedByDescending { it.position }
            .map { option(it.name, it.id) }

    fun channels(guildId: Long, filter: (Channel) -> Boolean): List<SelectItem> {
        val permissions = StoreStream.getPermissions().getPermissionsByChannel()
        return StoreStream.getChannels().getChannelsForGuild(guildId).values
            .filter { PermissionUtils.can(Permission.VIEW_CHANNEL, permissions[it.id]) && filter(it) }
            .sortedBy { it.position }
            .map { option(it.getDisplayName(), it.id) }
    }

    fun members(guildId: Long): List<SelectItem> {
        val users = StoreStream.getUsers().getUsers()
        return StoreStream.getGuilds().getMembers()[guildId].orEmpty().values
            .mapNotNull { member ->
                val user = users[member.userId] ?: return@mapNotNull null
                option(member.identityNick() ?: user.displayName, member.userId)
            }
            .sortedBy { it.label }
    }

    fun users(userIds: Collection<Long>): List<SelectItem> =
        StoreStream.getUsers().getUsers().let { users -> userIds.mapNotNull(users::get) }
            .map { option(it.displayName, it.id) }

    private fun option(label: String, id: Long) =
        SelectItem(label = label, value = id.toString(), emoji = null, description = null, default = false)
}
