package com.discord.widgets.chat.input.gifpicker

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.app.AppComponent
import com.discord.utilities.recycler.DiffCreator
import com.discord.widgets.chat.input.gifpicker.GifAdapterItem.GifItem

/**
 * The staggered GIF grid, shared by the category screen and the search screen.
 */
class GifAdapter(
    appComponent: AppComponent,
    private val onSelectGif: ((GifItem) -> Unit)? = null,
    private val onToggleFavorite: ((GifItem) -> Unit)? = null,
    /** Opens a peek at the held GIF and answers how to close it. */
    private val onPreviewGif: ((GifItem) -> () -> Unit)? = null,
    private val onSelectSuggestedTerm: ((String) -> Unit)? = null,
    private val diffCreator: DiffCreator<List<GifAdapterItem>, GifViewHolder> = DiffCreator(appComponent),
) : RecyclerView.Adapter<GifViewHolder>() {

    private var items: List<GifAdapterItem> = emptyList()

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = items[position].type.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GifViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (GifAdapterItem.ViewType.fromInt(viewType)) {
            GifAdapterItem.ViewType.VIEW_TYPE_GIF_ITEM ->
                GifViewHolder.Gif(inflater.inflate(R.layout.gif_item_view, parent, false))

            GifAdapterItem.ViewType.VIEW_TYPE_GIF_SEARCH_TERMS_EMPTY_RESULTS,
            GifAdapterItem.ViewType.VIEW_TYPE_GIF_SEARCH_TERMS_NON_EMPTY_RESULTS,
            ->
                GifViewHolder.SuggestedTerms(inflater.inflate(R.layout.gif_suggested_term_view, parent, false))
        }
    }

    override fun onBindViewHolder(holder: GifViewHolder, position: Int) {
        when (val item = items[position]) {
            is GifItem -> (holder as GifViewHolder.Gif).configure(
                item,
                onSelectGif,
                onToggleFavorite,
                onPreviewGif,
            )

            is GifAdapterItem.SuggestedTermsItem.SuggestedTermsEmptyResults ->
                (holder as GifViewHolder.SuggestedTerms).configure(item, onSelectSuggestedTerm)

            is GifAdapterItem.SuggestedTermsItem.SuggestedTermsNonEmptyResults ->
                (holder as GifViewHolder.SuggestedTerms).configure(item, onSelectSuggestedTerm)
        }
    }

    fun setItems(newItems: List<GifAdapterItem>) {
        diffCreator.dispatchDiffUpdatesAsync(this, { items = it }, items, newItems)
    }

    fun clearItems() = setItems(emptyList())
}
