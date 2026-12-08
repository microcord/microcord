package com.discord.widgets.channels.list

import com.discord.api.channel.Channel
import com.discord.api.channel.getDMRecipient
import com.discord.api.channel.isGuildVocalChannel
import com.discord.api.channel.isPrivate
import com.discord.api.channel.isThread
import com.discord.api.guild.GuildMaxVideoChannelUsers
import com.discord.api.permission.Permission
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.guild.Guild
import com.discord.models.presence.Presence
import com.discord.stores.Favorites
import com.discord.stores.StoreStream
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rx.leadingEdgeThrottle
import com.discord.widgets.channels.list.items.ChannelListBottomNavSpaceItem
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemCategory
import com.discord.widgets.channels.list.items.ChannelListItemPrivate
import com.discord.widgets.channels.list.items.ChannelListItemTextChannel
import com.discord.widgets.channels.list.items.ChannelListItemThread
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceUser
import java.util.concurrent.TimeUnit
import rx.Observable

/**
 * The channel list of the Favorites server, after RN `FavoritesGuildChannelList.computeFavoritesState`:
 * uncategorised favorites first, then each favorites category in its stored order. Rows are the
 * real channels under their favorites nickname; DMs keep their own name.
 */
internal object FavoritesChannelList {

    /**
     * The header record; RN `FAVORITES_GUILD_RECORD` is likewise a guild carrying only an id. The
     * sidebar titles it from resources, since this model is built without a context.
     */
    private val GUILD = Guild(id = Favorites.GUILD_ID)

    fun observe(): Observable<WidgetChannelListModel> = Observable.combineLatest(
        Favorites.observe(),
        StoreStream.getChannels().observeAllChannels(),
        StoreStream.getChannelsSelected().observeId(),
        Observable.combineLatest(ChannelListSources.selectedVoiceChannelId(), voiceUsers(), ::Pair),
        StoreStream.getMentions().observeMentionCounts(),
        StoreStream.getReadStates().getUnreadChannelIds(),
        StoreStream.getUserGuildSettings().observeGuildSettings(),
        StoreStream.getPermissions().observePermissionsForAllChannels(),
        StoreStream.getPresences().observeAllPresences(),
    ) { favorites, channels, selectedChannelId, (selectedVoiceChannelId, voiceUsers), mentionCounts, unreadIds,
        settings, permissions, presences ->
        WidgetChannelListModel(
            selectedGuild = GUILD,
            items = build(
                favorites, channels, selectedChannelId, selectedVoiceChannelId, mentionCounts, unreadIds,
                settings, permissions, presences, voiceUsers,
            ) + ChannelListBottomNavSpaceItem(Favorites.GUILD_ID),
            isGuildSelected = true,
        )
    }.leadingEdgeThrottle(100L, TimeUnit.MILLISECONDS)

    /**
     * Who is connected to each favorited voice channel. Voice states are tracked per guild, so
     * this follows every guild that owns a favorited voice channel.
     */
    private fun voiceUsers(): Observable<Map<Long, List<ChannelListItemVoiceUser>>> = Observable
        .combineLatest(Favorites.observe(), StoreStream.getChannels().observeAllChannels()) { favorites, channels ->
            favorites.entries.keys.mapNotNullTo(HashSet()) { id -> channels[id]?.takeIf { it.isGuildVocalChannel() }?.guildId }
        }
        .distinctUntilChanged()
        .switchMap { guildIds ->
            if (guildIds.isEmpty()) {
                Observable.just(emptyMap())
            } else {
                Observable.combineLatest(guildIds.map(ChannelListSources.voiceUsers)) { perGuild ->
                    HashMap<Long, List<ChannelListItemVoiceUser>>().apply {
                        @Suppress("UNCHECKED_CAST")
                        perGuild.forEach { putAll(it as Map<Long, List<ChannelListItemVoiceUser>>) }
                    }
                }
            }
        }

    @Suppress("LongParameterList")
    fun build(
        favorites: Favorites.State,
        channels: Map<Long, Channel>,
        selectedChannelId: Long,
        selectedVoiceChannelId: Long,
        mentionCounts: Map<Long, Int>,
        unreadChannelIds: Set<Long>,
        guildSettings: Map<Long, ModelNotificationSettings>,
        permissions: Map<Long, Long>,
        presences: Map<Long, Presence>,
        voiceUsers: Map<Long, List<ChannelListItemVoiceUser>> = emptyMap(),
    ): List<ChannelListItem> {
        fun rows(section: List<Pair<Favorites.Entry, Channel>>, collapsed: Boolean): List<ChannelListItem> = section
            .filter { (_, channel) -> channel.isPrivate() || permissions[channel.id]?.let { PermissionUtils.can(Permission.VIEW_CHANNEL, it) } != false }
            .flatMap { (_, channel) ->
                val muted = guildSettings[channel.guildId]?.getChannelOverride(channel.id)?.isMuted == true
                val selected = channel.id == selectedChannelId || channel.id == selectedVoiceChannelId
                val mentions = mentionCounts[channel.id] ?: 0
                val unread = channel.id in unreadChannelIds
                val connected = voiceUsers[channel.id].orEmpty()
                // A collapsed category keeps what still asks for attention, as RN `makeChannelList`
                // does, and like a guild category the voice channels somebody is in.
                val attention = if (channel.isGuildVocalChannel()) connected.isNotEmpty() else unread && !muted
                if (collapsed && !selected && mentions == 0 && !attention) return@flatMap emptyList()
                listOf(row(channel, selectedChannelId, selectedVoiceChannelId, mentions, unread, muted, permissions, presences, connected)) +
                    if (channel.isGuildVocalChannel()) connected else emptyList()
            }

        val items = ArrayList<ChannelListItem>(favorites.entries.size)
        for ((category, section) in sections(favorites, channels)) {
            if (category == null) {
                items += rows(section, collapsed = false)
                continue
            }
            items += ChannelListItemCategory(
                channel = categoryRecord(category),
                isCollapsed = category.collapsed,
                isMuted = false,
                canManageChannels = false,
            )
            items += rows(section, category.collapsed)
        }
        return items
    }

