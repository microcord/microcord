package com.discord.widgets.servers.roles

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.role.GuildRole
import com.discord.app.AppBottomSheet
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.app.appViewModels
import com.discord.databinding.RolesSettingsAddMembersSheetBinding
import com.discord.databinding.RolesSettingsMemberRowBinding
import com.discord.databinding.RolesSettingsMembersBinding
import com.discord.i18n.I18nSpans
import com.discord.i18n.i18nFormat
import com.discord.models.member.GuildMember
import com.discord.models.user.User
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.servers.role_members.ServerSettingsRoleMemberAdapterItem
import com.discord.widgets.servers.role_members.ServerSettingsRoleMembersViewModel
import com.discord.widgets.settings.SettingsNavigation
import java.util.concurrent.TimeUnit
import rx.Observable
import rx.subjects.PublishSubject

/**
 * Manticord: React Native's role members (`GuildSettingsRoleMembers`).
 *
 * Members load and search through the existing role-members view model. Unless the role is locked
 * (or managed by an integration), "Add members" opens a picker of up to
 * [RolesSettingsAddMembersSheet.MAX_MEMBERS] and every member has a remove button that confirms first.
 */
class RolesSettingsMembers : AppFragment(R.layout.roles_settings_members) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private val roleId get() = mostRecentIntent.getLongExtra(EXTRA_ROLE_ID, 0L)
    private val viewModel by appViewModels { ServerSettingsRoleMembersViewModel(guildId, roleId) }
    private var _binding: RolesSettingsMembersBinding? = null
    private val binding get() = requireNotNull(_binding)
    private val adapter = MemberAdapter()
    private var locked = true
    private var query = ""

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = RolesSettingsMembersBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarSubtitle(R.string.roles_settings_members)
        binding.rolesMembersSearch.bindTextWatcher(this) {
            query = it.trim()
            viewModel.updateSearchQuery(query)
        }
        binding.rolesMembersRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.rolesMembersRecycler.adapter = adapter
        binding.rolesMembersAdd.setOnClickListener { RolesSettingsAddMembersSheet.show(this, guildId, roleId) }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        StoreStream.getGuildRoleMemberCounts().fetchGuildRoleMemberCounts(guildId)
        lockedObservable().ui(this).appSubscribe(javaClass) {
            locked = it
            _binding?.rolesMembersAdd?.isVisible = !it
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
        Observable.combineLatest(
            viewModel.observeViewState(),
            StoreStream.getGuildRoleMemberCounts().observeGuildRoleMemberCounts(guildId).map { it?.get(roleId) },
        ) { state, count -> state to count }
            .ui(this)
            .appSubscribe(javaClass) { (state, count) -> render(state, count) }
        viewModel.observeEvents().ui(this).appSubscribe(javaClass) {
            AppToast.show(context, R.string.error_occurred_try_again)
        }
    }

    private fun lockedObservable(): Observable<Boolean> = StoreStream.getUsers().observeMe().flatMap { me ->
        Observable.combineLatest(
            StoreStream.getGuilds().observeGuild(guildId),
            StoreStream.getGuilds().observeComputed(guildId).map { it[me.id] },
            StoreStream.getGuilds().observeRoles(guildId),
        ) { guild, member, roles ->
            val role = roles[roleId]
            when {
                guild == null || role == null -> true
                role.managed -> true
                guild.ownerId == me.id -> false
                else -> !RoleUtils.rankIsHigher(RoleUtils.getHighestRole(roles, member), role)
            }
        }
    }.distinctUntilChanged()

    private fun render(state: ServerSettingsRoleMembersViewModel.ViewState, count: Int?) {
        val binding = _binding ?: return
        val loaded = state as? ServerSettingsRoleMembersViewModel.ViewState.Loaded
        binding.rolesMembersLoading.isVisible = loaded == null
        val members = loaded?.memberList.orEmpty()
        loaded?.role?.let { setActionBarTitle(it.name) }
        // RN's notice: the role holds more members than have been loaded, so search to reach them.
        binding.rolesMembersMissing.isVisible = loaded != null && query.isEmpty() && count != null && count > members.size
        binding.rolesMembersAdd.setBackgroundResource(
            if (members.isEmpty()) R.drawable.grouped_row_bg_single else R.drawable.grouped_row_bg_top,
        )
        adapter.submit(members, loaded?.role)
    }

    private fun confirmRemove(item: ServerSettingsRoleMemberAdapterItem, role: GuildRole) {
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = getString(R.string.roles_settings_remove_member),
            bodyText = I18nSpans.render(
                getString(R.string.roles_settings_remove_member_body),
                "username" to (item.permissionOwner.nickname ?: item.permissionOwner.user.username),
                "roleName" to role.name,
            ),
            okText = getString(R.string.remove),
            cancelText = getString(R.string.cancel),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> viewModel.removeRoleFromMember(item.guildMember) }),
        )
    }

    private inner class MemberAdapter : RecyclerView.Adapter<MemberHolder>() {
        private var items: List<ServerSettingsRoleMemberAdapterItem> = emptyList()
        private var role: GuildRole? = null

        @SuppressLint("NotifyDataSetChanged")
        fun submit(items: List<ServerSettingsRoleMemberAdapterItem>, role: GuildRole?) {
            this.items = items
            this.role = role
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            MemberHolder(RolesSettingsMemberRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: MemberHolder, position: Int) {
            val item = items[position]
            val b = holder.b
            // The "Add members" row above is the card's first row whenever it shows.
            val first = if (locked) 0 else -1
            b.root.setBackgroundResource(RolesSettingsList.groupedBackground(position - first, items.size - first))
            bindMember(b, item.permissionOwner.user, item.guildMember, item.permissionOwner.nickname)
            b.rolesMemberRemove.isVisible = !locked
            b.rolesMemberRemove.setOnClickListener { role?.let { confirmRemove(item, it) } }
        }
    }

    private class MemberHolder(val b: RolesSettingsMemberRowBinding) : RecyclerView.ViewHolder(b.root)

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val EXTRA_ROLE_ID = "INTENT_EXTRA_ROLE_ID"

        internal fun bindMember(b: RolesSettingsMemberRowBinding, user: User, member: GuildMember?, nickname: String?) {
            b.rolesMemberName.text = nickname ?: user.username
            IconUtils.setIcon(b.rolesMemberAvatar, user, R.dimen.avatar_size_standard, guildMember = member)
        }

        fun launch(context: Context, guildId: Long, roleId: Long) = SettingsNavigation.launch(
            context,
            RolesSettingsMembers::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId).putExtra(EXTRA_ROLE_ID, roleId),
        )
    }
}

