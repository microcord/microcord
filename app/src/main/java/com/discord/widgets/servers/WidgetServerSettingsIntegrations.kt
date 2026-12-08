package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.permission.Permission
import com.discord.app.AppFragment
import com.discord.databinding.WidgetServerSettingsIntegrationsAppItemBinding
import com.discord.databinding.WidgetServerSettingsIntegrationsBinding
import com.discord.databinding.WidgetServerSettingsIntegrationsModernBinding
import com.discord.models.domain.ModelGuildIntegration
import com.discord.models.domain.ModelWebhook
import com.discord.models.guild.Guild
import com.discord.models.user.CoreUser
import com.discord.models.user.MeUser
import com.discord.stores.StoreStream
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.getUserNameWithDiscriminator
import com.discord.widgets.chat.list.actions.MessageMenuGroup
import com.discord.widgets.integrations.WidgetWebhooks
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.SettingsStrings
import com.discord.widgets.user.usersheet.WidgetUserSheet
import rx.Observable
import java.text.DateFormat
import java.util.Date

/**
 * Entry point for everything that posts into a guild from outside it: webhooks, followed
 * announcement channels, and the Twitch/YouTube subscriber sync.
 *
 * Manticord: unless the legacy UI flag is on, the rows sit in one card as React Native's
 * GuildSettingsModalIntegrations draws them; both layouts share every id. The modern layout adds a
 * "Bots and Apps" card of the guild's `discord` integrations, after the desktop client's Integrations
 * page; the React Native bundles on hand list no apps there.
 */
class WidgetServerSettingsIntegrations : AppFragment(R.layout.widget_server_settings_integrations) {

