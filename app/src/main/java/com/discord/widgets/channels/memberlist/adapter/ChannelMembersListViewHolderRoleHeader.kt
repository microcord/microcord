package com.discord.widgets.channels.memberlist.adapter

import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.databinding.WidgetChannelMembersListItemHeaderBinding

class ChannelMembersListViewHolderRoleHeader(private val binding: WidgetChannelMembersListItemHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    fun bind(data: ChannelMembersListAdapter.Item.RoleHeader) {
        binding.channelMembersListItemHeaderText.apply {
            text = context.getString(R.string.manticord_member_group_count, data.role.name, data.memberCount)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        binding.channelMembersListItemHeaderRoleIcon.setRole(data.role, data.guildId)
    }
}
