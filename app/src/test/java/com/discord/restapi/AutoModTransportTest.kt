package com.discord.restapi

import com.discord.api.guild.automod.AutoModAction
import com.discord.api.guild.automod.AutoModActionMetadata
import com.discord.api.guild.automod.AutoModRule
import com.discord.api.guild.automod.AutoModTriggerMetadata
import com.discord.utilities.analytics.AnalyticSuperProperties
import com.discord.utilities.rest.RestAPI
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoModTransportTest {
    private val server = MockWebServer()

    @After
    fun tearDown() {
        RestAPI.reset()
        server.shutdown()
    }

    @Test
    fun rulesRoundTripThroughTheDefaultClient() {
        server.enqueue(MockResponse().setBody("[$RULE]"))
        server.enqueue(MockResponse().setBody(RULE))
        server.enqueue(MockResponse().setBody(RULE))
        server.enqueue(MockResponse().setResponseCode(204))
        RestAPI.install(RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES), emptyList())

        val rule = RestAPI.api.getAutoModRules(5).toBlocking().single().single()
        assertEquals(9L, rule.id)
        assertEquals(AutoModRule.TRIGGER_KEYWORD, rule.triggerType)
        assertEquals(listOf("bad"), rule.triggerMetadata?.keywordFilter)
        assertEquals(listOf("a+"), rule.triggerMetadata?.regexPatterns)
        assertEquals(77L, rule.actions!![1].metadata?.channelId)
        assertEquals(listOf(3L), rule.exemptRoles)
        assertTrue(rule.enabled)

        val body = RestAPIParams.AutoModRuleBody(
            name = "Rule",
            eventType = AutoModRule.EVENT_MESSAGE_SEND,
            triggerType = AutoModRule.TRIGGER_KEYWORD,
            triggerMetadata = AutoModTriggerMetadata(keywordFilter = listOf("bad")),
            actions = listOf(AutoModAction(AutoModAction.USER_COMMUNICATION_DISABLED, AutoModActionMetadata(durationSeconds = 60))),
            enabled = true,
            exemptRoles = emptyList(),
            exemptChannels = emptyList(),
        )
        RestAPI.api.createAutoModRule(5, body).toBlocking().single()
        RestAPI.api.updateAutoModRule(5, 9, body.copy(triggerType = null)).toBlocking().single()
        RestAPI.api.deleteAutoModRule(5, 9).toBlocking().subscribe()

        val requests = List(4) { checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        requests.forEach { request ->
            assertEquals(AnalyticSuperProperties.USER_AGENT, request.getHeader("User-Agent"))
            assertEquals(AnalyticSuperProperties.superPropertiesStringBase64, request.getHeader("X-Super-Properties"))
            assertEquals(TimeZone.getDefault().id, request.getHeader("X-Discord-Timezone"))
        }
        assertEquals(listOf("GET", "POST", "PATCH", "DELETE"), requests.map { it.method })
        assertEquals("/api/v9/guilds/5/auto-moderation/rules", requests[0].path)
        assertEquals("/api/v9/guilds/5/auto-moderation/rules", requests[1].path)
        assertEquals("/api/v9/guilds/5/auto-moderation/rules/9", requests[2].path)
        assertEquals("/api/v9/guilds/5/auto-moderation/rules/9", requests[3].path)

        val created = requests[1].body.readUtf8()
        assertTrue(created, created.contains("\"trigger_type\":1"))
        assertTrue(created, created.contains("\"trigger_metadata\":{\"keyword_filter\":[\"bad\"]}"))
        assertTrue(created, created.contains("\"actions\":[{\"type\":3,\"metadata\":{\"duration_seconds\":60}}]"))
        assertTrue(created, created.contains("\"exempt_roles\":[]"))
        val updated = requests[2].body.readUtf8()
        assertFalse(updated, updated.contains("trigger_type"))
    }

    private companion object {
        const val RULE = """{"id":"9","guild_id":"5","name":"Rule","creator_id":"1","event_type":1,"trigger_type":1,
            "trigger_metadata":{"keyword_filter":["bad"],"regex_patterns":["a+"],"allow_list":[]},
            "actions":[{"type":1,"metadata":{}},{"type":2,"metadata":{"channel_id":"77"}}],
            "enabled":true,"exempt_roles":["3"],"exempt_channels":[]}"""
    }
}
