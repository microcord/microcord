package com.discord.stores

import com.discord.api.channel.Channel
import com.discord.api.channel.isArchivedThread
import com.discord.api.channel.isGuildForumPost
import com.discord.api.channel.isManaged
import com.discord.api.channel.isTextOrVoiceChannel
import com.discord.api.channel.isThread
import com.discord.api.channel.isThreadOnlyChannel
import com.discord.models.domain.ModelPayload
import com.discord.api.channel.ChannelPinsUpdate
import com.discord.api.notification.ReadStateFlags
import com.discord.api.notification.ReadStateTypes
import com.discord.models.domain.ModelReadState
import com.discord.models.message.Message
import com.discord.restapi.RestAPIParams
import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.message.MessageUtils
import com.discord.utilities.persister.Persister
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.leadingEdgeThrottle
import com.discord.utilities.rx.takeSingleUntilTimeout
import com.discord.utilities.time.Clock
import com.discord.utilities.time.TimeUtils
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import rx.Observable
import rx.Subscription

/**
 * The per-channel read marker: which message the server believes the user has read.
 *
 * This is a *ledger*, not a fire-and-forget call. Three properties follow from that and drive the
 * whole design:
 *
 * * **Local first.** [updateAcks] moves the marker as soon as the decision is made, and the REST
 *   call follows. The badge therefore clears immediately and stays cleared if the request fails.
 * * **Batched.** Scrolling a channel produces a continuous stream of "the newest visible message
 *   is X"; [postPendingAck] debounces those into one request per settled position and drops
 *   [PendingAck.EMPTY], the sentinel meaning "nothing to ack".
 * * **Locked acks win.** A manual "mark unread" writes an [Ack] with [Ack.isLockedAck] set; the
 *   automatic pipeline refuses to overwrite it, so the channel stays unread until the user opens
 *   it again. That is the guard that makes mark-unread survive the very next scroll event.
 *
 * Threads add a fourth rule: a thread the user has not joined cannot be acked at all, and acking
 * it anyway would create a read state the server discards. [ThreadAckState] gates every write.
 */
