package com.discord.stores

import com.discord.api.channel.Channel
import com.discord.api.guild.Guild
import com.discord.models.deserialization.gson.registerDiscordApiTypeAdapters
import com.discord.models.domain.ModelPayload
import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.persister.Persister
import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rx.Observable
import rx.schedulers.Schedulers

class StoreGuildsChannelsTest {
    private val directory = Files.createTempDirectory("guild-channel-stores").toFile()
    private val dispatcher = Dispatcher(Schedulers.from(Executor { command -> Thread(command).apply { start(); join() } }))
    private val deck = ObservationDeck()
    private val users by lazy { StoreUser(dispatcher = dispatcher, observationDeck = deck) }
    private val guilds by lazy { StoreGuilds(users, dispatcher, deck) }
    private val channels by lazy {
        StoreChannels(dispatcher, deck, { Observable.just(mapOf(10L to 1024L)) }, isAuthenticated = { true })
    }

    @Before fun setUp() {
        Persister.init(directory)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(users, guilds, channels), deck))
        dispatcher.schedule { users.handleConnectionOpen(userPayload()) }
    }

    @After fun tearDown() { directory.deleteRecursively() }

    @Test fun readyHydratesEveryIndexAndPublishesStableSnapshots() {
        val payload = ModelPayload().withGuilds(listOf(readyGuild()))
        payload.privateChannels = listOf(channel(20, Channel.DM, 0, "dm"))

        dispatcher.schedule {
            guilds.handleConnectionOpen(payload)
            channels.handleConnectionOpen(payload)
        }
        val guildSnapshot = guilds.getGuilds()
        val channelSnapshot = channels.getChannelsForGuild(1)

        assertEquals("Guild", guilds.getGuild(1)?.name)
        assertEquals(setOf(5L), guilds.getRoles()[1]?.keys)
        assertEquals("member", guilds.getMember(1, 7)?.nick)
        assertEquals(1_640_995_200_000L, guilds.getGuildsJoinedAt()[1])
        assertEquals(setOf(10L), channelSnapshot.keys)
        assertEquals(1L, channels.getChannel(11)?.guildId)
        assertEquals("thread", channels.getChannelNames()[11])
        assertEquals(setOf(20L), channels.getChannelsForGuild(0).keys)
        assertTrue(channels.getInitializedForAuthedUser())

        dispatcher.schedule { channels.handleChannelOrThreadCreateOrUpdate(channel(12, Channel.GUILD_TEXT, 1, "new")) }
        assertEquals(setOf(10L), channelSnapshot.keys)
        assertNotSame(channelSnapshot, channels.getChannelsForGuild(1))
        assertEquals(setOf(1L), guildSnapshot.keys)
    }

    @Test fun readersShareOneMapPerSnapshotAndThreadObserversIgnoreUnrelatedChanges() {
        val selected = mutableListOf<Channel?>()
        val matches = mutableListOf<Map<Long, Channel>>()
        val selection = channels.observeChannel(11).subscribe(selected::add)
        val threads = channels.observeThreadsFromMessages(listOf(10L, 11L, 11L, 99L)).subscribe(matches::add)
        try {
            dispatcher.schedule { channels.handleConnectionOpen(ModelPayload().withGuilds(listOf(readyGuild()))) }
            val first = channels.getAllChannels()
            assertSame(first, channels.observeAllChannels().toBlocking().first())
            assertSame(first, channels.getAllChannels())
            assertEquals(setOf(10L, 11L), first.keys)
            assertEquals(setOf(11L), matches.last().keys)
            assertEquals(first[11L], selected.last())

            dispatcher.schedule { channels.handleConnectionOpenSupplemental(listOf(channel(20, Channel.DM, 0, "dm")), emptyMap()) }
            assertEquals("general", channels.getChannelNames()[10L])
            assertEquals("thread", channels.getChannelNames()[11L])
            assertEquals("dm", channels.getChannelNames()[20L])
            assertEquals(2, matches.size)
            assertEquals(2, selected.size)

            dispatcher.schedule { channels.handleChannelOrThreadDelete(first.getValue(11L)) }
            assertEquals(listOf(null, first[11L], null), selected)
            assertEquals(3, matches.size)
            assertTrue(matches.last().isEmpty())
            assertEquals(setOf(10L, 11L), first.keys)
            assertEquals(setOf(10L, 20L), channels.getAllChannels().keys)
            assertSame(channels.observeGuildAndPrivateChannels().toBlocking().first(), channels.getAllChannels())
        } finally {
            selection.unsubscribe()
            threads.unsubscribe()
        }
    }

    @Test fun previewGuildChannelsStayVisibleButAreExcludedFromTheDiskCache() {
        val cache = Persister<List<Channel>>("preview_channels", emptyList(), preload = false)
        val preview = StoreChannels(dispatcher, deck, getLurkingGuildIds = { listOf(1L) }, channelsCache = cache)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(preview), deck))
        dispatcher.schedule {
            preview.handleGuildAdd(readyGuild())
            preview.handleChannelOrThreadCreateOrUpdate(channel(20, Channel.DM, 0, "dm"))
            preview.handleChannelOrThreadCreateOrUpdate(channel(30, Channel.GUILD_TEXT, 2, "joined"))
        }
        assertEquals(setOf(10L, 11L, 20L, 30L), preview.getAllChannels().keys)
        assertTrue(cache.persistNow())
        val restored = Persister<List<Channel>>(cache.key, emptyList(), preload = false).get()
        assertEquals(setOf(20L, 30L), restored.map { it.id }.toSet())
    }

    @Test fun unavailableDeleteThreadEventsAndResetMatchReferenceSemantics() {
        val available = readyGuild()
        dispatcher.schedule {
            guilds.handleGuildAdd(available)
            channels.handleGuildAdd(available)
            guilds.handleGuildRemove(unavailableGuild())
            channels.handleChannelOrThreadDelete(channel(11, Channel.PUBLIC_THREAD, 1, "thread", 10))
        }

        // GUILD_DELETE always drops the guild from the live map, even when it is only becoming
        // unavailable; the id survives in the unavailable set so the sidebar can grey it out.
        assertNull(guilds.getGuild(1))
        assertEquals(setOf(1L), guilds.getUnavailableGuilds())
        assertNull(channels.getChannel(11))

        dispatcher.schedule {
            guilds.reset()
            channels.reset()
        }
        assertTrue(guilds.getGuilds().isEmpty())
        assertTrue(channels.getChannelsForGuild(0).isEmpty())
        assertFalse(channels.getInitializedForAuthedUser())
    }

    @Test fun supplementalReconcilesCachedDmsClosedWhileOffline() {
        val closed = channel(20, Channel.DM, 0, "closed")
        val initial = channel(21, Channel.DM, 0, "initial")
        val lazy = channel(22, Channel.DM, 0, "lazy")
        dispatcher.schedule {
            channels.handleChannelOrThreadCreateOrUpdate(closed)
            channels.handleChannelOrThreadCreateOrUpdate(initial)
        }
        assertTrue(Persister.persistAll())
        val restored = StoreChannels(dispatcher, deck)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(restored), deck))
        dispatcher.schedule { restored.init() }
        assertEquals(setOf(20L, 21L), restored.getChannelsForGuild(0).keys)

        val ready = ModelPayload().apply {
            privateChannels = listOf(initial)
        }.withGuilds(emptyList())
        dispatcher.schedule {
            val hydrated = ReadyPayloadHydrator(guilds, restored).hydrate(ready)
            restored.handleConnectionOpen(hydrated)
        }
        assertEquals(setOf(20L, 21L), restored.getChannelsForGuild(0).keys)
        dispatcher.schedule { restored.handleConnectionOpenSupplemental(listOf(lazy), emptyMap()) }
        assertEquals(setOf(21L, 22L), restored.getChannelsForGuild(0).keys)
        assertNull(restored.getChannel(20))
        assertFalse(restored.getChannelNames().containsKey(20L))

        // Ordinary persistence now saves only the reconciled server membership.
        assertTrue(Persister.persistAll())
        assertEquals(setOf(21L, 22L), Persister<List<Channel>>(
            StoreChannels.CHANNELS_CACHE_KEY, emptyList(), preload = false,
        ).get().map { it.id }.toSet())
    }

    @Test fun emptySupplementalPrunesClosedDmsAndNewReadyReplacesInitialMembership() {
        val old = channel(20, Channel.DM, 0, "old")
        val initial = channel(21, Channel.DM, 0, "initial")
        dispatcher.schedule {
            channels.handleChannelOrThreadCreateOrUpdate(old)
            channels.handleConnectionOpen(ModelPayload().apply { privateChannels = listOf(initial) })
            channels.handleConnectionOpenSupplemental(emptyList(), emptyMap())
        }
        assertEquals(setOf(21L), channels.getChannelsForGuild(0).keys)

        dispatcher.schedule { channels.handleConnectionOpen(ModelPayload().apply { privateChannels = emptyList() }) }
        assertEquals(setOf(21L), channels.getChannelsForGuild(0).keys)
        dispatcher.schedule { channels.handleConnectionOpenSupplemental(emptyList(), emptyMap()) }
        assertTrue(channels.getChannelsForGuild(0).isEmpty())

        dispatcher.schedule { channels.handleChannelOrThreadCreateOrUpdate(old) }
        assertEquals(setOf(20L), channels.getChannelsForGuild(0).keys)
        dispatcher.schedule {
            channels.reset()
            channels.handleConnectionOpenSupplemental(emptyList(), emptyMap())
        }
        assertTrue(channels.getChannelsForGuild(0).isEmpty())
    }

    @Test fun exactCacheVersionsRestoreGuildsRolesJoinedAtAndChannels() {
        dispatcher.schedule {
            guilds.handleGuildAdd(readyGuild())
            channels.handleGuildAdd(readyGuild())
        }
        Persister.persistAll()

        Persister.init(directory)
        val restoredUsers = StoreUser(dispatcher = dispatcher, observationDeck = deck)
        val restoredGuilds = StoreGuilds(restoredUsers, dispatcher, deck)
        val restoredChannels = StoreChannels(dispatcher, deck, isAuthenticated = { true })
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(restoredUsers, restoredGuilds, restoredChannels), deck))
        dispatcher.schedule {
            restoredUsers.handleConnectionOpen(userPayload())
            restoredGuilds.restore()
            restoredChannels.init()
        }

        assertEquals("Guild", restoredGuilds.getGuild(1)?.name)
        assertEquals(setOf(5L), restoredGuilds.getRoles()[1]?.keys)
        assertEquals(1_640_995_200_000L, restoredGuilds.getGuildsJoinedAt()[1])
        assertEquals(setOf(10L), restoredChannels.getChannelsForGuild(1).keys)
        assertEquals("STORE_CHANNELS_V26", StoreChannels.CHANNELS_CACHE_KEY)
    }

    private fun readyGuild() = gson.fromJson(
        """{"id":1,"name":"Guild","owner_id":7,"unavailable":false,"roles":[{"id":5,"name":"role","color":0,"hoist":false,"position":1,"permissions":0,"managed":false,"mentionable":false}],"emojis":[],"stickers":[],"features":[],"members":[{"guild_id":1,"user":{"id":7,"username":"me"},"roles":[5],"nick":"member","joined_at":"2022-01-01T00:00:00","pending":false}],"channels":[{"id":10,"type":0,"guild_id":1,"name":"general"}],"threads":[{"id":11,"type":11,"guild_id":1,"name":"thread","parent_id":10}]}""",
        Guild::class.java,
    )

    private fun unavailableGuild() = gson.fromJson(
        """{"id":1,"name":"Guild","owner_id":7,"unavailable":true,"features":[]}""",
        Guild::class.java,
    )

    private fun userPayload() = gson.fromJson(
        """{"user":{"id":7,"username":"me","discriminator":"0000"},"guilds":[],"private_channels":[]}""",
        ModelPayload::class.java,
    )

    private fun channel(id: Long, type: Int, guildId: Long, name: String, parentId: Long = 0) = gson.fromJson(
        """{"id":$id,"type":$type,"guild_id":$guildId,"name":"$name","parent_id":$parentId}""",
        Channel::class.java,
    )

    companion object {
        private val gson = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerDiscordApiTypeAdapters().create()
    }
}
