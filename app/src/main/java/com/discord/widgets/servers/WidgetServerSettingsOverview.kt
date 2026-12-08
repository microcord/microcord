package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.permission.Permission
import com.discord.app.AppBottomSheet
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.app.appViewModels
import com.discord.databinding.WidgetServerSettingsOverviewBinding
import com.discord.databinding.WidgetServerSettingsOverviewModernBinding
import com.discord.dialogs.ImageUploadDialog
import com.discord.i18n.i18nPlural
import com.discord.media_picker.MediaPicker
import com.discord.models.guild.Guild
import com.discord.models.user.MeUser
import com.discord.nullserializable.NullSerializable
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreGuildProfiles
import com.discord.stores.StoreStream
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.view.extensions.getTextOrEmpty
import com.discord.utilities.view.extensions.setText
import com.discord.views.CheckedSetting
import com.discord.views.RadioManager
import com.discord.views.VitoImageView
import com.discord.widgets.channels.WidgetChannelSelector
import com.discord.widgets.chat.list.actions.MessageMenuGroup
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.SettingsStrings
import com.discord.widgets.settings.StatefulViews
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.textfield.TextInputLayout

/**
 * "Overview" server settings: name and icon, AFK channel and timeout, system channel and its
 * message flags, the guild's default notification level, the Boost progress bar, description,
 * banner and invite splash.
 *
 * Reference: `com.discord.widgets.servers.WidgetServerSettingsOverview`. Every control writes into
 * [StatefulViews] rather than straight to the API, and one `PATCH /guilds/{id}` commits the lot —
 * so the screen has to keep rendering from the store without discarding pending edits, which is
 * exactly what `StatefulViews.get(id, serverValue)` provides.
 *
 * Manticord: unless the legacy UI flag is on, the screen follows React Native's
 * `GuildSettingsModalOverview` (grouped cards, a toolbar Save, a Delete Server row for the owner).
 * Where the two clients differ the modern layout takes React Native's behaviour:
 * - system-message switches stay usable without a system channel;
 * - "All messages" is never disabled on a large guild, only captioned (`>= 2500` members);
 * - the inactive timeout row is disabled while there is no inactive channel.
 * React Native edits the icon from the settings landing header; it stays here because the guild
 * welcome card opens this screen straight into the icon picker. Leaving with pending edits still
 * asks before discarding them, where React Native drops them silently.
 *
 * Two behaviours worth naming:
 * - **System-channel flags are stored inverted.** `systemChannelFlags` is a *suppression* bitmask, so
 *   a checked "send join messages" switch means the bit is **clear**.
 * - **The legacy layout disables "All messages" on a large guild.** Above Discord's member threshold
 *   the default notification level is forced to mentions-only, and the radio carries a tooltip.
 *
 * The two layouts share no binding class, so the views are resolved once into the fields below.
 */
class WidgetServerSettingsOverview : AppFragment(R.layout.widget_server_settings_overview) {

    private val guildId: Long
        get() = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
            ?.takeIf { it != INVALID_GUILD_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)

