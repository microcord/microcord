package com.discord.widgets.guilds.list

import com.discord.api.channel.Channel
import com.discord.api.guild.GuildFeature
import com.discord.api.guildjoinrequest.ApplicationStatus
import com.discord.api.guildjoinrequest.GuildJoinRequest
import com.discord.api.notification.AccountNotificationSettings
import com.discord.api.permission.Permission
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.guild.Guild
import com.discord.stores.StoreGuildsSorted
import com.discord.utilities.SnowflakeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.discord.api.notification.AccountNotificationFlags
import com.discord.api.notification.ChannelNotificationSettingsFlags
import com.discord.api.notification.GuildNotificationSettingsFlags

class GuildListItemBuilderTest {

    @Test fun pendingFolderExcludesDraftsAndStaleGuildsEvenWithAnotherApplication() {
        fun request(id: Long, status: ApplicationStatus) =
            GuildJoinRequest(7, null, id, "2026-01-01", status, null, null, null, null)
        val draft = request(1, ApplicationStatus.STARTED)
        val state = storeState().copy(
            pendingGuilds = (1L..5L).map(::guild),
            guildJoinRequests = mapOf(
                1L to draft,
                2L to request(2, ApplicationStatus.PENDING),
                3L to request(3, ApplicationStatus.REJECTED),
                4L to request(4, ApplicationStatus.PENDING),
            ),
            guildIds = setOf(4L),
        )
        val closed = GuildListItemBuilder.buildItems(state).filterIsInstance<GuildListItem.FolderItem>().single()
        assertEquals(listOf(2L, 3L), closed.guilds.map { it.id })
        val open = GuildListItemBuilder.buildItems(state.copy(openFolderIds = setOf(closed.folderId)))
            .filterIsInstance<GuildListItem.GuildItem>()
        assertEquals(listOf(2L, 3L), open.map { it.guild.id })
        assertTrue(open.last().isLastGuildInFolder == true)
        val reset = state.copy(guildJoinRequests = mapOf(1L to draft))
        assertTrue(GuildListItemBuilder.buildItems(reset).none { it is GuildListItem.FolderItem })
    }

    @Test fun emitsTheFixedRowsAroundTheGuilds() {
        val items = GuildListItemBuilder.buildItems(storeState(sortedGuilds = listOf(singleton(1))))

        assertEquals(
            listOf(
                GuildListItem.FriendsItem::class,
                GuildListItem.DividerItem::class,
                GuildListItem.GuildItem::class,
                GuildListItem.CreateItem::class,
                GuildListItem.DiscoveryItem::class,
                GuildListItem.SpaceItem::class,
            ),
            items.map { it::class },
        )
    }

    @Test fun putsTheOutageRowBeforeTheCreateRowOnlyWhenGuildsAreUnavailable() {
        val without = GuildListItemBuilder.buildItems(storeState())
        assertTrue(without.none { it is GuildListItem.UnavailableItem })

        val with = GuildListItemBuilder.buildItems(storeState(unavailableGuilds = setOf(7L, 8L)))
        val outage = with.filterIsInstance<GuildListItem.UnavailableItem>().single()
        assertEquals(2, outage.unavailableGuildCount)
        assertTrue(with.indexOf(outage) < with.indexOf(GuildListItem.CreateItem))
    }

    @Test fun givesNewAccountsAHelpRowBehindItsOwnDivider() {
        val items = GuildListItemBuilder.buildItems(storeState(isNewUser = true))

        val helpIndex = items.indexOf(GuildListItem.HelpItem)
        assertTrue(helpIndex > 0)
        assertEquals(GuildListItem.DividerItem, items[helpIndex - 1])
        assertEquals(GuildListItem.SpaceItem, items.last())
    }

    @Test fun putsTheDiscoveryRowAfterCreate() {
        val items = GuildListItemBuilder.buildItems(storeState())

        assertEquals(items.indexOf(GuildListItem.CreateItem) + 1, items.indexOf(GuildListItem.DiscoveryItem))
    }