/**
 * Manticord: React Native's `AddMembersActionSheet`. Lists the guild's loaded members who lack the
 * role, searches the Gateway as the query changes, and adds up to [MAX_MEMBERS] at once with RN's
 * bulk `PATCH guilds/{id}/roles/{id}/members`.
 */
class RolesSettingsAddMembersSheet : AppBottomSheet() {
    private val guildId get() = argumentsOrDefault.getLong(ARG_GUILD_ID)
    private val roleId get() = argumentsOrDefault.getLong(ARG_ROLE_ID)
    private var _binding: RolesSettingsAddMembersSheetBinding? = null
    private val selected = linkedSetOf<Long>()
    private var candidates: List<Candidate> = emptyList()
    private var query = ""
    private var adding = false
    private val searches = PublishSubject.create<String>()
    private val adapter = CandidateAdapter()

    override fun getContentViewResId() = R.layout.roles_settings_add_members_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = RolesSettingsAddMembersSheetBinding.bind(view)
        _binding = binding
        binding.rolesAddMembersLimit.text = view.context.i18nFormat(R.string.roles_settings_add_members_limit, "numMembers" to MAX_MEMBERS)
        binding.rolesAddMembersRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.rolesAddMembersRecycler.adapter = adapter
        binding.rolesAddMembersSearch.bindTextWatcher(this) {
            query = it.trim()
            render()
            searches.onNext(query)
        }
        binding.rolesAddMembersConfirm.setOnClickListener { add() }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        Observable.combineLatest(
            StoreStream.getGuilds().observeComputed(guildId),
            StoreStream.getUsers().observeAllUsers(),
        ) { members, users ->
            members.values.mapNotNull { member ->
                val user = users[member.userId] ?: return@mapNotNull null
                if (roleId in member.getRoles()) return@mapNotNull null
                Candidate(user, member, user.getDisplayName(member.identityNick()))
            }.sortedBy { it.name.lowercase() }
        }.computationLatest().ui(this).appSubscribe(javaClass) {
            candidates = it
            render()
        }
        // RN queries the Gateway for members matching the search, so unloaded members can be found.
        searches.debounce(SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
            .filter { it.isNotEmpty() }
            .distinctUntilChanged()
            .ui(this)
            .appSubscribe(javaClass) { StoreStream.getGatewayConnection().requestGuildMembers(guildId, it) }
    }

