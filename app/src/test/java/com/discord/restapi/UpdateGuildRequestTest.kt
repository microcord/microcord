package com.discord.restapi

import com.discord.nullserializable.NullSerializable
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The server overview saves only what changed. Echoing the whole guild back made Discord reject the
 * PATCH, so unset fields must stay off the wire while a removed image or channel is a real null.
 */
class UpdateGuildRequestTest {
    private val server = MockWebServer()
    private val api by lazy {
        RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES)
            .build(RestAPIInterface::class.java)
    }

    @After
    fun stopServer() = server.shutdown()

    @Test
    fun `only set fields are sent and a cleared one is an explicit null`() {
        server.enqueue(MockResponse().setResponseCode(500))

        api.updateGuild(
            1L,
            RestAPIParams.UpdateGuild(
                icon = NullSerializable.Value("data:image/png;base64,AAAA"),
                banner = NullSerializable.Null(),
            ),
        ).subscribe({}, {})

        assertEquals(
            """{"icon":"data:image/png;base64,AAAA","banner":null}""",
            server.takeRequest().body.readUtf8(),
        )
    }
}
