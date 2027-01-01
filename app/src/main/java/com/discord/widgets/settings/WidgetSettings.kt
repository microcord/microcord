package com.discord.widgets.settings

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.discord.R
import com.discord.app.AppFragment
import com.discord.app.appViewModels
import com.discord.databinding.WidgetSettingsBinding
import com.discord.models.user.MeUser
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.presence.PresenceUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.ui
import com.discord.utilities.uri.UriHandler
import com.discord.utilities.user.UserUtils.displayName
import com.discord.widgets.debugging.WidgetDebugging
import com.discord.widgets.media.WidgetQRScanner
import com.discord.widgets.multiaccount.WidgetSwitchAccounts
import com.discord.widgets.settings.account.WidgetSettingsAccount
import com.discord.widgets.settings.developer.WidgetSettingsDeveloper
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.user.Badge
import com.discord.widgets.user.WidgetUserStatusSheet
import com.discord.widgets.settings.profile.WidgetEditUserOrGuildMemberProfile
import com.discord.widgets.user.presence.ModelRichPresence
import com.discord.widgets.user.presence.ViewHolderUserRichPresence
import com.discord.widgets.user.profile.ProfileThemeColors
import com.discord.widgets.user.profile.UserProfileHeaderViewModel
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel

/**
 * The user-settings root screen, hosted by the settings tab.
 *
 * Reference: `com.discord.widgets.settings.WidgetSettings` + `SettingsViewModel`.
 *
 * One deliberate divergence from the reference is recorded here:
 *
 * **[hideUnavailableRows]** has no reference counterpart. The reference shows every row and gates
 *    only `developer_options*`, `nitro_settings_container`, `role_subscriptions`,
 *    `nitro_gifting_badge` and `notification_upsell`. Rows here are hidden when their destination
 *    screen does not exist yet, so the screen has no dead taps; every id in [implementedRouteIds]
 *    navigates to a reconstructed screen. Delete the mechanism once the missing screens exist.
 *
 *    One caveat, so the set is not read as stronger than it is: `notifications` reaches a complete
 *    [WidgetSettingsNotifications], but that screen's toggles stay disabled until `StoreStream`
 *    publishes `StoreNotifications` (see `NotificationStore`). The row is exposed anyway because the
 *    destination exists and renders real state — hiding a finished screen is the mistake the parity
 *    audit already caught on `blocked_users`.
 */
class WidgetSettings : AppFragment(R.layout.widget_settings) {

    private val viewModel: SettingsViewModel by appViewModels { SettingsViewModel() }
    private var _binding: WidgetSettingsBinding? = null
    private var richPresenceViewHolder: ViewHolderUserRichPresence? = null
    private var profileColors: ProfileThemeColors? = null
    private val binding get() = requireNotNull(_binding)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetSettingsBinding.bind(view)
        configureToolbar()
        hideUnavailableRows()

        fun openStatus() {
            onSetStatus?.invoke() ?: WidgetUserStatusSheet.show(parentFragmentManager)
        }
        binding.setStatusContainer.apply {
            contentDescription = getString(R.string.set_status)
            isFocusable = true
            setOnClickListener { openStatus() }
        }

        binding.userSettingsProfileHeaderView.apply {
            setOnBadgeClick(Badge.onBadgeClick(parentFragmentManager, requireContext()))
            setOnBannerPress { viewModel.toggleAllowAnimationInReducedMotion() }
            setOnCustomStatusClick(::openStatus)
        }

        binding.appInfoHeader.text = buildString {
            append(getString(R.string.app_information))
            append(" - ")
            append(getString(R.string.manticord_build_label))
        }

        for ((rowId, page) in routes) {
            view.findViewById<View>(rowId).setOnClickListener { SettingsNavigation.push(this, page()) }
        }
        binding.profile.setOnClickListener { WidgetEditUserOrGuildMemberProfile.launch(requireContext()) }

        // Not a bindRoute: the scanner is a fullscreen screen with its own toolbar and status bar
        // colour, so it is launched through the screen router rather than pushed into this tab.
        binding.qrScanner.setOnClickListener { WidgetQRScanner.launch(requireContext()) }

        binding.support.setOnClickListener {
            UriHandler.handle(it.context, SUPPORT_URL)
        }
        binding.supportServer.setOnClickListener {
            UriHandler.handle(it.context, SUPPORT_SERVER_URL)
        }
        binding.acknowledgements.setOnClickListener {
            UriHandler.handle(it.context, ACKNOWLEDGEMENTS_URL)
        }
        binding.notificationUpsellEnable.setOnClickListener {
            openSystemNotificationSettings(it.context)
        }
        binding.notificationUpsellDismiss.setOnClickListener {
            viewModel.dismissPushNotificationUpsell()
        }

