package com.discord.widgets.chat.input.gifpicker

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.discord.R
import com.discord.app.AppFragment
import com.discord.app.appActivityViewModels
import com.discord.app.appViewModels
import com.discord.databinding.WidgetGifCategoryBinding
import com.discord.utilities.rx.ui
import com.discord.views.SearchInputView
import com.discord.widgets.chat.input.expression.ExpressionTrayViewModel
import com.discord.widgets.chat.input.gifpicker.GifAdapterItem.GifItem

/**
 * The detail page behind one category tile: a staggered grid of that category's GIFs.
 *
 * Back — either the system gesture or the title row's chevron — is routed to the shared
 * [ExpressionTrayViewModel] rather than popping a fragment, because the tray owns which page is
 * showing and the detail page is one of its states, not a back-stack entry.
 */
class WidgetGifCategory : AppFragment(R.layout.widget_gif_category) {

    private val expressionTrayViewModel: ExpressionTrayViewModel by appActivityViewModels {
        ExpressionTrayViewModel()
    }

    private val gifCategoryViewModel: GifCategoryViewModel by appViewModels {
        GifCategoryViewModel(gifCategory)
    }

    private var _binding: WidgetGifCategoryBinding? = null
    private val binding get() = requireNotNull(_binding)
    private lateinit var gifAdapter: GifAdapter

    private var onGifSelected: (() -> Unit)? = null

    private val gifCategory: GifCategoryItem
        get() = requireArguments().getSerializable(ARG_GIF_CATEGORY_ITEM) as GifCategoryItem

    fun setOnGifSelected(onSelected: () -> Unit) {
        onGifSelected = onSelected
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetGifCategoryBinding.bind(view)

        setUpTitle()
        setUpBackBehavior()
        setUpGifRecycler()
        setUpFavoritesSearch(binding.gifCategorySearch)
        setWindowInsetsListeners()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        gifCategoryViewModel.observeViewState()
            .ui(this)
            .subscribe({ handleViewState(it) }, { /* keep the loading grid on screen */ })
    }

    private fun handleViewState(viewState: GifCategoryViewModel.ViewState) {
        binding.gifCategoryGifRecycler.visibility = View.VISIBLE
        binding.gifCategoryLoadingView.visibility = View.GONE
        gifAdapter.setItems(viewState.gifItems)
    }

    private fun setUpTitle() {
        binding.gifCategoryTitle.text = when (val category = gifCategory) {
            is GifCategoryItem.Standard -> category.gifCategory.categoryName
            is GifCategoryItem.Favorite -> getString(R.string.category_favorite)
            is GifCategoryItem.Frequent -> getString(R.string.frequently_used)
            is GifCategoryItem.Trending -> getString(R.string.gif_picker_result_type_trending_gifs)
        }
    }

    /** Favorites can run to hundreds, so that page alone gets a filter over its own list. */
    private fun setUpFavoritesSearch(search: SearchInputView) {
        if (gifCategory !is GifCategoryItem.Favorite) return
        search.visibility = View.VISIBLE
        search.bindTextWatcher(this) { gifCategoryViewModel.setFilter(it) }
    }

    private fun setUpBackBehavior() {
        setOnBackPressed(handler = {
            handleBack()
            true
        }, priority = 0)
        binding.gifCategoryTitle.setOnClickListener { handleBack() }
    }

    private fun handleBack() = expressionTrayViewModel.clickBack()

    private fun setUpGifRecycler() {
        binding.gifCategoryGifRecycler.layoutManager =
            StaggeredGridLayoutManager(1, StaggeredGridLayoutManager.VERTICAL)
        binding.gifCategoryGifRecycler.itemAnimator = null
        gifAdapter = GifAdapter(
            appComponent = this,
            onSelectGif = ::selectGif,
            onToggleFavorite = gifCategoryViewModel::toggleFavorite,
            onPreviewGif = { GifPreviewDialog.show(childFragmentManager, it.gif)::dismissAllowingStateLoss },
        )
        binding.gifCategoryGifRecycler.adapter = gifAdapter
    }

    private fun selectGif(gifItem: GifItem) {
        gifCategoryViewModel.selectGif(gifItem)
        onGifSelected?.invoke()
    }

    private fun setWindowInsetsListeners() {
        val recycler = binding.gifCategoryGifRecycler
        ViewCompat.setOnApplyWindowInsetsListener(recycler) { view, insets ->
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, insets.systemWindowInsetBottom)
            insets.consumeSystemWindowInsets()
        }
        ViewCompat.setOnApplyWindowInsetsListener(requireView()) { _, insets ->
            ViewCompat.dispatchApplyWindowInsets(recycler, insets)
            insets.consumeSystemWindowInsets()
        }
    }


    companion object {
        const val ARG_GIF_CATEGORY_ITEM = "GIF_CATEGORY_ITEM"

        fun newInstance(gifCategoryItem: GifCategoryItem): WidgetGifCategory =
            WidgetGifCategory().apply {
                arguments = Bundle().apply { putSerializable(ARG_GIF_CATEGORY_ITEM, gifCategoryItem) }
            }
    }
}
