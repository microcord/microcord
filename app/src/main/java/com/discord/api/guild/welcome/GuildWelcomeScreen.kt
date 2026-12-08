package com.discord.api.guild.welcome

import com.discord.utilities.persister.CachedFormat

@CachedFormat
data class GuildWelcomeScreen(
    val description: String?,
    val welcomeChannels: List<GuildWelcomeChannel>?,
)
