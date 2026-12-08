package com.discord.widgets.channels.list

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import com.discord.R
import com.discord.app.AppActivity
import com.discord.app.AppBottomSheet
import com.discord.app.AppToast
import com.discord.databinding.WidgetFavoritesActionsBinding
import com.discord.i18n.i18nFormat
import com.discord.stores.Favorites
import com.discord.stores.StoreStream
import com.discord.widgets.notice.WidgetNoticeDialog

/**
 * The Favorites server's sheets: the header's (RN `FavoritesGuildActionSheet`, Hide Favorites),
 * the "+" button's (RN `FavoritesGuildAddActionSheet`, Create Category) and a favorites category's.
 */
class WidgetFavoritesActions : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.widget_favorites_actions

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetFavoritesActionsBinding.bind(view)
        val categoryId = requireArguments().getLong(ARG_CATEGORY_ID)
        val mode = requireArguments().getString(ARG_MODE)
        ViewCompat.setAccessibilityHeading(binding.favoritesActionsHeader, true)
        Favorites.get().entries[categoryId]?.nickname?.let { binding.favoritesActionsHeader.text = it }

        binding.favoritesActionsHide.isVisible = mode == MODE_HEADER
        binding.favoritesActionsHide.setOnClickAndDismissListener {
            Favorites.setGuildVisible(false)
            // Same as tapping Direct Messages in the rail; selecting a channel would close the panel
            // and hide the bottom bar until something reopened it.
            if (StoreStream.getGuildSelected().getSelectedGuildId() == Favorites.GUILD_ID) StoreStream.selectGuild(0L)
        }

        binding.favoritesActionsReorderChannels.isVisible = mode == MODE_HEADER
        binding.favoritesActionsReorderChannels.setOnClickAndDismissListener {
            WidgetFavoritesReorder.launch(requireContext(), categories = false)
        }
        binding.favoritesActionsReorderCategories.isVisible = mode == MODE_HEADER && Favorites.get().categories.size > 1
        binding.favoritesActionsReorderCategories.setOnClickAndDismissListener {
            WidgetFavoritesReorder.launch(requireContext(), categories = true)
        }

        binding.favoritesActionsAddChannels.isVisible = mode == MODE_ADD
        binding.favoritesActionsAddChannels.setOnClickAndDismissListener {
            WidgetFavoritesAddChannels.launch(requireContext())
        }

        binding.favoritesActionsCreateCategory.isVisible = mode == MODE_ADD
        binding.favoritesActionsCreateCategory.setOnClickAndDismissListener {
            (activity as? AppActivity)?.let(::showCreateCategory)
        }

        binding.favoritesActionsRenameCategory.isVisible = mode == MODE_CATEGORY
        binding.favoritesActionsRenameCategory.setOnClickAndDismissListener {
            (activity as? AppActivity)?.let { showNicknameInput(it, categoryId) }
        }

        binding.favoritesActionsRemoveCategory.isVisible = mode == MODE_CATEGORY
        binding.favoritesActionsRemoveCategory.setOnClickAndDismissListener { Favorites.removeChannel(categoryId) }
    }

    companion object {
        private const val ARG_MODE = "ARG_MODE"
        private const val ARG_CATEGORY_ID = "ARG_CATEGORY_ID"
        private const val MODE_HEADER = "header"
        private const val MODE_ADD = "add"
        private const val MODE_CATEGORY = "category"

        fun showHeaderActions(fragmentManager: FragmentManager) = show(fragmentManager, MODE_HEADER)

        fun showAddActions(fragmentManager: FragmentManager) = show(fragmentManager, MODE_ADD)

        fun showCategoryActions(fragmentManager: FragmentManager, categoryId: Long) =
            show(fragmentManager, MODE_CATEGORY, categoryId)

        private fun show(fragmentManager: FragmentManager, mode: String, categoryId: Long = 0L) =
            WidgetFavoritesActions()
                .apply {
                    arguments = Bundle().apply {
                        putString(ARG_MODE, mode)
                        putLong(ARG_CATEGORY_ID, categoryId)
                    }
                }
                .show(fragmentManager, WidgetFavoritesActions::class.java.name)

        /** RN `addFavoriteChannel` plus its "Added to Favorites!" toast or the limit alert. */
        fun addToFavorites(activity: FragmentActivity, channelId: Long) {
            addToFavorites(activity, listOf(channelId))
        }

        /** Returns false when the favorites limit stopped the add, which is then explained. */
        fun addToFavorites(activity: FragmentActivity, channelIds: List<Long>): Boolean {
            val result = Favorites.addChannels(channelIds)
            when {
                result.limit != null -> showLimitReached(activity, result.limit)
                result.added > 0 -> AppToast.show(activity, R.string.favorites_added)
            }
            return result.limit == null
        }

        private fun showLimitReached(activity: FragmentActivity, limit: Int) = WidgetNoticeDialog.show(
            activity.supportFragmentManager,
            headerText = activity.getString(R.string.favorites_limit_reached_title),
            bodyText = activity.i18nFormat(R.string.favorites_limit_reached_body, "count" to limit),
            okText = activity.getString(R.string.okay),
        )

        /** RN `AddFavoriteCategoryActionSheet`: a name of up to 100 characters that is not blank. */
        private fun showCreateCategory(activity: AppActivity) = showNameInput(
            activity,
            header = activity.getString(R.string.create_category),
            hint = activity.getString(R.string.category_name),
            ok = activity.getString(R.string.create),
            initial = null,
            required = true,
        ) { name -> Favorites.addCategory(name)?.let { showLimitReached(activity, it) } }

        /**
         * Renames a favorites category, or sets a favorite channel's nickname (RN
         * `setFavoriteChannelNickname`); a blank channel nickname clears it.
         */
        fun showNicknameInput(activity: AppActivity, entryId: Long) {
            val entry = Favorites.get().entries[entryId] ?: return
            showNameInput(
                activity,
                header = activity.getString(if (entry.isCategory) R.string.edit_category else R.string.change_nickname),
                hint = activity.getString(if (entry.isCategory) R.string.category_name else R.string.nickname),
                ok = activity.getString(R.string.save),
                initial = entry.nickname,
                required = entry.isCategory,
            ) { name -> Favorites.setNickname(entryId, name.trim().ifEmpty { null }) }
        }

        @Suppress("LongParameterList")
        private fun showNameInput(
            activity: AppActivity,
            header: String,
            hint: String,
            ok: String,
            initial: String?,
            required: Boolean,
            onSave: (String) -> Unit,
        ) = WidgetNoticeDialog.showInputModal(
            activity = activity,
            headerText = header,
            bodyText = "",
            hintText = hint,
            okText = ok,
            initialText = initial,
            inputValidator = { name ->
                when {
                    required && name.isBlank() -> hint
                    name.trim().length > Favorites.MAX_CATEGORY_NAME_LENGTH -> activity.i18nFormat(
                        R.string.maximum_length_error,
                        "maxLength" to Favorites.MAX_CATEGORY_NAME_LENGTH,
                    )
                    else -> null
                }
            },
            onOKClicked = { _, name -> onSave(name) },
        )
    }
}
