package com.discord.stores

import com.discord.api.channel.Channel
import com.discord.api.channel.isPrivate
import com.discord.api.permission.Permission
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.permissions.PermissionUtils
import com.google.protobuf.BoolValue
import com.google.protobuf.UInt32Value
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings.FavoriteChannel
import discord_protos.discord_users.v1.PreloadedUserSettingsOuterClass.PreloadedUserSettings.FavoriteChannelType
import rx.Observable
import rx.subjects.BehaviorSubject

/**
 * The Favorites server: a pseudo-guild holding favorited channels and DMs from anywhere, kept in
 * the preloaded settings proto's `favorites` field. Ported from React Native `modules/favorites`
 * (`FavoriteStore`, `FavoritesActionCreators`, `FavoritesConstants`); the proto store already
 * syncs it from READY and `USER_SETTINGS_PROTO_UPDATE` on the store dispatcher.
 *
 * Unrelated to the `FAVORITED` channel-override flag, which 126.21 shows as "pin to top" and React
 * Native never reads.
 *
 * Divergence: RN gates the server behind the `2026-01-favorites-server` Apex experiment and a
 * Nitro/freemium limit. This client evaluates neither, so the only cap is [MAX_FAVORITE_CHANNELS],
 * which is what RN applies when the experiment grants no limit.
 */
object Favorites {
    /** RN `FAVORITES_RAW_GUILD_ID`: the pseudo-guild id selected while the server is open. */
    const val GUILD_ID = 373L
    const val UNCATEGORIZED_PARENT_ID = 0L
    const val MAX_FAVORITE_CHANNELS = 200
    const val MAX_CATEGORY_NAME_LENGTH = 100

    private val THREAD_TYPES = setOf(Channel.ANNOUNCEMENT_THREAD, Channel.PUBLIC_THREAD, Channel.PRIVATE_THREAD)

    /** One normalised favorite, as RN `FavoriteStore` keeps it: empty nickname and parent `0` become null. */
    data class Entry(
        val id: Long,
        val nickname: String?,
        val isCategory: Boolean,
        val channelType: Int?,
        val order: Int,
        val parentId: Long?,
        val collapsed: Boolean,
    )

    data class State(
        val entries: Map<Long, Entry> = emptyMap(),
        val muted: Boolean = false,
        /** `guild_visible` when set, otherwise whether anything is stored (RN `favoriteGuildEnabled`). */
        val guildEnabled: Boolean = false,
        /** Hidden through Hide Favorites (`guild_visible` set to false), as RN `favoriteGuildExplicitlyHidden`. */
        val explicitlyHidden: Boolean = false,
    ) {
        fun isFavorite(channelId: Long): Boolean = channelId in entries

        /** Categories in display order (RN `getFavoritesCategories`). */
        val categories: List<Entry> get() = entries.values.filter { it.isCategory }.sortedBy { it.order }

        /** Channel favorites in sidebar order: uncategorised first, then each category's in turn. */
        val orderedChannelIds: List<Long>
            get() {
                val channels = entries.values.filter { !it.isCategory }.sortedBy { it.order }
                val categoryIds = categories.map { it.id }
                fun sectionOf(entry: Entry) = categoryIds.indexOf(entry.parentId)
                return channels.sortedBy(::sectionOf).map { it.id }
            }
    }

    fun stateOf(proto: PreloadedUserSettings): State {
        val favorites = proto.favorites
        val entries = favorites.favoriteChannelsMap.mapValues { (id, channel) ->
            Entry(
                id = id,
                nickname = channel.nickname.takeIf(String::isNotEmpty),
                isCategory = channel.type == FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY,
                channelType = if (channel.hasChannelType()) channel.channelType.value else null,
                order = channel.position,
                parentId = channel.parentId.takeIf { it != UNCATEGORIZED_PARENT_ID },
                collapsed = channel.collapsed,
            )
        }
        return State(
            entries = entries,
            muted = favorites.muted,
            guildEnabled = if (favorites.hasGuildVisible()) favorites.guildVisible.value else entries.isNotEmpty(),
            explicitlyHidden = favorites.hasGuildVisible() && !favorites.guildVisible.value,
        )
    }

    private val store get() = StoreStream.getUserSettingsProto()
    private val writer get() = StoreStream.getUserSettingsProtoWriter()

    /**
     * The device-local feature flag. Off, the server does not exist here: it reads as empty, is
     * never selected, and nothing is written to the proto, so other devices keep the data intact.
     */
    fun isEnabled(): Boolean = FeatureFlags.favoritesServerEnabled()

    private val enabledChanges: BehaviorSubject<Boolean> by lazy { BehaviorSubject.create(isEnabled()) }

