package com.discord.widgets.servers.roles

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.api.role.GuildRole
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.databinding.RolesSettingsPermissionRowBinding
import com.discord.databinding.RolesSettingsPermissionsBinding
import com.discord.databinding.RolesSettingsSectionTitleBinding
import com.discord.i18n.I18nSpans
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.settings.SettingsNavigation
import rx.Observable

/**
 * Manticord: React Native's role permissions (`GuildSettingsRoleEditPermissions`), also the screen
 * @everyone opens straight into ("Default Permissions").
 *
 * The switches follow RN's guild permission spec, filtered by the search on their titles. A
 * permission the user lacks, or would lose by turning it off on their own role, cannot be changed.
 * Edits are saved together; leaving with unsaved edits asks first. RN's "Start with one of our
 * templates" link and the onboarding-prompt notice are not ported.
 */
class RolesSettingsPermissions : AppFragment(R.layout.roles_settings_permissions) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private val roleId get() = mostRecentIntent.getLongExtra(EXTRA_ROLE_ID, 0L)
    private var _binding: RolesSettingsPermissionsBinding? = null
    private val binding get() = requireNotNull(_binding)
    private val adapter = Adapter()
    private var model: Model? = null
    private var original: Long? = null
    private var draft: Long? = null
    private var query = ""
    private var saving = false
    private var leaving = false

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = RolesSettingsPermissionsBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()?.setNavigationOnClickListener {
            if (!handleBackPress()) appActivity?.onBackPressed()
        }
        setActionBarOptionsMenu(R.menu.menu_roles_settings_save, onSelected = { save() })
        setOnBackPressed(::handleBackPress)
        binding.rolesPermissionsSearch.bindTextWatcher(this) {
            query = it
            render()
        }
        binding.rolesPermissionsRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.rolesPermissionsRecycler.adapter = adapter
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        Model.observe(guildId, roleId).computationLatest().ui(this).appSubscribe(javaClass) { next ->
            if (next == null) {
                if (!leaving) appActivity?.finish()
                return@appSubscribe
            }
            model = next
            if (draft == null || draft == original) draft = next.role.permissions
            original = next.role.permissions
            render()
        }
    }

    private fun render() {
        val binding = _binding ?: return
        val model = model ?: return
        val context = binding.root.context
        setActionBarTitle(model.role.name)
        setActionBarSubtitle(R.string.roles_settings_permissions)
        val sections = filterSpec(guildPermissionSpec(model.features), query) { context.getString(it) }
        binding.rolesPermissionsEmpty.isVisible = sections.isEmpty()
        binding.rolesPermissionsEmpty.text =
            I18nSpans.render(context.getString(R.string.roles_settings_no_permissions), "query" to query.trim())
        binding.rolesPermissionsRecycler.isVisible = sections.isNotEmpty()
        adapter.submit(sections)
        appActivity?.toolbar?.menu?.findItem(R.id.menu_roles_settings_save_changes)?.isVisible =
            !saving && draft != null && draft != original
    }

    private fun toggle(flag: Long, on: Boolean) {
        val current = draft ?: return
        draft = if (on) current or flag else current and flag.inv()
        render()
    }

    private fun save(onSaved: () -> Unit = ::leave) {
        val permissions = draft ?: return
        if (saving) return
        saving = true
        render()
        binding.rolesPermissionsDimmer.setDimmed(true)
        RestAPI.api.updateRole(guildId, roleId, RestAPIParams.Role(id = roleId, permissions = permissions))
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    saving = false
                    render()
                    AppToast.show(context, R.string.error_occurred_try_again)
                },
                onTerminated = { _binding?.rolesPermissionsDimmer?.setDimmed(false) },
                onCompleted = {
                    saving = false
                    original = permissions
                    AppToast.show(context, R.string.roles_settings_changes_saved)
                    onSaved()
                },
            ) { }
    }

    private fun leave() {
        leaving = true
        appActivity?.onBackPressed()
    }

    private fun handleBackPress(): Boolean {
        if (leaving || saving || draft == null || draft == original) return false
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = getString(R.string.roles_settings_unsaved_title),
            bodyText = getString(R.string.roles_settings_unsaved_body),
            okText = getString(R.string.yes_text),
            cancelText = getString(R.string.roles_settings_dont_save),
            listenerMap = mapOf(
                R.id.notice_ok to { _: View -> save() },
                R.id.CANCEL_BUTTON to { _: View -> leave() },
            ),
        )
        return true
    }

    private sealed class Row {
        data class Title(@StringRes val title: Int) : Row()
        data class Item(val permission: PermissionItem, val index: Int, val count: Int) : Row()
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(sections: List<PermissionSection>) {
            rows = sections.flatMap { section ->
                listOf(Row.Title(section.title)) +
                    section.permissions.mapIndexed { index, item -> Row.Item(item, index, section.permissions.size) }
            }
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Title) TYPE_TITLE else TYPE_ITEM

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_TITLE) {
                object : RecyclerView.ViewHolder(RolesSettingsSectionTitleBinding.inflate(inflater, parent, false).root) {}
            } else {
                object : RecyclerView.ViewHolder(RolesSettingsPermissionRowBinding.inflate(inflater, parent, false).root) {}
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Title -> RolesSettingsSectionTitleBinding.bind(holder.itemView).rolesSectionTitle.apply {
                    setText(row.title)
                    ViewCompat.setAccessibilityHeading(this, true)
                }
                is Row.Item -> bindItem(RolesSettingsPermissionRowBinding.bind(holder.itemView), row)
            }
        }

        private fun bindItem(b: RolesSettingsPermissionRowBinding, row: Row.Item) {
            val model = model ?: return
            val setting = b.rolesPermissionSwitch
            val context = setting.context
            val flag = row.permission.flag
            setting.setBackgroundResource(RolesSettingsList.groupedBackground(row.index, row.count))
            setting.setText(context.getString(row.permission.title))
            setting.setSubtext(I18nSpans.render(context.getString(row.permission.description)))
            setting.setOnCheckedListener(null)
            setting.setChecked((draft ?: 0L) and flag == flag, false)
            if (model.disabled(flag)) {
                setting.setDisabledTooltip(if (model.locked) R.string.help_role_locked else R.string.help_role_locked_mine)
            } else {
                setting.setContainerClickListener { setting.setChecked(!setting.isChecked, true) }
                setting.setOnCheckedListener { toggle(flag, it) }
            }
        }
    }

    data class Model(
        val role: GuildRole,
        val features: Set<GuildFeature>,
        val locked: Boolean,
        val owner: Boolean,
        /** The user's guild-level permissions. */
        val myPermissions: Long,
        /** What the user would have from every other role they hold, @everyone included. */
        val myOtherPermissions: Long,
        /** Whether the user holds this role, so changing it changes their own permissions. */
        val holdsRole: Boolean,
    ) {
        /**
         * RN's row gate: locked roles, permissions the user lacks, and permissions they would lose
         * by turning them off on a role they hold are read-only. The owner is never limited.
         */
        fun disabled(flag: Long): Boolean {
            if (locked) return true
            if (owner) return false
            if (!has(myPermissions, flag)) return true
            if (!holdsRole) return false
            return !has(myOtherPermissions or (role.permissions and flag.inv()), flag)
        }

        companion object {
            fun observe(guildId: Long, roleId: Long): Observable<Model?> = StoreStream.getUsers().observeMe().flatMap { me ->
                Observable.combineLatest(
                    StoreStream.getGuilds().observeGuild(guildId),
                    StoreStream.getGuilds().observeComputed(guildId).map { it[me.id] },
                    StoreStream.getGuilds().observeRoles(guildId),
                    StoreStream.getPermissions().observePermissionsForGuild(guildId),
                ) { guild, member, roles, permissions -> create(me.id, guild, member, roles, permissions, roleId) }
            }.distinctUntilChanged()

            internal fun create(
                meId: Long,
                guild: Guild?,
                member: GuildMember?,
                roles: Map<Long, GuildRole>,
                permissions: Long?,
                roleId: Long,
            ): Model? {
                val role = roles[roleId] ?: return null
                if (guild == null || member == null) return null
                val owner = guild.ownerId == meId
                val memberRoles = member.getRoles() + guild.id
                return Model(
                    role = role,
                    features = guild.features,
                    locked = !owner && !RoleUtils.rankIsHigher(RoleUtils.getHighestRole(roles, member), role),
                    owner = owner,
                    myPermissions = permissions ?: 0L,
                    myOtherPermissions = memberRoles.filter { it != roleId }.mapNotNull(roles::get)
                        .fold(0L) { acc, other -> acc or other.permissions },
                    holdsRole = roleId in memberRoles,
                )
            }
        }
    }

    data class PermissionItem(val flag: Long, @StringRes val title: Int, @StringRes val description: Int)

    data class PermissionSection(@StringRes val title: Int, val permissions: List<PermissionItem>)

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val EXTRA_ROLE_ID = "INTENT_EXTRA_ROLE_ID"
        private const val TYPE_TITLE = 0
        private const val TYPE_ITEM = 1

        private fun has(permissions: Long, flag: Long) =
            permissions and Permission.ADMINISTRATOR != 0L || permissions and flag == flag

        private val ITEMS = listOf(
            PermissionItem(Permission.VIEW_CHANNEL, R.string.role_permissions_view_channel, R.string.role_permissions_view_channel_description),
            PermissionItem(Permission.MANAGE_CHANNELS, R.string.manage_channels, R.string.role_permissions_manage_channels_description),
            PermissionItem(Permission.MANAGE_ROLES, R.string.manage_roles, R.string.role_permissions_manage_roles_description),
            PermissionItem(Permission.CREATE_GUILD_EXPRESSIONS, R.string.create_expressions, R.string.role_permissions_create_expressions_description),
            PermissionItem(Permission.MANAGE_GUILD_EXPRESSIONS, R.string.manage_expressions, R.string.role_permissions_manage_expressions_description),
            PermissionItem(Permission.VIEW_AUDIT_LOG, R.string.view_audit_log, R.string.role_permissions_view_audit_log_description),
            PermissionItem(Permission.VIEW_GUILD_ANALYTICS, R.string.view_guild_analytics, R.string.role_permissions_view_guild_analytics_description),
            PermissionItem(Permission.VIEW_CREATOR_MONETIZATION_ANALYTICS, R.string.view_creator_monetization_analytics, R.string.role_permissions_view_creator_monetization_analytics_description),
            PermissionItem(Permission.MANAGE_WEBHOOKS, R.string.manage_webhooks, R.string.role_permissions_manage_webhooks_description),
            PermissionItem(Permission.MANAGE_GUILD, R.string.manage_server, R.string.role_permissions_manage_server_description),
            PermissionItem(Permission.CREATE_INSTANT_INVITE, R.string.create_instant_invite, R.string.role_permissions_create_instant_invite_description),
            PermissionItem(Permission.CHANGE_NICKNAME, R.string.change_nickname, R.string.role_permissions_change_nickname_description),
            PermissionItem(Permission.MANAGE_NICKNAMES, R.string.manage_nicknames, R.string.role_permissions_manage_nicknames_description),
            // RN shows the manual-approval wording unconditionally (showMembershipManualApprovalPermissions).
            PermissionItem(Permission.KICK_MEMBERS, R.string.kick_members_and_review_applications, R.string.role_permissions_kick_members_and_review_application_description),
            PermissionItem(Permission.BAN_MEMBERS, R.string.ban_members, R.string.role_permissions_ban_members_description),
            PermissionItem(Permission.MODERATE_MEMBERS, R.string.moderate_member, R.string.role_permissions_moderate_member_description),
            PermissionItem(Permission.SEND_MESSAGES, R.string.send_messages, R.string.role_permissions_send_messages_description),
            PermissionItem(Permission.SEND_MESSAGES_IN_THREADS, R.string.send_messages_in_threads, R.string.role_permissions_send_messages_in_threads_description),
            PermissionItem(Permission.CREATE_PUBLIC_THREADS, R.string.create_public_threads, R.string.role_permissions_create_public_threads_description),
            PermissionItem(Permission.CREATE_PRIVATE_THREADS, R.string.create_private_threads, R.string.role_permissions_create_private_threads_description),
            PermissionItem(Permission.EMBED_LINKS, R.string.embed_links, R.string.role_permissions_embed_links_description),
            PermissionItem(Permission.ATTACH_FILES, R.string.attach_files, R.string.role_permissions_attach_files_description),
            PermissionItem(Permission.ADD_REACTIONS, R.string.add_reactions, R.string.role_permissions_add_reactions_description),
            PermissionItem(Permission.USE_EXTERNAL_EMOJIS, R.string.role_permissions_use_external_emojis, R.string.role_permissions_use_external_emojis_description),
            PermissionItem(Permission.USE_EXTERNAL_STICKERS, R.string.role_permissions_use_external_stickers, R.string.role_permissions_use_external_stickers_description),
            PermissionItem(Permission.MENTION_EVERYONE, R.string.mention_everyone, R.string.role_permissions_mention_everyone_description),
            PermissionItem(Permission.MANAGE_MESSAGES, R.string.manage_messages, R.string.role_permissions_manage_messages_description),
            PermissionItem(Permission.PIN_MESSAGES, R.string.pin_messages, R.string.role_permissions_pin_messages_description),
            PermissionItem(Permission.MANAGE_OFFICIAL_MESSAGES, R.string.role_permissions_manage_official_messages, R.string.role_permissions_manage_official_messages_description),
            PermissionItem(Permission.BYPASS_SLOWMODE, R.string.bypass_slowmode, R.string.role_permissions_bypass_slowmode_description),
            PermissionItem(Permission.MANAGE_THREADS, R.string.manage_threads, R.string.role_permissions_manage_threads_description),
            PermissionItem(Permission.READ_MESSAGE_HISTORY, R.string.read_message_history, R.string.role_permissions_read_message_history_description),
            PermissionItem(Permission.SEND_TTS_MESSAGES, R.string.send_tts_messages, R.string.send_tts_messages_description),
            PermissionItem(Permission.SEND_VOICE_MESSAGES, R.string.role_permissions_send_voice_message, R.string.role_permissions_send_voice_message_guild_description),
            PermissionItem(Permission.SEND_POLLS, R.string.role_permissions_send_polls, R.string.role_permissions_send_polls_description),
            PermissionItem(Permission.CONNECT, R.string.connect, R.string.role_permissions_connect_description),
            PermissionItem(Permission.SPEAK, R.string.speak, R.string.role_permissions_speak_description),
            PermissionItem(Permission.STREAM, R.string.video, R.string.role_permissions_stream_description),
            PermissionItem(Permission.USE_SOUNDBOARD, R.string.use_soundboard, R.string.role_permissions_use_soundboard_description),
            PermissionItem(Permission.USE_EXTERNAL_SOUNDS, R.string.use_external_sounds, R.string.role_permissions_use_external_sounds_description),
            PermissionItem(Permission.USE_VAD, R.string.use_vad, R.string.role_permissions_use_vad_description),
            PermissionItem(Permission.PRIORITY_SPEAKER, R.string.priority_speaker, R.string.role_permissions_priority_speaker_description),
            PermissionItem(Permission.MUTE_MEMBERS, R.string.mute_members, R.string.role_permissions_mute_members_description),
            PermissionItem(Permission.DEAFEN_MEMBERS, R.string.deafen_members, R.string.role_permissions_deafen_members_description),
            PermissionItem(Permission.MOVE_MEMBERS, R.string.move_members, R.string.role_permissions_move_members_description),
            PermissionItem(Permission.SET_VOICE_CHANNEL_STATUS, R.string.voice_channel_status_permission_title, R.string.voice_channel_status_permission_description),
            PermissionItem(Permission.USE_APPLICATION_COMMANDS, R.string.role_permissions_use_application_commands, R.string.role_permissions_use_application_commands_guild_description),
            PermissionItem(Permission.USE_EMBEDDED_ACTIVITIES, R.string.use_embedded_activities, R.string.role_permissions_use_embedded_activities_description),
            PermissionItem(Permission.USE_EXTERNAL_APPS, R.string.role_permissions_use_external_apps, R.string.role_permissions_use_external_apps_guild_description),
            PermissionItem(Permission.REQUEST_TO_SPEAK, R.string.request_to_speak, R.string.role_permissions_request_to_speak_description),
            PermissionItem(Permission.CREATE_EVENTS, R.string.create_events, R.string.role_permissions_create_events_description),
            PermissionItem(Permission.MANAGE_EVENTS, R.string.manage_events, R.string.role_permissions_manage_events_description),
            PermissionItem(Permission.ADMINISTRATOR, R.string.administrator, R.string.role_permissions_administrator_description),
        ).associateBy { it.flag }

        private fun section(@StringRes title: Int, vararg flags: Long) =
            PermissionSection(title, flags.map { ITEMS.getValue(it) })

        /**
         * RN's `generateGuildPermissionSpec`, in its order. Server Insights needs Community,
         * Official Messages a verified guild, creator analytics a monetizable one, and the Stage
         * section Community. External sounds sit only under voice: the text-section copy is behind
         * RN's soundmoji experiment.
         */
        internal fun guildPermissionSpec(features: Set<GuildFeature>): List<PermissionSection> {
            val hidden = buildSet {
                if (GuildFeature.COMMUNITY !in features) add(Permission.VIEW_GUILD_ANALYTICS)
                if (GuildFeature.VERIFIED !in features) add(Permission.MANAGE_OFFICIAL_MESSAGES)
                if (GuildFeature.CREATOR_MONETIZABLE !in features && GuildFeature.CREATOR_MONETIZABLE_PROVISIONAL !in features) {
                    add(Permission.VIEW_CREATOR_MONETIZATION_ANALYTICS)
                }
            }
            return listOfNotNull(
                section(
                    R.string.role_permissions_section_general_guild,
                    Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNELS, Permission.MANAGE_ROLES,
                    Permission.CREATE_GUILD_EXPRESSIONS, Permission.MANAGE_GUILD_EXPRESSIONS, Permission.VIEW_AUDIT_LOG,
                    Permission.VIEW_GUILD_ANALYTICS, Permission.VIEW_CREATOR_MONETIZATION_ANALYTICS,
                    Permission.MANAGE_WEBHOOKS, Permission.MANAGE_GUILD,
                ),
                section(
                    R.string.role_permissions_section_membership,
                    Permission.CREATE_INSTANT_INVITE, Permission.CHANGE_NICKNAME, Permission.MANAGE_NICKNAMES,
                    Permission.KICK_MEMBERS, Permission.BAN_MEMBERS, Permission.MODERATE_MEMBERS,
                ),
                section(
                    R.string.role_permissions_section_text,
                    Permission.SEND_MESSAGES, Permission.SEND_MESSAGES_IN_THREADS, Permission.CREATE_PUBLIC_THREADS,
                    Permission.CREATE_PRIVATE_THREADS, Permission.EMBED_LINKS, Permission.ATTACH_FILES,
                    Permission.ADD_REACTIONS, Permission.USE_EXTERNAL_EMOJIS, Permission.USE_EXTERNAL_STICKERS,
                    Permission.MENTION_EVERYONE, Permission.MANAGE_MESSAGES, Permission.PIN_MESSAGES,
                    Permission.MANAGE_OFFICIAL_MESSAGES, Permission.BYPASS_SLOWMODE, Permission.MANAGE_THREADS,
                    Permission.READ_MESSAGE_HISTORY, Permission.SEND_TTS_MESSAGES, Permission.SEND_VOICE_MESSAGES,
                    Permission.SEND_POLLS,
                ),
                section(
                    R.string.role_permissions_section_voice,
                    Permission.CONNECT, Permission.SPEAK, Permission.STREAM, Permission.USE_SOUNDBOARD,
                    Permission.USE_EXTERNAL_SOUNDS, Permission.USE_VAD, Permission.PRIORITY_SPEAKER,
                    Permission.MUTE_MEMBERS, Permission.DEAFEN_MEMBERS, Permission.MOVE_MEMBERS,
                    Permission.SET_VOICE_CHANNEL_STATUS,
                ),
                section(
                    R.string.role_permissions_section_apps,
                    Permission.USE_APPLICATION_COMMANDS, Permission.USE_EMBEDDED_ACTIVITIES, Permission.USE_EXTERNAL_APPS,
                ),
                if (GuildFeature.COMMUNITY in features) section(R.string.role_permissions_section_stage, Permission.REQUEST_TO_SPEAK) else null,
                section(R.string.role_permissions_section_guild_events, Permission.CREATE_EVENTS, Permission.MANAGE_EVENTS),
                section(R.string.role_permissions_section_advanced, Permission.ADMINISTRATOR),
            ).map { it.copy(permissions = it.permissions.filter { item -> item.flag !in hidden }) }
        }

        /** RN's search: a case-insensitive substring of the title; sections left empty drop out. */
        internal fun filterSpec(
            spec: List<PermissionSection>,
            query: String,
            titleOf: (Int) -> String,
        ): List<PermissionSection> {
            val needle = query.trimStart().lowercase()
            return spec.map { section -> section.copy(permissions = section.permissions.filter { titleOf(it.title).lowercase().contains(needle) }) }
                .filter { it.permissions.isNotEmpty() }
        }

        fun launch(context: Context, guildId: Long, roleId: Long) = SettingsNavigation.launch(
            context,
            RolesSettingsPermissions::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId).putExtra(EXTRA_ROLE_ID, roleId),
        )
    }
}
