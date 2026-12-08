package com.discord.widgets.channels.list

import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.getDMRecipient
import com.discord.api.channel.getSortByMostRecent
import com.discord.api.channel.getSortByNameAndType
import com.discord.api.channel.isCategory
import com.discord.api.channel.isDM
import com.discord.api.channel.isPendingMessageRequestChannel
import com.discord.api.channel.isThread
import com.discord.api.guild.GuildFeature
import com.discord.api.guild.GuildMaxVideoChannelUsers
import com.discord.api.guildjoinrequest.ApplicationStatus
import com.discord.api.guildjoinrequest.GuildJoinRequest
import com.discord.api.guildscheduledevent.GuildScheduledEvent
import com.discord.api.guildscheduledevent.GuildScheduledEventEntityType
import com.discord.api.guildscheduledevent.GuildScheduledEventStatus
import com.discord.api.notification.UnreadSetting
import com.discord.api.permission.Permission
import com.discord.api.role.GuildRole
import com.discord.api.stageinstance.StageInstance
import com.discord.api.voice.state.VoiceState
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.guild.Guild
import com.discord.models.guild.UserGuildMember
import com.discord.models.member.GuildMember
import com.discord.stores.Favorites
import com.discord.stores.StoreStream
import com.discord.stores.StoreThreadsActiveJoined.ActiveJoinedThread
import com.discord.stores.StoreThreadsJoined.JoinedThread
import com.discord.models.user.User
import com.discord.utilities.channel.ChannelNotificationSettingsUtils
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.deniesAccessTo
import com.discord.utilities.grantsAccessTo
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.leadingEdgeThrottle
import java.util.concurrent.TimeUnit
import com.discord.widgets.channels.list.items.ChannelListBottomNavSpaceItem
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemActiveEvent
import com.discord.widgets.channels.list.items.ChannelListItemActiveEventData
import com.discord.widgets.channels.list.items.ChannelListItemAddServer
import com.discord.widgets.channels.list.items.ChannelListItemCategory
import com.discord.widgets.channels.list.items.ChannelListItemHeader
import com.discord.widgets.channels.list.items.ChannelListItemDirectory
import com.discord.widgets.channels.list.items.ChannelListItemEventsSeparator
import com.discord.widgets.channels.list.items.ChannelListItemGuildJoinRequest
import com.discord.widgets.channels.list.items.ChannelListItemGuildRoleSubscriptionsOverview
import com.discord.widgets.channels.list.items.ChannelListItemGuildActions
import com.discord.widgets.channels.list.items.ChannelListItemGuildOnboarding
import com.discord.widgets.channels.list.items.ChannelListItemInvite
import com.discord.widgets.channels.list.items.ChannelListItemMfaNotice
import com.discord.widgets.channels.list.items.ChannelListItemPrivate
import com.discord.widgets.channels.list.items.ChannelListItemStageAudienceCount
import com.discord.widgets.channels.list.items.ChannelListItemStageVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemTextChannel
import com.discord.widgets.channels.list.items.ChannelListItemThread
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceUser
import com.discord.utilities.user.UserUtils.displayName
import com.discord.widgets.guildscheduledevent.GuildScheduledEventLocationInfo
import com.discord.widgets.stage.model.StageChannel
import rx.Observable

/**
 * Everything the channels sidebar renders for one guild (or for the private-channel list).
 *
 * [items] is the flat row list handed straight to `WidgetChannelsListAdapter`; the remaining
 * fields drive the surrounding chrome (banner, premium hint, empty state).
 */