    /**
     * Sets the flag. Turning it on also shows the server (`guild_visible`), so the switch doubles as
     * RN's "Show Favorites server"; turning it off leaves the synced visibility alone.
     */
    fun setEnabled(enabled: Boolean) {
        FeatureFlags.setFavoritesServerEnabled(enabled)
        enabledChanges.onNext(enabled)
        if (enabled) {
            setGuildVisible(true)
        } else if (StoreStream.getGuildSelected().getSelectedGuildId() == GUILD_ID) {
            StoreStream.selectGuild(StoreGuildSelected.UNSELECTED)
        }
    }

    fun get(): State = if (isEnabled()) stateOf(store.getSettings()) else State()

    fun observe(): Observable<State> = Observable.combineLatest(enabledChanges, store.observeSettings()) { enabled, proto ->
        if (enabled) stateOf(proto) else State()
    }.distinctUntilChanged()

    /** What an add did: how many favorites it stored, and the limit that stopped it, if any. */
    data class AddResult(val added: Int, val limit: Int?)

    /** RN `addFavoriteChannels`; turns the server back on when it was off, as the web client does. */
    fun addChannels(channelIds: List<Long>, parentId: Long? = null): AddResult {
        var result = AddResult(0, null)
        edit(UserSettingsDelay.FREQUENT_USER_ACTION) { editor, favorites ->
            val wasEnabled = if (favorites.hasGuildVisible()) favorites.guildVisible.value else editor.channels.isNotEmpty()
            result = editor.add(channelIds, parentId)
            if (result.added > 0 && !wasEnabled) favorites.guildVisible = BoolValue.of(true)
        }
        return result
    }

    fun removeChannel(channelId: Long) = edit(UserSettingsDelay.INFREQUENT_USER_ACTION) { editor, _ ->
        editor.remove(channelId)
    }

    fun setNickname(channelId: Long, nickname: String?) = edit(UserSettingsDelay.INFREQUENT_USER_ACTION) { editor, _ ->
        editor.setNickname(channelId, nickname)
    }

    /** RN `addFavoriteCategory`: the id is a snowflake minted now. Returns the limit hit, if any. */
    fun addCategory(name: String): Int? {
        if (name.isBlank()) return null
        var limit: Int? = null
        val id = SnowflakeUtils.fromTimestamp(System.currentTimeMillis())
        edit(UserSettingsDelay.FREQUENT_USER_ACTION) { editor, _ ->
            limit = editor.addCategory(id, name.trim().take(MAX_CATEGORY_NAME_LENGTH))
        }
        return limit
    }

    /**
     * Persists a reordered channel list: each section is a category id (null for uncategorised)
     * and its channels top to bottom. Writes go through RN `updateFavoriteChannels` semantics:
     * a new `position` and `parent_id` per moved favorite.
     */
    fun reorderChannels(sections: List<Pair<Long?, List<Long>>>) =
        edit(UserSettingsDelay.FREQUENT_USER_ACTION) { editor, _ -> editor.reorderChannels(sections) }

    fun reorderCategories(categoryIds: List<Long>) =
        edit(UserSettingsDelay.FREQUENT_USER_ACTION) { editor, _ -> editor.reorderCategories(categoryIds) }

    fun setCategoryCollapsed(categoryId: Long, collapsed: Boolean) =
        edit(UserSettingsDelay.FREQUENT_USER_ACTION) { editor, _ -> editor.setCollapsed(categoryId, collapsed) }

    /** RN `setFavoritesGuildVisibility`. */
    fun setGuildVisible(visible: Boolean) {
        if (!isEnabled()) return
        writer.write(UserSettingsDelay.INFREQUENT_USER_ACTION) {
            if (!favorites.hasGuildVisible() || favorites.guildVisible.value != visible) {
                favoritesBuilder.guildVisible = BoolValue.of(visible)
            }
        }
    }

    /** The proto builder is only touched when the map really changed, so a no-op sends nothing. */
    private fun edit(
        delay: UserSettingsDelay,
        block: (Editor, PreloadedUserSettings.Favorites.Builder) -> Unit,
    ) = if (!isEnabled()) Unit else writer.write(delay) {
        val current = favorites
        val scratch = current.toBuilder()
        val editor = Editor(LinkedHashMap(current.favoriteChannelsMap), ::channelOf, ::canView)
        block(editor, scratch)
        scratch.clearFavoriteChannels().putAllFavoriteChannels(editor.channels)
        val updated = scratch.build()
        if (updated != current) favorites = updated
    }

    private fun channelOf(id: Long): Channel? = StoreStream.getChannels().getChannel(id)

    /** A permission not computed yet is not a denial; pruning on it would lose the favorite for good. */
    private fun canView(channel: Channel): Boolean =
        StoreStream.getPermissions().getPermissionsByChannel()[channel.id]
            ?.let { PermissionUtils.can(Permission.VIEW_CHANNEL, it) } ?: true

