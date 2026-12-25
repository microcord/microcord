package com.discord.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.discord.R
import com.discord.stores.AuthNavigationState
import com.discord.stores.MainRoute
import com.discord.stores.StoreStream
import com.discord.utilities.intent.AppIntentContract
import com.discord.utilities.intent.DeepLinkRoute
import com.discord.utilities.intent.LinkParseResult
import com.discord.widgets.auth.WidgetAuthLogin
import com.discord.widgets.tabs.WidgetTabsHost
import com.discord.widgets.home.HomePanelsLayout
import com.discord.widgets.home.WidgetHome
import com.discord.widgets.channels.list.WidgetChannelsList
import com.discord.widgets.channels.memberlist.WidgetChannelMembersList
import com.discord.widgets.guilds.list.WidgetGuildsList
import com.discord.widgets.settings.WidgetSettings
import com.discord.widgets.share.WidgetIncomingShare
import com.discord.widgets.status.WidgetGlobalStatusIndicator
import com.discord.widgets.status.WidgetGlobalStatusIndicatorState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainHostNavigationTest {
    @After
    fun cleanUp() {
        AppActivity.routeFragmentFactory = null
        AppActivity.authSubmitter = null
        WidgetTabsHost.homeFragmentFactory = null
        StoreStream.getNavigation().updateAuthState(AuthNavigationState(false, false))
        StoreStream.getNavigation().getPendingIntent()?.let(StoreStream.getNavigation()::consumePendingIntent)
    }

    @Test
    fun deepLinkWaitsBehindAuthAndMalformedIntentIsIgnored() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val navigation = StoreStream.getNavigation()
        AppActivity.routeFragmentFactory = { TestRouteFragment.newInstance(it.toString()) }
        navigation.updateAuthState(AuthNavigationState(true, false))
        val activity = instrumentation.startActivitySync(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://discord.com/channels/10/20"), instrumentation.targetContext, AppActivity.Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main

        assertRoute(activity, MainRoute.LoggedOut.toString())
        assertEquals(
            AppIntentContract.Link(LinkParseResult.Internal(DeepLinkRoute.Channel(10, 20, null))),
            navigation.getPendingIntent(),
        )
        instrumentation.targetContext.startActivity(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("file:///tmp/token"), instrumentation.targetContext, AppActivity.Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        instrumentation.waitForIdleSync()
        assertTrue(navigation.getPendingIntent() is AppIntentContract.Link)
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun manifestRoutesLinksAndAppActionsToTheirSafeEntryPoints() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val packageManager = context.packageManager

        assertEquals(
            AppActivity.Main::class.java.name,
            packageManager.resolveActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://discord.com/channels/10/20")).setPackage(context.packageName),
                0,
            )?.activityInfo?.name,
        )
        assertEquals(
            AppActionActivity::class.java.name,
            packageManager.resolveActivity(Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName), 0)
                ?.activityInfo?.name,
        )
        assertNull(
            packageManager.resolveActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://discord.com/channels/10/20")).setPackage(context.packageName),
                0,
            ),
        )

        val share = instrumentation.startActivitySync(
            Intent(Intent.ACTION_SEND)
                .setClass(context, AppActionActivity::class.java)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "shared")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActionActivity
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { share.supportFragmentManager.executePendingTransactions() }
        assertTrue(share.supportFragmentManager.findFragmentById(android.R.id.content) is WidgetIncomingShare)
        instrumentation.runOnMainSync(share::finish)
    }

    @Test
    fun fakeAuthStateRoutesLoggedOut() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val navigation = StoreStream.getNavigation()
        AppActivity.routeFragmentFactory = { TestRouteFragment.newInstance(it.toString()) }
        navigation.updateAuthState(AuthNavigationState(true, false))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, AppActivity.Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main

        assertRoute(activity, MainRoute.LoggedOut.toString())
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun directAuthLoginBindsPhoneInputLifecycleObserver() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            AppScreenRouter.createScreenIntent(instrumentation.targetContext, WidgetAuthLogin::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity

        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { activity.supportFragmentManager.executePendingTransactions() }
        assertTrue(activity.supportFragmentManager.findFragmentById(R.id.app_root) is WidgetAuthLogin)
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun screenRouterRejectsNonFragmentClasses() {
        val intent = Intent().putExtra(AppScreenRouter.EXTRA_SCREEN, String::class.java)

        assertNull(AppScreenRouter.screenOf(intent))
    }

    @Test
    fun loggedInRouteCreatesTabsAndHomeHost() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        WidgetTabsHost.homeFragmentFactory = ::WidgetHome
        StoreStream.getNavigation().updateAuthState(AuthNavigationState(true, true))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, AppActivity.Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main

        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { activity.supportFragmentManager.executePendingTransactions() }
        val tabs = activity.supportFragmentManager.findFragmentById(R.id.app_root) as WidgetTabsHost
        assertTrue(
            tabs.childFragmentManager.findFragmentById(R.id.widget_tabs_host_global_status_indicator) is
                WidgetGlobalStatusIndicator,
        )
        val home = tabs.childFragmentManager.findFragmentByTag("HOME") as WidgetHome
        assertTrue(home.childFragmentManager.findFragmentById(R.id.widget_guilds) is WidgetGuildsList)
        assertTrue(home.childFragmentManager.findFragmentById(R.id.widget_channels) is WidgetChannelsList)
        assertTrue(home.childFragmentManager.findFragmentById(R.id.widget_connected_list) is WidgetChannelMembersList)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.overlapping_panels).visibility)
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun bannerTakesOnlyTheTopInsetAndHomeKeepsTheNavigationInset() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        WidgetTabsHost.homeFragmentFactory = ::TestHomeFragment
        StoreStream.getNavigation().updateAuthState(AuthNavigationState(true, true))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, AppActivity.Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            activity.supportFragmentManager.executePendingTransactions()
            val state = WidgetGlobalStatusIndicatorState.Provider.get()
            val container = activity.findViewById<View>(R.id.widget_tabs_host_container)
            val home = activity.findViewById<View>(R.id.widget_tabs_host_home)
            val panels = activity.findViewById<View>(R.id.overlapping_panels)
            val banner = activity.findViewById<View>(R.id.indicator)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 126, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 63))
                .setInsets(WindowInsetsCompat.Type.systemGestures(), Insets.of(12, 0, 12, 63))
                .build()
            val received = mutableListOf<Insets>()
            ViewCompat.setOnApplyWindowInsetsListener(panels) { _, forwarded ->
                received += forwarded.getInsets(WindowInsetsCompat.Type.systemBars())
                WindowInsetsCompat.CONSUMED
            }
            try {
                for (visible in listOf(false, true, false)) {
                    state.updateState(isVisible = visible, isCustomBackground = visible, isViewingCall = false)
                    received.clear()
                    ViewCompat.dispatchApplyWindowInsets(container, insets)
                    assertEquals(if (visible) 0 else 126, home.paddingTop)
                    assertEquals(listOf(Insets.of(0, 0, 0, 63)), received)
                    assertEquals(if (visible) View.VISIBLE else View.GONE, banner.visibility)
                    if (visible) assertTrue(banner.paddingTop >= 126)
                }
            } finally {
                state.updateState(isVisible = false, isCustomBackground = false, isViewingCall = false)
                activity.finish()
            }
        }
    }

    @Test
    fun loggedInHostRestoresAfterActivityRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        WidgetTabsHost.homeFragmentFactory = ::TestHomeFragment
        StoreStream.getNavigation().updateAuthState(AuthNavigationState(true, true))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, AppActivity.Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main

        val monitor = instrumentation.addMonitor(AppActivity.Main::class.java.name, null, false)
        instrumentation.runOnMainSync(activity::recreate)
        val recreated = instrumentation.waitForMonitorWithTimeout(monitor, 5_000) as AppActivity.Main
        instrumentation.removeMonitor(monitor)
        var restored = false
        for (attempt in 0 until 100) {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                recreated.supportFragmentManager.executePendingTransactions()
                restored = recreated.supportFragmentManager.findFragmentById(R.id.app_root) is WidgetTabsHost
            }
            if (restored) break
            Thread.sleep(20)
        }
        assertTrue(restored)
        assertEquals(View.VISIBLE, recreated.findViewById<View>(R.id.overlapping_panels).visibility)
        instrumentation.runOnMainSync(recreated::finish)
    }

    @Test
    fun detachedTabsHostClearsCrossScreenCallbacks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        WidgetTabsHost.homeFragmentFactory = ::TestHomeFragment
        StoreStream.getNavigation().updateAuthState(AuthNavigationState(true, true))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, AppActivity.Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AppActivity.Main

        instrumentation.runOnMainSync {
            activity.supportFragmentManager.executePendingTransactions()
            activity.supportFragmentManager.beginTransaction()
                .replace(R.id.app_root, TestRouteFragment.newInstance("replacement"))
                .commitNowAllowingStateLoss()
        }

        assertNull(WidgetSettings.onSetStatus)
        instrumentation.runOnMainSync(activity::finish)
    }

    private fun assertRoute(activity: AppActivity, expected: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        repeat(100) {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { activity.supportFragmentManager.executePendingTransactions() }
            if (activity.findViewById<TextView>(android.R.id.text1)?.text?.toString() == expected) return
            Thread.sleep(20)
        }
        assertEquals(expected, activity.findViewById<TextView>(android.R.id.text1)?.text?.toString())
    }

    class TestRouteFragment : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            TextView(requireContext()).apply {
                id = android.R.id.text1
                text = requireArguments().getString(ARG_ROUTE)
            }

        companion object {
            private const val ARG_ROUTE = "route"
            fun newInstance(route: String) = TestRouteFragment().apply {
                arguments = Bundle().apply { putString(ARG_ROUTE, route) }
            }
        }
    }

    class TestHomeFragment : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            HomePanelsLayout(requireContext()).apply {
                id = R.id.overlapping_panels
                repeat(3) { addView(FrameLayout(context), FrameLayout.LayoutParams(-1, -1)) }
            }
    }
}
