package com.discord.widgets.servers.settings.members

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.databinding.WidgetServerSettingsMemberListItemBinding
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder

/**
 * The server-settings member list.
 *
 * A row is either actionable or not: a member the acting user outranks shows a chevron and opens
 * the edit screen, one they do not shows a padlock instead. The tap is still delivered for the
 * locked case — the *screen* decides which "you cannot manage this member" message to show, because
 * only it knows whether the obstacle is ownership, an equal rank or a higher one.
 *
 * Manticord: with [modern] rows, the list is drawn as one rounded card ([MembersCardRows]) with a
 * chevron in place of the overflow icon, as React Native's member list is.
 */
class WidgetServerSettingsMembersAdapter(
    recycler: RecyclerView,
    private val modern: Boolean = false,
) : MGRecyclerAdapterSimple<WidgetServerSettingsMembersModel.MemberItem>(
    recycler,
    deferredDiffs = false,
) {

    private var memberSelectedListener: (userId: Long, userRoles: List<Long>) -> Unit = { _, _ -> }

    fun configure(
        model: WidgetServerSettingsMembersModel,
        memberSelectedListener: (userId: Long, userRoles: List<Long>) -> Unit,
    ) {
        this.memberSelectedListener = memberSelectedListener
        setData(model.memberItems)
        // A row's card corners and divider depend on its neighbours, which a diff does not rebind.
        if (modern) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MemberListItem =
        if (viewType == WidgetServerSettingsMembersModel.MEMBER_LIST_ITEM_TYPE) {
            MemberListItem(this)
        } else {
            throw invalidViewTypeException(viewType)
        }

    class MemberListItem(
        adapter: WidgetServerSettingsMembersAdapter,
    ) : MGRecyclerViewHolder<WidgetServerSettingsMembersAdapter, WidgetServerSettingsMembersModel.MemberItem>(
        if (adapter.modern) {
            R.layout.widget_server_settings_member_list_item_modern
        } else {
            R.layout.widget_server_settings_member_list_item
        },
        adapter,
    ) {
        private val binding = WidgetServerSettingsMemberListItemBinding.bind(itemView)

        override fun onConfigure(
            position: Int,
            data: WidgetServerSettingsMembersModel.MemberItem,
        ) {
            super.onConfigure(position, data)
            binding.settingsMemberView.configure(data.user, data.guildMember)

            val rolesList = binding.memberListItemRolesList
            rolesList.updateView(data.roles, data.guildMember.guildId)
            rolesList.visibility = if (data.roles.isNotEmpty()) View.VISIBLE else View.GONE

            // Exactly one of the two is shown; the padlock is the only signal that the row is
            // read-only, since it still responds to a tap.
            binding.memberListItemLock.visibility = if (data.isManagable) View.GONE else View.VISIBLE
            binding.memberListItemOverflow.visibility = if (data.isManagable) View.VISIBLE else View.GONE

            if (adapter.modern) {
                MembersCardRows.bind(
                    binding.memberListItemContainer,
                    binding.memberListItemDivider,
                    position,
                    adapter.itemCount,
                )
            }

            binding.memberListItemContainer.setOnClickListener {
                adapter.memberSelectedListener(data.user.id, data.roles.map { role -> role.id })
            }
        }
    }
}