    /** The pure half of RN `FavoritesActionCreators`, over a mutable copy of the proto map. */
    internal class Editor(
        val channels: MutableMap<Long, FavoriteChannel>,
        private val channelOf: (Long) -> Channel?,
        private val canView: (Channel) -> Boolean,
        /** RN `getFavoritesAccess().favoriteLimit`; 0 means only [MAX_FAVORITE_CHANNELS] applies. */
        private val favoriteLimit: Int = 0,
    ) {
        /** RN `getNextPositionFromChannels`. */
        fun nextPosition(): Int = (channels.values.maxOfOrNull { it.position } ?: 0) + 1

        /** RN `cleanFavoriteChannels`: drops what can no longer be opened and backfills `channel_type`. */
        fun clean() {
            val iterator = channels.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val favorite = entry.value
                if (favorite.type == FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) continue
                val channel = channelOf(entry.key)
                if (channel == null) {
                    // An unloaded thread is kept: threads are fetched on demand.
                    if (!favorite.hasChannelType() || favorite.channelType.value !in THREAD_TYPES) iterator.remove()
                    continue
                }
                if (!favorite.hasChannelType()) {
                    entry.setValue(favorite.toBuilder().setChannelType(UInt32Value.of(channel.type)).build())
                }
                if (!channel.isPrivate() && !canView(channel)) iterator.remove()
            }
        }

        /** RN `cleanupChannelParentId`: a parent that is not a stored category becomes uncategorised. */
        fun fixParent(id: Long) {
            val favorite = channels[id] ?: return
            if (favorite.parentId == UNCATEGORIZED_PARENT_ID) return
            if (channels[favorite.parentId]?.type != FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) {
                channels[id] = favorite.toBuilder().setParentId(UNCATEGORIZED_PARENT_ID).build()
            }
        }

        /** RN `getReachedLimit`: the limit an addition of [type] would break, or null. */
        fun reachedLimit(type: FavoriteChannelType): Int? {
            clean()
            if (channels.size >= MAX_FAVORITE_CHANNELS) return MAX_FAVORITE_CHANNELS
            if (favoriteLimit <= 0 || type == FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) return null
            val count = channels.values.count { it.type != FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY }
            return favoriteLimit.takeIf { count >= it }
        }

        fun add(channelIds: List<Long>, parentId: Long?): AddResult {
            var added = 0
            for (id in channelIds.distinct()) {
                if (id in channels) continue
                reachedLimit(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_REFERENCE_ORIGINAL)?.let { return AddResult(added, it) }
                val builder = FavoriteChannel.newBuilder()
                    .setNickname("")
                    .setType(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_REFERENCE_ORIGINAL)
                    .setPosition(nextPosition())
                    .setParentId(parentId ?: UNCATEGORIZED_PARENT_ID)
                channelOf(id)?.let { builder.channelType = UInt32Value.of(it.type) }
                channels[id] = builder.build()
                clean()
                fixParent(id)
                if (id in channels) added++
            }
            return AddResult(added, null)
        }

        /** RN `removeFavoriteChannel`: a removed category leaves its channels uncategorised. */
        fun remove(id: Long) {
            val removed = channels.remove(id) ?: return
            if (removed.type == FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) {
                channels.entries.filter { it.value.parentId == id }.forEach { entry ->
                    channels[entry.key] = entry.value.toBuilder().setParentId(UNCATEGORIZED_PARENT_ID).build()
                }
            }
            clean()
        }

        fun setNickname(id: Long, nickname: String?) {
            val favorite = channels[id] ?: return
            channels[id] = favorite.toBuilder().setNickname(nickname.orEmpty()).build()
        }

        fun addCategory(id: Long, name: String): Int? {
            reachedLimit(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY)?.let { return it }
            channels[id] = FavoriteChannel.newBuilder()
                .setNickname(name)
                .setType(FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY)
                .setPosition(nextPosition())
                .setParentId(UNCATEGORIZED_PARENT_ID)
                .build()
            return null
        }

        /**
         * Positions restart at 1 in every section, since only the order among siblings is read;
         * favorites not listed keep theirs. A section naming a missing category lands uncategorised.
         */
        fun reorderChannels(sections: List<Pair<Long?, List<Long>>>) {
            for ((categoryId, channelIds) in sections) {
                channelIds.forEachIndexed { index, id ->
                    val favorite = channels[id] ?: return@forEachIndexed
                    if (favorite.type == FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) return@forEachIndexed
                    channels[id] = favorite.toBuilder()
                        .setPosition(index + 1)
                        .setParentId(categoryId ?: UNCATEGORIZED_PARENT_ID)
                        .build()
                    fixParent(id)
                }
            }
        }

        fun reorderCategories(categoryIds: List<Long>) {
            categoryIds.forEachIndexed { index, id ->
                val favorite = channels[id] ?: return@forEachIndexed
                if (favorite.type != FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) return@forEachIndexed
                channels[id] = favorite.toBuilder().setPosition(index + 1).build()
            }
        }

        fun setCollapsed(id: Long, collapsed: Boolean) {
            val favorite = channels[id] ?: return
            if (favorite.type != FavoriteChannelType.FAVORITE_CHANNEL_TYPE_CATEGORY) return
            channels[id] = favorite.toBuilder().setCollapsed(collapsed).build()
        }
    }
}
