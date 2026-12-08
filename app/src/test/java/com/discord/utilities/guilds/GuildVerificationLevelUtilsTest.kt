package com.discord.utilities.guilds

import com.discord.api.guild.GuildFeature
import com.discord.api.guild.GuildVerificationLevel
import com.discord.api.role.GuildRole
import com.discord.api.utcdatetime.UtcDateTime
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.stores.StoreUser
import com.discord.utilities.time.Clock
import org.junit.Assert.assertEquals
import org.junit.Test

class GuildVerificationLevelUtilsTest {
    private val me = StoreUser.EMPTY_ME_USER.copy(id = 1L, isVerified = true)
    private val clock = object : Clock { override fun currentTimeMillis() = 1_800_000_000_000L }
    private val roles = mapOf(10L to GuildRole(1, "picked", 10L, 0, false, 0L, false, false, null, null, null))
    private val guild = Guild(id = 5L, verificationLevel = GuildVerificationLevel.HIGHEST)
    private val onboardingGuild = guild.copy(features = setOf(GuildFeature.GUILD_ONBOARDING_EVER_ENABLED))

    private fun member(joinedAt: Long, flags: Int = 0) =
        GuildMember(0, 0, listOf(10L), null, null, false, UtcDateTime(joinedAt), 5L, 1L, flags = flags)

    private fun level(guild: Guild, member: GuildMember?) = GuildVerificationLevelUtils.computeVerificationLevelTriggered(
        me, guild, member, guild.verificationLevel, 0L, clock, roles,
    )

    @Test
    fun `onboarding roles of a recent member do not bypass phone verification`() =
        assertEquals(GuildVerificationLevel.HIGHEST, level(onboardingGuild, member(1_700_000_000_000L)))

    @Test
    fun `roles still bypass outside onboarding or for members who joined before it`() {
        assertEquals(GuildVerificationLevel.NONE, level(guild, member(1_700_000_000_000L)))
        assertEquals(GuildVerificationLevel.NONE, level(onboardingGuild, member(1_600_000_000_000L)))
    }

    @Test
    fun `moderator verified member bypasses`() =
        assertEquals(GuildVerificationLevel.NONE, level(onboardingGuild, member(1_700_000_000_000L, flags = 1 shl 2)))
}
