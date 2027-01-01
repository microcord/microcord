package com.discord.widgets.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rx.Subscription
import rx.schedulers.TestScheduler
import rx.subjects.BehaviorSubject

class HomeUiDeliveryTest {
    @Test fun stopCancelsQueuedHomeUpdatesAndRestartObservesOnlyCurrentState() {
        // AndroidSchedulers caches the first test's main scheduler even after a plugin reset.
        val main = TestScheduler()
        val home = WidgetHome()
        val state = BehaviorSubject.create(0)
        val slots = WidgetHome::class.java.declaredFields.filter { it.type == Subscription::class.java }
        assertTrue(slots.any { it.name == "mentionSubscription" })
        var staleDeliveries = 0
        val subscriptions = slots.map { slot ->
            slot.isAccessible = true
            state.observeOn(main).subscribe {
                staleDeliveries++
                home.childFragmentManager // The reported crash if work escapes cancellation after detach.
            }.also { slot.set(home, it) }
        }
        try {
            state.onNext(1)
            assertEquals(0, staleDeliveries)
            home.onStop()
            main.triggerActions()
            assertTrue(subscriptions.all(Subscription::isUnsubscribed))
            slots.forEach { assertNull(it.get(home)) }
            assertEquals(0, staleDeliveries)
            assertFalse(state.hasObservers())

            state.onNext(2)
            val received = slots.associate { it.name to mutableListOf<Int>() }
            slots.forEach { slot ->
                slot.set(home, state.observeOn(main).subscribe { received.getValue(slot.name).add(it) })
            }
            main.triggerActions()
            received.values.forEach { assertEquals(listOf(2), it) }

            state.onNext(3)
            home.onStop()
            main.triggerActions()
            received.values.forEach { assertEquals(listOf(2), it) }
            assertFalse(state.hasObservers())
        } finally {
            home.onStop()
        }
    }
}
