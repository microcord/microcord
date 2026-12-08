package com.discord.widgets.servers.community

import android.view.View
import com.discord.R
import com.discord.app.AppFragment
import com.discord.databinding.WidgetServerSettingsEnableCommunityBinding
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.rx.ui

/**
 * The Community introduction, the first page of the setup steps.
 *
 * Manticord: unless the legacy UI flag is on, Get Started is disabled for anyone but an
 * administrator, as in React Native's `GuildSettingsModalCommunityIntro`; the page is otherwise the
 * same header, explanation and three feature cards.
 */
class WidgetServerSettingsEnableCommunity : AppFragment(R.layout.widget_server_settings_enable_community) {

    private val viewModel: WidgetServerSettingsEnableCommunityViewModel by enableCommunityViewModel()

    private var _binding: WidgetServerSettingsEnableCommunityBinding? = null
    private val binding get() = requireNotNull(_binding)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsEnableCommunityBinding.bind(view)
        binding.communitySettingGetStarted.setOnClickListener {
            viewModel.updateCurrentPage(COMMUNITY_SETUP_FIRST_STEP)
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        if (FeatureFlags.legacyUiEnabled()) return
        viewModel.observeViewState().ui(this).subscribe { state ->
            if (state is WidgetServerSettingsEnableCommunityViewModel.ViewState.Loaded) {
                binding.communitySettingGetStarted.isEnabled = state.isAdmin
            }
        }
    }
}
