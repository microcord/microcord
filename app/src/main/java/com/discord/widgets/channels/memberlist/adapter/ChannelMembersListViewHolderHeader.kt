package com.discord.widgets.channels.memberlist.adapter

import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.databinding.WidgetChannelMembersListItemHeaderBinding

class ChannelMembersListViewHolderHeader(private val binding: WidgetChannelMembersListItemHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    fun bind(data: ChannelMembersListAdapter.Item.Header) {
        val label = binding.root.context.getString(when (data.headerType) {
            ChannelMembersListAdapter.Item.Header.Type.ONLINE -> R.string.status_online
            ChannelMembersListAdapter.Item.Header.Type.OFFLINE -> R.string.status_offline
            ChannelMembersListAdapter.Item.Header.Type.GROUP_DM -> R.string.members
        })
        binding.channelMembersListItemHeaderText.apply {
            text = context.getString(R.string.manticord_member_group_count, label, data.memberCount)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        binding.channelMembersListItemHeaderRoleIcon.isVisible = false
    }
}
