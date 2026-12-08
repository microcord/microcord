package com.discord.stores

import com.discord.app.AppLog
import com.discord.models.domain.UserSettingsProtoUpdate
import com.discord.restapi.RestAPIInterface
import com.discord.stores.updates.ObservationDeck
import com.discord.stores.updates.ObservationDeckProvider
import com.discord.utilities.persister.Persister
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.restSubscribeOn
import com.google.protobuf.Message
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import rx.Observable
import rx.schedulers.Schedulers
import java.util.concurrent.FutureTask

/**
 * One of the account's settings protos, replacing the legacy `user_settings` object.
 *
 * [lazy] protos are absent from READY and fetched on first use.
 */
class StoreUserSettingsProto<T : Message>(
    val type: Int,
    private val dispatcher: Dispatcher,
    private val empty: T,
    private val parse: (ByteArray) -> T,
    private val dataVersionOf: (T) -> Int,
    cacheKey: String,
    private val lazy: Boolean = false,
    private val observationDeck: ObservationDeck = ObservationDeckProvider.get(),
    private val cache: Persister<String> = Persister(cacheKey, "", preload = !lazy),
    private val api: () -> RestAPIInterface? = RestAPI::apiOrNull,
) : StoreV2() {

    private var settings: T = empty
    private var settingsSnapshot: T = settings
    private var loaded = false
    private var loading = false
    private var cacheDirty = false
    @Volatile private var preloaded: FutureTask<T?>? = null

    /**
     * Decodes the cached Base64 protobuf off the store thread so [init] does not pay first-use
     * protobuf initialization and parsing latency on the critical path to the first frame.
     */
    fun startPreload() {
        if (lazy || preloaded != null) return
        val task = FutureTask<T?> { decode(cache.get()) }
        preloaded = task
        Schedulers.io().createWorker().schedule { task.run() }
    }

    /** Synchronously decodes the cache on the caller's background thread for a subsequent [init]. */
    fun preloadNow() {
        if (preloaded != null) return
        val task = FutureTask<T?> { decode(cache.get()) }
        preloaded = task
        task.run()
    }

    @StoreThread
    fun init(): T {
        val pending = preloaded
        preloaded = null
        if (!loaded) {
            val restored = if (pending != null) runCatching { pending.get() }.getOrNull() else decode(cache.get())
            restored?.let { settings = it }
        }
        markChanged()
        return settings
    }

    fun getSettings(): T = settingsSnapshot

    fun observeSettings(): Observable<T> =
        observationDeck.connectRx(this, generator = ::getSettings)

    /** Sent in `client_state` so READY may omit a proto this client already has. */
    fun getDataVersion(): Int = dataVersionOf(settingsSnapshot)

    /** An absent proto means "what you have is current", not "you have nothing". */
    @StoreThread
    fun handleConnectionOpen(encoded: String?): T {
        if (lazy) {
            loaded = false
            loading = false
        }
        encoded?.let {
            decode(it)?.let { decoded ->
                settings = decoded
                loaded = true
                cacheDirty = true
                markChanged()
            }
        }
        return settings
    }

    fun loadIfNecessary(force: Boolean = false) = dispatcher.schedule {
        if (loading || (loaded && !force)) return@schedule
        val api = api() ?: return@schedule
        loading = true
        api.getUserSettingsProto(type)
            .restSubscribeOn()
            .subscribe(
                { response ->
                    dispatcher.schedule {
                        loading = false
                        loaded = true
                        decode(response.settings)?.let {
                            settings = it
                            cacheDirty = true
                            markChanged()
                        }
                    }
                },
                { dispatcher.schedule { loading = false } },
            )
    }

    @StoreThread
    fun handleUserSettingsProtoUpdate(update: UserSettingsProtoUpdate): T {
        if (update.settings.type != type) return settings
        val incoming = decode(update.settings.proto) ?: return settings
        settings = if (update.partial) mergeTopLevel(settings, incoming) else incoming.also { loaded = true }
        cacheDirty = true
        markChanged()
        return settings
    }

    @StoreThread
    fun handleLocalUpdate(partial: T) {
        settings = mergeTopLevel(settings, partial)
        cacheDirty = true
        markChanged()
    }

    @StoreThread
    fun handlePreLogout() {
        settings = empty
        loaded = false
        loading = false
        cacheDirty = false
        preloaded = null
        cache.clear(persist = true)
        markChanged()
    }

    override fun snapshotData() {
        super.snapshotData()
        settingsSnapshot = settings
        if (cacheDirty) {
            cacheDirty = false
            cache.set(settings.toByteArray().toByteString().base64())
        }
    }

    /**
     * Replaces whole top-level fields. Protobuf's recursive merge would make clearing a nested
     * field indistinguishable from omitting it; the server applies the same rule.
     */
    @Suppress("UNCHECKED_CAST")
    fun mergeTopLevel(base: T, updates: T): T {
        val merged = base.toBuilder()
        updates.allFields.forEach { (field, value) -> merged.setField(field, value) }
        return merged.build() as T
    }

    private fun decode(encoded: String?): T? {
        if (encoded.isNullOrEmpty()) return null
        return runCatching {
            parse(encoded.decodeBase64()?.toByteArray() ?: error("not base64"))
        }.onFailure { AppLog.e(TAG, "type $type failed to decode", it) }.getOrNull()
    }

    companion object {
        const val TYPE_PRELOADED = 1
        const val TYPE_FRECENCY = 2
        const val PRELOADED_CACHE_KEY = "STORE_USER_SETTINGS_PROTO_V1"
        const val FRECENCY_CACHE_KEY = "STORE_USER_SETTINGS_PROTO_V2"
        private const val TAG = "SettingsProto"
    }
}
