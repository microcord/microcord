package com.discord.widgets.servers.settings.members

import android.view.View
import androidx.core.view.isVisible
import com.discord.R

/**
 * Manticord: the modern member-management lists (members, bans, audit log) draw their recycled rows
 * as one rounded card, as React Native's `TableRow` `start`/`end` props do. A row takes the card
 * shape for its [position] among [count] rows, and its hairline [divider] is hidden on the last row.
 */
internal object MembersCardRows {

    fun bind(row: View, divider: View?, position: Int, count: Int) {
        val first = position == 0
        val last = position == count - 1
        row.setBackgroundResource(
            when {
                first && last -> R.drawable.members_card_single
                first -> R.drawable.members_card_top
                last -> R.drawable.members_card_bottom
                else -> R.drawable.members_card_middle
            },
        )
        divider?.isVisible = !last
    }
}
