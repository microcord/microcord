package com.discord.stores

import android.content.SharedPreferences
import com.discord.api.emoji.GuildEmojisUpdate
import com.discord.api.message.Message
import com.discord.api.sticker.GuildStickersUpdate
import com.discord.models.deserialization.gson.registerDiscordApiTypeAdapters
import com.google.gson.FieldNamingPolicy
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.discord.utilities.persister.Persister

class StoreClientDataStateTest {
    @Test
    fun `cold start retains committed versions including private channels`() {
        Persister.init(Files.createTempDirectory("client-state-cold-start").toFile())
        val cached = StoreClientDataState.ClientDataState(
            guildVersions = mapOf(1L to 9L), highestLastMessageId = 100L,
            readStateVersion = 3, userGuildSettingsVersion = 4, privateChannelsVersion = 200L,
            apiCodeVersion = 1, initialGuildId = 1L,
        )
        Persister(StoreClientDataState.CACHE_KEY, StoreClientDataState.ClientDataState()).set(cached, persist = true)

        val store = StoreClientDataState()
        store.init()
        store.snapshotData()

        assertEquals(cached, store.getClientDataState())
        assertEquals(cached.toIdentifyData(), store.getClientDataState().toIdentifyData())
    }

    @Test
    fun `cold start drops versions for data the caches lost`() {
        Persister.init(Files.createTempDirectory("client-state-lost-cache").toFile())
        val cached = StoreClientDataState.ClientDataState(
            guildVersions = mapOf(1L to 9L, 2L to 8L), privateChannelsVersion = 200L,
        )
        Persister(StoreClientDataState.CACHE_KEY, StoreClientDataState.ClientDataState()).set(cached, persist = true)

        val store = StoreClientDataState()
        store.init(isGuildCached = { it == 1L }, arePrivateChannelsCached = { false })
        store.snapshotData()

        assertEquals(mapOf(1L to 9L), store.getClientDataState().guildVersions)
        assertEquals(null, store.getClientDataState().privateChannelsVersion)
    }

    @Test
    fun `stale cache signature requests full read state and guild settings`() {
        Persister.init(Files.createTempDirectory("client-state-read-resync").toFile())
        val cached = StoreClientDataState.ClientDataState(readStateVersion = 3, userGuildSettingsVersion = 4)
        Persister(StoreClientDataState.CACHE_KEY, StoreClientDataState.ClientDataState()).set(cached, persist = true)

        val store = StoreClientDataState()
        store.init(isCacheSignatureCurrent = { false })
        store.snapshotData()

        assertEquals(-1, store.getClientDataState().readStateVersion)
        assertEquals(-1, store.getClientDataState().userGuildSettingsVersion)
    }

    @Test
    fun `entity updates retain the highest guild version`() {
        val gson = GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create()
        Persister.init(Files.createTempDirectory("client-state-v2").toFile())
        val store = StoreClientDataState()

        store.handleEmojiUpdate(
            gson.fromJson("""{"guildId":1,"emojis":[{"id":2,"name":"e","version":7}]}""", GuildEmojisUpdate::class.java),
        )
        store.handleStickersUpdate(
            gson.fromJson("""{"guildId":1,"stickers":[{"id":3,"name":"s","description":"","tags":"","formatType":1,"type":2,"version":9}]}""", GuildStickersUpdate::class.java),
        )
        store.snapshotData()

        assertEquals(9L, store.getClientDataState().guildVersions[1L])
    }

    @Test
    fun `connection refresh does not persist an empty intermediate state`() {
        Persister.init(Files.createTempDirectory("client-state-v2-refresh").toFile())
        val cached = StoreClientDataState.ClientDataState(guildVersions = mapOf(1L to 9L))
        Persister(StoreClientDataState.CACHE_KEY, StoreClientDataState.ClientDataState()).set(cached, persist = true)

        StoreClientDataState().clear(persist = false)

        assertEquals(
            cached,
            Persister(StoreClientDataState.CACHE_KEY, StoreClientDataState.ClientDataState()).get(),
        )
    }

    @Test
    fun `direct messages advance only the private channel version`() {
        Persister.init(Files.createTempDirectory("client-state-v2-messages").toFile())
        val gson = GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerDiscordApiTypeAdapters().create()
        val store = StoreClientDataState()

        store.handleMessageCreate(gson.fromJson("""{"id":100,"channel_id":10,"guild_id":1}""", Message::class.java))
        store.handleMessageCreate(gson.fromJson("""{"id":200,"channel_id":20}""", Message::class.java))
        store.snapshotData()

        assertEquals(100L, store.getClientDataState().highestLastMessageId)
        assertEquals(200L, store.getClientDataState().privateChannelsVersion)
    }

    @Test
    fun `fast connect state is ignored when cache layout signature is absent or stale`() {
        val state = StoreClientDataState.ClientDataState(guildVersions = mapOf(1L to 9L), readStateVersion = 3)
        val json = Gson().toJson(state)
        fun prefs(values: Map<String, String>): SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            if (method.name == "getString") values[args[0] as String] ?: args[1] else null
        } as SharedPreferences

        val fastConnectKey = "STORE_CLIENT_DATA_STATE_V3_FAST_CONNECT_TX3"
        // Legacy upgrade: no layout signature saved yet.
        assertNull(StoreClientDataState.readFastConnectState(prefs(mapOf(fastConnectKey to json))))
        // Schema bump: stale layout signature.
        assertNull(
            StoreClientDataState.readFastConnectState(
                prefs(mapOf(fastConnectKey to json, StoreClientDataState.FAST_CONNECT_LAYOUT_KEY to "old-layout")),
            ),
        )
        // Matching layout signature: returns the cached state for warm Fast Connect.
        assertEquals(
            state,
            StoreClientDataState.readFastConnectState(
                prefs(
                    mapOf(
                        fastConnectKey to json,
                        StoreClientDataState.FAST_CONNECT_LAYOUT_KEY to StoreClientDataState.CURRENT_CACHE_LAYOUT_SIGNATURE,
                    ),
                ),
            ),
        )
    }
}