    private fun render() {
        val binding = _binding ?: return
        val shown = filterCandidates(candidates, query)
        adapter.submit(shown)
        binding.rolesAddMembersEmpty.isVisible = shown.isEmpty()
        binding.rolesAddMembersEmpty.text = if (query.isEmpty()) {
            getString(R.string.roles_settings_no_members)
        } else {
            I18nSpans.render(getString(R.string.roles_settings_no_members_query), "query" to query)
        }
        binding.rolesAddMembersConfirm.isEnabled = !adding && selected.isNotEmpty() && selected.size <= MAX_MEMBERS
    }

    private fun toggle(userId: Long) {
        if (!selected.remove(userId) && selected.size < MAX_MEMBERS) selected += userId
        render()
    }

    private fun add() {
        if (adding || selected.isEmpty()) return
        adding = true
        render()
        RestAPI.api.addGuildRoleMembers(guildId, roleId, RestAPIParams.RoleMemberIds(selected.map(Long::toString)))
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    adding = false
                    render()
                    AppToast.show(context, R.string.error_occurred_try_again)
                },
                onCompleted = { dismiss() },
            ) { }
    }

    data class Candidate(val user: User, val member: GuildMember, val name: String)

    private inner class CandidateAdapter : RecyclerView.Adapter<CandidateHolder>() {
        private var items: List<Candidate> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(items: List<Candidate>) {
            this.items = items
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            CandidateHolder(RolesSettingsMemberRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: CandidateHolder, position: Int) {
            val item = items[position]
            val b = holder.b
            b.root.setBackgroundResource(RolesSettingsList.groupedBackground(position, items.size))
            RolesSettingsMembers.bindMember(b, item.user, item.member, item.name)
            val checked = item.user.id in selected
            b.rolesMemberCheck.isVisible = true
            b.rolesMemberCheck.isChecked = checked
            val enabled = checked || selected.size < MAX_MEMBERS
            b.root.alpha = if (enabled) 1f else DISABLED_ALPHA
            b.root.setOnClickListener { if (enabled) toggle(item.user.id) }
        }
    }

    private class CandidateHolder(val b: RolesSettingsMemberRowBinding) : RecyclerView.ViewHolder(b.root)

    companion object {
        /** RN's `MAX_BULK_ROLE_MEMBERS_ADD`. */
        const val MAX_MEMBERS = 30
        private const val ARG_GUILD_ID = "guild_id"
        private const val ARG_ROLE_ID = "role_id"
        private const val SEARCH_DEBOUNCE_MS = 500L
        private const val DISABLED_ALPHA = 0.5f

        /** RN's filter: a case-insensitive substring of the member's display name or username. */
        internal fun filterCandidates(candidates: List<Candidate>, query: String): List<Candidate> {
            val needle = query.lowercase()
            if (needle.isEmpty()) return candidates
            return candidates.filter { it.name.lowercase().contains(needle) || it.user.username.lowercase().contains(needle) }
        }

        fun show(fragment: AppFragment, guildId: Long, roleId: Long) = RolesSettingsAddMembersSheet().apply {
            arguments = bundleOf(ARG_GUILD_ID to guildId, ARG_ROLE_ID to roleId)
        }.show(fragment.parentFragmentManager, RolesSettingsAddMembersSheet::class.java.name)
    }
}
