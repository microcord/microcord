package com.discord.utilities.images

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.lifecycle.ApplicationProvider
import com.facebook.drawee.backends.pipeline.Fresco
import rx.Observable
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Data saving mode: chat media (attachments and proxied embed media) stays a placeholder until it
 * is tapped, and only then downloads; avatars, emoji, stickers and GIFs stay still. Media already
 * on the device shows anyway, since showing it costs nothing.
 *
 * ponytail: what was tapped is remembered for the process only; persist it if reopening the app
 * should keep loaded media loaded.
 */
object DataSaver {
    private val CHAT_MEDIA_PATHS = listOf("/attachments/", "/ephemeral-attachments/", "/external/")
    private val revealed: MutableSet<String> = Collections.synchronizedSet(HashSet())

    @Volatile private var meteredCheckedAtNs = 0L
    @Volatile private var metered = false

    /** Whether data saving applies right now: switched on, and on mobile data if limited to that. */
    fun active(): Boolean = FeatureFlags.dataSaverEnabled() && (!FeatureFlags.dataSaverMeteredOnly() || isMetered())

    /**
     * [active] as it changes, for the animation settings.
     *
     * ponytail: polled, because neither the flag nor the network's metered state can be observed
     * here; a 5 second lag after switching networks is fine for what it gates.
     */
    val activeChanges: Observable<Boolean> = Observable.fromCallable(::active)
        .concatWith(Observable.interval(5, 5, TimeUnit.SECONDS).map { active() })
        .distinctUntilChanged()
        .replay(1)
        .refCount()

    /** The same media is asked for at several sizes and formats, so the query does not count. */
    private fun key(url: String) = url.substringBefore('?')

    /** Whether [url] must stay a placeholder until tapped; not if any of [loads] is already cached. */
    fun holds(url: String?, loads: List<String> = emptyList()): Boolean =
        url != null && CHAT_MEDIA_PATHS.any { it in url } && key(url) !in revealed && active() && loads.none(::isCached)

    fun reveal(url: String) {
        revealed += key(url)
    }

    /** Asked once a second at most: it is a binder call, and every image bind asks. */
    private fun isMetered(): Boolean {
        val now = System.nanoTime()
        if (now - meteredCheckedAtNs > TimeUnit.SECONDS.toNanos(1)) {
            metered = runCatching {
                (ApplicationProvider.get().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
            }.getOrDefault(true)
            meteredCheckedAtNs = now
        }
        return metered
    }

    private fun isCached(url: String): Boolean = runCatching {
        val uri = Uri.parse(url)
        val pipeline = Fresco.getImagePipeline()
        pipeline.isInBitmapMemoryCache(uri) || pipeline.isInDiskCacheSync(uri)
    }.getOrDefault(false)
}
