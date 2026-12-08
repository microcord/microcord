package com.discord.widgets.channels

import com.discord.api.channel.Channel
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetCreateChannelTest {
    @Test
    fun `text-like names are sanitized like React Native`() {
        assertEquals("my-cool-channel", CreateChannelRules.sanitizeName("  My Cool~~Channel"))
        assertEquals("whats-up", CreateChannelRules.sanitizeName("What's up!?{}"))
        assertEquals("forum-a", CreateChannelRules.normalizeName("Forum A", Channel.GUILD_FORUM))
        assertEquals("Voice Lounge", CreateChannelRules.normalizeName("Voice Lounge", Channel.GUILD_VOICE))
        assertEquals("My Category", CreateChannelRules.normalizeName("My Category", Channel.CATEGORY))
    }

    @Test
    fun `type rows follow community, monetization and stage gating`() {
        val plain = CreateChannelRules.channelTypes(emptySet(), canCreateStage = false, isPrivate = false)
        assertEquals(listOf(Channel.GUILD_TEXT, Channel.GUILD_VOICE, Channel.GUILD_FORUM), plain)

        val community = setOf(GuildFeature.COMMUNITY, GuildFeature.CREATOR_MONETIZABLE)
        assertEquals(
            listOf(
                Channel.GUILD_TEXT,
                Channel.GUILD_VOICE,
                Channel.GUILD_FORUM,
                Channel.GUILD_MEDIA,
                Channel.GUILD_ANNOUNCEMENT,
                Channel.GUILD_STAGE_VOICE,
            ),
            CreateChannelRules.channelTypes(community, canCreateStage = true, isPrivate = false),
        )
        assertFalse(Channel.GUILD_STAGE_VOICE in CreateChannelRules.channelTypes(community, true, isPrivate = true))
        assertFalse(
            Channel.GUILD_ANNOUNCEMENT in
                CreateChannelRules.channelTypes(community, true, false, announcementAllowed = false),
        )
        assertTrue(CreateChannelRules.canCreateStage(setOf(GuildFeature.COMMUNITY), isOwner = true, guildPermissions = 0L))
        assertFalse(CreateChannelRules.canCreateStage(setOf(GuildFeature.COMMUNITY), false, Permission.MANAGE_CHANNELS))
        assertFalse(CreateChannelRules.canCreateStage(emptySet(), true, null))
    }

    @Test
    fun `private creation needs view and, for vocal types, connect`() {
        assertTrue(CreateChannelRules.canCreatePrivate(Channel.GUILD_TEXT, canView = true, canConnect = false))
        assertFalse(CreateChannelRules.canCreatePrivate(Channel.GUILD_VOICE, canView = true, canConnect = false))
        assertFalse(CreateChannelRules.canCreatePrivate(Channel.CATEGORY, canView = false, canConnect = true))
        assertTrue(CreateChannelRules.canCreatePrivate(Channel.GUILD_FORUM, canView = false, canConnect = false))
    }

    @Test
    fun `public channel sends no overwrites`() {
        assertEquals(
            emptyList<Any>(),
            CreateChannelRules.permissionOverwrites(1L, Channel.GUILD_TEXT, false, setOf(2L), emptySet(), 9L),
        )
    }

    @Test
    fun `private text channel denies everyone and allows picks and the creator`() {
        val overwrites = CreateChannelRules.permissionOverwrites(
            guildId = 1L,
            type = Channel.GUILD_TEXT,
            isPrivate = true,
            roleIds = linkedSetOf(2L, 1L),
            memberIds = linkedSetOf(5L),
            selfId = 9L,
        )

        assertEquals(listOf("1", "2", "5", "9"), overwrites.map { it.id })
        assertEquals(listOf(0, 0, 1, 1), overwrites.map { it.type })
        assertEquals(listOf(Permission.VIEW_CHANNEL, 0L, 0L, 0L), overwrites.map { it.deny })
        assertEquals(listOf(0L, Permission.VIEW_CHANNEL, Permission.VIEW_CHANNEL, Permission.VIEW_CHANNEL), overwrites.map { it.allow })
    }

    @Test
    fun `private voice channel withholds view and connect`() {
        val access = Permission.VIEW_CHANNEL or Permission.CONNECT
        val overwrites = CreateChannelRules.permissionOverwrites(1L, Channel.GUILD_VOICE, true, setOf(2L), emptySet(), null)

        assertEquals(listOf(access, 0L), overwrites.map { it.deny })
        assertEquals(listOf(0L, access), overwrites.map { it.allow })
    }
}
