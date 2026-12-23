package com.discord.stores

import com.discord.api.guildmember.GuildMember
import com.discord.api.message.GuildSpaceData
import com.discord.api.message.MessageReference
import com.discord.api.message.attachment.MessageAttachment
import com.discord.api.message.embed.EmbedAuthor
import com.discord.api.message.embed.EmbedField
import com.discord.api.message.embed.EmbedType
import com.discord.api.message.embed.MessageEmbed
import com.discord.api.message.reaction.MessageReaction
import com.discord.api.message.reaction.MessageReactionEmoji
import com.discord.api.user.User
import com.discord.api.utcdatetime.UtcDateTime
import com.discord.models.domain.ModelMuteConfig
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.models.message.Message
import com.discord.utilities.persister.Persister
import com.google.gson.Gson
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import rx.Observable

class CachedMapsTest {
    private val directory = Files.createTempDirectory("cached-maps").toFile()

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun primitiveMapsRoundTripAndReadOldPlainHashMaps() {
        val longLong = hashMapOf(1L to 100L, Long.MAX_VALUE to -1L)
        val longInt = hashMapOf(1L to 1, 2L to -1, 3L to 0)
        val nested = hashMapOf(
            10L to hashMapOf(100L to 0x7FFL, 101L to -1L),
            20L to hashMapOf<Long, Long>(),
        )

        Persister.init(directory, Observable.never())
        Persister("ll_old", emptyMap<Long, Long>()).set(longLong, persist = true)
        Persister("ll_new", emptyMap<Long, Long>()).set(CachedLongLongMap().apply { putAll(longLong) }, persist = true)
        Persister("li_old", emptyMap<Long, Int>()).set(longInt, persist = true)
        Persister("li_new", emptyMap<Long, Int>()).set(CachedLongIntMap().apply { putAll(longInt) }, persist = true)
        Persister("nl_old", emptyMap<Long, Map<Long, Long>>()).set(nested, persist = true)
        Persister("nl_new", emptyMap<Long, Map<Long, Long>>()).set(CachedNestedLongMap().apply { putAll(nested) }, persist = true)

        Persister.init(directory, Observable.never())
        assertEquals(longLong, Persister("ll_old", emptyMap<Long, Long>()).get())
        val restoredLL = Persister("ll_new", emptyMap<Long, Long>()).get()
        assertEquals(longLong, restoredLL)
        assertTrue(restoredLL is CachedLongLongMap)

        assertEquals(longInt, Persister("li_old", emptyMap<Long, Int>()).get())
        val restoredLI = Persister("li_new", emptyMap<Long, Int>()).get()
        assertEquals(longInt, restoredLI)
        assertTrue(restoredLI is CachedLongIntMap)

        assertEquals(nested, Persister("nl_old", emptyMap<Long, Map<Long, Long>>()).get())
        val restoredNL = Persister("nl_new", emptyMap<Long, Map<Long, Long>>()).get()
        assertEquals(nested, restoredNL)
        assertTrue(restoredNL is CachedNestedLongMap)
    }

    @Test
    fun messageAcksRoundTripEveryFieldAndReadOldPlainMap() {
        val acks = hashMapOf(
            10L to StoreMessageAck.Ack(100L, viewed = true, isLockedAck = false, flags = 3, lastViewed = 4000, ackPinTimestampMs = 1_700_000_000L),
            20L to StoreMessageAck.Ack(200L, viewed = false, isLockedAck = true, flags = -1, lastViewed = 0, ackPinTimestampMs = 0L),
        )

        Persister.init(directory, Observable.never())
        Persister("old", emptyMap<Long, StoreMessageAck.Ack>()).set(acks, persist = true)
        Persister("new", emptyMap<Long, StoreMessageAck.Ack>()).set(CachedMessageAcks().apply { putAll(acks) }, persist = true)

        Persister.init(directory, Observable.never())
        assertEquals(acks, Persister("old", emptyMap<Long, StoreMessageAck.Ack>()).get())
        val restored = Persister("new", emptyMap<Long, StoreMessageAck.Ack>()).get()
        assertEquals(acks, restored)
        assertTrue(restored is CachedMessageAcks)
    }

