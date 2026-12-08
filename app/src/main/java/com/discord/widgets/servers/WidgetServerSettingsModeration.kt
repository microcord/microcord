package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.guild.GuildExplicitContentFilter
import com.discord.api.guild.GuildNsfwLevel
import com.discord.api.guild.GuildVerificationLevel
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.app.appViewModels
import com.discord.databinding.WidgetServerSettingsModerationBinding
import com.discord.models.guild.Guild
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.views.CheckedSetting
import com.discord.views.RadioManager
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.SettingsStrings

/**
 * "Moderation" server settings: the verification level, the explicit-content filter and the
 * age-restricted switch.
 *
 * Reference: `com.discord.widgets.servers.WidgetServerSettingsModeration`. On the legacy screen every
 * row writes straight through to `PATCH /guilds/{id}`; there is no local pending state and no save
 * button, so the guild store's own update is what moves the selection.
 *
 * Manticord: unless the legacy UI flag is on, the screen is React Native's
 * `GuildSettingsModalModeration`: grouped cards, the edits kept as a draft, a header Save while there
 * are changes, and the draft silently dropped on leaving, as React Native's `cancelChanges` does.
 *
 * A **Community** guild has a floor on both settings — it may not drop verification to `NONE`, and
 * it may not set the explicit-content filter below `ALL`. Both screens leave those rows present and
 * disabled; the reference explains why in a tooltip, React Native in the row's own description.
 */
class WidgetServerSettingsModeration : AppFragment(R.layout.widget_server_settings_moderation) {

    private val guildId: Long
        get() = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
            ?.takeIf { it != INVALID_GUILD_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)

    private val viewModel: ServerSettingsModerationViewModel by appViewModels {
        ServerSettingsModerationViewModel(guildId)
    }

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetServerSettingsModerationBinding? = null
    private val binding get() = requireNotNull(_binding)

