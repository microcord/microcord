package com.discord.widgets.chat.input.gifpicker

import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.discord.R
import com.discord.app.AppFragment
import com.discord.app.appViewModels
import com.discord.databinding.WidgetGifPickerBinding
import com.discord.utilities.rx.ui

/**
 * The GIF picker's landing page: up to two columns of category tiles.
 *
 * Tapping a tile does not navigate from here — the host tray owns the detail page, so the fragment
 * only reports the selection upwards through [setOnSelectGifCategory].
 */
class WidgetGifPicker : AppFragment(R.layout.widget_gif_picker) {

    private val viewModel: GifPickerViewModel by appViewModels { GifPickerViewModel() }

    private var _binding: WidgetGifPickerBinding? = null
    private val binding get() = requireNotNull(_binding)
    private lateinit var categoryAdapter: GifCategoryAdapter

    private var onSelectGifCategory: ((GifCategoryItem) -> Unit)? = null

    fun setOnSelectGifCategory(onGifCategorySelected: (GifCategoryItem) -> Unit) {
        onSelectGifCategory = onGifCategorySelected
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetGifPickerBinding.bind(view)
        setUpCategoryRecycler()
        setWindowInsetsListeners()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState()
            .ui(this)
            .subscribe({ handleViewState(it) }, { /* keep whatever is already on screen */ })
    }

    private fun handleViewState(viewState: GifPickerViewModel.ViewState) {
        binding.gifPickerCategoryRecycler.visibility = if (viewState.isLoaded) View.VISIBLE else View.GONE
        binding.gifPickerLoadingView.visibility = if (viewState.isLoaded) View.GONE else View.VISIBLE
        categoryAdapter.setItems(viewState.gifCategoryItems)
    }

    private fun setUpCategoryRecycler() {
        binding.gifPickerCategoryRecycler.layoutManager = GridLayoutManager(context, CATEGORY_COLUMNS_COUNT)
        // Tiles are fixed-size and never reorder, so the default change animation only costs frames.
        binding.gifPickerCategoryRecycler.itemAnimator = null
        // Reads the field per click rather than capturing it, so a host that installs its callback
        // after the view is bound still receives selections.
        categoryAdapter = GifCategoryAdapter(
            appComponent = this,
            onSelectGifCategory = { item -> onSelectGifCategory?.invoke(item) },
        )
        binding.gifPickerCategoryRecycler.adapter = categoryAdapter
    }

    /**
     * The grid and the loading grid are siblings in a `FrameLayout`, so neither is reached by the
     * insets dispatched to the frame; the frame forwards them explicitly.
     */
    private fun setWindowInsetsListeners() {
        listOf<View>(binding.gifPickerCategoryRecycler, binding.gifPickerLoadingView).forEach { target ->
            ViewCompat.setOnApplyWindowInsetsListener(target) { view, insets ->
                view.setPadding(
                    view.paddingLeft,
                    view.paddingTop,
                    view.paddingRight,
                    insets.systemWindowInsetBottom,
                )
                insets.consumeSystemWindowInsets()
            }
        }
        val container = requireView()
        ViewCompat.setOnApplyWindowInsetsListener(container) { _, insets ->
            ViewCompat.dispatchApplyWindowInsets(binding.gifPickerCategoryRecycler, insets)
            ViewCompat.dispatchApplyWindowInsets(binding.gifPickerLoadingView, insets)
            insets.consumeSystemWindowInsets()
        }
    }

    fun scrollToTop() {
        _binding?.gifPickerCategoryRecycler?.scrollToPosition(0)
    }


    private companion object {
        const val CATEGORY_COLUMNS_COUNT = 2
    }
}
