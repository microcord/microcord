package com.discord.widgets.chat.input.gifpicker

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.discord.R
import com.discord.i18n.i18nFormat
import com.discord.utilities.dimen.dpToPixels
import com.discord.utilities.drawable.getThemedDrawableRes
import com.discord.utilities.drawable.setCompoundDrawablesCompat
import com.discord.models.gifpicker.dto.ModelGif
import com.discord.utilities.images.MGImages
import com.discord.widgets.chat.input.gifpicker.GifAdapterItem.GifItem
import com.discord.widgets.chat.input.gifpicker.GifAdapterItem.SuggestedTermsItem
import com.discord.databinding.GifItemViewBinding
import com.discord.databinding.GifSuggestedTermViewBinding

/** The two row shapes the GIF grid can hold. */
sealed class GifViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

    /**
     * A GIF tile.
     *
     * The image measures its height from the tile's current width and the GIF's aspect ratio.
     */
    class Gif(itemView: View) : GifViewHolder(itemView) {

        private val binding = GifItemViewBinding.bind(itemView)
        private var previewUrl: String? = null
        private val changeDetector = MGImages.DistinctChangeDetector()

        /** Closes a peek opened by a long press; the finger lifting, or the list taking over, ends it. */
        private var endPreview: (() -> Unit)? = null

        init {
            binding.gifItemImage.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) loadPreview()
            }
            val scaling = ViewScalingOnTouchListener(PRESS_SCALE)
            itemView.setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    endPreview?.invoke()
                    endPreview = null
                }
                scaling.onTouch(view, event)
            }
        }

        fun configure(
            gifItem: GifItem,
            onSelectGif: ((GifItem) -> Unit)? = null,
            onToggleFavorite: ((GifItem) -> Unit)? = null,
            onPreviewGif: ((GifItem) -> () -> Unit)? = null,
        ) {
            val gif = gifItem.gif
            previewUrl = gif.gifImageUrl
            binding.gifItemImage.aspectRatio = if (gif.width > 0 && gif.height > 0) gif.width.toFloat() / gif.height else 1f
            loadPreview()
            val favorite = binding.gifItemFavorite
            favorite.visibility = View.VISIBLE
            favorite.alpha = if (gifItem.isFavorite) 1f else 0.7f
            favorite.setColorFilter(
                ContextCompat.getColor(
                    favorite.context,
                    if (gifItem.isFavorite) R.color.status_yellow else R.color.white,
                ),
            )
            favorite.contentDescription = favorite.context.getString(
                if (gifItem.isFavorite) R.string.gif_tooltip_remove_from_favorites
                else R.string.gif_tooltip_favorited_picker_button,
            )
            favorite.setOnClickListener {
                onToggleFavorite?.invoke(gifItem)
                Toast.makeText(
                    itemView.context,
                    if (gifItem.isFavorite) R.string.gif_tooltip_remove_from_favorites
                    else R.string.gif_tooltip_favorited_picker_button,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            itemView.setOnClickListener { onSelectGif?.invoke(gifItem) }
            itemView.setOnLongClickListener(
                onPreviewGif?.let { preview -> View.OnLongClickListener { endPreview = preview(gifItem); true } },
            )
        }

        private fun loadPreview() {
            val url = previewUrl ?: return
            val image = binding.gifItemImage
            if (image.width <= 0) return
            val height = (image.width / image.aspectRatio).toInt().coerceAtLeast(1)
            MGImages.setImage(
                image, ModelGif.previewUrls(url, image.width, height),
                width = image.width, height = height, changeDetector = changeDetector,
            )
        }

        private companion object {
            const val PRESS_SCALE = 0.9f
        }
    }

    /**
     * The related/trending search chips.
     *
     * Chip views are recycled in place rather than rebuilt: the flexbox keeps whatever children it
     * already has, adds any it is short of, and trims the tail. That matters because this holder is
     * re-bound on every keystroke of the search box.
     */
    class SuggestedTerms(itemView: View) : GifViewHolder(itemView) {

        private val binding = GifSuggestedTermViewBinding.bind(itemView)

        /** Empty results: centred, full-height, with the "no results" illustration above the title. */
        fun configure(
            termsItem: SuggestedTermsItem.SuggestedTermsEmptyResults,
            onTermSelected: ((String) -> Unit)?,
        ) {
            binding.gifSearchSuggestedTermsIconText.setCompoundDrawablesCompat(
                top = itemView.getThemedDrawableRes(R.attr.theme_expression_tray_search_icon_empty),
            )
            configureSearchTerms(termsItem, onTermSelected, ViewGroup.LayoutParams.MATCH_PARENT)
            itemView.setPadding(itemView.paddingLeft, 0, itemView.paddingRight, 0)
        }

        /** Non-empty results: a footer under the grid, no illustration, generous vertical padding. */
        fun configure(
            termsItem: SuggestedTermsItem.SuggestedTermsNonEmptyResults,
            onTermSelected: ((String) -> Unit)?,
        ) {
            binding.gifSearchSuggestedTermsIconText.setCompoundDrawablesCompat(start = null, top = null, end = null, bottom = null)
            configureSearchTerms(termsItem, onTermSelected, ViewGroup.LayoutParams.WRAP_CONTENT)
            itemView.setPadding(
                itemView.paddingLeft,
                dpToPixels(TOP_PADDING_DP),
                itemView.paddingRight,
                dpToPixels(BOTTOM_PADDING_DP),
            )
        }

        private fun configureSearchTerms(
            termsItem: SuggestedTermsItem,
            onTermSelected: ((String) -> Unit)?,
            layoutHeight: Int,
        ) {
            val flexBox = binding.gifSearchSuggestedTermsFlexBox
            val terms = termsItem.terms
            binding.gifSearchSuggestedTermsIconText.text = itemView.i18nFormat(termsItem.titleResId)

            terms.forEachIndexed { index, suggestion ->
                if (index >= flexBox.childCount) {
                    flexBox.addView(
                        LayoutInflater.from(itemView.context)
                            .inflate(R.layout.gif_search_empty_state_text_box_view, flexBox, false),
                        index,
                    )
                }
                (flexBox.getChildAt(index) as TextView).apply {
                    text = suggestion
                    setOnClickListener { onTermSelected?.invoke(suggestion) }
                }
            }
            for (index in flexBox.childCount - 1 downTo terms.size) {
                flexBox.removeViewAt(index)
            }

            // The block always spans every column; the staggered layout manager needs to be told.
            itemView.layoutParams = StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                layoutHeight,
            ).apply { isFullSpan = true }
        }


        private companion object {
            const val TOP_PADDING_DP = 32
            const val BOTTOM_PADDING_DP = 40
        }
    }
}
