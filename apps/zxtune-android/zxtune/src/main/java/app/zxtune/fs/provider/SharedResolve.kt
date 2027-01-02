package app.zxtune.fs.provider

import android.net.Uri
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

private const val MAX_LOOKUPS = 4
private const val IDLE_SECONDS = 5L

internal class SharedResolve(
    private val resolver: Resolver,
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val lock = Object()
    private val lookups = mutableMapOf<Uri, Lookup>()
    private val workers = Executors.newFixedThreadPool(MAX_LOOKUPS)
    private var closed = false

    fun resolve(uri: Uri, progress: ProgressCallback): Result<VfsObject?> {
        val lookup = synchronized(lock) {
            while (true) {
                checkActive()
                val current = lookups[uri]
                current?.expireIfIdle()
                if (current?.stopping == false ||
                    current == null && lookups.size < MAX_LOOKUPS
                ) {
                    break
                }
                // Don't enqueue another distinct URI when every worker is reserved.
                lock.wait()
            }
            val active = lookups[uri] ?: Lookup(uri).also {
                workers.execute(it::run)
                lookups[uri] = it
            }
            active.attach()
            active
        }
        try {
            var previous: Schema.Status.Progress? = null
            while (true) {
                val update = synchronized(lock) {
                    checkActive()
                    val next = lookup.progress
                    if (next === previous) {
                        lookup.outcome?.let { return it.getOrThrow() }
                        lock.wait()
                        null
                    } else {
                        next
                    }
                }
                if (update != null) {
                    previous = update
                    // Notify on the request thread; observers can call back into the Provider.
                    progress.onProgressUpdate(update.done, update.total)
                }
            }
        } finally {
            synchronized(lock) { lookup.detach() }
        }
    }

    fun shutdown(): Unit = synchronized(lock) {
        if (closed) return
        closed = true
        lookups.values.forEach { it.stop() }
        lock.notifyAll()
        workers.shutdown()
        timer.shutdownNow()
    }

    private fun checkActive() {
        if (closed || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    private inner class Lookup(private val uri: Uri) {
        private var waiters = 0
        private var expiry: ScheduledFuture<*>? = null
        private var idleDeadline = 0L
        private var generation = 0L
        private var thread: Thread? = null
        var stopping = false
            private set
        var progress: Schema.Status.Progress? = null
            private set
        var outcome: Result<Result<VfsObject?>>? = null
            private set

        fun attach() {
            ++waiters
            ++generation
            expiry?.cancel(false)
            expiry = null
        }

        fun detach() {
            if (--waiters != 0 || outcome != null || stopping || closed) return
            idleDeadline = nowNanos() + TimeUnit.SECONDS.toNanos(IDLE_SECONDS)
            val token = ++generation
            expiry = timer.schedule({
                synchronized(lock) {
                    if (token == generation && waiters == 0 && outcome == null) stop()
                }
            }, IDLE_SECONDS, TimeUnit.SECONDS)
        }

        fun expireIfIdle() {
            if (!stopping && waiters == 0 && nowNanos() - idleDeadline >= 0) stop()
        }

        fun stop() {
            if (stopping) return
            stopping = true
            expiry?.cancel(false)
            thread?.interrupt()
        }

        fun run() {
            val result = runCatching {
                synchronized(lock) {
                    checkRunning()
                    thread = Thread.currentThread()
                }
                resolver.resolve(uri) { done, total ->
                    synchronized(lock) {
                        checkRunning()
                        progress = Schema.Status.Progress(done, total)
                        lock.notifyAll()
                    }
                }
            }
            synchronized(lock) {
                outcome = result
                thread = null
                expiry?.cancel(false)
                // An interrupted lookup can still be running until the resolver returns.
                lookups.remove(uri)
                lock.notifyAll()
            }
        }

        private fun checkRunning() {
            if (stopping) throw CancellationException()
        }
    }
}
