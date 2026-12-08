package com.discord.stores

import com.discord.models.domain.ModelPayload
import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.persister.Persister
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import rx.schedulers.TestScheduler

/** The Favorites flag gates the pseudo-guild itself, not only its entry points. */
class FavoritesGatingTest {
    private val directory = Files.createTempDirectory("favorites-gating").toFile()
    private val scheduler = TestScheduler()
    private val dispatcher = Dispatcher(scheduler)
    private val deck = ObservationDeck()
    private var enabled = true

    @Before fun setUp() = Persister.init(directory)

    @After fun tearDown() {
        directory.deleteRecursively()
    }

    private fun store() = StoreGuildSelected(dispatcher, deck, isFavoritesEnabled = { enabled }).also {
        dispatcher.registerDispatchHandlers(StoreV2DispatchHandler(listOf(it), deck))
    }

    @Test fun `selecting Favorites while the flag is off lands on Direct Messages`() {
        enabled = false
        val store = store()

        store.set(Favorites.GUILD_ID)
        scheduler.triggerActions()

        assertEquals(StoreGuildSelected.UNSELECTED, store.getSelectedGuildId())
    }

    @Test fun `Favorites survives READY only while the flag is on`() {
        val store = store()
        store.set(Favorites.GUILD_ID)
        scheduler.triggerActions()

        dispatcher.schedule { store.handleConnectionOpen(ModelPayload()) }
        scheduler.triggerActions()
        assertEquals(Favorites.GUILD_ID, store.getSelectedGuildId())

        enabled = false
        dispatcher.schedule { store.handleConnectionOpen(ModelPayload()) }
        scheduler.triggerActions()
        assertEquals(StoreGuildSelected.UNSELECTED, store.getSelectedGuildId())
    }

    @Test fun `a persisted Favorites selection is not restored while the flag is off`() {
        enabled = false
        val store = store()

        dispatcher.schedule { store.restore(listOf(5L, Favorites.GUILD_ID)) }
        scheduler.triggerActions()

        assertEquals(5L, store.getSelectedGuildId())
    }
}
