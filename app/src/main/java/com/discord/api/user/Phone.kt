package com.discord.api.user

import com.discord.utilities.persister.CachedFormat

@CachedFormat
sealed class Phone {
    data object NoPhoneNumber : Phone()
    @CachedFormat
    data class PhoneNumber(val number: String) : Phone()
}
