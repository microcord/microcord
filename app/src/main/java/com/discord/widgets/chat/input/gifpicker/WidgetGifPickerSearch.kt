package com.discord.widgets.chat.input.gifpicker

import android.view.View
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.discord.R
import com.discord.app.AppFragment
import com.discord.app.appViewModels
import com.discord.databinding.WidgetGifPickerSearchBinding
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.feature.GifProvider
import com.discord.utilities.feature.GifProviderSettings
import com.discord.utilities.rx.ui
import com.discord.widgets.chat.input.gifpicker.GifAdapterItem.GifItem
import com.google.android.material.tabs.TabLayout

/**
 * Tenor search: a search field over a staggered result grid.
 *
 * The grid and the shimmer are the two children of a view flipper, so a query in flight replaces
 * the previous results rather than leaving stale GIFs under a spinner. Tapping a suggested term
 * writes it back into the search field, which re-enters the same pipeline as typing.
 */
class WidgetGifPickerSearch : AppFragment(R.layout.widget_gif_picker_search) {

    private val gifPickerViewModel: GifSearchViewModel by appViewModels { GifSearchViewModel() }

    private var _binding: WidgetGifPickerSearchBinding? = null
    private val binding get() = requireNotNull(_binding)
    private lateinit var gifAdapter: GifAdapter

    private var onGifSelected: (() -> Unit)? = null

    fun setOnGifSelected(onSelected: () -> Unit) {
        onGifSelected = onSelected
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetGifPickerSearchBinding.bind(view)

        setUpGifRecycler()
        setUpSearchBar()
        setUpProviderTabs(binding.gifProviderTabs)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        binding.searchInput.getEditText().requestFocus()
        gifPickerViewModel.observeViewState()
            .distinctUntilChanged()
            .ui(this)
            .subscribe({ handleViewState(it) }, { /* leave the last rendered results in place */ })
    }

    private fun handleViewState(viewState: GifSearchViewModel.ViewState) = when (viewState) {
        is GifSearchViewModel.ViewState.Loaded -> {
            gifAdapter.setItems(viewState.adapterItems)
            binding.gifSearchViewFlipper.displayedChild = FLIPPER_LOADED
        }

        GifSearchViewModel.ViewState.LoadingSearchResults -> {
            gifAdapter.clearItems()
            binding.gifSearchViewFlipper.displayedChild = FLIPPER_LOADING
        }
    }

    private fun setUpGifRecycler() {
        binding.gifSearchGifRecycler.layoutManager =
            StaggeredGridLayoutManager(1, StaggeredGridLayoutManager.VERTICAL)
        binding.gifSearchGifRecycler.itemAnimator = null
        gifAdapter = GifAdapter(
            appComponent = this,
            onSelectGif = ::selectGif,
            onToggleFavorite = gifPickerViewModel::toggleFavorite,
            onPreviewGif = { GifPreviewDialog.show(childFragmentManager, it.gif)::dismissAllowingStateLoss },
            onSelectSuggestedTerm = { term -> binding.searchInput.setText(term) },
        )
        binding.gifSearchGifRecycler.adapter = gifAdapter
    }

    private fun selectGif(gifItem: GifItem) {
        gifPickerViewModel.selectGif(gifItem)
        onGifSelected?.invoke()
    }

    private fun setUpSearchBar() {
        binding.searchInput.bindTextWatcher(this) { searchQuery -> gifPickerViewModel.setSearchText(searchQuery) }
    }

    private fun setUpProviderTabs(tabs: TabLayout) {
        if (!FeatureFlags.moreGifProvidersEnabled()) return
        tabs.visibility = View.VISIBLE
        val selected = GifProviderSettings.get()
        GifProvider.entries.forEach { provider ->
            tabs.addTab(
                tabs.newTab().setText(provider.displayName),
                provider == selected,
            )
        }
        binding.searchInput.setHint(getString(R.string.search_gif_provider, selected.displayName))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val provider = GifProvider.entries[tab.position]
                binding.searchInput.setHint(getString(R.string.search_gif_provider, provider.displayName))
                gifPickerViewModel.setProvider(provider)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    fun clearSearchBar() = gifPickerViewModel.setSearchText("")


    private companion object {
        const val FLIPPER_LOADED = 0
        const val FLIPPER_LOADING = 1
    }
}
