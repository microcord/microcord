package com.discord.widgets.servers

import com.discord.api.guild.GuildFeature
import com.discord.models.guild.Guild
import com.discord.nullserializable.NullSerializable
import com.discord.widgets.servers.WidgetServerSettingsOverview.Companion.SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATIONS
import com.discord.widgets.servers.WidgetServerSettingsOverview.Companion.SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS
import com.discord.widgets.servers.WidgetServerSettingsOverview.Companion.SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE
import com.discord.widgets.servers.WidgetServerSettingsOverview.Companion.SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES
import com.discord.widgets.servers.WidgetServerSettingsOverview.Companion.SYSTEM_CHANNEL_SUPPRESS_VOICE_SESSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetServerSettingsOverviewTest {
    private val guild = Guild(id = 1, name = "Test Guild", ownerId = 7, description = "about")

    @Test
    fun `untouched form sends an empty patch`() {
        val update = build(name = " Test Guild ", description = "about ")

        assertNull(update.name)
        assertNull(update.description)
        assertNull(update.systemChannelFlags)
        assertNull(update.icon)
        assertNull(update.banner)
    }

    @Test
    fun `edits carry only the changed fields`() {
        val update = build(
            name = "Renamed",
            description = "",
            banner = NullSerializable.Null(),
            splash = NullSerializable.Value("data:image/png;base64,AA"),
        )

        assertEquals("Renamed", update.name)
        assertEquals("", update.description)
        assertEquals(NullSerializable.Null<String>(), update.banner)
        assertEquals(NullSerializable.Value("data:image/png;base64,AA"), update.splash)
        assertNull(update.icon)
    }

    @Test
    fun `switches flip suppression bits and keep unrendered ones`() {
        val unrendered = 1 shl 7
        val current = SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATIONS or unrendered
        val flags = WidgetServerSettingsOverview.applySystemChannelFlags(
            current,
            mapOf(
                SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATIONS to true,
                SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS to false,
            ),
        )

        assertEquals(SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS or unrendered, flags)
        assertEquals(
            SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS,
            build(messagesEnabled = mapOf(SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS to false)).systemChannelFlags,
        )
    }

    @Test
    fun `role subscription switches need monetization or their bit`() {
        val plain = WidgetServerSettingsOverview.visibleSystemChannelFlags(0, isCreatorMonetizable = false)
        assertFalse(SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE in plain)
        assertFalse(SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES in plain)
        assertTrue(SYSTEM_CHANNEL_SUPPRESS_VOICE_SESSION in plain)

        val withBit = WidgetServerSettingsOverview.visibleSystemChannelFlags(
            SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE,
            isCreatorMonetizable = false,
        )
        assertTrue(SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE in withBit)
        assertFalse(SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES in withBit)

        assertEquals(7, WidgetServerSettingsOverview.visibleSystemChannelFlags(0, isCreatorMonetizable = true).size)
    }

    @Test
    fun `afk timeout falls back to five minutes like react native`() {
        assertEquals(900, WidgetServerSettingsOverview.modernAfkTimeout(900, hasAfkChannel = true))
        assertEquals(300, WidgetServerSettingsOverview.modernAfkTimeout(900, hasAfkChannel = false))
        assertEquals(300, WidgetServerSettingsOverview.modernAfkTimeout(120, hasAfkChannel = true))
    }

    @Test
    fun `banner and splash rows follow their guild features`() {
        assertFalse(guild.canHaveBanner())
        assertFalse(guild.canHaveSplash())
        val boosted = guild.copy(features = setOf(GuildFeature.BANNER, GuildFeature.INVITE_SPLASH))
        assertTrue(boosted.canHaveBanner())
        assertTrue(boosted.canHaveSplash())
    }

    private fun build(
        name: String = guild.name,
        description: String = guild.description.orEmpty(),
        messagesEnabled: Map<Int, Boolean> = emptyMap(),
        banner: NullSerializable<String>? = null,
        splash: NullSerializable<String>? = null,
    ) = WidgetServerSettingsOverview.buildUpdate(
        guild = guild,
        name = name,
        description = description,
        messagesEnabled = messagesEnabled,
        afkChannelId = null,
        afkTimeout = null,
        systemChannelId = null,
        defaultMessageNotifications = null,
        premiumProgressBarEnabled = null,
        icon = null,
        splash = splash,
        banner = banner,
    )
}