    @Test
    fun guildSettingsRoundTripEveryFieldAndReadOldPlainMap() {
        val settings = hashMapOf(
            1L to ModelNotificationSettings(
                isSuppressEveryone = true,
                isSuppressRoles = false,
                muted = true,
                muteConfig = ModelMuteConfig(1_800_000_000_000L, "2027-01-01T00:00:00.000Z"),
                derivedMute = true,
                isMobilePush = false,
                messageNotifications = ModelNotificationSettings.FREQUENCY_MENTIONS,
                guildId = 1L,
                channelOverrides = arrayListOf(
                    ModelNotificationSettings.ChannelOverride(
                        muted = true,
                        muteConfig = ModelMuteConfig(null, null),
                        derivedMute = false,
                        messageNotifications = ModelNotificationSettings.FREQUENCY_NOTHING,
                        flags = 64,
                        channelId = 99L,
                    ),
                ),
                version = 7,
                notifyHighlights = ModelNotificationSettings.HIGHLIGHTS_ENABLED,
                flags = 16,
                isMuteScheduledEvents = true,
            ),
            2L to ModelNotificationSettings(guildId = 2L, channelOverrides = arrayListOf()),
        )

        Persister.init(directory, Observable.never())
        Persister("old", emptyMap<Long, ModelNotificationSettings>()).set(settings, persist = true)
        Persister("new", emptyMap<Long, ModelNotificationSettings>()).set(
            CachedGuildSettings().apply { putAll(settings) },
            persist = true,
        )

        Persister.init(directory, Observable.never())
        assertEquals(settings, Persister("old", emptyMap<Long, ModelNotificationSettings>()).get())
        val restored = Persister("new", emptyMap<Long, ModelNotificationSettings>()).get()
        assertEquals(settings, restored)
        assertTrue(restored is CachedGuildSettings)
    }

    @Test
    fun messagesMapRoundTripsAndReadsOldPlainMap() {
        val author = User(id = 42L, username = "alice", discriminator = "0")
        val reply = com.discord.api.message.Message(
            id = 100L,
            channelId = 10L,
            author = author,
            content = "earlier",
            timestamp = UtcDateTime(1_700_000_000_000L),
        )
        val message = Message(
            id = 101L,
            channelId = 10L,
            guildId = 1L,
            author = author,
            content = "hello world",
            timestamp = UtcDateTime(1_700_000_001_000L),
            attachments = listOf(
                MessageAttachment(
                    url = "https://cdn.example/a.png",
                    size = 1234L,
                    id = 500L,
                    proxyUrl = "https://media.example/a.png",
                    filename = "a.png",
                    width = 640,
                    height = 480,
                ),
            ),
            embeds = listOf(
                MessageEmbed(
                    title = "Embed",
                    type = EmbedType.RICH,
                    description = "Desc",
                    url = null,
                    timestamp = null,
                    color = 0x5865F2,
                    footer = null,
                    image = null,
                    thumbnail = null,
                    video = null,
                    provider = null,
                    author = EmbedAuthor("Author", null, null, null),
                    fields = listOf(EmbedField("k", "v", true)),
                ),
            ),
            reactions = listOf(
                MessageReaction(
                    count = 2,
                    emoji = MessageReactionEmoji(null, "🔥", false),
                    me = true,
                    countDetails = MessageReaction.CountDetails(2, 0),
                ),
            ),
            messageReference = MessageReference(1L, 10L, 100L),
            referencedMessage = reply,
            // MESSAGE_CREATE omits member.user, leaving it null via Gson despite the Kotlin type.
            member = Gson().fromJson("""{"roles":[],"nick":"ali","pending":false,"flags":0}""", GuildMember::class.java),
            type = 19,
        )
        val leaderboard = Message(
            id = 102, channelId = 10, type = 69,
            guildSpaceData = GuildSpaceData(leaderboard = GuildSpaceData.Leaderboard(1, 3, 42, 18, secondaryValue = 127500000)),
        )
        val messages = hashMapOf<Long, List<Message>>(10L to arrayListOf(message, leaderboard))

        Persister.init(directory, Observable.never())
        Persister("msgs_old", emptyMap<Long, List<Message>>()).set(messages, persist = true)
        Persister("msgs_new", emptyMap<Long, List<Message>>()).set(
            CachedMessagesMap().apply { putAll(messages) },
            persist = true,
        )

        Persister.init(directory, Observable.never())
        assertEquals(messages, Persister("msgs_old", emptyMap<Long, List<Message>>()).get())
        val restored = Persister("msgs_new", emptyMap<Long, List<Message>>()).get()
        assertEquals(messages, restored)
        assertTrue(restored is CachedMessagesMap)
    }

