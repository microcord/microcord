package com.discord.widgets.tabs

import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.Lifecycle
import com.discord.api.channel.isStageVoiceChannel
import androidx.core.view.updateLayoutParams
import com.discord.R
import com.discord.panels.OverlappingPanelsLayout
import com.discord.app.AppLog
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.app.appViewModels
import com.discord.databinding.WidgetTabsHostBinding
import com.discord.plugins.PluginUiRegistry
import com.discord.stores.StoreNavigation
import com.discord.stores.StoreInviteSettings
import com.discord.stores.StoreStream
import com.discord.utilities.channel.ChannelSelector
import com.discord.utilities.analytics.AnalyticsTracker
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.theme.ThemeWallpaper
import android.graphics.drawable.ColorDrawable
import com.discord.utilities.intent.AppIntentContract
import com.discord.utilities.intent.DeepLinkRoute
import com.discord.utilities.intent.LinkParseResult
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.bindToComponentLifecycle
import com.discord.utilities.rx.ui
import com.discord.utilities.view.extensions.setForwardingWindowInsetsListener
import com.discord.widgets.guilds.invite.WidgetGuildInvite
import com.discord.widgets.auth.WidgetOauth2Authorize
import com.discord.widgets.auth.WidgetRemoteAuth
import com.discord.widgets.media.WidgetQRScanner
import com.discord.widgets.applicationdirectory.ApplicationInstallCoordinator
import com.discord.widgets.applicationdirectory.WidgetApplicationDirectory
import com.discord.widgets.applicationdirectory.WidgetApplicationDirectoryDetail
import com.discord.widgets.directories.WidgetDirectoriesSearch
import com.discord.widgets.discovery.WidgetGuildDiscovery
import com.discord.widgets.friends.WidgetFriendsAdd
import com.discord.widgets.friends.WidgetFriendsAddById
import com.discord.widgets.friends.WidgetFriendsList
import com.discord.widgets.home.WidgetHome
import com.discord.widgets.settings.WidgetSettings
import com.discord.widgets.settings.account.WidgetSettingsBlockedUsers
import com.discord.widgets.status.WidgetGlobalStatusIndicatorState
import com.discord.widgets.user.WidgetUserMentions
import com.discord.widgets.user.WidgetUserSetCustomStatus
import com.discord.widgets.user.WidgetUserStatusSheet
import com.discord.widgets.user.search.WidgetGlobalSearchDialog
import com.discord.widgets.user.usersheet.WidgetUserSheet
import dev.mantikafasi.manticord.plugins.api.PluginRegistration

/**
 * The signed-in shell: one fragment per tab, all kept alive, plus the bottom navigation bar.
 *
 * Tabs are shown and hidden rather than replaced, because the home surface owns the guild list, the
 * channel list and the chat, and re-creating it on every tab switch would lose all three scroll
 * positions. That is also why [OnTabSelectedListener] exists — a hidden-then-shown fragment gets no
 * lifecycle callback of its own.
 *
 * Search is deliberately not a fragment destination: tapping the search tab — or long-pressing the
 * mentions tab — opens [WidgetGlobalSearchDialog] over whichever tab is showing, which is what the
 * reference does. `R.id.widget_tabs_host_search` exists in the recovered layout but the reference
 * never populates it.
 */
class WidgetTabsHost : AppFragment(R.layout.widget_tabs_host) {

    private val viewModel: TabsHostViewModel by appViewModels { TabsHostViewModel() }

    private val globalStatusIndicatorStateObserver = WidgetGlobalStatusIndicatorState.Provider.get()
    private val tabToTabSelectionListenerMap = mutableMapOf<NavigationTab, OnTabSelectedListener>()
    private val requestedTabFragments = mutableSetOf<NavigationTab>()