    private val viewModel: ServerSettingsOverviewViewModel by appViewModels {
        ServerSettingsOverviewViewModel(guildId)
    }

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }

    private val state = StatefulViews(
        R.id.overview_name,
        R.id.server_settings_overview_icon,
        R.id.afk_channel,
        R.id.afk_timeout_wrap,
        R.id.system_channel,
        R.id.system_channel_join,
        R.id.system_channel_join_replies,
        R.id.system_channel_boost,
        R.id.system_channel_guild_reminders,
        R.id.system_channel_role_subscription_purchase,
        R.id.system_channel_role_subscription_purchase_replies,
        R.id.system_channel_voice_hangout,
        R.id.premium_progress_bar,
        R.id.overview_description,
        R.id.upload_banner,
        R.id.upload_splash,
        STATE_ID_NOTIFICATION_DEFAULT,
    )

    private var hasOpenedAvatarPicker = false
    private var imageSelectedResult: ((String) -> Unit)? = null
    private var loaded: ServerSettingsOverviewViewModel.ViewState.Loaded? = null
    private var saving = false

    private lateinit var scroll: View
    private lateinit var icon: VitoImageView
    private lateinit var iconText: TextView
    private lateinit var iconRemove: TextView
    private lateinit var nameInput: TextInputLayout
    private lateinit var afkChannel: TextView
    private lateinit var afkChannelWrap: View
    private lateinit var afkTimeout: TextView
    private lateinit var afkTimeoutWrap: View
    private lateinit var systemChannel: TextView
    private lateinit var systemChannelWrap: View
    private lateinit var systemToggles: Map<Int, CheckedSetting>
    private lateinit var premiumProgressBar: CheckedSetting
    private lateinit var descriptionInput: TextInputLayout
    private lateinit var notificationAll: CheckedSetting
    private lateinit var notificationOnlyMentions: CheckedSetting
    private lateinit var notificationRadios: RadioManager
    private lateinit var banner: ImageRow
    private lateinit var splash: ImageRow

    /** Legacy only: the save FAB. The modern layout saves from the toolbar. */
    private var save: FloatingActionButton? = null

    /** Modern only. */
    private var modernBinding: WidgetServerSettingsOverviewModernBinding? = null

    /** One banner/splash picker: the section, its tappable frame, the image and its Remove link. */
    private class ImageRow(
        val section: View,
        val container: View,
        val image: VitoImageView,
        val remove: TextView,
        /** The legacy layout's perk-lock decorations, which this screen never shows. */
        val lockedDecorations: List<View> = emptyList(),
        /** The modern layout's placeholder, shown while nothing is uploaded. */
        val empty: View? = null,
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(
            if (modern) R.layout.widget_server_settings_overview_modern else R.layout.widget_server_settings_overview,
            container,
            false,
        )

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        if (modern) bindModern(view) else bindLegacy(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.overview)
        retainInstance = true

        notificationRadios = RadioManager(listOf(notificationAll, notificationOnlyMentions))

        save?.hide()
        state.setupUnsavedChangesConfirmation(this)
        state.onEdited = ::refreshSaveAction
        state.setupTextWatcherWithSaveAction(this, save, nameInput, descriptionInput)
        // The two channel rows and the timeout row are set by a picker, not typed into, so they are
        // registered as optional: a guild legitimately has no AFK or system channel.
        state.addOptionalFields(afkChannel, systemChannel, descriptionInput)
        WidgetChannelSelector.registerForResult(this, REQUEST_KEY_AFK_CHANNEL, allowNullChannel = true) { id, _ ->
            val channel = StoreStream.getChannels().getChannel(id)
            state.put(afkChannel.id, channel)
            configureAfkChannel(channel)
            refreshSaveAction()
        }
        WidgetChannelSelector.registerForResult(this, REQUEST_KEY_SYSTEM_CHANNEL, allowNullChannel = true) { id, _ ->
            val channel = StoreStream.getChannels().getChannel(id)
            state.put(systemChannel.id, channel)
            configureSystemChannel(channel)
            loaded?.let { configureSystemChannelToggles(it.guild, channel != null, it.isCreatorMonetizable) }
            refreshSaveAction()
        }
    }

    private fun bindLegacy(view: View) {
        val binding = WidgetServerSettingsOverviewBinding.bind(view)
        scroll = binding.serverSettingsOverviewScroll
        icon = binding.header.serverSettingsOverviewIcon
        iconText = binding.header.serverSettingsOverviewIconText
        iconRemove = binding.header.serverSettingsOverviewIconRemove
        nameInput = binding.header.overviewName
        afkChannel = binding.afk.afkChannel
        afkChannelWrap = binding.afk.afkChannelWrap
        afkTimeout = binding.afk.afkTimeout
        afkTimeoutWrap = binding.afk.afkTimeoutWrap
        systemChannel = binding.systemChannel.systemChannel
        systemChannelWrap = binding.systemChannel.systemChannelWrap
        systemToggles = with(binding.systemChannel) {
            systemToggleMap(
                systemChannelJoin, systemChannelJoinReplies, systemChannelBoost, systemChannelGuildReminders,
                systemChannelRoleSubscriptionPurchase, systemChannelRoleSubscriptionPurchaseReplies,
                systemChannelVoiceHangout,
            )
        }
        premiumProgressBar = binding.premiumProgressBar.premiumProgressBar
        descriptionInput = binding.description.overviewDescription
        notificationAll = binding.notifications.serverSettingsOverviewNotificationAll
        notificationOnlyMentions = binding.notifications.serverSettingsOverviewNotificationOnlyMentions
        banner = with(binding.uploadBanner) {
            ImageRow(
                root, serverSettingsOverviewUploadBannerContainer, uploadBanner, serverSettingsOverviewUploadBannerRemove,
                listOf(uploadBannerUnlock, uploadBannerNitroTier, animatedBannerUpsell.root),
            )
        }
        splash = with(binding.uploadSplash) {
            ImageRow(
                root, serverSettingsOverviewUploadSplashContainer, uploadSplash, serverSettingsOverviewUploadSplashRemove,
                listOf(uploadSplashUnlock, uploadSplashNitroTier),
            )
        }
        save = binding.save
        binding.header.iconLabel.text = SettingsStrings.render(
            view.context,
            R.string.minimum_size,
            "size" to MINIMUM_ICON_SIZE_PX,
        )
    }

    private fun bindModern(view: View) {
        val binding = WidgetServerSettingsOverviewModernBinding.bind(view)
        modernBinding = binding
        scroll = binding.serverSettingsOverviewScroll
        icon = binding.serverSettingsOverviewIcon
        iconText = binding.serverSettingsOverviewIconText
        iconRemove = binding.serverSettingsOverviewIconRemove
        nameInput = binding.overviewName
        afkChannel = binding.afkChannel
        afkChannelWrap = binding.afkChannelWrap
        afkTimeout = binding.afkTimeout
        afkTimeoutWrap = binding.afkTimeoutWrap
        systemChannel = binding.systemChannel
        systemChannelWrap = binding.systemChannelWrap
        systemToggles = systemToggleMap(
            binding.systemChannelJoin, binding.systemChannelJoinReplies, binding.systemChannelBoost,
            binding.systemChannelGuildReminders, binding.systemChannelRoleSubscriptionPurchase,
            binding.systemChannelRoleSubscriptionPurchaseReplies, binding.systemChannelVoiceHangout,
        )
        premiumProgressBar = binding.premiumProgressBar
        descriptionInput = binding.overviewDescription
        notificationAll = binding.serverSettingsOverviewNotificationAll
        notificationOnlyMentions = binding.serverSettingsOverviewNotificationOnlyMentions
        banner = ImageRow(
            binding.overviewBannerSection, binding.serverSettingsOverviewUploadBannerContainer,
            binding.uploadBanner, binding.serverSettingsOverviewUploadBannerRemove,
            empty = binding.uploadBannerEmpty,
        )
        splash = ImageRow(
            binding.overviewSplashSection, binding.serverSettingsOverviewUploadSplashContainer,
            binding.uploadSplash, binding.serverSettingsOverviewUploadSplashRemove,
            empty = binding.uploadSplashEmpty,
        )
        bindLearnMore(binding.uploadBannerLearnMore, R.string.guild_settings_banner_recommend, ARTICLE_GUILD_BANNER)
        bindLearnMore(binding.uploadSplashLearnMore, R.string.guild_settings_splash_recommend, ARTICLE_GUILD_INVITE_SPLASH)
        setActionBarOptionsMenu(R.menu.menu_server_settings_overview, onSelected = {
            if (it.itemId == R.id.menu_server_settings_overview_save) loaded?.let(::saveChanges)
        })
    }

    private fun bindLearnMore(view: TextView, stringRes: Int, article: String) {
        view.text = SettingsStrings.render(view.context, stringRes, "articleURL" to article)
        view.movementMethod = LinkMovementMethod.getInstance()
    }

    /** The system-message switches keyed by the flag each one suppresses, in layout order. */
    private fun systemToggleMap(vararg toggles: CheckedSetting): Map<Int, CheckedSetting> =
        SYSTEM_CHANNEL_FLAGS.zip(toggles).toMap()

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState().ui(this).appSubscribe(
            WidgetServerSettingsOverview::class.java,
            onNext = ::configureUI,
        )
    }

    override fun onDestroyView() {
        modernBinding = null
        super.onDestroyView()
    }

    private fun configureUI(viewState: ServerSettingsOverviewViewModel.ViewState) {
        when (viewState) {
            is ServerSettingsOverviewViewModel.ViewState.Uninitialized -> Unit
            is ServerSettingsOverviewViewModel.ViewState.Unauthorized -> appActivity?.onBackPressed()
            is ServerSettingsOverviewViewModel.ViewState.Loaded -> configureLoaded(viewState)
        }
    }

    private fun configureLoaded(viewState: ServerSettingsOverviewViewModel.ViewState.Loaded) {
        loaded = viewState
        val guild = viewState.guild
        setActionBarSubtitle(guild.name)

        configureIcon(guild)
        configureImage(
            splash,
            guild.canHaveSplash(),
            IconUtils.getGuildSplashUrl(guild, resources.displayMetrics.widthPixels),
        )
        configureImage(
            banner,
            guild.canHaveBanner(),
            IconUtils.getBannerForGuild(guild, resources.displayMetrics.widthPixels, false),
        )
        nameInput.setText(state.get(nameInput.id, guild.name))
        descriptionInput.setText(state.get(descriptionInput.id, guild.description.orEmpty()))
        configurePremiumProgressBar(guild)

        val currentAfkChannel = state.get(afkChannel.id, viewState.afkChannel)
        configureAfkChannel(currentAfkChannel)
        afkChannelWrap.setOnClickListener {
            WidgetChannelSelector.launchForVoice(
                this,
                guild.id,
                REQUEST_KEY_AFK_CHANNEL,
                includeNoChannel = true,
                noChannelStringId = R.string.no_afk_channel,
            )
        }

        val afkTimeoutSeconds = state.get(afkTimeoutWrap.id, guild.afkTimeout)
        afkTimeout.text = afkTimeoutLabel(requireContext(), displayedAfkTimeout(afkTimeoutSeconds, currentAfkChannel != null))
        afkTimeoutWrap.setOnClickListener {
            AfkBottomSheet()
                .show(childFragmentManager, AfkBottomSheet::class.java.name)
        }

        val currentSystemChannel = state.get(systemChannel.id, viewState.systemChannel)
        configureSystemChannel(currentSystemChannel)
        systemChannelWrap.setOnClickListener {
            WidgetChannelSelector.launchForText(
                this,
                guild.id,
                REQUEST_KEY_SYSTEM_CHANNEL,
                includeNoChannel = true,
                noChannelStringId = R.string.no_system_channel,
            )
        }
        configureSystemChannelToggles(guild, currentSystemChannel != null, viewState.isCreatorMonetizable)

        configureNotificationRadios(
            selected = state.get(STATE_ID_NOTIFICATION_DEFAULT, guild.defaultMessageNotifications),
            viewState = viewState,
        )

        modernBinding?.let { binding ->
            binding.overviewDeleteGroup.isVisible = viewState.canDeleteGuild
            binding.overviewDelete.setOnClickListener {
                WidgetServerDeleteDialog.show(parentFragmentManager, guild.id)
            }
        }

        refreshSaveAction()
        save?.setOnClickListener { saveChanges(viewState) }
    }

    /**
     * React Native shows the save action only while something changed, and hides it while the
     * request runs; the legacy FAB keeps its own rule.
     */
    private fun refreshSaveAction() {
        if (modern) {
            appActivity?.toolbar?.menu?.findItem(R.id.menu_server_settings_overview_save)?.isVisible =
                !saving && state.canSave()
        } else {
            state.configureSaveActionView(save)
        }
    }

    private fun configureIcon(guild: Guild) {
        val original = IconUtils.getForGuild(guild, allowAnimation = true, size = ICON_SIZE_DP)
        val current = state.get(icon.id, original)
        if (!hasOpenedAvatarPicker && mostRecentIntent.getBooleanExtra(INTENT_EXTRA_OPEN_AVATAR_PICKER, false)) {
            openImagePicker { configureIcon(guild, it) }
        }
        icon.setOnClickListener { openImagePicker { configureIcon(guild, it) } }
        IconUtils.setIcon(icon, current, R.dimen.avatar_size_xxlarge)
        // The lettered fallback is a sibling of the image, not a placeholder inside it.
        iconText.visibility = if (current.isNullOrBlank()) View.VISIBLE else View.GONE
        iconText.text = guild.shortName
        iconRemove.visibility = if (current.isNullOrBlank()) View.GONE else View.VISIBLE
        iconRemove.setOnClickListener { configureIcon(guild, null) }
    }

    private fun configureIcon(guild: Guild, updated: String?) {
        state.put(icon.id, updated.orEmpty())
        configureIcon(guild)
        refreshSaveAction()
    }

    /**
     * Binds a banner or splash picker. Both clients drop the whole section on a guild without the
     * feature rather than showing a locked tile; "Remove" stores `""`, which saves as an explicit null.
     */
    private fun configureImage(row: ImageRow, allowed: Boolean, original: String?) {
        row.section.isVisible = allowed
        if (!allowed) return
        val current = state.get(row.image.id, original)
        IconUtils.setIcon(row.image, current)
        row.container.setOnClickListener {
            openImagePicker { value -> updateImage(row, value, original) }
        }
        row.remove.isVisible = !current.isNullOrBlank()
        row.empty?.isVisible = current.isNullOrBlank()
        row.remove.setOnClickListener { updateImage(row, "", original) }
        row.lockedDecorations.forEach { it.isVisible = false }
    }

    private fun updateImage(row: ImageRow, value: String, original: String?) {
        state.put(row.image.id, value)
        configureImage(row, true, original)
        refreshSaveAction()
    }

    private fun openImagePicker(onSelected: (String) -> Unit) {
        hasOpenedAvatarPicker = true
        imageSelectedResult = onSelected
        openMediaChooser()
    }

    override fun onImageChosen(uri: Uri, mimeType: String) {
        super.onImageChosen(uri, mimeType)
        ImageUploadDialog.show(
            parentFragmentManager,
            uri,
            mediaPickerProvider(),
            mimeType,
            imageSelectedResult,
            ImageUploadDialog.PreviewType.GUILD_AVATAR,
        )
    }

    override fun onImageCropped(uri: Uri, mimeType: String) {
        super.onImageCropped(uri, mimeType)
        MGImages.requestDataUrl(context, uri, mimeType, imageSelectedResult)
    }

    private fun mediaPickerProvider() = object : MediaPicker.Provider {
        override fun requireContext() = this@WidgetServerSettingsOverview.requireContext()
        override fun getImageFile() = imageFile
        @Suppress("DEPRECATION")
        override fun startActivityForResult(intent: Intent, requestCode: Int) =
            this@WidgetServerSettingsOverview.startActivityForResult(intent, requestCode)
    }

    private fun configureAfkChannel(channel: Channel?) {
        afkChannel.text = channel?.name ?: getString(R.string.no_afk_channel)
        // React Native greys out the timeout while there is no inactive channel to move anyone to.
        if (modern) {
            afkTimeoutWrap.isEnabled = channel != null
            afkTimeoutWrap.alpha = if (channel != null) 1f else DISABLED_ALPHA
        }
    }

    /** The legacy row shows what the guild holds; React Native falls back to its 5 minute option. */
    private fun displayedAfkTimeout(seconds: Int, hasAfkChannel: Boolean): Int =
        if (modern) modernAfkTimeout(seconds, hasAfkChannel) else seconds

    private fun configureSystemChannel(channel: Channel?) {
        systemChannel.text = channel?.name ?: getString(R.string.no_system_channel)
    }

    /**
     * Binds the system-channel switches.
     *
     * `systemChannelFlags` suppresses messages, so each switch shows the **inverse** of its bit.
     * The legacy layout disables them all without a system channel; React Native keeps them usable.
     * The two role-subscription rows only appear on a monetizable guild, or on one that already has
     * the bit set.
     */
    private fun configureSystemChannelToggles(
        guild: Guild,
        hasSystemChannel: Boolean,
        isCreatorMonetizable: Boolean,
    ) {
        val visible = visibleSystemChannelFlags(guild.systemChannelFlags, isCreatorMonetizable)
        systemToggles.forEach { (flag, toggle) ->
            toggle.isVisible = flag in visible
            val enabledOnServer = (guild.systemChannelFlags and flag) == 0
            toggle.setChecked(state.get(toggle.id, enabledOnServer), false)
            if (modern || hasSystemChannel) {
                toggle.setContainerClickListener {
                    toggle.toggle()
                    state.put(toggle.id, toggle.isChecked())
                    refreshSaveAction()
                }
            } else {
                toggle.setContainerClickListener(null)
                toggle.setDisabledTooltip(null)
            }
        }
        (systemChannelWrap.parent as? MessageMenuGroup)?.refresh()
    }

    private fun configurePremiumProgressBar(guild: Guild) {
        premiumProgressBar.setChecked(
            state.get(premiumProgressBar.id, guild.premiumProgressBarEnabled),
            false,
        )
        premiumProgressBar.setContainerClickListener {
            premiumProgressBar.toggle()
            state.put(premiumProgressBar.id, premiumProgressBar.isChecked())
            refreshSaveAction()
        }
    }

    private fun configureNotificationRadios(
        selected: Int,
        viewState: ServerSettingsOverviewViewModel.ViewState.Loaded,
    ) {
        val radios = listOf(
            notificationAll to NOTIFICATION_ALL_MESSAGES,
            notificationOnlyMentions to NOTIFICATION_ONLY_MENTIONS,
        )
        if (modern) {
            notificationAll.setSubtext(
                if (viewState.showsNotifyAllWarning) getString(R.string.large_guild_notify_all_messages_members) else null,
            )
        }
        radios.forEach { (radio, level) ->
            // A legacy guild past the member threshold may not default everyone to "all messages";
            // the tooltip is the only thing that explains the greyed-out row.
            if (!modern && level == NOTIFICATION_ALL_MESSAGES && viewState.isAboveNotifyAllSize) {
                radio.setDisabledTooltip(R.string.large_guild_notify_all_messages_description)
            } else {
                radio.setContainerClickListener {
                    notificationRadios.setChecked(radio)
                    state.put(STATE_ID_NOTIFICATION_DEFAULT, level)
                    refreshSaveAction()
                }
            }
            if (selected == level) notificationRadios.setChecked(radio)
        }
    }

    /**
     * Commits every pending edit in one PATCH, carrying only the fields that changed.
     *
     * React Native echoes the whole edited guild back. That stopped working here: the API rejects
     * the current icon's CDN URL as image data ("Invalid Form Body"), and the feature list fails for
     * features this client does not know, which drop out of it and read as removals ("Missing
     * Access"). The echo also nulled fields the screen never shows, such as the safety alerts
     * channel. A diff reaches the same server state.
     */
    private fun saveChanges(viewState: ServerSettingsOverviewViewModel.ViewState.Loaded) {
        if (saving) return
        val guild = viewState.guild
        val update = buildUpdate(
            guild = guild,
            name = nameInput.getTextOrEmpty(),
            description = descriptionInput.getTextOrEmpty(),
            messagesEnabled = systemToggles.mapValues { (_, toggle) -> state.get(toggle.id, toggle.isChecked()) },
            afkChannelId = changedChannel(afkChannel.id),
            afkTimeout = state.getIfChanged(afkTimeoutWrap.id),
            systemChannelId = changedChannel(systemChannel.id),
            defaultMessageNotifications = state.getIfChanged(STATE_ID_NOTIFICATION_DEFAULT),
            premiumProgressBarEnabled = state.getIfChanged(premiumProgressBar.id),
            icon = changedImage(icon.id),
            splash = changedImage(splash.image.id),
            banner = changedImage(banner.image.id),
        )
        saving = true
        refreshSaveAction()
        RestAPI.api.updateGuild(guild.id, update)
            .restSubscribeOn()
            .ui(this)
            .appSubscribe(
                WidgetServerSettingsOverview::class.java,
                context,
                onTerminated = {
                    saving = false
                    refreshSaveAction()
                },
            ) {
                saving = false
                // The saved values become the new baseline, so the save action hides again.
                state.clear(clearDefaults = true)
                refreshSaveAction()
                hideKeyboard()
                scroll.scrollTo(0, 0)
                AppToast.show(this, R.string.server_settings_updated)
            }
    }

    /** A picked image as its data URL; a removed one (stored as "") as an explicit null. */
    private fun changedImage(id: Int): NullSerializable<String>? {
        if (!state.hasChanged(id)) return null
        val value = state.getIfChanged<String>(id)
        return if (value.isNullOrEmpty()) NullSerializable.Null() else NullSerializable.Value(value)
    }

    private fun changedChannel(id: Int): NullSerializable<Long>? {
        if (!state.hasChanged(id)) return null
        return state.getIfChanged<Channel>(id)?.let { NullSerializable.Value(it.id) } ?: NullSerializable.Null()
    }

    /** The AFK timeout picker. Every option is a fixed value Discord accepts. */
    internal class AfkBottomSheet : AppBottomSheet() {

        override fun getContentViewResId(): Int =
            R.layout.widget_server_settings_overview_afk_timeout

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            ROW_IDS.forEachIndexed { index, rowId ->
                val seconds = AFK_TIMEOUT_SECONDS[index]
                val row = view.findViewById<TextView>(rowId)
                row.text = afkTimeoutLabel(view.context, seconds)
                row.setOnClickListener {
                    // The host owns the pending value, so the sheet only reports the pick.
                    (parentFragment as? WidgetServerSettingsOverview)?.onAfkTimeoutPicked(seconds)
                    dismiss()
                }
            }
        }

        companion object {
            private val ROW_IDS = listOf(
                R.id.server_settings_overview_afk_timeout_01,
                R.id.server_settings_overview_afk_timeout_05,
                R.id.server_settings_overview_afk_timeout_15,
                R.id.server_settings_overview_afk_timeout_30,
                R.id.server_settings_overview_afk_timeout_60,
            )
        }
    }

    /**
     * Records a pick from [AfkBottomSheet].
     *
     * The sheet reports back through the child fragment manager rather than a captured lambda, so a
     * sheet that survives a configuration change still reaches the recreated screen.
     */
    internal fun onAfkTimeoutPicked(seconds: Int) {
        state.put(afkTimeoutWrap.id, seconds)
        afkTimeout.text = afkTimeoutLabel(requireContext(), seconds)
        refreshSaveAction()
    }

    /** Exact 126.21 state shape retained for the nested JVM contract. */
    internal class Model(
        val guild: Guild,
        me: MeUser,
        val afkChannelModel: Channel?,
        val systemChannelModel: Channel?,
        permissions: Long?,
        guildProfile: StoreGuildProfiles.GuildProfileData?,
    ) {
        val isOwner = guild.isOwner(me.id)
        val canManage = isOwner || PermissionUtils.canAndIsElevated(
            Permission.MANAGE_GUILD,
            permissions,
            me.mfaEnabled,
            guild.mfaLevel,
        )
        private val approximateMemberCount = guildProfile?.data?.approximateMemberCount
        val isAboveNotifyAllSize =
            approximateMemberCount != null &&
                approximateMemberCount > ServerSettingsOverviewViewModel.NOTIFY_ALL_MEMBER_LIMIT

        companion object
    }

    companion object {
        /** Matches `avatar_size_xxlarge`, which is what the editor draws it at. */
        private const val ICON_SIZE_DP = 80

        private const val DISABLED_ALPHA = 0.3f

        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INTENT_EXTRA_OPEN_AVATAR_PICKER = "INTENT_EXTRA_OPEN_AVATAR_PICKER"
        private const val INVALID_GUILD_ID = -1L
        private const val REQUEST_KEY_AFK_CHANNEL = "REQUEST_KEY_AFK_CHANNEL"
        private const val REQUEST_KEY_SYSTEM_CHANNEL = "REQUEST_KEY_SYSTEM_CHANNEL"

        /** React Native's `HelpdeskArticles.GUILD_BANNER_SPLASH` and `GUILD_INVITE_SPLASH`. */
        private const val ARTICLE_GUILD_BANNER = "https://support.discord.com/hc/articles/360028716472"
        private const val ARTICLE_GUILD_INVITE_SPLASH = "https://support.discord.com/hc/articles/4415841146391"

        /**
         * The default-notification radios are not a single view, so [StatefulViews] needs a key that
         * is not a view id. The reference uses this exact literal.
         */
        private const val STATE_ID_NOTIFICATION_DEFAULT = 90001

        private const val MINIMUM_ICON_SIZE_PX = "128"

        /** `systemChannelFlags` bits — each one *suppresses* a kind of system message. */
        internal const val SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATIONS = 1
        internal const val SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS = 2
        internal const val SYSTEM_CHANNEL_SUPPRESS_GUILD_REMINDERS = 4
        internal const val SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATION_REPLIES = 8
        internal const val SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE = 16
        internal const val SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES = 32
        internal const val SYSTEM_CHANNEL_SUPPRESS_VOICE_SESSION = 512

        /** The switches' flags, in the order both layouts declare the switches. */
        private val SYSTEM_CHANNEL_FLAGS = listOf(
            SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATIONS,
            SYSTEM_CHANNEL_SUPPRESS_JOIN_NOTIFICATION_REPLIES,
            SYSTEM_CHANNEL_SUPPRESS_PREMIUM_SUBSCRIPTIONS,
            SYSTEM_CHANNEL_SUPPRESS_GUILD_REMINDERS,
            SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE,
            SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES,
            SYSTEM_CHANNEL_SUPPRESS_VOICE_SESSION,
        )

        private const val NOTIFICATION_ALL_MESSAGES = 0
        private const val NOTIFICATION_ONLY_MENTIONS = 1

        /** The AFK timeouts Discord offers, in the row order the sheet's layout declares. */
        private val AFK_TIMEOUT_SECONDS = listOf(60, 300, 900, 1800, 3600)

        /**
         * Which system-message switches show. The two role-subscription rows need a monetizable
         * guild or their bit already set, as in both clients. React Native also gates the voice
         * hangout row behind an experiment this client cannot read, so it stays visible as in 126.21.
         */
        internal fun visibleSystemChannelFlags(systemChannelFlags: Int, isCreatorMonetizable: Boolean): Set<Int> =
            SYSTEM_CHANNEL_FLAGS.filterTo(LinkedHashSet()) { flag ->
                when (flag) {
                    SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE,
                    SYSTEM_CHANNEL_SUPPRESS_ROLE_SUBSCRIPTION_PURCHASE_REPLIES ->
                        isCreatorMonetizable || (systemChannelFlags and flag) != 0
                    else -> true
                }
            }

        /**
         * React Native shows its 5 minute option without an inactive channel or for a timeout it
         * does not offer.
         */
        internal fun modernAfkTimeout(seconds: Int, hasAfkChannel: Boolean): Int =
            if (hasAfkChannel && seconds in AFK_TIMEOUT_SECONDS) seconds else AFK_TIMEOUT_SECONDS[1]

        /**
         * Rewrites only the bits the screen renders; anything else the server set stays as it was,
         * which a rebuild-from-zero would silently clear. [messagesEnabled] maps a suppression flag
         * to whether its message is wanted.
         */
        internal fun applySystemChannelFlags(current: Int, messagesEnabled: Map<Int, Boolean>): Int =
            messagesEnabled.entries.fold(current) { flags, (flag, enabled) ->
                if (enabled) flags and flag.inv() else flags or flag
            }

        /**
         * The PATCH body: every field left as the guild has it is omitted. Name and description are
         * compared trimmed; the picker-backed fields arrive already diffed (`null` = untouched).
         */
        internal fun buildUpdate(
            guild: Guild,
            name: String,
            description: String,
            messagesEnabled: Map<Int, Boolean>,
            afkChannelId: NullSerializable<Long>?,
            afkTimeout: Int?,
            systemChannelId: NullSerializable<Long>?,
            defaultMessageNotifications: Int?,
            premiumProgressBarEnabled: Boolean?,
            icon: NullSerializable<String>?,
            splash: NullSerializable<String>?,
            banner: NullSerializable<String>?,
        ): RestAPIParams.UpdateGuild {
            val flags = applySystemChannelFlags(guild.systemChannelFlags, messagesEnabled)
            val trimmedName = name.trim()
            val trimmedDescription = description.trim()
            return RestAPIParams.UpdateGuild(
                afkChannelId = afkChannelId,
                afkTimeout = afkTimeout,
                systemChannelId = systemChannelId,
                defaultMessageNotifications = defaultMessageNotifications,
                icon = icon,
                name = trimmedName.takeIf { it != guild.name },
                splash = splash,
                banner = banner,
                systemChannelFlags = flags.takeIf { it != guild.systemChannelFlags },
                description = trimmedDescription.takeIf { it != guild.description.orEmpty() },
                premiumProgressBarEnabled = premiumProgressBarEnabled,
            )
        }

        /** The label for an AFK timeout, or `""` for a value Discord does not offer. */
        internal fun afkTimeoutLabel(context: Context, seconds: Int): CharSequence = when (seconds) {
            60 -> context.i18nPlural(R.plurals.duration_minutes_minutes, 1, "minutes" to 1)
            300 -> context.i18nPlural(R.plurals.duration_minutes_minutes, 5, "minutes" to 5)
            900 -> context.i18nPlural(R.plurals.duration_minutes_minutes, 15, "minutes" to 15)
            1800 -> context.i18nPlural(R.plurals.duration_minutes_minutes, 30, "minutes" to 30)
            3600 -> context.i18nPlural(R.plurals.duration_hours_hours, 1, "hours" to 1)
            else -> ""
        }

        fun newInstance(guildId: Long) = WidgetServerSettingsOverview().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        @JvmOverloads
        fun launch(context: Context, guildId: Long, openAvatarPicker: Boolean = false) {
            StoreStream.getAnalytics().onGuildSettingsPaneViewed("OVERVIEW", guildId)
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsOverview::class.java,
                Intent()
                    .putExtra(INTENT_EXTRA_GUILD_ID, guildId)
                    .putExtra(INTENT_EXTRA_OPEN_AVATAR_PICKER, openAvatarPicker),
            )
        }
    }
}
