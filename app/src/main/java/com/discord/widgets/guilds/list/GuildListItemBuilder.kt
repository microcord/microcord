package com.discord.widgets.guilds.list

import com.discord.api.channel.Channel
import com.discord.api.channel.getSortByNameAndType
import com.discord.api.channel.isStageVoiceChannel
import com.discord.api.guild.GuildFeature
import com.discord.api.notification.UnreadSetting
import com.discord.api.permission.Permission
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.guild.Guild
import com.discord.stores.Favorites
import com.discord.stores.StoreGuildsSorted
import com.discord.api.channel.isGuildVocalChannel
import com.discord.api.channel.isThread
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.channel.ChannelNotificationSettingsUtils
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.widgets.guilds.list.GuildsListStoreHooks.GuildStream
import com.discord.widgets.guilds.list.WidgetGuildsListViewModel.StoreState

/**
 * Turns one [StoreState] snapshot into the sidebar's flat row list.
 *
 * Split out of [WidgetGuildsListViewModel] because it is pure: the whole sidebar layout — ordering,
 * folder aggregation, which indicators light up — is decided here and can be asserted without a
 * store graph or a main looper behind it.
 */
internal object GuildListItemBuilder {

    /** Friends, divider, create, space — the rows that are always there, near enough. */
    private const val FIXED_ROW_ESTIMATE = 3

    /** DM notification settings are stored under the pseudo-guild id `0`. */
    private const val PRIVATE_CHANNELS_SETTINGS_ID = 0L

    /**
     * Assembles the whole sidebar, in order: Friends, Favorites, mentioned DMs, the pending-guilds folder,
     * lurked guilds, a divider, the user's own guilds and folders, the outage row, "+", the
     * student hub, the help row for new accounts, and a spacer sized to the tab bar.
     */
    fun buildItems(storeState: StoreState): List<GuildListItem> {
        val items = ArrayList<GuildListItem>(
            storeState.pendingGuilds.size + storeState.sortedGuilds.size + FIXED_ROW_ESTIMATE,
        )

        items.add(GuildListItem.FriendsItem(isSelected = storeState.selectedGuildId <= 0))
        createFavoritesItem(storeState)?.let(items::add)
        // Guild mention counts are the sum over the guild's channels, so they are computed once
        // here and shared by the folder aggregation and the guild rows.
        val mentionCountsByGuild = HashMap<Long, Int>()
        for (entry in storeState.sortedGuilds) {
            when (entry) {
                is StoreGuildsSorted.Entry.SingletonGuild ->
                    mentionCountsByGuild[entry.guild.id] =
                        sumMentionCountsForGuild(entry.guild.id, storeState.channelIds, storeState.mentionCounts)
                is StoreGuildsSorted.Entry.Folder -> for (guild in entry.guilds) {
                    mentionCountsByGuild[guild.id] =
                        sumMentionCountsForGuild(guild.id, storeState.channelIds, storeState.mentionCounts)
                }
            }
        }

        // Lurked guilds are previewed, not joined: they are pinned above the divider with the DMs
        // instead of taking part in the user's own ordering below it.
        val lurkerGuildItems = storeState.sortedGuilds
            .asSequence()
            .filterIsInstance<StoreGuildsSorted.Entry.SingletonGuild>()
            .filter { storeState.lurkingGuildIds.contains(it.guild.id) }
            .map { createGuildItem(it.guild, storeState, mentionCountsByGuild[it.guild.id] ?: 0) }

        val guildItems = ArrayList<GuildListItem>()
        storeState.sortedGuilds
            .asSequence()
            .filterNot {
                it is StoreGuildsSorted.Entry.SingletonGuild &&
                    storeState.lurkingGuildIds.contains(it.guild.id)
            }
            .forEach { entry ->
                when (entry) {
                    is StoreGuildsSorted.Entry.SingletonGuild -> guildItems.add(
                        createGuildItem(entry.guild, storeState, mentionCountsByGuild[entry.guild.id] ?: 0),
                    )
                    is StoreGuildsSorted.Entry.Folder ->
                        guildItems.addAll(createFolderItems(entry, storeState, mentionCountsByGuild))
                }
            }

        // Not gated on the folder being open: the folder only exists once the guilds behind the
        // applications are known, so waiting for it to be expanded would mean it never appears.
        if (storeState.guildJoinRequests.isNotEmpty()) {
            GuildsListStoreHooks.fetchPendingGuilds()
        }
        if (hasReviewablePendingGuilds(storeState)) {
            items.addAll(createPendingGuildsFolder(storeState, mentionCountsByGuild))
        }

        items.addAll(lurkerGuildItems)
        items.addAll(
            createDirectMessageItems(
                storeState.privateChannels,
                storeState.mentionCounts,
                storeState.guildSettings[PRIVATE_CHANNELS_SETTINGS_ID],
            ),
        )

        items.add(GuildListItem.DividerItem)
        items.addAll(guildItems)

        storeState.geoRestrictedGuilds.forEach { items.add(GuildListItem.GeoRestrictedItem(it)) }
        if (storeState.unavailableGuilds.isNotEmpty()) {
            items.add(GuildListItem.UnavailableItem(storeState.unavailableGuilds.size))
        }
        items.add(GuildListItem.CreateItem)
        items.add(GuildListItem.DiscoveryItem)
        if (storeState.isNewUser) {
            items.add(GuildListItem.DividerItem)
            items.add(GuildListItem.HelpItem)
        }
        items.add(GuildListItem.SpaceItem)

        return items
    }