    private lateinit var verificationRows: List<CheckedSetting>
    private lateinit var explicitContentRows: List<CheckedSetting>
    private lateinit var verificationRadios: RadioManager
    private lateinit var explicitContentRadios: RadioManager

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(
            if (modern) R.layout.widget_server_settings_moderation_modern else R.layout.widget_server_settings_moderation,
            container,
            false,
        )

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsModerationBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.moderation)
        if (modern) {
            setActionBarOptionsMenu(R.menu.menu_safety_save, onSelected = {
                if (it.itemId == R.id.menu_safety_save) viewModel.save()
            })
        }

        verificationRows = listOf(
            binding.serverSettingsModerationVerification1,
            binding.serverSettingsModerationVerification2,
            binding.serverSettingsModerationVerification3,
            binding.serverSettingsModerationVerification4,
            binding.serverSettingsModerationVerification5,
        )
        explicitContentRows = listOf(
            binding.serverSettingsModerationExplicit1,
            binding.serverSettingsModerationExplicit2,
            binding.serverSettingsModerationExplicit3,
        )

        binding.serverSettingsModerationVerificationHelp.text = SettingsStrings.render(
            view.context,
            if (modern) R.string.safety_verification_level_help else R.string.form_help_verification_level,
        )
        binding.serverSettingsModerationExplicitHelp.text = if (modern) {
            SettingsStrings.render(
                view.context,
                R.string.safety_content_filter_help,
                "helpdeskArticle" to SAFE_DIRECT_MESSAGING_HELP_URL,
            )
        } else {
            SettingsStrings.render(view.context, R.string.form_help_explicit_content_filter)
        }
        binding.serverSettingsModerationAgeRestrictedHelp.text = SettingsStrings.render(
            view.context,
            R.string.form_help_nsfw_server,
            "helpArticleLink" to AGE_RESTRICTION_HELP_URL,
        )

        verificationRadios = RadioManager(verificationRows)
        explicitContentRadios = RadioManager(explicitContentRows)

        // The two middle criteria are the only ones with a duration in them, and the duration is a
        // formatted argument rather than part of the string.
        verificationRows[MEDIUM_ROW].setSubtext(
            SettingsStrings.render(
                view.context,
                R.string.verification_level_medium_criteria,
                "min" to VERIFICATION_LEVEL_MEDIUM_MINUTES,
            ),
        )
        verificationRows[HIGH_ROW].setSubtext(
            SettingsStrings.render(
                view.context,
                R.string.verification_level_high_criteria,
                "min" to VERIFICATION_LEVEL_HIGH_MINUTES,
            ),
        )
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState().ui(this).subscribe(::configureUI)
        viewModel.observeEvents().ui(this).subscribe { event ->
            when (event) {
                ServerSettingsModerationViewModel.Event.Saved -> AppToast.show(this, R.string.server_settings_updated)
                ServerSettingsModerationViewModel.Event.Error -> AppToast.show(this, R.string.default_failure_to_perform_action_message)
            }
        }
    }

    private fun configureUI(viewState: ServerSettingsModerationViewModel.ViewState) {
        when (viewState) {
            is ServerSettingsModerationViewModel.ViewState.Uninitialized -> Unit
            // Losing Manage Server while the screen is open is the same as never having reached it.
            is ServerSettingsModerationViewModel.ViewState.Unauthorized -> appActivity?.onBackPressed()
            is ServerSettingsModerationViewModel.ViewState.Loaded -> {
                setActionBarSubtitle(viewState.guild.name)
                VERIFICATION_LEVELS.forEachIndexed { index, level ->
                    configureVerificationRow(viewState, verificationRows[index], level)
                }
                EXPLICIT_CONTENT_FILTERS.forEachIndexed { index, filter ->
                    configureExplicitContentRow(viewState, explicitContentRows[index], filter)
                }
                configureAgeRestricted(viewState)
                appActivity?.toolbar?.menu?.findItem(R.id.menu_safety_save)?.isVisible =
                    viewState.hasChanges && !viewState.submitting
            }
        }
    }

    private fun configureVerificationRow(
        viewState: ServerSettingsModerationViewModel.ViewState.Loaded,
        row: CheckedSetting,
        level: GuildVerificationLevel,
    ) {
        // A Community guild has to keep at least the lowest verification level.
        val unavailable = viewState.isCommunity && level == GuildVerificationLevel.NONE
        if (modern && level == GuildVerificationLevel.NONE) {
            row.setSubtext(getText(if (unavailable) R.string.tooltip_community_feature_disabled else R.string.verification_level_none_criteria))
        }
        if (unavailable) {
            row.setDisabledTooltip(R.string.tooltip_community_feature_disabled)
        } else {
            row.setContainerClickListener {
                if (modern) {
                    viewModel.edit { it.copy(verificationLevel = level) }
                } else {
                    update(RestAPIParams.UpdateGuild.createForVerificationLevel(level))
                }
            }
        }
        val selected = if (modern) viewState.verificationLevel else viewState.guild.verificationLevel
        if (selected == level) verificationRadios.setChecked(row)
    }

    private fun configureExplicitContentRow(
        viewState: ServerSettingsModerationViewModel.ViewState.Loaded,
        row: CheckedSetting,
        filter: GuildExplicitContentFilter,
    ) {
        // A Community guild must scan every message, so anything below ALL is unavailable.
        val unavailable = viewState.isCommunity && filter < GuildExplicitContentFilter.ALL
        if (modern && filter != GuildExplicitContentFilter.ALL) {
            row.setSubtext(
                getText(
                    when {
                        unavailable -> R.string.tooltip_community_feature_disabled
                        filter == GuildExplicitContentFilter.SOME -> R.string.safety_content_filter_no_roles_help
                        else -> R.string.safety_content_filter_none_help
                    },
                ),
            )
        }
        if (unavailable) {
            row.setDisabledTooltip(R.string.tooltip_community_feature_disabled)
        } else {
            row.setContainerClickListener {
                if (modern) {
                    viewModel.edit { it.copy(explicitContentFilter = filter) }
                } else {
                    update(RestAPIParams.UpdateGuild.createForExplicitContentFilter(filter))
                }
            }
        }
        val selected = if (modern) viewState.explicitContentFilter else viewState.guild.explicitContentFilter
        if (selected == filter) explicitContentRadios.setChecked(row)
    }

    private fun configureAgeRestricted(viewState: ServerSettingsModerationViewModel.ViewState.Loaded) {
        val ageRestricted = binding.serverSettingsModerationAgeRestricted
        binding.serverSettingsModerationAccessSection.isVisible = viewState.isNsfwAllowed
        ageRestricted.setChecked(viewState.isAgeRestricted, false)
        if (viewState.isAgeRestrictedByDiscord) {
            ageRestricted.setDisabledTooltip(R.string.form_help_nsfw_server)
            return
        }
        ageRestricted.setContainerClickListener {
            val level = if (viewState.isAgeRestricted) GuildNsfwLevel.DEFAULT else GuildNsfwLevel.AGE_RESTRICTED
            if (modern) {
                viewModel.edit { it.copy(ownerConfiguredContentLevel = level) }
            } else {
                update(RestAPIParams.UpdateGuild(ownerConfiguredContentLevel = level))
            }
        }
    }

    /**
     * Legacy write-through. The radio does not move on tap: the guild store's own update moves it,
     * so a rejected change simply leaves the previous row selected instead of snapping back.
     */
    private fun update(body: RestAPIParams.UpdateGuild) {
        val api = RestAPI.apiOrNull ?: return
        api.updateGuild(guildId, body)
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(WidgetServerSettingsModeration::class.java, context) {
                AppToast.show(this, R.string.server_settings_updated)
            }
    }

    /** Exact 126.21 state shape retained for the nested JVM contract. */
    internal data class Model(val guild: Guild) {
        companion object
    }

    companion object {
        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INVALID_GUILD_ID = -1L

        private const val AGE_RESTRICTION_HELP_URL =
            "https://support.discord.com/hc/en-us/articles/1500005292701"
        private const val SAFE_DIRECT_MESSAGING_HELP_URL =
            "https://support.discord.com/hc/en-us/articles/115000068672"

        private const val VERIFICATION_LEVEL_MEDIUM_MINUTES = "5"
        private const val VERIFICATION_LEVEL_HIGH_MINUTES = "10"

        private const val MEDIUM_ROW = 2
        private const val HIGH_ROW = 3

        private val VERIFICATION_LEVELS = listOf(
            GuildVerificationLevel.NONE,
            GuildVerificationLevel.LOW,
            GuildVerificationLevel.MEDIUM,
            GuildVerificationLevel.HIGH,
            GuildVerificationLevel.HIGHEST,
        )
        private val EXPLICIT_CONTENT_FILTERS = listOf(
            GuildExplicitContentFilter.NONE,
            GuildExplicitContentFilter.SOME,
            GuildExplicitContentFilter.ALL,
        )

        fun newInstance(guildId: Long) = WidgetServerSettingsModeration().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        fun launch(context: Context, guildId: Long) {
            StoreStream.getAnalytics().onGuildSettingsPaneViewed("MODERATION", guildId)
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsModeration::class.java,
                Intent().putExtra(INTENT_EXTRA_GUILD_ID, guildId),
            )
        }
    }
}
