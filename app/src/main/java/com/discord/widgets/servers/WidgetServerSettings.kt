package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.core.view.isVisible
import com.discord.R
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.app.appViewModels
import com.discord.databinding.WidgetServerSettingsBinding
import com.discord.databinding.WidgetServerSettingsModernBinding
import com.discord.dialogs.ImageUploadDialog
import com.discord.media_picker.MediaPicker
import com.discord.nullserializable.NullSerializable
import com.discord.restapi.RestAPIParams
import com.discord.models.guild.Guild
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.utilities.permissions.ManageGuildContext
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.widgets.servers.auditlog.WidgetServerSettingsAuditLog
import com.discord.widgets.servers.automod.WidgetServerSettingsAutoMod
import com.discord.widgets.servers.community.WidgetServerSettingsCommunityOverview
import com.discord.widgets.servers.community.WidgetServerSettingsEnableCommunitySteps
import com.discord.widgets.servers.creator_monetization_eligibility.onboarding.WidgetServerSettingsCreatorMonetizationOnboarding
import com.discord.widgets.servers.guild_role_subscription.WidgetServerSettingsGuildRoleSubscriptionTierList
import com.discord.widgets.servers.guild_role_subscription.WidgetServerSettingsGuildRoleSubscriptions
import com.discord.widgets.servers.guild_role_subscription.payments.WidgetServerSettingsGuildRoleSubscriptionEarnings
import com.discord.widgets.servers.settings.invites.WidgetServerSettingsInstantInvites
import com.discord.widgets.chat.list.actions.MessageMenuGroup
import com.discord.widgets.servers.settings.members.WidgetServerSettingsMembers
import com.discord.widgets.settings.SettingsNavigation

/**
 * The server-settings landing screen: the guild's icon and name, and the sections a member is
 * allowed to open.
 *
 * Reference: `com.discord.widgets.servers.WidgetServerSettings`. Every row is gated on
 * [com.discord.utilities.permissions.ManageGuildContext], computed by
 * [WidgetServerSettingsViewModel]; a section header disappears when none of its rows survives the
 * gate, and the whole screen closes when the user may manage nothing at all.
 *
 * **Rows whose destination screen has not been reconstructed stay hidden even when the permission
 * allows them** — see [IMPLEMENTED_OPTIONS]. That set is the only thing to change as those screens
 * land; the permission gating below already matches the reference.
 *
 * Manticord: unless the legacy UI flag is on, the screen uses the React Native client's grouped
 * cards (Settings, Expression, People, Moderation, Community). Both layouts share every id, so
 * one binding drives either.
 */
class WidgetServerSettings : AppFragment(R.layout.widget_server_settings) {

    private val guildId: Long
        get() = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
            ?.takeIf { it != INVALID_GUILD_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)

    private val viewModel: WidgetServerSettingsViewModel by appViewModels {
        WidgetServerSettingsViewModel(guildId)
    }

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetServerSettingsBinding? = null
    private val binding get() = requireNotNull(_binding)

