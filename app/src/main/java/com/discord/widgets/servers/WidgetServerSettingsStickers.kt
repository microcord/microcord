package com.discord.widgets.servers

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.api.sticker.Sticker
import com.discord.app.AppFragment
import com.discord.databinding.StickerSettingsHeaderBinding
import com.discord.databinding.StickerSettingsRowBinding
import com.discord.databinding.StickerSettingsTierBinding
import com.discord.databinding.WidgetServerSettingsStickersBinding
import com.discord.databinding.WidgetServerSettingsStickersHeaderBinding
import com.discord.databinding.WidgetServerSettingsStickersItemBinding
import com.discord.i18n.i18nPlural
import com.discord.models.guild.Guild
import com.discord.models.user.MeUser
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.utilities.mg_recycler.MGRecyclerDataPayload
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.premium.PremiumUtils
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.ui
import com.discord.widgets.settings.SettingsNavigation
import com.discord.widgets.settings.SettingsStrings
import rx.Observable

/**
 * "Stickers" server settings: the guild's uploaded stickers, how many slots remain, and the entry
 * points to upload, rename and delete them.
 *
 * The list comes from [com.discord.stores.StoreGuildStickers], which the gateway keeps current, so
 * the screen never refetches after a mutation — `GUILD_STICKERS_UPDATE` does that.
 *
 * Manticord: unless the legacy UI flag is on, the screen follows React Native's
 * GuildSettingsModalStickers. Each boost level is a card of its own slots (free, then levels 1-3),
 * stickers filling them oldest first; a locked level shows the Boosts it needs. Tapping a sticker
 * opens [StickerSettingsSheet].
 */
class WidgetServerSettingsStickers : AppFragment(R.layout.widget_server_settings_stickers) {

    private var guildId = INVALID_GUILD_ID
    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetServerSettingsStickersBinding? = null
    private val binding get() = requireNotNull(_binding)
    private lateinit var adapter: Adapter

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetServerSettingsStickersBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()
        setActionBarTitle(R.string.guild_settings_stickers)
        guildId = arguments?.getLong(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
            ?.takeIf { it != INVALID_GUILD_ID }
            ?: mostRecentIntent.getLongExtra(INTENT_EXTRA_GUILD_ID, INVALID_GUILD_ID)
        val recycler = binding.widgetServerSettingsStickersRecycler
        if (modern) {
            val gutter = (LIST_GUTTER_DP * resources.displayMetrics.density).toInt()
            recycler.setPadding(gutter, 0, gutter, gutter)
            recycler.clipToPadding = false
        }
        adapter = MGRecyclerAdapter.configure(Adapter(recycler))
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        observeModel(guildId, modern)
            .ui(this)
            .appSubscribe(WidgetServerSettingsStickers::class.java, context, onNext = ::configureUI)
    }

    private fun configureUI(model: Model?) {
        if (model == null) {
            appActivity?.onBackPressed()
            return
        }
        setActionBarSubtitle(model.guild.name)
        binding.widgetServerSettingsStickersViewFlipper.displayedChild = VIEW_INDEX_CONTENT
        adapter.onUploadSticker = {
            WidgetServerSettingsStickerEdit.launch(requireContext(), guildId, null)
        }
        adapter.onStickerClicked = { sticker ->
            if (modern) {
                StickerSettingsSheet.show(this, guildId, sticker.id, sticker.name, sticker.description)
            } else {
                WidgetServerSettingsStickerEdit.launch(requireContext(), guildId, sticker.id)
            }
        }
        adapter.setData(model.items)
    }

    sealed class Item : MGRecyclerDataPayload {
        data class Header(val used: Int, val max: Int, val canCreate: Boolean = true) : Item() {
            override val type = TYPE_HEADER
            override val key = "STICKER_HEADER"
        }

        data class StickerItem(
            val sticker: Sticker,
            val canManage: Boolean = true,
            /** Last row of its level's card. */
            val end: Boolean = false,
        ) : Item() {
            override val type = TYPE_STICKER
            override val key = sticker.id.toString()
        }

        object Empty : Item() {
            override val type = TYPE_EMPTY
            override val key = "STICKER_EMPTY"
        }

        /** The head of one boost level's card. */
        data class Tier(val tier: Int, val guildTier: Int, val available: Int, val hasStickers: Boolean) : Item() {
            override val type = TYPE_TIER
            override val key = "STICKER_TIER_$tier"
        }

        companion object {
            const val TYPE_STICKER = 0
            const val TYPE_HEADER = 1
            const val TYPE_EMPTY = 2
            const val TYPE_TIER = 3
        }
    }

    class Adapter(recycler: RecyclerView) : MGRecyclerAdapterSimple<Item>(recycler) {
        var onStickerClicked: (Sticker) -> Unit = {}
        var onUploadSticker: () -> Unit = {}
        private val modern = !FeatureFlags.legacyUiEnabled()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MGRecyclerViewHolder<Adapter, Item> =
            when (viewType) {
                Item.TYPE_STICKER -> if (modern) ModernStickerViewHolder(this) else StickerItemViewHolder(this)
                Item.TYPE_HEADER -> if (modern) ModernHeaderViewHolder(this) else HeaderViewHolder(this)
                Item.TYPE_EMPTY -> EmptyViewHolder(this)
                Item.TYPE_TIER -> TierViewHolder(this)
                else -> throw invalidViewTypeException(viewType)
            }

