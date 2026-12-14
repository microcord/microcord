package com.discord.utilities.persister

import android.content.Context
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.discord.utilities.logging.StartupMetrics
import com.discord.utilities.time.Clock
import com.esotericsoftware.kryo.Kryo
import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.objenesis.strategy.StdInstantiatorStrategy
import rx.Observable
import rx.Subscription
import rx.schedulers.Schedulers
import rx.subjects.BehaviorSubject
import rx.subjects.SerializedSubject
import rx.subjects.Subject

/**
 * @param deviceScoped Survives an account switch. Settings that describe the device rather than
 *   whoever is signed in on it, matching the reference's `UserAgnosticStore`.
 */
class Persister<T : Any>(
    val key: String,
    private val defaultValue: T,
    preload: Boolean = true,
    private val deviceScoped: Boolean = false,
    private val preloadWeight: Int = 1,
) {
    private var value: T = defaultValue
    private var valueDirty = false
    private var valueUnset = true
    private var valueSubject: Subject<T, T>? = null

    init {
        check(initialized) { "Persister.init() must be called before creating preferences" }
        require(key.isNotBlank() && key == File(key).name && key != "." && key != "..") {
            "Preference key must be a private file name"
        }
        preferences += WeakReference(this)
        if (preload) preloader.preload(this)
    }

    fun get(): T {
        val waitStarted = StartupMetrics.cacheWaitStarted()
        return synchronized(this) {
            if (valueUnset) {
                valueUnset = false
                value = readValue()
            }
            value
        }.also { StartupMetrics.cacheWaitFinished(waitStarted) }
    }

    @JvmOverloads
    @Synchronized
    fun set(value: T, persist: Boolean = false): T {
        this.value = value
        valueUnset = false
        valueDirty = true
        valueSubject?.onNext(value)
        if (persist) persist()
        return value
    }

    @JvmOverloads
    @Synchronized
    fun getAndSet(persist: Boolean = false, setter: (T) -> T): T = set(setter(get()), persist)

    @JvmOverloads
    fun clear(persist: Boolean = false): T = set(freshDefault(), persist)

    /**
     * A copy of the default, since stores mutate the value they read in place: handing out the one
     * instance would let a cleared value carry what one account recorded over to the next.
     */
    private fun freshDefault(): T = runCatching { requireNotNull(kryo.get()).copy(defaultValue) }.getOrDefault(defaultValue)

    /** Flush this owner only, so a cold restore never flushes an obsolete handle for the same key. */
    fun persistNow(): Boolean = persist()

    /** Drops the value in memory so the next read takes the file again, after [unstash] replaced it. */
    private fun reload() {
        synchronized(this) {
            value = freshDefault()
            valueUnset = true
            valueDirty = false
        }
        valueSubject?.onNext(get())
    }

    @Synchronized
    fun getObservable(): Observable<T> {
        valueSubject?.let { return it }
        return SerializedSubject(BehaviorSubject.create(get())).also { valueSubject = it }
    }

    @Synchronized
    private fun persist(): Boolean {
        if (!valueDirty) return true

        val file = File(filesDir, key)
        val temporary = File(filesDir, "$key.new")
        val backup = File(filesDir, "$key.bak")
        try {
            restoreBackup(file, backup)
            val stream = temporary.outputStream()
            Output(stream).use { output ->
                output.writeInt(CACHE_MAGIC)
                requireNotNull(kryo.get()).writeClassAndObject(output, value)
                output.flush()
                stream.fd.sync()
            }
            if (file.exists() && !file.renameTo(backup)) error("Unable to back up preference")
            if (!temporary.renameTo(file)) error("Unable to replace preference")
            backup.delete()
            valueDirty = false
            return true
        } catch (exception: Exception) {
            temporary.delete()
            if (!file.exists()) backup.renameTo(file)
            logger(5, "Unable to serialize preference $key.", Exception(key, exception))
            return false
        }
    }

    private fun readValue(): T {
        val file = File(filesDir, key)
        val backup = File(filesDir, "$key.bak")
        restoreBackup(file, backup)
        val fileLength = file.length()
        if (!file.exists() || fileLength >= filesDir.usableSpace) return value

        val decodeStarted = SystemClock.elapsedRealtimeNanos()
        return try {
            val decoded = (if (fileLength in 4..MAX_IN_MEMORY_READ_BYTES) Input(file.readBytes()) else Input(file.inputStream())).use { input ->
                if (input.readInt() != CACHE_MAGIC) null
                else requireNotNull(kryo.get()).readClassAndObject(input)
            }
            StartupMetrics.recordDecode(key, decodeStarted, fileLength)
            if (decoded != null) {
                @Suppress("UNCHECKED_CAST")
                decoded as T
            } else {
                file.delete()
                value
            }
        } catch (exception: Exception) {
            file.delete()
            logger(5, "Unable to deserialize preference $key.", Exception(key, exception))
            value
        }
    }

    private fun restoreBackup(file: File, backup: File) {
        if (!backup.exists()) return
        file.delete()
        backup.renameTo(file)
    }

    private class Preloader {
        private val active = java.util.concurrent.atomic.AtomicInteger()
        private val state = BehaviorSubject.create(true)
        // Two readers overlap Kryo CPU work without triggering contention/GC stalls with UI & Gateway.
        private val threads = 2

        // Largest files first (LPT) so big caches start immediately and never trail behind tiny ones.
        private class Task(val size: Long, private val action: () -> Unit) : Runnable, Comparable<Task> {
            override fun compareTo(other: Task): Int = other.size.compareTo(size)
            override fun run() = action()
        }

        private val executor = ThreadPoolExecutor(
            threads,
            threads,
            0L,
            TimeUnit.MILLISECONDS,
            PriorityBlockingQueue(),
        ) { runnable ->
            Thread(runnable, "PersisterPreload").apply { isDaemon = true }
        }

        fun preload(persister: Persister<*>) {
            active.incrementAndGet()
            state.onNext(false)
            val priority = File(filesDir, persister.key).length() * persister.preloadWeight.coerceAtLeast(1)
            executor.execute(Task(priority) {
                try {
                    persister.get()
                } catch (_: Throwable) {
                } finally {
                    finish()
                }
            })
        }

        fun isPreloaded(): Observable<Boolean> = state.distinctUntilChanged()

        fun close() = executor.shutdownNow()

        private fun finish() {
            if (active.decrementAndGet() == 0) state.onNext(true)
        }
    }

    companion object {
        private const val CACHE_MAGIC = 0x4D435035
        private const val MAX_IN_MEMORY_READ_BYTES = 16L * 1024L * 1024L
        private val preferences = CopyOnWriteArrayList<WeakReference<Persister<*>>>()
        private var filesDir = File("")
        private var initialized = false
        private var clock: Clock? = null
        private var persistenceSubscription: Subscription? = null
        private var preloader = Preloader()
        private var kryoConfig: (Kryo) -> Unit = {}
        private var logger: (Int, String, Exception?) -> Unit = { _, _, _ -> }
        private val kryo = object : ThreadLocal<Kryo>() {
            override fun initialValue() = Kryo().apply {
                instantiatorStrategy = Kryo.DefaultInstantiatorStrategy(StdInstantiatorStrategy())
                fieldSerializerConfig.isOptimizedGenerics = true
                kryoConfig(this)
            }
        }

        fun setKryoConfig(config: (Kryo) -> Unit) {
            kryoConfig = config
            kryo.remove()
        }

        fun setLogger(logger: (Int, String, Exception?) -> Unit) {
            this.logger = logger
        }

        fun init(context: Context, clock: Clock, persistenceStrategy: Observable<Boolean>) {
            init(context.filesDir, persistenceStrategy, clock)
        }

        @VisibleForTesting
        internal fun init(
            directory: File,
            persistenceStrategy: Observable<Boolean> = Observable.never(),
            clock: Clock? = null,
        ) {
            val sameDirectory = initialized && filesDir == directory
            filesDir = directory
            this.clock = clock
            initialized = true
            if (!sameDirectory) {
                preloader.close()
                preloader = Preloader()
            }
            persistenceSubscription?.unsubscribe()
            persistenceSubscription = persistenceStrategy
                .observeOn(Schedulers.io())
                .subscribe({ persistAll() }, { })
        }

        @JvmStatic
        fun isPreloaded(): Observable<Boolean> = preloader.isPreloaded()

        fun persistAll(): Boolean = persistMatching(null)

        fun persist(keys: Set<String>): Boolean = persistMatching(keys)

        private fun persistMatching(keys: Set<String>?): Boolean {
            var success = true
            preferences.removeAll { reference ->
                reference.get()?.let {
                    if (keys != null && it.key !in keys) return@let false
                    val startedAt = clock?.currentTimeMillis()
                    success = it.persist() && success
                    startedAt?.let { start ->
                        val elapsed = requireNotNull(clock).currentTimeMillis() - start
                        if (elapsed > 100) logger(4, "Cached ${it.key} in ${elapsed / 1_000f} seconds.", null)
                    }
                    false
                } ?: true
            }
            return success
        }

        /**
         * Moves every account-owned value (all but [deviceScoped]) into [dir], written out first so
         * the files hold what is in memory. The live values stay until [reset] clears them.
         */
        fun stash(dir: File) {
            persistAll()
            dir.deleteRecursively()
            dir.mkdirs()
            live().filterNot { it.deviceScoped }.map { it.key }.toSet().forEach { key ->
                File(filesDir, key).takeIf(File::exists)?.let { move(it, File(dir, key)) }
            }
        }

        /**
         * Puts back what [stash] moved to [dir], only [keys] when given, and drops the rest along with
         * [dir]. Live values of the restored keys are read again from their files.
         */
        fun unstash(dir: File, keys: Set<String>? = null) {
            val restored = dir.listFiles().orEmpty().filter { keys == null || it.name in keys }
            restored.forEach { move(it, File(filesDir, it.name)) }
            dir.deleteRecursively()
            val names = restored.mapTo(HashSet()) { it.name }
            live().filter { it.key in names }.forEach { it.reload() }
        }

        private fun live(): List<Persister<*>> = preferences.mapNotNull { it.get() }

        private fun move(from: File, to: File) {
            to.delete()
            if (!from.renameTo(to)) {
                from.copyTo(to, overwrite = true)
                from.delete()
            }
        }

        @JvmStatic
        fun reset() = reset(includeDeviceScoped = true)

        @JvmStatic
        fun reset(includeDeviceScoped: Boolean) {
            preferences.removeAll { reference ->
                reference.get()?.let {
                    if (!includeDeviceScoped && it.deviceScoped) return@let false
                    it.clear(true)
                    false
                } ?: true
            }
        }
    }
}
