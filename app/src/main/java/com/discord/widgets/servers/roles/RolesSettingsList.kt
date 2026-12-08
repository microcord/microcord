package com.discord.widgets.servers.roles

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.permission.Permission
import com.discord.api.role.GuildRole
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.databinding.RolesSettingsListBinding
import com.discord.databinding.RolesSettingsListHeaderBinding
import com.discord.databinding.RolesSettingsRoleRowBinding
import com.discord.i18n.i18nFormat
import com.discord.i18n.i18nPlural
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.settings.SettingsNavigation
import rx.Observable

/**
 * Manticord: React Native's server roles list (`GuildSettingsRoles`), used unless the legacy UI
 * flag is on.
 *
 * The @everyone row opens the default permissions; every other role opens its editor. "Reorder"
 * switches the list into a mode where roles below the user's highest role are dragged into place
 * (or moved with the accessibility actions) and deleted, and Save sends only the moved positions.
 */
class RolesSettingsList : AppFragment(R.layout.roles_settings_list) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private var _binding: RolesSettingsListBinding? = null
    private val binding get() = requireNotNull(_binding)
    private val adapter = Adapter()
    private var touchHelper: ItemTouchHelper? = null
    private var model: Model? = null
    private var query = ""

    /** The working order while reordering, highest role first; null when not reordering. */
    private var order: MutableList<GuildRole>? = null

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = RolesSettingsListBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.roles_settings_title)
        setActionBarOptionsMenu(R.menu.menu_roles_settings_list, onSelected = { item ->
            when (item.itemId) {
                R.id.menu_roles_settings_create -> createRole()
                R.id.menu_roles_settings_save -> saveOrder()
            }
        })
        setOnBackPressed({ if (order != null) stopReordering().let { true } else false })
        binding.rolesSettingsSearch.bindTextWatcher(this) {
            query = it.trim().lowercase()
            render()
        }
        binding.rolesSettingsRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.rolesSettingsRecycler.adapter = adapter
        touchHelper = ItemTouchHelper(DragCallback()).also { it.attachToRecyclerView(binding.rolesSettingsRecycler) }
    }

    override fun onDestroyView() {
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        StoreStream.getGuildRoleMemberCounts().fetchGuildRoleMemberCounts(guildId)
        Model.observe(guildId).computationLatest().ui(this).appSubscribe(javaClass) { next ->
            // RN's access guard: losing Manage Roles (or the guild) closes the screen.
            if (next == null || !next.canManageRoles) {
                appActivity?.finish()
            } else {
                model = next
                // A role created, deleted or moved elsewhere ends a reorder that no longer matches.
                order?.let { if (it.map(GuildRole::id).toSet() != next.roles.map(GuildRole::id).toSet()) order = null }
                render()
            }
        }
    }

    private fun render() {
        val model = model ?: return
        val binding = _binding ?: return
        val reordering = order != null
        binding.rolesSettingsSearch.isVisible = !reordering && model.roles.size >= MIN_ROLES_FOR_SEARCH
        appActivity?.toolbar?.menu?.apply {
            findItem(R.id.menu_roles_settings_create)?.isVisible = !reordering && model.roles.isNotEmpty()
            findItem(R.id.menu_roles_settings_save)?.isVisible = reordering
        }
        val roles = order ?: model.roles.filter { query.isEmpty() || it.name.lowercase().contains(query) }
        adapter.submit(model, roles, query.isNotEmpty(), reordering)
    }

    private fun startReordering() {
        order = model?.roles?.toMutableList() ?: return
        binding.rolesSettingsSearch.setText("")
        query = ""
        render()
    }

    private fun stopReordering() {
        order = null
        render()
    }

    private fun saveOrder() {
        val model = model ?: return
        val newOrder = order ?: return
        val everyone = listOfNotNull(model.everyone)
        val updates = positionUpdates(newOrder + everyone)
        stopReordering()
        if (updates.isEmpty()) return
        binding.rolesSettingsDimmer.setDimmed(true)
        RestAPI.api.batchUpdateRole(model.guild.id, updates.map { (id, position) -> RestAPIParams.Role.createForPosition(id, position) })
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                requireContext(),
                onTerminated = { _binding?.rolesSettingsDimmer?.setDimmed(false) },
            ) { }
    }

    /** RN opens a creation modal of templates; here a blank role is made and its editor opened, as 126.21 did. */
    private fun createRole() {
        val guildId = model?.guild?.id ?: return
        binding.rolesSettingsDimmer.setDimmed(true)
        RestAPI.api.createRole(guildId)
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                requireContext(),
                onTerminated = { _binding?.rolesSettingsDimmer?.setDimmed(false) },
            ) { created -> RolesSettingsEditRole.launch(requireContext(), guildId, created.id) }
    }

    private fun confirmDelete(role: GuildRole) {
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = requireContext().i18nFormat(R.string.roles_settings_delete_title, "name" to role.name),
            bodyText = getString(R.string.roles_settings_delete_body),
            okText = getString(R.string.yes_text),
            cancelText = getString(R.string.no_text),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> deleteRole(role) }),
        )
    }

    private fun deleteRole(role: GuildRole) {
        order?.remove(role)
        render()
        RestAPI.api.deleteRole(guildId, role.id)
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(javaClass, requireContext(), errorHandler = { AppToast.show(this, R.string.error_occurred_try_again) }) { }
    }

    private fun openRole(role: GuildRole) {
        val model = model ?: return
        if (role.id == model.guild.id) {
            RolesSettingsPermissions.launch(requireContext(), model.guild.id, role.id)
        } else {
            RolesSettingsEditRole.launch(requireContext(), model.guild.id, role.id)
        }
    }

    private fun move(from: Int, to: Int) {
        val order = order ?: return
        val model = model ?: return
        val first = model.firstEditableIndex(order)
        if (first < 0 || from < first || to < first || from !in order.indices || to !in order.indices) return
        order.add(to, order.removeAt(from))
        adapter.notifyItemMoved(from + 1, to + 1)
        adapter.rebindRolesQuietly()
    }

    data class Model(
        val guild: Guild,
        val everyone: GuildRole?,
        /** Every role but @everyone, highest first. */
        val roles: List<GuildRole>,
        val memberCounts: Map<Long, Int>,
        val canManageRoles: Boolean,
        val owner: Boolean,
        val highestRole: GuildRole?,
    ) {
        /** RN's `isRoleHigher`: the owner outranks every role, anyone else only those below their highest. */
        fun locked(role: GuildRole) = !owner && !RoleUtils.rankIsHigher(highestRole, role)

        /** The first role in [roles] the user may move; everything above it stays put. */
        fun firstEditableIndex(roles: List<GuildRole>) = roles.indexOfFirst { !locked(it) }

        companion object {
            fun observe(guildId: Long): Observable<Model?> = StoreStream.getUsers().observeMe().flatMap { me ->
                Observable.combineLatest(
                    StoreStream.getGuilds().observeGuild(guildId),
                    StoreStream.getGuilds().observeComputed(guildId).map { it[me.id] },
                    StoreStream.getPermissions().observePermissionsForGuild(guildId),
                    StoreStream.getGuilds().observeRoles(guildId),
                    StoreStream.getGuildRoleMemberCounts().observeGuildRoleMemberCounts(guildId),
                ) { guild, member, permissions, roles, counts -> create(me.id, guild, member, permissions, roles, counts) }
            }.distinctUntilChanged()

            internal fun create(
                meId: Long,
                guild: Guild?,
                member: GuildMember?,
                permissions: Long?,
                roles: Map<Long, GuildRole>,
                counts: Map<Long, Int>?,
            ): Model? {
                if (guild == null || member == null) return null
                return Model(
                    guild = guild,
                    everyone = roles[guild.id],
                    roles = roles.values.filter { it.id != guild.id }.sortedWith(RoleUtils.ROLE_COMPARATOR),
                    memberCounts = counts.orEmpty(),
                    canManageRoles = PermissionUtils.can(Permission.MANAGE_ROLES, permissions),
                    owner = guild.ownerId == meId,
                    highestRole = RoleUtils.getHighestRole(roles, member),
                )
            }
        }
    }

    /** One header (search results, the @everyone row, the section title) followed by the roles. */
    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var model: Model? = null
        private var roles: List<GuildRole> = emptyList()
        private var searching = false
        private var reordering = false

        @SuppressLint("NotifyDataSetChanged")
        fun submit(model: Model, roles: List<GuildRole>, searching: Boolean, reordering: Boolean) {
            this.model = model
            this.roles = roles
            this.searching = searching
            this.reordering = reordering
            notifyDataSetChanged()
        }

        /** After a move the first/last row shapes and accessibility actions change, but not the rows. */
        fun rebindRolesQuietly() = notifyItemRangeChanged(1, roles.size, Unit)

        override fun getItemCount() = if (model == null) 0 else roles.size + 1

        override fun getItemViewType(position: Int) = if (position == 0) TYPE_HEADER else TYPE_ROLE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderHolder(RolesSettingsListHeaderBinding.inflate(inflater, parent, false))
            } else {
                RoleHolder(RolesSettingsRoleRowBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val model = model ?: return
            when (holder) {
                is HeaderHolder -> holder.bind(model, roles.size, searching, reordering)
                is RoleHolder -> holder.bind(model, roles, position - 1, reordering)
            }
        }
    }

    private inner class HeaderHolder(val b: RolesSettingsListHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(model: Model, count: Int, searching: Boolean, reordering: Boolean) {
            val hasRoles = model.roles.isNotEmpty()
            val intro = !searching && !reordering
            b.rolesSettingsDescription.isVisible = intro && hasRoles
            b.rolesSettingsEmpty.isVisible = intro && !hasRoles
            b.rolesSettingsEmptyCreate.setOnClickListener { createRole() }
            val everyone = model.everyone
            b.rolesSettingsEveryone.root.isVisible = intro && everyone != null
            if (everyone != null) bindRole(b.rolesSettingsEveryone, model, everyone, isEveryone = true)
            b.rolesSettingsSectionHeader.isVisible = hasRoles
            b.rolesSettingsSectionTitle.text = b.root.context.i18nFormat(R.string.roles_settings_section_title, "numRoles" to count)
            b.rolesSettingsReorder.isVisible = !reordering && !searching
            b.rolesSettingsReorder.setOnClickListener { startReordering() }
            b.rolesSettingsReorderHint.isVisible = reordering
        }
    }

    private inner class RoleHolder(val b: RolesSettingsRoleRowBinding) : RecyclerView.ViewHolder(b.root) {
        @SuppressLint("ClickableViewAccessibility")
        fun bind(model: Model, roles: List<GuildRole>, index: Int, reordering: Boolean) {
            val role = roles[index]
            val locked = model.locked(role)
            bindRole(b, model, role, isEveryone = false)
            b.root.setBackgroundResource(groupedBackground(index, roles.size))
            val draggable = reordering && !locked
            b.rolesSettingsRoleChevron.isVisible = !reordering
            b.rolesSettingsRoleDrag.isVisible = draggable
            b.rolesSettingsRoleDelete.isVisible = draggable && !role.managed
            b.rolesSettingsRoleDelete.contentDescription =
                b.root.context.i18nFormat(R.string.roles_settings_delete_title, "name" to role.name)
            b.rolesSettingsRoleDelete.setOnClickListener { confirmDelete(role) }
            b.rolesSettingsRoleDrag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper?.startDrag(this)
                false
            }
            b.root.isEnabled = !reordering
            b.root.setOnClickListener { if (order == null) openRole(role) }
            accessibilityActions.forEach { ViewCompat.removeAccessibilityAction(b.root, it) }
            accessibilityActions.clear()
            if (draggable) {
                val first = model.firstEditableIndex(roles)
                if (index > first) {
                    accessibilityActions += ViewCompat.addAccessibilityAction(
                        b.root, b.root.context.getString(R.string.roles_settings_move_up),
                    ) { _, _ -> move(bindingAdapterPosition - 1, bindingAdapterPosition - 2).let { true } }
                }
                if (index < roles.lastIndex) {
                    accessibilityActions += ViewCompat.addAccessibilityAction(
                        b.root, b.root.context.getString(R.string.roles_settings_move_down),
                    ) { _, _ -> move(bindingAdapterPosition - 1, bindingAdapterPosition).let { true } }
                }
            }
        }

        /** RN's moveup/movedown accessibility actions, replaced on every bind. */
        private val accessibilityActions = mutableListOf<Int>()
    }

    private fun bindRole(b: RolesSettingsRoleRowBinding, model: Model, role: GuildRole, isEveryone: Boolean) {
        val context = b.root.context
        b.rolesSettingsRoleName.text = role.name
        b.rolesSettingsRoleLock.isVisible = !isEveryone && model.locked(role)
        b.rolesSettingsRoleSubscription.isVisible = !isEveryone && RoleUtils.hasSubscriptionListingId(role)
        b.rolesSettingsRoleMembers.text = if (isEveryone) {
            context.getString(R.string.roles_settings_default_permissions)
        } else {
            val count = model.memberCounts[role.id] ?: 0
            context.i18nPlural(R.plurals.roles_settings_member_count, count, "count" to count)
        }
        val hasIcon = !isEveryone && (!role.icon.isNullOrEmpty() || !role.unicodeEmoji.isNullOrEmpty())
        b.rolesSettingsRoleIcon.isVisible = hasIcon
        b.rolesSettingsRoleShield.isVisible = !hasIcon
        if (hasIcon) b.rolesSettingsRoleIcon.setRole(role, model.guild.id)
        b.rolesSettingsRoleShield.setImageResource(if (isEveryone) R.drawable.ic_members_24dp else R.drawable.ic_person_shield_24dp)
        b.rolesSettingsRoleShield.imageTintList = ColorStateList.valueOf(
            if (isEveryone) ColorCompat.getThemedColor(context, R.attr.colorInteractiveNormal)
            else ContextCompat.getColor(context, R.color.white),
        )
        b.rolesSettingsRoleShield.background = when {
            isEveryone -> ContextCompat.getDrawable(context, R.drawable.roles_settings_icon_bg)?.mutate()?.apply {
                setTint(ColorCompat.getThemedColor(context, R.attr.colorBackgroundTertiary))
            }
            role.colors?.secondaryColor != null -> GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                listOfNotNull(role.colors?.primaryColor, role.colors?.secondaryColor, role.colors?.tertiaryColor)
                    .map { OPAQUE or it }.toIntArray(),
            ).apply { shape = GradientDrawable.OVAL }
            else -> ContextCompat.getDrawable(context, R.drawable.roles_settings_icon_bg)?.mutate()?.apply {
                setTint(if (RoleUtils.isDefaultColor(role)) DEFAULT_ROLE_COLOR else RoleUtils.getOpaqueColor(role))
            }
        }
        b.rolesSettingsRoleChevron.isVisible = true
        b.rolesSettingsRoleDrag.isVisible = false
        b.rolesSettingsRoleDelete.isVisible = false
        b.root.setOnClickListener { openRole(role) }
    }

    /** Drags only rows at or below the first editable role, and only while reordering. */
    private inner class DragCallback : ItemTouchHelper.Callback() {
        override fun isLongPressDragEnabled() = false

        override fun isItemViewSwipeEnabled() = false

        override fun getMovementFlags(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder): Int {
            val order = order ?: return 0
            val model = model ?: return 0
            val index = holder.bindingAdapterPosition - 1
            if (holder !is RoleHolder || index !in order.indices || model.locked(order[index])) return 0
            return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
        }

        override fun onMove(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            if (target !is RoleHolder) return false
            val order = order ?: return false
            val model = model ?: return false
            val to = target.bindingAdapterPosition - 1
            if (to !in order.indices || to < model.firstEditableIndex(order)) return false
            move(holder.bindingAdapterPosition - 1, to)
            return true
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
    }

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val TYPE_HEADER = 0
        private const val TYPE_ROLE = 1
        private const val MIN_ROLES_FOR_SEARCH = 10
        private const val OPAQUE = 0xFF000000.toInt()

        /** RN's `DEFAULT_ROLE_COLOR_HEX`, behind the shield of a role without a colour. */
        private const val DEFAULT_ROLE_COLOR = 0xFF99AAB5.toInt()

        /**
         * RN's `calculatePositionDeltas` (descending): [newOrder] is every role, @everyone last, and
         * each role whose position differs from its place gets `{id, position}`, lowest position first.
         */
        internal fun positionUpdates(newOrder: List<GuildRole>): List<Pair<Long, Int>> =
            newOrder.mapIndexedNotNull { index, role ->
                val position = newOrder.lastIndex - index
                if (role.position != position) role.id to position else null
            }.reversed()

        /** The grouped-card background for row [index] of [count]. */
        internal fun groupedBackground(index: Int, count: Int) = when {
            count == 1 -> R.drawable.grouped_row_bg_single
            index == 0 -> R.drawable.grouped_row_bg_top
            index == count - 1 -> R.drawable.grouped_row_bg_bottom
            else -> R.drawable.grouped_row_bg_middle
        }

        fun launch(context: Context, guildId: Long) = SettingsNavigation.launch(
            context,
            RolesSettingsList::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId),
        )
    }
}
