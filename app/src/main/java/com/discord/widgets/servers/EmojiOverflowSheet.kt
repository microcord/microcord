package com.discord.widgets.servers

import android.os.Bundle
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import com.discord.R
import com.discord.app.AppBottomSheet
import com.discord.databinding.EmojiOverflowSheetBinding
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.utilities.images.MGImages

/**
 * Manticord: React Native's EmojiOverflowActionSheet — Delete, Edit (rename in place), Edit Roles
 * for a premium emoji, and Cancel. The choice goes back to the opening fragment as a fragment
 * result under [REQUEST_KEY].
 */
class EmojiOverflowSheet : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.emoji_overflow_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = EmojiOverflowSheetBinding.bind(view)
        val args = argumentsOrDefault
        val emojiId = args.getLong(ARG_EMOJI_ID)
        binding.emojiOverflowTitle.text = ":${args.getString(ARG_NAME)}:"
        MGImages.setImage(
            binding.emojiOverflowImage,
            ModelEmojiCustom.getImageUri(emojiId, args.getBoolean(ARG_ANIMATED), IMAGE_SIZE),
        )
        binding.emojiOverflowEditRoles.isVisible = args.getBoolean(ARG_CAN_EDIT_ROLES)
        fun choose(action: String) {
            setFragmentResult(REQUEST_KEY, bundleOf(RESULT_ACTION to action, RESULT_EMOJI_ID to emojiId))
            dismiss()
        }
        binding.emojiOverflowDelete.setOnClickListener { choose(ACTION_DELETE) }
        binding.emojiOverflowEdit.setOnClickListener { choose(ACTION_EDIT) }
        binding.emojiOverflowEditRoles.setOnClickListener { choose(ACTION_EDIT_ROLES) }
        binding.emojiOverflowCancel.setOnClickListener { dismiss() }
    }

    companion object {
        const val REQUEST_KEY = "EmojiOverflowSheet"
        const val RESULT_ACTION = "action"
        const val RESULT_EMOJI_ID = "emoji_id"
        const val ACTION_DELETE = "delete"
        const val ACTION_EDIT = "edit"
        const val ACTION_EDIT_ROLES = "edit_roles"

        private const val ARG_EMOJI_ID = "emoji_id"
        private const val ARG_NAME = "name"
        private const val ARG_ANIMATED = "animated"
        private const val ARG_CAN_EDIT_ROLES = "can_edit_roles"

        /** RN asks the CDN for 48px. */
        private const val IMAGE_SIZE = 48

        /** Shown in [fragment]'s child manager, where it listens for [REQUEST_KEY]. */
        fun show(fragment: Fragment, emojiId: Long, name: String, animated: Boolean, canEditRoles: Boolean) =
            EmojiOverflowSheet().apply {
                arguments = bundleOf(
                    ARG_EMOJI_ID to emojiId, ARG_NAME to name, ARG_ANIMATED to animated,
                    ARG_CAN_EDIT_ROLES to canEditRoles,
                )
            }.show(fragment.childFragmentManager, EmojiOverflowSheet::class.java.name)
    }
}