    /**
     * The Favorites server, shown while it is enabled or open (RN `computeIsFavoritesGuildVisible`).
     * Its badge sums the favorites' mentions and its dot lights for any unread favorite that is not
     * muted where it lives (RN `useFavoriteGuildUnreads`).
     */
    private fun createFavoritesItem(storeState: StoreState): GuildListItem.FavoritesItem? {
        val favorites = storeState.favorites
        val isSelected = storeState.selectedGuildId == Favorites.GUILD_ID
        if (!favorites.guildEnabled && !isSelected) return null
        val channelIds = favorites.entries.values.filterNot { it.isCategory }.map { it.id }
        val isUnread = !favorites.muted && channelIds.any { channelId ->
            val guildId = storeState.channels[channelId]?.guildId ?: storeState.privateChannels[channelId]?.guildId
            channelId in storeState.unreadChannelIds &&
                storeState.guildSettings[guildId ?: PRIVATE_CHANNELS_SETTINGS_ID]?.getChannelOverride(channelId)?.isMuted != true
        }
        return GuildListItem.FavoritesItem(
            isSelected = isSelected,
            mentionCount = channelIds.sumOf { storeState.mentionCounts[it] ?: 0 },
            isUnread = isUnread,
        )
    }

    /**
     * The DMs that currently have a mention and are not individually muted, pinned ones first.
     *
     * The rail takes the DM list's own order and keeps only the head of it, so a viewer with more
     * unread DMs than fit still sees the ones they pinned.
     */
    private fun createDirectMessageItems(
        privateChannels: Map<Long, Channel>,
        mentionCounts: Map<Long, Int>,
        dmSettings: ModelNotificationSettings?,
    ): Sequence<GuildListItem.PrivateChannelItem> = privateChannels.values
        .asSequence()
        .filter { channel ->
            mentionCounts.containsKey(channel.id) &&
                dmSettings?.getChannelOverride(channel.id)?.isMuted != true
        }
        .sortedWith(
            compareBy<Channel> { dmSettings?.getChannelOverride(it.id)?.isFavorite != true }
                .thenByDescending { it.lastMessageId.takeIf { id -> id != 0L } ?: it.id },
        )
        .take(MAX_UNREAD_DIRECT_MESSAGES)
        .map { GuildListItem.PrivateChannelItem(it, mentionCounts[it.id] ?: 0) }

