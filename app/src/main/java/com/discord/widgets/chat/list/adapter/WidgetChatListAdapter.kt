package com.discord.widgets.chat.list.adapter

import android.content.Context
import android.graphics.drawable.TransitionDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.activity.Activity
import com.discord.api.application.Application
import com.discord.api.channel.Channel
import com.discord.api.guildscheduledevent.GuildScheduledEvent
import com.discord.api.message.activity.MessageActivityType
import com.discord.api.message.embed.MessageEmbed
import com.discord.api.message.reaction.MessageReaction
import com.discord.api.sticker.BaseSticker
import com.discord.api.sticker.Sticker
import com.discord.app.AppFragment
import com.discord.app.AppPermissionsRequests
import com.discord.models.guild.Guild
import com.discord.models.message.Message
import com.discord.plugins.PluginUiRegistry
import com.discord.stores.StoreChat
import com.discord.stores.StoreStream
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import com.discord.utilities.time.Clock
import com.discord.utilities.time.ClockFactory
import com.discord.api.botuikit.ComponentType
import com.discord.widgets.botuikit.ComponentProvider
import com.discord.widgets.chat.list.FragmentLifecycleListener
import com.discord.widgets.chat.list.entries.ChatListEntry
import com.discord.widgets.chat.list.entries.ForwardedMessageEntry
import com.discord.widgets.chat.list.entries.LoadingEntry
import com.discord.widgets.chat.list.entries.MessageEntry
import com.discord.widgets.chat.list.entries.NewMessagesEntry
import com.discord.widgets.chat.list.model.WidgetChatListModel
import dev.mantikafasi.manticord.plugins.api.PluginRegistration
import java.lang.ref.WeakReference

/**
 * The chat list.
 *
 * The adapter owns three concerns beyond turning [ChatListEntry] rows into views:
 *
 *  * **Interaction reporting.** Scroll position and whether the user has touched the list since the
 *    last programmatic jump are published back to [StoreChat] on every scroll, update and touch.
 *    `StoreMessagesLoader` drives pagination off that signal, so a list that never publishes never
 *    paginates.
 *  * **Jump-to-message.** [scrollToMessageId] retries until the target row exists (history may
 *    still be loading), then flashes it.
 *  * **Row lifecycle.** Inline media players are started and stopped through [onResume]/[onPause]
 *    rather than left running when the screen is not visible.
 */
