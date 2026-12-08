package com.discord.widgets.servers.integrations

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import com.discord.R
import com.discord.api.application.Application
import com.discord.api.channel.Channel
import com.discord.api.commands.ApplicationCommandIndexCommand
import com.discord.api.commands.ApplicationCommandPermission
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_CHANNEL
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_ROLE
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_USER
import com.discord.api.commands.GuildApplicationCommandPermissions
import com.discord.api.permission.Permission
import com.discord.api.role.GuildRole
import com.discord.api.user.UserFlags
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.databinding.WidgetServerSettingsAppIntegrationBinding
import com.discord.databinding.WidgetServerSettingsAppIntegrationTargetBinding
import com.discord.databinding.WidgetServerSettingsIntegrationsAppItemBinding
import com.discord.i18n.I18nSpans
import com.discord.i18n.i18nFormat
import com.discord.i18n.i18nPlural
import com.discord.models.domain.ModelGuildIntegration
import com.discord.models.domain.ModelWebhook
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.models.user.CoreUser
import com.discord.models.user.User
import com.discord.stores.StoreStream
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.widgets.chat.list.actions.MessageMenuGroup
import com.discord.widgets.integrations.WidgetWebhookEdit
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.servers.roles.RolesSettingsPermissions
import com.discord.widgets.settings.SettingsNavigation
import retrofit2.HttpException
import rx.Observable
import java.text.DateFormat
import java.util.Date

/**
 * Manticord: one installed app's page under Server Settings > Integrations, as React Native draws it
 * (the bundles on hand do not carry it, so the behaviour follows the desktop client's Manage page):
 * when and by whom it was added; its app-wide command permissions (roles, members and channels,
 * each an allow or a deny, saved as soon as they change) and its commands; its bot with the
 * bot's managed role and that role's permissions; its webhooks; and Remove App.
 */
