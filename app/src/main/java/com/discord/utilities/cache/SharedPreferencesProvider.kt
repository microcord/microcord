package com.discord.utilities.cache

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.preference.PreferenceManager
import com.discord.gateway.GatewayDiscovery
import com.discord.stores.authentication.AuthStateCache
import com.discord.utilities.analytics.AnalyticSuperProperties
import com.discord.utilities.feature.ClientSettings

object SharedPreferencesProvider {
    private var sharedPreferences: SharedPreferences? = null
    private var prefsSessionDurable: SharedPreferences? = null
    private var accountPrefs: (Long) -> SharedPreferences? = { null }

    fun init(context: Context) {
        accountPrefs = { userId -> context.getSharedPreferences("account_$userId", Context.MODE_PRIVATE) }
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        prefsSessionDurable = context.getSharedPreferences("prefsSessionDurable", Context.MODE_PRIVATE)
    }

    fun get(): SharedPreferences =
        checkNotNull(sharedPreferences) { "You must call init() before accessing prefs" }

    /** For callers whose setting is optional enough that missing prefs are not worth crashing over. */
    fun getOrNull(): SharedPreferences? = sharedPreferences

    fun getPrefsSessionDurable(): SharedPreferences =
        checkNotNull(prefsSessionDurable) { "You must call init() before accessing prefsSessionDurable" }

    /**
     * Drops everything the signed-in account owns, keeping settings that describe the device.
     *
     * The reference splits this by store — `UserAgnosticStore` opts out of its user-data clear — but
     * one preference file backs both kinds here, so the split has to be by key. An allowlist rather
     * than a blocklist because an unrecognised key is then wiped, and a device setting lost on a
     * switch is a far cheaper mistake than one account reading another's state.
     */
    fun clearUserScoped() {
        val prefs = get()
        val kept = prefs.all.filterKeys(::isDeviceScoped)
        prefs.edit().clear().putAll(kept).apply()
    }

    /**
     * Keeps the account-owned settings of [userId] aside on a switch away, so [unstashUserScoped]
     * can give them back. The sign-in and connection caches stay out: they are rebuilt on sign-in.
     */
    fun stashUserScoped(userId: Long) {
        val stash = accountPrefs(userId) ?: return
        val owned = get().all.filterKeys { !isDeviceScoped(it) && !isSessionKey(it) }
        stash.edit().clear().putAll(owned).commit()
    }

    /** Puts back what [stashUserScoped] kept for [userId] and forgets it; false when there was none. */
    fun unstashUserScoped(userId: Long): Boolean {
        val stash = accountPrefs(userId) ?: return false
        val owned = stash.all.takeIf { it.isNotEmpty() } ?: return false
        get().edit().putAll(owned).commit()
        stash.edit().clear().commit()
        return true
    }

    /** Forgets the settings kept for [userId], when it leaves the device. */
    fun dropUserScoped(userId: Long) {
        accountPrefs(userId)?.edit()?.clear()?.commit()
    }

    private fun SharedPreferences.Editor.putAll(values: Map<String, *>) = apply {
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is String -> putString(key, value)
                is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
    }

    /**
     * Native client settings describe how this device shows things (layouts, customisations), so
     * they stay; the few that belong to the account, and per-channel forum choices, do not.
     */
    private fun isDeviceScoped(key: String): Boolean =
        key in DEVICE_SCOPED_KEYS || DEVICE_SCOPED_PREFIXES.any(key::startsWith) ||
            (key !in ACCOUNT_SETTING_KEYS && !key.startsWith("forum_") &&
                ClientSettings.resolve(ClientSettings.Scope.DEFAULT.id, key) != null)

    private fun isSessionKey(key: String): Boolean =
        key == AuthStateCache.Keys.AUTH_STATE || key == AuthStateCache.Keys.TOKEN ||
            key == GatewayDiscovery.GATEWAY_URL_CACHE_KEY || key.startsWith("STORE_CLIENT_DATA_STATE")

    private val ACCOUNT_SETTING_KEYS = setOf(
        "MUTED_USERS_V2",
        "USER_OUTPUT_VOLUMES_V2",
        "USER_TRUSTED_DOMAINS_CACHE_KEY",
        "developer_premium_tier_override",
    )

    private val DEVICE_SCOPED_PREFIXES = listOf(
        "CACHE_KEY_VOICE_SETTINGS_",
        "feature_",
        "plugin_",
        "plugins_",
    )

    private val DEVICE_SCOPED_KEYS = setOf(
        "CACHE_KEY_THEME",
        "CACHE_KEY_THEME_SYNC",
        "CACHE_KEY_LOCALE",
        "CACHE_KEY_LOCALE_SYNC",
        "CACHE_KEY_FONT_SCALE",
        "CACHE_KEY_INLINE_ATTACHMENT_MEDIA",
        "CACHE_KEY_IMAGE_COMPRESSION",
        "CACHE_KEY_USE_CHROME_CUSTOM_TABS",
        "CACHE_KEY_DEVELOPER_MODE",
        "CACHE_KEY_INLINE_EMBED_MEDIA",
        "CACHE_KEY_MOBILE_OVERLAY",
        "CACHE_KEY_RENDER_EMBEDS",
        "CACHE_KEY_SHIFT_ENTER_TO_SEND",
        "CACHE_KEY_SYNC_TEXT_AND_IMAGES",
        "CACHE_KEY_HIDE_VOICE_PARTICIPANTS",
        "screenshot_detection_enabled",
        AnalyticSuperProperties.VENDOR_ID_KEY,
        // Wiping the proxy on a switch would send the next connections out directly.
        "client_proxy_type",
        "client_proxy_host",
        "client_proxy_port",
    )

    @VisibleForTesting
    fun setInstanceForTesting(prefs: SharedPreferences?, sessionDurable: SharedPreferences? = prefs) {
        sharedPreferences = prefs
        prefsSessionDurable = sessionDurable
    }
}
