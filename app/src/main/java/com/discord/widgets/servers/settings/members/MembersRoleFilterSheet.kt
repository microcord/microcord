package com.discord.widgets.servers.settings.members

import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import com.discord.R
import com.discord.api.role.GuildRole
import com.discord.app.AppBottomSheet
import com.discord.databinding.WidgetAutomodListSheetBinding
import com.discord.stores.StoreStream
import com.discord.utilities.guilds.RoleUtils
import com.discord.views.CheckedSetting
import com.discord.views.ThemedColor

/**
 * Manticord: React Native's `MembersFilterActionSheet` — the member list's role filter, one radio row
 * per role in hierarchy order with `@everyone` (no filter) on top, each name in its role colour.
 * Picking a row reports the role id under [RESULT_ROLE_ID] and closes the sheet.
 */
class MembersRoleFilterSheet : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.widget_automod_list_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetAutomodListSheetBinding.bind(view)
        val args = argumentsOrDefault
        val guildId = args.getLong(ARG_GUILD_ID)
        val selected = args.getLong(ARG_SELECTED, guildId)
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * SHEET_HEIGHT_FRACTION).toInt(),
        )
        binding.automodSheetTitle.setText(R.string.filter)
        val defaultColor = ThemedColor.resolve(view.context, R.attr.colorHeaderPrimary)
        orderedRoles(guildId, StoreStream.getGuilds().getRoles()[guildId].orEmpty().values).forEach { role ->
            val row = LayoutInflater.from(view.context)
                .inflate(R.layout.widget_automod_radio_item, binding.automodSheetItems, false) as CheckedSetting
            row.setText(
                SpannableString(role.name).apply {
                    setSpan(
                        ForegroundColorSpan(RoleUtils.getRoleColor(role, view.context, defaultColor)),
                        0,
                        length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                },
            )
            row.setChecked(role.id == selected)
            row.setContainerClickListener {
                if (role.id != selected) {
                    setFragmentResult(REQUEST_KEY, bundleOf(RESULT_ROLE_ID to role.id))
                }
                dismiss()
            }
            binding.automodSheetItems.addView(row)
        }
    }

    companion object {
        const val REQUEST_KEY = "members_role_filter"
        const val RESULT_ROLE_ID = "role_id"
        private const val ARG_GUILD_ID = "guild_id"
        private const val ARG_SELECTED = "selected"
        private const val SHEET_HEIGHT_FRACTION = 0.6f

        /** Highest role first, with `@everyone` (whose id is the guild id) moved to the top. */
        internal fun orderedRoles(guildId: Long, roles: Collection<GuildRole>): List<GuildRole> =
            roles.sortedWith(RoleUtils.ROLE_COMPARATOR).sortedBy { it.id != guildId }

        fun show(fragment: Fragment, guildId: Long, selectedRoleId: Long) = MembersRoleFilterSheet().apply {
            arguments = bundleOf(ARG_GUILD_ID to guildId, ARG_SELECTED to selectedRoleId)
        }.show(fragment.parentFragmentManager, MembersRoleFilterSheet::class.java.name)
    }
}
