package com.discord.stores

import com.discord.stores.updates.ObservationDeck
import com.discord.utilities.persister.Persister
import com.discord.widgets.chat.input.expression.ExpressionPickerNavigationStore
import com.discord.widgets.chat.input.expression.ExpressionTrayTab
import rx.Observable

class StoreExpressionPickerNavigation(
    private val observationDeck: ObservationDeck,
    private val dispatcher: Dispatcher,
    private val selectedTabPersister: Persister<ExpressionTrayTab> =
        Persister(CACHE_KEY_SELECTED_EXPRESSION_TRAY_TAB, ExpressionTrayTab.EMOJI, preload = false),
) : StoreV2(), ExpressionPickerNavigationStore {
    @Volatile private var selectedTab: ExpressionTrayTab? = null

    private fun currentTab(): ExpressionTrayTab =
        selectedTab ?: selectedTabPersister.get().also { selectedTab = it }

    override fun observeSelectedTab(): Observable<ExpressionTrayTab> =
        observationDeck.connectRx(this, updateOnConnect = false) { currentTab() }.distinctUntilChanged()

    override fun onSelectTab(expressionTrayTab: ExpressionTrayTab) = dispatcher.schedule {
        selectedTab = expressionTrayTab
        markChanged()
    }

    /** Reads the tab again after the signed-in account's saved state came back. */
    @StoreThread
    fun restore() {
        selectedTab = null
        markChanged()
    }

    @StoreThread
    override fun snapshotData() {
        selectedTab?.let { selectedTabPersister.set(it, persist = true) }
    }

    companion object {
        const val CACHE_KEY_SELECTED_EXPRESSION_TRAY_TAB = "CACHE_KEY_SELECTED_EXPRESSION_TRAY_TAB"
    }
}
