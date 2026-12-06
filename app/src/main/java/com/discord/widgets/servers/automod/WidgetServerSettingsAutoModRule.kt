package com.discord.widgets.servers.automod

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.setFragmentResultListener
import com.discord.R
import com.discord.api.guild.GuildFeature
import com.discord.api.guild.automod.AutoModAction
import com.discord.api.guild.automod.AutoModActionMetadata
import com.discord.api.guild.automod.AutoModRule
import com.discord.api.guild.automod.AutoModTriggerMetadata
import com.discord.app.AppFragment
import com.discord.databinding.WidgetServerSettingsAutomodRuleBinding
import com.discord.i18n.i18nFormat
import com.discord.stores.StoreStream
import com.discord.utilities.error.RestApiError
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.WidgetChannelSelector
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.settings.SettingsNavigation

/**
 * Manticord: creates or edits one AutoMod rule, after React Native's GuildSettingsAutomodRule: its
 * name and switch, the trigger settings its type has, the responses, and the roles and channels it
 * ignores. Save appears once something changed; leaving with unsaved changes asks first.
 */
class WidgetServerSettingsAutoModRule : AppFragment(R.layout.widget_server_settings_automod_rule) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private val triggerType get() = mostRecentIntent.getIntExtra(EXTRA_TRIGGER_TYPE, AutoModRule.TRIGGER_KEYWORD)
    private val ruleId get() = mostRecentIntent.getLongExtra(EXTRA_RULE_ID, 0L)
    private val isNew get() = ruleId == 0L
    private val config get() = requireNotNull(AutoModRules.config(triggerType))

    private var _binding: WidgetServerSettingsAutomodRuleBinding? = null
    private val binding get() = requireNotNull(_binding)

    /** The rule as saved (or as a new one starts), and as edited. */
    private var original: AutoModRule? = null
    private var draft: AutoModRule? = null
    private var saving = false
    private var leaving = false

    /** Set while views are being filled from [draft], so their listeners do not write it back. */
    private var rendering = false

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsAutomodRuleBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()?.setNavigationOnClickListener {
            if (!handleBackPress()) appActivity?.onBackPressed()
        }
        setActionBarTitle(if (isNew) config.defaultName else R.string.guild_automod_edit_rule)
        setActionBarOptionsMenu(R.menu.menu_automod_rule, onSelected = { if (it.itemId == R.id.menu_automod_rule_save) save() })
        setOnBackPressed(::handleBackPress)
        bindListeners()
        registerResults()

        val restored = draft
        if (restored != null) {
            showForm(restored)
        } else if (isNew) {
            val rule = AutoModRules.newRule(requireContext(), guildId, config, mostRecentIntent.getIntExtra(EXTRA_EXISTING, 0))
            original = rule
            showForm(rule)
        } else {
            load()
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun load() {
        val api = RestAPI.apiOrNull ?: return
        api.getAutoModRules(guildId).restSubscribeOn().ui(this).subscribe({ rules ->
            val rule = rules.firstOrNull { it.id == ruleId }
            if (rule == null) {
                showError(getString(R.string.default_failure_to_perform_action_message))
            } else {
                original = rule
                showForm(rule)
            }
        }, { showError(RestApiError.from(it).displayString(requireContext())) })
    }

    private fun showForm(rule: AutoModRule) {
        draft = rule
        val binding = _binding ?: return
        binding.automodRuleLoading.isVisible = false
        binding.automodRuleForm.isVisible = true
        rendering = true
        binding.automodRuleName.editText?.setText(rule.name)
        rendering = false
        render()
    }

    private fun showError(message: String) {
        val binding = _binding ?: return
        binding.automodRuleLoading.isVisible = false
        binding.automodRuleError.isVisible = true
        binding.automodRuleError.text = message
        binding.automodRuleScroll.scrollTo(0, 0)
    }

    /** Fills every view from [draft]; the name field is only filled once, as the user types into it. */
    private fun render() {
        val rule = draft ?: return
        val binding = _binding ?: return
        val context = requireContext()
        val metadata = rule.triggerMetadata ?: AutoModTriggerMetadata()
        rendering = true

        binding.automodRuleEnabled.setChecked(rule.enabled)

        val type = rule.triggerType
        val lists = type == AutoModRule.TRIGGER_KEYWORD || type == AutoModRule.TRIGGER_USER_PROFILE
        binding.automodRuleTriggerLabel.isVisible = type == AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST ||
            type == AutoModRule.TRIGGER_MENTION_SPAM
        binding.automodRuleTriggerLabel.setText(
            if (type == AutoModRule.TRIGGER_MENTION_SPAM) R.string.automod_mention_limits
            else R.string.guild_automod_default_keyword_list_trigger_description,
        )
        binding.automodRuleMlSpam.isVisible = type == AutoModRule.TRIGGER_ML_SPAM
        binding.automodRulePresets.isVisible = type == AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST
        binding.automodRuleMentions.isVisible = type == AutoModRule.TRIGGER_MENTION_SPAM
        binding.automodRuleLists.isVisible = lists || type == AutoModRule.TRIGGER_DEFAULT_KEYWORD_LIST
        binding.automodRuleKeywords.isVisible = lists
        binding.automodRuleRegexes.isVisible = lists
        binding.automodRuleAllow.isVisible = true

        val presets = metadata.presets.orEmpty()
        binding.automodRulePresetProfanity.setChecked(AutoModRule.PRESET_PROFANITY in presets)
        binding.automodRulePresetSexual.setChecked(AutoModRule.PRESET_SEXUAL_CONTENT in presets)
        binding.automodRulePresetSlurs.setChecked(AutoModRule.PRESET_SLURS in presets)
        val limit = metadata.mentionTotalLimit?.toString().orEmpty()
        if (binding.automodRuleMentionLimit.text.toString() != limit) binding.automodRuleMentionLimit.setText(limit)
        binding.automodRuleMentionRaid.setChecked(metadata.mentionRaidProtectionEnabled == true)
        binding.automodRuleKeywordsValue.text = countOrNone(metadata.keywordFilter)
        binding.automodRuleRegexesValue.text = countOrNone(metadata.regexPatterns)
        binding.automodRuleAllowValue.text = countOrNone(metadata.allowList)

        renderActions(rule)

        val profile = type == AutoModRule.TRIGGER_USER_PROFILE
        binding.automodRuleExemptLabel.setText(if (profile) R.string.automod_exempt_roles_title else R.string.automod_exempt_title)
        binding.automodRuleExemptChannels.isVisible = !profile
        val roles = StoreStream.getGuilds().getRoles()[guildId].orEmpty()
        binding.automodRuleExemptRolesValue.text = rule.exemptRoles.orEmpty()
            .mapNotNull { roles[it]?.name }.joinToString().ifEmpty { context.getString(R.string.none) }
        binding.automodRuleExemptChannelsValue.text = rule.exemptChannels.orEmpty()
            .mapNotNull { StoreStream.getChannels().getChannel(it)?.name }.joinToString()
            .ifEmpty { context.getString(R.string.none) }

        binding.automodRuleDeleteGroup.isVisible = !isNew
        rendering = false
        appActivity?.toolbar?.menu?.findItem(R.id.menu_automod_rule_save)?.isVisible = isNew || rule != original
    }

    private fun renderActions(rule: AutoModRule) {
        val binding = _binding ?: return
        val context = requireContext()
        val allowed = config.actions
        fun bind(row: CheckedSetting, type: Int, subtext: CharSequence?) {
            row.isVisible = type in allowed
            row.setChecked(action(type) != null)
            row.setSubtext(subtext)
        }
        val block = action(AutoModAction.BLOCK_MESSAGE)
        bind(binding.automodRuleActionBlock, AutoModAction.BLOCK_MESSAGE, context.getString(R.string.guild_automod_actions_block_message_description))
        binding.automodRuleCustomMessage.isVisible = block != null
        binding.automodRuleCustomMessageValue.text =
            block?.metadata?.customMessage?.takeIf(String::isNotBlank) ?: context.getString(R.string.none)

        val alert = action(AutoModAction.FLAG_TO_CHANNEL)
        bind(
            binding.automodRuleActionAlert, AutoModAction.FLAG_TO_CHANNEL,
            if (alert != null) WidgetServerSettingsAutoMod.pillText(context, alert)
            else context.getString(R.string.guild_automod_actions_flag_to_channel_description),
        )
        val timeout = action(AutoModAction.USER_COMMUNICATION_DISABLED)
        bind(
            binding.automodRuleActionTimeout, AutoModAction.USER_COMMUNICATION_DISABLED,
            timeout?.let { WidgetServerSettingsAutoMod.pillText(context, it) },
        )
        bind(binding.automodRuleActionQuarantine, AutoModAction.QUARANTINE_USER, null)
        binding.automodRuleActions.refresh()
    }

    private fun countOrNone(values: List<String>?) =
        values?.size?.takeIf { it > 0 }?.toString() ?: getString(R.string.none)

    private fun action(type: Int) = draft?.actions?.firstOrNull { it.type == type }

    private fun update(transform: AutoModRule.() -> AutoModRule) {
        if (rendering) return
        draft = draft?.transform() ?: return
        render()
    }

    private fun updateMetadata(transform: AutoModTriggerMetadata.() -> AutoModTriggerMetadata) =
        update { copy(triggerMetadata = (triggerMetadata ?: AutoModTriggerMetadata()).transform()) }

    private fun withAction(type: Int, metadata: AutoModActionMetadata?) =
        update { copy(actions = actions.orEmpty().filter { it.type != type } + AutoModAction(type, metadata)) }

    private fun withoutAction(type: Int) = update { copy(actions = actions.orEmpty().filter { it.type != type }) }

    private fun togglePreset(preset: Int, on: Boolean) = updateMetadata {
        copy(presets = (presets.orEmpty() - preset + listOfNotNull(preset.takeIf { on })).sorted())
    }

    private fun bindListeners() {
        val binding = binding
        binding.automodRuleName.editText?.doAfterTextChanged { text -> update { copy(name = text?.toString().orEmpty()) } }
        binding.automodRuleEnabled.setOnCheckedListener { checked -> update { copy(enabled = checked) } }
        binding.automodRulePresetProfanity.setOnCheckedListener { togglePreset(AutoModRule.PRESET_PROFANITY, it) }
        binding.automodRulePresetSexual.setOnCheckedListener { togglePreset(AutoModRule.PRESET_SEXUAL_CONTENT, it) }
        binding.automodRulePresetSlurs.setOnCheckedListener { togglePreset(AutoModRule.PRESET_SLURS, it) }
        binding.automodRuleMentionLimit.doAfterTextChanged { text ->
            updateMetadata { copy(mentionTotalLimit = text?.toString()?.toIntOrNull()) }
        }
        binding.automodRuleMentionRaid.setOnCheckedListener { checked ->
            updateMetadata { copy(mentionRaidProtectionEnabled = checked) }
        }
        binding.automodRuleKeywords.setOnClickListener {
            editText(KEY_KEYWORDS, R.string.guild_automod_keyword_filter_trigger_header, R.string.guild_automod_keyword_entry_hint,
                draft?.triggerMetadata?.keywordFilter.orEmpty().joinToString(", "))
        }
        binding.automodRuleRegexes.setOnClickListener {
            editText(KEY_REGEXES, R.string.automod_regex_row, R.string.automod_regex_hint,
                draft?.triggerMetadata?.regexPatterns.orEmpty().joinToString("\n"))
        }
        binding.automodRuleAllow.setOnClickListener {
            editText(KEY_ALLOW, R.string.automod_allow_row, R.string.guild_automod_keyword_entry_hint,
                draft?.triggerMetadata?.allowList.orEmpty().joinToString(", "))
        }

        binding.automodRuleActionBlock.setOnCheckedListener { checked ->
            if (checked) withAction(AutoModAction.BLOCK_MESSAGE, null) else withoutAction(AutoModAction.BLOCK_MESSAGE)
        }
        binding.automodRuleCustomMessage.setOnClickListener {
            editText(KEY_CUSTOM_MESSAGE, R.string.automod_custom_message, R.string.automod_custom_message_hint,
                action(AutoModAction.BLOCK_MESSAGE)?.metadata?.customMessage.orEmpty(), AutoModRules.MAX_CUSTOM_MESSAGE_LENGTH)
        }
        // An alert needs its channel, so checking it picks one first; the subtext changes it.
        binding.automodRuleActionAlert.setOnCheckedListener { checked ->
            if (checked) {
                binding.automodRuleActionAlert.setChecked(false)
                WidgetChannelSelector.launchForText(this, guildId, KEY_ALERT_CHANNEL)
            } else {
                withoutAction(AutoModAction.FLAG_TO_CHANNEL)
            }
        }
        binding.automodRuleActionAlert.setSubtextOnClickListener {
            if (action(AutoModAction.FLAG_TO_CHANNEL) != null) WidgetChannelSelector.launchForText(this, guildId, KEY_ALERT_CHANNEL)
        }
        binding.automodRuleActionTimeout.setOnCheckedListener { checked ->
            if (checked) {
                binding.automodRuleActionTimeout.setChecked(false)
                AutoModTimeoutSheet.show(this, KEY_TIMEOUT, 0)
            } else {
                withoutAction(AutoModAction.USER_COMMUNICATION_DISABLED)
            }
        }
        binding.automodRuleActionTimeout.setSubtextOnClickListener {
            action(AutoModAction.USER_COMMUNICATION_DISABLED)?.let {
                AutoModTimeoutSheet.show(this, KEY_TIMEOUT, it.metadata?.durationSeconds ?: 0)
            }
        }
        binding.automodRuleActionQuarantine.setOnCheckedListener { checked ->
            if (checked) withAction(AutoModAction.QUARANTINE_USER, null) else withoutAction(AutoModAction.QUARANTINE_USER)
        }

        binding.automodRuleExemptRoles.setOnClickListener {
            AutoModExemptSheet.show(this, KEY_EXEMPT_ROLES, guildId, roles = true, draft?.exemptRoles.orEmpty())
        }
        binding.automodRuleExemptChannels.setOnClickListener {
            AutoModExemptSheet.show(this, KEY_EXEMPT_CHANNELS, guildId, roles = false, draft?.exemptChannels.orEmpty())
        }
        binding.automodRuleDelete.setOnClickListener { confirmDelete() }
    }

    private fun editText(key: String, title: Int, hint: Int, text: String, maxLength: Int = 0) =
        AutoModTextSheet.show(this, key, getString(title), getString(hint), text, maxLength)

    private fun registerResults() {
        fun onText(key: String, apply: (String) -> Unit) = setFragmentResultListener(key) { _, bundle ->
            apply(bundle.getString(AutoModTextSheet.RESULT_TEXT).orEmpty())
        }
        onText(KEY_KEYWORDS) { updateMetadata { copy(keywordFilter = AutoModRules.parseKeywords(it)) } }
        onText(KEY_REGEXES) { updateMetadata { copy(regexPatterns = AutoModRules.parseRegexes(it)) } }
        onText(KEY_ALLOW) { updateMetadata { copy(allowList = AutoModRules.parseKeywords(it)) } }
        onText(KEY_CUSTOM_MESSAGE) { message ->
            withAction(AutoModAction.BLOCK_MESSAGE, message.trim().takeIf(String::isNotEmpty)?.let { AutoModActionMetadata(customMessage = it) })
        }
        WidgetChannelSelector.registerForResult(this, KEY_ALERT_CHANNEL) { channelId, _ ->
            withAction(AutoModAction.FLAG_TO_CHANNEL, AutoModActionMetadata(channelId = channelId))
        }
        setFragmentResultListener(KEY_TIMEOUT) { _, bundle ->
            val seconds = bundle.getInt(AutoModTimeoutSheet.RESULT_SECONDS)
            if (seconds > 0) {
                withAction(AutoModAction.USER_COMMUNICATION_DISABLED, AutoModActionMetadata(durationSeconds = seconds))
            } else {
                withoutAction(AutoModAction.USER_COMMUNICATION_DISABLED)
            }
        }
        setFragmentResultListener(KEY_EXEMPT_ROLES) { _, bundle ->
            update { copy(exemptRoles = bundle.getLongArray(AutoModExemptSheet.RESULT_IDS)?.toList().orEmpty()) }
        }
        setFragmentResultListener(KEY_EXEMPT_CHANNELS) { _, bundle ->
            update { copy(exemptChannels = bundle.getLongArray(AutoModExemptSheet.RESULT_IDS)?.toList().orEmpty()) }
        }
    }

    private fun save() {
        val rule = draft ?: return
        val api = RestAPI.apiOrNull ?: return
        if (saving) return
        AutoModRules.validate(requireContext(), rule)?.let { return showError(it) }
        binding.automodRuleError.isVisible = false
        saving = true
        val body = AutoModRules.body(rule, isNew)
        (if (isNew) api.createAutoModRule(guildId, body) else api.updateAutoModRule(guildId, ruleId, body))
            .restSubscribeOn().ui(this).subscribe({ leave() }, { error ->
                saving = false
                showError(RestApiError.from(error).displayString(requireContext()))
            })
    }

    private fun confirmDelete() {
        val rule = draft ?: return
        val community = StoreStream.getGuilds().getGuild(guildId)?.hasFeature(GuildFeature.COMMUNITY) == true
        if (rule.triggerType == AutoModRule.TRIGGER_MENTION_SPAM && community) {
            WidgetNoticeDialog.show(
                fragmentManager = parentFragmentManager,
                headerText = getString(R.string.automod_cannot_delete_title),
                bodyText = getString(R.string.automod_cannot_delete_body),
                okText = getString(R.string.okay),
            )
            return
        }
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = getString(R.string.guild_automod_remove_rule_confirm_title),
            bodyText = requireContext().i18nFormat(R.string.guild_automod_remove_rule_confirm_description, "ruleName" to rule.name),
            okText = getString(R.string.confirm),
            cancelText = getString(R.string.cancel),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> delete() }),
        )
    }

    private fun delete() {
        val api = RestAPI.apiOrNull ?: return
        if (saving) return
        saving = true
        api.deleteAutoModRule(guildId, ruleId).restSubscribeOn().ui(this).subscribe({ leave() }, { error ->
            saving = false
            showError(RestApiError.from(error).displayString(requireContext()))
        })
    }

    private fun leave() {
        leaving = true
        appActivity?.onBackPressed()
    }

    /** Asks before dropping unsaved changes; true when the press was taken. */
    private fun handleBackPress(): Boolean {
        val rule = draft ?: return false
        if (leaving || saving || rule == original) return false
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = getString(R.string.guild_automod_warning_unsaved_changes_title),
            bodyText = requireContext().i18nFormat(R.string.guild_automod_warning_unsaved_changes_description, "ruleName" to rule.name),
            okText = getString(R.string.confirm),
            cancelText = getString(R.string.cancel),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> leave() }),
        )
        return true
    }

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val EXTRA_TRIGGER_TYPE = "INTENT_EXTRA_TRIGGER_TYPE"
        private const val EXTRA_RULE_ID = "INTENT_EXTRA_RULE_ID"
        private const val EXTRA_EXISTING = "INTENT_EXTRA_EXISTING"

        private const val KEY_KEYWORDS = "automod_keywords"
        private const val KEY_REGEXES = "automod_regexes"
        private const val KEY_ALLOW = "automod_allow"
        private const val KEY_CUSTOM_MESSAGE = "automod_custom_message"
        private const val KEY_ALERT_CHANNEL = "automod_alert_channel"
        private const val KEY_TIMEOUT = "automod_timeout"
        private const val KEY_EXEMPT_ROLES = "automod_exempt_roles"
        private const val KEY_EXEMPT_CHANNELS = "automod_exempt_channels"

        /** [ruleId] 0 starts a new rule of [triggerType]; [existing] is how many of that type there already are. */
        fun launch(context: Context, guildId: Long, triggerType: Int, ruleId: Long, existing: Int) = SettingsNavigation.launch(
            context,
            WidgetServerSettingsAutoModRule::class.java,
            Intent()
                .putExtra(EXTRA_GUILD_ID, guildId)
                .putExtra(EXTRA_TRIGGER_TYPE, triggerType)
                .putExtra(EXTRA_RULE_ID, ruleId)
                .putExtra(EXTRA_EXISTING, existing),
        )
    }
}