    private fun createGuildItem(
        guild: Guild,
        storeState: StoreState,
        numMentions: Int,
        folderId: Long? = null,
        isLastGuildInFolder: Boolean? = null,
        isPendingGuild: Boolean = false,
    ): GuildListItem.GuildItem {
        val guildId = guild.id
        val guildChannelIds = storeState.channelIds[guildId]
        val notificationSettings = storeState.guildSettings[guildId]
        val isUnread = if (notificationSettings?.isMuted == true) {
            false
        } else {
            storeState.unreadGuildIds.contains(guildId) && hasCountableUnread(guild, storeState)
        }
        val isConnectedToVoice = storeState.selectedVoiceChannelId > 0 &&
            guildChannelIds?.contains(storeState.selectedVoiceChannelId) == true
        val selectedVoiceChannel = storeState.channels[storeState.selectedVoiceChannelId]

        return GuildListItem.GuildItem(
            guild = guild,
            mentionCount = numMentions,
            isMentionLowImportance = numMentions > 0 && hasOnlyLowImportanceMentions(guildId, storeState),
            isLurkingGuild = storeState.lurkingGuildIds.contains(guildId),
            isUnread = isUnread,
            isSelected = guildId == storeState.selectedGuildId,
            folderId = folderId,
            isConnectedToVoice = isConnectedToVoice,
            hasOngoingApplicationStream = shouldDisplayVideoIconOnGuild(
                guildId,
                notificationSettings,
                storeState.applicationStreams,
                storeState.allChannelPermissions,
            ),
            isTargetedForFolderCreation = false,
            isLastGuildInFolder = isLastGuildInFolder,
            applicationStatus = storeState.guildJoinRequests[guildId]?.applicationStatus,
            isPendingGuild = isPendingGuild,
            hasActiveStageChannel = storeState.guildIdsWithActiveStageEvents.contains(guildId),
            isConnectedToStageChannel = isConnectedToVoice && selectedVoiceChannel?.isStageVoiceChannel() == true,
            hasActiveScheduledEvent = storeState.guildIdsWithActiveScheduledEvents.contains(guildId),
        )
    }

    /** The folder row, plus its guild rows when it is expanded. */
    private fun createFolderItems(
        folder: StoreGuildsSorted.Entry.Folder,
        storeState: StoreState,
        mentionCountsByGuild: Map<Long, Int>,
    ): List<GuildListItem> {
        val isOpen = storeState.openFolderIds.contains(folder.id)

        // An expanded folder shows nothing of its own: every badge and indicator belongs to a
        // child row that is already visible.
        var isAnyGuildSelected = false
        var isAnyGuildConnectedToVoice = false
        var isAnyGuildConnectedToStageChannel = false
        var isUnread = false
        var mentionCount = 0
        var isMentionLowImportance = true
        if (!isOpen) {
            for (guild in folder.guilds) {
                isAnyGuildSelected = isAnyGuildSelected || guild.id == storeState.selectedGuildId
                isAnyGuildConnectedToVoice = isAnyGuildConnectedToVoice ||
                    storeState.channelIds[guild.id]?.contains(storeState.selectedVoiceChannelId) == true
                isAnyGuildConnectedToStageChannel = isAnyGuildConnectedToStageChannel ||
                    storeState.channelIds[guild.id]?.contains(storeState.selectedVoiceChannelId) == true &&
                    storeState.channels[storeState.selectedVoiceChannelId]?.isStageVoiceChannel() == true
                isUnread = isUnread || (
                    storeState.unreadGuildIds.contains(guild.id) &&
                        storeState.guildSettings[guild.id]?.isMuted != true &&
                        hasCountableUnread(guild, storeState)
                    )
                mentionCount += mentionCountsByGuild[guild.id] ?: 0
                isMentionLowImportance =
                    isMentionLowImportance && hasOnlyLowImportanceMentions(guild.id, storeState)
            }
        }

        val folderItem = GuildListItem.FolderItem(
            folderId = folder.id,
            color = folder.color,
            name = folder.name,
            isOpen = isOpen,
            guilds = folder.guilds,
            isAnyGuildSelected = isAnyGuildSelected,
            isAnyGuildConnectedToVoice = isAnyGuildConnectedToVoice,
            isAnyGuildConnectedToStageChannel = isAnyGuildConnectedToStageChannel,
            mentionCount = mentionCount,
            isMentionLowImportance = mentionCount > 0 && isMentionLowImportance,
            isUnread = isUnread,
        )
        if (!isOpen) return listOf(folderItem)

        val lastIndex = folder.guilds.lastIndex
        return buildList {
            add(folderItem)
            folder.guilds.forEachIndexed { index, guild ->
                add(
                    createGuildItem(
                        guild = guild,
                        storeState = storeState,
                        numMentions = mentionCountsByGuild[guild.id] ?: 0,
                        folderId = folder.id,
                        isLastGuildInFolder = index == lastIndex,
                    ),
                )
            }
        }
    }