    @Test fun pinsLurkedGuildsAboveTheDivider() {
        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1), singleton(2)),
                lurkingGuildIds = setOf(2L),
            ),
        )

        val dividerIndex = items.indexOf(GuildListItem.DividerItem)
        val lurked = items.filterIsInstance<GuildListItem.GuildItem>().single { it.isLurkingGuild }
        val joined = items.filterIsInstance<GuildListItem.GuildItem>().single { !it.isLurkingGuild }

        assertTrue(items.indexOf(lurked) < dividerIndex)
        assertTrue(items.indexOf(joined) > dividerIndex)
    }

    @Test fun collapsedFolderAggregatesItsGuildsAndHidesTheirRows() {
        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(folder(id = 100, guildIds = listOf(1, 2))),
                selectedGuildId = 2L,
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                channelIds = mapOf(1L to listOf(11L), 2L to listOf(22L)),
                channels = mapOf(
                    11L to channel(11L, 1L, Channel.GUILD_TEXT),
                    22L to channel(22L, 2L, Channel.GUILD_TEXT),
                ),
                mentionCounts = mapOf(11L to 3, 22L to 4),
            ),
        )

        val folderItem = items.filterIsInstance<GuildListItem.FolderItem>().single()
        assertFalse(folderItem.isOpen)
        assertTrue(folderItem.isAnyGuildSelected)
        assertTrue(folderItem.isUnread)
        assertEquals(7, folderItem.mentionCount)
        assertTrue(items.none { it is GuildListItem.GuildItem })
    }

    @Test fun expandedFolderDefersEverythingToItsChildren() {
        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(folder(id = 100, guildIds = listOf(1, 2))),
                openFolderIds = setOf(100L),
                selectedGuildId = 2L,
                unreadGuildIds = setOf(1L),
                channelIds = mapOf(1L to listOf(11L)),
                mentionCounts = mapOf(11L to 3),
            ),
        )

        val folderItem = items.filterIsInstance<GuildListItem.FolderItem>().single()
        assertTrue(folderItem.isOpen)
        assertFalse(folderItem.isAnyGuildSelected)
        assertFalse(folderItem.isUnread)
        assertEquals(0, folderItem.mentionCount)

        val children = items.filterIsInstance<GuildListItem.GuildItem>()
        assertEquals(listOf(100L, 100L), children.map { it.folderId })
        assertEquals(listOf(false, true), children.map { it.isLastGuildInFolder })
        assertEquals(listOf(3, 0), children.map { it.mentionCount })
        assertEquals(listOf(false, true), children.map { it.isSelected })
    }

    @Test fun mutedGuildsAreNeverUnread() {
        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                channelIds = mapOf(1L to listOf(11L)),
                channels = mapOf(11L to channel(11L, 1L, Channel.GUILD_TEXT)),
            ),
        )
        assertTrue(items.filterIsInstance<GuildListItem.GuildItem>().single().isUnread)

        val muted = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                channelIds = mapOf(1L to listOf(11L)),
                channels = mapOf(11L to channel(11L, 1L, Channel.GUILD_TEXT)),
                guildSettings = mapOf(1L to mutedSettings()),
            ),
        )
        assertFalse(muted.filterIsInstance<GuildListItem.GuildItem>().single().isUnread)
    }

    @Test fun incomingDmMentionCreatesABadgedPrivateChannelRow() {
        val dm = channel(10L, 0L, Channel.DM)
        val item = GuildListItemBuilder.buildItems(
            storeState(privateChannels = mapOf(dm.id to dm), mentionCounts = mapOf(dm.id to 1)),
        ).filterIsInstance<GuildListItem.PrivateChannelItem>().single()

        assertEquals(dm.id, item.channel.id)
        assertEquals(1, item.mentionCount)
    }

    @Test fun voiceStageEventAndStreamIndicatorsComeOnlyFromTheirOwnState() {
        val voice = channel(11L, 1L, Channel.GUILD_VOICE)
        val stage = channel(22L, 2L, Channel.GUILD_STAGE_VOICE)
        val base = storeState(
            sortedGuilds = listOf(singleton(1), singleton(2), singleton(3), singleton(4)),
            channelIds = mapOf(1L to listOf(11L), 2L to listOf(22L), 4L to listOf(44L)),
            channels = mapOf(11L to voice, 22L to stage),
        )

        val empty = GuildListItemBuilder.buildItems(base).filterIsInstance<GuildListItem.GuildItem>()
        assertTrue(empty.none { it.isConnectedToVoice || it.isConnectedToStageChannel ||
            it.hasActiveStageChannel || it.hasActiveScheduledEvent || it.hasOngoingApplicationStream })

        val indicators = GuildListItemBuilder.buildItems(
            base.copy(
                selectedVoiceChannelId = stage.id,
                guildIdsWithActiveStageEvents = setOf(3L),
                guildIdsWithActiveScheduledEvents = setOf(4L),
                applicationStreams = listOf(GuildsListStoreHooks.GuildStream(1L, 11L)),
                allChannelPermissions = mapOf(11L to Permission.VIEW_CHANNEL),
            ),
        ).filterIsInstance<GuildListItem.GuildItem>().associateBy { it.guild.id }

        assertTrue(indicators.getValue(2L).isConnectedToVoice)
        assertTrue(indicators.getValue(2L).isConnectedToStageChannel)
        assertFalse(indicators.getValue(1L).isConnectedToStageChannel)
        assertTrue(indicators.getValue(3L).hasActiveStageChannel)
        assertTrue(indicators.getValue(4L).hasActiveScheduledEvent)
        assertTrue(indicators.getValue(1L).hasOngoingApplicationStream)
    }

    @Test fun mentionOnlyChannelWithoutMentionsDoesNotLightTheGuild() {
        val settings = ModelNotificationSettings(
            guildId = 1L,
            channelOverrides = listOf(
                ModelNotificationSettings.ChannelOverride(
                    channelId = 11L,
                    flags = ChannelNotificationSettingsFlags.UNREADS_ONLY_MENTIONS,
                ),
            ),
        )

        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                channelIds = mapOf(1L to listOf(11L)),
                channels = mapOf(11L to channel(11L, 1L, Channel.GUILD_TEXT)),
                guildSettings = mapOf(1L to settings),
                accountNotificationSettings = AccountNotificationSettings(
                    AccountNotificationFlags.USE_NEW_NOTIFICATIONS,
                ),
            ),
        )

        val guild = items.filterIsInstance<GuildListItem.GuildItem>().single()
        assertFalse(guild.isUnread)
    }

    @Test fun mentionOnlyNotificationLevelAlsoStopsLightingTheGuild() {
        val settings = ModelNotificationSettings(
            guildId = 1L,
            messageNotifications = ModelNotificationSettings.FREQUENCY_MENTIONS,
        )

        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                channelIds = mapOf(1L to listOf(11L)),
                channels = mapOf(11L to channel(11L, 1L, Channel.GUILD_TEXT)),
                guildSettings = mapOf(1L to settings),
                accountNotificationSettings = AccountNotificationSettings(
                    AccountNotificationFlags.USE_NEW_NOTIFICATIONS,
                ),
            ),
        )

        assertFalse(items.filterIsInstance<GuildListItem.GuildItem>().single().isUnread)
    }

    /** The reference counts any mention, low importance or not, toward the guild's dot. */
    @Test fun aLowImportanceMentionStillLightsAMentionOnlyChannelsGuild() {
        val settings = ModelNotificationSettings(
            guildId = 1L,
            channelOverrides = listOf(
                ModelNotificationSettings.ChannelOverride(
                    channelId = 11L,
                    flags = ChannelNotificationSettingsFlags.UNREADS_ONLY_MENTIONS,
                ),
            ),
        )

        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L),
                mentionCounts = mapOf(11L to 7),
                lowImportanceMentionChannels = setOf(11L),
                channelIds = mapOf(1L to listOf(11L)),
                channels = mapOf(11L to channel(11L, 1L, Channel.GUILD_TEXT)),
                guildSettings = mapOf(1L to settings),
                accountNotificationSettings = AccountNotificationSettings(
                    AccountNotificationFlags.USE_NEW_NOTIFICATIONS,
                ),
            ),
        )

        assertTrue(items.filterIsInstance<GuildListItem.GuildItem>().single().isUnread)
    }

    @Test fun unreadInAMutedCategoryDoesNotLightTheGuild() {
        val announcements = channel(11L, 1L, Channel.GUILD_ANNOUNCEMENT).copy(parentId = 99L)
        val settings = ModelNotificationSettings(
            guildId = 1L,
            flags = GuildNotificationSettingsFlags.UNREADS_ALL_MESSAGES,
            channelOverrides = listOf(
                ModelNotificationSettings.ChannelOverride(muted = true, channelId = 99L),
                ModelNotificationSettings.ChannelOverride(
                    channelId = 12L,
                    flags = ChannelNotificationSettingsFlags.UNREADS_ONLY_MENTIONS,
                ),
            ),
        )

        val items = GuildListItemBuilder.buildItems(
            storeState(
                sortedGuilds = listOf(singleton(1)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(11L, 12L),
                channelIds = mapOf(1L to listOf(11L, 12L)),
                channels = mapOf(11L to announcements, 12L to channel(12L, 1L, Channel.GUILD_TEXT)),
                guildSettings = mapOf(1L to settings),
                accountNotificationSettings = AccountNotificationSettings(
                    AccountNotificationFlags.USE_NEW_NOTIFICATIONS,
                ),
            ),
        )

        assertFalse(items.filterIsInstance<GuildListItem.GuildItem>().single().isUnread)
    }

    /** Under opt-in, a channel the viewer never chose only lights the server when it pings them (RN `canBeUnread`). */
    @Test fun optInGuildIgnoresUnreadsInChannelsNotOptedInto() {
        val community = Guild(id = 1L, name = "Guild 1", features = setOf(GuildFeature.COMMUNITY))
        val settings = ModelNotificationSettings(
            guildId = 1L,
            flags = GuildNotificationSettingsFlags.OPT_IN_CHANNELS_ON,
            channelOverrides = listOf(
                ModelNotificationSettings.ChannelOverride(channelId = 90L, flags = ChannelNotificationSettingsFlags.OPT_IN_ENABLED),
            ),
        )
        val now = SnowflakeUtils.fromTimestamp(System.currentTimeMillis())
        fun dot(unread: Long, mentions: Map<Long, Int> = emptyMap(), recentlyRead: Set<Long> = emptySet()) = GuildListItemBuilder.buildItems(
            storeState(
                recentlyReadChannelIds = recentlyRead,
                sortedGuilds = listOf(StoreGuildsSorted.Entry.SingletonGuild(community)),
                unreadGuildIds = setOf(1L),
                unreadChannelIds = setOf(unread),
                mentionCounts = mentions,
                channelIds = mapOf(1L to listOf(11L, 12L)),
                channels = mapOf(
                    11L to channel(11L, 1L, Channel.GUILD_TEXT).copy(lastMessageId = now),
                    12L to channel(12L, 1L, Channel.GUILD_TEXT).copy(lastMessageId = now, parentId = 90L),
                ),
                guildSettings = mapOf(1L to settings),
            ),
        ).filterIsInstance<GuildListItem.GuildItem>().single().isUnread

        assertFalse(dot(11L))
        assertTrue(dot(11L, mapOf(11L to 1)))
        // A channel read in the last 3 days still counts.
        assertTrue(dot(11L, recentlyRead = setOf(11L)))
        // Opting into a category opts in its channels.
        assertTrue(dot(12L))
    }

    private fun singleton(guildId: Long) = StoreGuildsSorted.Entry.SingletonGuild(guild(guildId))

    private fun folder(id: Long, guildIds: List<Long>) =
        StoreGuildsSorted.Entry.Folder(id, guildIds.map(::guild), null, "Folder $id")

    private fun guild(id: Long) = Guild(id = id, name = "Guild $id")

    private fun channel(id: Long, guildId: Long, type: Int) = Channel(
        topic = null, type = type, guildId = guildId, name = "channel", lastMessageId = 0L,
        id = id, ownerId = 0L, recipientIds = null, recipients = null, position = 0,
        permissionOverwrites = null, userLimit = 0, bitrate = 0, icon = null,
        originChannelId = 0L, applicationId = 0L, nicks = null, nsfw = false, parentId = 0L,
        memberListId = null, rateLimitPerUser = 0, defaultAutoArchiveDuration = null,
        rtcRegion = null, flags = null, guildHashes = null, availableTags = null,
        appliedTags = null, threadMetadata = null, messageCount = null, memberCount = null,
        memberIdsPreview = null, member = null,
    )

    private fun mutedSettings() = ModelNotificationSettings(muted = true, guildId = 1L)

    private fun storeState(
        sortedGuilds: List<StoreGuildsSorted.Entry> = emptyList(),
        selectedGuildId: Long = 0L,
        openFolderIds: Set<Long> = emptySet(),
        unreadGuildIds: Set<Long> = emptySet(),
        unreadChannelIds: Set<Long> = emptySet(),
        mentionCounts: Map<Long, Int> = emptyMap(),
        lowImportanceMentionChannels: Set<Long> = emptySet(),
        joinedThreadIds: Set<Long> = emptySet(),
        channelIds: Map<Long, List<Long>> = emptyMap(),
        unavailableGuilds: Set<Long> = emptySet(),
        lurkingGuildIds: Set<Long> = emptySet(),
        guildSettings: Map<Long, ModelNotificationSettings> = emptyMap(),
        channels: Map<Long, Channel> = emptyMap(),
        privateChannels: Map<Long, Channel> = emptyMap(),
        isNewUser: Boolean = false,
        accountNotificationSettings: AccountNotificationSettings = AccountNotificationSettings(),
        recentlyReadChannelIds: Set<Long> = emptySet(),
    ) = WidgetGuildsListViewModel.StoreState(
        recentlyReadChannelIds = recentlyReadChannelIds,
        selectedGuildId = selectedGuildId,
        selectedVoiceChannelId = 0L,
        guildSettings = guildSettings,
        unreadGuildIds = unreadGuildIds,
        unreadChannelIds = unreadChannelIds,
        mentionCounts = mentionCounts,
        lowImportanceMentionChannels = lowImportanceMentionChannels,
        joinedThreadIds = joinedThreadIds,
        accountNotificationSettings = accountNotificationSettings,
        channelIds = channelIds,
        unavailableGuilds = unavailableGuilds,
        privateChannels = privateChannels,
        sortedGuilds = sortedGuilds,
        guildJoinRequests = emptyMap(),
        pendingGuilds = emptyList(),
        guildIds = emptySet(),
        lurkingGuildIds = lurkingGuildIds,
        guildIdsWithActiveStageEvents = emptySet(),
        guildIdsWithActiveScheduledEvents = emptySet(),
        channels = channels,
        openFolderIds = openFolderIds,
        isNewUser = isNewUser,
        applicationStreams = emptyList(),
        allChannelPermissions = emptyMap(),
        geoRestrictedGuilds = emptyList(),
        isLeftPanelOpened = false,
        isOnHomeTab = true,
    )
}
