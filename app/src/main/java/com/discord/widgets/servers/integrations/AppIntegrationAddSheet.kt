package com.discord.widgets.servers.integrations

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.commands.ApplicationCommandPermission
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_CHANNEL
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_ROLE
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_USER
import com.discord.api.permission.Permission
import com.discord.app.AppBottomSheet
import com.discord.app.AppFragment
import com.discord.databinding.WidgetServerSettingsAppIntegrationAddSheetBinding
import com.discord.databinding.WidgetServerSettingsAppIntegrationTargetBinding
import com.discord.stores.StoreStream
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.widgets.servers.roles.RolesSettingsList
import java.util.concurrent.TimeUnit
import rx.subjects.PublishSubject

/**
 * Manticord: the desktop client's `AddApplicationCommandPermissionModal` as a sheet. Lists the roles
 * and members (or the channels) the app's commands have no overwrite for yet, searches the Gateway
 * for members as the query changes, and hands the ticked targets back to
 * [WidgetServerSettingsAppIntegration], which saves them as allows. Targets the user may not manage
 * are shown but cannot be ticked, and the selection stops at the server's overwrite cap.
 */
class AppIntegrationAddSheet : AppBottomSheet() {
    private val guildId get() = argumentsOrDefault.getLong(ARG_GUILD_ID)
    private val integrationId get() = argumentsOrDefault.getLong(ARG_INTEGRATION_ID)
    private val mode get() = argumentsOrDefault.getInt(ARG_MODE)
    private val existing get() = argumentsOrDefault.getStringArrayList(ARG_EXISTING).orEmpty().toSet()
    private var _binding: WidgetServerSettingsAppIntegrationAddSheetBinding? = null
    private var model: WidgetServerSettingsAppIntegration.Model? = null
    private val selected = linkedSetOf<String>()
    private var query = ""
    private val searches = PublishSubject.create<String>()
    private val adapter = CandidateAdapter()

    override fun getContentViewResId() = R.layout.widget_server_settings_app_integration_add_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetServerSettingsAppIntegrationAddSheetBinding.bind(view)
        _binding = binding
        val channels = mode == MODE_CHANNELS
        binding.appIntegrationAddTitle.setText(
            if (channels) R.string.integrations_application_command_channel_add_button
            else R.string.integrations_application_command_role_member_add_button,
        )
        binding.appIntegrationAddSearch.setHint(
            getString(
                if (channels) R.string.integrations_application_command_channel_search_placeholder
                else R.string.integrations_application_command_role_member_search_placeholder,
            ),
        )
        binding.appIntegrationAddRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.appIntegrationAddRecycler.adapter = adapter
        binding.appIntegrationAddSearch.bindTextWatcher(this) {
            query = it.trim()
            render()
            searches.onNext(query)
        }
        binding.appIntegrationAddConfirm.setOnClickListener { submit() }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        WidgetServerSettingsAppIntegration.Model.observe(guildId, integrationId).ui(this).appSubscribe(javaClass) {
            when (it) {
                is WidgetServerSettingsAppIntegration.Load.Ready -> {
                    model = it.model
                    render()
                }
                WidgetServerSettingsAppIntegration.Load.Missing -> dismiss()
                WidgetServerSettingsAppIntegration.Load.Pending -> Unit
            }
        }
        if (mode == MODE_ROLES_AND_MEMBERS) {
            StoreStream.getGatewayConnection().requestGuildMembers(guildId)
            // As on desktop, unloaded members are found by asking the Gateway for the search text.
            searches.debounce(SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
                .map { it.removePrefix("@") }
                .filter { it.isNotEmpty() }
                .distinctUntilChanged()
                .ui(this)
                .appSubscribe(javaClass) { StoreStream.getGatewayConnection().requestGuildMembers(guildId, it) }
        }
    }

    private fun render() {
        val binding = _binding ?: return
        val model = model ?: return
        val candidates = filter(candidates(model), query, mode).filterNot { it.key in existing }
        adapter.submit(model, candidates)
        val full = existing.size + selected.size >= AppIntegrationRules.MAX_OVERWRITES
        binding.appIntegrationAddLimit.isVisible = full
        binding.appIntegrationAddConfirm.isEnabled = selected.isNotEmpty()
    }

    private fun candidates(model: WidgetServerSettingsAppIntegration.Model): List<Candidate> =
        if (mode == MODE_CHANNELS) {
            model.channels.values
                .filter { it.type in SELECTABLE_CHANNEL_TYPES }
                .sortedWith(compareBy<Channel> { it.type == Channel.GUILD_VOICE || it.type == Channel.GUILD_STAGE_VOICE }.thenBy { it.position }.thenBy { it.id })
                .map { Candidate(TYPE_CHANNEL, it.id, it.name.orEmpty(), PermissionUtils.can(Permission.MANAGE_ROLES, model.channelPermissions[it.id])) }
        } else {
            val roles = model.roles.values
                // A bot's own role is the app's; desktop does not offer it.
                .filterNot { it.managed && it.tags?.botId != null }
                .sortedWith(compareByDescending<com.discord.api.role.GuildRole> { it.id == guildId }.thenByDescending { it.position })
                .map { role ->
                    val everyone = role.id == guildId
                    Candidate(
                        TYPE_ROLE,
                        role.id,
                        if (everyone) "@everyone" else role.name,
                        !PermissionUtils.can(Permission.ADMINISTRATOR, role.permissions) && (everyone || model.canEdit(role)),
                    )
                }
            val members = model.members.values.mapNotNull { member ->
                val user = model.users[member.userId] ?: return@mapNotNull null
                if (user.isBot) return@mapNotNull null
                val admin = member.getRoles().any { model.roles[it]?.permissions?.let { p -> PermissionUtils.can(Permission.ADMINISTRATOR, p) } == true }
                Candidate(
                    TYPE_USER,
                    user.id,
                    user.getDisplayName(member.identityNick()),
                    !admin && model.canManageMember(user.id),
                    secondary = user.username,
                )
            }.sortedBy { it.name.lowercase() }
            roles + members
        }