class WidgetServerSettingsAppIntegration : AppFragment(R.layout.widget_server_settings_app_integration) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private val integrationId get() = mostRecentIntent.getLongExtra(EXTRA_INTEGRATION_ID, 0L)
    private var _binding: WidgetServerSettingsAppIntegrationBinding? = null
    private var model: Model? = null

    /** The app-wide overwrites, null until loaded; implicit defaults may or may not be present. */
    private var stored: List<ApplicationCommandPermission>? = null
    private var unavailable = false
    private var commands: List<ApplicationCommandIndexCommand>? = null
    private var overriddenCommandIds: Set<Long> = emptySet()
    private var webhooks: List<ModelWebhook>? = null
    private var busy = false
    private var loadedApplicationId = 0L

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = WidgetServerSettingsAppIntegrationBinding.bind(view)
        _binding = binding
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.integrations)
        binding.appIntegrationAddMembers.setOnClickListener { openAddSheet(AppIntegrationAddSheet.MODE_ROLES_AND_MEMBERS) }
        binding.appIntegrationAddChannels.setOnClickListener { openAddSheet(AppIntegrationAddSheet.MODE_CHANNELS) }
        binding.appIntegrationRemove.setOnClickListener { confirmRemove() }
        parentFragmentManager.setFragmentResultListener(AppIntegrationAddSheet.REQUEST_KEY, viewLifecycleOwner) { _, result ->
            val ids = result.getLongArray(AppIntegrationAddSheet.RESULT_IDS) ?: return@setFragmentResultListener
            val types = result.getIntArray(AppIntegrationAddSheet.RESULT_TYPES) ?: return@setFragmentResultListener
            val current = current() ?: return@setFragmentResultListener
            commit(AppIntegrationRules.add(current, types.zip(ids.toList())), lockoutName = null, removal = null)
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        StoreStream.getGuildIntegrations().onIntegrationScreenOpened(guildId)
        Model.observe(guildId, integrationId).ui(this).appSubscribe(javaClass) { result ->
            when (result) {
                is Load.Missing -> appActivity?.finish()
                is Load.Pending -> Unit
                is Load.Ready -> {
                    model = result.model
                    if (loadedApplicationId != result.model.application.id) {
                        loadedApplicationId = result.model.application.id
                        load(result.model)
                    }
                    render()
                }
            }
        }
    }

    override fun onPause() {
        StoreStream.getGuildIntegrations().onIntegrationScreenClosed()
        super.onPause()
    }

    private fun load(model: Model) {
        val appId = model.application.id
        RestAPI.api.getApplicationCommandPermissions(appId, guildId, appId)
            .map { it.permissions.orEmpty() }
            // The app has no overwrites yet: everyone may use its commands everywhere.
            .onErrorResumeNext { error ->
                if ((error as? HttpException)?.code() == HTTP_NOT_FOUND) Observable.just(emptyList()) else Observable.error(error)
            }
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(javaClass, errorHandler = { unavailable = true; render() }) {
                stored = it
                render()
            }
        RestAPI.api.getGuildApplicationCommandsForApplication(guildId, appId)
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(javaClass, errorHandler = { unavailable = true; render() }) { response ->
                commands = AppIntegrationRules.visibleCommands(appId, response.applicationCommands.orEmpty())
                overriddenCommandIds = response.permissions.orEmpty()
                    .filter { it.id != appId && !it.permissions.isNullOrEmpty() }
                    .mapTo(HashSet(), GuildApplicationCommandPermissions::id)
                render()
            }
        if (model.canManageWebhooks) {
            RestAPI.api.getGuildWebhooks(guildId)
                .restSubscribeOn(retry = false)
                .ui(this)
                .appSubscribe(javaClass, errorHandler = { webhooks = emptyList(); render() }) { all ->
                    webhooks = all.filter { it.applicationId == appId }
                    render()
                }
        }
    }

    private fun current(): List<ApplicationCommandPermission>? =
        stored?.let { AppIntegrationRules.withDefaults(guildId, it) }

    private fun hasAccess(model: Model, permissions: List<ApplicationCommandPermission>) =
        AppIntegrationRules.canUseCommands(guildId, model.owner || model.admin, model.meId, model.myRoleIds, permissions)

    private fun render() {
        val binding = _binding ?: return
        val model = model ?: return
        val context = binding.root.context
        val application = model.application
        setActionBarSubtitle(model.guild.name)
        binding.appIntegrationName.text = application.name
        IconUtils.setIcon(
            binding.appIntegrationIcon,
            application.icon?.let { IconUtils.getApplicationIcon(application.id, it) }
                ?: IconUtils.getForUser(application.bot?.let(::CoreUser)),
            R.dimen.avatar_size_large,
        )
        val added = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(SnowflakeUtils.toTimestamp(model.integration.id)))
        binding.appIntegrationAddedOn.text = context.i18nFormat(R.string.integration_added_date, "timestamp" to added)
        val addedBy = model.integration.user
        binding.appIntegrationAddedBy.isVisible = addedBy != null
        if (addedBy != null) {
            binding.appIntegrationAddedBy.text = context.i18nFormat(R.string.app_integration_added_by, "user" to CoreUser(addedBy).username)
        }
        binding.appIntegrationDimmer.setDimmed(busy)
        renderCommandPermissions(binding, model)
        renderBot(binding, model)
        renderWebhooks(binding, model)
        renderRemove(binding, model)
    }

    private fun renderCommandPermissions(binding: WidgetServerSettingsAppIntegrationBinding, model: Model) {
        val permissions = current()
        binding.appIntegrationCommandsSection.isVisible = model.canManageRoles && !unavailable && permissions != null
        if (!binding.appIntegrationCommandsSection.isVisible || permissions == null) return
        val context = binding.root.context
        val access = hasAccess(model, permissions)
        val full = permissions.size >= AppIntegrationRules.MAX_OVERWRITES
        val addDisabledReason = when {
            !access -> context.getString(R.string.app_integration_no_access)
            full -> context.getString(R.string.app_integration_max_overwrites)
            else -> null
        }
        listOf(binding.appIntegrationAddMembers, binding.appIntegrationAddChannels).forEach {
            it.alpha = if (addDisabledReason == null) 1f else DISABLED_ALPHA
            it.tag = addDisabledReason
        }
        val targets = AppIntegrationRules.sortTargets(guildId, permissions.mapNotNull { target(context, model, it) })
        bindTargets(
            binding.appIntegrationMembers,
            targets.filter { it.permission.type != TYPE_CHANNEL },
            R.string.integrations_application_command_role_member_none_selected,
            model,
            permissions,
            access,
        )
        bindTargets(
            binding.appIntegrationChannels,
            targets.filter { it.permission.type == TYPE_CHANNEL },
            R.string.integrations_application_command_channel_none_selected,
            model,
            permissions,
            access,
        )
        bindCommands(binding, model)
    }

    /** The overwrite as a row, or null when the user cannot see what it points at. */
    private fun target(context: Context, model: Model, permission: ApplicationCommandPermission): AppIntegrationRules.Target? =
        when (permission.type) {
            TYPE_CHANNEL -> if (permission.id == AppIntegrationRules.allChannelsId(guildId)) {
                AppIntegrationRules.Target(permission, context.getString(R.string.integrations_application_all_channels), true)
            } else {
                val channel = model.channels[permission.id]
                if (channel == null || !PermissionUtils.can(Permission.VIEW_CHANNEL, model.channelPermissions[channel.id])) null
                else AppIntegrationRules.Target(permission, channel.name.orEmpty(), true)
            }
            TYPE_ROLE -> if (permission.id == guildId) {
                AppIntegrationRules.Target(permission, EVERYONE, true)
            } else {
                model.roles[permission.id]?.let { AppIntegrationRules.Target(permission, it.name, model.canEdit(it), it.position) }
            }
            TYPE_USER -> model.users[permission.id]?.let { user ->
                AppIntegrationRules.Target(
                    permission,
                    user.getDisplayName(model.members[user.id]?.identityNick()),
                    model.canManageMember(user.id),
                )
            }
            else -> null
        }

    private fun bindTargets(
        group: MessageMenuGroup,
        targets: List<AppIntegrationRules.Target>,
        emptyText: Int,
        model: Model,
        permissions: List<ApplicationCommandPermission>,
        access: Boolean,
    ) {
        group.removeAllViews()
        val inflater = LayoutInflater.from(group.context)
        if (targets.isEmpty()) {
            val row = WidgetServerSettingsAppIntegrationTargetBinding.inflate(inflater, group, true)
            row.appIntegrationTargetGlyph.isVisible = false
            row.appIntegrationTargetName.setText(emptyText)
            row.appIntegrationTargetName.setTextColor(ColorCompat.getThemedColor(group.context, R.attr.colorHeaderSecondary))
        }
        for (target in targets) {
            val row = WidgetServerSettingsAppIntegrationTargetBinding.inflate(inflater, group, true)
            bindTargetIdentity(row, target, model)
            val permission = target.permission
            val lockReason = lockReason(group.context, model, target, access)
            row.appIntegrationTargetToggle.isVisible = true
            row.appIntegrationTargetToggle.alpha = if (lockReason == null) 1f else DISABLED_ALPHA
            row.appIntegrationTargetDeny.isChecked = !permission.permission
            row.appIntegrationTargetAllow.isChecked = permission.permission
            row.appIntegrationTargetDeny.setOnClickListener { change(permissions, target, false, lockReason) }
            row.appIntegrationTargetAllow.setOnClickListener { change(permissions, target, true, lockReason) }
            val removable = access && !AppIntegrationRules.isDefault(guildId, permission)
            row.appIntegrationTargetRemove.isVisible = removable
            row.appIntegrationTargetRemove.setOnClickListener {
                commit(AppIntegrationRules.remove(permissions, permission), target.name, removal = permission)
            }
        }
        group.refresh()
    }

    private fun bindTargetIdentity(row: WidgetServerSettingsAppIntegrationTargetBinding, target: AppIntegrationRules.Target, model: Model) {
        val context = row.root.context
        val permission = target.permission
        row.appIntegrationTargetName.text = target.name
        val user = if (permission.type == TYPE_USER) model.users[permission.id] else null
        row.appIntegrationTargetAvatar.isVisible = user != null
        row.appIntegrationTargetGlyph.isVisible = user == null
        if (user != null) {
            IconUtils.setIcon(row.appIntegrationTargetAvatar, IconUtils.getForUser(user), R.dimen.avatar_size_small)
            return
        }
        val (glyph, tint) = glyphFor(context, model, permission)
        row.appIntegrationTargetGlyph.setImageResource(glyph)
        ImageViewCompat.setImageTintList(row.appIntegrationTargetGlyph, ColorStateList.valueOf(tint))
    }

    private fun lockReason(context: Context, model: Model, target: AppIntegrationRules.Target, access: Boolean): String? = when {
        !access -> context.getString(R.string.app_integration_no_access)
        target.canWrite -> null
        target.permission.type == TYPE_USER && target.permission.id == model.meId -> context.getString(R.string.app_integration_locked_self)
        target.permission.type == TYPE_USER -> context.getString(R.string.app_integration_locked_user)
        else -> context.getString(R.string.app_integration_locked_role)
    }

    private fun change(
        permissions: List<ApplicationCommandPermission>,
        target: AppIntegrationRules.Target,
        allow: Boolean,
        lockReason: String?,
    ) {
        if (lockReason != null) {
            AppToast.show(this, lockReason)
            render()
            return
        }
        if (target.permission.permission == allow) return
        commit(AppIntegrationRules.set(permissions, target.permission, allow), target.name, removal = null)
    }

    /**
     * Saves [next] as the app's overwrites, unless it would lock the user out of the commands. The
     * change shows at once and reverts if the server refuses it.
     */
    private fun commit(next: List<ApplicationCommandPermission>, lockoutName: String?, removal: ApplicationCommandPermission?) {
        val model = model ?: return
        if (busy) return
        if (!hasAccess(model, next)) {
            showLockout(lockoutName, removal)
            render()
            return
        }
        val previous = stored
        stored = next
        busy = true
        render()
        val appId = model.application.id
        RestAPI.api.updateApplicationCommandPermissions(appId, guildId, appId, AppIntegrationRules.toRequest(guildId, next))
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    stored = previous
                    busy = false
                    render()
                },
            ) {
                stored = it.permissions.orEmpty()
                busy = false
                render()
            }
    }

    private fun showLockout(name: String?, removal: ApplicationCommandPermission?) {
        val context = context ?: return
        val body = when {
            removal?.type == TYPE_USER -> I18nSpans.render(context.getString(R.string.app_integration_lockout_remove_self))
            removal != null -> I18nSpans.render(context.getString(R.string.app_integration_lockout_remove_role), "name" to name)
            else -> I18nSpans.render(context.getString(R.string.app_integration_lockout_deny), "name" to name)
        }
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = context.getString(R.string.app_integration_lockout_title),
            bodyText = body,
            okText = context.getString(R.string.okay),
        )
    }

    private fun bindCommands(binding: WidgetServerSettingsAppIntegrationBinding, model: Model) {
        val context = binding.root.context
        val group = binding.appIntegrationCommands
        val commands = commands
        group.removeAllViews()
        if (commands != null) {
            val inflater = LayoutInflater.from(context)
            for (command in commands) {
                val row = WidgetServerSettingsAppIntegrationTargetBinding.inflate(inflater, group, true)
                val chat = command.type == ApplicationCommandIndexCommand.TYPE_CHAT_INPUT
                row.appIntegrationTargetName.text = if (chat) "/${command.name}" else command.name
                row.appIntegrationTargetGlyph.setImageResource(if (chat) R.drawable.ic_slash_command_24dp else R.drawable.ic_app_integration_bot_24dp)
                ImageViewCompat.setImageTintList(
                    row.appIntegrationTargetGlyph,
                    ColorStateList.valueOf(ColorCompat.getThemedColor(context, R.attr.colorInteractiveNormal)),
                )
                row.appIntegrationTargetValue.isVisible = command.id in overriddenCommandIds
            }
        }
        group.refresh()
        binding.appIntegrationCommandsEmpty.isVisible = commands.isNullOrEmpty()
        binding.appIntegrationCommandsEmpty.setText(
            if (commands == null) R.string.app_integration_loading_commands else R.string.integrations_application_no_commands,
        )
    }

    private fun renderBot(binding: WidgetServerSettingsAppIntegrationBinding, model: Model) {
        val context = binding.root.context
        val bot = model.application.bot
        binding.appIntegrationBotSection.isVisible = true
        binding.appIntegrationBotCard.isVisible = bot != null
        binding.appIntegrationNoBot.isVisible = bot == null
        if (bot == null) return
        val botUser = CoreUser(bot)
        IconUtils.setIcon(binding.appIntegrationBotAvatar, IconUtils.getForUser(botUser), R.dimen.avatar_size_medium)
        binding.appIntegrationBotName.configureUsername(botUser.getDisplayName(model.members[bot.id]?.identityNick()))
        binding.appIntegrationBotName.configureTag(
            true,
            R.string.app_integration_app_tag,
            botUser.publicFlags and UserFlags.VERIFIED_BOT != 0,
        )
        val role = model.botRole
        binding.appIntegrationBotRoleRow.isVisible = role != null
        binding.appIntegrationBotPermissions.isVisible = role != null
        if (role != null) {
            binding.appIntegrationBotRole.updateView(listOf(role), guildId)
            val flags = RolesSettingsPermissions.guildPermissionSpec(model.guild.features).flatMap { it.permissions }.map { it.flag }
            val count = AppIntegrationRules.grantedCount(role.permissions, flags, Permission.ADMINISTRATOR)
            binding.appIntegrationBotPermissionsCount.text =
                context.i18nPlural(R.plurals.app_integration_permissions_granted, count, "count" to count)
            binding.appIntegrationBotPermissions.setOnClickListener {
                RolesSettingsPermissions.launch(context, guildId, role.id)
            }
        }
        binding.appIntegrationBotCard.refresh()
    }

    private fun renderWebhooks(binding: WidgetServerSettingsAppIntegrationBinding, model: Model) {
        val group = binding.appIntegrationWebhooks
        val webhooks = webhooks
        group.removeAllViews()
        val inflater = LayoutInflater.from(group.context)
        webhooks.orEmpty().forEach { webhook ->
            val row = WidgetServerSettingsIntegrationsAppItemBinding.inflate(inflater, group, true)
            row.integrationsAppItemName.text = webhook.name
            IconUtils.setIcon(
                row.integrationsAppItemIcon,
                IconUtils.getForUser(webhook.id, webhook.avatar, isWebhook = true),
                R.dimen.avatar_size_standard,
            )
            val created = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(SnowflakeUtils.toTimestamp(webhook.id)))
            row.integrationsAppItemSubtitle.text = group.context.i18nFormat(R.string.integration_created_date, "timestamp" to created)
            row.root.setOnClickListener { WidgetWebhookEdit.launch(group.context, webhook) }
        }
        group.refresh()
        val empty = binding.appIntegrationWebhooksEmpty
        when {
            !model.canManageWebhooks -> empty.setText(R.string.app_integration_no_webhook_permission)
            webhooks != null -> empty.setText(R.string.integrations_application_no_webhooks)
        }
        empty.isVisible = !model.canManageWebhooks || webhooks?.isEmpty() == true
    }

    private fun renderRemove(binding: WidgetServerSettingsAppIntegrationBinding, model: Model) {
        val canRemove = model.canRemove
        binding.appIntegrationRemove.alpha = if (canRemove) 1f else DISABLED_ALPHA
        binding.appIntegrationRemove.isEnabled = canRemove
        binding.appIntegrationRemoveSummary.setText(
            if (canRemove) R.string.app_integration_remove_summary else R.string.integrations_application_remove_no_permissions,
        )
    }

    private fun openAddSheet(mode: Int) {
        val model = model ?: return
        val permissions = current() ?: return
        val reason = (if (mode == AppIntegrationAddSheet.MODE_CHANNELS) _binding?.appIntegrationAddChannels else _binding?.appIntegrationAddMembers)?.tag as? String
        if (reason != null) {
            AppToast.show(this, reason)
            return
        }
        AppIntegrationAddSheet.show(this, guildId, integrationId, mode, permissions)
    }

    private fun confirmRemove() {
        val model = model ?: return
        if (!model.canRemove || busy) return
        val name = model.application.name
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = requireContext().i18nFormat(R.string.integrations_application_remove_title, "applicationName" to name),
            bodyText = I18nSpans.render(getString(R.string.integrations_application_remove_body).trim(), "applicationName" to name),
            okText = getString(R.string.app_integration_remove_app),
            cancelText = getString(R.string.cancel),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> remove() }),
        )
    }

    private fun remove() {
        busy = true
        render()
        RestAPI.api.deleteGuildIntegration(guildId, integrationId)
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    busy = false
                    render()
                    WidgetNoticeDialog.show(
                        fragmentManager = parentFragmentManager,
                        headerText = getString(R.string.integrations_application_remove_error_title),
                        bodyText = getString(R.string.integrations_application_remove_error),
                        okText = getString(R.string.okay),
                    )
                },
                onCompleted = { appActivity?.finish() },
            ) { }
    }

    internal sealed class Load {
        object Pending : Load()
        object Missing : Load()
        data class Ready(val model: Model) : Load()
    }

    /** What the page and its add sheet need from the stores. */
    internal data class Model(
        val guild: Guild,
        val integration: ModelGuildIntegration,
        val application: Application,
        val meId: Long,
        val myRoleIds: List<Long>,
        val owner: Boolean,
        val admin: Boolean,
        val canManageRoles: Boolean,
        val canManageGuild: Boolean,
        val canManageWebhooks: Boolean,
        val roles: Map<Long, GuildRole>,
        val highestRole: GuildRole?,
        val members: Map<Long, GuildMember>,
        val users: Map<Long, User>,
        val channels: Map<Long, Channel>,
        val channelPermissions: Map<Long, Long>,
    ) {
        /** The role Discord made for the app's bot. */
        val botRole: GuildRole?
            get() = application.bot?.let { bot -> roles.values.firstOrNull { it.tags?.botId == bot.id.toString() } }

        /** Desktop's `isRoleHigher`: the owner outranks every role, anyone else only those below their highest. */
        fun canEdit(role: GuildRole) = owner || RoleUtils.rankIsHigher(highestRole, role)

        /** Desktop's `canManageUser`: never the owner; otherwise only members ranked below the user. */
        fun canManageMember(userId: Long) = when {
            userId == guild.ownerId -> false
            owner -> true
            else -> RoleUtils.rankIsHigher(highestRole, RoleUtils.getHighestRole(roles, members[userId]))
        }

        /** Remove App needs Manage Server and, for a bot, a rank above the bot's highest role. */
        val canRemove: Boolean
            get() {
                val bot = application.bot ?: return canManageGuild
                if (!canManageGuild) return false
                if (owner) return true
                val botHighest = members[bot.id]?.let { RoleUtils.getHighestRole(roles, it) } ?: botRole
                return RoleUtils.rankIsHigher(highestRole, botHighest)
            }

        companion object {
            fun observe(guildId: Long, integrationId: Long): Observable<Load> = StoreStream.getUsers().observeMe().flatMap { me ->
                Observable.combineLatest(
                    StoreStream.getGuilds().observeGuild(guildId),
                    StoreStream.getPermissions().observePermissionsForGuild(guildId),
                    StoreStream.getGuildIntegrations().get(guildId),
                    StoreStream.getGuilds().observeRoles(guildId),
                    StoreStream.getGuilds().observeComputed(guildId),
                    StoreStream.getUsers().observeAllUsers(),
                    StoreStream.getChannels().observeChannelsForGuild(guildId),
                    StoreStream.getPermissions().observeChannelPermissionsForGuild(guildId),
                ) { guild, permissions, integrations, roles, members, users, channels, channelPermissions ->
                    if (guild == null || integrations == null) return@combineLatest Load.Pending
                    val integration = integrations[integrationId]
                    val application = integration?.application ?: return@combineLatest Load.Missing
                    val member = members[me.id]
                    Load.Ready(
                        Model(
                            guild = guild,
                            integration = integration,
                            application = application,
                            meId = me.id,
                            myRoleIds = member?.getRoles().orEmpty(),
                            owner = guild.ownerId == me.id,
                            admin = PermissionUtils.can(Permission.ADMINISTRATOR, permissions),
                            canManageRoles = PermissionUtils.can(Permission.MANAGE_ROLES, permissions),
                            canManageGuild = PermissionUtils.can(Permission.MANAGE_GUILD, permissions),
                            canManageWebhooks = PermissionUtils.can(Permission.MANAGE_WEBHOOKS, permissions),
                            roles = roles,
                            highestRole = RoleUtils.getHighestRole(roles, member),
                            members = members,
                            users = users,
                            channels = channels,
                            channelPermissions = channelPermissions,
                        ),
                    )
                }
            }.computationLatest().distinctUntilChanged()
        }
    }

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val EXTRA_INTEGRATION_ID = "INTENT_EXTRA_INTEGRATION_ID"
        private const val HTTP_NOT_FOUND = 404
        private const val DISABLED_ALPHA = 0.5f
        private const val EVERYONE = "@everyone"

        /** A role's shield in its colour (the default grey for @everyone), or the channel's type glyph. */
        internal fun glyphFor(context: Context, model: Model, permission: ApplicationCommandPermission): Pair<Int, Int> {
            val muted = ColorCompat.getThemedColor(context, R.attr.colorInteractiveNormal)
            return when (permission.type) {
                TYPE_ROLE -> {
                    val role = model.roles[permission.id]
                    val color = if (role == null || RoleUtils.isDefaultColor(role)) muted else RoleUtils.getOpaqueColor(role)
                    R.drawable.ic_person_shield_24dp to color
                }
                else -> {
                    val type = model.channels[permission.id]?.type
                    val voice = type == Channel.GUILD_VOICE || type == Channel.GUILD_STAGE_VOICE
                    (if (voice) R.drawable.ic_channel_voice else R.drawable.ic_channel_text) to muted
                }
            }
        }

        fun launch(context: Context, guildId: Long, integrationId: Long) = SettingsNavigation.launch(
            context,
            WidgetServerSettingsAppIntegration::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId).putExtra(EXTRA_INTEGRATION_ID, integrationId),
        )
    }
}