        listOf(
            binding.userSettingsHeader,
            binding.nitroHeader,
            binding.appSettingsHeader,
            binding.developerOptionsHeader,
            binding.appInfoHeader,
        ).forEach { ViewCompat.setAccessibilityHeading(it, true) }
    }

    override fun onDestroyView() {
        richPresenceViewHolder = null
        profileColors = null
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        // Reference registers itself as the settings tab's `OnTabSelectedListener` and refreshes
        // here. `widgets/tabs` has no listener registry yet, so the refresh runs on every resume.
        viewModel.refreshSubscriptions()
        viewModel.observeViewState().ui(this).subscribe(::configureUI)
        viewModel.observeRichPresence().ui(this).subscribe(::configureRichPresence)
        viewModel.observeProfileHeaderViewState().ui(this).subscribe { state ->
            // `UserProfileHeaderView` only renders the loaded state; there is nothing to show for
            // any other one.
            if (state is UserProfileHeaderViewModel.ViewState.Loaded) {
                val binding = _binding ?: return@subscribe
                binding.userSettingsProfileHeaderView.updateViewState(state)
                profileColors = state.profileThemeColors(StoreStream.getUserSettingsSystem().isDarkTheme())
                binding.richPresenceContainer.setBackgroundColor(
                    profileColors?.headerSurface ?: ColorCompat.getThemedColor(binding.root, R.attr.toolbarColor),
                )
                applyActivityColors()
            }
        }
    }

    // The profile can load after playback starts, and a new activity can replace the card.
    private fun applyActivityColors() {
        val colors = profileColors
        richPresenceViewHolder?.applyProfileTheme(
            colors,
            ProfileThemeColors.surfaceOverlay(colors),
            colors?.borderOverlay ?: ColorCompat.getThemedColor(this, R.attr.colorBackgroundModifierAccent),
        )
    }

    private fun configureRichPresence(richPresence: ModelRichPresence?) {
        val container = _binding?.richPresenceContainer ?: return
        val activity = richPresence?.primaryActivity
        container.isVisible = activity != null
        if (activity == null) {
            richPresenceViewHolder?.disposeSubscriptions()
            return
        }
        val holder = ViewHolderUserRichPresence.setRichPresence(container, activity, null, richPresenceViewHolder)
        richPresenceViewHolder = holder
        holder.setOnActivityCustomButtonClicked { context, userId, sessionId, applicationId, index ->
            ViewHolderUserRichPresence.openActivityButton(
                this, RestAPI, context, userId, sessionId, applicationId, index,
            )
        }
        holder.configureUi(
            fragmentManager = parentFragmentManager,
            streamContext = null,
            isMe = true,
            user = StoreStream.getUsers().getMe(),
            applicationContext = requireContext().applicationContext,
            richPresence = richPresence,
            userInSameVoiceChannel = false,
        )
        applyActivityColors()
        holder.configureUiTimestamp(activity, this)
    }

    private fun configureToolbar() {
        setActionBarTitle(R.string.user_settings)
        setActionBarTitleLayoutMinimumTappableArea()
        setActionBarOptionsMenu(
            R.menu.menu_settings,
            onSelected = { item ->
                when (item.itemId) {
                    R.id.menu_settings_search -> SettingsNavigation.push(this, WidgetSettingsSearch())
                    R.id.menu_settings_debugging -> WidgetDebugging.launch(requireContext())
                    R.id.menu_settings_switch_accounts -> WidgetSwitchAccounts.show(parentFragmentManager)
                    R.id.menu_settings_log_out -> showLogoutDialog(requireContext())
                }
            },
        )
    }

    private fun configureUI(viewState: SettingsViewModel.ViewState) {
        when (viewState) {
            is SettingsViewModel.ViewState.Uninitialized -> Unit
            is SettingsViewModel.ViewState.Loaded -> configureLoaded(viewState)
        }
    }

    private fun configureLoaded(model: SettingsViewModel.ViewState.Loaded) {
        if (_binding == null) return
        binding.settingsStatusView.setPresence(model.presence)
        binding.settingsPresenceText.setText(PresenceUtils.getStatusStringResForPresence(model.presence))
        binding.userSettingsProfileHeaderView.contentDescription = displayName(model.meUser)

        binding.developerOptionsDivider.visibility = View.VISIBLE
        binding.developerOptionsHeader.visibility = View.VISIBLE
        binding.developerOptions.visibility = View.VISIBLE

        binding.roleSubscriptions.visibility =
            if (model.showRoleSubscriptionsButton) View.VISIBLE else View.GONE

        // The recovered layout names this view `nitroGiftingBadge`, not `nitro_gifting_badge`.
        val badge = binding.nitroGiftingBadge
        if (model.promoCount > 0) {
            badge.text = model.promoCount.toString()
            badge.background = MaterialShapeDrawable(
                ShapeAppearanceModel.Builder().setAllCornerSizes(ShapeAppearanceModel.PILL).build(),
            ).apply {
                fillColor = ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(), R.color.status_red_500),
                )
            }
            badge.visibility = View.VISIBLE
        } else {
            badge.visibility = View.GONE
        }

        val notificationsBlocked = !NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()
        binding.notificationUpsell.visibility =
            if (notificationsBlocked && !model.pushNotificationUpsellDismissed) View.VISIBLE else View.GONE
    }

    private fun showLogoutDialog(context: Context) {
        WidgetNoticeDialog.Builder(context)
            .setTitle(R.string.logout)
            .setMessage(R.string.user_settings_confirm_logout)
            .setNegativeButton(R.string.cancel)
            .setPositiveButton(R.string.logout) {
                onLogout?.invoke() ?: StoreStream.getAuthentication().logout()
            }
            .setDialogAttrTheme(R.attr.notice_theme_positive_red)
            .show(parentFragmentManager)
    }

    private fun openSystemNotificationSettings(context: Context) {
        // Reference: `SystemSettingNavigators.openSystemNotification(context)`, in a utilities
        // package this slice does not own.
        val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(intent) }
    }

    private fun hideUnavailableRows() {
        val keep = setOf(
            R.id.user_settings_header,
            R.id.set_status_container,
            R.id.app_settings_header,
            R.id.developer_options_divider,
            R.id.developer_options_header,
            R.id.app_info_header,
            R.id.support,
            R.id.support_server,
            R.id.acknowledgements,
            *implementedRouteIds.toTypedArray(),
        )
        val rows = binding.userSettingsHeader.parent as ViewGroup
        for (index in 0 until rows.childCount) {
            val child = rows.getChildAt(index)
            child.visibility = if (child.id in keep) View.VISIBLE else View.GONE
        }
    }

    companion object {
        private const val SUPPORT_URL = "https://support.discord.com"
        private const val SUPPORT_SERVER_URL = "https://discord.gg/YE8deBEVyd"
        private const val ACKNOWLEDGEMENTS_URL = "https://discord.com/acknowledgements"

        /** Rows that push a settings page into this tab, by row id. [WidgetSettingsSearch] indexes these pages. */
        internal val routes: Map<Int, () -> Fragment> = mapOf(
            R.id.account to ::WidgetSettingsAccount,
            R.id.privacy to ::WidgetSettingsPrivacy,
            R.id.authorized_apps to ::WidgetSettingsAuthorizedApps,
            R.id.sessions to ::WidgetSettingsSessions,
            R.id.voice to ::WidgetSettingsVoice,
            R.id.notifications to ::WidgetSettingsNotifications,
            R.id.text_images_settings to ::WidgetSettingsMedia,
            R.id.appearance to ::WidgetSettingsAppearance,
            R.id.accessibility to ::WidgetSettingsAccessibility,
            R.id.behavior to ::WidgetSettingsBehavior,
            R.id.language to ::WidgetSettingsLanguage,
            R.id.activity_status to ::WidgetSettingsActivityStatus,
            R.id.backend to ::WidgetSettingsBackend,
            R.id.proxy to ::WidgetSettingsProxy,
            R.id.feature_flags to ::WidgetSettingsFeatureFlags,
            R.id.plugins to ::WidgetSettingsPlugins,
            R.id.developer_options to ::WidgetSettingsDeveloper,
            R.id.updates to ::WidgetSettingsUpdates,
        )

        /** Rows whose destination screen exists; everything else is hidden by [hideUnavailableRows]. */
        internal val implementedRouteIds = routes.keys + setOf(R.id.profile, R.id.qr_scanner)

        /**
         * Host overrides, kept because `WidgetTabsHost` assigns them so the settings tab can push
         * destinations into its own child fragment manager instead of the parent one. Each has a
         * working default; the reference has no equivalent indirection.
         */
        @JvmField var onSetStatus: (() -> Unit)? = null
        @JvmField var onLogout: (() -> Unit)? = null

        internal fun displayName(user: MeUser) = user.displayName
    }
}