    private fun toggle(candidate: Candidate) {
        if (!selected.remove(candidate.key) && existing.size + selected.size < AppIntegrationRules.MAX_OVERWRITES) {
            selected += candidate.key
        }
        render()
    }

    private fun submit() {
        val picked = selected.map { key -> key.substringBefore(':').toInt() to key.substringAfter(':').toLong() }
        if (picked.isEmpty()) return
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY,
            bundleOf(
                RESULT_TYPES to picked.map { it.first }.toIntArray(),
                RESULT_IDS to picked.map { it.second }.toLongArray(),
            ),
        )
        dismiss()
    }

    internal data class Candidate(
        val type: Int,
        val id: Long,
        val name: String,
        val canManage: Boolean,
        val secondary: String? = null,
    ) {
        val key get() = key(type, id)
    }

    private inner class CandidateAdapter : RecyclerView.Adapter<CandidateHolder>() {
        private var items: List<Candidate> = emptyList()
        private var model: WidgetServerSettingsAppIntegration.Model? = null

        @SuppressLint("NotifyDataSetChanged")
        fun submit(model: WidgetServerSettingsAppIntegration.Model, items: List<Candidate>) {
            this.model = model
            this.items = items
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CandidateHolder(
            WidgetServerSettingsAppIntegrationTargetBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        )

        override fun onBindViewHolder(holder: CandidateHolder, position: Int) {
            val item = items[position]
            val model = model ?: return
            val b = holder.b
            b.root.setBackgroundResource(RolesSettingsList.groupedBackground(position, items.size))
            b.appIntegrationTargetName.text = item.name
            val user = if (item.type == TYPE_USER) model.users[item.id] else null
            b.appIntegrationTargetAvatar.isVisible = user != null
            b.appIntegrationTargetGlyph.isVisible = user == null
            if (user != null) {
                IconUtils.setIcon(b.appIntegrationTargetAvatar, IconUtils.getForUser(user), R.dimen.avatar_size_small)
            } else {
                val (glyph, tint) = WidgetServerSettingsAppIntegration.glyphFor(
                    b.root.context, model, ApplicationCommandPermission(item.id, item.type, true),
                )
                b.appIntegrationTargetGlyph.setImageResource(glyph)
                ImageViewCompat.setImageTintList(b.appIntegrationTargetGlyph, ColorStateList.valueOf(tint))
            }
            val checked = item.key in selected
            val enabled = item.canManage && (checked || existing.size + selected.size < AppIntegrationRules.MAX_OVERWRITES)
            b.appIntegrationTargetCheck.isVisible = true
            b.appIntegrationTargetCheck.isChecked = checked
            b.root.alpha = if (enabled) 1f else DISABLED_ALPHA
            b.root.isEnabled = enabled
            b.root.setOnClickListener { if (enabled) toggle(item) }
        }
    }

    private class CandidateHolder(val b: WidgetServerSettingsAppIntegrationTargetBinding) : RecyclerView.ViewHolder(b.root)

    companion object {
        const val MODE_ROLES_AND_MEMBERS = 0
        const val MODE_CHANNELS = 1
        const val REQUEST_KEY = "app_integration_add_targets"
        const val RESULT_TYPES = "types"
        const val RESULT_IDS = "ids"
        private const val ARG_GUILD_ID = "guild_id"
        private const val ARG_INTEGRATION_ID = "integration_id"
        private const val ARG_MODE = "mode"
        private const val ARG_EXISTING = "existing"
        private const val SEARCH_DEBOUNCE_MS = 500L
        private const val DISABLED_ALPHA = 0.5f

        /** Desktop's pickable channels: text-like and voice channels, not categories or threads. */
        private val SELECTABLE_CHANNEL_TYPES = setOf(
            Channel.GUILD_TEXT, Channel.GUILD_ANNOUNCEMENT, Channel.GUILD_FORUM, Channel.GUILD_MEDIA,
            Channel.GUILD_VOICE, Channel.GUILD_STAGE_VOICE,
        )

        internal fun key(type: Int, id: Long) = "$type:$id"

        /**
         * Desktop's search: a leading `#` (channels) or `@` (roles and members) is dropped, a leading
         * `@` narrows the roles to @everyone, and what is left is a case-insensitive substring of the
         * name or username.
         */
        internal fun filter(candidates: List<Candidate>, query: String, mode: Int): List<Candidate> {
            val prefix = if (mode == MODE_CHANNELS) "#" else "@"
            val needle = query.removePrefix(prefix).lowercase()
            val everyoneOnly = mode != MODE_CHANNELS && query.startsWith("@")
            return candidates.filter { candidate ->
                if (everyoneOnly && candidate.type == TYPE_ROLE && candidate.name != "@everyone") return@filter false
                needle.isEmpty() || candidate.name.lowercase().contains(needle) ||
                    candidate.secondary?.lowercase()?.contains(needle) == true
            }
        }

        fun show(
            fragment: AppFragment,
            guildId: Long,
            integrationId: Long,
            mode: Int,
            existing: List<ApplicationCommandPermission>,
        ) = AppIntegrationAddSheet().apply {
            arguments = bundleOf(
                ARG_GUILD_ID to guildId,
                ARG_INTEGRATION_ID to integrationId,
                ARG_MODE to mode,
                ARG_EXISTING to ArrayList(existing.map { key(it.type, it.id) }),
            )
        }.show(fragment.parentFragmentManager, AppIntegrationAddSheet::class.java.name)
    }
}
