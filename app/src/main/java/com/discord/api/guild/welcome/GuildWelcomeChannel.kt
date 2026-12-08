package com.discord.api.guild.welcome

import com.discord.utilities.persister.CachedFormat

@CachedFormat
data class GuildWelcomeChannel(
    val channelId: Long,
    val description: String,
    val emojiId: Long?,
    val emojiName: String?,
)