class StoreMessageAck @JvmOverloads constructor(
    private val dispatcher: Dispatcher,
    private val observationDeck: ObservationDeck,
    private val storeChannels: StoreChannels,
    private val storeMessages: StoreMessages,
    private val storeMessagesMostRecent: StoreMessagesMostRecent,
    private val storeThreadsActiveJoined: StoreThreadsActiveJoined,
    private val storeThreadsActive: StoreThreadsActive,
    private val storeGuilds: StoreGuilds,
    private val clock: Clock,
    private val meId: () -> Long,
    /** Posts the ack. `StoreStream` owns the REST client, so the call is injected. */
    private val ackRequest: (AckRequest) -> Unit,
    /**
     * Folds newly-unread messages into the mention counter and returns the resulting count.
     *
     * Wired to `StoreMentions.processMarkUnread`; defaulted so this store is usable standalone.
     */
    private val processMarkUnread: (channelId: Long, messagesAfter: List<Message>) -> Int = { _, _ -> 0 },
    /** Mentions currently badged for a channel. Wired to `StoreMentions.getUnreadMentionCount`. */
    private val getMentionCount: (channelId: Long) -> Int = { 0 },
    /** Posts the pin ack. Injected for the same reason as [ackRequest]. */
    private val pinAckRequest: (channelId: Long) -> Unit = {},
    /** Posts a bulk ack, already split into endpoint-sized chunks. */
    private val bulkAckRequest: (List<List<BulkAckEntry>>) -> Unit = {},
    /**
     * Moves a guild's scheduled-event marker to its newest event and returns that id, or null when
     * already read. Wired to `StoreGuildScheduledEvents.localAckGuildEvents`.
     */
    private val ackGuildEventsLocally: (guildId: Long) -> Long? = { null },
) : StoreV2() {

    /**
     * One channel's read marker.
     *
     * [viewed] distinguishes "the user actually looked at this" from a marker written by
     * hydration or by sending a message; [isLockedAck] is the mark-unread flag described above.
     */
    data class Ack(
        val messageId: Long,
        val viewed: Boolean,
        val isLockedAck: Boolean,
        /** Last classification bits the server is known to hold, so they are only resent on change. */
        val flags: Int = 0,
        /** Days since the Discord epoch, echoed back so the server can age out read states. */
        val lastViewed: Int = 0,
        val ackPinTimestampMs: Long = 0L,
    ) {
        constructor(readState: ModelReadState?, viewed: Boolean, isLockedAck: Boolean) :
            this(
                readState?.lastMessageId ?: 0L,
                viewed,
                isLockedAck,
                readState?.flags ?: 0,
                readState?.lastViewed ?: 0,
                readState?.lastPinTimestamp?.dateTimeMillis ?: 0L,
            )
    }

    /**
     * One ack, as the endpoint wants it. [flags] is null unless the classification changed, which
     * is the only time the reference sends it.
     */
    data class AckRequest(
        val channelId: Long,
        val messageId: Long,
        val isLockedAck: Boolean,
        val mentionCount: Int,
        val lastViewed: Int,
        val flags: Int?,
    )

    /** Whether a channel is a thread, and whether that thread accepts acks. */
    sealed class ThreadAckState {
        object NotThread : ThreadAckState()
        data class Thread(val canAckThread: Boolean) : ThreadAckState()
    }

    /** A resolved ack awaiting its REST call. [EMPTY] means "nothing to do". */
    private data class PendingAck(val channelId: Long, val ack: Ack) {
        companion object {
            val EMPTY = PendingAck(0L, Ack(0L, false, false))
        }
    }

    private val acksPersister = Persister<Map<Long, Ack>>(ACKS_CACHE_KEY, HashMap())
    @Volatile private var acksSnapshot: Map<Long, Ack> = emptyMap()
    private val acks: MutableMap<Long, Ack> = HashMap()
    private var restored = false
    private var restoringFromCache = false
    private var needsCacheUpgrade = false
    /** INITIAL_GUILD lands before READY, when channel and thread stores are still incomplete. */
    private var readyReceived = false

    @StoreThread
    fun restore() {
        if (restored) return
        restored = true
        val cached = acksPersister.get()
        acks.clear()
        acks.putAll(cached)
        acksSnapshot = HashMap(acks)
        restoringFromCache = true
        needsCacheUpgrade = cached !is CachedMessageAcks && cached.isNotEmpty()
        markChanged()
    }

    @StoreThread
    private fun ensureRestored() {
        if (restored) return
        restored = true
        acks.putAll(acksPersister.get())
    }

    private var threadSyncSubscription: Subscription? = null

    /** Newest pin per channel, against which [Ack.ackPinTimestampMs] decides the pin badge. */
    private val lastPinTimestamps = HashMap<Long, Long>()
    private var lastPinTimestampsSnapshot: Map<Long, Long> = emptyMap()

    /** Latest un-posted ack per channel, and the timer that will post it. */
    private val outgoingAcks = HashMap<Long, AckRequest>()
    private val outgoingAckTimers = HashMap<Long, Subscription>()

    fun getAll(): Map<Long, Ack> = acksSnapshot

    @StoreThread
    fun getAllInternal(): Map<Long, Ack> = acks

    fun getForChannel(channelId: Long): Ack? = getAll()[channelId]

    /**
     * The marker to compare a channel's newest message against.
     *
     * A channel with no stored marker is not "read from the beginning of time": the reference
     * derives one rather than treating the absence as a value. For a thread that derivation is
     * [threadAckMessageId]; for anything else it is the point the user joined the guild.
     */
    fun getAckMessageId(channel: Channel, guildJoinedAtMs: Long?): Long {
        getAll()[channel.id]?.let { return it.messageId }
        if (channel.isThread()) return threadAckMessageId(channel, guildJoinedAtMs)
        return SnowflakeUtils.fromTimestamp(guildJoinedAtMs ?: clock.currentTimeMillis())
    }

    /**
     * Where an unseeded thread counts as read up to.
     *
     * Joining is treated as five seconds earlier than it happened, so a thread entered by being
     * mentioned in it does not immediately show the message that pulled the user in as unread, and
     * an archive stamp is backed off by a millisecond so the last message before archiving still
     * counts. A forum post ignores the guild join time outright — posts predating the user are
     * still new to them, which is not true of an ordinary channel.
     */
    private fun threadAckMessageId(channel: Channel, guildJoinedAtMs: Long?): Long {
        val joinedThread = storeThreadsActiveJoined.getActiveJoinedThreadsInternal()[channel.id]
        val parent = channel.parentId?.let { storeChannels.findChannelByIdInternal(it) }
        val guildTime = if (channel.isGuildForumPost(parent)) {
            0L
        } else {
            guildJoinedAtMs ?: clock.currentTimeMillis()
        }
        val joinTime = joinedThread?.joinTimestamp?.dateTimeMillis?.minus(5_000L) ?: 0L
        val archiveTime = TimeUtils.parseUTCDate(channel.threadMetadata?.archiveTimestamp)
            .takeIf { it != 0L }?.minus(1L) ?: 0L
        val base = maxOf(joinTime, archiveTime).takeIf { it > 0L }
            ?: (SnowflakeUtils.toTimestamp(channel.id) - 1L)
        return SnowflakeUtils.fromTimestamp(maxOf(guildTime, base))
    }

    fun observeAll(): Observable<Map<Long, Ack>> =
        observationDeck.connectRx(this) { getAll() }.distinctUntilChanged()

    fun observeForChannel(channelId: Long): Observable<Ack?> =
        observationDeck.connectRx(this) { getForChannel(channelId) }.distinctUntilChanged()

    /**
     * Acks [channelId], or every channel inside it when it is a category.
     *
     * [clearLock] is what "mark as read" passes to undo a previous mark-unread; without it the
     * locked ack would refuse the write.
     */
    @JvmOverloads
    fun ack(channelId: Long, isLockedAck: Boolean, clearLock: Boolean = false) = dispatcher.schedule {
        val channel = storeChannels.findChannelByIdInternal(channelId) ?: return@schedule
        if (channel.type != Channel.CATEGORY) {
            internalAck(channel.id, isLockedAck, clearLock)
        } else {
            storeChannels.findChannelsByCategoryInternal(channel.guildId, channel.id)
                .forEach { internalAck(it.id, isLockedAck, clearLock) }
        }
    }

    /**
     * Marks [channelId] unread from [messageId] onwards.
     *
     * The marker is moved to the newest message *strictly before* [messageId] so that message and
     * everything after it become unread again. When no earlier message is loaded, a synthetic
     * the DEX fallback expression is used verbatim.
     */
    fun markUnread(channelId: Long, messageId: Long) {
        Observable.combineLatest(
            storeMessages.observeMessagesForChannel(channelId).filter { it.isNotEmpty() },
            observeThreadAckState(channelId),
        ) { channelMessages, threadState -> channelMessages to threadState }
            .takeSingleUntilTimeout(MARK_UNREAD_TIMEOUT_MS, emitError = false)
            .computationLatest()
            .subscribe({ (channelMessages, threadState) ->
                if (threadState.isThreadAndUnableToAck()) return@subscribe
                dispatcher.schedule {
                    val newestBefore = channelMessages.filter { it.id < messageId }.maxByOrNull { it.id }
                    val messagesAfter = channelMessages.filter { it.id >= messageId }
                    val fallback = ((messageId ushr 22) - 1L - SnowflakeUtils.DISCORD_EPOCH) shl 22
                    val ack = Ack(newestBefore?.id ?: fallback, false, true)
                    updateAcks(channelId, ack)
                    val mentionCount = processMarkUnread(channelId, messagesAfter)
                    postPendingAck(Observable.just(PendingAck(channelId, ack)), mentionCount)
                }
            }, { })
    }

    /**
     * Starts the automatic ack pipeline.
     *
     * A channel is acked when the list is scrolled to the bottom, has finished loading, is not
     * detached (i.e. not showing a jumped-to window somewhere in the past) and has no locked ack.
     * Every one of those has to hold, which is why this is a combineLatest rather than a listener
     * on the scroll event alone.
     */
    fun init(
        selectedChannel: Observable<StoreChannelsSelected.ResolvedSelectedChannel>,
        chat: StoreChat,
        messagesLoader: StoreMessagesLoader,
    ) {
        val candidates = selectedChannel.distinctUntilChanged().switchMap { selected ->
            val channelId = selected.id
            if (channelId <= 0L) {
                Observable.just(0L)
            } else {
                Observable.combineLatest(
                    storeMessages.getAllDetached().debounce(50L, TimeUnit.MILLISECONDS),
                    messagesLoader.getMessagesLoadedState(channelId)
                        .map { !it.isLoadingMessages && it.isInitialMessagesLoaded }
                        .distinctUntilChanged(),
                    chat.observeInteractionState().filter { it.channelId == channelId },
                    observeForChannel(channelId),
                    storeMessages.observeMessagesForChannel(channelId).map { it.lastOrNull()?.id ?: 0L }.distinctUntilChanged(),
                ) { detachedChannels, isLoadingSettled, interactionState, existingAck, newestLoadedId ->
                    // The loader settles as soon as a page arrives, while the list on screen may still
                    // be the placeholder it replaces, which sits "at the bottom". Only a list that
                    // shows the loaded page can say the newest message has been seen.
                    val isAtBottom = interactionState.isAtBottomIgnoringTouch() &&
                        interactionState.lastMessageId >= newestLoadedId
                    val isDetached = channelId in detachedChannels
                    val isManaged = selected.maybeChannel?.isManaged() == true
                    val isLocked = existingAck?.isLockedAck == true
                    val ackable = shouldAutoAck(
                        isAtBottom = isAtBottom,
                        isLoadingSettled = isLoadingSettled,
                        isDetached = isDetached,
                        isManaged = isManaged,
                        isLocked = isLocked,
                    )
                    if (ackable) interactionState.channelId else 0L
                }
            }
        }
        postPendingAck(
            getPendingAck(candidates.computationLatest().debounce(AUTO_ACK_DEBOUNCE_MS, TimeUnit.MILLISECONDS)),
            immediate = false,
        )
    }

    @StoreThread
    fun handleConnectionOpen(payload: ModelPayload) {
        val readState = requireNotNull(payload.readState)
        if (!readState.isPartial) {
            restored = true
            acks.clear()
        } else {
            ensureRestored()
        }
        restoringFromCache = false
        readyReceived = true

        // Guild-event and onboarding read states key on the guild id, so they would otherwise be
        // filed as acks for channels that do not exist.
        readState.entries.orEmpty().filter { it.isChannelReadState }.forEach { entry ->
            acks[entry.channelId] = Ack(entry, false, false)
        }

        // Channels whose newest message predates the user joining the guild were never unread;
        // seeding them avoids a wall of false badges on the first connect after joining.
        payload.guilds.orEmpty().forEach { guild ->
            val joinedAtMs = guild.members.orEmpty()
                .firstOrNull { it.user.id == payload.me?.id }
                ?.joinedAt
                ?.dateTimeMillis
                ?: 0L
            guild.channels.orEmpty()
                .filter { it.isTextOrVoiceChannel() && it.id !in acks && snowflakeTimestamp(it.lastMessageId) < joinedAtMs }
                .forEach { acks[it.id] = Ack(it.lastMessageId, false, false) }
        }

        // Deliberately no pruneAcks() here. Both thread stores clear themselves earlier in this
        // same dispatch and repopulate later from THREAD_LIST_SYNC, so every thread read state the
        // payload just seeded would look like an ack for a channel that no longer exists and be
        // dropped, marking every thread unread. It only survived at all when the payload carried an
        // unavailable guild, which is what made the loss look random. Channels that really did go
        // away are pruned by handleGuildCreate, and threads leaving the active set are handled by
        // updateThreadAcks.
        threadSyncSubscription?.unsubscribe()
        threadSyncSubscription = observeActiveThreadIds()
            .computationLatest()
            .subscribe({ threadIds -> dispatcher.schedule { seedThreadAcks(threadIds) } }, { })
        markChanged()
    }

    @StoreThread
    fun handleGuildCreate() = pruneAcks()

    @StoreThread
    fun handleMessageAck(readState: ModelReadState) =
        updateAcks(readState.channelId, Ack(readState, false, false))

    /** Sending a message implicitly reads everything before it. */
    @StoreThread
    fun handleMessageCreate(message: com.discord.api.message.Message) {
        if (message.author?.id == meId()) {
            updateAcks(message.channelId, Ack(message.id, false, false))
        }
    }

    /**
     * A thread the user created counts as read in its parent channel.
     *
     * Only forum posts propagate: an ordinary thread does not move its parent's marker.
     */
    @StoreThread
    fun handleThreadCreateOrUpdate(channel: Channel) {
        if (!channel.isThread() || channel.isArchivedThread() || channel.ownerId != meId()) return
        val parent = storeChannels.getChannel(channel.parentId) ?: return
        if (parent.isThreadOnlyChannel()) updateAcks(parent.id, Ack(channel.id, false, false))
    }

    /**
     * Marks everything in [guildIds] read in as few requests as the endpoint allows, as desktop's
     * `markGuildsAsRead` does: every channel, every active joined thread, and the guild's
     * scheduled events. Desktop also acks onboarding questions, which this app does not track.
     *
     * The ledger is written locally first so the badges clear at once, then the ids go out in
     * chunks; a forum is acked by "now" rather than by its last message, because its unread state
     * is really about posts that may not exist yet.
     */
    fun bulkAck(guildIds: Collection<Long>, isForumLike: (Long) -> Boolean) = dispatcher.schedule {
        val joinedThreads = storeThreadsActiveJoined.getActiveJoinedThreadsInternal().values
        val channelIds = guildIds.flatMap { guildId ->
            storeChannels.getChannelsForGuildInternal(guildId).orEmpty().keys +
                joinedThreads.filter { it.channel.guildId == guildId }.map { it.channel.id }
        }
        val now = SnowflakeUtils.fromTimestamp(clock.currentTimeMillis())
        val entries = mutableListOf<BulkAckEntry>()
        channelIds.forEach { channelId ->
            if (threadAckState(channelId).isThreadAndUnableToAck()) return@forEach
            val messageId = if (isForumLike(channelId)) {
                now
            } else {
                storeMessagesMostRecent.getMostRecentIdsInternal()[channelId] ?: return@forEach
            }
            val existing = acks[channelId]
            if (existing != null && !MessageUtils.isNewer(existing.messageId, messageId)) return@forEach
            updateAcks(channelId, Ack(messageId, viewed = true, isLockedAck = false))
            cancelOutgoingAck(channelId)
            entries += BulkAckEntry(channelId, messageId)
        }
        if (entries.isNotEmpty()) markChanged()
        guildIds.forEach { guildId ->
            ackGuildEventsLocally(guildId)?.let { entries += BulkAckEntry(guildId, it, ReadStateTypes.GUILD_EVENT) }
        }
        if (entries.isEmpty()) return@schedule
        bulkAckRequest(entries.chunked(BULK_ACK_CHUNK))
    }

    @StoreThread
    fun handleChannelCreateOrUpdate(channel: Channel) {
        val pinnedAt = channel.lastPinTimestamp?.dateTimeMillis ?: return
        if (lastPinTimestamps.put(channel.id, pinnedAt) != pinnedAt) markChanged()
    }

    @StoreThread
    fun handlePinsUpdate(update: ChannelPinsUpdate) {
        val pinnedAt = update.lastPinTimestamp?.dateTimeMillis ?: 0L
        if (lastPinTimestamps.put(update.channelId, pinnedAt) != pinnedAt) markChanged()
    }

    /**
     * Clears the pin badge for [channelId].
     *
     * The local marker moves to the newest pin rather than to now, so a pin added between the read
     * and the request is still reported as unseen.
     */
    fun ackPins(channelId: Long) = dispatcher.schedule {
        ensureRestored()
        val seenUpTo = lastPinTimestamps[channelId] ?: return@schedule
        val ack = acks[channelId] ?: return@schedule
        if (ack.ackPinTimestampMs >= seenUpTo) return@schedule
        acks[channelId] = ack.copy(ackPinTimestampMs = seenUpTo)
        restoringFromCache = false
        markChanged()
        pinAckRequest(channelId)
    }

    fun getHasUnreadPins(): Map<Long, Boolean> = lastPinTimestampsSnapshot.mapValues { (channelId, pinnedAt) ->
        pinnedAt > (acksSnapshot[channelId]?.ackPinTimestampMs ?: 0L)
    }

    fun observeHasUnreadPins(channelId: Long): Observable<Boolean> =
        observationDeck.connectRx(this) { getHasUnreadPins()[channelId] == true }.distinctUntilChanged()

    @StoreThread
    @JvmOverloads
    fun handleChannelSelected(channelId: Long = 0L) {
        if (!restored && channelId <= 0L) return
        ensureRestored()
        var unlockedAny = false
        acks.keys.toList().forEach { id ->
            acks[id]?.let { ack ->
                if (ack.isLockedAck) {
                    acks[id] = ack.copy(isLockedAck = false)
                    unlockedAny = true
                }
            }
        }
        if (unlockedAny) {
            restoringFromCache = false
            markChanged()
        }
        flushOutgoingAcks()
        if (channelId > 0L) recordLastViewed(channelId)
    }

    /**
     * Posts any debounced outgoing acks immediately instead of waiting out the 3-second timer.
     * Called on channel switch and app backgrounding so an ack is not stranded if the process is
     * frozen or killed before the timer fires.
     */
    @StoreThread
    fun flushOutgoingAcks() {
        val pendingIds = outgoingAcks.keys.toList()
        pendingIds.forEach { channelId ->
            outgoingAckTimers.remove(channelId)?.unsubscribe()
            outgoingAcks.remove(channelId)?.let(ackRequest)
        }
    }

    /**
     * Records that the viewer opened [channelId] today.
     *
     * An already-read channel produces no ack of its own, so without this the server never learns
     * the channel is still being visited and eventually ages its read state out. The write only
     * happens on the first visit of each day, and only when there is nothing to ack anyway.
     */
    @StoreThread
    private fun recordLastViewed(channelId: Long) {
        val ack = acks[channelId] ?: return
        val today = daysSinceDiscordEpoch()
        if (ack.lastViewed == today) return
        if (threadAckState(channelId).isThreadAndUnableToAck()) return

        val mostRecentMessageId = storeMessagesMostRecent.getMostRecentIdsInternal()[channelId] ?: 0L
        if (MessageUtils.isNewer(ack.messageId, mostRecentMessageId)) return

        acks[channelId] = ack.copy(lastViewed = today)
        restoringFromCache = false
        markChanged()
        ackRequest(
            AckRequest(
                channelId = channelId,
                messageId = ack.messageId,
                isLockedAck = false,
                mentionCount = 0,
                lastViewed = today,
                flags = null,
            ),
        )
    }

    @StoreThread
    fun handlePreLogout() {
        threadSyncSubscription?.unsubscribe()
        threadSyncSubscription = null
        clearOutgoingAcks()
    }

    /** Target account isolation: global Persister reset does not clear this live map. */
    @StoreThread
    fun clearForAccountIsolation() {
        clearOutgoingAcks()
        restored = true
        restoringFromCache = false
        needsCacheUpgrade = false
        readyReceived = false
        acks.clear()
        acksSnapshot = emptyMap()
        acksPersister.clear(persist = true)
        markChanged()
    }

    @StoreThread
    override fun snapshotData() {
        if (!restored) {
            lastPinTimestampsSnapshot = HashMap(lastPinTimestamps)
            return
        }
        val skipPersist = restoringFromCache && !needsCacheUpgrade
        restoringFromCache = false
        needsCacheUpgrade = false
        val snapshot = CachedMessageAcks((acks.size * 4) / 3 + 2).apply { putAll(acks) }
        acksSnapshot = snapshot
        lastPinTimestampsSnapshot = HashMap(lastPinTimestamps)
        if (!skipPersist) acksPersister.set(snapshot)
    }

    private fun internalAck(channelId: Long, isLockedAck: Boolean, clearLock: Boolean) =
        postPendingAck(
            getPendingAck(Observable.just(channelId), isLockedAck, clearLock)
                .takeSingleUntilTimeout(emitError = false),
        )

    /**
     * Turns a stream of "this channel may need acking" into concrete [PendingAck]s.
     *
     * Resolves the newest message and the thread state per channel and answers
     * [PendingAck.EMPTY] whenever the write would be rejected anyway, so the caller only has to
     * filter one sentinel rather than repeat the rules.
     */
    private fun getPendingAck(
        channelIds: Observable<Long>,
        isLockedAck: Boolean = false,
        clearLock: Boolean = false,
    ): Observable<PendingAck> = channelIds.switchMap { channelId ->
        if (channelId <= 0L) {
            Observable.just(PendingAck.EMPTY)
        } else {
            Observable.combineLatest(
                observeForChannel(channelId),
                storeMessagesMostRecent.observeRecentMessageIds(channelId),
                observeThreadAckState(channelId),
            ) { ack, mostRecentMessageId, threadState ->
                val ackable = threadState.isNonThreadChannel() || threadState.isThreadAndAbleToAck()
                val required = isLockedAck || isUpdateRequired(channelId, ack, mostRecentMessageId, clearLock)
                if (ackable && required) {
                    PendingAck(channelId, Ack(ackMessageIdFor(channelId, mostRecentMessageId), true, isLockedAck))
                } else {
                    PendingAck.EMPTY
                }
            }
        }
    }

    /**
     * A forum is acked by "now" rather than by its newest post, matching the reference's
     * `ackChannel`: its unread state is about posts that may not exist yet, and the marker doubles
     * as the point the post list counts new activity from.
     */
    private fun ackMessageIdFor(channelId: Long, mostRecentMessageId: Long): Long =
        if (storeChannels.getChannel(channelId)?.isThreadOnlyChannel() == true) {
            SnowflakeUtils.fromTimestamp(clock.currentTimeMillis())
        } else {
            mostRecentMessageId
        }

    /**
     * Whether the marker actually needs to move.
     *
     * A locked ack blocks the automatic path unless [clearLock] was requested; otherwise the
     * write is only worth making when the newest message is ahead of the stored marker.
     */
    private fun isUpdateRequired(channelId: Long, ack: Ack?, mostRecentMessageId: Long, clearLock: Boolean): Boolean {
        if (!clearLock && ack?.isLockedAck == true) return false
        if (MessageUtils.isNewer(ack?.messageId, mostRecentMessageId)) return true
        // A deleted unread message can leave mention_count > 0 at ack.messageId == mostRecentMessageId.
        // Only at exactly that id: a stale (older) mostRecentMessageId must never move the ack back.
        return ack != null && !ack.viewed && ack.messageId == mostRecentMessageId &&
            mostRecentMessageId > 0L && getMentionCount(channelId) > 0
    }

    /**
     * Writes the ledger locally, then posts. Local first, per the class comment.
     *
     * [mentionCount] is only non-zero for mark-unread, where the client already knows how many
     * mentions it is re-creating and tells the server rather than making it recompute.
     */
    private fun postPendingAck(
        pendingAcks: Observable<PendingAck>,
        mentionCount: Int = 0,
        immediate: Boolean = true,
    ) {
        pendingAcks
            .filter { it != PendingAck.EMPTY }
            .computationLatest()
            .subscribe({ (channelId, ack) ->
                dispatcher.schedule {
                    val previousFlags = acks[channelId]?.flags ?: 0
                    val hadMentions = getMentionCount(channelId) > 0
                    val flags = classifyReadState(channelId)
                    val lastViewed = daysSinceDiscordEpoch()
                    updateAcks(channelId, ack.copy(flags = flags, lastViewed = lastViewed))
                    postOrQueue(
                        AckRequest(
                            channelId = channelId,
                            messageId = ack.messageId,
                            isLockedAck = ack.isLockedAck,
                            mentionCount = mentionCount,
                            lastViewed = lastViewed,
                            flags = flags.takeIf { it != previousFlags },
                        ),
                        immediate = immediate || hadMentions,
                    )
                    tryAckParentForumChannel(channelId)
                }
            }, { })
    }

    /**
     * Reading the last unread post marks the forum itself read.
     *
     * A forum's own marker only moves when a post is created, so without this it would stay lit
     * behind posts the viewer has already been through.
     */
    @StoreThread
    private fun tryAckParentForumChannel(channelId: Long) {
        val channel = storeChannels.findChannelByIdInternal(channelId) ?: return
        if (!channel.isThread()) return
        val parent = storeChannels.findChannelByIdInternal(channel.parentId) ?: return
        if (!parent.isThreadOnlyChannel()) return
        val parentAck = acks[parent.id]?.messageId
        val stillUnread = storeThreadsActive.getAllForumThreadsByIdInternal().values.any { post ->
            post.parentId == parent.id && post.id !in acks && MessageUtils.isNewer(parentAck, post.id)
        }
        if (stillUnread) return
        val ack = Ack(SnowflakeUtils.fromTimestamp(clock.currentTimeMillis()), true, false)
        postPendingAck(Observable.just(PendingAck(parent.id, ack)))
    }

    @StoreThread
    private fun classifyReadState(channelId: Long): Int {
        val channel = storeChannels.findChannelByIdInternal(channelId) ?: return 0
        return ReadStateFlags.classify(channel.isThread(), channel.guildId != 0L)
    }

    private fun daysSinceDiscordEpoch(): Int {
        val elapsed = clock.currentTimeMillis() - SnowflakeUtils.DISCORD_EPOCH
        return ceil(elapsed.toDouble() / DAY_MS).toInt()
    }

    /**
     * Queues [request] behind the outgoing debounce, or posts it now.
     *
     * The timer is not restarted while one is already pending — the payload is simply replaced, so
     * a channel being scrolled continuously still reports in at a steady rate instead of never.
     */
    @StoreThread
    private fun postOrQueue(request: AckRequest, immediate: Boolean) {
        if (immediate) {
            cancelOutgoingAck(request.channelId)
            ackRequest(request)
            return
        }
        val alreadyQueued = outgoingAcks.put(request.channelId, request) != null
        if (alreadyQueued) return
        outgoingAckTimers[request.channelId] = Observable
            .timer(OUTGOING_ACK_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
            .subscribe({
                dispatcher.schedule {
                    outgoingAckTimers.remove(request.channelId)
                    outgoingAcks.remove(request.channelId)?.let(ackRequest)
                }
            }, {})
    }

    @StoreThread
    private fun cancelOutgoingAck(channelId: Long) {
        outgoingAckTimers.remove(channelId)?.unsubscribe()
        outgoingAcks.remove(channelId)
    }

    @StoreThread
    private fun clearOutgoingAcks() {
        outgoingAckTimers.values.forEach(Subscription::unsubscribe)
        outgoingAckTimers.clear()
        outgoingAcks.clear()
    }

    private fun observeThreadAckState(channelId: Long): Observable<ThreadAckState?> =
        observationDeck.connectRx<ThreadAckState?>(storeThreadsActiveJoined, storeThreadsActive) { threadAckState(channelId) }
            .distinctUntilChanged()

    /**
     * Applies an ack unless the channel is an un-ackable thread, or the write is a no-op.
     *
     * "Same message id but newly locked" is deliberately *not* a no-op: that is exactly the
     * mark-unread transition.
     */
    @StoreThread
    private fun updateAcks(channelId: Long, ackNewer: Ack) {
        ensureRestored()
        if (threadAckState(channelId).isThreadAndUnableToAck()) return
        val existing = acks[channelId]
        val changed = existing == null ||
            MessageUtils.compareMessages(existing.messageId, ackNewer.messageId) != 0 ||
            (ackNewer.isLockedAck && !existing.isLockedAck) ||
            (ackNewer.viewed && !existing.viewed)
        if (changed) {
            acks[channelId] = ackNewer
            restoringFromCache = false
            markChanged()
        }
    }

    /**
     * Drops markers the client can no longer place, but only once they are too old to matter.
     *
     * A channel missing from the store is not proof it is gone — an archived thread, or one whose
     * guild has not finished syncing, looks identical. The age test is what separates the two: a
     * marker is kept while either the channel or the marker itself is younger than
     * [OLD_ACK_CUTOFF_MS], so a thread that comes back still knows where the user had read to.
     */
    @StoreThread
    private fun pruneAcks() {
        ensureRestored()
        if (!readyReceived || storeGuilds.getUnavailableGuildsInternal().isNotEmpty()) return
        val activeJoinedThreads = storeThreadsActiveJoined.getActiveJoinedThreadsInternal()
        val activeForumThreads = storeThreadsActive.getAllForumThreadsByIdInternal()
        val cutoffId = SnowflakeUtils.fromTimestamp(clock.currentTimeMillis() - OLD_ACK_CUTOFF_MS)
        val iterator = acks.entries.iterator()
        while (iterator.hasNext()) {
            val (channelId, ack) = iterator.next()
            if (storeChannels.findChannelByIdInternal(channelId) != null ||
                channelId in activeJoinedThreads || channelId in activeForumThreads
            ) {
                continue
            }
            // A marker carrying mentions goes regardless of age: the count is the server's, and
            // keeping a local copy for a channel that is gone leaves the badge permanently wrong.
            if (getMentionCount(channelId) == 0 && (channelId > cutoffId || ack.messageId > cutoffId)) {
                continue
            }
            iterator.remove()
            restoringFromCache = false
            markChanged()
        }
    }

    private fun observeActiveThreadIds(): Observable<Set<Long>> =
        Observable.combineLatest(
            storeThreadsActiveJoined.observeAllActiveJoinedThreadsById(),
            storeThreadsActive.observeAllActiveForumThreadsById(),
        ) { joined, forum -> joined.keys + forum.keys }
            .leadingEdgeThrottle(1, TimeUnit.SECONDS)
            .distinctUntilChanged()

    /**
     * Seeds a starting marker for threads that have none.
     *
     * Only ever adds. A thread leaving the active set means the client stopped listing it, not that
     * the user forgot where they had read to, so its marker is left alone and is still correct if
     * the thread is unarchived or rejoined later.
     */
    @StoreThread
    private fun seedThreadAcks(threadIds: Set<Long>) {
        ensureRestored()
        val joined = storeThreadsActiveJoined.getActiveJoinedThreadsInternal()
        val forum = storeThreadsActive.getAllForumThreadsByIdInternal()
        val guildJoinedAt = storeGuilds.getGuildsJoinedAtInternal()
        threadIds.forEach { threadId ->
            if (threadId in acks || !threadAckState(threadId).isThreadAndAbleToAck()) return@forEach
            val joinedThread = joined[threadId]
            val channel = joinedThread?.channel ?: forum[threadId] ?: return@forEach
            val guildTimestamp = guildJoinedAt[channel.guildId] ?: clock.currentTimeMillis()
            val threadTimestamp = joinedThread?.joinTimestamp?.dateTimeMillis?.minus(5_000L) ?: 0L
            val archiveTimestamp = TimeUtils.parseUTCDate(channel.threadMetadata?.archiveTimestamp)
            val channelTimestamp = maxOf(threadTimestamp, archiveTimestamp).takeIf { it != 0L }
                ?: TimeUtils.parseSnowflake(channel.id)
            val ackTimestamp = maxOf(guildTimestamp, channelTimestamp)
            acks[threadId] = Ack((ackTimestamp - SnowflakeUtils.DISCORD_EPOCH) shl 22, false, false)
            restoringFromCache = false
            markChanged()
        }
    }

    @StoreThread
    private fun threadAckState(channelId: Long): ThreadAckState? {
        val channel = storeChannels.findChannelByIdInternal(channelId) ?: return null
        if (!channel.isThread()) return ThreadAckState.NotThread
        return ThreadAckState.Thread(
            channelId in storeThreadsActiveJoined.getActiveJoinedThreadsInternal() ||
                channelId in storeThreadsActive.getAllForumThreadsByIdInternal(),
        )
    }

    companion object {
        /** Persistence key; a version bump discards incompatible ledgers. */
        const val ACKS_CACHE_KEY = "MOST_RECENT_ACKS_V3"

        private const val DAY_MS = 86_400_000L

        /** How stale a marker for an unknown channel must be before it is discarded. */
        private const val OLD_ACK_CUTOFF_MS = 30L * DAY_MS

        /** The endpoint's per-request limit. */
        private const val BULK_ACK_CHUNK = 100

        /**
         * How long an ack sits before it is posted. The reference waits the same three seconds so
         * a scroll produces one request rather than one per settled position.
         */
        private const val OUTGOING_ACK_DEBOUNCE_MS = 3_000L
        private const val AUTO_ACK_DEBOUNCE_MS = 500L
        private const val MARK_UNREAD_TIMEOUT_MS = 10L

        internal fun shouldAutoAck(
            isAtBottom: Boolean,
            isLoadingSettled: Boolean,
            isDetached: Boolean,
            isManaged: Boolean,
            isLocked: Boolean,
        ): Boolean = isAtBottom && isLoadingSettled && !isDetached && !isManaged && !isLocked


        fun ThreadAckState?.isNonThreadChannel(): Boolean = this is ThreadAckState.NotThread

        fun ThreadAckState?.isThreadAndAbleToAck(): Boolean =
            this is ThreadAckState.Thread && canAckThread

        fun ThreadAckState?.isThreadAndUnableToAck(): Boolean =
            this is ThreadAckState.Thread && !canAckThread

        private fun snowflakeTimestamp(snowflake: Long) = SnowflakeUtils.toTimestamp(snowflake)

        // The clamp is expressed as a clamp on the *timestamp* so that `fromTimestamp` can be
        // reused unchanged: below the epoch both forms yield 0.
    }
}

typealias BulkAckEntry = RestAPIParams.BulkAck.ReadState
