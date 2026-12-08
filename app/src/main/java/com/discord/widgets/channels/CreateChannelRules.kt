package com.discord.widgets.channels

import androidx.annotation.StringRes
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.restapi.RestAPIParams

/**
 * React Native's channel creation rules (`CreateChannelModal`, `ChannelUtils`,
 * `ChannelPermissionsUtils`, `sanitizeGuildTextChannelName`), kept free of Android so they can be
 * unit tested.
 */
internal object CreateChannelRules {
    /** RN `CREATEABLE_NON_VOCAL_CHANNEL_NAME_TYPES`: names typed for these are sanitized as you type. */
    private val SANITIZED_NAME_TYPES = setOf(
        Channel.GUILD_ANNOUNCEMENT,
        Channel.GUILD_TEXT,
        Channel.GUILD_FORUM,
        Channel.GUILD_MEDIA,
        Channel.ANNOUNCEMENT_THREAD,
    )

    private val WHITESPACE_RUNS = Regex("[\\s\\-~]+")
    private val LEADING_DASHES = Regex("^-+")

    // Braces are escaped for Android's ICU engine, which rejects a bare `}`.
    private val PUNCTUATION = Regex("[\\\\'!\"#$%&()*+,./:;<=>?@\\[\\]^`\\{|\\}~]")

    /** RN `sanitizeGuildTextChannelName`. */
    fun sanitizeName(name: String): String = name
        .replace(WHITESPACE_RUNS, "-")
        .replace(LEADING_DASHES, "")
        .replace(PUNCTUATION, "")
        .lowercase()

    fun normalizeName(name: String, type: Int): String =
        if (type in SANITIZED_NAME_TYPES) sanitizeName(name) else name

    /** RN `useGuildEligibleForMediaChannels`, without the employee-only feature 126.21 never parsed. */
    fun isMediaEligible(features: Set<GuildFeature>): Boolean =
        (GuildFeature.CREATOR_MONETIZABLE in features || GuildFeature.CREATOR_MONETIZABLE_PROVISIONAL in features) &&
            GuildFeature.COMMUNITY in features

    /** RN `useCanCreateStageChannelByGuild`: a community server, and its owner or `CREATE_STAGE_CHANNEL_PERMISSIONS`. */
    fun canCreateStage(features: Set<GuildFeature>, isOwner: Boolean, guildPermissions: Long?): Boolean =
        GuildFeature.COMMUNITY in features &&
            (isOwner || hasAll(guildPermissions, Permission.MANAGE_CHANNELS or Permission.MANAGE_ROLES))

    /** The channel type rows in RN's order. Stage cannot be private, so it disappears while the switch is on. */
    fun channelTypes(
        features: Set<GuildFeature>,
        canCreateStage: Boolean,
        isPrivate: Boolean,
        announcementAllowed: Boolean = true,
    ): List<Int> = buildList {
        add(Channel.GUILD_TEXT)
        add(Channel.GUILD_VOICE)
        add(Channel.GUILD_FORUM)
        if (isMediaEligible(features)) add(Channel.GUILD_MEDIA)
        if (GuildFeature.COMMUNITY in features && announcementAllowed) add(Channel.GUILD_ANNOUNCEMENT)
        if (canCreateStage && !isPrivate) add(Channel.GUILD_STAGE_VOICE)
    }

    /** RN `canCreatePrivateChannel`, from the guild-level View Channels and Connect permissions. */
    fun canCreatePrivate(type: Int, canView: Boolean, canConnect: Boolean): Boolean = when (type) {
        Channel.GUILD_TEXT, Channel.GUILD_ANNOUNCEMENT -> canView
        Channel.GUILD_VOICE, Channel.GUILD_STAGE_VOICE, Channel.CATEGORY -> canView && canConnect
        else -> true
    }

    /** RN `getPrivateChannelHintText`. */
    @StringRes
    fun privateHint(type: Int): Int? = when (type) {
        Channel.GUILD_TEXT, Channel.GUILD_ANNOUNCEMENT -> R.string.private_text_channel_creation_permission_missing_hint
        Channel.GUILD_VOICE -> R.string.private_voice_channel_creation_permission_missing_hint
        Channel.CATEGORY -> R.string.private_category_creation_permission_missing_hint
        else -> null
    }

    /** What a private channel of [type] withholds from @everyone and grants to the picked roles and members. */
    private fun accessPermissions(type: Int): Long = when (type) {
        Channel.GUILD_VOICE, Channel.GUILD_STAGE_VOICE, Channel.CATEGORY -> Permission.VIEW_CHANNEL or Permission.CONNECT
        else -> Permission.VIEW_CHANNEL
    }

    /**
     * RN `permissionOverwritesForRoles(guildId, type, [], true)` plus one allow per picked role and
     * member; [selfId] keeps a creator who is neither owner nor administrator able to see it.
     * A public channel sends an empty list, as RN does.
     */
    fun permissionOverwrites(
        guildId: Long,
        type: Int,
        isPrivate: Boolean,
        roleIds: Collection<Long>,
        memberIds: Collection<Long>,
        selfId: Long?,
    ): List<RestAPIParams.ChannelPermissionOverwrites> {
        if (!isPrivate) return emptyList()
        val access = accessPermissions(type)
        val everyoneDeny = if (type == Channel.GUILD_STAGE_VOICE) Permission.VIEW_CHANNEL else access
        return buildList {
            add(RestAPIParams.ChannelPermissionOverwrites.createForRole(guildId, 0L, everyoneDeny))
            roleIds.filter { it != guildId }.forEach {
                add(RestAPIParams.ChannelPermissionOverwrites.createForRole(it, access, 0L))
            }
            memberIds.forEach { add(RestAPIParams.ChannelPermissionOverwrites.createForMember(it, access, 0L)) }
            if (selfId != null && selfId !in memberIds) {
                add(RestAPIParams.ChannelPermissionOverwrites.createForMember(selfId, access, 0L))
            }
        }
    }

    /** RN `onChannelCreated`: only text-like channels are opened once created. */
    fun opensAfterCreate(type: Int): Boolean = type in SANITIZED_NAME_TYPES

    private fun hasAll(permissions: Long?, bits: Long) = ((permissions ?: 0L) and bits) == bits
}
