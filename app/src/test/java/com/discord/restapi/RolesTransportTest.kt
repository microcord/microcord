package com.discord.restapi

import com.discord.api.role.GuildRoleColors
import com.discord.utilities.analytics.AnalyticSuperProperties
import com.discord.utilities.rest.RestAPI
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The modern Roles screens' writes: the Display save with `colors`, reordering, and bulk "Add members". */
class RolesTransportTest {
    private val server = MockWebServer()

    @After
    fun tearDown() {
        RestAPI.reset()
        server.shutdown()
    }

    @Test
    fun roleWritesUseTheDefaultClient() {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setBody("""{"7":{"roles":["9"]}}"""))
        RestAPI.install(RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES), emptyList())

        RestAPI.api.updateRole(
            5,
            9,
            RestAPIParams.Role(id = 9, name = "Mods", color = 0x112233, colors = GuildRoleColors(0x112233, 0x445566, null), hoist = true, mentionable = false),
        ).toBlocking().subscribe()
        RestAPI.api.batchUpdateRole(5, listOf(RestAPIParams.Role.createForPosition(9, 2))).toBlocking().subscribe()
        RestAPI.api.addGuildRoleMembers(5, 9, RestAPIParams.RoleMemberIds(listOf("7", "8"))).toBlocking().subscribe()

        val requests = List(3) { checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        requests.forEach { request ->
            assertEquals("PATCH", request.method)
            assertEquals(AnalyticSuperProperties.USER_AGENT, request.getHeader("User-Agent"))
            assertEquals(AnalyticSuperProperties.superPropertiesStringBase64, request.getHeader("X-Super-Properties"))
            assertEquals(TimeZone.getDefault().id, request.getHeader("X-Discord-Timezone"))
        }
        assertEquals("/api/v9/guilds/5/roles/9", requests[0].path)
        assertEquals("/api/v9/guilds/5/roles", requests[1].path)
        assertEquals("/api/v9/guilds/5/roles/9/members", requests[2].path)

        val display = requests[0].body.readUtf8()
        assertTrue(display, display.contains("\"colors\":{\"primary_color\":1122867,\"secondary_color\":4478310}"))
        assertTrue(display, display.contains("\"color\":1122867"))
        assertTrue(display, display.contains("\"hoist\":true"))
        val reorder = requests[1].body.readUtf8()
        assertTrue(reorder, reorder.contains("\"position\":2"))
        assertEquals("{\"member_ids\":[\"7\",\"8\"]}", requests[2].body.readUtf8())
    }
}
