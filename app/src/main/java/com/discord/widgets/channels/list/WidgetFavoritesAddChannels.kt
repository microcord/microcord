package com.discord.widgets.channels.list

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.getDisplayName
import com.discord.api.channel.isCategory
import com.discord.api.channel.isGuildVocalChannel
import com.discord.api.channel.isPrivate
import com.discord.api.channel.isThread
import com.discord.api.permission.Permission
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.databinding.WidgetFavoritesAddChannelsBinding
import com.discord.databinding.WidgetFavoritesAddChannelsItemBinding
import com.discord.i18n.i18nFormat
import com.discord.models.guild.Guild
import com.discord.stores.Favorites
import com.discord.stores.StoreStream
import com.discord.utilities.channel.guildChannelIcon
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.utilities.mg_recycler.MGRecyclerDataPayload
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import rx.Observable
import rx.subjects.BehaviorSubject

/**
 * RN `AddFavoriteChannelModal`: a searchable multi-select of DMs and channels that are not yet
 * favorites, capped at [MAX_SELECTED] (RN `MAX_FAVORITES_ADD_CHANNEL_COUNT`), committed by an
 * "Add to Favorites (N)" button. Candidates follow RN `useFavoritesChannelFilter`.
 */
class WidgetFavoritesAddChannels : AppFragment(R.layout.widget_favorites_add_channels) {
    private lateinit var binding: WidgetFavoritesAddChannelsBinding
    private lateinit var adapter: Adapter
    private val query = BehaviorSubject.create("")
    private val selected = LinkedHashSet<Long>()
    private var candidates: List<Candidate> = emptyList()

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        binding = WidgetFavoritesAddChannelsBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.favorites_add_channels)
        adapter = MGRecyclerAdapter.configure(Adapter(binding.favoritesAddRecycler, ::toggle))
        binding.favoritesAddSearch.bindTextWatcher(this) { query.onNext(it) }
        binding.favoritesAddButton.setOnClickListener {
            if (WidgetFavoritesActions.addToFavorites(requireActivity(), selected.toList())) {
                requireActivity().finish()
            }
        }
        configureButton()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        Observable.combineLatest(
            StoreStream.getChannels().observeAllChannels(),
            StoreStream.getGuildsSorted().observeOrderedGuilds(),
            StoreStream.getPermissions().observePermissionsForAllChannels(),
            Favorites.observe(),
            query,
        ) { channels, guilds, permissions, favorites, query ->
            candidates(channels, guilds, permissions, favorites, StoreStream.getLurking().getLurkingGuildIdsSync(), query)
        }
            .ui(this)
            .appSubscribe(WidgetFavoritesAddChannels::class.java) {
                candidates = it
                render()
            }
    }

    private fun toggle(channelId: Long) {
        if (!selected.remove(channelId)) {
            if (selected.size >= MAX_SELECTED) return
            selected += channelId
        }
        render()
        configureButton()
    }

    private fun render() {
        val full = selected.size >= MAX_SELECTED
        adapter.setData(candidates.map { it.copy(isSelected = it.channel.id in selected, isEnabled = !full || it.channel.id in selected) })
        binding.favoritesAddFlipper.displayedChild = if (candidates.isEmpty()) 1 else 0
    }

    /** RN `getFavoritesAddButtonLabel`: the count shows from two selections on. */
    private fun configureButton() {
        binding.favoritesAddButton.isVisible = selected.isNotEmpty()
        binding.favoritesAddButton.text = if (selected.size >= 2) {
            requireContext().i18nFormat(R.string.favorites_add_count, "count" to selected.size)
        } else {
            getString(R.string.favorites_add_to_favorites)
        }
    }

    data class Candidate(
        val channel: Channel,
        val guild: Guild?,
        val isSelected: Boolean = false,
        val isEnabled: Boolean = true,
    ) : MGRecyclerDataPayload {
        override val type get() = 0
        override val key get() = channel.id.toString()
    }

    private class Adapter(recycler: RecyclerView, val onToggle: (Long) -> Unit) : MGRecyclerAdapterSimple<Candidate>(recycler) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(this)
    }

    private class Holder(adapter: Adapter) :
        MGRecyclerViewHolder<Adapter, Candidate>(R.layout.widget_favorites_add_channels_item, adapter) {
        private val binding = WidgetFavoritesAddChannelsItemBinding.bind(itemView)

        override fun onConfigure(position: Int, data: Candidate) {
            val channel = data.channel
            val private = channel.isPrivate()
            binding.favoritesAddItemAvatar.isVisible = private
            binding.favoritesAddItemIcon.isVisible = !private
            if (private) {
                IconUtils.setIcon(binding.favoritesAddItemAvatar, channel, R.dimen.avatar_size_standard)
            } else {
                binding.favoritesAddItemIcon.setImageResource(guildChannelIcon(channel))
            }
            binding.favoritesAddItemName.text = channel.getDisplayName()
            binding.favoritesAddItemGuild.text = data.guild?.name
            binding.favoritesAddItemGuild.isVisible = data.guild != null
            binding.favoritesAddItemCheckbox.isChecked = data.isSelected
            binding.favoritesAddItemCheckbox.isEnabled = data.isEnabled
            binding.favoritesAddItem.isEnabled = data.isEnabled
            binding.favoritesAddItem.alpha = if (data.isEnabled) 1f else DISABLED_ALPHA
            binding.favoritesAddItem.contentDescription = listOfNotNull(channel.getDisplayName(), data.guild?.name).joinToString()
            binding.favoritesAddItem.setOnClickListener { adapter.onToggle(channel.id) }
        }
    }

    companion object {
        const val MAX_SELECTED = 20
        private const val DISABLED_ALPHA = 0.5f

        fun launch(context: Context) = AppScreenRouter.launch(context, WidgetFavoritesAddChannels::class.java)

        /**
         * DMs and group DMs by recency, then each guild's channels in rail order with text before
         * voice. Guild channels need View Channel; categories, threads, lurked guilds and existing
         * favorites never qualify. The query matches the channel or guild name.
         */
        @Suppress("LongParameterList")
        internal fun candidates(
            channels: Map<Long, Channel>,
            guilds: Map<Long, Guild>,
            permissions: Map<Long, Long>,
            favorites: Favorites.State,
            lurking: Set<Long>,
            query: String,
        ): List<Candidate> {
            val guildOrder = guilds.keys.withIndex().associate { (index, id) -> id to index }
            val needle = query.trim()
            return channels.values
                .asSequence()
                .filter { !favorites.isFavorite(it.id) && !it.isCategory() && !it.isThread() }
                .filter {
                    it.isPrivate() || (
                        it.guildId in guildOrder && it.guildId !in lurking &&
                            PermissionUtils.can(Permission.VIEW_CHANNEL, permissions[it.id])
                        )
                }
                .map { Candidate(it, guilds[it.guildId]) }
                .filter {
                    needle.isEmpty() || it.channel.getDisplayName().contains(needle, ignoreCase = true) ||
                        it.guild?.name?.contains(needle, ignoreCase = true) == true
                }
                .sortedWith(
                    compareBy<Candidate>(
                        { if (it.channel.isPrivate()) -1 else guildOrder.getValue(it.channel.guildId) },
                        { if (it.channel.isPrivate()) -it.channel.lastMessageId else 0L },
                        { it.channel.isGuildVocalChannel() },
                        { it.channel.position },
                        { it.channel.id },
                    ),
                )
                .toList()
        }
    }
}
