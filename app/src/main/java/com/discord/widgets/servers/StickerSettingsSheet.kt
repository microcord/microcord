package com.discord.widgets.servers

import android.os.Bundle
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.discord.R
import com.discord.app.AppBottomSheet
import com.discord.databinding.StickerSettingsSheetBinding
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui

/**
 * Manticord: React Native's GuildSettingsModalStickerInfoActionSheet — the sticker's name and
 * description over Update Sticker and Delete Sticker. Deleting spins in place until the request
 * returns; `GUILD_STICKERS_UPDATE` then drops the sticker from the list.
 */
class StickerSettingsSheet : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.sticker_settings_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = StickerSettingsSheetBinding.bind(view)
        val args = argumentsOrDefault
        val guildId = args.getLong(ARG_GUILD_ID)
        val stickerId = args.getLong(ARG_STICKER_ID)
        binding.stickerSheetTitle.text = args.getString(ARG_NAME)
        val description = args.getString(ARG_DESCRIPTION)
        binding.stickerSheetSubtitle.text = description
        binding.stickerSheetSubtitle.isVisible = !description.isNullOrBlank()
        binding.stickerSheetUpdate.setOnClickListener {
            WidgetServerSettingsStickerEdit.launch(it.context, guildId, stickerId)
            dismiss()
        }
        binding.stickerSheetDelete.setOnClickListener {
            val api = RestAPI.apiOrNull ?: return@setOnClickListener
            binding.stickerSheetDelete.isEnabled = false
            binding.stickerSheetDeleting.isVisible = true
            api.deleteGuildSticker(guildId, stickerId)
                .restSubscribeOn()
                .ui(this)
                .appSubscribe(
                    StickerSettingsSheet::class.java,
                    context,
                    onTerminated = {
                        binding.stickerSheetDelete.isEnabled = true
                        binding.stickerSheetDeleting.isVisible = false
                    },
                ) { dismiss() }
        }
    }

    companion object {
        private const val ARG_GUILD_ID = "guild_id"
        private const val ARG_STICKER_ID = "sticker_id"
        private const val ARG_NAME = "name"
        private const val ARG_DESCRIPTION = "description"

        fun show(fragment: Fragment, guildId: Long, stickerId: Long, name: String, description: String?) =
            StickerSettingsSheet().apply {
                arguments = bundleOf(
                    ARG_GUILD_ID to guildId, ARG_STICKER_ID to stickerId, ARG_NAME to name, ARG_DESCRIPTION to description,
                )
            }.show(fragment.childFragmentManager, StickerSettingsSheet::class.java.name)
    }
}
