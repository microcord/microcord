package com.discord.stores

import com.discord.api.channel.Channel
import com.google.protobuf.BoolValue
import com.google.protobuf.UInt32Value
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings.FavoriteChannel
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings.FavoriteChannelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesTest {

    private val known = mutableMapOf(
        1L to channel(1L, Channel.GUILD_TEXT),
        2L to channel(2L, Channel.DM),
        3L to channel(3L, Channel.GUILD_VOICE),
    )

    private fun editor(map: Map<Long, FavoriteChannel> = emptyMap(), hidden: Set<Long> = emptySet(), limit: Int = 0) =
        Favorites.Editor(LinkedHashMap(map), known::get, { it.id !in hidden }, limit)

    @Test
    fun `parsing normalises empty nickname, root parent and visibility default`() {
        val proto = PreloadedUserSettings.newBuilder().apply {
            favoritesBuilder.putFavoriteChannels(1L, reference(position = 2, parentId = 9L, nickname = ""))
            favoritesBuilder.putFavoriteChannels(9L, category("Work", position = 1))
        }.build()

        val state = Favorites.stateOf(proto)

        assertTrue(state.guildEnabled)
        assertNull(state.entries.getValue(1L).nickname)
        assertEquals(9L, state.entries.getValue(1L).parentId)
        assertNull(state.entries.getValue(9L).parentId)
        assertEquals(listOf(9L), state.categories.map { it.id })
        val hidden = proto.toBuilder().apply { favoritesBuilder.guildVisible = BoolValue.of(false) }.build()
        assertFalse(Favorites.stateOf(hidden).guildEnabled)
        assertFalse(Favorites.stateOf(PreloadedUserSettings.getDefaultInstance()).guildEnabled)
    }

    @Test
    fun `adding appends after the highest position and records the channel type`() {
        val editor = editor(mapOf(1L to reference(position = 5)))

        val result = editor.add(listOf(1L, 2L, 3L), parentId = null)

        assertEquals(Favorites.AddResult(added = 2, limit = null), result)
        assertEquals(6, editor.channels.getValue(2L).position)
        assertEquals(7, editor.channels.getValue(3L).position)
        assertEquals(Channel.DM, editor.channels.getValue(2L).channelType.value)
    }

    @Test
    fun `a parent that is not a stored category is reset to uncategorised`() {
        val editor = editor(mapOf(9L to category("Work", position = 1)))

        editor.add(listOf(1L), parentId = 9L)
        editor.add(listOf(2L), parentId = 42L)

        assertEquals(9L, editor.channels.getValue(1L).parentId)
        assertEquals(Favorites.UNCATEGORIZED_PARENT_ID, editor.channels.getValue(2L).parentId)
    }

    @Test
    fun `cleaning drops unknown and hidden channels but keeps unloaded threads and categories`() {
        val thread = reference(position = 1).toBuilder().setChannelType(UInt32Value.of(Channel.PUBLIC_THREAD)).build()
        val editor = editor(
            mapOf(
                1L to reference(position = 1),
                3L to reference(position = 2),
                50L to reference(position = 3),
                51L to thread,
                9L to category("Work", position = 4),
            ),
            hidden = setOf(3L),
        )

        editor.clean()

        assertEquals(setOf(1L, 51L, 9L), editor.channels.keys)
        assertEquals(Channel.GUILD_TEXT, editor.channels.getValue(1L).channelType.value)
    }

    @Test
    fun `removing a category uncategorises its channels`() {
        val editor = editor(
            mapOf(
                9L to category("Work", position = 1),
                1L to reference(position = 2, parentId = 9L),
            ),
        )

        editor.remove(9L)

        assertEquals(setOf(1L), editor.channels.keys)
        assertEquals(Favorites.UNCATEGORIZED_PARENT_ID, editor.channels.getValue(1L).parentId)
    }

    @Test
    fun `the favorite limit stops channels but not categories`() {
        val editor = editor(mapOf(1L to reference(position = 1)), limit = 1)

        assertEquals(Favorites.AddResult(added = 0, limit = 1), editor.add(listOf(2L), parentId = null))
        assertNull(editor.addCategory(9L, "Work"))
        assertEquals(2, editor.channels.getValue(9L).position)
    }

    @Test
    fun `reordering channels renumbers each section from 1 and moves channels across categories`() {
        val editor = editor(
            mapOf(
                9L to category("Work", position = 1),
                1L to reference(position = 1),
                2L to reference(position = 2),
                3L to reference(position = 1, parentId = 9L),
            ),
        )

        // Drag DM 2 into Work above voice 3; text 1 stays alone at the top. 8 is no stored category.
        editor.reorderChannels(listOf(null to listOf(1L), 9L to listOf(2L, 3L), 8L to listOf(9L)))

        assertEquals(1, editor.channels.getValue(1L).position)
        assertEquals(0L, editor.channels.getValue(1L).parentId)
        assertEquals(1, editor.channels.getValue(2L).position)
        assertEquals(9L, editor.channels.getValue(2L).parentId)
        assertEquals(2, editor.channels.getValue(3L).position)
        assertEquals(9L, editor.channels.getValue(3L).parentId)
        // Categories are never reparented or renumbered by a channel reorder.
        assertEquals(category("Work", position = 1), editor.channels.getValue(9L))
    }

    @Test
    fun `reordering categories renumbers only categories`() {
        val editor = editor(
            mapOf(
                9L to category("Work", position = 1),
                8L to category("Games", position = 2),
                1L to reference(position = 7),
            ),
        )

        editor.reorderCategories(listOf(8L, 9L, 1L))

        assertEquals(1, editor.channels.getValue(8L).position)
        assertEquals(2, editor.channels.getValue(9L).position)
        assertEquals(7, editor.channels.getValue(1L).position)
    }

    @Test
    fun `channel order lists uncategorised favorites before each category in turn`() {
        val proto = PreloadedUserSettings.newBuilder().apply {
            favoritesBuilder.putFavoriteChannels(8L, category("Games", position = 2))
            favoritesBuilder.putFavoriteChannels(9L, category("Work", position = 1))
            favoritesBuilder.putFavoriteChannels(1L, reference(position = 1, parentId = 8L))
            favoritesBuilder.putFavoriteChannels(2L, reference(position = 2, parentId = 9L))
            favoritesBuilder.putFavoriteChannels(3L, reference(position = 5))
            favoritesBuilder.putFavoriteChannels(4L, reference(position = 1, parentId = 9L))
        }.build()

        assertEquals(listOf(3L, 4L, 2L, 1L), Favorites.stateOf(proto).orderedChannelIds)
    }

    private fun reference(position: Int, parentId: Long = 0L, nickname: String = ""): FavoriteChannel =
        FavoriteChannel.newBuilder()
            .setNickname(nickname)
            .setType(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_REFERENCE_ORIGINAL)
            .setPosition(position)
            .setParentId(parentId)
            .build()

    private fun category(name: String, position: Int): FavoriteChannel = FavoriteChannel.newBuilder()
        .setNickname(name)
        .setType(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY)
        .setPosition(position)
        .build()

    private fun channel(id: Long, type: Int) = Channel(
        topic = null,
        type = type,
        guildId = if (type == Channel.DM) 0L else 100L,
        name = "channel",
        lastMessageId = 0,
        id = id,
        ownerId = 0,
        recipientIds = null,
        recipients = null,
        position = 0,
        permissionOverwrites = null,
        userLimit = 0,
        bitrate = 0,
        icon = null,
        originChannelId = 0,
        applicationId = 0,
        nicks = null,
        nsfw = false,
        parentId = 0,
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
}
