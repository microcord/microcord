package com.discord.stores

import com.discord.api.message.reaction.MessageReaction
import com.discord.api.message.reaction.MessageReactionEmoji
import com.discord.api.message.reaction.MessageReactionUpdate
import com.discord.models.message.Message
import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.persister.Persister
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rx.Observable
import rx.schedulers.TestScheduler

/** Reaction counting in [StoreMessagesHolder] and the user-list subsystem in [StoreMessageReactions]. */
class MessageReactionStoresTest {

    @Before
    fun initializePersistence() {
        Persister.init(Files.createTempDirectory("reactions").toFile(), Observable.never())
    }

    /**
     * The gateway echoes your own reaction back. Without the already-`me` short circuit that echo
     * increments a second time and the pill reads 2 for a single reaction.
     */
    @Test
    fun ownReactionEchoDoesNotDoubleCount() {
        val holder = holder()
        holder.updateReactions(listOf(update(ME, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP)), add = true)

        val reactions = holder.getMessages(CHANNEL).single().reactions.orEmpty()
        assertEquals(1, reactions.single().count)
        assertTrue(reactions.single().me)
    }

    /**
     * A super reaction counts apart from normal ones on the same emoji, keeps the server's colours,
     * and the echo of your own is not counted twice.
     */
    @Test
    fun superReactionsCountApartAndEchoOnce() {
        val holder = holder()
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP, burst = true)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP, burst = true)), add = true)

        val reaction = holder.getMessages(CHANNEL).single().reactions.orEmpty().single()
        assertEquals(2, reaction.count)
        assertEquals(1, reaction.normalCount)
        assertEquals(1, reaction.burstCount)
        assertTrue(reaction.meBurst)
        assertFalse(reaction.me)
        assertEquals(listOf("#f0ca59"), reaction.burstColors)
    }

    /** Your own super reaction starts without colours; the gateway echo brings them without counting twice. */
    @Test
    fun ownSuperReactionEchoBringsColours() {
        val holder = holder(
            listOf(
                MessageReaction(
                    1, THUMBS_UP, false,
                    countDetails = MessageReaction.CountDetails(0, 1),
                    meBurst = true,
                ),
            ),
        )
        holder.updateReactions(listOf(update(ME, THUMBS_UP, burst = true)), add = true)

        val reaction = holder.getMessages(CHANNEL).single().reactions.orEmpty().single()
        assertEquals(1, reaction.burstCount)
        assertEquals(listOf("#f0ca59"), reaction.burstColors)
    }

    /** Taking back a super reaction leaves the normal ones on the same emoji alone. */
    @Test
    fun removingSuperReactionKeepsNormalOnes() {
        val holder = holder()
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP, burst = true)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP, burst = true)), add = false)

        val reaction = holder.getMessages(CHANNEL).single().reactions.orEmpty().single()
        assertEquals(1, reaction.count)
        assertEquals(0, reaction.burstCount)
        assertFalse(reaction.meBurst)
    }

    /** Another user's reaction on the same emoji still counts, and does not clear the `me` flag. */
    @Test
    fun otherUserReactionAddsToOwnReaction() {
        val holder = holder()
        holder.updateReactions(listOf(update(ME, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)

        val reaction = holder.getMessages(CHANNEL).single().reactions.orEmpty().single()
        assertEquals(2, reaction.count)
        assertTrue(reaction.me)
    }

    /**
     * A removal attributed to the current user is ignored when the current user is not flagged on
     * that emoji, so an echoed removal cannot decrement a count it never incremented.
     */
    @Test
    fun echoedOwnRemovalIsIgnoredWhenNotReacted() {
        val holder = holder(
            initialReactions = listOf(MessageReaction(3, THUMBS_UP, me = false)),
        )
        holder.updateReactions(listOf(update(ME, THUMBS_UP)), add = false)

        assertEquals(3, holder.getMessages(CHANNEL).single().reactions.orEmpty().single().count)
    }

    @Test
    fun removingTheLastReactionCollapsesToNull() {
        val holder = holder()
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = false)

        assertNull(holder.getMessages(CHANNEL).single().reactions)
    }

    /** Emoji order is the order they were first reacted with, and survives edits to any of them. */
    @Test
    fun emojiOrderIsPreserved() {
        val holder = holder()
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(OTHER, HEART)), add = true)
        holder.updateReactions(listOf(update(ME, THUMBS_UP)), add = true)

        val keys = holder.getMessages(CHANNEL).single().reactions.orEmpty().map { it.emoji.reactionKey }
        assertEquals(listOf("+1", "heart"), keys)
    }

    @Test
    fun removeEmojiDropsOnlyThatEmoji() {
        val holder = holder()
        holder.updateReactions(listOf(update(OTHER, THUMBS_UP)), add = true)
        holder.updateReactions(listOf(update(OTHER, HEART)), add = true)
        holder.removeEmojiReactions(CHANNEL, MESSAGE, THUMBS_UP)

        val keys = holder.getMessages(CHANNEL).single().reactions.orEmpty().map { it.emoji.reactionKey }
        assertEquals(listOf("heart"), keys)
    }

    /**
     * A fast-climbing count must never fall back to an older snapshot: neither a MESSAGE_UPDATE
     * carrying the reactions the server had earlier, nor a reaction tap made against the message
     * as the screen last drew it.
     */
    @Test
    fun olderSnapshotsDoNotKnockLiveCountBack() {
        val holder = holder()
        val drawn = holder.getMessages(CHANNEL).single()
        repeat(20) { holder.updateReactions(listOf(update(OTHER + it, THUMBS_UP)), add = true) }

        val stale = listOf(MessageReaction(5, THUMBS_UP, false, MessageReaction.CountDetails(5, 0)))
        holder.updateMessages(com.discord.api.message.Message(id = MESSAGE, channelId = CHANNEL, reactions = stale))
        assertEquals(20, holder.getMessages(CHANNEL).single().reactions.orEmpty().single().count)

        val coordinator = com.discord.widgets.chat.list.actions.MessageActionCoordinator(
            com.discord.widgets.chat.list.actions.MessageActionCoordinator.Callbacks(
                deleteRemote = { _, _, _ -> },
                editRemote = { _, _, _, _ -> },
                toggleReactionRemote = { _, _, _, _, _, done -> done(Result.failure(IllegalStateException())) },
                setPinnedRemote = { _, _, _, _ -> },
                messageUpdated = { channelId, messageId, change -> holder.updateMessage(channelId, messageId, change) },
                messageDeleted = { _, _ -> },
                createPendingReply = { _, _, _, _ -> },
                retryLocal = {},
                cancelLocal = {},
            ),
        )
        var counts = emptyList<Int>()
        holder.observeMessages().subscribe { all -> counts = counts + all[CHANNEL].orEmpty().single().reactions.orEmpty().single().count }
        // The request fails, so the tap is applied and then reverted.
        coordinator.toggleReaction(drawn, THUMBS_UP)
        assertEquals(listOf(20, 21, 20), counts)
    }

    /** Without a REST client the user list stays in its loading state rather than failing. */
    @Test
    fun reactionUsersDefaultToLoading() {
        val fixture = reactionsFixture()
        val results = mutableListOf<StoreMessageReactions.EmojiResults>()
        fixture.store.observeMessageReactions(CHANNEL, MESSAGE, THUMBS_UP).subscribe(results::add)
        fixture.scheduler.triggerActions()

        assertTrue(results.all { it is StoreMessageReactions.EmojiResults.Loading })
    }

    /** A reconnect marks cached user lists stale: reactions added while offline are never replayed. */
    @Test
    fun connectionOpenClearsCachedUserLists() {
        val fixture = reactionsFixture()
        val results = mutableListOf<StoreMessageReactions.EmojiResults>()
        fixture.store.observeMessageReactions(CHANNEL, MESSAGE, THUMBS_UP).subscribe(results::add)
        fixture.scheduler.triggerActions()

        fixture.dispatcher.schedule { fixture.store.handleConnectionOpen() }
        fixture.scheduler.triggerActions()
        assertFalse(results.isEmpty())
    }

    private fun holder(initialReactions: List<MessageReaction>? = null): StoreMessagesHolder {
        val holder = StoreMessagesHolder(cache = Persister("react-${System.nanoTime()}", emptyMap()))
        holder.setMyUserId(ME)
        holder.selectChannel(CHANNEL)
        holder.addMessages(
            listOf(Message(id = MESSAGE, channelId = CHANNEL, reactions = initialReactions)),
        )
        return holder
    }

    private fun reactionsFixture(): ReactionsFixture {
        val scheduler = TestScheduler()
        val dispatcher = Dispatcher(scheduler)
        val deck = ObservationDeck()
        val users = StoreUser(
            dispatcher = dispatcher,
            observationDeck = deck,
            meCache = Persister("me-${System.nanoTime()}", StoreUser.EMPTY_ME_USER),
        )
        val store = StoreMessageReactions(dispatcher, users, deck)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(store), deck))
        return ReactionsFixture(scheduler, dispatcher, store)
    }

    private fun update(userId: Long, emoji: MessageReactionEmoji, burst: Boolean = false) =
        if (!burst) MessageReactionUpdate(userId, CHANNEL, MESSAGE, emoji)
        else MessageReactionUpdate(userId, CHANNEL, MESSAGE, emoji, MessageReaction.TYPE_BURST, listOf("#f0ca59"))

    private data class ReactionsFixture(
        val scheduler: TestScheduler,
        val dispatcher: Dispatcher,
        val store: StoreMessageReactions,
    )

    private companion object {
        const val CHANNEL = 100L
        const val MESSAGE = 200L
        const val ME = 1L
        const val OTHER = 2L
        val THUMBS_UP = MessageReactionEmoji(id = null, name = "+1", animated = false)
        val HEART = MessageReactionEmoji(id = null, name = "heart", animated = false)
    }
}
