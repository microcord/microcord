package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.permission.Permission as DiscordPermission
import com.discord.api.guildrolesubscription.GuildRoleSubscriptionTierListing
import com.discord.api.role.GuildRole
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.databinding.EmojiSettingsHeaderBinding
import com.discord.databinding.EmojiSettingsRowBinding
import com.discord.databinding.EmojiSettingsSectionBinding
import com.discord.databinding.WidgetServerSettingsEmojisBinding
import com.discord.databinding.WidgetServerSettingsEmojisHeaderBinding
import com.discord.databinding.WidgetServerSettingsEmojisItemBinding
import com.discord.databinding.WidgetServerSettingsEmojisSectionBinding
import com.discord.dialogs.ImageUploadDialog
import com.discord.dialogs.SelectorDialog
import com.discord.i18n.i18nPlural
import com.discord.media_picker.MediaPicker
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.models.domain.emoji.ModelEmojiGuild
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.models.user.CoreUser
import com.discord.models.user.MeUser
import com.discord.models.user.User
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreGuildRoleSubscriptions
import com.discord.stores.StoreStream
import com.discord.utilities.error.RestApiError
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.guild.RoleSubscriptionEmojis
import com.discord.utilities.guild.RoleSubscriptionEmojis.AccessTier
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.utilities.mg_recycler.MGRecyclerDataPayload
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.getUserNameWithDiscriminator
import com.discord.utilities.view.extensions.setGrayscale
import com.discord.utilities.view.extensions.setTextAndVisibilityBy
import com.discord.widgets.servers.guild_role_subscription.emojis.SelectEmojiRolesDialog
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.SettingsStrings
import rx.Observable

/**
 * A guild's custom emoji: upload, rename, delete and, for premium emoji, the tiers that may use them.
 *
 * Manticord: unless the legacy UI flag is on, the list follows React Native's
 * GuildSettingsModalEmoji. Rows group into cards per pool, tapping a row renames it in place, and
 * the overflow button (or a long press) opens [EmojiOverflowSheet]. Static and animated emoji count
 * against separate pools, so each section shows its own free slots.
 */
class WidgetServerSettingsEmojis : AppFragment(R.layout.widget_server_settings_emojis) {