    /**
     * The synthetic folder holding guilds whose membership application is still under review.
     *
     * The reference decides whether to show it against a list that R8 proved empty, so in 126.21
     * this folder never renders. Here the decision is made against the pending guilds themselves,
     * which is the only reading under which the rest of the reference code — this method,
     * `isPendingGuild`, the drag guards, the verification gate — has any effect.
     */
    private fun hasReviewablePendingGuilds(storeState: StoreState): Boolean {
        if (storeState.guildJoinRequests.isEmpty()) return false
        val pendingGuildIds = storeState.pendingGuilds.mapTo(HashSet()) { it.id }
        return storeState.guildJoinRequests.keys.any { it in pendingGuildIds }
    }

    private fun createPendingGuildsFolder(
        storeState: StoreState,
        mentionCountsByGuild: Map<Long, Int>,
    ): List<GuildListItem> {
        val folderItem = GuildListItem.FolderItem(
            folderId = GuildListItem.ID_PENDING_GUILDS_FOLDER,
            color = null,
            name = null,
            isOpen = storeState.openFolderIds.contains(GuildListItem.ID_PENDING_GUILDS_FOLDER),
            guilds = storeState.pendingGuilds,
            isAnyGuildSelected = false,
            isAnyGuildConnectedToVoice = false,
            isAnyGuildConnectedToStageChannel = false,
            mentionCount = 0,
            isMentionLowImportance = false,
            isUnread = false,
        )
        if (!folderItem.isOpen) return listOf(folderItem)

        val lastIndex = storeState.pendingGuilds.lastIndex
        return buildList {
            add(folderItem)
            storeState.pendingGuilds.forEachIndexed { index, guild ->
                add(
                    createGuildItem(
                        guild = guild,
                        storeState = storeState,
                        numMentions = mentionCountsByGuild[guild.id] ?: 0,
                        folderId = folderItem.folderId,
                        isLastGuildInFolder = index == lastIndex,
                        isPendingGuild = true,
                    ),
                )
            }
        }
    }

