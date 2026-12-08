package com.discord.widgets.servers.automod

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.discord.R
import com.discord.api.guild.automod.AutoModAction
import com.discord.api.guild.automod.AutoModRule
import com.discord.app.AppFragment
import com.discord.databinding.WidgetServerSettingsAutomodBinding
import com.discord.databinding.WidgetServerSettingsAutomodRuleRowBinding
import com.discord.i18n.i18nFormat
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.error.RestApiError
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.uri.UriHandler
import com.discord.widgets.chat.list.actions.MessageMenuGroup
import com.discord.widgets.settings.SettingsNavigation

/**
 * Manticord: the guild's AutoMod rules, after React Native's GuildSettingsAutoModeration. Member
 * profile rules sit under Members and message rules under Content; a type without a rule shows a
 * setup row, and keyword rules, which a guild may have several of, end with a "Create" row.
 */
class WidgetServerSettingsAutoMod : AppFragment(R.layout.widget_server_settings_automod) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private var _binding: WidgetServerSettingsAutomodBinding? = null
    private val binding get() = requireNotNull(_binding)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsAutomodBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.guild_settings_automod_title)
        binding.automodLearnMore.setOnClickListener { UriHandler.handle(it.context, HELP_URL) }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    /** Every return reloads, so a rule saved or deleted in the editor shows here at once. */
    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        val api = RestAPI.apiOrNull ?: return
        binding.automodError.isVisible = false
        api.getAutoModRules(guildId).restSubscribeOn().ui(this).subscribe(::render) { error ->
            _binding?.apply {
                automodLoading.isVisible = false
                automodError.isVisible = true
                automodError.text = RestApiError.from(error).displayString(root.context)
            }
        }
    }

    private fun render(rules: List<AutoModRule>) {
        val binding = _binding ?: return
        binding.automodLoading.isVisible = false
        renderSection(binding.automodSectionMembers, binding.automodMembers, AutoModRules.MEMBER_TYPES, rules)
        renderSection(binding.automodSectionContent, binding.automodContent, AutoModRules.CONTENT_TYPES, rules)
    }

    private fun renderSection(
        section: View,
        group: MessageMenuGroup,
        types: List<AutoModRules.TriggerConfig>,
        rules: List<AutoModRule>,
    ) {
        group.removeAllViews()
        types.forEach { config ->
            val ofType = rules.filter { it.triggerType == config.triggerType }.sortedBy { it.position ?: 0 }
            if (ofType.isEmpty()) {
                addSetupRow(group, config)
            } else {
                ofType.forEach { addRuleRow(group, config, it) }
                if (ofType.size < config.maxRules) addCreateRow(group, config, ofType.size)
            }
        }
        group.refresh()
        section.isVisible = group.childCount > 0
    }

    private fun row(group: ViewGroup) =
        WidgetServerSettingsAutomodRuleRowBinding.inflate(LayoutInflater.from(group.context), group, true)

    private fun addSetupRow(group: ViewGroup, config: AutoModRules.TriggerConfig) = row(group).apply {
        automodRuleIcon.setImageResource(config.icon)
        automodRuleTitle.setText(config.defaultName)
        automodRuleDescription.isVisible = true
        automodRuleDescription.setText(config.setupDescription)
        config.actions.forEach { addPill(automodRulePills, AutoModAction(it)) }
        automodRuleChevron.isVisible = false
        automodRuleSetup.isVisible = true
        // Keyword rules are made, not set up: a guild can have several.
        automodRuleSetup.setText(
            if (config.triggerType == AutoModRule.TRIGGER_KEYWORD) R.string.create else R.string.guild_automod_rule_setup_button,
        )
        val open = View.OnClickListener { openEditor(config.triggerType, 0L, 0) }
        root.setOnClickListener(open)
        automodRuleSetup.setOnClickListener(open)
    }

    private fun addRuleRow(group: ViewGroup, config: AutoModRules.TriggerConfig, rule: AutoModRule) = row(group).apply {
        val context = root.context
        automodRuleIcon.setImageResource(config.icon)
        val title = SpannableStringBuilder(rule.name)
        AutoModRules.countSuffix(context, rule)?.let { suffix ->
            val start = title.length
            title.append(' ').append(suffix)
            title.setSpan(RelativeSizeSpan(0.88f), start, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            title.setSpan(
                ForegroundColorSpan(ColorCompat.getThemedColor(context, R.attr.colorHeaderSecondary)),
                start, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        automodRuleTitle.text = title
        rule.actions.orEmpty()
            .sortedBy { config.actions.indexOf(it.type).let { index -> if (index < 0) Int.MAX_VALUE else index } }
            .forEach { addPill(automodRulePills, it) }
        automodRuleOff.isVisible = !rule.enabled
        root.setOnClickListener { openEditor(config.triggerType, rule.id, 0) }
    }

    private fun addCreateRow(group: ViewGroup, config: AutoModRules.TriggerConfig, existing: Int) = row(group).apply {
        automodRuleIcon.setImageResource(R.drawable.ic_menu_circle_plus)
        automodRuleTitle.text = root.context.i18nFormat(
            R.string.guild_automod_add_additional_rule, "ruleName" to root.context.getString(config.defaultName),
        )
        root.setOnClickListener { openEditor(config.triggerType, 0L, existing) }
    }

    private fun addPill(container: ViewGroup, action: AutoModAction) {
        val context = container.context
        val pill = LayoutInflater.from(context)
            .inflate(R.layout.widget_server_settings_automod_pill, container, false) as TextView
        pill.text = pillText(context, action)
        val icon = ContextCompat.getDrawable(context, pillIcon(action.type))?.mutate()
        val size = (16 * context.resources.displayMetrics.density).toInt()
        icon?.setBounds(0, 0, size, size)
        pill.setCompoundDrawablesRelative(icon, null, null, null)
        TextViewCompat.setCompoundDrawableTintList(
            pill, ColorStateList.valueOf(ColorCompat.getThemedColor(context, R.attr.colorTextMuted)),
        )
        container.addView(pill)
    }

    private fun openEditor(triggerType: Int, ruleId: Long, existing: Int) =
        WidgetServerSettingsAutoModRule.launch(requireContext(), guildId, triggerType, ruleId, existing)

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"

        /** Discord's AutoMod FAQ. */
        private const val HELP_URL = "https://support.discord.com/hc/articles/4421269296535"

        /** "block message", "send alert (#mod-log)", "time out member (5 mins)": the response, its detail in bold. */
        fun pillText(context: Context, action: AutoModAction): CharSequence {
            val text = SpannableStringBuilder(context.getString(pillLabel(action.type)))
            val detail = when (action.type) {
                AutoModAction.FLAG_TO_CHANNEL -> action.metadata?.channelId
                    ?.let { StoreStream.getChannels().getChannel(it)?.name }?.let { "#$it" }
                AutoModAction.USER_COMMUNICATION_DISABLED -> action.metadata?.durationSeconds
                    ?.let { seconds -> AutoModRules.TIMEOUT_DURATIONS.firstOrNull { it.first == seconds } }
                    ?.let { context.getString(it.second) }
                else -> null
            }
            if (detail != null) {
                text.append(" (")
                val start = text.length
                text.append(detail)
                text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.append(")")
            }
            return text
        }

        private fun pillLabel(type: Int) = when (type) {
            AutoModAction.FLAG_TO_CHANNEL -> R.string.automod_chip_send_alert
            AutoModAction.USER_COMMUNICATION_DISABLED -> R.string.automod_chip_timeout
            AutoModAction.QUARANTINE_USER -> R.string.automod_chip_block_interactions
            else -> R.string.automod_chip_block_message
        }

        fun pillIcon(type: Int) = when (type) {
            AutoModAction.FLAG_TO_CHANNEL -> R.drawable.ic_channel_text
            AutoModAction.USER_COMMUNICATION_DISABLED -> R.drawable.ic_clock_warning_24dp
            AutoModAction.QUARANTINE_USER -> R.drawable.ic_chat_x_24dp
            else -> R.drawable.ic_close_circle_grey_24dp
        }

        fun launch(context: Context, guildId: Long) = SettingsNavigation.launch(
            context,
            WidgetServerSettingsAutoMod::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId),
        )
    }
}
