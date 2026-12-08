package com.discord.api.commands

/**
 * Manticord: newer than 126.21. One overwrite of who may use an application's commands in a guild.
 * [id] is a role, user or channel id; @everyone is the guild id and "All Channels" the guild id - 1.
 */
data class ApplicationCommandPermission(
    val id: Long,
    val type: Int,
    val permission: Boolean,
) {
    companion object {
        const val TYPE_ROLE = 1
        const val TYPE_USER = 2
        const val TYPE_CHANNEL = 3
    }
}

/**
 * The overwrites of one command, or of the whole application when [id] is the application id
 * (`GET`/`PUT applications/{appId}/guilds/{guildId}/commands/{commandId}/permissions`).
 */
data class GuildApplicationCommandPermissions(
    val id: Long,
    val applicationId: Long,
    val guildId: Long,
    val permissions: List<ApplicationCommandPermission>? = null,
)

/** `GET guilds/{guildId}/application-commands/{applicationId}`: the app's commands and their overwrites. */
data class GuildApplicationCommandsForApplication(
    val applicationCommands: List<ApplicationCommandIndexCommand>? = null,
    val permissions: List<GuildApplicationCommandPermissions>? = null,
)
