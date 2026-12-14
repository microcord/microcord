package com.discord.utilities.message

import com.discord.api.channel.Channel
import com.discord.api.channel.ChannelRecipientNick
import com.discord.api.user.User
import com.discord.models.member.GuildMember
import com.discord.utilities.cache.SharedPreferencesProvider
import com.discord.utilities.feature.ClientPreferenceSnapshotTest.MemoryPreferences
import com.discord.utilities.feature.FeatureFlags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MessageUtilsTest {

    @Before fun setUp() = SharedPreferencesProvider.setInstanceForTesting(MemoryPreferences())

    @After fun tearDown() = SharedPreferencesProvider.setInstanceForTesting(null)

    @Test
    fun `compareMessages orders ids oldest first`() {
        assertTrue(MessageUtils.compareMessages(1L, 2L) < 0)
        assertTrue(MessageUtils.compareMessages(2L, 1L) > 0)
        assertEquals(0, MessageUtils.compareMessages(2L, 2L))
    }

    @Test
    fun `a null id sorts as the oldest possible message`() {
        assertTrue(MessageUtils.compareMessages(null, 1L) < 0)
        assertTrue(MessageUtils.compareMessages(1L, null) > 0)
        assertEquals(0, MessageUtils.compareMessages(null, null))
    }

    @Test
    fun `real snowflakes far apart do not overflow the comparison`() {
        val oldest = 0L
        val newest = Long.MAX_VALUE / 2
        assertTrue(MessageUtils.compareMessages(oldest, newest) < 0)
        assertTrue(MessageUtils.compareMessages(newest, oldest) > 0)
    }

    @Test
    fun `isNewer is true when the first id is the older one`() {
        // The reference's name is inverted: it answers "does 1 come before 2".
        assertTrue(MessageUtils.isNewer(1L, 2L))
        assertFalse(MessageUtils.isNewer(2L, 1L))
        assertFalse(MessageUtils.isNewer(2L, 2L))
    }

    @Test
    fun `the comparator sorts a list oldest first`() {
        val ids = listOf(30L, 10L, 20L)
        assertEquals(listOf(10L, 20L, 30L), ids.sortedWith(MessageUtils.SORT_BY_IDS_COMPARATOR))
    }

    @Test
    fun `private channels prefer friend nickname then display name then username`() {
        val user = User(1L, "ada", globalName = "Ada Display")
        val channel = channel(type = Channel.DM, guildId = 0L)

        assertEquals(
            mapOf(1L to "Countess"),
            MessageUtils.getNickOrUsernames(
                mentions = null, author = user, interactionUser = null,
                channel = channel, guildMembers = emptyMap(),
                friendNicknames = mapOf(1L to "Countess"),
            ),
        )
        assertEquals(
            mapOf(1L to "Ada Display"),
            MessageUtils.getNickOrUsernames(
                mentions = null, author = user, interactionUser = null,
                channel = channel, guildMembers = emptyMap(),
                friendNicknames = mapOf(1L to "  "),
            ),
        )
        assertEquals(
            mapOf(1L to "ada"),
            MessageUtils.getNickOrUsernames(
                mentions = null, author = User(1L, "ada"), interactionUser = null,
                channel = channel, guildMembers = emptyMap(),
                friendNicknames = emptyMap(),
            ),
        )
    }

    @Test
    fun `group dm channel nicks do not override friend nicknames or display names`() {
        val user = User(1L, "ada", globalName = "Ada Display")
        val group = channel(
            type = Channel.GROUP_DM, guildId = 0L,
            nicks = listOf(ChannelRecipientNick(1L, "Channel Nick")),
        )

        assertEquals(
            mapOf(1L to "Countess"),
            MessageUtils.getNickOrUsernames(
                null, user, null, group, emptyMap(),
                friendNicknames = mapOf(1L to "Countess"),
            ),
        )
        assertEquals(
            mapOf(1L to "Ada Display"),
            MessageUtils.getNickOrUsernames(
                null, user, null, group, emptyMap(),
                friendNicknames = emptyMap(),
            ),
        )
    }

    @Test
    fun `guilds use guild nickname and never the friend nickname`() {
        val user = User(1L, "ada", globalName = "Ada Display")
        val member = member(1L, "Server Name")
        val guild = channel(type = Channel.GUILD_TEXT, guildId = 77L)

        assertEquals(
            mapOf(1L to "Server Name"),
            MessageUtils.getNickOrUsernames(
                null, user, null, guild, mapOf(1L to member),
                friendNicknames = mapOf(1L to "Countess"),
            ),
        )

        FeatureFlags.setDisableServerProfilesEnabled(true)
        assertEquals(
            mapOf(1L to "Ada Display"),
            MessageUtils.getNickOrUsernames(
                null, user, null, guild, mapOf(1L to member),
                friendNicknames = mapOf(1L to "Countess"),
            ),
        )
    }

    private fun member(id: Long, nick: String?) = GuildMember(
        0, 0, null, nick, null, false, null, 1L, id, null,
    )

    private fun channel(
        type: Int,
        guildId: Long,
        nicks: List<ChannelRecipientNick>? = null,
    ) = Channel(
        topic = null, type = type, guildId = guildId, name = null, lastMessageId = 0,
        id = 10, ownerId = 0, recipientIds = null, recipients = null, position = 0,
        permissionOverwrites = null, userLimit = 0, bitrate = 0, icon = null,
        originChannelId = 0, applicationId = 0, nicks = nicks, nsfw = false, parentId = 0,
        memberListId = null, rateLimitPerUser = 0, defaultAutoArchiveDuration = null,
        rtcRegion = null, flags = null, guildHashes = null, availableTags = null,
        appliedTags = null, threadMetadata = null, messageCount = null, memberCount = null,
        memberIdsPreview = null, member = null,
    )
}