        private class EmptyViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_stickers_empty, adapter)

        private class HeaderViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_stickers_header, adapter) {
            private val binding = WidgetServerSettingsStickersHeaderBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val header = data as Item.Header
                val remaining = (header.max - header.used).coerceAtLeast(0)
                binding.widgetServerSettingsStickersRequirements.text = SettingsStrings.render(
                    itemView.context,
                    R.string.guild_sticker_upload_description_no_lottie,
                    "fileSize" to Formatter.formatFileSize(itemView.context, MAX_STICKER_FILE_SIZE),
                )
                binding.widgetServerSettingsStickersSlots.text = SettingsStrings.render(
                    itemView.context,
                    R.string.guild_sticker_settings_remaining_slots_available,
                    "numAvailable" to remaining,
                    "numTotal" to header.max,
                )
                binding.widgetServerSettingsStickersUpload.isEnabled = remaining > 0
                binding.widgetServerSettingsStickersUpload.setText(
                    if (remaining > 0) R.string.guild_settings_action_filter_sticker_create
                    else R.string.guild_sticker_no_slots_available,
                )
                binding.widgetServerSettingsStickersUpload.setOnClickListener { adapter.onUploadSticker() }
            }
        }

        /** RN's "Upload a file" block and Create Sticker button. */
        private class ModernHeaderViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.sticker_settings_header, adapter) {
            private val binding = StickerSettingsHeaderBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val header = data as Item.Header
                val context = itemView.context
                val canCreate = header.canCreate && header.used < header.max
                binding.stickerSettingsRequirements.text = SettingsStrings.render(
                    context,
                    R.string.sticker_settings_file_requirements,
                    "fileSize" to Formatter.formatShortFileSize(context, StickerSettingsUtils.MAX_FILE_SIZE),
                )
                binding.stickerSettingsCreate.isEnabled = canCreate
                binding.stickerSettingsCreate.setText(
                    if (canCreate) R.string.guild_settings_action_filter_sticker_create
                    else R.string.guild_sticker_no_slots_available,
                )
                binding.stickerSettingsCreate.setOnClickListener { adapter.onUploadSticker() }
            }
        }

        private class TierViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.sticker_settings_tier, adapter) {
            private val binding = StickerSettingsTierBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val tier = data as Item.Tier
                val context = itemView.context
                val locked = tier.guildTier < tier.tier
                binding.stickerSettingsTierRow.background =
                    EmojiSettingsUtils.cardRowBackground(context, start = true, end = !tier.hasStickers)
                binding.stickerSettingsTierDivider.isVisible = tier.hasStickers
                binding.stickerSettingsTierTitle.setText(TIER_TITLES[tier.tier])
                val icon = TIER_ICONS[tier.tier]
                binding.stickerSettingsTierIcon.isVisible = icon != null
                if (icon != null) {
                    binding.stickerSettingsTierIcon.setImageDrawable(ContextCompat.getDrawable(context, icon))
                    ImageViewCompat.setImageTintList(
                        binding.stickerSettingsTierIcon,
                        ColorStateList.valueOf(
                            if (locked) ColorCompat.getThemedColor(context, R.attr.colorTextMuted)
                            else ContextCompat.getColor(context, R.color.guild_boosting_pink),
                        ),
                    )
                }
                val required = StickerSettingsUtils.boostsRequired(tier.tier)
                val total = StickerSettingsUtils.incrementalCount(tier.tier)
                binding.stickerSettingsTierSubtitle.text = if (locked) {
                    context.i18nPlural(R.plurals.sticker_settings_boosts_required, required, "required" to required)
                } else {
                    context.i18nPlural(
                        R.plurals.sticker_settings_slots_available,
                        total,
                        "numAvailable" to tier.available,
                        "numTotal" to total,
                    )
                }
                binding.stickerSettingsTierLock.isVisible = locked
            }
        }

        private class StickerItemViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.widget_server_settings_stickers_item, adapter) {
            private val binding = WidgetServerSettingsStickersItemBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val sticker = (data as Item.StickerItem).sticker
                binding.serverSettingsStickersName.text = sticker.name
                binding.serverSettingsStickersDescription.text = sticker.description
                binding.serverSettingsStickersPreview.d(sticker)
                binding.serverSettingsStickersContainer.setOnClickListener { adapter.onStickerClicked(sticker) }
                binding.serverSettingsStickersOverflow.isClickable = false
            }
        }

        private class ModernStickerViewHolder(adapter: Adapter) :
            MGRecyclerViewHolder<Adapter, Item>(R.layout.sticker_settings_row, adapter) {
            private val binding = StickerSettingsRowBinding.bind(itemView)

            override fun onConfigure(position: Int, data: Item) {
                super.onConfigure(position, data)
                val item = data as Item.StickerItem
                val sticker = item.sticker
                binding.stickerSettingsRow.background =
                    EmojiSettingsUtils.cardRowBackground(itemView.context, start = false, end = item.end)
                binding.stickerSettingsRowDivider.isVisible = !item.end
                binding.stickerSettingsRowSticker.d(sticker)
                binding.stickerSettingsRowName.text = sticker.name
                binding.stickerSettingsRowDescription.text = sticker.description
                binding.stickerSettingsRowDescription.isVisible = sticker.description.isNotBlank()
                binding.stickerSettingsRowArrow.isVisible = item.canManage
                binding.stickerSettingsRow.isClickable = item.canManage
                binding.stickerSettingsRow.setOnClickListener(
                    if (item.canManage) View.OnClickListener { adapter.onStickerClicked(sticker) } else null,
                )
            }
        }

        private companion object {
            val TIER_TITLES = intArrayOf(
                R.string.sticker_settings_free_slots,
                R.string.premium_guild_tier_1,
                R.string.premium_guild_tier_2,
                R.string.premium_guild_tier_3,
            )
            val TIER_ICONS = arrayOf(null, R.drawable.ic_gem_tier_1, R.drawable.ic_gem_tier_2, R.drawable.ic_gem_tier_3)
        }
    }

    data class Model(val guild: Guild, val items: List<Item>)

    companion object {
        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INVALID_GUILD_ID = -1L
        private const val VIEW_INDEX_CONTENT = 1
        /** RN's list gutter (`space.PX_16` around the content, the cards inset by it). */
        private const val LIST_GUTTER_DP = 16

        /** The API rejects anything larger, whatever the on-screen copy says about formats. */
        internal const val MAX_STICKER_FILE_SIZE = StickerSettingsUtils.MAX_FILE_SIZE

        private fun observeModel(guildId: Long, modern: Boolean): Observable<Model?> = Observable.combineLatest(
            StoreStream.getGuilds().observeGuild(guildId),
            StoreStream.getPermissions().observePermissionsForGuild(guildId),
            StoreStream.getUsers().observeMe(),
            StoreStream.getGuildStickers().observeGuildStickers(),
        ) { guild: Guild?, permissions: Long?, me: MeUser, stickers: Map<Long, Map<Long, Sticker>> ->
            if (guild == null) return@combineLatest null
            fun can(permission: Long) =
                PermissionUtils.canAndIsElevated(permission, permissions, me.mfaEnabled, guild.mfaLevel)
            val manageAll = can(Permission.MANAGE_GUILD_EXPRESSIONS)
            val create = can(Permission.CREATE_GUILD_EXPRESSIONS)
            if (!manageAll && !create) return@combineLatest null
            val owned = stickers[guildId]?.values.orEmpty()
            Model(guild, if (modern) modernItems(guild, owned, manageAll, create) else legacyItems(guild, owned))
        }.computationLatest()

        private fun legacyItems(guild: Guild, owned: Collection<Sticker>): List<Item> {
            val sorted = owned.sortedBy(Sticker::name)
            val items = mutableListOf<Item>(Item.Header(sorted.size, PremiumUtils.getGuildStickerMaxCount(guild)))
            if (sorted.isEmpty()) items += Item.Empty else items += sorted.map { Item.StickerItem(it) }
            return items
        }

        /**
         * RN's layout: the header, then every level's card. Stickers fill the levels oldest
         * (lowest id) first, as the API lists them.
         *
         * RN lets Create Guild Expressions alone manage a member's own stickers; the sticker model
         * here does not carry its uploader yet, so only Manage Guild Expressions opens one.
         */
        internal fun modernItems(guild: Guild, owned: Collection<Sticker>, manageAll: Boolean, create: Boolean): List<Item> {
            val sorted = owned.sortedBy(Sticker::id)
            val hasMore = guild.hasFeature(GuildFeature.MORE_STICKERS)
            val guildTier = StickerSettingsUtils.guildTier(guild.premiumTier, hasMore)
            val items = mutableListOf<Item>(
                Item.Header(sorted.size, StickerSettingsUtils.maxSlots(guildTier, hasMore), create),
            )
            StickerSettingsUtils.TIERS.forEach { tier ->
                val inTier = StickerSettingsUtils.stickersInTier(sorted, tier)
                items += Item.Tier(
                    tier,
                    guildTier,
                    StickerSettingsUtils.availableInTier(sorted.size, tier),
                    inTier.isNotEmpty(),
                )
                items += inTier.mapIndexed { index, sticker ->
                    Item.StickerItem(sticker, manageAll, end = index == inTier.lastIndex)
                }
            }
            return items
        }

        fun newInstance(guildId: Long) = WidgetServerSettingsStickers().apply {
            arguments = Bundle().apply { putLong(INTENT_EXTRA_GUILD_ID, guildId) }
        }

        fun launch(context: Context, guildId: Long) {
            StoreStream.getAnalytics().onGuildSettingsPaneViewed("STICKERS", guildId)
            SettingsNavigation.launch(
                context,
                WidgetServerSettingsStickers::class.java,
                Intent().putExtra(INTENT_EXTRA_GUILD_ID, guildId),
            )
        }
    }
}