    /**
     * Whether an unread channel of [guild] counts towards its dot: a mention always does, an
     * ordinary message only in a channel that tracks every message. Without `useNewNotifications`
     * everything resolves to [UnreadSetting.ALL_MESSAGES], leaving this a no-op.
     */
    private fun hasCountableUnread(guild: Guild, storeState: StoreState): Boolean {
        val guildChannelIds = storeState.channelIds[guild.id] ?: return false
        val settings = storeState.guildSettings[guild.id]
        // Opt-in only applies to community guilds, as in the channel list.
        val optInEnabled = settings?.isOptInChannelsEnabled == true && GuildFeature.COMMUNITY in guild.features
        val hideSuggested = FeatureFlags.hideSuggestedChannelsEnabled()
        return guildChannelIds.any { channelId ->
            if (channelId !in storeState.unreadChannelIds) return@any false
            val channel = storeState.channels[channelId] ?: return@any false
            val mentions = storeState.mentionCounts[channelId] ?: 0
            // A voice channel's text only counts when it pings you.
            if (channel.isGuildVocalChannel() && mentions == 0) return@any false
            // A resource channel is a pinned link, never unread.
            if ((channel.flags ?: 0L) and RESOURCE_CHANNEL_FLAG != 0L) return@any false
            // A thread always resolves to ALL_MESSAGES, so without this every unjoined thread would
            // light the dot regardless of what its parent's unread setting says.
            if (channel.isThread() && channelId !in storeState.joinedThreadIds) return@any false
            // Mute wins over a mention here, unlike the badge: silencing a channel or its category
            // is meant to take it off the server's dot even when it pings.
            if (ChannelNotificationSettingsUtils.isGuildCategoryOrChannelMuted(channel, settings)) {
                return@any false
            }
            // Under opt-in a stale channel stops counting: the list is meant to be what the
            // viewer chose, and week-old traffic in everything else would keep the dot lit.
            if (optInEnabled && isDecayed(channel)) return@any false
            // Nor does a channel the viewer never opted into, unless it pings them or they read it
            // lately; the list hides the rest, so they would light a dot nobody can trace (RN `canBeUnread`).
            // Hide Suggested Channels drops the "read lately" exception from the list, so here too.
            if (optInEnabled && mentions == 0 && !channel.isThread() && !isOptedIn(channel, settings) &&
                (hideSuggested || channelId !in storeState.recentlyReadChannelIds)
            ) return@any false
            // Only a computed permission can rule a channel out; an absent one means permissions
            // have not been calculated yet, and a missing dot is worse than a late one.
            val computed = storeState.allChannelPermissions[channelId]
            if (computed != null && !PermissionUtils.hasAccess(channel, computed)) return@any false
            mentions > 0 || ChannelNotificationSettingsUtils.resolveUnreadSetting(
                channel,
                settings,
                guild.defaultMessageNotifications,
                storeState.accountNotificationSettings.useNewNotifications,
            ) == UnreadSetting.ALL_MESSAGES
        }
    }

    /** `ChannelFlags.IS_GUILD_RESOURCE_CHANNEL`. */
    private const val RESOURCE_CHANNEL_FLAG = 1L shl 7

    /** Matches the reference's seven-day `decayedReadStateCutoff`. */
    /** A category the viewer opted into carries its channels with it. */
    private fun isOptedIn(channel: Channel, settings: ModelNotificationSettings?): Boolean =
        settings?.getChannelOverride(channel.id)?.isOptedIn == true ||
            channel.parentId != 0L && settings?.getChannelOverride(channel.parentId)?.isOptedIn == true

    private fun isDecayed(channel: Channel?): Boolean {
        val lastMessageId = channel?.lastMessageId ?: return false
        if (lastMessageId == 0L) return false
        return SnowflakeUtils.toTimestamp(lastMessageId) < System.currentTimeMillis() - DECAY_CUTOFF_MS
    }

    private fun hasOnlyLowImportanceMentions(guildId: Long, storeState: StoreState): Boolean =
        storeState.channelIds[guildId].orEmpty().none { channelId ->
            (storeState.mentionCounts[channelId] ?: 0) > 0 &&
                channelId !in storeState.lowImportanceMentionChannels
        }

    private fun sumMentionCountsForGuild(
        guildId: Long,
        guildChannels: Map<Long, Collection<Long>>,
        mentionCounts: Map<Long, Int>,
    ): Int = guildChannels[guildId]?.sumOf { mentionCounts[it] ?: 0 } ?: 0

    /** True when someone is going live in a channel of this guild that the user can see. */
    private fun shouldDisplayVideoIconOnGuild(
        guildId: Long,
        guildNotificationSettings: ModelNotificationSettings?,
        streams: List<GuildStream>,
        permissions: Map<Long, Long>,
    ): Boolean {
        if (streams.isEmpty()) return false
        if (guildNotificationSettings?.isMuted == true) return false
        return streams.any {
            it.guildId == guildId && PermissionUtils.can(Permission.VIEW_CHANNEL, permissions[it.channelId])
        }
    }
}

private const val DECAY_CUTOFF_MS = 7L * 24 * 60 * 60 * 1000

private const val MAX_UNREAD_DIRECT_MESSAGES = 20
