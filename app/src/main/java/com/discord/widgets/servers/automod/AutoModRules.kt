package com.discord.widgets.servers.automod

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.discord.R
import com.discord.api.guild.automod.AutoModAction
import com.discord.api.guild.automod.AutoModRule
import com.discord.api.guild.automod.AutoModTriggerMetadata
import com.discord.i18n.i18nFormat
import com.discord.restapi.RestAPIParams

/**
 * Manticord: what React Native's AutoMod settings know about each trigger type — section, limits,
 * default rule, allowed responses — and the rule checks it runs before saving. 126.21 has no AutoMod
 * settings; this follows the React Native client (`modules/guild_automod`).
 */
object AutoModRules {
    /** One trigger type as the settings present it. */
    data class TriggerConfig(
        val triggerType: Int,
        val eventType: Int,
        val maxRules: Int,
        /** The responses a rule of this type may use, in the order React Native lists them. */
        val actions: List<Int>,
        @StringRes val defaultName: Int,
        @StringRes val setupDescription: Int,
        @DrawableRes val icon: Int,
    )

    private val BLOCK_ALERT_TIMEOUT = listOf(
        AutoModAction.BLOCK_MESSAGE, AutoModAction.FLAG_TO_CHANNEL, AutoModAction.USER_COMMUNICATION_DISABLED,
    )
    private val BLOCK_ALERT = listOf(AutoModAction.BLOCK_MESSAGE, AutoModAction.FLAG_TO_CHANNEL)

    val USER_PROFILE = TriggerConfig(
        AutoModRule.TRIGGER_USER_PROFILE, AutoModRule.EVENT_GUILD_MEMBER_JOIN_OR_UPDATE, 1,
        listOf(AutoModAction.QUARANTINE_USER, AutoModAction.FLAG_TO_CHANNEL),
        R.string.guild_automod_user_profile_filter_name, R.string.automod_setup_user_profile, R.drawable.ic_members_24dp,
    )

    /** The "Members" section. */
    val MEMBER_TYPES = listOf(USER_PROFILE)

    /** The "Content" section, in React Native's order. */
    val CONTENT_TYPES = listOf(
        TriggerConfig(
            AutoModRule.TRIGGER_MENTION_SPAM, AutoModRule.EVENT_MESSAGE_SEND, 1, BLOCK_ALERT_TIMEOUT,
            R.string.guild_automod_mention_spam_filter_name, R.string.automod_setup_mention_spam, R.drawable.ic_mentions_white_24dp,
        ),
        TriggerConfig(
            AutoModRule.TRIGGER_ML_SPAM, AutoModRule.EVENT_MESSAGE_SEND, 1, BLOCK_ALERT,
            R.string.automod_name_ml_spam, R.string.automod_setup_ml_spam, R.drawable.ic_automod_24dp,
        ),
        TriggerConfig(
            AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST, AutoModRule.EVENT_MESSAGE_SEND, 1, BLOCK_ALERT,
            R.string.guild_automod_default_keyword_list_filter_name, R.string.automod_setup_default_keyword_list,
            R.drawable.ic_menu_24dp,
        ),
        TriggerConfig(
            AutoModRule.TRIGGER_KEYWORD, AutoModRule.EVENT_MESSAGE_SEND, 6, BLOCK_ALERT_TIMEOUT,
            R.string.automod_name_keyword, R.string.automod_setup_keyword, R.drawable.ic_list_plus_24dp,
        ),
    )

    fun config(triggerType: Int) = (MEMBER_TYPES + CONTENT_TYPES).firstOrNull { it.triggerType == triggerType }

    const val MAX_KEYWORDS = 1000
    const val MAX_KEYWORD_LENGTH = 60
    const val MAX_REGEXES = 10
    const val MAX_REGEX_LENGTH = 260
    const val MAX_ALLOW_LIST_KEYWORD = 100
    const val MAX_ALLOW_LIST_PRESET = 1000
    const val MAX_NAME_LENGTH = 100
    const val MAX_CUSTOM_MESSAGE_LENGTH = 300
    const val MENTION_LIMIT_MIN = 1
    const val MENTION_LIMIT_MAX = 50
    const val MENTION_LIMIT_DEFAULT = 20

    /** Timeout choices in seconds, with their labels. */
    val TIMEOUT_DURATIONS = listOf(
        60 to R.string.automod_duration_60s,
        300 to R.string.automod_duration_5m,
        600 to R.string.automod_duration_10m,
        3600 to R.string.automod_duration_1h,
        86400 to R.string.automod_duration_1d,
        604800 to R.string.automod_duration_1w,
    )

