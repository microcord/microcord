package com.discord.widgets.servers.community

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.channel.getDisplayNameOrDefault
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.app.appActivityViewModels
import com.discord.databinding.WidgetServerSettingsCommunityOverviewBinding
import com.discord.databinding.WidgetServerSettingsCommunityOverviewModernBinding
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.rx.ui
import com.discord.widgets.channels.WidgetChannelSelector
import com.discord.widgets.servers.community.WidgetServerSettingsCommunityOverviewViewModel.PickedChannel
import com.discord.widgets.servers.community.WidgetServerSettingsCommunityOverviewViewModel.ViewState
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.WidgetSettingsLanguage
import com.discord.widgets.settings.WidgetSettingsLanguageSelect

/**
 * Community overview: the rules and updates channels, the primary language, and leaving Community.
 *
 * Manticord: unless the legacy UI flag is on, the screen is React Native's
 * `GuildSettingsModalCommunity`: one card per setting with its help below, the picks kept as a draft
 * with a header Cancel and Save, the updates channel left to administrators, and a red Disable
 * Community row for them. Leaving drops the draft. The legacy screen saves each pick at once.
 */
class WidgetServerSettingsCommunityOverview :
    AppFragment(R.layout.widget_server_settings_community_overview) {

    private val guildId: Long
        get() = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_ID)
            ?.takeIf { it != INVALID_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_ID)

    private val viewModel: WidgetServerSettingsCommunityOverviewViewModel by appActivityViewModels {
        WidgetServerSettingsCommunityOverviewViewModel(guildId)
    }

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var legacyBinding: WidgetServerSettingsCommunityOverviewBinding? = null
    private var modernBinding: WidgetServerSettingsCommunityOverviewModernBinding? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(
            if (modern) R.layout.widget_server_settings_community_overview_modern else R.layout.widget_server_settings_community_overview,
            container,
            false,
        )

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        if (modern) {
            modernBinding = WidgetServerSettingsCommunityOverviewModernBinding.bind(view)
        } else {
            legacyBinding = WidgetServerSettingsCommunityOverviewBinding.bind(view)
        }

        WidgetSettingsLanguageSelect.registerForResult(this) { locale ->
            if (modern) viewModel.edit { it.copy(preferredLocale = locale) } else viewModel.saveLocale(locale)
        }
        WidgetChannelSelector.registerForResult(this, REQUEST_KEY_RULES_CHANNEL) { channelId, name ->
            if (modern) {
                viewModel.edit { it.copy(rulesChannel = PickedChannel(channelId, name)) }
            } else {
                viewModel.saveRulesChannel(channelId)
            }
        }
        WidgetChannelSelector.registerForResult(this, REQUEST_KEY_UPDATES_CHANNEL) { channelId, name ->
            if (modern) {
                viewModel.edit { it.copy(updatesChannel = PickedChannel(channelId, name)) }
            } else {
                viewModel.saveCommunityUpdatesChannel(channelId)
            }
        }
    }

    override fun onDestroyView() {
        legacyBinding = null
        modernBinding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.guild_settings_community)
        if (modern) {
            setActionBarOptionsMenu(R.menu.menu_safety_save, onSelected = {
                when (it.itemId) {
                    R.id.menu_safety_save -> viewModel.saveDraft()
                    R.id.menu_safety_cancel -> viewModel.discardChanges()
                }
            })
        }
        viewModel.observeViewState().distinctUntilChanged().ui(this).subscribe(::configureUI)
        viewModel.observeEvents().ui(this).subscribe { event ->
            when (event) {
                WidgetServerSettingsCommunityOverviewViewModel.Event.DisableCommunitySuccess ->
                    requireActivity().finish()
                WidgetServerSettingsCommunityOverviewViewModel.Event.SaveSuccess ->
                    AppToast.show(this, R.string.server_settings_updated)
                WidgetServerSettingsCommunityOverviewViewModel.Event.Error ->
                    AppToast.show(this, R.string.default_failure_to_perform_action_message)
            }
        }
    }

    private fun configureUI(viewState: ViewState) {
        when (viewState) {
            ViewState.Uninitialized -> Unit
            ViewState.Invalid -> requireActivity().finish()
            is ViewState.DisableCommunityLoading -> {
                legacyBinding?.serverSettingsDisableCommunityButton?.setIsLoading(viewState.isLoading)
                modernBinding?.communityDisable?.isEnabled = !viewState.isLoading
            }
            is ViewState.Loaded -> {
                modernBinding?.let { configureModern(it, viewState) }
                legacyBinding?.let { configureLegacy(it, viewState) }
            }
        }
    }

    private fun configureModern(binding: WidgetServerSettingsCommunityOverviewModernBinding, viewState: ViewState.Loaded) {
        val draft = viewState.draft
        binding.communityRulesValue.text = draft.rulesChannel?.name?.let { "#$it" } ?: channelName(viewState.rulesChannel)
        binding.communityUpdatesValue.text = draft.updatesChannel?.name?.let { "#$it" } ?: channelName(viewState.updatesChannel)
        binding.communityLocaleValue.text = WidgetSettingsLanguage.getAsStringInLocale(viewState.preferredLocale)

        val editable = !viewState.submitting
        binding.communityRulesRow.isEnabled = editable
        binding.communityRulesRow.setOnClickListener {
            WidgetChannelSelector.launchForText(this, viewState.guild.id, REQUEST_KEY_RULES_CHANNEL)
        }
        // React Native leaves the updates channel to administrators.
        binding.communityUpdatesRow.isEnabled = editable && viewState.isAdmin
        binding.communityUpdatesRow.alpha = if (viewState.isAdmin) 1f else DISABLED_ALPHA
        binding.communityUpdatesRow.setOnClickListener {
            WidgetChannelSelector.launchForText(this, viewState.guild.id, REQUEST_KEY_UPDATES_CHANNEL)
        }
        binding.communityLocaleRow.isEnabled = editable
        binding.communityLocaleRow.setOnClickListener { WidgetSettingsLanguageSelect.show(this) }

        binding.communityDisableSection.isVisible = viewState.isAdmin
        binding.communityDisable.isEnabled = true
        binding.communityDisable.setOnClickListener {
            WidgetConfirmRemoveCommunityDialog.show(parentFragmentManager, viewState.guild.id)
        }

        val menu = appActivity?.toolbar?.menu
        menu?.findItem(R.id.menu_safety_save)?.isVisible = viewState.hasChanges && !viewState.submitting
        menu?.findItem(R.id.menu_safety_cancel)?.isVisible = viewState.hasChanges && !viewState.submitting
    }

    private fun configureLegacy(binding: WidgetServerSettingsCommunityOverviewBinding, viewState: ViewState.Loaded) {
        val disableButton = binding.serverSettingsDisableCommunityButton
        disableButton.setIsLoading(false)
        binding.communityRulesChannel.setSubtitle(channelName(viewState.rulesChannel))
        binding.communityUpdatesChannel.setSubtitle(channelName(viewState.updatesChannel))
        binding.serverSettingsCommunityLocale.setSubtitle(
            WidgetSettingsLanguage.getAsStringInLocale(viewState.guild.preferredLocale),
        )
        binding.communityRulesChannel.setOnClickListener {
            WidgetChannelSelector.launchForText(this, viewState.guild.id, REQUEST_KEY_RULES_CHANNEL)
        }
        binding.communityUpdatesChannel.setOnClickListener {
            WidgetChannelSelector.launchForText(this, viewState.guild.id, REQUEST_KEY_UPDATES_CHANNEL)
        }
        binding.serverSettingsCommunityLocale.setOnClickListener { WidgetSettingsLanguageSelect.show(this) }
        // Leaving Community needs Administrator; the rest only Manage Server.
        binding.serverSettingsDisableCommunityMessage.isVisible = viewState.isAdmin
        disableButton.isVisible = viewState.isAdmin
        disableButton.setOnClickListener {
            WidgetConfirmRemoveCommunityDialog.show(parentFragmentManager, viewState.guild.id)
        }
    }

    private fun channelName(channel: com.discord.api.channel.Channel?): String =
        channel?.getDisplayNameOrDefault(requireContext(), includePrefix = modern) ?: getString(R.string.none)

    companion object {
        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val REQUEST_KEY_RULES_CHANNEL = "REQUEST_KEY_RULES_CHANNEL"
        private const val REQUEST_KEY_UPDATES_CHANNEL = "REQUEST_KEY_UPDATES_CHANNEL"
        private const val INVALID_ID = -1L
        private const val DISABLED_ALPHA = 0.4f

        fun newInstance(guildId: Long) = WidgetServerSettingsCommunityOverview().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        fun launch(context: Context, guildId: Long) {
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsCommunityOverview::class.java,
                Intent().putExtra(INTENT_EXTRA_GUILD_ID, guildId),
            )
        }
    }
}