    /**
     * Favorites in display order: the uncategorised section (a `null` category) first, then every
     * category in its stored order, each holding its channels renamed to their nickname. Voice
     * channels sort after text ones, as RN does.
     */
    fun sections(
        favorites: Favorites.State,
        channels: Map<Long, Channel>,
    ): List<Pair<Favorites.Entry?, List<Pair<Favorites.Entry, Channel>>>> {
        val uncategorised = ArrayList<Pair<Favorites.Entry, Channel>>()
        val byCategory = HashMap<Long, MutableList<Pair<Favorites.Entry, Channel>>>()
        for (entry in favorites.entries.values) {
            if (entry.isCategory) continue
            val channel = channels[entry.id] ?: continue
            // RN `createFavoritesChannelRecord`: the nickname renames everything but a one-to-one DM.
            val record = if (entry.nickname != null && channel.type != Channel.DM) channel.copy(name = entry.nickname) else channel
            val parent = entry.parentId?.let(favorites.entries::get)
            if (parent?.isCategory == true) {
                byCategory.getOrPut(parent.id, ::ArrayList) += entry to record
            } else {
                uncategorised += entry to record
            }
        }
        fun sorted(section: List<Pair<Favorites.Entry, Channel>>) =
            section.sortedBy { (entry, channel) -> if (channel.isGuildVocalChannel()) entry.order + VOCAL_ORDER_OFFSET else entry.order }
        return listOf<Pair<Favorites.Entry?, List<Pair<Favorites.Entry, Channel>>>>(null to sorted(uncategorised)) +
            favorites.categories.map { it to sorted(byCategory[it.id].orEmpty()) }
    }

    @Suppress("LongParameterList")
    private fun row(
        channel: Channel,
        selectedChannelId: Long,
        selectedVoiceChannelId: Long,
        mentions: Int,
        unread: Boolean,
        muted: Boolean,
        permissions: Map<Long, Long>,
        presences: Map<Long, Presence>,
        connected: List<ChannelListItemVoiceUser>,
    ): ChannelListItem = when {
        channel.isPrivate() -> ChannelListItemPrivate(
            channel = channel,
            presence = channel.getDMRecipient()?.id?.let(presences::get),
            selected = channel.id == selectedChannelId,
            mentionCount = mentions,
            isApplicationStreaming = false,
            muted = muted,
        )
        channel.isGuildVocalChannel() -> ChannelListItemVoiceChannel(
            channel = channel,
            textSelected = channel.id == selectedChannelId,
            voiceSelected = channel.id == selectedVoiceChannelId,
            permission = permissions[channel.id],
            mentionCount = mentions,
            isUnread = unread,
            numUsersConnected = connected.size,
            isLocked = false,
            isNsfw = channel.nsfw,
            isAnyoneUsingVideo = connected.any { it.voiceState.selfVideo },
            guildMaxVideoChannelUsers = GuildMaxVideoChannelUsers.Unlimited,
            isGuildRoleSubscriptionLockedChannel = false,
            isGuildRoleSubscriptionChannel = false,
            guildScheduledEvent = null,
        )
        // A favorited thread keeps its thread row; it hangs under no parent here, hence a single elbow.
        channel.isThread() -> ChannelListItemThread(
            channel = channel,
            selected = channel.id == selectedChannelId,
            mentionCount = mentions,
            isUnread = unread && !muted,
            isUnreadImportant = true,
            isMentionLowImportance = false,
            isLocked = false,
            muted = muted,
        )
        else -> ChannelListItemTextChannel(
            channel = channel,
            selected = channel.id == selectedChannelId,
            mentionCount = mentions,
            isUnread = unread && !muted,
            isUnreadImportant = true,
            isMentionLowImportance = false,
            muted = muted,
            isLocked = false,
            hasActiveThreads = false,
            isGuildRoleSubscriptionLockedChannel = false,
            isGuildRoleSubscriptionChannel = false,
        )
    }

    /** RN `FavoriteStore.getCategoryRecord`: a category channel owned by the Favorites guild. */
    private fun categoryRecord(category: Favorites.Entry) = Channel(
        topic = null,
        type = Channel.CATEGORY,
        guildId = Favorites.GUILD_ID,
        name = category.nickname.orEmpty(),
        lastMessageId = 0L,
        id = category.id,
        ownerId = 0L,
        recipientIds = null,
        recipients = null,
        position = category.order,
        permissionOverwrites = null,
        userLimit = 0,
        bitrate = 0,
        icon = null,
        originChannelId = 0L,
        applicationId = 0L,
        nicks = null,
        nsfw = false,
        parentId = 0L,
        memberListId = null,
        rateLimitPerUser = 0,
        defaultAutoArchiveDuration = null,
        rtcRegion = null,
        flags = null,
        guildHashes = null,
        availableTags = null,
        appliedTags = null,
        threadMetadata = null,
        messageCount = null,
        memberCount = null,
        memberIdsPreview = null,
        member = null,
    )

    /** RN sorts voice channels after text ones by adding this to their order. */
    private const val VOCAL_ORDER_OFFSET = 10_000
}