    /** A new rule of [config]'s type, as React Native seeds the editor from a setup row. */
    fun newRule(context: Context, guildId: Long, config: TriggerConfig, existing: Int): AutoModRule {
        val name = context.getString(config.defaultName).let { if (existing > 0) "$it ${existing + 1}" else it }
        val metadata = when (config.triggerType) {
            AutoModRule.TRIGGER_MENTION_SPAM -> AutoModTriggerMetadata(mentionTotalLimit = MENTION_LIMIT_DEFAULT)
            AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST -> AutoModTriggerMetadata(
                presets = listOf(AutoModRule.PRESET_PROFANITY, AutoModRule.PRESET_SEXUAL_CONTENT, AutoModRule.PRESET_SLURS),
            )
            else -> AutoModTriggerMetadata()
        }
        return AutoModRule(
            guildId = guildId,
            name = name,
            eventType = config.eventType,
            triggerType = config.triggerType,
            triggerMetadata = metadata,
            actions = listOf(AutoModAction(config.actions.first())),
            enabled = true,
        )
    }

    /** "(6 words)" or "(0 words, 2 regexes)" after a keyword rule's name; nothing for other types. */
    fun countSuffix(context: Context, rule: AutoModRule): String? {
        if (rule.triggerType != AutoModRule.TRIGGER_KEYWORD) return null
        val words = rule.triggerMetadata?.keywordFilter.orEmpty().size
        val regexes = rule.triggerMetadata?.regexPatterns.orEmpty().size
        return if (regexes > 0) {
            context.i18nFormat(R.string.automod_word_regex_count, "words" to words, "regexes" to regexes)
        } else {
            context.i18nFormat(R.string.automod_word_count, "words" to words)
        }
    }

    /** Splits a keyword text area on commas and new lines, trimmed, deduplicated and sorted. */
    fun parseKeywords(text: String): List<String> =
        text.split(',', '\n').map(String::trim).filter(String::isNotEmpty).distinct().sorted()

    /** Regex patterns go one per line and keep their order; commas are part of a pattern. */
    fun parseRegexes(text: String): List<String> =
        text.split('\n').map(String::trim).filter(String::isNotEmpty).distinct()

    /** The first problem that keeps [rule] from saving, or null when it can be saved. */
    fun validate(context: Context, rule: AutoModRule): String? {
        val metadata = rule.triggerMetadata ?: AutoModTriggerMetadata()
        val keywords = metadata.keywordFilter.orEmpty()
        val regexes = metadata.regexPatterns.orEmpty()
        return when {
            rule.name.isBlank() -> context.getString(R.string.automod_name_error)
            rule.triggerType == AutoModRule.TRIGGER_KEYWORD && keywords.isEmpty() && regexes.isEmpty() ->
                context.getString(R.string.automod_keyword_or_regex_error)
            keywords.size > MAX_KEYWORDS ->
                context.i18nFormat(R.string.guild_automod_keyword_error_too_many_keywords, "limit" to MAX_KEYWORDS)
            keywords.any { it.length > MAX_KEYWORD_LENGTH } -> context.i18nFormat(
                R.string.guild_automod_keyword_error_invalid_keyword_length,
                "keyword" to keywords.first { it.length > MAX_KEYWORD_LENGTH }, "min" to 1, "max" to MAX_KEYWORD_LENGTH,
            )
            regexes.size > MAX_REGEXES -> context.i18nFormat(R.string.automod_too_many_regexes, "limit" to MAX_REGEXES)
            regexes.any { it.length > MAX_REGEX_LENGTH } -> context.i18nFormat(
                R.string.automod_invalid_regex_length, "pattern" to regexes.first { it.length > MAX_REGEX_LENGTH },
            )
            rule.triggerType == AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST && metadata.presets.isNullOrEmpty() ->
                context.getString(R.string.automod_no_presets_error)
            rule.triggerType == AutoModRule.TRIGGER_MENTION_SPAM &&
                (metadata.mentionTotalLimit ?: 0) !in MENTION_LIMIT_MIN..MENTION_LIMIT_MAX ->
                context.getString(R.string.automod_mention_limit_error)
            rule.actions.isNullOrEmpty() -> context.getString(R.string.guild_automod_error_no_actions)
            rule.actions.any { it.type == AutoModAction.FLAG_TO_CHANNEL && it.metadata?.channelId == null } ->
                context.getString(R.string.guild_automod_actions_flag_to_channel_modal_error_no_channel)
            else -> null
        }
    }

    /** The request for [rule]; a rule already on the server may not change its trigger type. */
    fun body(rule: AutoModRule, isNew: Boolean) = RestAPIParams.AutoModRuleBody(
        name = rule.name.trim(),
        eventType = rule.eventType,
        triggerType = rule.triggerType.takeIf { isNew },
        triggerMetadata = rule.triggerMetadata ?: AutoModTriggerMetadata(),
        // Responses go in React Native's order, whatever order they were picked in.
        actions = rule.actions.orEmpty().sortedBy { action ->
            config(rule.triggerType)?.actions?.indexOf(action.type)?.takeIf { it >= 0 } ?: Int.MAX_VALUE
        },
        enabled = rule.enabled,
        exemptRoles = rule.exemptRoles.orEmpty(),
        exemptChannels = rule.exemptChannels.orEmpty(),
    )
}