    private val guildId: Long
        get() = mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetServerSettingsIntegrationsBinding? = null
    private val binding get() = requireNotNull(_binding)
    private var appsBinding: WidgetServerSettingsIntegrationsModernBinding? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(
            if (modern) R.layout.widget_server_settings_integrations_modern else R.layout.widget_server_settings_integrations,
            container,
            false,
        )

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsIntegrationsBinding.bind(view)
        if (modern) appsBinding = WidgetServerSettingsIntegrationsModernBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.integrations)
        val description = binding.integrationsDescription
        description.movementMethod = LinkMovementMethod.getInstance()
        description.text = SettingsStrings.render(
            requireContext(),
            R.string.integrations_overview_description_guild,
            "helpdeskArticle" to INTEGRATIONS_ARTICLE_URL,
        )
        binding.integrationsWebhooks.setOnClickListener {
            WidgetWebhooks.launch(requireContext(), guildId, 0L, ModelWebhook.TYPE_INCOMING)
        }
        binding.integrationsChannelsFollowed.setOnClickListener {
            WidgetWebhooks.launch(requireContext(), guildId, 0L, ModelWebhook.TYPE_CHANNEL_FOLLOWER)
        }
        binding.integrationsTwitch.setOnClickListener {
            WidgetServerSettingsIntegrationPlatform.launch(requireContext(), guildId, ModelGuildIntegration.TYPE_TWITCH)
        }
        binding.integrationsYoutube.setOnClickListener {
            WidgetServerSettingsIntegrationPlatform.launch(requireContext(), guildId, ModelGuildIntegration.TYPE_YOUTUBE)
        }
    }

    override fun onDestroyView() {
        _binding = null
        appsBinding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        StoreStream.getGuildIntegrations().onIntegrationScreenOpened(guildId)
        Model.observe(guildId).ui(this).appSubscribe(WidgetServerSettingsIntegrations::class.java) {
            if (it == null) appActivity?.finish() else render(it)
        }
    }

    override fun onPause() {
        StoreStream.getGuildIntegrations().onIntegrationScreenClosed()
        super.onPause()
    }

    private fun render(model: Model) {
        val binding = _binding ?: return
        setActionBarSubtitle(model.guildName)
        binding.integrationsWebhooks.isVisible = model.canManageWebhooks
        binding.integrationsChannelsFollowed.isVisible = model.canManageWebhooks
        bindPlatform(
            binding.integrationsTwitch,
            binding.integrationsTwitchSubtitle,
            model.canManageGuild && model.platforms.contains(ModelGuildIntegration.TYPE_TWITCH),
            R.string.integrations_twitch,
        )
        bindPlatform(
            binding.integrationsYoutube,
            binding.integrationsYoutubeSubtitle,
            model.canManageGuild && model.platforms.contains(ModelGuildIntegration.TYPE_YOUTUBE),
            R.string.integrations_youtube,
        )
        // The modern card redraws its dividers, and hides itself, once its rows have settled.
        (binding.integrationsWebhooks.parent as? MessageMenuGroup)?.refresh()
        bindApps(model.apps)
    }

    private fun bindApps(apps: List<ModelGuildIntegration>) {
        val appsBinding = appsBinding ?: return
        val card = appsBinding.integrationsApps
        card.removeAllViews()
        val inflater = LayoutInflater.from(card.context)
        for (integration in apps) {
            val application = integration.application ?: continue
            val row = WidgetServerSettingsIntegrationsAppItemBinding.inflate(inflater, card, true)
            row.integrationsAppItemName.text = application.name
            row.integrationsAppItemSubtitle.text = addedText(integration)
            IconUtils.setIcon(
                row.integrationsAppItemIcon,
                application.icon?.let { IconUtils.getApplicationIcon(application.id, it) }
                    ?: IconUtils.getForUser(application.bot?.let(::CoreUser)),
                R.dimen.avatar_size_standard,
            )
            // The desktop client's Manage page has no Android counterpart; the bot's profile is the
            // closest destination, and an app without a bot has nowhere to go.
            val bot = application.bot
            row.integrationsAppItemChevron.isVisible = bot != null
            if (bot != null) {
                row.root.setOnClickListener {
                    WidgetUserSheet.show(parentFragmentManager, bot.id, guildId = guildId)
                }
            }
        }
        appsBinding.integrationsAppsHeader.isVisible = apps.isNotEmpty()
        card.refresh()
    }

    /** "Added on {date}", and by whom when the API says; the date is minted into the integration id. */
    private fun addedText(integration: ModelGuildIntegration): CharSequence {
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
            .format(Date(SnowflakeUtils.toTimestamp(integration.id)))
        val user = integration.user ?: return SettingsStrings.render(
            requireContext(), R.string.integrations_app_added_on, "timestamp" to date,
        )
        return SettingsStrings.render(
            requireContext(),
            R.string.integrations_app_added_on_by,
            "timestamp" to date,
            "user" to CoreUser(user).getUserNameWithDiscriminator().toString(),
        )
    }

    private fun bindPlatform(row: View, subtitle: TextView, visible: Boolean, platformNameRes: Int) {
        row.isVisible = visible
        if (visible) {
            subtitle.text = SettingsStrings.render(
                requireContext(),
                R.string.integration_connected_platform_accounts,
                "platformName" to getString(platformNameRes),
            )
        }
    }

    private data class Model(
        val guildName: String,
        val canManageWebhooks: Boolean,
        val canManageGuild: Boolean,
        val platforms: Set<String>,
        val apps: List<ModelGuildIntegration>,
    ) {
        companion object {
            fun observe(guildId: Long): Observable<Model?> = Observable.combineLatest(
                StoreStream.getGuilds().observeGuild(guildId),
                StoreStream.getUsers().observeMe(),
                StoreStream.getPermissions().observePermissionsForGuild(guildId),
                StoreStream.getGuildIntegrations().get(guildId),
            ) { guild: Guild?, me: MeUser, permissions: Long?, integrations: Map<Long, ModelGuildIntegration>? ->
                if (guild == null) return@combineLatest null
                val canManageWebhooks = PermissionUtils.canAndIsElevated(
                    Permission.MANAGE_WEBHOOKS, permissions, me.mfaEnabled, guild.mfaLevel,
                )
                val canManageGuild = PermissionUtils.canAndIsElevated(
                    Permission.MANAGE_GUILD, permissions, me.mfaEnabled, guild.mfaLevel,
                )
                if (!canManageWebhooks && !canManageGuild) return@combineLatest null
                Model(
                    guild.name,
                    canManageWebhooks,
                    canManageGuild,
                    integrations.orEmpty().values
                        .filter { it.type in ModelGuildIntegration.SUPPORTED_TYPES }
                        .mapTo(HashSet()) { it.type },
                    if (canManageGuild) installedApps(integrations.orEmpty().values) else emptyList(),
                )
            }.computationLatest().distinctUntilChanged()
        }
    }

    companion object {
        /**
         * The guild's bots and apps: `discord` integrations that carry an application, one per
         * application in API order, the last integration of an application winning as on desktop.
         */
        internal fun installedApps(integrations: Collection<ModelGuildIntegration>): List<ModelGuildIntegration> =
            integrations
                .filter { it.type == ModelGuildIntegration.TYPE_DISCORD }
                .mapNotNull { integration -> integration.application?.let { it.id to integration } }
                .toMap(LinkedHashMap())
                .values
                .toList()

        internal const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INVALID_GUILD_ID = -1L
        private const val INTEGRATIONS_ARTICLE_URL =
            "https://support.discord.com/hc/en-us/articles/360045093012"

        @JvmStatic
        fun create(context: Context, guildId: Long) = launch(context, guildId)

        fun launch(context: Context, guildId: Long) {
            StoreStream.getAnalytics().onGuildSettingsPaneViewed("INTEGRATIONS", guildId)
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsIntegrations::class.java,
                Intent().putExtra(INTENT_EXTRA_GUILD_ID, guildId),
            )
        }
    }
}
