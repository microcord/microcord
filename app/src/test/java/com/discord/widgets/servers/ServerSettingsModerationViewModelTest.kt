package com.discord.widgets.servers

import com.discord.api.guild.GuildExplicitContentFilter
import com.discord.api.guild.GuildFeature
import com.discord.api.guild.GuildNsfwLevel
import com.discord.api.guild.GuildVerificationLevel
import com.discord.models.guild.Guild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSettingsModerationViewModelTest {
    private val guild = Guild(id = 1, name = "Test Guild", ownerId = 7)

    @Test
    fun `missing or unauthorized guild closes moderation`() {
        assertEquals(
            ServerSettingsModerationViewModel.ViewState.Unauthorized,
            state(guild = null, canManage = true),
        )
        assertEquals(
            ServerSettingsModerationViewModel.ViewState.Unauthorized,
            state(guild = guild, canManage = false),
        )
    }

    @Test
    fun `loaded moderation preserves levels and community floor`() {
        val configured = guild.copy(
            verificationLevel = GuildVerificationLevel.HIGH,
            explicitContentFilter = GuildExplicitContentFilter.SOME,
        )
        val loaded = state(configured, canManage = true)
            as ServerSettingsModerationViewModel.ViewState.Loaded
        val community = state(
            guild.copy(features = setOf(GuildFeature.COMMUNITY)),
            canManage = true,
        ) as ServerSettingsModerationViewModel.ViewState.Loaded

        assertEquals(GuildVerificationLevel.HIGH, loaded.guild.verificationLevel)
        assertEquals(GuildExplicitContentFilter.SOME, loaded.guild.explicitContentFilter)
        assertFalse(loaded.isCommunity)
        assertTrue(community.isCommunity)
    }

    @Test
    fun `draft patches only the fields that differ from the guild`() {
        val configured = guild.copy(verificationLevel = GuildVerificationLevel.LOW)
        val draft = ServerSettingsModerationViewModel.Draft(
            verificationLevel = GuildVerificationLevel.LOW,
            explicitContentFilter = GuildExplicitContentFilter.ALL,
            ownerConfiguredContentLevel = GuildNsfwLevel.DEFAULT,
        )

        val body = draft.toUpdate(configured)!!

        assertNull(body.verificationLevel)
        assertEquals(GuildExplicitContentFilter.ALL, body.explicitContentFilter)
        // An unset owner level is DEFAULT, so picking DEFAULT again is no change.
        assertNull(body.ownerConfiguredContentLevel)
    }

    @Test
    fun `draft matching the guild has no changes`() {
        val draft = ServerSettingsModerationViewModel.Draft(verificationLevel = GuildVerificationLevel.NONE)
        assertNull(draft.toUpdate(guild))
        val loaded = ServerSettingsModerationViewModel.ViewState.Loaded(
            guild,
            draft = ServerSettingsModerationViewModel.Draft(
                ownerConfiguredContentLevel = GuildNsfwLevel.AGE_RESTRICTED,
            ),
        )
        assertTrue(loaded.hasChanges)
        assertTrue(loaded.isAgeRestricted)
    }

    private fun state(guild: Guild?, canManage: Boolean) =
        ServerSettingsModerationViewModel.toViewState(
            ServerSettingsModerationViewModel.StoreState(guild, canManage),
        )
}
