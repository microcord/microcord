package com.discord.restapi

import com.discord.api.commands.ApplicationCommandPermission
import com.discord.utilities.analytics.AnalyticSuperProperties
import com.discord.utilities.rest.RestAPI
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The app integration page's reads and writes: commands, app-wide command permissions, and removal. */
class AppIntegrationTransportTest {
    private val server = MockWebServer()

    @After
    fun tearDown() {
        RestAPI.reset()
        server.shutdown()
    }

    @Test
    fun appIntegrationRequestsUseTheDefaultClient() {
        server.enqueue(
            MockResponse().setBody(
                """{"application_commands":[{"id":"11","type":1,"application_id":"3","name":"ping","version":"1"}],""" +
                    """"permissions":[{"id":"11","application_id":"3","guild_id":"5","permissions":[{"id":"9","type":1,"permission":false}]}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"id":"3","application_id":"3","guild_id":"5","permissions":[{"id":"4","type":3,"permission":false}]}"""))
        server.enqueue(MockResponse().setBody("""{"id":"3","application_id":"3","guild_id":"5","permissions":[]}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        RestAPI.install(RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES), emptyList())

        val commands = RestAPI.api.getGuildApplicationCommandsForApplication(5, 3).toBlocking().single()
        val permissions = RestAPI.api.getApplicationCommandPermissions(3, 5, 3).toBlocking().single()
        RestAPI.api.updateApplicationCommandPermissions(
            3,
            5,
            3,
            RestAPIParams.ApplicationCommandPermissions(listOf(RestAPIParams.ApplicationCommandPermissions.Permission("9", 1, false))),
        ).toBlocking().single()
        RestAPI.api.deleteGuildIntegration(5, 8).toBlocking().subscribe()

        val requests = List(4) { checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        requests.forEach { request ->
            assertEquals(AnalyticSuperProperties.USER_AGENT, request.getHeader("User-Agent"))
            assertEquals(AnalyticSuperProperties.superPropertiesStringBase64, request.getHeader("X-Super-Properties"))
            assertEquals(TimeZone.getDefault().id, request.getHeader("X-Discord-Timezone"))
        }
        assertEquals("GET /api/v9/guilds/5/application-commands/3", "${requests[0].method} ${requests[0].path}")
        assertEquals("GET /api/v9/applications/3/guilds/5/commands/3/permissions", "${requests[1].method} ${requests[1].path}")
        assertEquals("PUT /api/v9/applications/3/guilds/5/commands/3/permissions", "${requests[2].method} ${requests[2].path}")
        assertEquals("DELETE /api/v9/guilds/5/integrations/8", "${requests[3].method} ${requests[3].path}")
        assertEquals("""{"permissions":[{"id":"9","type":1,"permission":false}]}""", requests[2].body.readUtf8())

        assertEquals("ping", commands.applicationCommands!!.single().name)
        assertEquals(11L, commands.permissions!!.single().id)
        assertEquals(listOf(ApplicationCommandPermission(4, 3, false)), permissions.permissions)
    }
}