    /** The guild whose icon is being changed from the header. */
    private var iconGuildId = 0L

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(
            if (modern) R.layout.widget_server_settings_modern else R.layout.widget_server_settings,
            container,
            false,
        )

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.server_settings)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onImageChosen(uri: Uri, mimeType: String) {
        super.onImageChosen(uri, mimeType)
        ImageUploadDialog.show(
            parentFragmentManager,
            uri,
            object : MediaPicker.Provider {
                override fun requireContext() = this@WidgetServerSettings.requireContext()
                override fun getImageFile() = imageFile
                @Suppress("DEPRECATION")
                override fun startActivityForResult(intent: Intent, requestCode: Int) =
                    this@WidgetServerSettings.startActivityForResult(intent, requestCode)
            },
            mimeType,
            ::saveIcon,
            ImageUploadDialog.PreviewType.GUILD_AVATAR,
        )
    }

    override fun onImageCropped(uri: Uri, mimeType: String) {
        super.onImageCropped(uri, mimeType)
        MGImages.requestDataUrl(context, uri, mimeType, ::saveIcon)
    }

    private fun saveIcon(dataUrl: String) {
        val guildId = iconGuildId.takeIf { it != 0L } ?: return
        RestAPI.api.updateGuild(guildId, RestAPIParams.UpdateGuild(icon = NullSerializable.Value(dataUrl)))
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(WidgetServerSettings::class.java, context) {
                AppToast.show(this, R.string.server_settings_updated)
            }
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState().ui(this).subscribe { configureUI(it) }
    }

    private fun configureUI(viewState: WidgetServerSettingsViewModel.ViewState) {
        when (viewState) {
            is WidgetServerSettingsViewModel.ViewState.Uninitialized -> Unit
            is WidgetServerSettingsViewModel.ViewState.Unauthorized -> {
                appActivity?.onBackPressed()
            }

            is WidgetServerSettingsViewModel.ViewState.Loaded -> {
                configureHeader(viewState)
                configureOptions(viewState)
                configureSectionsVisibility()
            }
        }
    }

    private fun configureHeader(model: WidgetServerSettingsViewModel.ViewState.Loaded) {
        val iconUrl = IconUtils.getForGuild(model.guild, allowAnimation = true, size = HEADER_ICON_SIZE_DP)
        binding.serverSettingsServerName.text = model.guild.name
        IconUtils.setIcon(binding.serverSettingsServerIcon, iconUrl, R.dimen.avatar_size_hero)
        // The lettered fallback is a sibling of the image, not a placeholder inside it.
        binding.serverSettingsServerIconText.visibility = if (iconUrl == null) View.VISIBLE else View.GONE
        binding.serverSettingsServerIconText.text = model.guild.shortName
        // The modern header's icon changes the icon in place, as React Native's does: pick, crop,
        // and it is saved straight away, without going through Overview.
        val canEditIcon = modern && model.manageGuildContext.canManageServer
        binding.serverSettingsServerIcon.setOnClickListener(
            if (canEditIcon) {
                View.OnClickListener {
                    iconGuildId = model.guild.id
                    openMediaChooser()
                }
            } else {
                null
            },
        )
        if (modern) {
            WidgetServerSettingsModernBinding.bind(binding.root).serverSettingsServerIconEditBadge.visibility =
                if (canEditIcon) View.VISIBLE else View.GONE
        }

        setActionBarOptionsMenu(
            if (model.canDeleteGuild) R.menu.menu_server_settings else R.menu.menu_empty,
            onSelected = { item ->
                if (item.itemId == R.id.menu_server_settings_delete) {
                    WidgetServerDeleteDialog.show(parentFragmentManager, model.guild.id)
                }
            },
        )
    }

    private fun configureOptions(model: WidgetServerSettingsViewModel.ViewState.Loaded) {
        val permissions = model.manageGuildContext
        val guildId = model.guild.id

        bindOption(binding.serverSettingsOptionOverview, permissions.canManageServer)
        bindOption(binding.serverSettingsOptionModeration, permissions.canManageServer)
        bindOption(binding.serverSettingsOptionAutomod, permissions.canManageServer)
        bindOption(binding.serverSettingsOptionAuditLog, permissions.canViewAuditLogs)
        bindOption(binding.serverSettingsOptionChannels, permissions.canManageChannels)
        bindOption(binding.serverSettingsOptionIntegrations, permissions.canManageServer)
        bindOption(binding.serverSettingsOptionSecurity, permissions.isOwnerWithRequiredMFALevel)
        bindOption(
            binding.serverSettingsOptionVanityUrl,
            permissions.canManageServer && model.hasVanityUrl,
        )
        bindOption(binding.serverSettingsEmojisOption, permissions.canManageEmojisAndStickers)
        bindOption(binding.serverSettingsStickersOption, permissions.canManageEmojisAndStickers)
        bindOption(
            binding.serverSettingsOfficialMessagesOption,
            permissions.canManageServer && model.isVerified,
        )
        bindOption(
            binding.serverSettingsServerTagOption,
            permissions.canManageServer && model.hasGuildTags,
        )

        // The community section as a whole needs Manage Server; inside it, exactly one of
        // "Overview" and "Enable Community" is shown, depending on whether the guild is one.
        bindOption(
            binding.serverSettingsCommunityOverviewOption,
            permissions.canManageServer && model.isCommunity,
        )
        bindOption(
            binding.serverSettingsEnableCommunityOption,
            permissions.canManageServer && !model.isCommunity,
        )

        val showSubscriptionSections =
            model.canManageGuildRoleSubscriptions && model.hasGuildRoleSubscriptions
        bindOption(
            binding.serverSettingsGuildRoleSubscriptionGetStarted,
            model.canManageGuildRoleSubscriptions &&
                !model.hasGuildRoleSubscriptions &&
                !model.isCreatorMonetizable,
        )
        bindOption(binding.serverSettingsGuildRoleSubscriptionBasicInfo, showSubscriptionSections)
        bindOption(binding.serverSettingsGuildRoleSubscriptionTiers, showSubscriptionSections)
        bindOption(binding.serverSettingsGuildRoleSubscriptionEarnings, showSubscriptionSections)
        bindOption(binding.serverSettingsGuildRoleSubscriptionEmojis, showSubscriptionSections)

        // Members is the one row the reference never gates: any member who reaches this screen at
        // all may open the member list.
        bindOption(binding.serverSettingsMembersOption, true)
        bindOption(binding.serverSettingsRolesOption, permissions.canManageRoles)
        bindOption(binding.serverSettingsInstantInvitesOption, permissions.canManageServer)
        bindOption(binding.serverSettingsBansOption, permissions.canManageBans)

        bindDestination(binding.serverSettingsBansOption) {
            WidgetServerSettingsBans.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionAuditLog) {
            WidgetServerSettingsAuditLog.launch(it.context, guildId, model.guild.name)
        }
        bindDestination(binding.serverSettingsMembersOption) {
            WidgetServerSettingsMembers.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsRolesOption) {
            WidgetServerSettingsRoles.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionChannels) {
            WidgetServerSettingsChannels.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionOverview) {
            WidgetServerSettingsOverview.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionModeration) {
            WidgetServerSettingsModeration.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionAutomod) {
            WidgetServerSettingsAutoMod.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionSecurity) {
            WidgetServerSettingsSecurity.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionVanityUrl) {
            WidgetServerSettingsVanityUrl.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOptionIntegrations) {
            WidgetServerSettingsIntegrations.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsInstantInvitesOption) {
            WidgetServerSettingsInstantInvites.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsEmojisOption) {
            WidgetServerSettingsEmojis.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsStickersOption) {
            WidgetServerSettingsStickers.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsOfficialMessagesOption) {
            WidgetServerSettingsOfficialMessages.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsServerTagOption) {
            WidgetServerSettingsServerTag.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsCommunityOverviewOption) {
            WidgetServerSettingsCommunityOverview.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsEnableCommunityOption) {
            WidgetServerSettingsEnableCommunitySteps.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsGuildRoleSubscriptionGetStarted) {
            WidgetServerSettingsCreatorMonetizationOnboarding.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsGuildRoleSubscriptionBasicInfo) {
            WidgetServerSettingsGuildRoleSubscriptions.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsGuildRoleSubscriptionTiers) {
            WidgetServerSettingsGuildRoleSubscriptionTierList.launch(it.context, guildId)
        }
        bindDestination(binding.serverSettingsGuildRoleSubscriptionEarnings) {
            WidgetServerSettingsGuildRoleSubscriptionEarnings.launch(it.context)
        }
        bindDestination(binding.serverSettingsGuildRoleSubscriptionEmojis) {
            WidgetServerSettingsEmojis.launch(it.context, guildId, roleSubscription = true)
        }
    }

    /** Shows the row when [allowed] *and* its destination exists; hides it otherwise. */
    private fun bindOption(option: View, allowed: Boolean) {
        option.isVisible = allowed && option.id in IMPLEMENTED_OPTIONS
    }

    private fun bindDestination(option: View, onClick: (View) -> Unit) {
        option.setOnClickListener(onClick)
    }

    /**
     * A section header is only worth showing when at least one of its rows survived the gate.
     *
     * The two layouts group the rows differently, so a section is judged by the rows it actually
     * holds; the sections only one layout has are looked up by id, which the shared binding cannot.
     */
    private fun configureSectionsVisibility() {
        SECTION_IDS.forEach { sectionId ->
            val section = binding.root.findViewById<ViewGroup>(sectionId) ?: return@forEach
            section.descendants.filterIsInstance<MessageMenuGroup>().forEach(MessageMenuGroup::refresh)
            section.isVisible = section.descendants.any { it.id in IMPLEMENTED_OPTIONS && it.isVisible }
        }
    }

    /** Exact 126.21 state shape retained for callers that depend on the nested JVM path. */
    internal data class Model(
        val guild: Guild,
        val manageGuildContext: ManageGuildContext,
        val canManageGuildRoleSubscriptions: Boolean,
        val hasGuildRoleSubscriptions: Boolean,
    ) {
        companion object
    }

    companion object {
        /** Matches `avatar_size_hero`, which is what the header actually draws it at. */
        private const val HEADER_ICON_SIZE_DP = 128

        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INVALID_GUILD_ID = -1L

        /**
         * Rows whose destination screen exists in this project.
         *
         * The reference has no equivalent: it shows every permitted row. Add an id here — and a
         * `bindDestination` call — as each section is reconstructed, and delete the whole mechanism
         * once they all are.
         */
        private val IMPLEMENTED_OPTIONS = setOf(
            R.id.server_settings_bans_option,
            R.id.server_settings_option_audit_log,
            R.id.server_settings_members_option,
            R.id.server_settings_roles_option,
            R.id.server_settings_option_channels,
            R.id.server_settings_option_overview,
            R.id.server_settings_option_moderation,
            R.id.server_settings_option_automod,
            R.id.server_settings_option_security,
            R.id.server_settings_option_vanity_url,
            R.id.server_settings_option_integrations,
            R.id.server_settings_instant_invites_option,
            R.id.server_settings_emojis_option,
            R.id.server_settings_stickers_option,
            R.id.server_settings_official_messages_option,
            R.id.server_settings_server_tag_option,
            R.id.server_settings_community_overview_option,
            R.id.server_settings_enable_community_option,
            R.id.server_settings_guild_role_subscription_get_started,
            R.id.server_settings_guild_role_subscription_basic_info,
            R.id.server_settings_guild_role_subscription_tiers,
            R.id.server_settings_guild_role_subscription_earnings,
            R.id.server_settings_guild_role_subscription_emojis,
        )

        /** Section containers of either layout. */
        private val SECTION_IDS = listOf(
            R.id.server_settings_section_general_settings,
            R.id.server_settings_section_expression,
            R.id.server_settings_section_user_management,
            R.id.server_settings_section_moderation,
            R.id.server_settings_section_community,
            R.id.server_settings_section_server_monetization,
        )

        fun newInstance(guildId: Long) = WidgetServerSettings().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        fun launch(context: Context, guildId: Long) {
            SettingsNavigation.launch(
                context,
                WidgetServerSettings::class.java,
                Intent().putExtra(INTENT_EXTRA_GUILD_ID, guildId),
            )
        }
    }
}
