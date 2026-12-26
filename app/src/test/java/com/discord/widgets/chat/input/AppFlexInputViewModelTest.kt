package com.discord.widgets.chat.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFlexInputViewModelTest {
    @Test
    fun keyboardOpenedByFirstFocusClosesTheTrayWithoutRequestingAnotherKeyboard() {
        val viewModel = AppFlexInputViewModel()
        viewModel.showExpressionTray()
        val events = mutableListOf<AppFlexInputViewModel.Event>()
        viewModel.observeEvents().subscribe(events::add)

        assertTrue(viewModel.hideExpressionTray(switchingToKeyboard = true))
        assertFalse(viewModel.hideExpressionTray(switchingToKeyboard = true))
        assertFalse(viewModel.requireViewState().expressionTrayShown)
        assertTrue(viewModel.requireViewState().switchingToKeyboard)
        assertTrue(events.isEmpty())

        viewModel.showExpressionTray()
        viewModel.hideExpressionTray()
        assertFalse(viewModel.requireViewState().switchingToKeyboard)
    }

    @Test
    fun explicitKeyboardRequestClosesTheTrayBeforeShowingTheKeyboard() {
        val viewModel = AppFlexInputViewModel()
        viewModel.showExpressionTray()
        val statesAtRequest = mutableListOf<AppFlexInputViewModel.ViewState>()
        viewModel.observeEvents().subscribe { statesAtRequest.add(viewModel.requireViewState()) }
        viewModel.showKeyboardAndHideExpressionTray()
        assertEquals(listOf(AppFlexInputViewModel.ViewState(switchingToKeyboard = true)), statesAtRequest)
    }

    @Test
    fun lifecycleKeyboardHideDoesNotLoseTheOpenTrayState() {
        val viewModel = AppFlexInputViewModel()

        viewModel.showExpressionTray()
        viewModel.hideKeyboard()

        assertTrue(viewModel.requireViewState().expressionTrayShown)
    }

    @Test
    fun expressionTrayTransitionsMatchThePublicFlexInputBridge() {
        val viewModel = AppFlexInputViewModel()
        val events = mutableListOf<AppFlexInputViewModel.Event>()
        viewModel.observeEvents().subscribe(events::add)

        assertTrue(viewModel.showExpressionTray())
        assertFalse(viewModel.showExpressionTray())
        assertTrue(viewModel.requireViewState().expressionTrayShown)
        assertEquals(listOf(AppFlexInputViewModel.Event.HideKeyboard), events)

        assertTrue(viewModel.hideExpressionTray())
        assertFalse(viewModel.hideExpressionTray())
        assertFalse(viewModel.requireViewState().expressionTrayShown)

        viewModel.toggleExpressionTray()
        viewModel.toggleExpressionTray()
        viewModel.toggleExpressionTray()
        assertTrue(viewModel.requireViewState().expressionTrayShown)

        viewModel.showKeyboardAndHideExpressionTray()
        assertEquals(
            listOf(
                AppFlexInputViewModel.Event.HideKeyboard,
                AppFlexInputViewModel.Event.HideKeyboard,
                AppFlexInputViewModel.Event.ShowKeyboard,
                AppFlexInputViewModel.Event.HideKeyboard,
                AppFlexInputViewModel.Event.ShowKeyboard,
            ),
            events,
        )
    }
}
