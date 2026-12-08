package com.discord.api.user

import com.discord.utilities.persister.CachedFormat
import java.io.Serializable

@CachedFormat
data class PrimaryGuild(
    val identityEnabled: Boolean?,
    val identityGuildId: Long?,
    val tag: String?,
    val badge: String?,
) : Serializable