    @Test
    fun `cached long sets and guild emoji map round trip and upgrade from plain collections`() {
        val setIds = linkedSetOf(100L, 200L, 300L)
        val emojis = linkedMapOf<Long, Map<Long, ModelEmojiCustom>>(
            42L to linkedMapOf(
                9001L to ModelEmojiCustom(
                    id = 9001L,
                    name = "pepe",
                    roles = arrayListOf(10L, 20L),
                    requireColons = true,
                    managed = false,
                    disambiguationIndex = 0,
                    nameDisambiguated = null,
                    animated = true,
                    usable = true,
                    available = true,
                    guildId = 42L,
                ),
            ),
        )

        Persister.init(directory, Observable.never())
        Persister("set_old", emptySet<Long>()).set(HashSet(setIds), persist = true)
        Persister("set_new", emptySet<Long>()).set(CachedLongSet().apply { addAll(setIds) }, persist = true)
        Persister("linked_new", emptySet<Long>()).set(CachedLongLinkedSet().apply { addAll(setIds) }, persist = true)
        Persister("emoji_old", emptyMap<Long, Map<Long, ModelEmojiCustom>>()).set(emojis, persist = true)
        Persister("emoji_new", emptyMap<Long, Map<Long, ModelEmojiCustom>>()).set(
            CachedGuildEmojisMap().apply { putAll(emojis) },
            persist = true,
        )

        Persister.init(directory, Observable.never())
        assertEquals(setIds, Persister("set_old", emptySet<Long>()).get())
        val restoredSet = Persister("set_new", emptySet<Long>()).get()
        assertEquals(setIds, restoredSet)
        assertTrue(restoredSet is CachedLongSet)

        val restoredLinked = Persister("linked_new", emptySet<Long>()).get()
        assertEquals(listOf(100L, 200L, 300L), restoredLinked.toList())
        assertTrue(restoredLinked is CachedLongLinkedSet)

        // Plain Kryo omits @Transient usable, while CachedGuildEmojisMap preserves usable too.
        val restoredOldEmoji = Persister("emoji_old", emptyMap<Long, Map<Long, ModelEmojiCustom>>())
            .get().getValue(42L).getValue(9001L)
        val expectedEmoji = emojis.getValue(42L).getValue(9001L)
        assertEquals(expectedEmoji.id, restoredOldEmoji.id)
        assertEquals(expectedEmoji.name, restoredOldEmoji.name)
        assertEquals(expectedEmoji.roles, restoredOldEmoji.roles)
        assertEquals(expectedEmoji.isAnimated, restoredOldEmoji.isAnimated)
        assertEquals(expectedEmoji.guildId, restoredOldEmoji.guildId)
        val restoredEmojis = Persister("emoji_new", emptyMap<Long, Map<Long, ModelEmojiCustom>>()).get()
        assertEquals(emojis, restoredEmojis)
        assertTrue(restoredEmojis is CachedGuildEmojisMap)
    }
}
