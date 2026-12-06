package com.discord.api.guild.automod

/**
 * Manticord: an AutoMod rule, `GET /guilds/{id}/auto-moderation/rules`. 126.21 predates AutoMod
 * settings; fields and enum values follow the React Native client's API converters.
 */
data class AutoModRule(
    val id: Long = 0L,
    val guildId: Long = 0L,
    val name: String = "",
    val creatorId: Long = 0L,
    val eventType: Int = EVENT_MESSAGE_SEND,
    val triggerType: Int = TRIGGER_KEYWORD,
    val triggerMetadata: AutoModTriggerMetadata? = null,
    val actions: List<AutoModAction>? = null,
    val enabled: Boolean = false,
    val exemptRoles: List<Long>? = null,
    val exemptChannels: List<Long>? = null,
    val position: Int? = null,
) {
    companion object {
        const val EVENT_MESSAGE_SEND = 1
        const val EVENT_GUILD_MEMBER_JOIN_OR_UPDATE = 2

        const val TRIGGER_KEYWORD = 1
        const val TRIGGER_SPAM_LINK = 2
        const val TRIGGER_ML_SPAM = 3
        const val TRIGGER_DEFAULT_KEYWORD_LIST = 4
        const val TRIGGER_MENTION_SPAM = 5
        const val TRIGGER_USER_PROFILE = 6
        const val TRIGGER_SERVER_POLICY = 7
        const val TRIGGER_APPLICATION = 8

        const val PRESET_PROFANITY = 1
        const val PRESET_SEXUAL_CONTENT = 2
        const val PRESET_SLURS = 3
    }
}

data class AutoModTriggerMetadata(
    val keywordFilter: List<String>? = null,
    val regexPatterns: List<String>? = null,
    val allowList: List<String>? = null,
    val presets: List<Int>? = null,
    val mentionTotalLimit: Int? = null,
    val mentionRaidProtectionEnabled: Boolean? = null,
)

data class AutoModAction(
    val type: Int,
    val metadata: AutoModActionMetadata? = null,
) {
    companion object {
        const val BLOCK_MESSAGE = 1
        const val FLAG_TO_CHANNEL = 2
        const val USER_COMMUNICATION_DISABLED = 3
        const val QUARANTINE_USER = 4
    }
}

data class AutoModActionMetadata(
    val channelId: Long? = null,
    val durationSeconds: Int? = null,
    val customMessage: String? = null,
)
