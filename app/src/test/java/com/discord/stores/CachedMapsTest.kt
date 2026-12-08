package com.discord.stores

import com.discord.models.domain.ModelMuteConfig
import com.discord.models.domain.ModelNotificationSettings
import com.discord.utilities.persister.Persister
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
}
