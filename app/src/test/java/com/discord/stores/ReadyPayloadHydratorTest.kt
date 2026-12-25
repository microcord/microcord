package com.discord.stores

import com.discord.api.emoji.GuildEmojisUpdate
import com.discord.api.guild.Guild
import com.discord.api.sticker.GuildStickersUpdate
import com.discord.gateway.io.IncomingParser
import com.discord.models.deserialization.gson.registerDiscordApiTypeAdapters
import com.discord.models.domain.ModelPayload
import com.discord.models.domain.ReadyGuild
import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.persister.Persister
import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import java.nio.file.Files
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import rx.schedulers.TestScheduler

class ReadyPayloadHydratorTest {
    @Test
    fun compactReadyHydratesRelationshipsDmsMembersAndPresences() {
        val (guilds, channels) = stores()
        val payload = gson.fromJson(COMPACT_READY, ModelPayload::class.java)

        val hydrated = ReadyPayloadHydrator(guilds, channels).hydrate(payload)

        assertEquals("friend", hydrated.relationships?.single()?.user?.username)
        assertEquals("friend", hydrated.privateChannels?.single()?.recipients?.single()?.username)
        assertEquals("me", hydrated.guilds?.single()?.members?.single()?.user?.username)
        assertEquals(1L, hydrated.guilds?.single()?.members?.single()?.guildId)
        assertNotNull(hydrated.guilds?.single()?.presences?.single()?.user)
    }

