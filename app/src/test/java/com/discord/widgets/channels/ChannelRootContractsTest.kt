package com.discord.widgets.channels

import android.content.SharedPreferences
import com.discord.utilities.cache.SharedPreferencesProvider
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelRootContractsTest {
    @After
    fun tearDown() = SharedPreferencesProvider.setInstanceForTesting(null)

    @Test
    fun channelOnboardingPersistsSeenState() {
        SharedPreferencesProvider.setInstanceForTesting(memoryPreferences())
        val manager = ChannelOnboardingManager()

        assertFalse(manager.hasUserSeenChannelOnboarding())
        manager.markSeenUserChannelOnboarding()
        assertTrue(manager.hasUserSeenChannelOnboarding())
    }

    private fun memoryPreferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        lateinit var editor: Any
        editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, args ->
            when (method.name) {
                "putBoolean" -> editor.also { values[args[0] as String] = args[1] }
                "apply" -> null
                else -> editor
            }
        }
        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> values[args[0]] ?: args[1]
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }
}