class WidgetChatListAdapter @JvmOverloads constructor(
    recycler: RecyclerView,
    val appPermissionsRequests: AppPermissionsRequests,
    var fragmentManager: FragmentManager,
    val eventHandler: EventHandler,
    val clock: Clock = ClockFactory.get(),
    private val stickToBottom: Boolean = true,
) : MGRecyclerAdapterSimple<ChatListEntry>(recycler, deferredDiffs = false) {

    val botUiComponentProvider = ComponentProvider()

    /**
     * The whole state the rows render from. Assigning it also pushes the row list through the
     * differ, so callers only ever set this one property.
     */
    var data: Data = EmptyData()
        set(value) {
            // An empty previous list was just bound in full by the differ.
            val rebound = field.list.isNotEmpty()
            val viewerChanged = rebound && field.userId != value.userId
            // Rows bound before a channel's name was known show "#deleted-channel" until rebound.
            // The store re-snapshots names on any channel change anywhere, so rebind only the rows
            // that link a channel whose name actually changed.
            val renamed = if (rebound && !viewerChanged) {
                renamedChannelIds(field.channelNames, value.channelNames)
            } else {
                emptySet()
            }
            val newestGrew = field.channelId == value.channelId &&
                (value.list.newestMessage()?.id ?: 0L) > (field.list.newestMessage()?.id ?: 0L)
            // A spinner at the bottom means the list is paging back up to the present, not live.
            val pagingNewer = field.list.lastOrNull() is LoadingEntry
            if (field.channelId == value.channelId &&
                StoreStream.getMessagesLoader().hasTopPageUpdate(value.channelId)
            ) {
                captureVisibleMessageAnchor(field.list, value.list, evenIfUnmoved = false)
            } else if (newestGrew && pagingNewer) {
                // The list holds its place by the bottom row, here the spinner, which the new page
                // goes in above — it would follow the spinner down, land at the bottom again and
                // fetch the next page, over and over until the present. Hold a message instead.
                captureVisibleMessageAnchor(field.list, value.list, evenIfUnmoved = true)
            }
            val atBottom = StoreChat.InteractionState.getScrollState(layoutManager)
                .and(StoreChat.InteractionState.SCROLLED_BOTTOM) != 0
            // Several updates often land before the posted HandlerOfUpdates runs (a send's pending
            // row then its ack, a new message then the typing/unread churn behind it). The later
            // ones read a layout not yet redone for the earlier growth, so they see "not at bottom";
            // overwriting would cancel the stick, so the decision only latches on until it runs.
            if (stickToBottom && newestGrew && atBottom && !pagingNewer && !unreadLanding) pendingStickToBottom = true
            field = value
            setData(value.list)
            if (viewerChanged && itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            } else if (renamed.isNotEmpty()) {
                value.list.forEachIndexed { position, entry ->
                    if (entry.linksChannel(renamed)) notifyItemChanged(position)
                }
            }
        }

    /**
     * Whether a message that mentions the viewer paints its highlight background. Off for surfaces
     * such as pinned messages and search results, where every row would otherwise light up.
     */
    var mentionMeMessageLevelHighlighting: Boolean = true

    private val handlerOfTouches = HandlerOfTouches()
    private val handlerOfScrolls = HandlerOfScrolls()
    private val handlerOfUpdates = HandlerOfUpdates()

    private var isTouchedSinceLastJump: Boolean = false
    private var scrollToWithHighlight: ScrollToWithHighlight? = null
    private var pluginMessageRegistration: PluginRegistration? = null
    private var pendingScrollAnchor: ScrollAnchor? = null
    private var pausedItemAnimator: RecyclerView.ItemAnimator? = null
    private var pendingStickToBottom = false

    /**
     * The list sits where opening the channel put it (the unread divider, or the top of the newest
     * page) and keeps that place through later updates until the user touches it. Reaching the
     * bottom would ack the channel and dismiss the "new messages" bar before it was read.
     */
    private var unreadLanding = false
    private var atBottomBeforeResize = true

    private val resizeSettleHandler = Handler(Looper.getMainLooper())
    private val resizeSettle = Runnable {
        atBottomBeforeResize = StoreChat.InteractionState.getScrollState(layoutManager)
            .and(StoreChat.InteractionState.SCROLLED_BOTTOM) != 0
    }

    /**
     * A smooth keyboard-driven resize fires this listener once per animation frame. As the
     * viewport shrinks, fewer rows are needed to fill it, so the last row can drift into view
     * from reduced space alone — with no real scrolling. Re-deriving [atBottomBeforeResize] from
     * that on every frame turns it into a feedback loop that falsely flips to "at bottom" partway
     * through the animation and then hard-snaps there. Deferring the re-derivation until the burst
     * of layout changes goes quiet keeps the whole burst judged against the scroll state from
     * before it started.
     */
    private val handlerOfResize = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        val oldHeight = oldBottom - oldTop
        val newHeight = bottom - top
        if (stickToBottom && oldHeight != newHeight && itemCount > 0 && atBottomBeforeResize) {
            layoutManager?.scrollToPosition(itemCount - 1)
        }
        resizeSettleHandler.removeCallbacks(resizeSettle)
        resizeSettleHandler.postDelayed(resizeSettle, RESIZE_SETTLE_DELAY_MS)
    }

    private data class ScrollAnchor(val key: String, val offset: Int)

    private fun List<ChatListEntry>.newestMessage(): Message? {
        for (i in lastIndex downTo 0) {
            val message = this[i].highlightMessage ?: continue
            if (message.id > 0L) return message
        }
        return null
    }

    val layoutManager: LinearLayoutManager?
        get() = recycler.layoutManager as? LinearLayoutManager

    /**
     * Attachment, embed and component holders that message rows host inline, kept when a recycled
     * row needs fewer of them so the next row can take one instead of inflating (an attachment
     * view costs ~10 ms). See [WidgetChatListAdapterItemMessage].
     */
    private val accessoryPool = HashMap<Int, ArrayDeque<MGRecyclerViewHolder<WidgetChatListAdapter, ChatListEntry>>>()

    internal fun obtainAccessory(parent: ViewGroup, viewType: Int): MGRecyclerViewHolder<WidgetChatListAdapter, ChatListEntry> =
        accessoryPool[viewType]?.removeLastOrNull() ?: onCreateViewHolder(parent, viewType)

    internal fun recycleAccessory(viewType: Int, holder: MGRecyclerViewHolder<WidgetChatListAdapter, ChatListEntry>) {
        val pool = accessoryPool.getOrPut(viewType, ::ArrayDeque)
        if (pool.size < ACCESSORY_POOL_SIZE_PER_TYPE) pool.addLast(holder)
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): MGRecyclerViewHolder<WidgetChatListAdapter, ChatListEntry> = when (viewType) {
        ChatListEntry.MESSAGE, ChatListEntry.REPLY ->
            WidgetChatListAdapterItemMessage(R.layout.widget_chat_list_adapter_item_text, this)
        ChatListEntry.MESSAGE_MINIMAL ->
            WidgetChatListAdapterItemMessage(R.layout.widget_chat_list_adapter_item_minimal, this)
        ChatListEntry.LOAD_INDICATOR ->
            WidgetChatListItem(R.layout.widget_chat_list_adapter_item_loading, this)
        ChatListEntry.START_OF_CHAT -> WidgetChatListAdapterItemStart(this)
        ChatListEntry.REACTIONS -> WidgetChatListAdapterItemReactions(this)
        ChatListEntry.SYSTEM_MESSAGE -> WidgetChatListAdapterItemSystemMessage(this)
        ChatListEntry.UPLOAD_STATUS -> WidgetChatListAdapterItemUploadProgress(this)
        ChatListEntry.SPACER ->
            WidgetChatListItem(R.layout.widget_chat_list_adapter_item_spacer, this)
        ChatListEntry.NEW_MESSAGES -> WidgetChatListAdapterItemNewMessages(this)
        ChatListEntry.TIMESTAMP -> WidgetChatListAdapterItemTimestamp(this)
        ChatListEntry.BLOCKED_MESSAGES -> WidgetChatListAdapterItemBlocked(this)
        ChatListEntry.SEARCH_RESULT_COUNT -> WidgetChatListAdapterItemSearchResultCount(this)
        ChatListEntry.SEARCH_SPOILER_RESULT -> WidgetChatListAdapterItemSearchSpoiler(this)
        ChatListEntry.SEARCH_INDEXING ->
            MGRecyclerViewHolder(R.layout.widget_chat_list_adapter_item_search_indexing, this)
        ChatListEntry.SEARCH_EMPTY ->
            MGRecyclerViewHolder(R.layout.widget_chat_list_adapter_item_search_empty, this)
        ChatListEntry.SEARCH_ERROR ->
            MGRecyclerViewHolder(R.layout.widget_chat_list_adapter_item_search_error, this)
        ChatListEntry.DIVIDER ->
            MGRecyclerViewHolder(R.layout.widget_chat_list_adapter_item_divider, this)
        ChatListEntry.EMPTY_PINS -> WidgetChatListAdapterItemEmptyPins(this)
        ChatListEntry.MESSAGE_HEADER -> WidgetChatListAdapterItemMessageHeader(this)
        ChatListEntry.MENTION_FOOTER -> WidgetChatListAdapterItemMentionFooter(this)
        ChatListEntry.CALL_MESSAGE -> WidgetChatListAdapterItemCallMessage(this)
        ChatListEntry.MESSAGE_FAILED ->
            WidgetChatListAdapterItemMessage(R.layout.widget_chat_list_adapter_item_failed, this)
        ChatListEntry.MESSAGE_EMBED -> WidgetChatListAdapterItemEmbed(this)
        ChatListEntry.GAME_INVITE -> WidgetChatListAdapterItemGameInvite(this)
        ChatListEntry.SPOTIFY_LISTEN_TOGETHER -> WidgetChatListAdapterItemSpotifyListenTogether(this)
        ChatListEntry.INVITE -> WidgetChatListAdapterItemInvite(this)
        ChatListEntry.GUILD_WELCOME -> WidgetChatListAdapterItemGuildWelcome(this)
        ChatListEntry.GIFT -> WidgetChatListAdapterItemGift(this)
        ChatListEntry.MESSAGE_ATTACHMENT -> WidgetChatListAdapterItemAttachment(this)
        ChatListEntry.START_OF_PRIVATE_CHAT -> WidgetChatListAdapterItemPrivateChannelStart(this)
        ChatListEntry.GUILD_TEMPLATE -> WidgetChatListAdapterItemGuildTemplate(this)
        ChatListEntry.STICKER -> WidgetChatListAdapterItemSticker(this)
        ChatListEntry.APPLICATION_COMMAND -> WidgetChatListAdapterItemApplicationCommand(this)
        ChatListEntry.EPHEMERAL_MESSAGE -> WidgetChatListAdapterItemEphemeralMessage(this)
        ChatListEntry.THREAD_EMBED -> WidgetChatListAdapterItemThreadEmbed(this)
        ChatListEntry.BOT_UI_COMPONENT -> WidgetChatListAdapterItemBotComponentRow(this)
        ChatListEntry.THREAD_DRAFT_FORM -> WidgetChatListAdapterItemThreadDraftForm(this)
        ChatListEntry.GUILD_INVITE_REMINDER -> WidgetChatListAdapterItemGuildInviteReminder(this)
        ChatListEntry.STAGE_INVITE -> WidgetChatListAdapterItemStageInvite(this)
        ChatListEntry.THREAD_STARTER_DIVIDER ->
            MGRecyclerViewHolder(R.layout.widget_chat_list_adapter_item_thread_starter_divider, this)
        ChatListEntry.STICKER_GREET -> WidgetChatListAdapterItemStickerGreet(this)
        ChatListEntry.STICKER_GREET_COMPACT -> WidgetChatListAdapterItemStickerGreetCompact(this)
        ChatListEntry.GUILD_SCHEDULED_EVENT_INVITE ->
            WidgetChatListAdapterItemGuildScheduledEventInvite(this)
        ChatListEntry.AUTOMOD_BLOCKED -> WidgetChatListAdapterItemAutoModBlocked(this)
        ChatListEntry.AUTOMOD_SYSTEM_MESSAGE -> WidgetChatListAdapterItemAutoModSystemMessageEmbed(this)
        ChatListEntry.FORWARDED_MESSAGE -> WidgetChatListAdapterItemForwardedMessage(this)
        ChatListEntry.MEDIA_MOSAIC -> WidgetChatListAdapterItemMediaMosaic(this)
        ChatListEntry.APPLICATION_LINK -> WidgetChatListAdapterItemApplicationLink(this)
        ChatListEntry.SHARED_CLIENT_THEME -> WidgetChatListAdapterItemSharedClientTheme(this)
        ChatListEntry.ACTIVITY_MESSAGE -> WidgetChatListAdapterItemActivity(this)
        ChatListEntry.POLL -> WidgetChatListAdapterItemPoll(this)
        else -> throw invalidViewTypeException(viewType)
    }

    override fun onViewRecycled(holder: MGRecyclerViewHolder<*, ChatListEntry>) {
        super.onViewRecycled(holder)
        (holder as? WidgetChatListAdapterItemMessage)?.releaseAccessories()
    }

    // region lifecycle

    /**
     * Installs the touch, scroll and update handlers. Called from the host's `onResume`, because
     * the handlers publish into a store and must not keep doing so while the screen is away.
     */
    fun setHandlers() {
        if (pluginMessageRegistration == null) {
            pluginMessageRegistration = PluginUiRegistry.addMessageListener {
                recycler.post(::notifyDataSetChanged)
            }
        }
        setOnUpdated { _, _ ->
            restorePendingScrollAnchor()
            // Placed before the rows are first laid out, not from a posted pass after: rows drawn at
            // the bottom first would visibly jump, and could ack the channel in between.
            if (stickToBottom && (data.channelId != handlerOfUpdates.channelId || (unreadLanding && !isTouchedSinceLastJump))) {
                ScrollToWithHighlight(this, 0L, autoStart = false) {}.placeNow()
            }
            recycler.removeCallbacks(handlerOfUpdates)
            recycler.post(handlerOfUpdates)
            recycler.setOnTouchListener(handlerOfTouches)
            recycler.removeOnScrollListener(handlerOfScrolls)
            recycler.addOnScrollListener(handlerOfScrolls)
            recycler.removeOnLayoutChangeListener(handlerOfResize)
            recycler.addOnLayoutChangeListener(handlerOfResize)
        }
    }

    private fun captureVisibleMessageAnchor(
        oldList: List<ChatListEntry>,
        newList: List<ChatListEntry>,
        evenIfUnmoved: Boolean,
    ) {
        val layout = layoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        val last = layout.findLastVisibleItemPosition()
        if (first < 0) return
        // Anchored on the row rather than its message: one message spans several rows (text,
        // attachments, reactions), and restoring to its first row jumped by the rows above.
        for (position in first..last) {
            val entry = oldList.getOrNull(position) ?: continue
            if ((entry.highlightMessage?.id ?: 0L) <= 0L) continue
            val newPosition = newList.indexOfFirst { it.key == entry.key }
            if (newPosition < 0 || (newPosition == position && !evenIfUnmoved)) continue
            val view = layout.findViewByPosition(position) ?: continue
            pendingScrollAnchor = ScrollAnchor(
                entry.key,
                layout.getDecoratedTop(view) - recycler.paddingTop,
            )
            if (pausedItemAnimator == null) {
                pausedItemAnimator = recycler.itemAnimator
                recycler.itemAnimator = null
            }
            return
        }
    }

    private fun restorePendingScrollAnchor() {
        val anchor = pendingScrollAnchor ?: return
        pendingScrollAnchor = null
        val position = data.list.indexOfFirst { it.key == anchor.key }
        if (position >= 0) {
            layoutManager?.scrollToPositionWithOffset(position, anchor.offset)
        }
        val animator = pausedItemAnimator ?: return
        pausedItemAnimator = null
        recycler.post { recycler.itemAnimator = animator }
    }

    /**
     * Detaches everything [setHandlers] installed and publishes a final interaction state with a
     * null layout manager, which reads as "no position known" rather than "scrolled to the top" —
     * the difference between the loader idling and the loader paginating into a dead screen.
     */
    fun disposeHandlers() {
        pluginMessageRegistration?.unregister()
        pluginMessageRegistration = null
        setOnUpdated { _, _ -> }
        recycler.removeCallbacks(handlerOfUpdates)
        recycler.setOnTouchListener(null)
        recycler.removeOnScrollListener(handlerOfScrolls)
        recycler.removeOnLayoutChangeListener(handlerOfResize)
        resizeSettleHandler.removeCallbacks(resizeSettle)
        eventHandler.onInteractionStateUpdated(
            StoreChat.InteractionState(data.channelId, 0L, isTouchedSinceLastJump, null),
        )
    }

    /** Forwards to every bound row that cares, so inline players stop with the screen. */
    fun onPause() = forEachVisibleLifecycleListener(FragmentLifecycleListener::onPause)

    fun onResume() = forEachVisibleLifecycleListener(FragmentLifecycleListener::onResume)

    private fun forEachVisibleLifecycleListener(action: (FragmentLifecycleListener) -> Unit) {
        repeat(recycler.childCount) { index ->
            val holder = recycler.getChildViewHolder(recycler.getChildAt(index))
            if (holder is FragmentLifecycleListener) action(holder)
        }
    }

    // endregion

    // region jump to message

    /**
     * Scrolls to [messageId], flashes it, then calls [onCompleted].
     *
     * A jump that is already running for a real message wins over a later "jump to newest"
     * (`messageId <= 0`) request: the newest-message scroll is issued on every channel change and
     * would otherwise cancel the jump the user explicitly asked for.
     */
    fun scrollToMessageId(messageId: Long, onCompleted: () -> Unit) {
        val supersededByJump = scrollToWithHighlight.let { it != null && it.messageId > 0L } &&
            messageId <= 0L
        // An unread landing re-issued by a later load (the first fetch after connecting, or the
        // reload after a reconnect) must not drag back a list the user has since moved.
        if (supersededByJump || (messageId == 0L && isTouchedSinceLastJump)) {
            onCompleted()
            return
        }
        isTouchedSinceLastJump = false
        unreadLanding = messageId == 0L
        // A fling still running would keep dragging the list away while the jump pulls it back.
        recycler.stopScroll()
        scrollToWithHighlight?.cancel()
        scrollToWithHighlight = ScrollToWithHighlight(this, messageId) {
            scrollToWithHighlight = null
            publishInteractionState()
            onCompleted()
        }
    }

    // endregion

    // region event fan-out
    // The rows know their own entry but not the surrounding channel/guild/viewer, so the adapter
    // completes each callback from `data` before handing it to the host's EventHandler.

    fun onQuickAddReactionClicked(messageId: Long) {
        eventHandler.onQuickAddReactionClicked(data.guildId, data.userId, data.channelId, messageId)
    }

    /** [burst]: the chip tapped is the emoji's super reactions. */
    fun onReactionClicked(messageId: Long, reaction: MessageReaction, canAddReactions: Boolean, burst: Boolean = false) {
        eventHandler.onReactionClicked(
            data.guildId,
            data.userId,
            data.channelId,
            messageId,
            reaction,
            canAddReactions,
            burst,
        )
    }

    fun onReactionLongClicked(messageId: Long, reaction: MessageReaction, burst: Boolean = false) {
        eventHandler.onReactionLongClicked(data.guildId, data.channelId, messageId, reaction, burst)
    }

    fun onBotUiComponentClicked(
        applicationId: Long,
        messageId: Long,
        messageFlags: Long?,
        componentIndex: Int,
        customId: String?,
        values: List<String>?,
        componentType: ComponentType = ComponentType.BUTTON,
    ) {
        eventHandler.onBotUiComponentClicked(
            applicationId,
            data.guild?.id,
            data.channelId,
            messageId,
            messageFlags,
            componentIndex,
            customId,
            values,
            componentType,
        )
    }

    fun onRoleSubscriptionPurchaseSystemMessageClicked(roleSubscriptionListingId: Long, messageId: Long) {
        eventHandler.onRoleSubscriptionPurchaseTierClick(
            roleSubscriptionListingId,
            data.guildId,
            data.userId,
            data.channelId,
            messageId,
        )
    }

    fun onShareButtonClick(
        guildEvent: GuildScheduledEvent,
        weakContext: WeakReference<Context>,
        weakFragment: WeakReference<AppFragment>,
    ) = eventHandler.onShareButtonClick(guildEvent, weakContext, weakFragment)

    fun onStickerClicked(message: Message, sticker: BaseSticker) =
        eventHandler.onStickerClicked(message, sticker)

    fun onThreadClicked(channel: Channel) = eventHandler.onThreadClicked(channel)

    fun onThreadLongClicked(channel: Channel) = eventHandler.onThreadLongClicked(channel)

    fun onUserActivityAction(
        authorId: Long,
        messageId: Long,
        messageActivityType: MessageActivityType,
        activity: Activity,
        application: Application,
    ) = eventHandler.onUserActivityAction(
        authorId,
        data.channelId,
        messageId,
        messageActivityType,
        activity,
        application,
    )

    // endregion

    /**
     * Publishes where the list is now. [WidgetChatListModel.newestKnownMessageId] is only available
     * on the real model — the pins and search surfaces use a different [Data] and report 0, which
     * reads as "nothing newer to load".
     */
    private fun publishInteractionState() {
        val newestKnownMessageId = (data as? WidgetChatListModel)?.newestKnownMessageId ?: 0L
        eventHandler.onInteractionStateUpdated(
            StoreChat.InteractionState(
                data.channelId,
                newestKnownMessageId,
                isTouchedSinceLastJump,
                layoutManager,
            ),
        )
    }

    /** Everything the rows need that is not carried by the row itself. */
    interface Data {
        val channelId: Long
        val channelNames: Map<Long, String>
        val guild: Guild?
        val guildId: Long
        val list: List<ChatListEntry>
        val myRoleIds: Set<Long>
        val newMessagesMarkerMessageId: Long
        val oldestMessageId: Long
        val userId: Long

        /** False on read-only surfaces (pins, search) where tapping a spoiler must not reveal it. */
        val isSpoilerClickAllowed: Boolean
    }

    /** What the adapter renders before its first real assignment. */
    private class EmptyData : Data {
        override val channelId: Long = 0L
        override val channelNames: Map<Long, String> = emptyMap()
        override val guild: Guild? = null
        override val guildId: Long = 0L
        override val list: List<ChatListEntry> = emptyList()
        override val myRoleIds: Set<Long> = emptySet()
        override val newMessagesMarkerMessageId: Long = 0L
        override val oldestMessageId: Long = 0L
        override val userId: Long = 0L
        override val isSpoilerClickAllowed: Boolean = false
    }

    /**
     * Everything a chat row can ask its host to do.
     *
     * Every member has a no-op default so a surface implements only what it supports — the pinned
     * messages list, for instance, wires long-press and unpin but nothing about threads.
     */
    interface EventHandler {
        fun onBotUiComponentClicked(
            applicationId: Long,
            guildId: Long?,
            channelId: Long,
            messageId: Long,
            messageFlags: Long?,
            componentIndex: Int,
            customId: String?,
            values: List<String>?,
            componentType: ComponentType,
        ) = Unit

        fun onGuildStreamClicked(channelId: Long, ownerId: Long) = Unit

        fun onCallMessageClicked(voiceChannelId: Long, callStatus: WidgetChatListAdapterItemCallMessage.CallStatus) = Unit

        fun onCommandClicked(
            interactionId: Long,
            guildId: Long?,
            channelId: Long,
            messageId: Long,
            interactionUserId: Long,
            applicationId: Long,
            messageNonce: String?,
        ) = Unit

        fun onDismissClicked(message: Message) = Unit

        fun onDismissLocalMessageClicked(message: Message) = Unit

        fun onInteractionStateUpdated(interactionState: StoreChat.InteractionState) = Unit

        fun onListClicked() = Unit

        /** A spoiler-channel search hit, still covered, was tapped to show it. */
        fun onSearchSpoilerClicked(messageId: Long) = Unit

        fun onMessageAuthorAvatarClicked(message: Message, guildId: Long) = Unit

        fun onMessageAuthorLongClicked(message: Message, guildId: Long?) = Unit

        fun onMessageAuthorNameClicked(message: Message, guildId: Long) = Unit

        fun onMessageBlockedGroupClicked(message: Message) = Unit

        fun onMessageClicked(message: Message, isThreadStarterMessage: Boolean) = Unit

        fun onMessageClicked(message: Message, isThreadStarterMessage: Boolean, anchor: View?) =
            onMessageClicked(message, isThreadStarterMessage)

        fun onMessageLongClicked(
            message: Message,
            formattedMessage: CharSequence,
            isThreadStarterMessage: Boolean,
        ) = Unit

        /** A long press on one image, video or file: the message actions, plus a copy of that media's link. */
        fun onMediaLongClicked(message: Message, mediaUrl: String?, isThreadStarterMessage: Boolean) =
            onMessageLongClicked(message, message.content.orEmpty(), isThreadStarterMessage)

        fun onOldestMessageId(channelId: Long, oldestMessageId: Long) = Unit

        fun onOpenPinsClicked(message: Message) = Unit

        fun onQuickAddReactionClicked(guildId: Long, myUserId: Long, channelId: Long, messageId: Long) = Unit

        fun onQuickDownloadClicked(uri: Uri, fileName: String): Boolean = false

        fun onReactionClicked(
            guildId: Long,
            myUserId: Long,
            channelId: Long,
            messageId: Long,
            reaction: MessageReaction,
            canAddReactions: Boolean,
            burst: Boolean = false,
        ) = Unit

        /** With [burst], the long press was on the emoji's super reaction chip. */
        fun onReactionLongClicked(
            guildId: Long,
            channelId: Long,
            messageId: Long,
            reaction: MessageReaction,
            burst: Boolean = false,
        ) = Unit

        fun onReportIssueWithAutoMod(context: Context, message: Message) = Unit

        fun onAutoModIncidentActions(guildId: Long, messageId: Long) = Unit

        fun onAutoModUserActions(message: Message, guildId: Long) = Unit

        fun onRoleSubscriptionPurchaseTierClick(
            roleSubscriptionListingId: Long,
            guildId: Long,
            userId: Long,
            channelId: Long,
            messageId: Long,
        ) = Unit

        fun onSendGreetMessageClicked(channelId: Long, channelType: Int, sticker: Sticker) = Unit

        fun onShareButtonClick(
            guildEvent: GuildScheduledEvent,
            weakContext: WeakReference<Context>,
            weakFragment: WeakReference<AppFragment>,
        ) = Unit

        fun onStickerClicked(message: Message, sticker: BaseSticker) = Unit

        fun onSystemMessageCtaClicked(message: Message, channel: Channel, sticker: BaseSticker) = Unit

        fun onThreadClicked(channel: Channel) = Unit

        fun onThreadLongClicked(channel: Channel) = Unit

        fun onUrlLongClicked(url: String) = Unit

        fun onUserActivityAction(
            authorId: Long,
            channelId: Long,
            messageId: Long,
            messageActivityType: MessageActivityType,
            activity: Activity,
            application: Application,
        ) = Unit

        fun onUserMentionClicked(userId: Long, channelId: Long, guildId: Long) = Unit
    }

    /** Republishes the interaction state whenever the scroll settles or the channel changes. */
    private inner class HandlerOfScrolls : RecyclerView.OnScrollListener() {
        private var channelId: Long = 0L
        private var scrollState: Int = 0
        private var positionState: Int = Int.MIN_VALUE

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            val next = StoreChat.InteractionState.getScrollState(layoutManager)
            // atBottomBeforeResize otherwise only refreshes from a resize event, so a plain touch
            // scroll away from the bottom (no resize involved) left it stuck at whatever it was
            // from the last resize — often its `true` initial value — and the next keyboard-driven
            // resize would then wrongly snap back to the newest message.
            atBottomBeforeResize = (next and StoreChat.InteractionState.SCROLLED_BOTTOM) != 0
            if (next != positionState) {
                positionState = next
                publishInteractionState()
            }
        }

        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            super.onScrollStateChanged(recyclerView, newState)
            if (scrollState != newState || data.channelId != channelId) {
                scrollState = newState
                channelId = data.channelId
                publishInteractionState()
            }
        }
    }

    /**
     * Records the first drag since the last jump — until then the list is where the app put it, not
     * where the user put it, and edge-triggered pagination stays disabled. Also turns a tap
     * anywhere on the list into `onListClicked`, which is how the chat overlay dismisses itself.
     */
    private inner class HandlerOfTouches : View.OnTouchListener {
        private val tapGestureDetector = GestureDetector(
            recycler.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    eventHandler.onListClicked()
                    return super.onSingleTapUp(e)
                }
            },
        )

        override fun onTouch(v: View?, event: MotionEvent?): Boolean {
            val isMove = event?.action == MotionEvent.ACTION_MOVE
            if (!isTouchedSinceLastJump && isMove) {
                isTouchedSinceLastJump = true
                unreadLanding = false
                publishInteractionState()
            }
            return event != null && tapGestureDetector.onTouchEvent(event)
        }
    }

    /**
     * Runs once per list update, off the diff callback.
     *
     * Switching channel — including the first bind after process start — re-pins the list to the
     * unread marker (or newest if caught up) and clears the touched flag; a new oldest message is
     * reported so the host can prefetch further back.
     */
    private inner class HandlerOfUpdates : Runnable {
        var channelId: Long = 0L
        private var oldestMessageId: Long = 0L

        override fun run() {
            if (channelId != data.channelId) {
                channelId = data.channelId
                // Before the jump: a drag in the previous channel must not cancel this one's landing.
                isTouchedSinceLastJump = false
                if (stickToBottom) scrollToMessageId(0L) {}
                else layoutManager?.scrollToPositionWithOffset(0, 0)
                pendingStickToBottom = false
            } else if (unreadLanding && scrollToWithHighlight == null) {
                // The cached rows, the fresh page and any reload each land again; a landing already
                // in place is left alone.
                scrollToMessageId(0L) {}
            } else if (pendingStickToBottom) {
                pendingStickToBottom = false
                val last = data.list.lastIndex
                if (last >= 0) layoutManager?.scrollToPosition(last)
            }
            if (oldestMessageId != data.oldestMessageId) {
                oldestMessageId = data.oldestMessageId
                eventHandler.onOldestMessageId(channelId, oldestMessageId)
            }
            publishInteractionState()
        }
    }

    /**
     * One jump attempt, rescheduled until the target row is both present and laid out.
     *
     * The row may not exist yet (the page containing it is still loading) and, even once it does,
     * `findViewByPosition` returns null until the layout pass runs — hence retrying rather than
     * scrolling once and hoping.
     */
    private class ScrollToWithHighlight(
        private val adapter: WidgetChatListAdapter,
        val messageId: Long,
        autoStart: Boolean = true,
        private val onCompleted: () -> Unit,
    ) : Runnable {
        private var attempts: Int = 0

        init {
            if (autoStart) adapter.recycler.post(this)
        }

        /** Sets where the next layout lands, from whatever rows are bound now (cached ones included). */
        fun placeNow() {
            val index = adapter.data.list.newMessageEntryIndex()
            if (index >= 0) adapter.layoutManager?.scrollToPositionWithOffset(index, offsetFor(index))
        }

        /**
         * More is unread than the newest page holds, so the divider is not loaded: land with the
         * page's oldest message at the top, one row below the older-page spinner so the landing
         * itself does not fetch history, and short of the bottom so the "new messages" bar stays.
         */
        private fun landsOnPageTop(index: Int): Boolean {
            val entries = adapter.data.list
            return messageId == SCROLL_TO_UNREAD && entries.getOrNull(index) !is NewMessagesEntry && index < entries.lastIndex
        }

        private fun offsetFor(index: Int): Int = if (landsOnPageTop(index)) 0 else (adapter.recycler.height / 2f).toInt()

        fun cancel() {
            adapter.recycler.removeCallbacks(this)
        }

        override fun run() {
            val model = adapter.data as? WidgetChatListModel
            if (model != null && model.isLoadingMessages) {
                adapter.recycler.postDelayed(this, RETRY_DELAY_MS)
                return
            }
            val index = adapter.data.list.newMessageEntryIndex()
            if (index < 0) {
                scheduleRetry()
                return
            }
            val layoutManager = adapter.layoutManager
            val entries = adapter.data.list
            val landsOnPageTop = landsOnPageTop(index)
            // The unread landing is issued again when a fresh page replaces the cached one; once its
            // row is already on screen, re-centring it only makes the list jump.
            if (messageId == SCROLL_TO_UNREAD && !landsOnPageTop && layoutManager != null &&
                !adapter.recycler.hasPendingAdapterUpdates() &&
                index in layoutManager.findFirstCompletelyVisibleItemPosition()..layoutManager.findLastCompletelyVisibleItemPosition()
            ) {
                onCompleted()
                return
            }
            val offset = offsetFor(index)
            // The layout manager's scroll does not stop a fling; one that started while this
            // attempt waited would otherwise fight every retry.
            adapter.recycler.stopScroll()
            layoutManager?.scrollToPositionWithOffset(index, offset)
            val view = layoutManager?.findViewByPosition(index)
            if (view == null) {
                scheduleRetry()
                return
            }
            // The unread divider is its own affordance; flashing it as well would be noise.
            val landedOnDivider = index < adapter.data.list.size &&
                adapter.data.list[index] is NewMessagesEntry
            // An unread landing is a place to start reading, not a message to point at.
            if (!landedOnDivider && messageId != SCROLL_TO_UNREAD) {
                // A message spans several rows (text, then each attachment, embed, reaction bar...);
                // flash every one of them, not only the first.
                val list = adapter.data.list
                val highlightedId = list.getOrNull(index)?.highlightMessage?.id
                var position = index
                do {
                    layoutManager.findViewByPosition(position)?.animateHighlight()
                    position++
                } while (highlightedId != null && list.getOrNull(position)?.highlightMessage?.id == highlightedId)
            }
            onCompleted()
        }

        private fun scheduleRetry() {
            if (attempts >= MAX_ATTEMPTS) {
                onCompleted()
                return
            }
            attempts++
            adapter.recycler.postDelayed(this, RETRY_DELAY_MS)
        }

        private fun View.animateHighlight() {
            setBackgroundResource(R.drawable.drawable_bg_highlight)
            (background as? TransitionDrawable)?.let { transition ->
                transition.startTransition(HIGHLIGHT_FADE_IN_MS)
                postDelayed({ transition.reverseTransition(HIGHLIGHT_FADE_OUT_MS) }, HIGHLIGHT_HOLD_MS)
            }
        }

        /**
         * The row to land on.
         *
         * `0` means "wherever the unread marker is"; `1` means "the newest message". Otherwise the
         * first row at or older than [messageId] is used, since the exact message may have been
         * deleted. If the run lands next to the unread divider for the same message, the divider
         * wins so the user sees the boundary rather than the message under it.
         */
        private fun List<ChatListEntry>.newMessageEntryIndex(): Int {
            if (messageId == SCROLL_TO_NEWEST) return lastIndex
            val isScrollToUnread = messageId == SCROLL_TO_UNREAD
            val targetId = if (isScrollToUnread) {
                adapter.data.newMessagesMarkerMessageId.takeIf { it > 0L } ?: return lastIndex
            } else {
                messageId
            }
            if (targetId <= 0L) return -1

            val unreadDivider = indexOfFirst { it is NewMessagesEntry && it.messageId == targetId }
            if (unreadDivider >= 0) return unreadDivider
            var index = indexOfFirst { it is MessageEntry && it.message.id >= targetId }
            if (index < 0 && isScrollToUnread) {
                val back = findBestNewMessagesPosition(lastIndex)
                index = if (back < 0) lastIndex else (lastIndex - back).coerceAtLeast(0)
            }
            return index
        }

        private companion object {
            private const val MAX_ATTEMPTS = 20
            private const val RETRY_DELAY_MS = 100L
            private const val HIGHLIGHT_FADE_IN_MS = 500
            private const val HIGHLIGHT_HOLD_MS = 1_000L
            private const val HIGHLIGHT_FADE_OUT_MS = 500

            /** Mirrors `StoreMessagesLoader.SCROLL_TO_LAST_UNREAD`. */
            private const val SCROLL_TO_UNREAD = 0L

            /** Mirrors `StoreMessagesLoader.SCROLL_TO_LATEST`. */
            private const val SCROLL_TO_NEWEST = 1L
        }
    }

    companion object {
        private const val ACCESSORY_POOL_SIZE_PER_TYPE = 8
        private const val NEW_MESSAGES_MIN_SCROLLBACK_COUNT = 10
        private const val NEW_MESSAGES_MAX_SCROLLBACK_COUNT = 30

        /** Longer than the gap between consecutive frames of a resize animation (~16ms), short
         * enough to feel instant once the resize actually settles. */
        private const val RESIZE_SETTLE_DELAY_MS = 120L

        /**
         * Where to land when the unread marker is not in the loaded window.
         *
         * Fewer than ten rows behind: everything fits on screen, so land at the newest message
         * (`-1` reads as "no row", which leaves the list where it already is). Between ten and
         * thirty: land on the oldest loaded row. Beyond thirty: land thirty rows back, far enough
         * to feel like "where you left off" without scrolling through unbounded history.
         */
        internal fun findBestNewMessagesPosition(numKnownMessages: Int): Int = when {
            numKnownMessages in -1 until NEW_MESSAGES_MIN_SCROLLBACK_COUNT -> -1
            numKnownMessages < NEW_MESSAGES_MIN_SCROLLBACK_COUNT -> NEW_MESSAGES_MAX_SCROLLBACK_COUNT
            numKnownMessages >= NEW_MESSAGES_MAX_SCROLLBACK_COUNT -> NEW_MESSAGES_MAX_SCROLLBACK_COUNT
            else -> numKnownMessages
        }

        private val CHANNEL_LINK = Regex("<#(\\d+)>")

        /** Channels whose display name differs between two snapshots, including added and removed ones. */
        internal fun renamedChannelIds(old: Map<Long, String>, new: Map<Long, String>): Set<Long> {
            if (old === new) return emptySet()
            val ids = HashSet<Long>()
            new.forEach { (id, name) -> if (old[id] != name) ids += id }
            old.keys.forEach { id -> if (id !in new) ids += id }
            return ids
        }

        /**
         * Whether this row renders a link to one of [channelIds]. Every channel link is a `<#id>`
         * token in the text of the row's message, its reply preview or a forwarded snapshot.
         */
        internal fun ChatListEntry.linksChannel(channelIds: Set<Long>): Boolean {
            val message = highlightMessage ?: (this as? ForwardedMessageEntry)?.parentMessage ?: return false
            return message.content.linksChannel(channelIds) ||
                message.embeds.linksChannel(channelIds) ||
                message.referencedMessage?.let { it.content.linksChannel(channelIds) || it.embeds.linksChannel(channelIds) } == true ||
                message.messageSnapshots.orEmpty().any {
                    it.message.content.linksChannel(channelIds) || it.message.embeds.linksChannel(channelIds)
                }
        }

        private fun List<MessageEmbed>?.linksChannel(channelIds: Set<Long>): Boolean = orEmpty().any { embed ->
            embed.title.linksChannel(channelIds) ||
                embed.description.linksChannel(channelIds) ||
                embed.footer?.text.linksChannel(channelIds) ||
                embed.fields.orEmpty().any { it.name.linksChannel(channelIds) || it.value.linksChannel(channelIds) }
        }

        private fun String?.linksChannel(channelIds: Set<Long>): Boolean =
            this != null && "<#" in this &&
                CHANNEL_LINK.findAll(this).any { it.groupValues[1].toLongOrNull() in channelIds }
    }
}