    @Test
    fun alreadyRunningActivityIsVisibleToLateVoiceSubscribersAfterReadyAndGuildCreate() {
        val (guilds, channels) = stores()
        val hydrator = ReadyPayloadHydrator(guilds, channels)
        val deck = ObservationDeck()
        val dispatcher = Dispatcher(storeTestScheduler("running-activity"))
        val store = StoreEmbeddedActivities(deck)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(store), deck))
        val guild = """
            {"id":"1","data_mode":"full","properties":{"id":"1","name":"Guild","features":[]},
             "activity_instances":[{"application_id":"12","composite_instance_id":"i-34-gc-1-2",
               "instance_id":"34","launch_id":"35","location":{"id":"gc-1-2","kind":"gc","channel_id":"2","guild_id":"1"},
               "participants":[{"user_id":"7","session_id":"fixture"}]}]}
        """.trimIndent()
        val ready = gson.fromJson("""{"guilds":[$guild]}""", ModelPayload::class.java)
        dispatcher.schedule { store.handleConnectionOpen(hydrator.hydrate(ready)) }

        fun assertRunning() {
            val activities = store.observeEmbeddedActivitiesForChannel(2L).toBlocking().first()
            assertEquals(listOf(7L), activities.getValue(12L).userIds)
            assertEquals("i-34-gc-1-2", store.getInstancesForChannel(2L).getValue(12L).compositeInstanceId)
        }
        assertRunning()

        dispatcher.schedule { store.handleConnectionOpen(ready.withGuilds(emptyList())) }
        assertTrue(store.getInstancesForChannel(2L).isEmpty())
        assertTrue(store.getEmbeddedActivities().isEmpty())

        val create = IncomingParser(gson).parse("""{"op":0,"t":"GUILD_CREATE","d":$guild}""")
        dispatcher.schedule {
            store.handleGuildCreate(requireNotNull(hydrator.hydratePostReadyGuild(create.data as ReadyGuild)))
        }
        assertRunning()
    }

    @Test
    fun unresolvedMembersAndPresencesArePreserved() {
        val (guilds, channels) = stores()
        val payload = gson.fromJson(UNRESOLVED_READY, ModelPayload::class.java)

        val hydrated = ReadyPayloadHydrator(guilds, channels).hydrate(payload).guilds!!.single()

        assertEquals(404L, hydrated.members!!.single().userId)
        assertEquals(405L, hydrated.presences!!.single().userId)
        assertNull(hydrated.presences!!.single().user)
    }

    @Test
    fun omittedGuildWithoutCacheReturnsError() {
        val (guilds, channels) = stores()
        val payload = gson.fromJson(OMITTED_READY, ModelPayload::class.java)

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(payload)

        assertSame(ReadyPayloadHydrator.HydrateResult.Error, result)
    }

    @Test
    fun omittedGuildCarriesCachedMetadataAndMergesOnlyNonzeroLastMessageIds() {
        val (guilds, channels) = stores()
        val cachedPayload = gson.fromJson(CACHED_READY, ModelPayload::class.java)
        guilds.handleConnectionOpen(cachedPayload)
        channels.handleConnectionOpen(cachedPayload)
        val incoming = gson.fromJson(OMITTED_READY, ModelPayload::class.java)

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(incoming)
            as ReadyPayloadHydrator.HydrateResult.Success
        val cached = cachedPayload.guilds!!.single()
        val hydrated = result.payload.guilds!!.single()

        assertEquals(scalars(cached), scalars(hydrated))
        assertEquals(7, hydrated.premiumSubscriptionCount)
        assertEquals(8, hydrated.memberCount)
        assertEquals(listOf(99L, 123L), hydrated.channels!!.map { it.lastMessageId })
        assertNull(hydrated.channelUpdates)
        assertEquals(cached.roles, hydrated.roles)
    }

    @Test
    fun clientStateV2PartialGuildMergesCachedEntities() {
        val (guilds, channels) = stores()
        val cachedPayload = gson.fromJson(CACHED_READY, ModelPayload::class.java)
        guilds.handleConnectionOpen(cachedPayload)
        channels.handleConnectionOpen(cachedPayload)

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(
            gson.fromJson(V2_PARTIAL_READY, ModelPayload::class.java),
        ) as ReadyPayloadHydrator.HydrateResult.Success
        val guild = result.payload.guilds!!.single()

        assertEquals(20L, guild.version)
        assertEquals(listOf(11L), guild.channels!!.map { it.id })
        assertEquals(123L, guild.channels!!.single().lastMessageId)
        assertEquals("cached-name", guild.name)
        assertEquals(emptyList<Long>(), result.payload.privateChannels!!.map { it.id })
    }

    @Test
    fun partialGuildWithoutCachedChannelsReturnsError() {
        val (guilds, channels) = stores()
        guilds.handleConnectionOpen(gson.fromJson(CACHED_READY, ModelPayload::class.java))

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(
            gson.fromJson(V2_PARTIAL_READY, ModelPayload::class.java),
        )

        assertSame(ReadyPayloadHydrator.HydrateResult.Error, result)
    }

    @Test
    fun privateChannelsDoNotMergeCachedMembershipIntoReady() {
        val (guilds, channels) = stores()
        val cachedPayload = gson.fromJson(CACHED_READY, ModelPayload::class.java)
        guilds.handleConnectionOpen(cachedPayload)
        channels.handleConnectionOpen(cachedPayload)

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(
            gson.fromJson(V2_PRIVATE_CHANNEL_DELTA_ONLY, ModelPayload::class.java),
        ) as ReadyPayloadHydrator.HydrateResult.Success

        assertEquals(emptyList<Long>(), result.payload.privateChannels!!.map { it.id })
    }

    @Test
    fun emptyInitialPrivateChannelsDoNotRequireACache() {
        val (guilds, channels) = stores()

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(
            gson.fromJson(V2_PRIVATE_CHANNEL_DELTA_ONLY, ModelPayload::class.java),
        )

        assertEquals(emptyList<com.discord.api.channel.Channel>(),
            (result as ReadyPayloadHydrator.HydrateResult.Success).payload.privateChannels)
    }

    @Test
    fun fullPrivateChannelSyncPrunesCachedChannels() {
        val (guilds, channels) = stores()
        val cachedPayload = gson.fromJson(CACHED_READY, ModelPayload::class.java)
        guilds.handleConnectionOpen(cachedPayload)
        channels.handleConnectionOpen(cachedPayload)

        val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(
            gson.fromJson(V2_PRIVATE_CHANNEL_DELTA_ONLY, ModelPayload::class.java),
        ) as ReadyPayloadHydrator.HydrateResult.Success

        assertEquals(emptyList<Any>(), result.payload.privateChannels)
    }

    @Test
    fun expressionsSurviveMemberlessPartialReadyAndClearOnlyOnExplicitEmptyLists() {
        Persister.init(Files.createTempDirectory("ready-expressions").toFile())
        val dispatcher = Dispatcher(storeTestScheduler("ready-expressions"))
        val deck = ObservationDeck()
        val guilds = StoreGuilds(StoreUser(dispatcher = dispatcher, observationDeck = deck), dispatcher, deck)
        val channels = StoreChannels(dispatcher, deck)
        val emoji = StoreEmojiCustom(guilds)
        val stickers = StoreGuildStickers(dispatcher, deck) {}
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(guilds, channels, emoji, stickers), deck))
        val cached = gson.fromJson(CACHED_READY, ModelPayload::class.java)
        dispatcher.schedule {
            guilds.handleConnectionOpen(cached)
            channels.handleConnectionOpen(cached)
        }
        dispatcher.schedule {
            guilds.handleEmojiUpdate(gson.fromJson(
                """{"guild_id":1,"emojis":[{"id":9001,"name":"new","roles":[],"available":true}]}""",
                GuildEmojisUpdate::class.java,
            ))
        }
        assertEquals(9001L, guilds.getGuild(1)!!.emojis.single().id)
        dispatcher.schedule {
            guilds.handleStickersUpdate(gson.fromJson(
                """{"guild_id":1,"stickers":[{"id":42,"guild_id":1,"name":"new","format_type":1,"tags":"","type":2}]}""",
                GuildStickersUpdate::class.java,
            ))
        }
        assertEquals(42L, guilds.getGuild(1)!!.stickers.single().id)

        val rename = gson.fromJson("""{"id":1,"name":"Renamed"}""", Guild::class.java)
        val partial = gson.fromJson(
            """{"v":9,"user":{"id":2,"username":"u","discriminator":"0"},"guilds":[{"id":1,"data_mode":"partial","version":5,"partial_updates":{}}]}""",
            ModelPayload::class.java,
        )
        dispatcher.schedule {
            guilds.handleGuildAdd(rename)
            val result = ReadyPayloadHydrator(guilds, channels).hydrateReadyPayload(partial)
                as ReadyPayloadHydrator.HydrateResult.Success
            guilds.handleConnectionOpen(result.payload)
            emoji.handleConnectionOpen(result.payload)
            stickers.handleConnectionOpen(result.payload)
            stickers.handleGuildCreateOrUpdate(rename)
        }
        assertEquals(setOf(9001L), emoji.getEmojiForGuild(1).keys)
        assertEquals(setOf(42L), stickers.getStickersForGuild(1).keys)

        val clear = gson.fromJson("""{"id":1,"name":"Renamed","emojis":[],"stickers":[]}""", Guild::class.java)
        dispatcher.schedule {
            guilds.handleGuildAdd(clear)
            emoji.handleGuildAdd(clear)
            stickers.handleGuildCreateOrUpdate(clear)
        }
        assertTrue(guilds.getGuild(1)!!.emojis.isEmpty())
        assertTrue(guilds.getGuild(1)!!.stickers.isEmpty())
        assertTrue(emoji.getEmojiForGuild(1).isEmpty())
        assertTrue(stickers.getStickersForGuild(1).isEmpty())
    }

    private fun stores(): Pair<StoreGuilds, StoreChannels> {
        Persister.init(Files.createTempDirectory("ready-hydrator").toFile())
        val dispatcher = Dispatcher(TestScheduler())
        val deck = ObservationDeck()
        return StoreGuilds(StoreUser(dispatcher = dispatcher, observationDeck = deck), dispatcher, deck) to
            StoreChannels(dispatcher, deck)
    }

    private fun scalars(guild: com.discord.api.guild.Guild) = listOf(
        guild.name,
        guild.description,
        guild.defaultMessageNotifications,
        guild.region,
        guild.ownerId,
        guild.icon,
        guild.verificationLevel,
        guild.explicitContentFilter,
        guild.mfaLevel,
        guild.afkTimeout,
        guild.afkChannelId,
        guild.systemChannelId,
        guild.features,
        guild.banner,
        guild.splash,
        guild.premiumTier,
        guild.systemChannelFlags,
        guild.rulesChannelId,
        guild.publicUpdatesChannelId,
        guild.preferredLocale,
        guild.maxVideoChannelUsers,
        guild.vanityUrlCode,
        guild.safetyAlertsChannelId,
        guild.premiumProgressBarEnabled,
        guild.nsfwLevel,
        guild.ownerConfiguredContentLevel,
        guild.incidentsData,
        guild.officialMessageColor,
    )

    companion object {
        private val gson = GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC)
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerDiscordApiTypeAdapters().create()
        private val COMPACT_READY = """
            {
              "user":{"id":7,"username":"me","discriminator":"0000"},
              "users":[{"id":8,"username":"friend","discriminator":"0001"}],
              "relationships":[{"id":8,"user_id":8,"type":1}],
              "private_channels":[{"id":20,"type":1,"recipient_ids":[8]}],
              "guilds":[{"id":1,"name":"Guild","owner_id":9,"nsfw_level":0,"roles":[{"id":1,"name":"@everyone","permissions":1024}],"channels":[{"id":10,"guild_id":1,"type":0,"name":"general"}],"features":[]}],
              "merged_members":[[{"guild_id":1,"user_id":7,"roles":[1],"pending":false}]],
              "merged_presences":{"friends":[],"guilds":[[{"user_id":8,"status":"online"}]]}
            }
        """.trimIndent()
        private val CACHED_READY = """
            {
              "users":[],
              "private_channels":[{"id":20,"type":1,"recipient_ids":[]}],
              "guilds":[{
                 "id":1,"name":"cached-name","description":"cached-description","nsfw_level":1,
                "default_message_notifications":2,"region":"cached-region","owner_id":42,
                "icon":"cached-icon","verification_level":3,"explicit_content_filter":2,
                "mfa_level":1,"afk_timeout":300,"afk_channel_id":101,"system_channel_id":102,
                "features":["BANNER","COMMUNITY"],"member_count":70,"banner":"cached-banner",
                "splash":"cached-splash","premium_tier":3,"premium_subscription_count":77,
                "system_channel_flags":12,"rules_channel_id":103,"public_updates_channel_id":104,
                 "preferred_locale":"tr","max_video_channel_users":25,"vanity_url_code":"cached-vanity",
                 "safety_alerts_channel_id":105,"premium_progress_bar_enabled":true,
                 "owner_configured_content_level":2,"incidents_data":{},"official_message_color":123,
                "roles":[{"id":1,"name":"@everyone","permissions":1024}],
                "channels":[
                  {"id":10,"guild_id":1,"type":0,"name":"one","last_message_id":99},
                  {"id":11,"guild_id":1,"type":0,"name":"two","last_message_id":100}
                ]
              }]
            }
        """.trimIndent()
        private val UNRESOLVED_READY = """
            {
              "users":[],
              "guilds":[{
                 "id":1,"name":"Guild","owner_id":9,"nsfw_level":0,"features":[],
                "members":[{"guild_id":1,"user_id":404,"roles":[],"pending":false}],
                "presences":[{"user_id":405,"status":"online"}]
              }]
            }
        """.trimIndent()
        private val OMITTED_READY = """
            {
              "users":[],
              "guilds":[{
                 "id":1,"name":"incoming-name","description":"incoming-description","nsfw_level":0,
                "default_message_notifications":0,"region":"incoming-region","owner_id":5,
                "icon":"incoming-icon","verification_level":0,"explicit_content_filter":0,
                "mfa_level":0,"afk_timeout":60,"afk_channel_id":201,"system_channel_id":202,
                "features":[],"member_count":8,"banner":"incoming-banner","splash":"incoming-splash",
                "premium_tier":0,"premium_subscription_count":7,"system_channel_flags":0,
                "rules_channel_id":203,"public_updates_channel_id":204,"preferred_locale":"en-US",
                "max_video_channel_users":5,"vanity_url_code":"incoming-vanity","roles":[],
                "guild_hashes":{
                  "version":1,
                  "metadata":{"hash":"m","omitted":true},
                  "channels":{"hash":"c","omitted":true},
                  "roles":{"hash":"r","omitted":true}
                },
                "channel_updates":[
                  {"id":10,"guild_id":1,"type":0,"last_message_id":0},
                  {"id":11,"guild_id":1,"type":0,"last_message_id":123}
                ]
              }]
            }
        """.trimIndent()
        private val V2_PARTIAL_READY = """
            {
              "users":[],
              "private_channels":[],
              "guilds":[{
                "id":1,"data_mode":"partial","version":20,"member_count":8,
                "partial_updates":{
                  "channels":[{"id":11,"guild_id":1,"type":0,"name":"two","last_message_id":123,"version":20}],
                  "deleted_channel_ids":[10]
                }
              }]
            }
        """.trimIndent()
        private val V2_PRIVATE_CHANNEL_DELTA_ONLY = """
            {
              "users":[],
              "private_channels":[],
              "guilds":[]
            }
        """.trimIndent()
    }
}
