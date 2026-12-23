package com.discord.stores

import com.discord.restapi.RestAPIBuilder
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.search.SearchSortMode
import com.discord.utilities.search.SearchTarget
import com.discord.utilities.search.network.SearchFetcher
import com.discord.utilities.search.network.SearchQuery
import com.discord.utilities.search.network.state.SearchState
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SearchPaginationTest {
    private val server = MockWebServer()
    private val fetcher = SearchFetcher()
    private val query = SearchQuery(mapOf("min_id" to listOf("10"), "max_id" to listOf("90")), false)

    @Before fun install() {
        RestAPI.install(RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES), emptyList())
    }

    @After fun reset() {
        RestAPI.reset()
        server.shutdown()
    }

    @Test fun oldestAdvancesPastTheLastHitAndKeepsTheBeforeFilter() {
        for (type in listOf(SearchTarget.Type.GUILD, SearchTarget.Type.CHANNEL)) {
            val target = SearchTarget(type, 7)
            fun page(previous: SearchState?, vararg ids: Long): SearchState {
                val groups = ids.joinToString(",") { """[{"id":"$it","channel_id":"7","hit":true}]""" }
                server.enqueue(MockResponse().setBody("""{"total_results":8,"messages":[$groups]}"""))
                val response = fetcher.makeQuery(target, previous?.pageEndId, query, SearchSortMode.OLDEST)
                    .toBlocking().first()
                val url = requireNotNull(server.takeRequest().requestUrl)
                assertEquals("asc", url.queryParameter("sort_order"))
                assertEquals((previous?.pageEndId ?: 10L).toString(), url.queryParameter("min_id"))
                assertEquals("90", url.queryParameter("max_id"))
                return searchPage(query, response, previous, query.usesCursor(target))
            }

            val first = page(null, 11, 12)
            val second = page(first, 12, 13, 14)
            // An overlapping page still advances. Preserve its contents as returned.
            assertEquals(listOf(11L, 12L, 12L, 13L, 14L), second.hits.orEmpty().map { it.id })
            assertTrue(second.hasMore)
            val repeated = page(second, 12, 13, 14)
            assertEquals(second.hits, repeated.hits)
            assertFalse(repeated.hasMore)
            assertFalse(page(second).hasMore)
        }
    }

    @Test fun newestKeepsTheAfterFilter() {
        server.enqueue(MockResponse().setBody("{}"))
        fetcher.makeQuery(SearchTarget(SearchTarget.Type.CHANNEL, 7), 75L, query, SearchSortMode.NEWEST)
            .toBlocking().first()
        val url = requireNotNull(server.takeRequest().requestUrl)
        assertEquals("desc", url.queryParameter("sort_order"))
        assertEquals("10", url.queryParameter("min_id"))
        assertEquals("75", url.queryParameter("max_id"))
    }

    @Test fun crossDmSearchStopsAtAnEmptyCursorEvenWhenTheCountIsHigher() {
        val target = SearchTarget(SearchTarget.Type.CHANNEL, 7)
        val all = SearchQuery(query.params + ("scope" to listOf("all")), false)
        fun page(previous: SearchState?, id: Long, cursor: String): SearchState {
            server.enqueue(MockResponse().setBody("""{"tabs":{"messages":{"total_results":8,
                "messages":[[{"id":"$id","channel_id":"7","hit":true}]],"cursor":$cursor}}}"""))
            val response = fetcher.makeQuery(target, previous?.pageEndId, all, SearchSortMode.OLDEST, previous?.cursor)
                .toBlocking().first()
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            val tab = com.google.gson.JsonParser.parseString(request.body.readUtf8()).asJsonObject
                .getAsJsonObject("tabs").getAsJsonObject("messages")
            assertEquals("10", tab["min_id"].asString)
            assertEquals("90", tab["max_id"].asString)
            assertEquals(previous?.cursor?.timestamp, tab.getAsJsonObject("cursor")?.get("timestamp")?.asString)
            return searchPage(all, response, previous, all.usesCursor(target))
        }
        val first = page(null, 11, """{"type":"timestamp","timestamp":"2026-01-01T00:00:00Z"}""")
        assertTrue(first.hasMore)
        val last = page(first, 12, "{}")
        assertNull(last.cursor)
        assertFalse(last.hasMore)
    }
}