    private var _binding: WidgetTabsHostBinding? = null
    private val binding get() = requireNotNull(_binding)
    private val container get() = binding.widgetTabsHostContainer
    private val navHost get() = binding.widgetTabsHostNavHost
    private val nonFullscreenNavHost get() = binding.widgetTabsHostNonFullscreenNavHost
    private val docked by lazy { OverlappingPanelsLayout.isDocked(resources) }
    private val homeContainer get() = binding.widgetTabsHostHome
    private val bottomNavigation get() = binding.widgetTabsHostBottomNavigationView

    private var bottomNavAnimator: ValueAnimator? = null
    private var previousShowBottomNav: Boolean? = null
    private var previousBottomNavHeight = 0
    private var systemTopInset = 0
    private var globalStatusVisible = false
    private var viewState: TabsHostViewModel.ViewState? = null
    private var pluginBottomTabsRegistration: PluginRegistration? = null

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetTabsHostBinding.bind(view)
        // `widget_tabs_host_search` is a full-bleed container that the reference never fills —
        // search is a dialog, not a tab — so it is hidden once and left alone. Were it left visible
        // it would sit empty on top of whichever tab is actually selected.
        binding.widgetTabsHostSearch.visibility = View.GONE
        bottomNavigation.addHeightChangedListener(BottomNavViewObserver.INSTANCE)
        // Docked, the channel list stays on screen with a user panel (HomeUserPanel) in place of
        // the bar, and the other tabs open beside it, like the desktop client.
        if (docked) {
            bottomNavigation.visibility = View.GONE
            val panelWidth = resources.getDimensionPixelSize(R.dimen.nav_panel_width)
            nonFullscreenNavHost.updateLayoutParams<ViewGroup.MarginLayoutParams> { marginStart = panelWidth }
            // Home stays drawn underneath, so a theme's see-through surface needs the image, or opaque.
            nonFullscreenNavHost.background = ThemeWallpaper.backdrop(resources)
                ?: ColorDrawable(ColorCompat.getOpaqueSurfaceColor(requireContext(), R.attr.colorBackgroundTertiary))
            val besideListWidthDp = resources.configuration.screenWidthDp - (panelWidth / resources.displayMetrics.density).toInt()
            OverlappingPanelsLayout.applyDockedContentWidth(binding.widgetTabsHostMentions, besideListWidthDp)
            OverlappingPanelsLayout.applyDockedContentWidth(binding.widgetTabsHostUserSettings, besideListWidthDp)
        }
        pluginBottomTabsRegistration = PluginUiRegistry.addBottomTabListener {
            view.post { viewState?.let(::updateViews) }
        }
        setPanelWindowInsetsListeners()
        // Registered before any child fragment is committed so the tabs host keeps the first look at
        // every back press. WidgetHome consumes every press it is offered, so it has to sort after
        // us or a back press on another tab would drive the hidden home panels instead.
        setOnBackPressed(::handleBackPress)
        installCrossScreenNavigation()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState()
            .distinctUntilChanged()
            .bindToComponentLifecycle(this)
            .appSubscribe(WidgetTabsHost::class.java) { updateViews(it) }
        viewModel.observeEvents()
            .bindToComponentLifecycle(this)
            .appSubscribe(WidgetTabsHost::class.java) { handleEvent(it) }
        // Per resume, like everything bound to this screen's lifecycle: `ui(this)` ends at pause,
        // and a pause without a stop (a translucent screen on top, a system dialog) is followed by
        // a resume but no start, which left every later banner tap and link queued forever. The
        // subject replays the pending route, so one queued while paused runs here.
        StoreStream.getNavigation().observePendingIntent()
            .ui(this)
            .subscribe({ consumeOwnedRoute(it) }, { AppLog.e("WidgetTabsHost", "pending intent", it) })
        configureSystemStatusBar()
    }

    override fun onDestroyView() {
        bottomNavAnimator?.cancel()
        bottomNavAnimator = null
        pluginBottomTabsRegistration?.unregister()
        pluginBottomTabsRegistration = null
        clearCrossScreenNavigation()
        _binding = null
        super.onDestroyView()
    }

    /**
     * Lets a tab's root fragment be told when its tab is selected. Called from the child's
     * `onViewBound`, which runs after ours, so the currently selected tab is replayed immediately —
     * otherwise a listener registered after the first render would stay silent until the user
     * switched away and back.
     */
    fun registerTabSelectionListener(navigationTab: NavigationTab, listener: OnTabSelectedListener) {
        tabToTabSelectionListenerMap[navigationTab] = listener
        viewState?.selectedTab?.let(::navigateToTab)
    }

    private fun updateViews(viewState: TabsHostViewModel.ViewState) {
        this.viewState = viewState
        navigateToTab(viewState.selectedTab)
        bottomNavigation.updateView(
            viewState.selectedTab,
            viewModel::selectTab,
            viewState.showBottomNav,
            viewState.myUserId,
            viewState.visibleTabs,
            viewState.numHomeNotifications,
            viewState.numFriendsNotifications,
            ::onSearchClick,
            ::onSettingsLongPress,
            // Long-pressing mentions opens the quick switcher, same as tapping search.
            ::onSearchClick,
        )
        if (docked) return
        updateNavHostMargins(viewState)
        animateBottomNav(viewState)
    }

    /**
     * The bar is drawn over the content, so every tab but home needs a bottom margin the height of
     * the bar. Home does not: its chat surface is full bleed and the bar floats over the panels.
     */
    private fun updateNavHostMargins(viewState: TabsHostViewModel.ViewState) {
        val layoutParams = navHost.layoutParams as ViewGroup.MarginLayoutParams
        layoutParams.bottomMargin =
            if (viewState.selectedTab == NavigationTab.HOME) 0 else viewState.bottomNavHeight
        navHost.layoutParams = layoutParams
    }

    private fun animateBottomNav(viewState: TabsHostViewModel.ViewState) {
        val showBottomNav = viewState.showBottomNav
        val bottomNavHeight = viewState.bottomNavHeight
        if (showBottomNav != previousShowBottomNav || bottomNavHeight != previousBottomNavHeight) {
            bottomNavAnimator?.cancel()
            val fromTranslationY = bottomNavigation.translationY
            bottomNavAnimator = when {
                showBottomNav -> {
                    bottomNavigation.visibility = View.VISIBLE
                    slideBottomNav(fromTranslationY, 0f, UPWARD_ANIMATION_DURATION_MS)
                }
                // Before the bar has been measured there is no distance to slide, so it is hidden
                // outright rather than animated to an unknown offset.
                bottomNavHeight > 0 ->
                    slideBottomNav(fromTranslationY, bottomNavHeight.toFloat(), DOWNWARD_ANIMATION_DURATION_MS)
                else -> {
                    bottomNavigation.visibility = View.INVISIBLE
                    null
                }
            }
        }
        previousBottomNavHeight = bottomNavHeight
        previousShowBottomNav = showBottomNav
    }

    private fun slideBottomNav(from: Float, to: Float, durationMs: Long): ValueAnimator =
        ValueAnimator.ofFloat(from, to).apply {
            interpolator = FastOutSlowInInterpolator()
            duration = durationMs
            addUpdateListener { bottomNavigation.translationY = it.animatedValue as Float }
            start()
        }

    private fun navigateToTab(navigationTab: NavigationTab) {
        installTabFragment(navigationTab)
        tabContainers().forEach { (tab, view) ->
            view.visibility = if (navigationTab == tab || (docked && tab == NavigationTab.HOME)) View.VISIBLE else View.GONE
        }
        // Docked, home stays drawn behind this host, which therefore needs its own backdrop.
        if (docked) nonFullscreenNavHost.visibility = if (navigationTab == NavigationTab.HOME) View.GONE else View.VISIBLE
        tabToTabSelectionListenerMap[navigationTab]?.onTabSelected()
    }

    private fun tabContainers(): Map<NavigationTab, View> = mapOf(
        NavigationTab.HOME to binding.widgetTabsHostHome,
        NavigationTab.FRIENDS to binding.widgetTabsHostFriends,
        NavigationTab.MENTIONS to binding.widgetTabsHostMentions,
        NavigationTab.SETTINGS to binding.widgetTabsHostUserSettings,
    )

    private fun handleEvent(event: TabsHostViewModel.Event) = when (event) {
        TabsHostViewModel.Event.TrackFriendsListShown -> AnalyticsTracker.friendsListViewed()
        TabsHostViewModel.Event.DismissSearchDialog -> WidgetGlobalSearchDialog.dismiss(parentFragmentManager)
    }

    private fun onSearchClick() = WidgetGlobalSearchDialog.show(parentFragmentManager)

    private fun onSettingsLongPress() = WidgetUserStatusSheet.show(childFragmentManager)

    /**
     * The status bar matches the tertiary background that sits behind the tab content — except while
     * a call/stream indicator is showing, when the indicator paints its own colour all the way up
     * behind the status bar and must not be overwritten.
     */
    private fun configureSystemStatusBar() {
        val themedColor = ColorCompat.getThemedColor(this, R.attr.colorBackgroundTertiary)
        applyStatusBarChrome(themedColor, visible = globalStatusVisible, customBackground = false)
        globalStatusIndicatorStateObserver.observeState()
            .bindToComponentLifecycle(this)
            .appSubscribe(WidgetTabsHost::class.java) { state ->
                if (globalStatusVisible != state.isVisible) {
                    globalStatusVisible = state.isVisible
                    updateContentTopPadding()
                    ViewCompat.requestApplyInsets(container)
                }
                applyStatusBarChrome(themedColor, state.isVisible, state.isCustomBackground)
            }
    }

    private fun applyStatusBarChrome(themedColor: Int, visible: Boolean, customBackground: Boolean) {
        // Match the reference: make the status bar transparent while the banner is visible so the
        // banner paints behind it on Android <= 14 (where statusBarColor is opaque), and restore
        // the themed bar color once the banner hides.
        ColorCompat.setStatusBarColor(this, statusBarColorFor(visible, themedColor))
        activity?.window?.let { window ->
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars =
                useDarkStatusBarIcons(themedColor, customBackground)
        }
    }

    /**
     * The tab content draws under the system bars, so the insets are split by hand: horizontal
     * insets stay on the container, the vertical ones are forwarded to whichever child needs them,
     * and the bottom navigation bar takes the navigation-bar inset as padding.
     */
    private fun setPanelWindowInsetsListeners() {
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            systemTopInset = bars.top
            updateContentTopPadding()
            view.updatePadding(left = bars.left, right = bars.right)
            val forwarded = WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, bars.top, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bars.bottom))
                .build()
            container.children.forEach { ViewCompat.dispatchApplyWindowInsets(it, forwarded) }
            WindowInsetsCompat.CONSUMED
        }
        navHost.setForwardingWindowInsetsListener()
        // The host already reserved the top inset. Leave the bottom and IME for the chat panels.
        ViewCompat.setOnApplyWindowInsetsListener(homeContainer) { _, insets ->
            val forwarded = WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.NONE)
                .build()
            homeContainer.children.forEach { ViewCompat.dispatchApplyWindowInsets(it, forwarded) }
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.setOnApplyWindowInsetsListener(nonFullscreenNavHost) { view, insets ->
            // Docked tabs have no bottom navigation view to reserve this space.
            if (docked) view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.setOnApplyWindowInsetsListener(bottomNavigation) { view, insets ->
            view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            WindowInsetsCompat.CONSUMED
        }
        container.requestApplyInsets()
    }

    private fun updateContentTopPadding() {
        val top = if (globalStatusVisible) 0 else systemTopInset
        homeContainer.updatePadding(top = top)
        nonFullscreenNavHost.updatePadding(top = top)
    }

    private fun installTabFragment(tab: NavigationTab) {
        val containerId = TAB_CONTAINER_IDS[tab] ?: return
        if (childFragmentManager.findFragmentById(containerId) != null || childFragmentManager.isStateSaved) return
        if (!requestedTabFragments.add(tab)) return
        val fragment = when (tab) {
            NavigationTab.HOME -> homeFragmentFactory?.invoke() ?: WidgetHome()
            NavigationTab.FRIENDS -> WidgetFriendsList()
            NavigationTab.MENTIONS -> WidgetUserMentions()
            NavigationTab.SETTINGS -> WidgetSettings()
            else -> return
        }
        childFragmentManager.commit {
            replace(containerId, fragment, tab.name)
        }
    }

    /**
     * Cross-screen navigation callbacks.
     *
     * These have no reference analogue: the reference launches each of these screens as its own
     * activity through its screen router. Until every screen is routable that way, the tabs host —
     * the one fragment that outlives all of them — owns the wiring.
     */
    private fun installCrossScreenNavigation() {
        // `WidgetFriendsList` owns its own navigation now: `FriendsListViewModel` drives it, the
        // toolbar's add-friend item goes through `WidgetFriendsAdd.show` (which also emits the
        // "Add Friend Modal" analytics event), and rows open `WidgetUserSheet` directly.
        WidgetUserStatusSheet.onCustomStatus = {
            withActiveChildManager { manager ->
                manager.commit {
                    replace(activeTabContainerId(), WidgetUserSetCustomStatus())
                    addToBackStack("custom_status")
                }
            }
        }
        WidgetSettings.onSetStatus = {
            withActiveChildManager(WidgetUserStatusSheet::show)
        }
        WidgetSettings.onLogout = { StoreStream.getAuthentication().logout() }
        WidgetSettingsBlockedUsers.onProfile = { user ->
            withActiveChildManager { WidgetUserSheet.show(user.id, it) }
        }
    }

    private fun handleBackPress(): Boolean {
        if (childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStack()
            return true
        }
        return viewModel.handleBackPress()
    }

    private inline fun withActiveChildManager(action: (FragmentManager) -> Unit) {
        if (!isAdded || view == null || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val manager = childFragmentManager
        if (!manager.isStateSaved) action(manager)
    }

    private fun clearCrossScreenNavigation() {
        WidgetUserStatusSheet.onCustomStatus = null
        WidgetSettings.onSetStatus = null
        WidgetSettings.onLogout = null
        WidgetSettingsBlockedUsers.onProfile = {}
    }

    private fun activeTabContainerId(): Int =
        TAB_CONTAINER_IDS[StoreStream.getTabsNavigation().getSelectedTab()] ?: R.id.widget_tabs_host_home

    /** Deep links whose destination is a tab, a profile, or a dialog this host owns. */
    private fun consumeOwnedRoute(contract: AppIntentContract) {
        val route = ((contract as? AppIntentContract.Link)?.result as? LinkParseResult.Internal)?.route ?: return
        when (route) {
            is DeepLinkRoute.User -> WidgetUserSheet.show(route.userId, childFragmentManager)
            // A `/query/` App Action names a destination rather than identifying one; the quick
            // switcher is what resolves a name, so the link opens it pre-filled.
            is DeepLinkRoute.Query ->
                if (!WidgetGlobalSearchDialog.showForQuery(childFragmentManager, route)) return
            is DeepLinkRoute.ApplicationDirectory -> route.applicationId?.let {
                WidgetApplicationDirectoryDetail.launch(requireContext(), it)
            } ?: WidgetApplicationDirectory.launch(requireContext())
            // `/discovery` opens directory search against the Discord-owned HQ directory channel.
            is DeepLinkRoute.Discovery -> WidgetGuildDiscovery.launch(requireContext())
            // A `/ra/<fingerprint>` link is a login waiting on another device; it opens the
            // remote-auth confirmation screen. Without a fingerprint there is nothing to confirm,
            // so the scanner opens instead and says to rescan the code.
            is DeepLinkRoute.RemoteAuth -> route.fingerprint
                ?.let { WidgetRemoteAuth.launch(requireContext(), it) }
                ?: WidgetQRScanner.launch(requireContext(), showHelpChip = true)
            // `/oauth2/authorize` and `/connect/authorize` open the app-authorization screen.
            is DeepLinkRoute.Authorization -> WidgetOauth2Authorize.installApplicationId(route.parameters)
                ?.let { ApplicationInstallCoordinator.install(requireContext(), childFragmentManager, it) }
                ?: WidgetOauth2Authorize.launch(
                    requireContext(),
                    WidgetOauth2Authorize.authorizeUri(route.parameters),
                )
            is DeepLinkRoute.OAuthCallback ->
                StoreStream.getTabsNavigation().selectHomeTab(StoreNavigation.PanelAction.CLOSE, true)
            DeepLinkRoute.Home ->
                StoreStream.getTabsNavigation().selectHomeTab(StoreNavigation.PanelAction.CLOSE, true)
            DeepLinkRoute.Friends -> StoreStream.getTabsNavigation().selectTab(NavigationTab.FRIENDS, true)
            // Handled here rather than at intent time: a cold start routes the intent before the
            // stores have restored, and the restored selection would overwrite it. Deferring until
            // the store graph is initialized keeps [ChannelSelector]'s recorded selection after
            // `StoreChannelsSelected.restore()` has reloaded the persisted selections.
            is DeepLinkRoute.Channel -> {
                StoreStream.getChannelsSelected().observeInitializedForAuthedUser()
                    .filter { it }
                    .take(1)
                    .ui(this)
                    .appSubscribe(WidgetTabsHost::class.java) {
                        StoreStream.getTabsNavigation()
                            .selectHomeTab(StoreNavigation.PanelAction.CLOSE, true)
                        // A link to a message is for reading it: selecting a stage would join it.
                        val stage = StoreStream.getChannels().getChannel(route.channelId)
                            ?.takeIf { route.messageId != null && it.isStageVoiceChannel() }
                        if (stage != null) {
                            ChannelSelector.getInstance().openVocalChannelChat(stage)
                        } else {
                            ChannelSelector.getInstance().selectChannel(route.guildId ?: 0L, route.channelId)
                        }
                        route.messageId?.let { StoreStream.getMessagesLoader().jumpToMessage(route.channelId, it) }
                    }
            }
            is DeepLinkRoute.Settings -> StoreStream.getTabsNavigation().selectTab(NavigationTab.SETTINGS, true)
            is DeepLinkRoute.Invite -> WidgetGuildInvite.launch(
                requireContext(),
                StoreInviteSettings.InviteCode(
                    route.code,
                    route.source ?: "Deeplink",
                    route.eventId,
                    route.targetChannelId,
                    route.targetMessageId,
                ),
            )
            else -> return
        }
        StoreStream.getNavigation().consumePendingIntent(contract)
    }

    companion object {
        private const val UPWARD_ANIMATION_DURATION_MS = 250L
        private const val DOWNWARD_ANIMATION_DURATION_MS = 200L

        private val TAB_CONTAINER_IDS = mapOf(
            NavigationTab.HOME to R.id.widget_tabs_host_home,
            NavigationTab.FRIENDS to R.id.widget_tabs_host_friends,
            NavigationTab.MENTIONS to R.id.widget_tabs_host_mentions,
            NavigationTab.SETTINGS to R.id.widget_tabs_host_user_settings,
        )

        /** Test seam: lets an instrumentation test host a stand-in for the home surface. */
        internal var homeFragmentFactory: (() -> Fragment)? = null

        internal fun statusBarColorFor(bannerVisible: Boolean, themedColor: Int): Int =
            if (bannerVisible) Color.TRANSPARENT else themedColor

        internal fun useDarkStatusBarIcons(themedColor: Int, customBackground: Boolean): Boolean =
            !customBackground && !ColorCompat.isColorDark(themedColor)
    }
}
