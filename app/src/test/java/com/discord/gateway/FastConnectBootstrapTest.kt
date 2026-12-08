package com.discord.gateway

import com.discord.gateway.io.IdentifyClientState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class FastConnectBootstrapTest {
    @After
    fun tearDown() {
        FastConnectBootstrap.resetForTesting()
    }

    @Test
    fun adoptKeepsBootstrapIdentifyAndPropertiesUntilAttach() {
        val bootstrapIdentify = IdentifyData(
            "cached-token",
            IdentifyClientState(
                guildVersions = mapOf(1L to 42L),
                highestLastMessageId = 99L,
                readStateVersion = 1,
                userGuildSettingsVersion = 2,
            ),
        )
        val bootstrapProperties = mapOf("is_fast_connect" to true)
        FastConnectBootstrap.seedForTesting(bootstrapIdentify, bootstrapProperties)

        val liveIdentify = IdentifyData(
            "live-token",
            IdentifyClientState(
                guildVersions = mapOf(1L to 43L),
                highestLastMessageId = 100L,
                readStateVersion = 3,
                userGuildSettingsVersion = 4,
            ),
        )
        val liveProperties = mapOf("is_fast_connect" to false)
        var liveReady = false
        FastConnectBootstrap.adopt(
            identifyDataProvider = { if (liveReady) liveIdentify else null },
            identifyProperties = { liveProperties },
        )

        // Before attach(), even though the live provider still returns null, Fast Connect keeps
        // its bootstrap token and CLIENT_STATE_V2 so an open socket does not disconnect with 4004.
        assertEquals(bootstrapIdentify, FastConnectBootstrap.currentIdentifyData())
        assertEquals(bootstrapProperties, FastConnectBootstrap.currentIdentifyProperties())

        liveReady = true
        FastConnectBootstrap.attach(object : GatewayEventHandler {
            override fun handleConnected(connected: Boolean) = Unit
            override fun handleConnectionReady(connectionReady: Boolean) = Unit
            override fun handleFreshSession() = Unit
            override fun handleDisconnect(authenticationFailed: Boolean) = Unit
            override fun handleDispatch(type: String?, data: Any) = Unit
        })

        assertEquals(liveIdentify, FastConnectBootstrap.currentIdentifyData())
        assertEquals(liveProperties, FastConnectBootstrap.currentIdentifyProperties())
    }
}
