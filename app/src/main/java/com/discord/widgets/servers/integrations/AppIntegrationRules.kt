package com.discord.widgets.servers.integrations

import com.discord.api.commands.ApplicationCommandIndexCommand
import com.discord.api.commands.ApplicationCommandPermission
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_CHANNEL
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_ROLE
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_USER
import com.discord.restapi.RestAPIParams

/**
 * The app integration page's command permission rules, after the desktop client's
 * `IntegrationPermissionStore`, `useApplicationPermissions` and its lockout check.
 */
internal object AppIntegrationRules {
    /** The server's cap on one command's (or the app's) overwrites. */
    const val MAX_OVERWRITES = 100

    /** `ApplicationIntegrationType.GUILD_INSTALL` and `InteractionContextType.GUILD`. */
    private const val GUILD_INSTALL = 0
    private const val CONTEXT_GUILD = 0

    fun allChannelsId(guildId: Long) = guildId - 1

    fun isDefault(guildId: Long, permission: ApplicationCommandPermission) =
        (permission.type == TYPE_ROLE && permission.id == guildId) ||
            (permission.type == TYPE_CHANNEL && permission.id == allChannelsId(guildId))

    /** The stored app-wide overwrites plus the implicit allow of @everyone and All Channels. */
    fun withDefaults(guildId: Long, stored: List<ApplicationCommandPermission>): List<ApplicationCommandPermission> {
        val result = stored.toMutableList()
        if (stored.none { it.type == TYPE_ROLE && it.id == guildId }) {
            result += ApplicationCommandPermission(guildId, TYPE_ROLE, true)
        }
        if (stored.none { it.type == TYPE_CHANNEL && it.id == allChannelsId(guildId) }) {
            result += ApplicationCommandPermission(allChannelsId(guildId), TYPE_CHANNEL, true)
        }
        return result
    }

    /** The `PUT` body: every overwrite except an implicit default that is still an allow. */
    fun toRequest(guildId: Long, permissions: List<ApplicationCommandPermission>): RestAPIParams.ApplicationCommandPermissions =
        RestAPIParams.ApplicationCommandPermissions(
            permissions.filterNot { it.permission && isDefault(guildId, it) }
                .map { RestAPIParams.ApplicationCommandPermissions.Permission(it.id.toString(), it.type, it.permission) },
        )

    /**
     * Whether the current user may still use the app's commands under [permissions]: the owner and
     * administrators always may; otherwise a user overwrite decides, then any of their roles (one
     * allow is enough), then @everyone, and no overwrite at all allows.
     */
    fun canUseCommands(
        guildId: Long,
        ownerOrAdmin: Boolean,
        meId: Long,
        myRoleIds: Collection<Long>,
        permissions: List<ApplicationCommandPermission>,
    ): Boolean {
        if (ownerOrAdmin) return true
        permissions.firstOrNull { it.type == TYPE_USER && it.id == meId }?.let { return it.permission }
        val roles = permissions.filter { it.type == TYPE_ROLE && it.id in myRoleIds }
        if (roles.isNotEmpty()) return roles.any { it.permission }
        return permissions.firstOrNull { it.type == TYPE_ROLE && it.id == guildId }?.permission ?: true
    }

    fun set(
        permissions: List<ApplicationCommandPermission>,
        target: ApplicationCommandPermission,
        allow: Boolean,
    ): List<ApplicationCommandPermission> =
        permissions.map { if (it.type == target.type && it.id == target.id) it.copy(permission = allow) else it }

    fun remove(
        permissions: List<ApplicationCommandPermission>,
        target: ApplicationCommandPermission,
    ): List<ApplicationCommandPermission> = permissions.filterNot { it.type == target.type && it.id == target.id }

    /** New targets join as allows; ones already present are left alone. */
    fun add(
        permissions: List<ApplicationCommandPermission>,
        targets: List<Pair<Int, Long>>,
    ): List<ApplicationCommandPermission> =
        permissions + targets.filter { (type, id) -> permissions.none { it.type == type && it.id == id } }
            .map { (type, id) -> ApplicationCommandPermission(id, type, true) }

    /** One overwrite as the page shows it. */
    data class Target(
        val permission: ApplicationCommandPermission,
        val name: String,
        val canWrite: Boolean,
        /** A role's position; 0 for other kinds. */
        val position: Int = 0,
    )

    /**
     * Desktop's order: roles, then users, then channels. @everyone and All Channels lead their
     * groups; roles run highest first; users and channels put the locked ones first, then by name
     * or id.
     */
    fun sortTargets(guildId: Long, targets: List<Target>): List<Target> = targets.sortedWith(
        compareBy<Target> { it.permission.type }
            .thenBy { !isDefault(guildId, it.permission) }
            .thenByDescending { if (it.permission.type == TYPE_ROLE) it.position else 0 }
            .thenBy { if (it.permission.type == TYPE_ROLE) 0 else if (it.canWrite) 1 else 0 }
            .thenBy { if (it.permission.type == TYPE_USER) it.name.lowercase() else "" }
            .thenBy { it.permission.id },
    )

    /**
     * The commands the page lists: those installable to and usable in a guild, context-menu
     * commands ahead of slash commands, then by name.
     */
    fun visibleCommands(applicationId: Long, commands: List<ApplicationCommandIndexCommand>): List<ApplicationCommandIndexCommand> {
        val chatPlusOne = ApplicationCommandIndexCommand.TYPE_CHAT_INPUT + 1
        return commands
            .filter { it.applicationId == applicationId }
            .filter { it.integrationTypes?.contains(GUILD_INSTALL) ?: true }
            .filter { it.contexts?.contains(CONTEXT_GUILD) ?: true }
            .sortedWith(compareByDescending<ApplicationCommandIndexCommand> { minOf(it.type, chatPlusOne) }.thenBy { it.name })
    }

    /** How many of the role editor's permissions [permissions] grants; Administrator grants them all. */
    fun grantedCount(permissions: Long, flags: List<Long>, administrator: Long): Int =
        if (permissions and administrator != 0L) flags.size else flags.count { permissions and it == it }
}
