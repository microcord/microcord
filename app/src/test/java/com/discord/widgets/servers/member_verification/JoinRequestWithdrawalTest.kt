package com.discord.widgets.servers.member_verification

import com.discord.api.guild.Guild
import com.discord.api.guildjoinrequest.ApplicationStatus
import com.discord.api.guildjoinrequest.GuildJoinRequest
import com.discord.models.domain.ModelPayload
import com.discord.restapi.RestAPIBuilder
import com.discord.stores.Dispatcher
import com.discord.stores.StoreGuildJoinRequest
import com.discord.stores.StoreGuilds
import com.discord.stores.StoreUser
import com.discord.stores.StoreV2DispatchHandler
import com.discord.stores.updates.ObservationDeck
import com.discord.stores.storeTestScheduler
import com.discord.utilities.persister.Persister
import com.discord.utilities.rest.RestAPI
import com.discord.widgets.servers.member_verification.MemberVerificationPendingViewModel.DialogState
import com.discord.widgets.servers.member_verification.MemberVerificationPendingViewModel.StoreState
import com.discord.widgets.servers.member_verification.MemberVerificationPendingViewModel.ViewState
import com.google.gson.Gson
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import rx.Observable
import rx.android.plugins.RxAndroidPlugins
import rx.android.plugins.RxAndroidSchedulersHook
import rx.plugins.RxJavaHooks
import rx.schedulers.Schedulers

class JoinRequestWithdrawalTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val dispatcher = Dispatcher(storeTestScheduler("join-request-test"))
    private lateinit var requests: StoreGuildJoinRequest
    private val guild = Gson().fromJson("""{"id":1,"name":"Fixture","features":[]}""", Guild::class.java)
    private val pending = GuildJoinRequest(7, null, 1, "2026-01-01", ApplicationStatus.PENDING,
        null, null, null, null, joinRequestId = 91)

    @Before fun setUp() {
        RxAndroidPlugins.getInstance().reset()
        RxAndroidPlugins.getInstance().registerSchedulersHook(object : RxAndroidSchedulersHook() {
            override fun getMainThreadScheduler() = Schedulers.immediate()
        })
        Persister.init(temp.newFolder())
        val deck = ObservationDeck()
        val users = StoreUser(dispatcher = dispatcher, observationDeck = deck)
        val guilds = StoreGuilds(users, dispatcher, deck)
        requests = StoreGuildJoinRequest(users, guilds, dispatcher, deck)
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(users, guilds, requests), deck))
        val ready = Gson().fromJson("""{"user":{"id":7,"username":"fixture","discriminator":"0000"}}""",
            ModelPayload::class.java)
        dispatcher.schedule {
            users.handleConnectionOpen(ready)
            requests.handleGuildJoinRequestCreateOrUpdate(1, pending)
            requests.handlePendingGuildsLoaded(listOf(guild))
        }
        RestAPI.install(RestAPIBuilder(server.url("/api/").toString(), CookieJar.NO_COOKIES), emptyList())
        RxJavaHooks.setOnComputationScheduler { Schedulers.immediate() }
        RxJavaHooks.setOnIOScheduler { Schedulers.immediate() }
    }

    @After fun tearDown() {
        RxJavaHooks.reset()
        RxAndroidPlugins.getInstance().reset()
        RestAPI.reset()
        server.shutdown()
    }

    private fun dialog(member: Boolean = false) = MemberVerificationPendingViewModel(
        guildId = 1,
        joinRequests = requests,
        storeObservable = Observable.just(StoreState(false, member, member, ApplicationStatus.PENDING, null)),
    ).apply { updateDialogState(DialogState.CANCEL) }

    @Test fun withdrawalClearsTheStoreOnlyAfterSuccessAndIgnoresLateGuildData() {
        val model = dialog()
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        model.confirm()
        assertEquals(pending, requests.getRequestById(91))
        assertEquals(1L, requests.getPendingGuild(1)?.id)
        assertEquals(false, (model.viewState as ViewState.Loaded).submitting)

        server.enqueue(MockResponse().setResponseCode(204))
        model.confirm()
        assertEquals(ViewState.Completed(false), model.viewState)
        assertNull(requests.getGuildJoinRequest(1))
        assertNull(requests.getRequestById(91))
        assertNull(requests.getPendingGuild(1))
        repeat(2) {
            val call = server.takeRequest()
            assertEquals("DELETE", call.method)
            assertEquals("/api/v9/guilds/1/requests/@me", call.path)
            assertTrue(!call.getHeader("X-Super-Properties").isNullOrBlank())
        }
        dispatcher.schedule { requests.handlePendingGuildsLoaded(listOf(guild)) }
        assertNull(requests.getPendingGuild(1))
    }

    @Test fun memberCancellationStillResetsScreeningWithoutLeaving() {
        val model = dialog(member = true)
        server.enqueue(MockResponse().setBody("""{"application_status":"STARTED","guild_id":1}"""))
        model.confirm()
        assertEquals(ViewState.Completed(false), model.viewState)
        val call = server.takeRequest()
        assertEquals("POST", call.method)
        assertEquals("/api/v9/guilds/1/requests/@me", call.path)
    }

    @Test fun aNewApplicationSurvivesCompletionOfTheOldWithdrawal() {
        val withdrawal = requests.withdraw(1)
        val next = pending.copy(joinRequestId = 92)
        dispatcher.schedule {
            requests.handleGuildJoinRequestDelete(7, 1)
            requests.handleGuildJoinRequestCreateOrUpdate(1, next)
        }
        server.enqueue(MockResponse().setResponseCode(204))
        withdrawal.toBlocking().subscribe()
        assertEquals(next, requests.getGuildJoinRequest(1))
    }

    @Test fun emptyReadyRetiresOldRequestsButPartialReadyPreservesThem() {
        dispatcher.schedule { requests.handleConnectionOpen(ModelPayload()) }
        assertEquals(pending, requests.getGuildJoinRequest(1))
        dispatcher.schedule {
            requests.handleConnectionOpen(ModelPayload().apply { guildJoinRequests = emptyList() })
        }
        assertNull(requests.getGuildJoinRequest(1))
        assertNull(requests.getPendingGuild(1))
    }
}
