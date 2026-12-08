package com.discord.api.user

import com.discord.utilities.persister.CachedFormat
import java.io.Serializable

/** Pinned on the account's first purchase; payouts follow it. */
@CachedFormat
data class UserStoreCountry(
    val country: String,
    val setAt: String? = null,
    val isLocked: Boolean = false,
) : Serializable