data class WidgetChannelListModel(
    val selectedGuild: Guild?,
    val items: List<ChannelListItem>,
    val isGuildSelected: Boolean = false,
    val showPremiumGuildHint: Boolean = false,
    val showEmptyState: Boolean = false,
    val guildScheduledEvents: List<GuildScheduledEvent> = emptyList(),
    val messageRequestCount: Int = 0,
) {

    /**
     * Whether the first row already supplies its own top padding, so the list does not need to
     * add any. Categories, invites, the MFA notice, the events separator and the join-request
     * card all draw their own leading space.
     */
    val startsWithPaddedElement: Boolean
        get() = when (items.firstOrNull()) {
            null -> false
            is ChannelListItemInvite,
            is ChannelListItemMfaNotice,
            is ChannelListItemCategory,
            is ChannelListItemEventsSeparator,
            is ChannelListItemGuildJoinRequest,
            -> true
            else -> false
        }

    /** Which segment of the vertical connector a thread row draws to its parent channel. */
    sealed class ThreadSpineType {
        // Kryo recreates cached instances; data objects preserve equality with the singleton.
        /** The only thread under its parent: a single elbow. */
        data object Single : ThreadSpineType()

        /** First of several: elbow plus a line continuing down. */
        data object Start : ThreadSpineType()

        /** Neither first nor last: a straight line plus a tick. */
        data object Middle : ThreadSpineType()

        /** Last of several: the line terminates in an elbow. */
        data object End : ThreadSpineType()
    }

    /** Selection / unread state shared by text channels and threads. */
    data class TextLikeChannelData(
        val selected: Boolean,
        val mentionCount: Int,
        val unread: Boolean,
        val locked: Boolean,
        val hide: Boolean,
        val unreadImportant: Boolean = true,
        val mentionLowImportance: Boolean = false,
    )

    /** Selection / unread state shared by voice and stage channels. */
    data class VocalChannelData(
        val voiceChannelSelected: Boolean,
        val textChannelSelected: Boolean,
        val mentionCount: Int,
        val unread: Boolean,
        val locked: Boolean,
        val nsfw: Boolean,
        val permission: Long?,
        val numUsersConnected: Int,
        val isGuildRoleSubscriptionLockedChannel: Boolean,
        val isGuildRoleSubscriptionChannel: Boolean,
    )

    /**
     * The guild-level state the row builder reads.
     *
     * The reference passes `com.discord.utilities.channel.GuildChannelsInfo`, which does not
     * exist in this project yet and is owned by another package. This carries exactly the
     * members [guildListBuilder] uses; collapse it into `GuildChannelsInfo` when that lands.
     */
    data class GuildInfo(
        val guild: Guild?,
        val everyoneRole: GuildRole?,
        val guildRoles: Map<Long, GuildRole>?,
        val notificationSettings: ModelNotificationSettings,
        val hideMutedChannels: Boolean,
        val channelPermissions: Map<Long, Long>,
        val ableToInstantInvite: Boolean,
        val unelevated: Boolean,
        /** Read lately, so listed under opt-in although not opted into ([StoreReadStates.observeRecentlyReadChannelIds]). */
        val recentlyReadChannelIds: Set<Long> = emptySet(),
    )

    /** Thread inputs, grouped so [get] stays inside rx's 9-argument `combineLatest` limit. */
    private data class ThreadState(
        val activeJoinedThreads: Map<Long, Map<Long, ActiveJoinedThread>>,
        val joinedThreads: Map<Long, JoinedThread>,
        val channelsWithActiveThreads: Set<Long>,
    )

    /** What is selected and what is unread. */
    private data class SelectionState(
        val selectedChannel: Channel?,
        val selectedVoiceChannelId: Long,
        val mentionCounts: Map<Long, Int>,
        val unreadChannelIds: Set<Long>,
        val collapsedCategories: Set<Long>,
        val collapsedVoiceChannels: Set<Long>,
        val lowImportanceMentionChannels: Set<Long>,
        val useNewNotifications: Boolean,
    )

    private data class StageState(
        val voiceUsers: Map<Long, List<ChannelListItemVoiceUser>>,
        val stageChannels: Map<Long, StageChannel>,
        val stageInstances: Map<Long, StageInstance>,
    )

    private data class ScheduledState(
        val guildScheduledEvents: List<GuildScheduledEvent>,
        val canCreateAnyEvent: Boolean,
        val canSeeGuildRoleSubscriptions: Boolean,
        val directoryUnreadCounts: Map<Long, Int>,
    )

    private data class MembershipState(
        val guildJoinRequest: GuildJoinRequest?,
        val meGuildMember: GuildMember?,
    )

    /** Stage, scheduled-event, directory and membership-screening inputs. */
    private data class EventState(
        val voiceUsers: Map<Long, List<ChannelListItemVoiceUser>>,
        val stageChannels: Map<Long, StageChannel>,
        val stageInstances: Map<Long, StageInstance>,
        val guildScheduledEvents: List<GuildScheduledEvent>,
        val canCreateAnyEvent: Boolean,
        val canSeeGuildRoleSubscriptions: Boolean,
        val directoryUnreadCounts: Map<Long, Int>,
        val guildJoinRequest: GuildJoinRequest?,
        val meGuildMember: GuildMember?,
    )

    /**
     * Builds the per-channel voice-participant rows the sidebar draws underneath a vocal channel.
     *
     * Kept separate from the row builder because it is throttled independently: voice states churn
     * far faster than the channel list itself.
     */
    object VoiceStates {

        /**
         * Groups the guild's voice states by channel and turns each into a row.
         *
         * A participant is dropped when their user, guild member or channel is not loaded — the
         * reference does the same rather than rendering a blank avatar.
         */
        @JvmStatic
        @JvmOverloads
        fun createVoiceStates(
            voiceStates: Map<Long, VoiceState>,
            users: Map<Long, User>,
            guildMembers: Map<Long, GuildMember>,
            guildChannels: Map<Long, Channel>,
            streamingUserIds: Set<Long>,
            guildPermissions: Map<Long, Long>,
            comparator: Comparator<ChannelListItemVoiceUser> = voiceUserComparator,
            otherSessionUserId: Long? = null,
        ): Map<Long, List<ChannelListItemVoiceUser>> {
            val byChannel = HashMap<Long, MutableList<ChannelListItemVoiceUser>>()
            for (voiceState in voiceStates.values) {
                val userId = voiceState.userId
                val user = users[userId] ?: continue
                val channelId = voiceState.channelId ?: continue
                val member = guildMembers[userId] ?: continue
                val channel = guildChannels[channelId] ?: continue
                byChannel.getOrPut(channelId) { ArrayList() }.add(
                    ChannelListItemVoiceUser(
                        channel = channel,
                        voiceState = voiceState,
                        user = user,
                        computed = member,
                        isApplicationStreaming = userId in streamingUserIds,
                        hasChannelConnectPermission = PermissionUtils.can(
                            Permission.CONNECT,
                            guildPermissions[channelId],
                        ),
                        isOtherSession = userId == otherSessionUserId,
                    ),
                )
            }
            byChannel.values.forEach { it.sortWith(comparator) }
            return byChannel
        }

        /** Streamers float to the top of a channel; everyone else is ordered by display name. */
        @JvmStatic
        val voiceUserComparator: Comparator<ChannelListItemVoiceUser> =
            Comparator { first, second ->
                when {
                    first.isApplicationStreaming && !second.isApplicationStreaming -> -1
                    second.isApplicationStreaming && !first.isApplicationStreaming -> 1
                    else -> GuildMember.compareUserNames(
                        first.user,
                        second.user,
                        first.computed,
                        second.computed,
                    )
                }
            }

        /**
         * The live participant map for [guildId].
         *
         * Voice states are throttled to a leading edge because a busy channel emits on every
         * mute/unmute; the rest of the inputs change rarely.
         */
        @JvmStatic
        fun get(guildId: Long): Observable<Map<Long, List<ChannelListItemVoiceUser>>> {
            val gateway = StoreStream.getGatewayConnection()
            val subscriptions = StoreStream.getGuildSubscriptions()
            val otherSessionSelfState = StoreStream.getVoiceStates().observeOtherSessionSelfState(guildId)
            val voiceStates = Observable.combineLatest(
                StoreStream.getVoiceStates().observe(guildId)
                    .leadingEdgeThrottle(VOICE_STATE_THROTTLE_MS, TimeUnit.MILLISECONDS),
                otherSessionSelfState,
                StoreStream.getPermissions().observeChannelPermissionsForGuild(guildId),
            ) { states, otherSelf, permissions ->
                val merged = if (otherSelf != null && otherSelf.userId !in states) {
                    states + (otherSelf.userId to otherSelf)
                } else {
                    states
                }
                merged.filterValues { state ->
                    state.channelId != null && PermissionUtils.can(Permission.VIEW_CHANNEL, permissions[state.channelId])
                }
            }
            // `StoreStream` publishes the voice *state* stores directly; `VoiceStoreAccess` only
            // carries the three RTC-transport stores it does not construct.
            return Observable.combineLatest(
                StoreStream.getApplicationStreaming().observeStreamsForGuild(guildId),
                observeWithMembers(
                    voiceStates,
                    gateway.getConnectionReady(),
                    updateSubscriptions = { added, removed -> subscriptions.updateUsers(guildId, added, removed) },
                    requestMembers = { ids -> gateway.requestGuildMembers(guildId, userIds = ids, limit = null) },
                ),
                StoreStream.getUsers().observeAllUsers(),
                StoreStream.getGuilds().observeComputed(guildId),
                StoreStream.getChannels().observeChannelsForGuild(guildId),
                StoreStream.getPermissions().observeChannelPermissionsForGuild(guildId),
                otherSessionSelfState,
            ) { streams, voiceStates, users, guildMembers, guildChannels, guildPermissions, otherSelf ->
                createVoiceStates(
                    voiceStates = voiceStates,
                    users = users,
                    guildMembers = guildMembers,
                    guildChannels = guildChannels,
                    streamingUserIds = streams.keys,
                    guildPermissions = guildPermissions,
                    otherSessionUserId = otherSelf?.userId,
                )
            }.computationLatest().distinctUntilChanged()
        }

        /** Loads members before row filtering, and keeps their presences live for this sidebar. */
        internal fun observeWithMembers(
            voiceStates: Observable<Map<Long, VoiceState>>,
            connectionReady: Observable<Boolean>,
            updateSubscriptions: (added: Set<Long>, removed: Set<Long>) -> Unit,
            requestMembers: (List<Long>) -> Boolean,
        ): Observable<Map<Long, VoiceState>> = Observable.defer {
            val lock = Any()
            var subscribed = emptySet<Long>()
            val requested = mutableSetOf<Long>()
            var disposed = false
            Observable.combineLatest(voiceStates, connectionReady.distinctUntilChanged()) { states, ready ->
                states to ready
            }.doOnNext { (states, ready) ->
                // Unsubscribe may race a store emission on the computation thread.
                synchronized(lock) {
                    if (!disposed) {
                        val ids = states.values.filter { it.channelId != null && it.userId > 0L }
                            .mapTo(linkedSetOf()) { it.userId }
                        val added = ids - subscribed
                        val removed = subscribed - ids
                        if (added.isNotEmpty() || removed.isNotEmpty()) updateSubscriptions(added, removed)
                        subscribed = ids
                        requested.retainAll(ids)
                        if (!ready) requested.clear()
                        else (ids - requested).chunked(100).forEach { batch ->
                            if (requestMembers(batch)) requested.addAll(batch)
                        }
                    }
                }
            }.map { it.first }.doOnUnsubscribe {
                synchronized(lock) {
                    disposed = true
                    if (subscribed.isNotEmpty()) updateSubscriptions(emptySet(), subscribed)
                    subscribed = emptySet()
                }
            }
        }

        private const val VOICE_STATE_THROTTLE_MS = 200L
    }

    companion object {

        /** `guildId == 0` is the pseudo-guild the private channels are filed under. */
        private const val PRIVATE_CHANNELS_GUILD_ID = 0L

        /**
         * The live sidebar model: the private-channel list while no guild is selected, otherwise
         * the selected guild's channel list.
         *
         * Replaceable inputs come from [ChannelListSources] so the row builder remains deterministic
         * in unit tests.
         */
        @JvmStatic
        fun get(): Observable<WidgetChannelListModel> =
            StoreStream.getGuildSelected()
                .observeSelectedGuildId()
                .distinctUntilChanged()
                .switchMap { guildId ->
                    when (guildId) {
                        PRIVATE_CHANNELS_GUILD_ID -> privateChannelList()
                        Favorites.GUILD_ID -> FavoritesChannelList.observe()
                        else -> guildChannelList(guildId)
                    }
                }
                .computationLatest()

        // Two nested combines rather than one: RxJava 1 only overloads `combineLatest` up to
        // nine sources, and this list needs ten.
        private fun privateChannelList(): Observable<WidgetChannelListModel> {
            val listState = Observable.combineLatest(
                StoreStream.getChannels().observeChannelsForGuild(PRIVATE_CHANNELS_GUILD_ID),
                StoreStream.getChannelsSelected().observeId(),
                StoreStream.getPresences().observeAllPresences(),
                StoreStream.getMentions().observeMentionCounts(),
                ChannelListSources.streamingUserIds(),
                StoreStream.getUserGuildSettings().observeGuildSettings(PRIVATE_CHANNELS_GUILD_ID),
                StoreStream.getMessagesMostRecent().observeRecentMessageIds(),
                StoreStream.getUsers().observeAllUsers(),
                StoreStream.getUserRelationships().observeNicknames(),
            ) { channels, selectedChannelId, presences, mentionCounts, streamingUserIds, settings,
                mostRecentIds, users, friendNicknames ->
                PrivateListState(
                    channels, selectedChannelId, presences, mentionCounts, streamingUserIds,
                    settings, mostRecentIds, users, friendNicknames,
                )
            }
            return Observable.combineLatest(
                listState,
                StoreStream.getMessagePreviews().observePreviews(),
            ) { state, previewMessages ->
                val pinnedIds = state.settings.channelOverrides.filter { it.isFavorite }
                    .map { it.channelId }
                    .toSet()
                privateListBuilder(
                    channels = state.channels.values.sortedWith(
                        // Pinned DMs are their own bucket above the rest, each ordered by recency.
                        compareBy<Channel> { it.id !in pinnedIds }
                            .then(Channel.getSortByMostRecent(state.mostRecentIds)),
                    ),
                    selectedChannelId = state.selectedChannelId,
                    presences = state.presences,
                    mentionCounts = state.mentionCounts,
                    streamingUserIds = state.streamingUserIds,
                    notificationSettings = state.settings,
                    users = state.users,
                    friendNicknames = state.friendNicknames,
                    previewMessages = previewMessages,
                )
            }.leadingEdgeThrottle(250L, TimeUnit.MILLISECONDS)
        }

        private data class PrivateListState(
            val channels: Map<Long, Channel>,
            val selectedChannelId: Long,
            val presences: Map<Long, com.discord.models.presence.Presence>,
            val mentionCounts: Map<Long, Int>,
            val streamingUserIds: Set<Long>,
            val settings: ModelNotificationSettings,
            val mostRecentIds: Map<Long, Long>,
            val users: Map<Long, com.discord.models.user.User>,
            val friendNicknames: Map<Long, String>,
        )

        private fun guildChannelList(guildId: Long): Observable<WidgetChannelListModel> {
            val rows = Observable.combineLatest(
                guildInfo(guildId),
                threadState(guildId),
                selectionState(guildId),
                eventState(guildId),
                StoreStream.getChannels().observeChannelsForGuild(guildId),
                StoreStream.getUsers().observeMeId(),
            ) { guild, threads, selection, events, guildChannels, meUserId ->
                guildListBuilder(
                    selectedGuildId = guildId,
                    guild = guild,
                    guildChannels = guildChannels,
                    activeJoinedGuildThreads = threads.activeJoinedThreads,
                    joinedThreads = threads.joinedThreads,
                    channelsWithActiveThreads = threads.channelsWithActiveThreads,
                    selectedChannel = selection.selectedChannel,
                    selectedVoiceChannelId = selection.selectedVoiceChannelId,
                    voiceStates = events.voiceUsers,
                    mentionCounts = selection.mentionCounts,
                    unreadChannelIds = selection.unreadChannelIds,
                    collapsedCategories = selection.collapsedCategories,
                    collapsedVoiceChannels = selection.collapsedVoiceChannels,
                    lowImportanceMentionChannels = selection.lowImportanceMentionChannels,
                    useNewNotifications = selection.useNewNotifications,
                    stageChannels = events.stageChannels,
                    stageInstances = events.stageInstances,
                    guildScheduledEvents = events.guildScheduledEvents,
                    canCreateAnyEvent = events.canCreateAnyEvent,
                    canSeeGuildRoleSubscriptions = events.canSeeGuildRoleSubscriptions,
                    directoryUnreadCounts = events.directoryUnreadCounts,
                    guildJoinRequest = events.guildJoinRequest,
                    member = events.meGuildMember,
                    meUserId = meUserId,
                    hubEnabled = ChannelListSources.hubEnabled(),
                    hubStudyGroupEnabled = ChannelListSources.hubStudyGroupEnabled(),
                ) to guild.guild
            }
            return Observable.combineLatest(
                rows,
                ChannelListSources.showPremiumGuildHint(guildId),
            ) { (items, guild), showPremiumGuildHint ->
                WidgetChannelListModel(
                    selectedGuild = guild,
                    items = items + ChannelListBottomNavSpaceItem(guildId),
                    isGuildSelected = true,
                    showPremiumGuildHint = showPremiumGuildHint,
                )
            }
        }

        private fun guildInfo(guildId: Long): Observable<GuildInfo> = Observable.combineLatest(
            StoreStream.getUsers().observeMe(emitEmpty = true),
            StoreStream.getGuilds().observeGuild(guildId),
            StoreStream.getGuilds().observeRoles(guildId),
            StoreStream.getUserGuildSettings().observeGuildSettings(guildId),
            StoreStream.getUserGuildSettings().observeHideMutedChannels(guildId),
            StoreStream.getPermissions().observePermissionsForGuild(guildId),
            StoreStream.getPermissions().observeChannelPermissionsForGuild(guildId),
            StoreStream.getReadStates().observeRecentlyReadChannelIds(),
        ) { me, guild, roles, settings, hideMuted, guildPermissions, channelPermissions, recentlyRead ->
            GuildInfo(
                guild = guild,
                // The @everyone role always carries the guild's own id.
                everyoneRole = roles[guildId],
                guildRoles = roles,
                notificationSettings = settings,
                hideMutedChannels = hideMuted,
                channelPermissions = channelPermissions,
                ableToInstantInvite = PermissionUtils.can(
                    Permission.CREATE_INSTANT_INVITE,
                    guildPermissions,
                ),
                // "Unelevated" is the state the MFA notice exists for: the user holds a permission
                // the guild gates behind MFA, but their account has none enabled.
                unelevated = guild != null &&
                    (Permission.ELEVATED and (guildPermissions ?: Permission.NONE)) != 0L &&
                    !PermissionUtils.isElevated(me.mfaEnabled, guild.mfaLevel),
                recentlyReadChannelIds = recentlyRead,
            )
        }.distinctUntilChanged()

        private fun threadState(guildId: Long): Observable<ThreadState> = Observable.combineLatest(
            ChannelListSources.activeJoinedThreads(guildId),
            ChannelListSources.joinedThreads(),
            ChannelListSources.channelsWithActiveThreads(guildId),
        ) { activeJoined, joined, withActiveThreads ->
            ThreadState(activeJoined, joined, withActiveThreads)
        }

        private fun selectionState(guildId: Long): Observable<SelectionState> =
            Observable.combineLatest(
                StoreStream.getChannelsSelected().observeSelectedChannel(),
                ChannelListSources.selectedVoiceChannelId(),
                StoreStream.getMentions().observeMentionCounts(),
                StoreStream.getReadStates().getUnreadChannelIds(),
                StoreStream.getCollapsedChannelCategories().observeCollapsedCategories(guildId),
                StoreStream.getCollapsedVoiceChannels().observeCollapsedVoiceChannels(),
                StoreStream.getMentions().observeLowImportanceMentionChannels(),
                StoreStream.getUserGuildSettings().observeAccountNotificationSettings(),
            ) { selectedChannel, voiceChannelId, mentionCounts, unreadIds, collapsed, collapsedVoice,
                lowImportance, accountSettings ->
                SelectionState(
                    selectedChannel = selectedChannel,
                    selectedVoiceChannelId = voiceChannelId,
                    mentionCounts = mentionCounts,
                    unreadChannelIds = unreadIds,
                    collapsedCategories = collapsed,
                    collapsedVoiceChannels = collapsedVoice,
                    lowImportanceMentionChannels = lowImportance,
                    useNewNotifications = accountSettings.useNewNotifications,
                )
            }

        private fun eventState(guildId: Long): Observable<EventState> {
            val stage = Observable.combineLatest(
                ChannelListSources.voiceUsers(guildId),
                ChannelListSources.stageChannels(guildId),
                StoreStream.getStageInstances().observeStageInstancesForGuild(guildId),
            ) { voiceUsers, stageChannels, stageInstances ->
                StageState(voiceUsers, stageChannels, stageInstances)
            }
            val scheduled = Observable.combineLatest(
                ChannelListSources.guildScheduledEvents(guildId),
                ChannelListSources.canCreateAnyEvent(guildId),
                ChannelListSources.canSeeGuildRoleSubscriptions(guildId),
                ChannelListSources.directoryUnreadCounts(guildId),
            ) { scheduled, canCreate, canSeeSubs, directoryUnreads ->
                ScheduledState(scheduled, canCreate, canSeeSubs, directoryUnreads)
            }
            val membership = Observable.combineLatest(
                ChannelListSources.guildJoinRequest(guildId),
                StoreStream.getUsers().observeMeId()
                    .switchMap { StoreStream.getGuilds().observeGuildMember(guildId, it) },
            ) { joinRequest, member -> MembershipState(joinRequest, member) }

            return Observable.combineLatest(stage, scheduled, membership) { s, e, m ->
                EventState(
                    voiceUsers = s.voiceUsers,
                    stageChannels = s.stageChannels,
                    stageInstances = s.stageInstances,
                    guildScheduledEvents = e.guildScheduledEvents,
                    canCreateAnyEvent = e.canCreateAnyEvent,
                    canSeeGuildRoleSubscriptions = e.canSeeGuildRoleSubscriptions,
                    directoryUnreadCounts = e.directoryUnreadCounts,
                    guildJoinRequest = m.guildJoinRequest,
                    meGuildMember = m.meGuildMember,
                )
            }
        }

        /**
         * Builds the private-channel ("Direct Messages") list.
         *
         * [channels] is expected pre-sorted by most recent message; the reference sorts with
         * `Channel.getSortByMostRecent(mostRecentMessageIds)` before calling in.
         */
        @JvmStatic
        fun privateListBuilder(
            channels: List<Channel>,
            selectedChannelId: Long,
            presences: Map<Long, com.discord.models.presence.Presence>,
            mentionCounts: Map<Long, Int>,
            streamingUserIds: Set<Long>,
            notificationSettings: ModelNotificationSettings,
            users: Map<Long, com.discord.models.user.User> = emptyMap(),
            friendNicknames: Map<Long, String> = emptyMap(),
            previewMessages: Map<Long, com.discord.models.message.Message> = emptyMap(),
        ): WidgetChannelListModel {
            val requestCount = channels.count(Channel::isPendingMessageRequestChannel)
            val rows = channels.filterNot(Channel::isPendingMessageRequestChannel).map { channel ->
                val recipientId = channel.getDMRecipient()?.id
                    ?: channel.recipientIds?.singleOrNull().takeIf { channel.isDM() }
                // A private channel is where the friend nickname applies, so it outranks the
                // account display name here; without it the row disagrees with the chat toolbar.
                val recipientDisplayNames = (channel.recipientIds ?: channel.recipients.orEmpty().map { it.id })
                    .mapNotNull { id ->
                        friendNicknames[id]?.takeUnless(String::isBlank)
                            ?: users[id]?.displayName
                            ?: channel.recipients?.firstOrNull { it.id == id }
                                ?.let { it.globalName?.takeUnless(String::isBlank) ?: it.username }
                    }
                ChannelListItemPrivate(
                    channel = channel,
                    presence = presences[recipientId],
                    selected = channel.id == selectedChannelId,
                    mentionCount = mentionCounts[channel.id] ?: 0,
                    isApplicationStreaming = recipientId != null && recipientId in streamingUserIds,
                    muted = notificationSettings.getChannelOverride(channel.id)?.isMuted == true,
                    pinned = notificationSettings.getChannelOverride(channel.id)?.isFavorite == true,
                    nameplate = if (recipientId != null && recipientId in users) {
                        users[recipientId]?.collectibles?.nameplate
                    } else {
                        channel.getDMRecipient()?.collectibles?.nameplate
                    },
                    avatarDecoration = if (recipientId != null && recipientId in users) {
                        users[recipientId]?.avatarDecoration
                    } else {
                        channel.getDMRecipient()?.avatarDecoration
                    },
                    displayName = channel.name?.takeUnless(String::isBlank)
                        ?: recipientDisplayNames.joinToString().takeUnless(String::isBlank),
                    previewMessage = previewMessages[channel.id],
                )
            }
            return WidgetChannelListModel(
                selectedGuild = null,
                items = rows + ChannelListBottomNavSpaceItem(),
                showEmptyState = rows.isEmpty() && requestCount == 0,
                messageRequestCount = requestCount,
            )
        }

        /**
         * Builds the guild channel list.
         *
         * The row order is derived entirely from [guildChannels]: channels are bucketed by
         * category (a category lands in its own bucket, ahead of its children, because
         * `getSortByNameAndType` sorts categories first), and each bucket is emitted in turn.
         * Channels the user cannot see, channels hidden by a collapsed category, and categories
         * that ended up with no visible children are dropped as the list is assembled.
         *
         * @param canSeeGuildRoleSubscriptions gate for surfacing locked role-subscription
         *   channels; `false` hides them entirely.
         * @param hubStudyGroupEnabled stands in for `GrowthTeamFeatures`, which does not exist in
         *   this project.
         */
        @JvmStatic
        @Suppress("LongParameterList", "LongMethod", "ComplexMethod")
        fun guildListBuilder(
            selectedGuildId: Long,
            guild: GuildInfo,
            guildChannels: Map<Long, Channel>,
            activeJoinedGuildThreads: Map<Long, Map<Long, ActiveJoinedThread>>,
            joinedThreads: Map<Long, JoinedThread>,
            channelsWithActiveThreads: Set<Long>,
            selectedChannel: Channel?,
            selectedVoiceChannelId: Long,
            voiceStates: Map<Long, Collection<ChannelListItemVoiceUser>>,
            mentionCounts: Map<Long, Int>,
            unreadChannelIds: Set<Long>,
            collapsedCategories: Set<Long>,
            collapsedVoiceChannels: Set<Long> = emptySet(),
            lowImportanceMentionChannels: Set<Long> = emptySet(),
            useNewNotifications: Boolean = false,
            stageChannels: Map<Long, StageChannel> = emptyMap(),
            stageInstances: Map<Long, StageInstance> = emptyMap(),
            guildScheduledEvents: List<GuildScheduledEvent> = emptyList(),
            canCreateAnyEvent: Boolean = false,
            canSeeGuildRoleSubscriptions: Boolean = false,
            directoryUnreadCounts: Map<Long, Int> = emptyMap(),
            guildJoinRequest: GuildJoinRequest? = null,
            member: GuildMember? = null,
            meUserId: Long = 0L,
            hubEnabled: Boolean = false,
            hubStudyGroupEnabled: Boolean = false,
        ): List<ChannelListItem> {
            val items = ArrayList<ChannelListItem>(guildChannels.size + joinedThreads.size)
            // Under opt-in, channels the viewer never opted into but that are worth a look (a
            // mention, an active thread, read lately) go to RN's "Suggested" section instead of
            // their category.
            val suggested = ArrayList<ChannelListItem>()
            val isHub = guild.guild?.isHub() == true
            val guildDefaultMessageNotifications =
                guild.guild?.defaultMessageNotifications ?: ModelNotificationSettings.FREQUENCY_ALL

            fun isGuildRoleSubscriptionChannel(channel: Channel): Boolean {
                val model = guild.guild ?: return false
                if (!model.hasFeature(GuildFeature.ROLE_SUBSCRIPTIONS_AVAILABLE_FOR_PURCHASE)) {
                    return false
                }
                val overwrites = channel.permissionOverwrites.orEmpty()
                if (overwrites.any { overwrite ->
                        val role = guild.guildRoles?.get(overwrite.id)
                        role != null &&
                            RoleUtils.isSubscriptionRolePurchasableOrHasSubscribers(role) &&
                            overwrite.grantsAccessTo(channel)
                    }
                ) {
                    return true
                }
                val everyoneDenied = overwrites
                    .firstOrNull { it.id == model.id }
                    ?.deniesAccessTo(channel) == true
                val fullyGated = !PermissionUtils.canRole(
                    Permission.VIEW_CHANNEL,
                    guild.everyoneRole,
                    null,
                )
                return !everyoneDenied && fullyGated && guild.guildRoles?.values.orEmpty().any { role ->
                    RoleUtils.isSubscriptionRolePurchasableOrHasSubscribers(role) &&
                        PermissionUtils.canRole(Permission.VIEW_CHANNEL, role, null)
                }
            }

            if (guild.unelevated) items.add(ChannelListItemMfaNotice())

            val eventNotice = getChannelEventNoticeData(
                channelPermissions = guild.channelPermissions,
                stageChannels = stageChannels,
                guildScheduledEvents = guildScheduledEvents,
                voiceStates = voiceStates,
                guildChannels = guildChannels,
                selectedVoiceChannelId = selectedVoiceChannelId,
                meUserId = meUserId,
            )
            if (eventNotice != null) {
                items.add(ChannelListItemEventsSeparator(isTop = true))
                items.add(ChannelListItemActiveEvent(eventNotice))
                items.add(ChannelListItemEventsSeparator(isTop = false))
            }

            guild.guild?.let { models ->
                val hasEvents = guildScheduledEvents.isNotEmpty()
                val canCreate = models.hasFeature(GuildFeature.COMMUNITY) && canCreateAnyEvent
                items.add(
                    ChannelListItemGuildActions(
                        guild = models,
                        canInvite = guild.ableToInstantInvite,
                        showEvents = hasEvents || canCreate,
                    ),
                )
                // RN offers channel browsing on every community server, and calls it Channels &
                // Roles only when onboarding has prompts to customize.
                if (models.hasFeature(GuildFeature.COMMUNITY)) {
                    items.add(
                        ChannelListItemGuildOnboarding(
                            browseOnly = !models.hasFeature(GuildFeature.GUILD_ONBOARDING_HAS_PROMPTS),
                        ),
                    )
                }
            }

            if (canSeeGuildRoleSubscriptions) {
                items.add(ChannelListItemGuildRoleSubscriptionsOverview)
            }

            val threadParentMap = sortThreadsForChannelList(activeJoinedGuildThreads, selectedChannel)
            val idleThreadIds = activeJoinedGuildThreads.values.flatMap { it.values }
                .filterNot(ActiveJoinedThread::timedRelevant)
                .mapTo(HashSet()) { it.channel.id }
            val sortedCategories = sortedCategories(guildChannels)

            /** Categories the user can manage: kept even when they end up empty. */
            val forceViewCategories = HashSet<Long>()

            val optInEnabled = isOptInEnabled(guild)
            val hideSuggested = FeatureFlags.hideSuggestedChannelsEnabled()

            /**
             * Under opt-in, the categories that hold something the viewer opted into, or that they
             * opted into themselves. Only these can show, collapsed or not: RN drops the rest.
             */
            val optedInCategories: Set<Long> = if (!optInEnabled) emptySet() else {
                guildChannels.values.mapNotNullTo(HashSet()) { channel ->
                    when {
                        !isOptedIn(channel, guild) -> null
                        channel.type == Channel.CATEGORY -> channel.id
                        channel.parentId != 0L -> channel.parentId
                        else -> null
                    }
                }
            }

            /** Text channels already dropped, so their threads can be dropped too. */
            val hiddenChannelIds = HashSet<Long>()

            fun isThreadUnread(thread: Channel) = thread.id in unreadChannelIds

            fun areAllChildThreadsRead(parentChannelId: Long) =
                threadParentMap[parentChannelId]?.none(::isThreadUnread) ?: true

            fun areAnyChildThreadsSelected(parentChannelId: Long) =
                selectedChannel != null &&
                    threadParentMap[parentChannelId]?.any { it.id == selectedChannel.id } == true

            /** Drops a category header that collected no visible children. */
            fun removeTrailingEmptyCategory() {
                val last = items.lastOrNull() as? ChannelListItemCategory ?: return
                val categoryId = last.channel.id
                val keep = if (optInEnabled) {
                    // Collapsed, it would still have opted-in rows to show once expanded; a
                    // manager's empty category stays only if they opted into the category itself.
                    (categoryId in collapsedCategories && categoryId in optedInCategories) ||
                        (categoryId in forceViewCategories && isOptedIn(last.channel, guild))
                } else {
                    categoryId in forceViewCategories || categoryId in collapsedCategories
                }
                if (!keep) items.removeAt(items.size - 1)
            }

            for ((categoryId, categoryChannels) in sortedCategories) {
                val categoryPermissions = guild.channelPermissions[categoryId]
                val canViewCategory = PermissionUtils.can(Permission.VIEW_CHANNEL, categoryPermissions)
                val canManageChannels = PermissionUtils.can(Permission.MANAGE_CHANNELS, categoryPermissions)
                if (canViewCategory && canManageChannels) forceViewCategories.add(categoryId)
                val isCategoryMuted =
                    guild.notificationSettings.getChannelOverride(categoryId)?.isMuted == true

                for (channel in categoryChannels) {
                    val channelId = channel.id
                    val permissions = guild.channelPermissions[channelId]
                    val muted =
                        guild.notificationSettings.getChannelOverride(channelId)?.isMuted == true

                    // A hub shows only its directory channels unless study groups are enabled.
                    if (isHub && channel.type != Channel.DIRECTORY && !hubStudyGroupEnabled) continue

                    fun getTextLikeChannelData(
                        textChannel: Channel,
                        isMuted: Boolean,
                        isParentMuted: Boolean? = null,
                    ): TextLikeChannelData {
                        val id = textChannel.id
                        val channelSelected = selectedChannel != null && id == selectedChannel.id
                        val mentionCount = mentionCounts[id] ?: 0
                        val unread = id in unreadChannelIds
                        val locked = textChannel.permissionOverwrites
                            ?.firstOrNull { it.id == selectedGuildId }
                            ?.let { (it.deny and Permission.VIEW_CHANNEL) == Permission.VIEW_CHANNEL }
                            ?: false

                        val hide = if (textChannel.isThread()) {
                            // A thread rides along with its parent: it disappears with the parent,
                            // and while the parent's category is collapsed or the parent is muted
                            // unless it is selected or unread.
                            val parent = guildChannels[textChannel.parentId]
                            if (parent == null) {
                                true
                            } else if (textChannel.parentId in hiddenChannelIds) {
                                true
                            } else {
                                val parentInFocus = (selectedChannel != null && parent.id == selectedChannel.id) ||
                                    areAnyChildThreadsSelected(parent.id)
                                val suppressed = parent.parentId in collapsedCategories ||
                                    isParentMuted == true
                                val idle = textChannel.id in idleThreadIds && mentionCount <= 0
                                !channelSelected && !isThreadUnread(textChannel) &&
                                    (idle || (!parentInFocus && suppressed))
                            }
                        } else {
                            val inFocus = channelSelected || areAnyChildThreadsSelected(id)
                            val suggestedOnly = optInEnabled && !isOptedIn(textChannel, guild)
                            // A Suggested row does not sit in its category, so collapsing that
                            // category must not take it away.
                            val collapsedAway = !suggestedOnly &&
                                textChannel.parentId in collapsedCategories &&
                                mentionCount <= 0 &&
                                !(!isCategoryMuted && !isMuted && unread)
                            val mutedAway = isMuted && guild.hideMutedChannels
                            // Under opt-in the list is only what the viewer asked for, so a
                            // channel they never opted into is hidden unless it pings them or they
                            // read it lately; those it keeps are moved to the Suggested section.
                            // As in RN's Recents, reading a muted channel (or one in a muted
                            // category) is not enough; only a mention brings it back. With Hide
                            // Suggested Channels on, reading it lately is never enough either.
                            val notOptedIn = suggestedOnly && mentionCount <= 0 &&
                                (hideSuggested || id !in guild.recentlyReadChannelIds || isMuted || isCategoryMuted)
                            val result = !inFocus &&
                                areAllChildThreadsRead(id) &&
                                (collapsedAway || mutedAway || notOptedIn)
                            if (result) hiddenChannelIds.add(id)
                            result
                        }

                        val unreadImportant = !unread ||
                            ChannelNotificationSettingsUtils.resolveUnreadSetting(
                                textChannel,
                                guild.notificationSettings,
                                guildDefaultMessageNotifications,
                                useNewNotifications,
                            ) == UnreadSetting.ALL_MESSAGES
                        return TextLikeChannelData(
                            selected = channelSelected,
                            mentionCount = mentionCount,
                            unread = unread,
                            locked = locked,
                            hide = hide,
                            unreadImportant = unreadImportant,
                            mentionLowImportance = mentionCount > 0 &&
                                id in lowImportanceMentionChannels,
                        )
                    }

                    fun getVocalChannelData(vocalChannel: Channel): VocalChannelData? {
                        val voiceChannelSelected = channelId == selectedVoiceChannelId
                        val textChannelSelected =
                            selectedChannel != null && channelId == selectedChannel.id
                        val numUsersConnected = voiceStates[channelId]?.size ?: 0
                        val canView = PermissionUtils.can(Permission.VIEW_CHANNEL, permissions)
                        val isRoleSubscription = canSeeGuildRoleSubscriptions &&
                            isGuildRoleSubscriptionChannel(vocalChannel)
                        val everyoneOverwrite = vocalChannel.permissionOverwrites
                            ?.firstOrNull { it.id == selectedGuildId }
                        val everyoneRole = guild.everyoneRole
                        val everyoneCanConnect = everyoneRole != null &&
                            PermissionUtils.canRole(Permission.CONNECT, everyoneRole, everyoneOverwrite)
                        val locked = !everyoneCanConnect || (!canView && isRoleSubscription)

                        if (!canView && !voiceChannelSelected && !isRoleSubscription) return null
                        // Under opt-in RN drops a voice channel the viewer never opted into, and
                        // unlike a text channel it does not resurface under Recents for activity.
                        if (optInEnabled && !isOptedIn(vocalChannel, guild) && !voiceChannelSelected) {
                            return null
                        }
                        // A collapsed category keeps only the voice channels somebody is in.
                        if (vocalChannel.parentId in collapsedCategories &&
                            numUsersConnected == 0 && !voiceChannelSelected
                        ) {
                            return null
                        }

                        val roleSubscriptionLocked =
                            (!canView || !PermissionUtils.can(Permission.CONNECT, permissions)) &&
                                isRoleSubscription
                        return VocalChannelData(
                            voiceChannelSelected = voiceChannelSelected,
                            textChannelSelected = textChannelSelected,
                            mentionCount = mentionCounts[channelId] ?: 0,
                            unread = channelId in unreadChannelIds,
                            locked = locked,
                            nsfw = vocalChannel.nsfw,
                            permission = permissions,
                            numUsersConnected = numUsersConnected,
                            isGuildRoleSubscriptionLockedChannel = roleSubscriptionLocked,
                            isGuildRoleSubscriptionChannel = isRoleSubscription,
                        )
                    }

                    fun toTextChannelItem(): ChannelListItemTextChannel? {
                        val isRoleSubscription = canSeeGuildRoleSubscriptions &&
                            isGuildRoleSubscriptionChannel(channel)
                        val hasAccess = PermissionUtils.hasAccess(channel, permissions)
                        if (!hasAccess && !isRoleSubscription) return null
                        val data = getTextLikeChannelData(channel, muted)
                        if (data.hide) return null
                        return ChannelListItemTextChannel(
                            channel = channel,
                            selected = data.selected,
                            mentionCount = data.mentionCount,
                            isUnread = data.unread,
                            isUnreadImportant = data.unreadImportant,
                            isMentionLowImportance = data.mentionLowImportance,
                            muted = muted,
                            isLocked = data.locked,
                            hasActiveThreads = channel.id in channelsWithActiveThreads,
                            isGuildRoleSubscriptionLockedChannel = !hasAccess && isRoleSubscription,
                            isGuildRoleSubscriptionChannel = isRoleSubscription,
                        )
                    }

                    fun toThreadItem(thread: Channel, joined: JoinedThread?): ChannelListItemThread? {
                        val threadPermissions = guild.channelPermissions[thread.id]
                            ?: guild.channelPermissions[thread.parentId]
                        val isParentMuted = guild.notificationSettings
                            .getChannelOverride(thread.parentId)?.isMuted == true
                        val threadMuted = joined?.muted == true
                        if (!PermissionUtils.hasAccess(thread, threadPermissions)) return null
                        val data = getTextLikeChannelData(thread, threadMuted, isParentMuted)
                        if (data.hide) return null
                        return ChannelListItemThread(
                            channel = thread,
                            selected = data.selected,
                            mentionCount = data.mentionCount,
                            isUnread = data.unread,
                            isUnreadImportant = data.unreadImportant,
                            isMentionLowImportance = data.mentionLowImportance,
                            isLocked = data.locked,
                            muted = threadMuted,
                        )
                    }

                    fun threadItemsFor(parentChannel: Channel): List<ChannelListItemThread> {
                        val threads = threadParentMap[parentChannel.id] ?: return emptyList()
                        val rows = threads.mapNotNull { toThreadItem(it, joinedThreads[it.id]) }
                        rows.forEachIndexed { index, row ->
                            row.spineType = spineTypeFor(index, rows.size)
                        }
                        return rows
                    }

                    fun toVoiceChannelItem(): ChannelListItemVoiceChannel? {
                        val data = getVocalChannelData(channel) ?: return null
                        val activeEvent = guildScheduledEvents.firstOrNull {
                            it.status == GuildScheduledEventStatus.ACTIVE && it.channelId == channel.id
                        }
                        val isAnyoneUsingVideo =
                            voiceStates[channel.id]?.any { it.voiceState.selfVideo } == true
                        return ChannelListItemVoiceChannel(
                            channel = channel,
                            textSelected = data.textChannelSelected,
                            voiceSelected = data.voiceChannelSelected,
                            permission = permissions,
                            mentionCount = data.mentionCount,
                            isUnread = data.unread,
                            numUsersConnected = data.numUsersConnected,
                            isLocked = data.locked,
                            isNsfw = data.nsfw,
                            isAnyoneUsingVideo = isAnyoneUsingVideo,
                            guildMaxVideoChannelUsers = guild.guild?.maxVideoChannelUsers
                                ?: GuildMaxVideoChannelUsers.Unlimited,
                            isGuildRoleSubscriptionLockedChannel = data.isGuildRoleSubscriptionLockedChannel,
                            isGuildRoleSubscriptionChannel = data.isGuildRoleSubscriptionChannel,
                            guildScheduledEvent = activeEvent,
                        )
                    }

                    fun toStageChannelItem(): ChannelListItemStageVoiceChannel? {
                        val data = getVocalChannelData(channel) ?: return null
                        return ChannelListItemStageVoiceChannel(
                            channel = channel,
                            selected = data.voiceChannelSelected,
                            permission = permissions,
                            isLocked = data.locked,
                            numUsersConnected = data.numUsersConnected,
                            stageInstance = stageInstances[channel.id],
                            hasSpeakers = stageChannels[channel.id]?.speakerIds?.isNotEmpty() == true,
                            isGuildRoleSubscriptionLockedChannel = data.isGuildRoleSubscriptionLockedChannel,
                            isGuildRoleSubscriptionChannel = data.isGuildRoleSubscriptionChannel,
                            textSelected = data.textChannelSelected,
                        )
                    }

                    /** Only the speakers appear under a stage row; the audience is a count. */
                    fun stageSpeakerItems(): List<ChannelListItemVoiceUser> {
                        val connected = voiceStates[channelId] ?: return emptyList()
                        val speakerIds = stageChannels[channelId]?.speakerIds ?: emptySet()
                        return connected.filter { it.user.id in speakerIds }
                    }

                    when (channel.type) {
                        Channel.GUILD_VOICE -> {
                            val item = toVoiceChannelItem() ?: continue
                            items.add(item)
                            if (channelId !in collapsedVoiceChannels) {
                                items.addAll(voiceStates[channelId] ?: emptyList())
                            }
                        }

                        Channel.CATEGORY -> {
                            removeTrailingEmptyCategory()
                            items.add(
                                ChannelListItemCategory(
                                    channel = channel,
                                    isCollapsed = channelId in collapsedCategories,
                                    isMuted = muted,
                                    canManageChannels = canManageChannels,
                                ),
                            )
                        }

                        Channel.GUILD_STAGE_VOICE -> {
                            val item = toStageChannelItem() ?: continue
                            items.add(item)
                            items.addAll(stageSpeakerItems())
                            val audienceSize = stageChannels[channelId]?.audienceSize
                            if (audienceSize != null &&
                                (audienceSize > 0 || item.hasActiveEvent || item.hasSpeakers)
                            ) {
                                items.add(ChannelListItemStageAudienceCount(channel, audienceSize))
                            }
                        }

                        Channel.DIRECTORY -> {
                            if (!PermissionUtils.hasAccess(channel, permissions) || !hubEnabled) continue
                            val directoryItem = ChannelListItemDirectory(
                                channel = channel,
                                selected = selectedChannel != null && channel.id == selectedChannel.id,
                                unreadCount = minOf(
                                    MAX_DIRECTORY_UNREADS,
                                    directoryUnreadCounts[channelId] ?: 0,
                                ),
                            )
                            if (isHub) {
                                // Reference `useCanSeeEventsInChannelList` is `!isHub`: a hub never
                                // carries an events row.
                                items.addAll(
                                    listOf(
                                        directoryItem,
                                        ChannelListItemAddServer(),
                                        ChannelListItemInvite(selectedGuildId, true),
                                    ),
                                )
                            } else {
                                items.add(directoryItem)
                            }
                        }

                        Channel.GUILD_TEXT, Channel.GUILD_ANNOUNCEMENT, Channel.GUILD_FORUM,
                        Channel.GUILD_MEDIA,
                        -> {
                            val item = toTextChannelItem() ?: continue
                            if (optInEnabled && !isOptedIn(channel, guild)) {
                                suggested.add(item)
                                continue
                            }
                            items.add(item)
                            items.addAll(threadItemsFor(channel))
                        }

                        else -> continue
                    }
                }
            }

            if (guildJoinRequest != null && member != null &&
                guildJoinRequest.applicationStatus != ApplicationStatus.APPROVED && member.pending
            ) {
                val index = guild.unelevated.toIndex()
                items.add(index, ChannelListItemEventsSeparator(isTop = false))
                items.add(index, ChannelListItemGuildJoinRequest(guildJoinRequest, member))
            }

            removeTrailingEmptyCategory()
            return hoistPinnedChannels(items, suggested, guild, selectedGuildId)
        }

        /**
         * Runs after the list is assembled so a pinned channel keeps the exact row the normal path
         * produced — unread state, threads and all. [suggested] follows the pinned rows, matching
         * RN's favorites-then-recents order; a pinned channel is never also suggested.
         */
        private fun hoistPinnedChannels(
            items: MutableList<ChannelListItem>,
            suggested: MutableList<ChannelListItem>,
            guild: GuildInfo,
            selectedGuildId: Long,
        ): List<ChannelListItem> {
            val pinnedIds = guild.notificationSettings.channelOverrides
                .filter { it.isFavorite }
                .map { it.channelId }
                .toSet()
            fun ChannelListItem.isPinned() = this is ChannelListItemTextChannel && channel.id in pinnedIds
            val pinned = items.filter { it.isPinned() } + suggested.filter { it.isPinned() }
            if (pinned.isNotEmpty()) {
                items.removeAll(pinned)
                suggested.removeAll(pinned)
                dropEmptyCategories(items)
            }

            val insertAt = items.indexOfFirst { it.type in CHANNEL_LIST_BODY_TYPES }
                .takeIf { it >= 0 } ?: items.size
            val section = buildList {
                // The fence stands whether or not anything is pinned; it is only dropped when
                // there is nothing above it to fence off.
                if (insertAt > 0) {
                    add(
                        ChannelListItemEventsSeparator(
                            isTop = true,
                            section = "pinned",
                            // What follows (a section header or a category) brings its own top
                            // spacing; the separator's gap on top of it left a hole under the
                            // guild rows.
                            tightBelow = true,
                        ),
                    )
                }
                if (pinned.isNotEmpty()) {
                    add(
                        ChannelListItemHeader(
                            id = PINNED_CHANNELS_HEADER_ID,
                            textResId = R.string.pinned_channels,
                            ableToManageChannel = false,
                            selectedGuildId = selectedGuildId,
                        ),
                    )
                    addAll(pinned)
                }
                if (suggested.isNotEmpty()) {
                    add(
                        ChannelListItemHeader(
                            id = SUGGESTED_CHANNELS_HEADER_ID,
                            textResId = R.string.manticord_channel_list_suggested,
                            ableToManageChannel = false,
                            selectedGuildId = selectedGuildId,
                        ),
                    )
                    addAll(suggested)
                }
                if (pinned.isNotEmpty() || suggested.isNotEmpty()) {
                    add(ChannelListItemEventsSeparator(isTop = false, section = "pinned"))
                }
            }
            if (section.isEmpty()) return items
            return items.subList(0, insertAt) + section + items.subList(insertAt, items.size)
        }

        /** A category header with no rows between it and the next header is now noise. */
        private fun dropEmptyCategories(items: MutableList<ChannelListItem>) {
            var index = items.size - 1
            while (index >= 0) {
                val item = items[index]
                if (item is ChannelListItemCategory) {
                    val next = items.getOrNull(index + 1)
                    if (next == null || next is ChannelListItemCategory) items.removeAt(index)
                }
                index--
            }
        }

        /**
         * The "happening now" banner, if anything is live.
         *
         * Priority: a stage the user could join, then an active voice event they are not
         * already in, then an external (off-Discord) event.
         */
        @JvmStatic
        fun getChannelEventNoticeData(
            channelPermissions: Map<Long, Long>,
            stageChannels: Map<Long, StageChannel>,
            guildScheduledEvents: List<GuildScheduledEvent>,
            voiceStates: Map<Long, Collection<ChannelListItemVoiceUser>>,
            guildChannels: Map<Long, Channel>,
            selectedVoiceChannelId: Long,
            meUserId: Long,
        ): ChannelListItemActiveEventData? {
            stageChannels.values.firstOrNull { stage ->
                PermissionUtils.can(
                    Permission.VIEW_CHANNEL,
                    channelPermissions[stage.channel.id],
                ) && PermissionUtils.can(
                    Permission.CONNECT,
                    channelPermissions[stage.channel.id],
                ) && stage.stageInstance != null && !stage.containsMe
            }?.let { stage ->
                return ChannelListItemActiveEventData(
                    topic = stage.stageInstance?.topic,
                    locationInfo = GuildScheduledEventLocationInfo.ChannelLocation(stage.channel),
                    audienceSize = stage.audienceSize,
                    speakers = stage.speakers,
                    connected = stage.containsMe,
                    isSpeaker = stage.myRoles?.isSpeaker == true,
                    eventId = null,
                )
            }

            val liveVoiceEvent = guildScheduledEvents.firstOrNull { event ->
                event.status == GuildScheduledEventStatus.ACTIVE &&
                    guildChannels[event.channelId]?.type == Channel.GUILD_VOICE &&
                    PermissionUtils.can(Permission.CONNECT, channelPermissions[event.channelId]) &&
                    event.channelId != selectedVoiceChannelId
            }
            if (liveVoiceEvent != null) {
                val channel = guildChannels[liveVoiceEvent.channelId]
                if (channel != null) {
                    val connected = voiceStates[liveVoiceEvent.channelId]
                    val speakers = connected.orEmpty()
                        .map { UserGuildMember(it.user, it.computed) }
                    val meConnected = connected?.any { it.user.id == meUserId } == true
                    if (!meConnected) {
                        return ChannelListItemActiveEventData(
                            topic = liveVoiceEvent.name,
                            locationInfo = GuildScheduledEventLocationInfo.ChannelLocation(channel),
                            audienceSize = 0,
                            speakers = speakers,
                            connected = false,
                            isSpeaker = false,
                            eventId = null,
                        )
                    }
                }
            }

            val externalEvent = guildScheduledEvents.firstOrNull { event ->
                event.status == GuildScheduledEventStatus.ACTIVE &&
                    event.entityType == GuildScheduledEventEntityType.EXTERNAL &&
                    event.entityMetadata?.location != null
            } ?: return null

            return ChannelListItemActiveEventData(
                topic = externalEvent.name,
                locationInfo = GuildScheduledEventLocationInfo.ExternalLocation(
                    externalEvent.entityMetadata?.location.orEmpty(),
                ),
                audienceSize = 0,
                speakers = emptyList(),
                connected = false,
                isSpeaker = false,
                eventId = externalEvent.id,
            )
        }

        /**
         * Buckets channels by category and sorts both the buckets and their contents with
         * `getSortByNameAndType`.
         *
         * A category is filed under its *own* id, so it shares a bucket with its children and
         * — because that comparator puts categories first — always comes out ahead of them.
         * Uncategorised channels land in bucket `0`, which resolves to a `null` channel and
         * therefore sorts first.
         */
        @JvmStatic
        fun sortedCategories(guildChannels: Map<Long, Channel>): Map<Long, Collection<Channel>> {
            val comparator = Channel.getSortByNameAndType()
            val buckets = sortedMapOf<Long, MutableSet<Channel>>(
                Comparator<Long> { first, second ->
                    comparator.compare(guildChannels[first], guildChannels[second])
                },
            )
            for (channel in guildChannels.values) {
                val key = if (channel.isCategory()) channel.id else channel.parentId
                buckets.getOrPut(key) {
                    sortedSetOf(Comparator<Channel> { a, b -> comparator.compare(a, b) })
                }.add(channel)
            }
            return buckets
        }

        /**
         * Groups the user's joined threads by parent channel, newest join first, and makes sure
         * the thread being viewed is present even when it fell out of the active set.
         */
        @JvmStatic
        fun sortThreadsForChannelList(
            threadsMap: Map<Long, Map<Long, ActiveJoinedThread>>,
            selectedChannel: Channel?,
        ): Map<Long, Collection<Channel>> {
            val sorted = threadsMap.mapValues { (_, threads) ->
                threads.values
                    .sortedWith(
                        compareByDescending<ActiveJoinedThread> { it.joinTimestamp.dateTimeMillis },
                    )
                    .map(ActiveJoinedThread::channel)
            }
            if (selectedChannel == null || !selectedChannel.isThread()) return sorted
            val siblings = sorted[selectedChannel.parentId].orEmpty()
            if (siblings.any { it.id == selectedChannel.id }) return sorted
            return sorted.toMutableMap().apply {
                put(selectedChannel.parentId, listOf(selectedChannel) + siblings)
            }
        }

        /** The connector segment for the thread at [position] of [threadCount] siblings. */
        @JvmStatic
        fun spineTypeFor(position: Int, threadCount: Int): ThreadSpineType = when {
            threadCount == 1 -> ThreadSpineType.Single
            position == 0 -> ThreadSpineType.Start
            position == threadCount - 1 -> ThreadSpineType.End
            else -> ThreadSpineType.Middle
        }

        /** The reference hub row shows at most five new servers. */
        private const val PINNED_CHANNELS_HEADER_ID = -2L
        private const val SUGGESTED_CHANNELS_HEADER_ID = -3L

        /** Where the guild's own entries stop and its channels begin. */
        private val CHANNEL_LIST_BODY_TYPES = setOf(
            ChannelListItem.TYPE_CHANNEL,
            ChannelListItem.TYPE_CHANNEL_VOICE,
            ChannelListItem.TYPE_CHANNEL_STAGE_VOICE,
            ChannelListItem.TYPE_THREAD,
            ChannelListItem.TYPE_CATEGORY,
            ChannelListItem.TYPE_HEADER,
        )
        private const val MAX_DIRECTORY_UNREADS = 5

        /** Discord's own seeded directory channel, which never gets the events row. */
        private const val HQ_DIRECTORY_CHANNEL_ID = 883060064561299456L

        private fun Channel.isHqDirectoryChannel() = id == HQ_DIRECTORY_CHANNEL_ID

        /** The MFA notice occupies index 0 when present, so inserts go after it. */
        private fun Boolean.toIndex() = if (this) 1 else 0
    }
}

/**
 * Opt-in only applies to community guilds, matching the reference gate; elsewhere the flag is
 * ignored rather than hiding a whole server's channel list.
 */
private fun isOptInEnabled(guild: WidgetChannelListModel.GuildInfo): Boolean =
    guild.notificationSettings.isOptInChannelsEnabled &&
        guild.guild?.features?.contains(GuildFeature.COMMUNITY) == true

/** A category the viewer opted into carries its channels with it. */
private fun isOptedIn(channel: Channel, guild: WidgetChannelListModel.GuildInfo): Boolean {
    val settings = guild.notificationSettings
    if (settings.getChannelOverride(channel.id)?.isOptedIn == true) return true
    return channel.parentId != 0L && settings.getChannelOverride(channel.parentId)?.isOptedIn == true
}
