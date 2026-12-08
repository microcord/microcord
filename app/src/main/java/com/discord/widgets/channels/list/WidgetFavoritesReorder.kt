package com.discord.widgets.channels.list

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.getDisplayName
import com.discord.api.channel.isGroup
import com.discord.api.channel.isPrivate
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.databinding.SettingsChannelListCategoryItemBinding
import com.discord.databinding.SettingsChannelListItemBinding
import com.discord.databinding.WidgetFavoritesReorderBinding
import com.discord.stores.Favorites
import com.discord.stores.StoreStream
import com.discord.utilities.channel.guildChannelIcon
import com.discord.utilities.mg_recycler.CategoricalDragAndDropAdapter
import com.discord.utilities.mg_recycler.DragAndDropHelper
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import rx.Observable

/**
 * Drag-to-reorder for the Favorites server. RN mobile has no such UI (its `updateFavoriteChannels`
 * has no mobile caller); this follows the web client's favorites drag, writing `position` and
 * `parent_id` through the settings proto like it. It reuses the server-settings reorder rows.
 *
 * In channel mode the category headers stay put and channels move within and across them; in
 * category mode only the category headers are listed and move.
 */
class WidgetFavoritesReorder : AppFragment(R.layout.widget_favorites_reorder) {
    private lateinit var adapter: Adapter
    private val categoriesMode get() = mostRecentIntent.getBooleanExtra(EXTRA_CATEGORIES, false)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = WidgetFavoritesReorderBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.reorder)
        setActionBarSubtitle(if (categoriesMode) R.string.categories else R.string.channels)
        adapter = MGRecyclerAdapter.configure(Adapter(binding.favoritesReorderRecycler, categoriesMode))
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        Observable.combineLatest(Favorites.observe(), StoreStream.getChannels().observeAllChannels(), ::rows)
            .ui(this)
            .appSubscribe(WidgetFavoritesReorder::class.java) { adapter.setData(it) }
    }

    private fun rows(favorites: Favorites.State, channels: Map<Long, Channel>): List<Row> {
        if (categoriesMode) return favorites.categories.mapIndexed { index, it -> Row.Header(it.id, it.nickname, index) }
        return FavoritesChannelList.sections(favorites, channels).flatMap { (category, section) ->
            listOf(Row.Header(category?.id, category?.nickname, category?.order ?: 0)) +
                section.mapIndexed { index, (_, channel) -> Row.Item(channel, index) }
        }
    }

    sealed class Row : CategoricalDragAndDropAdapter.Payload {
        // One shared category: the bounds are enforced by `isValidMove`, not by category equality.
        override val category: String get() = ""

        data class Header(val id: Long?, val name: String?, override val position: Int) : Row() {
            override val type get() = TYPE_HEADER
            override val key get() = "header:$id"
        }

        data class Item(val channel: Channel, override val position: Int) : Row() {
            override val type get() = TYPE_ITEM
            override val key get() = channel.id.toString()
        }
    }

    private class Adapter(recycler: RecyclerView, val categoriesMode: Boolean) :
        CategoricalDragAndDropAdapter<Row>(recycler) {

        init {
            ItemTouchHelper(DragAndDropHelper(this)).attachToRecyclerView(recycler)
        }

        /** The first row is the fixed Uncategorized header, so no channel may land above it. */
        override fun isValidMove(fromPosition: Int, toPosition: Int): Boolean =
            isMoveWithinBounds(fromPosition, toPosition) && (categoriesMode || toPosition > 0)

        override fun computeChangedPositions(): Map<String, Int> {
            if (categoriesMode) {
                Favorites.reorderCategories(dataCopy.mapNotNull { (it as? Row.Header)?.id })
            } else {
                val sections = ArrayList<Pair<Long?, MutableList<Long>>>()
                for (row in dataCopy) when (row) {
                    is Row.Header -> sections += row.id to ArrayList()
                    is Row.Item -> sections.last().second += row.channel.id
                }
                Favorites.reorderChannels(sections)
            }
            // Positions are persisted above; the proto update then re-lists the rows.
            return emptyMap()
        }

        override fun onNewPositions(newPositions: Map<String, Int>) = Unit

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MGRecyclerViewHolder<*, Row> =
            when (viewType) {
                TYPE_HEADER -> HeaderHolder(this)
                TYPE_ITEM -> ItemHolder(this)
                else -> throw invalidViewTypeException(viewType)
            }
    }

    private class HeaderHolder(adapter: Adapter) :
        MGRecyclerViewHolder<Adapter, Row>(R.layout.settings_channel_list_category_item, adapter),
        DragAndDropHelper.DraggableViewHolder {
        private val binding = SettingsChannelListCategoryItemBinding.bind(itemView)
        private var draggable = false

        override fun canDrag() = draggable

        override fun onDragStateChanged(dragging: Boolean) = Unit

        override fun onConfigure(position: Int, data: Row) {
            val header = data as Row.Header
            draggable = header.id != null && adapter.categoriesMode
            binding.settingsChannelListCategoryItemText.text =
                header.name ?: itemView.context.getString(R.string.uncategorized)
            binding.settingsChannelListCategoryItemDrag.visibility = if (draggable) View.VISIBLE else View.GONE
        }
    }

    private class ItemHolder(adapter: Adapter) :
        MGRecyclerViewHolder<Adapter, Row>(R.layout.settings_channel_list_item, adapter),
        DragAndDropHelper.DraggableViewHolder {
        private val binding = SettingsChannelListItemBinding.bind(itemView)

        override fun canDrag() = true

        override fun onDragStateChanged(dragging: Boolean) {
            binding.settingsChannelListItemSelectedOverlay.visibility = if (dragging) View.VISIBLE else View.GONE
        }

        override fun onConfigure(position: Int, data: Row) {
            val channel = (data as Row.Item).channel
            onDragStateChanged(false)
            binding.settingsChannelListItemHash.setImageResource(
                when {
                    channel.isGroup() -> R.drawable.ic_group_message_header
                    channel.isPrivate() -> R.drawable.ic_direct_message_header
                    else -> guildChannelIcon(channel)
                },
            )
            binding.settingsChannelListItemName.text = channel.getDisplayName()
            binding.settingsChannelListItemDrag.visibility = View.VISIBLE
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ITEM = 1
        private const val EXTRA_CATEGORIES = "EXTRA_CATEGORIES"

        fun launch(context: Context, categories: Boolean) = AppScreenRouter.launch(
            context,
            WidgetFavoritesReorder::class.java,
            Intent().putExtra(EXTRA_CATEGORIES, categories),
        )
    }
}