    private var guildId = INVALID_GUILD_ID
    /** Premium-emoji mode: the same screen scoped to emoji gated behind subscription tiers. */
    private var roleSubscription = false
    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetServerSettingsEmojisBinding? = null
    private val binding get() = requireNotNull(_binding)
    private lateinit var adapter: Adapter
    private var model: Model? = null
    private var uploadEmojiAction: ((String) -> Unit)? = null
    /** Tiers picked for the upload in progress; an emoji is premium only because it names them. */
    private var pendingUploadRoles: List<Long>? = null
    private val mediaPickerProvider by lazy {
        object : MediaPicker.Provider {
            override fun requireContext() = this@WidgetServerSettingsEmojis.requireContext()
            override fun getImageFile() = imageFile
            override fun startActivityForResult(intent: Intent, requestCode: Int) =
                this@WidgetServerSettingsEmojis.startActivityForResult(intent, requestCode)
        }
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsEmojisBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        guildId = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
            ?.takeIf { it != INVALID_GUILD_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
        roleSubscription = arguments?.getBoolean(INTENT_EXTRA_ROLE_SUBSCRIPTION) == true ||
            mostRecentIntent.getBooleanExtra(INTENT_EXTRA_ROLE_SUBSCRIPTION, false)
        val recycler = binding.widgetServerSettingsEmojisRecycler
        if (modern) {
            val gutter = (LIST_GUTTER_DP * resources.displayMetrics.density).toInt()
            recycler.setPadding(gutter, 0, gutter, gutter)
            recycler.clipToPadding = false
        }
        adapter = MGRecyclerAdapter.configure(Adapter(recycler, modern))
        childFragmentManager.setFragmentResultListener(EmojiOverflowSheet.REQUEST_KEY, viewLifecycleOwner) { _, result ->
            val emoji = model?.emojis?.firstOrNull { it.id == result.getLong(EmojiOverflowSheet.RESULT_EMOJI_ID) }
                ?: return@setFragmentResultListener
            when (result.getString(EmojiOverflowSheet.RESULT_ACTION)) {
                EmojiOverflowSheet.ACTION_DELETE -> deleteEmoji(emoji)
                EmojiOverflowSheet.ACTION_EDIT -> adapter.startRename(emoji.id)
                EmojiOverflowSheet.ACTION_EDIT_ROLES -> model?.let { editEmojiRoles(emoji, it.subscriptionTiers) }
            }
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        StoreStream.getGuildEmojis().activate(guildId)
        Model.get(guildId, roleSubscription)
            .ui(this)
            .appSubscribe(WidgetServerSettingsEmojis::class.java, context, onNext = ::configureUI)
    }

    override fun onPause() {
        super.onPause()
        StoreStream.getGuildEmojis().deactivate()
    }

    private fun configureUI(model: Model?) {
        if (model == null) {
            appActivity?.onBackPressed()
            return
        }
        this.model = model
        setActionBarTitle(
            if (roleSubscription) R.string.guild_role_subscription_settings_section_emoji_mobile else R.string.emoji,
        )
        setActionBarSubtitle(model.guild.name)
        val items = model.items
        val defaultName = model.defaultName
        if (items.isNullOrEmpty() || defaultName.isNullOrBlank()) return
        binding.widgetServerSettingsEmojisViewFlipper.displayedChild = VIEW_INDEX_CONTENT
        uploadEmojiAction = { dataUrl -> uploadEmoji(defaultName, dataUrl) }
        adapter.setData(items)
        adapter.onUploadEmoji = {
            if (roleSubscription) selectRolesThenUpload(model.subscriptionTiers) else openMediaChooser()
        }
        adapter.onEmojiItemClicked = { view, emoji ->
            WidgetServerSettingsEmojisEdit.launch(view.context, guildId, emoji.id, emoji.name)
        }
        adapter.onEmojiOverflowClicked = { view, emoji ->
            if (modern) {
                EmojiOverflowSheet.show(this, emoji.id, emoji.name, emoji.animated, roleSubscription)
            } else {
                showEmojiOverflow(view, emoji, model.subscriptionTiers)
            }
        }
        adapter.onRename = ::renameEmoji
        adapter.onUnavailableEmojiClicked = { AppToast.show(this, R.string.emoji_disabled_premium_tier_lost) }
    }

    private fun showEmojiOverflow(
        view: View,
        emoji: ModelEmojiGuild,
        tiers: List<AccessTier>,
    ) {
        val options = buildList {
            add(getString(R.string.edit))
            // Which tiers may use it is only meaningful for an emoji that is gated at all.
            if (roleSubscription) add(getString(R.string.guild_role_subscriptions_manage_emoji_roles_modal_header))
            add(getString(R.string.delete))
        }
        SelectorDialog.show(parentFragmentManager, emoji.name, options.toTypedArray()) { index ->
            when (options[index]) {
                getString(R.string.delete) -> deleteEmoji(emoji)
                getString(R.string.guild_role_subscriptions_manage_emoji_roles_modal_header) ->
                    editEmojiRoles(emoji, tiers)
                else -> WidgetServerSettingsEmojisEdit.launch(view.context, guildId, emoji.id, emoji.name)
            }
        }
    }

    private fun editEmojiRoles(emoji: ModelEmojiGuild, tiers: List<AccessTier>) {
        if (tiers.isEmpty()) return
        SelectEmojiRolesDialog.show(parentFragmentManager, tiers, emoji.roles.toSet()) { roles ->
            val api = RestAPI.apiOrNull ?: return@show
            api.patchGuildEmoji(guildId, emoji.id, RestAPIParams.PatchGuildEmoji(emoji.name, roles))
                .restSubscribeOn()
                .ui(this)
                .appSubscribe(WidgetServerSettingsEmojis::class.java, context) {
                    StoreStream.getGuildEmojis().fetchGuildEmoji(guildId)
                }
        }
    }

    /** RN `updateEmoji` on blur: only a changed name is sent, sanitised as Discord requires. */
    private fun renameEmoji(emoji: ModelEmojiGuild, typed: String) {
        val name = EmojiSettingsUtils.sanitizeName(typed)
        if (typed == emoji.name || name == emoji.name) return
        val api = RestAPI.apiOrNull ?: return
        api.patchGuildEmoji(guildId, emoji.id, RestAPIParams.PatchGuildEmoji(name))
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(WidgetServerSettingsEmojis::class.java, context) {
                StoreStream.getGuildEmojis().fetchGuildEmoji(guildId)
            }
    }

    /** RN deletes at once from the action sheet, without a confirmation. */
    private fun deleteEmoji(emoji: ModelEmojiGuild) {
        val api = RestAPI.apiOrNull ?: return
        api.deleteGuildEmoji(guildId, emoji.id)
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(WidgetServerSettingsEmojis::class.java, context) {
                StoreStream.getGuildEmojis().deleteEmoji(guildId, emoji.id)
                view?.announceForAccessibility(getString(R.string.emoji_settings_deleted))
            }
    }

    override fun onImageChosen(uri: Uri, mimeType: String) {
        super.onImageChosen(uri, mimeType)
        val upload = uploadEmojiAction ?: return
        ImageUploadDialog.show(
            parentFragmentManager,
            uri,
            mediaPickerProvider,
            mimeType,
            upload,
            ImageUploadDialog.PreviewType.EMOJI,
        )
    }

    override fun onImageCropped(uri: Uri, mimeType: String) {
        super.onImageCropped(uri, mimeType)
        MGImages.requestDataUrl(context, uri, mimeType, uploadEmojiAction)
    }

    /**
     * Asks which tiers may use the emoji before picking the image.
     *
     * The roles are what make the upload a premium emoji, so they have to be settled before the
     * request goes out; the reference asks in the same order.
     */
    private fun selectRolesThenUpload(tiers: List<AccessTier>) {
        // An emoji is premium because it names a tier's role, so with no tiers there is nothing to
        // upload against — a real state of the server rather than a failure.
        if (tiers.isEmpty()) {
            AppToast.show(this, R.string.guild_role_subscriptions_manage_emoji_no_tiers)
            return
        }
        SelectEmojiRolesDialog.show(parentFragmentManager, tiers, emptySet()) { roles ->
            pendingUploadRoles = roles
            openMediaChooser()
        }
    }

    private fun uploadEmoji(name: String, imageBase64: String) {
        val api = RestAPI.apiOrNull ?: return
        adapter.setUploadState(uploading = true, error = null)
        api.postGuildEmoji(guildId, RestAPIParams.PostGuildEmoji(name, imageBase64, pendingUploadRoles))
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(
                WidgetServerSettingsEmojis::class.java,
                context,
                // The modern header shows why an upload failed, as RN's does; legacy keeps the toast.
                errorHandler = { error: RestApiError ->
                    adapter.setUploadState(uploading = false, error = uploadErrorText(error))
                }.takeIf { modern },
                onTerminated = { adapter.setUploadState(uploading = false, error = adapter.uploadError) },
            ) {
                pendingUploadRoles = null
                StoreStream.getGuildEmojis().fetchGuildEmoji(guildId)
            }
    }

    /** RN HeaderRow's upload failure text. */
    private fun uploadErrorText(error: RestApiError): String = when {
        error.code == ERROR_TOO_MANY_EMOJI -> getString(R.string.too_many_emoji)
        error.code == ERROR_TOO_MANY_ANIMATED_EMOJI -> getString(R.string.too_many_animated_emoji)
        error.messages.keys.any { it == "image" || it.startsWith("image.") } -> SettingsStrings.render(
            requireContext(), R.string.emoji_too_big, "maxSize" to EmojiSettingsUtils.MAX_FILESIZE_KB,
        ).toString()
        else -> error.displayString(requireContext())
    }

    sealed class Item : MGRecyclerDataPayload {
        data class EmojiHeader(
            val emojiMax: Int,
            val roleSubscription: Boolean,
            /** RN shows the upload button only to members with Create Expressions. */
            val canCreate: Boolean = true,
        ) : Item() {
            override val type = TYPE_HEADER
            override val key = "EMOJI_HEADER"
        }

        data class EmojiSection(
            val emojiMax: Int,
            /** Emoji already in this section's pool. */
            val emojiUsed: Int,
            val titleId: Int,
        ) : Item() {
            override val type = TYPE_SECTION
            override val key = titleId.toString()
        }

        data class EmojiItem(
            val emoji: ModelEmojiGuild,
            val user: User,
            val guildMember: GuildMember?,
            /** RN `canManageGuildExpression`: Manage Expressions, or Create Expressions on one's own. */
            val canManage: Boolean = true,
            /** First and last row of its section's card. */
            val start: Boolean = false,
            val end: Boolean = false,
        ) : Item() {
            override val type = TYPE_EMOJI
            override val key = emoji.id.toString()

            companion object {
                fun from(emoji: ModelEmojiGuild, members: Map<Long, GuildMember>): EmojiItem {
                    val user = CoreUser(emoji.user)
                    return EmojiItem(emoji, user, members[user.id])
                }
            }
        }

        object EmojiEmpty : Item() {
            override val type = TYPE_EMPTY
            override val key = "EMOJI_EMPTY"
        }

        companion object {
            const val TYPE_EMOJI = 0
            const val TYPE_SECTION = 1
            const val TYPE_HEADER = 2
            const val TYPE_EMPTY = 3
        }
    }

    class Adapter(recycler: RecyclerView, private val modern: Boolean = false) : MGRecyclerAdapterSimple<Item>(recycler) {
        var onEmojiItemClicked: (View, ModelEmojiGuild) -> Unit = { _, _ -> }
        var onEmojiOverflowClicked: (View, ModelEmojiGuild) -> Unit = { _, _ -> }
        var onUploadEmoji: () -> Unit = {}
        var onRename: (ModelEmojiGuild, String) -> Unit = { _, _ -> }
        var onUnavailableEmojiClicked: () -> Unit = {}

        /** The emoji whose name is an open field, if any. */
        private var renamingId: Long? = null
        var uploading = false
            private set
        var uploadError: String? = null
            private set

        fun setUploadState(uploading: Boolean, error: String?) {
            this.uploading = uploading
            uploadError = error
            notifyItemChanged(0)
        }

        fun startRename(emojiId: Long) {
            renamingId = emojiId
            notifyItemRangeChanged(0, itemCount)
        }

        private fun finishRename(emoji: ModelEmojiGuild, typed: String) {
            if (renamingId != emoji.id) return
            renamingId = null
            onRename(emoji, typed)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MGRecyclerViewHolder<Adapter, Item> =
            when (viewType) {
                Item.TYPE_EMOJI -> if (modern) ModernEmojiViewHolder(this) else EmojiItemViewHolder(this)
                Item.TYPE_SECTION -> if (modern) ModernSectionViewHolder(this) else EmojiSectionViewHolder(this)
                Item.TYPE_HEADER -> if (modern) ModernHeaderViewHolder(this) else EmojiHeaderViewHolder(this)
                Item.TYPE_EMPTY -> EmojiEmptyViewHolder(this)
                else -> throw invalidViewTypeException(viewType)
            }

        private class EmojiEmptyViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_emojis_empty, adapter)

        private class EmojiHeaderViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_emojis_header, adapter) {
            private val binding = WidgetServerSettingsEmojisHeaderBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                val header = data as Item.EmojiHeader
                binding.widgetServerSettingsEmojisUploadDescription.text = if (header.roleSubscription) {
                    SettingsStrings.render(
                        itemView.context,
                        R.string.guild_role_subscriptions_manage_emoji_upload_description,
                        "maxSlots" to header.emojiMax,
                    )
                } else {
                    SettingsStrings.render(
                        itemView.context,
                        R.string.guild_settings_emoji_upload_to_server_message,
                        "count" to header.emojiMax,
                        "maxSize" to EmojiSettingsUtils.MAX_FILESIZE_KB,
                    )
                }
                binding.widgetServerSettingsEmojisUpload.setText(uploadText(header))
                binding.widgetServerSettingsEmojisRequirements.text = requirements(itemView.context)
                binding.widgetServerSettingsEmojisUpload.setOnClickListener {
                    it.post { adapter.onUploadEmoji() }
                }
            }
        }

        /** RN HeaderRow. */
        private class ModernHeaderViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.emoji_settings_header, adapter) {
            private val binding = EmojiSettingsHeaderBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                val header = data as Item.EmojiHeader
                val context = itemView.context
                binding.emojiSettingsDescription.text = if (header.roleSubscription) {
                    SettingsStrings.render(
                        context,
                        R.string.guild_role_subscriptions_manage_emoji_upload_description,
                        "maxSlots" to header.emojiMax,
                    )
                } else {
                    SettingsStrings.render(context, R.string.emoji_settings_description, "count" to header.emojiMax)
                }
                binding.emojiSettingsUpload.isVisible = header.canCreate
                binding.emojiSettingsUpload.setText(context.getString(uploadText(header)))
                binding.emojiSettingsUpload.setIsLoading(adapter.uploading)
                binding.emojiSettingsUpload.setOnClickListener {
                    if (!adapter.uploading) it.post { adapter.onUploadEmoji() }
                }
                binding.emojiSettingsUploadError.text = adapter.uploadError
                binding.emojiSettingsUploadError.isVisible = adapter.uploadError != null
                binding.emojiSettingsRequirements.text = requirements(context)
            }
        }

        private class EmojiSectionViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_emojis_section, adapter) {
            private val binding = WidgetServerSettingsEmojisSectionBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                binding.widgetServerSettingsEmojisSection.text = sectionText(itemView.context, data as Item.EmojiSection)
            }
        }

        private class ModernSectionViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.emoji_settings_section, adapter) {
            private val binding = EmojiSettingsSectionBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                binding.emojiSettingsSection.text = sectionText(itemView.context, data as Item.EmojiSection)
            }
        }

        private class EmojiItemViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_emojis_item, adapter) {
            private val binding = WidgetServerSettingsEmojisItemBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val item = data as Item.EmojiItem
                binding.serverSettingsEmojisName.text = item.emoji.name
                binding.serverSettingsEmojisUsername.text = item.user.getUserNameWithDiscriminator()
                binding.serverSettingsEmojisNickname.setTextAndVisibilityBy(item.guildMember?.nick)
                IconUtils.setIcon(
                    binding.serverSettingsEmojisUsernameAvatar,
                    item.user,
                    R.dimen.avatar_size_standard,
                    guildMember = item.guildMember,
                )
                MGImages.setImage(
                    binding.serverSettingsEmojisAvatar,
                    ModelEmojiCustom.getImageUri(item.emoji.id, item.emoji.animated, EMOJI_IMAGE_SIZE),
                    R.dimen.emoji_size,
                    R.dimen.emoji_size,
                    useSmallCache = true,
                )
                binding.serverSettingsEmojisAvatar.setGrayscale(!item.emoji.available)
                binding.serverSettingsEmojisAvatar.imageAlpha = if (item.emoji.available) 255 else 100
                binding.serverSettingsEmojisContainer.setOnClickListener { adapter.onEmojiItemClicked(it, item.emoji) }
                binding.serverSettingsEmojisOverflow.setOnClickListener { adapter.onEmojiOverflowClicked(it, item.emoji) }
            }
        }

        /** RN EmojiRow. */
        private class ModernEmojiViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.emoji_settings_row, adapter) {
            private val binding = EmojiSettingsRowBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val item = data as Item.EmojiItem
                val emoji = item.emoji
                val context = itemView.context
                // A row is inert when its emoji is locked behind a lost boost level or belongs to
                // someone else and the member may only manage their own.
                val enabled = emoji.available && item.canManage
                binding.emojiSettingsRow.background = EmojiSettingsUtils.cardRowBackground(context, item.start, item.end)
                binding.emojiSettingsRowDivider.isVisible = !item.end
                MGImages.setImage(
                    binding.emojiSettingsRowImage,
                    ModelEmojiCustom.getImageUri(emoji.id, emoji.animated, EMOJI_IMAGE_SIZE),
                    useSmallCache = true,
                )
                binding.emojiSettingsRowImage.setGrayscale(!emoji.available)
                binding.emojiSettingsRowImage.imageAlpha = if (emoji.available) 255 else 100
                binding.emojiSettingsRowImage.setOnClickListener(
                    if (emoji.available) null else View.OnClickListener { adapter.onUnavailableEmojiClicked() },
                )
                binding.emojiSettingsRowName.text = emoji.name
                binding.emojiSettingsRowNickname.setTextAndVisibilityBy(item.guildMember?.nick)
                binding.emojiSettingsRowUsername.text = item.user.getUserNameWithDiscriminator()
                IconUtils.setIcon(
                    binding.emojiSettingsRowAvatar,
                    item.user,
                    R.dimen.avatar_size_small,
                    guildMember = item.guildMember,
                )
                binding.emojiSettingsRowOverflow.isVisible = enabled
                binding.emojiSettingsRowOverflow.setOnClickListener { adapter.onEmojiOverflowClicked(it, emoji) }

                val row = binding.emojiSettingsRow
                row.isEnabled = enabled
                row.setOnClickListener(
                    if (!enabled) {
                        null
                    } else {
                        View.OnClickListener {
                            // A screen reader cannot use the in-place field well, so it gets the sheet.
                            val a11y = context.getSystemService<AccessibilityManager>()
                            if (a11y?.isTouchExplorationEnabled == true) {
                                adapter.onEmojiOverflowClicked(it, emoji)
                            } else {
                                adapter.startRename(emoji.id)
                            }
                        }
                    },
                )
                row.setOnLongClickListener(
                    if (!enabled) {
                        null
                    } else {
                        View.OnLongClickListener {
                            adapter.onEmojiOverflowClicked(it, emoji)
                            true
                        }
                    },
                )
                row.isClickable = enabled
                row.isLongClickable = enabled
                configureRename(item, enabled)
            }

            private fun configureRename(item: Item.EmojiItem, enabled: Boolean) {
                val input = binding.emojiSettingsRowNameInput
                val renaming = enabled && adapter.renamingId == item.emoji.id
                input.onFocusChangeListener = null
                input.setOnEditorActionListener(null)
                binding.emojiSettingsRowNameContainer.isVisible = !renaming
                input.isVisible = renaming
                if (!renaming) return
                input.setText(item.emoji.name)
                input.setSelection(input.length())
                input.setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_DONE) input.clearFocus()
                    actionId == EditorInfo.IME_ACTION_DONE
                }
                input.setOnFocusChangeListener { view, hasFocus ->
                    if (hasFocus) return@setOnFocusChangeListener
                    view.context.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                    adapter.finishRename(item.emoji, input.text.toString())
                    adapter.notifyItemChanged(bindingAdapterPosition)
                }
                input.post {
                    input.requestFocus()
                    input.context.getSystemService<InputMethodManager>()?.showSoftInput(input, 0)
                }
            }
        }

        private companion object {
            fun uploadText(header: Item.EmojiHeader) = if (header.roleSubscription) {
                R.string.guild_role_subscriptions_manage_emoji_upload_cta
            } else {
                R.string.upload_emoji
            }

            fun requirements(context: Context): String = listOf(
                context.getString(R.string.guild_settings_emoji_upload_requirements_1),
                SettingsStrings.render(
                    context,
                    R.string.guild_settings_emoji_upload_requirements_2,
                    "maxSize" to EmojiSettingsUtils.MAX_FILESIZE_KB,
                ),
                context.getString(R.string.guild_settings_emoji_upload_requirements_3),
                context.getString(R.string.guild_settings_emoji_upload_requirements_4),
            ).joinToString(separator = System.lineSeparator()) { "• $it" }

            /** "Emoji - 48 slots available". */
            fun sectionText(context: Context, item: Item.EmojiSection): String {
                val remaining = EmojiSettingsUtils.availableSlots(item.emojiMax, item.emojiUsed)
                val available = SettingsStrings.render(
                    context,
                    R.string.emoji_slots_available,
                    "count" to context.i18nPlural(R.plurals.emoji_slots_available_count, remaining, "count" to remaining),
                )
                return context.getString(R.string.emoji_section, context.getString(item.titleId), available)
            }
        }
    }

    private data class Model(
        val guild: Guild,
        val items: List<Item>?,
        val defaultName: String?,
        /** Tiers an emoji can be gated behind, archived last; empty outside premium mode. */
        val subscriptionTiers: List<AccessTier>,
        val emojis: List<ModelEmojiGuild> = emptyList(),
    ) {
        data class Permission(
            val canManage: Boolean,
            val guild: Guild,
            /** Manage Guild Expressions: every emoji. */
            val canManageAll: Boolean = canManage,
            /** Create Guild Expressions: uploads, and one's own emoji. */
            val canCreate: Boolean = canManage,
            val meId: Long = 0L,
        )

        companion object {
            fun get(guildId: Long, roleSubscription: Boolean): Observable<Model?> =
                canManageEmojisAndStickers(guildId).flatMap { permission ->
                    if (permission?.canManage == true) getGuildEmojis(permission, roleSubscription)
                    else Observable.just(null as Model?)
                }

            private fun canManageEmojisAndStickers(guildId: Long): Observable<Permission?> =
                Observable.combineLatest(
                    StoreStream.getPermissions().observePermissionsForGuild(guildId),
                    StoreStream.getGuilds().observeGuild(guildId),
                    StoreStream.getUsers().observeMe(),
                ) { permissions: Long?, guild: Guild?, meUser: MeUser ->
                    if (guild == null || permissions == null) return@combineLatest null
                    fun can(permission: Long) =
                        PermissionUtils.canAndIsElevated(permission, permissions, meUser.mfaEnabled, guild.mfaLevel)
                    val manageAll = can(DiscordPermission.MANAGE_GUILD_EXPRESSIONS)
                    val create = can(DiscordPermission.CREATE_GUILD_EXPRESSIONS)
                    // This screen offers both uploading and editing, so either opens it.
                    Permission(manageAll || create, guild, manageAll, create, meUser.id)
                }.computationLatest()

            private fun getGuildEmojis(permission: Permission, roleSubscription: Boolean): Observable<Model?> {
                val guild = permission.guild
                return Observable.combineLatest(
                    StoreStream.getGuildEmojis().observeGuildEmoji(guild.id),
                    StoreStream.getGuilds().observeGuildMembers(guild.id),
                    StoreStream.getGuilds().observeRoles(guild.id),
                    observeSubscriptionTiers(guild.id, roleSubscription),
                ) {
                    emojis: List<ModelEmojiGuild>?,
                    members: Map<Long, GuildMember>,
                    roles: Map<Long, GuildRole>,
                    listings: List<GuildRoleSubscriptionTierListing>,
                    ->
                    create(permission, emojis, members, roles, listings, roleSubscription)
                }.doOnSubscribe {
                    StoreStream.getGuildEmojis().fetchGuildEmoji(guild.id)
                    if (roleSubscription) {
                        StoreStream.getGuildRoleSubscriptions().fetchGuildRoleSubscriptionGroupsForGuild(guild.id)
                    }
                }.computationLatest()
            }

            /**
             * The storefront's tiers, when they happen to be loaded.
             *
             * Only an enrichment: the picker's rows come from the guild's roles, so an empty or
             * still-loading storefront costs a tier's own name and its archived mark, not the
             * ability to upload. Not fetched at all outside premium mode.
             */
            private fun observeSubscriptionTiers(
                guildId: Long,
                roleSubscription: Boolean,
            ): Observable<List<GuildRoleSubscriptionTierListing>> {
                if (!roleSubscription) return Observable.just(emptyList())
                return StoreStream.getGuildRoleSubscriptions().observeGuildRoleSubscriptionState(guildId)
                    .map { state ->
                        (state as? StoreGuildRoleSubscriptions.GuildRoleSubscriptionGroupState.Loaded)
                            ?.guildRoleSubscriptionGroupListing
                            ?.subscriptionListings
                            .orEmpty()
                    }
            }

            private fun create(
                permission: Permission,
                emojis: List<ModelEmojiGuild>?,
                members: Map<Long, GuildMember>,
                roles: Map<Long, GuildRole>,
                listings: List<GuildRoleSubscriptionTierListing>,
                roleSubscription: Boolean,
            ): Model {
                val guild = permission.guild
                if (emojis == null) return Model(guild, null, null, emptyList())
                val subscriptionRoleIds = RoleSubscriptionEmojis.subscriptionRoleIds(roles)
                val visible = emojis.filter {
                    RoleSubscriptionEmojis.isRoleSubscriptionEmoji(it, subscriptionRoleIds) == roleSubscription
                }
                val emojiMax = if (roleSubscription) {
                    RoleSubscriptionEmojis.MAX_SLOTS
                } else {
                    EmojiSettingsUtils.maxSlots(guild)
                }
                fun rows(list: List<ModelEmojiGuild>) = list.reversed().mapIndexed { index, emoji ->
                    Item.EmojiItem.from(emoji, members).copy(
                        canManage = permission.canManageAll || (permission.canCreate && emoji.user.id == permission.meId),
                        start = index == 0,
                        end = index == list.lastIndex,
                    )
                }
                val items = mutableListOf<Item>(Item.EmojiHeader(emojiMax, roleSubscription, permission.canCreate))
                // Premium emoji draw on one allowance and the reference lists them under a single
                // heading, animated or not.
                if (roleSubscription) {
                    if (visible.isNotEmpty()) {
                        items += Item.EmojiSection(
                            emojiMax,
                            visible.size,
                            R.string.guild_role_subscriptions_manage_emoji_emoji_section_title,
                        )
                        items += rows(visible.filterNot(ModelEmojiGuild::animated) + visible.filter(ModelEmojiGuild::animated))
                    }
                } else {
                    val static = visible.filterNot(ModelEmojiGuild::animated)
                    val animated = visible.filter(ModelEmojiGuild::animated)
                    if (static.isNotEmpty()) {
                        items += Item.EmojiSection(emojiMax, static.size, R.string.emoji)
                        items += rows(static)
                    }
                    if (animated.isNotEmpty()) {
                        items += Item.EmojiSection(emojiMax, animated.size, R.string.animated_emoji)
                        items += rows(animated)
                    }
                }
                if (visible.isEmpty()) items += Item.EmojiEmpty
                return Model(
                    guild,
                    items,
                    "emoji_${emojis.size + 1}",
                    RoleSubscriptionEmojis.accessTiers(roles, listings),
                    emojis,
                )
            }
        }
    }

    companion object {
        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INTENT_EXTRA_ROLE_SUBSCRIPTION = "INTENT_EXTRA_ROLE_SUBSCRIPTION"
        private const val INVALID_GUILD_ID = -1L
        private const val EMOJI_IMAGE_SIZE = 64
        private const val VIEW_INDEX_CONTENT = 1
        /** RN's list gutter (`space.PX_12`). */
        private const val LIST_GUTTER_DP = 12

        /** Discord JSON error codes the upload explains itself. */
        private const val ERROR_TOO_MANY_EMOJI = 30008
        private const val ERROR_TOO_MANY_ANIMATED_EMOJI = 30018

        fun newInstance(guildId: Long) = WidgetServerSettingsEmojis().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        fun create(context: Context, guildId: Long) = launch(context, guildId)

        @JvmOverloads
        fun launch(context: Context, guildId: Long, roleSubscription: Boolean = false) {
            StoreStream.getAnalytics().onGuildSettingsPaneViewed(
                if (roleSubscription) "ROLE_SUBSCRIPTION_EMOJIS" else "EMOJIS",
                guildId,
            )
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsEmojis::class.java,
                Intent()
                    .putExtra(INTENT_EXTRA_GUILD_ID, guildId)
                    .putExtra(INTENT_EXTRA_ROLE_SUBSCRIPTION, roleSubscription),
            )
        }
    }
}
