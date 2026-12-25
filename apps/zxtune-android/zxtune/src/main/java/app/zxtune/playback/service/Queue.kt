package app.zxtune.playback.service

import android.net.Uri
import androidx.core.os.OperationCanceledException
import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.playback.ItemRef
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal interface QueueSource {
    fun initial(): Traversal
    suspend fun captureOrder(anchor: ItemRef): Order
    suspend fun refresh(item: ItemRef): ItemRef? = item

    // May run concurrently with a blocked traversal. Release runs after it returns.
    fun cancel() {}
    suspend fun closeSource() = Unit

    fun interface Traversal : Releaseable {
        suspend fun next(): QueueResult
        override fun release() = Unit
    }

    fun interface Order {
        fun open(boundary: ItemRef, forward: Boolean): Traversal
    }

    sealed interface QueueResult {
        data class Candidate(val ref: ItemRef) : QueueResult
        data object End : QueueResult
        data class Failed(val cause: Exception) : QueueResult

        // A cancelled probe may outlive its traversal. Only its returned update runs on the lane.
        data class AtLiveTail(
            val refresh: (suspend () -> Unit)? = null,
            val probe: suspend () -> (() -> Unit),
        ) : QueueResult
        data object More : QueueResult
    }
}

/** Produces independent directional streams for one selected URI without a committed cursor. */
internal class Queue(
    io: CoroutineDispatcher = Dispatchers.IO,
    private val noTracks: String,
    private val loadSlot: Mutex = Mutex(),
    private val createSource: (Uri) -> QueueSource,
) : Releaseable {

    // Materialized under the queue worker on first demand, then shared across a burst.
    class MoveOrder(private val anchor: ItemRef) {
        private var order: Order? = null

        suspend fun get(source: QueueSource) =
            order ?: source.captureOrder(anchor).also { order = it }
    }

    private val workers = CoroutineScope(io)
    private val tailProbe = Mutex()

    // Enqueue under gate, but signal outside it: the worker may resume inline.
    private val requests = ArrayDeque<Job>()
    private val ready = Channel<Unit>(Channel.CONFLATED)
    private val closed = CompletableDeferred<Unit>()
    private val gate = Any()
    private var closing = false
    private var source: QueueSource? = null
    private var selected: Uri? = null
    private val channels = mutableSetOf<Items>()

    init {
        // The queue owns blocking I/O so a released channel never has to join it.
        workers.launch {
            try {
                for (signal in ready) {
                    while (true) {
                        val request = synchronized(gate) { requests.removeFirstOrNull() } ?: break
                        request.join()
                    }
                }
            } finally {
                closeSafely(synchronized(gate) { source.also { source = null } })
            }
        }
    }

    /** Binds the URI on first selection. Containers offer candidates in their native order. */
    suspend fun select(uri: Uri): Result<ItemsChannel> = load { openSource(uri) }.mapCatching {
        openStream(selection = true) { it.initial() }.getOrThrow()
    }

    fun forward(after: ItemRef, tailWait: Duration = Duration.ZERO) =
        openMove(after, true, MoveOrder(after), tailWait)

    fun backward(before: ItemRef) = openMove(before, false, MoveOrder(before))

    fun openMove(
        boundary: ItemRef,
        forward: Boolean,
        order: MoveOrder,
        tailWait: Duration = Duration.ZERO
    ) = openStream(tailWait = tailWait) { order.get(it).open(boundary, forward) }

    suspend fun refresh(item: ItemRef) = load {
        val current = synchronized(gate) { source.takeUnless { closing } }
            ?: throw CancellationException()
        current.refresh(item)
    }.getOrThrow()

    private fun openStream(
        selection: Boolean = false,
        tailWait: Duration = Duration.ZERO,
        make: suspend (QueueSource) -> Traversal,
    ): Result<ItemsChannel> = synchronized(gate) {
        if (closing) return Result.failure(CancellationException())
        val current = source ?: return Result.failure(IllegalStateException("Queue is not open"))
        val items = Items(selection, tailWait) { make(current) }
        channels.add(items)
        items.start()
        Result.success(items)
    }

    private suspend fun <T> load(stream: Items? = null, read: suspend () -> T): Result<T> {
        val reply = CompletableDeferred<Result<T>>()
        // A detached caller does not free the slot while physical work is still running.
        val request = workers.launch(start = CoroutineStart.LAZY) {
            try {
                reply.complete(Result.success(loadSlot.withLock { read() }))
            } catch (_: OperationCanceledException) {
                reply.complete(Result.failure(CancellationException()))
            } catch (e: CancellationException) {
                reply.complete(Result.failure(e))
                throw e
            } catch (e: Throwable) {
                reply.complete(Result.failure(e))
            }
        }
        return try {
            val queued = synchronized(gate) {
                if (closing || (stream != null && stream !in channels)) {
                    false
                } else {
                    requests.addLast(request)
                    true
                }
            }
            if (!queued) return Result.failure(CancellationException())
            ready.trySend(Unit)
            select {
                closed.onAwait { Result.failure(CancellationException()) }
                reply.onAwait { it }
            }
        } finally {
            request.cancel()
        }
    }

    override fun release() {
        val (current, active) = synchronized(gate) {
            if (closing) return
            closing = true
            source to channels.toList()
        }
        closed.complete(Unit)
        active.forEach { it.release() }
        try {
            current?.cancel()
        } finally {
            ready.trySend(Unit)
            ready.close()
        }
    }

    private suspend fun openSource(uri: Uri) {
        val existing = synchronized(gate) {
            if (closing) throw CancellationException()
            source
        }
        if (existing != null) {
            check(selected == uri) { "Queue is already open" }
            return
        }
        val created = createSource(uri)
        try {
            currentCoroutineContext().ensureActive()
            synchronized(gate) {
                if (closing) throw CancellationException()
                source = created
                selected = uri
            }
        } catch (e: Throwable) {
            closeSafely(created)
            throw e
        }
    }

    private inner class Items(
        selection: Boolean,
        tailWait: Duration,
        make: suspend () -> Traversal
    ) : ItemsChannel {
        private val results = Channel<ItemRef?>(Channel.RENDEZVOUS)
        private val demand = Channel<Unit>(Channel.CONFLATED)
        private var traversal: Traversal? = null

        private val producer = workers.launch(start = CoroutineStart.LAZY) {
            var offered = false
            var waitStarted: TimeSource.Monotonic.ValueTimeMark? = null
            var applyProbe: (() -> Unit)? = null
            try {
                for (request in demand) {
                    var refreshTail: (suspend () -> Unit)? = null
                    var refreshed = false
                    var result: QueueResult
                    while (true) {
                        result = load(this@Items) {
                            refreshTail?.invoke()
                            refreshTail = null
                            applyProbe?.invoke()
                            applyProbe = null
                            val current = traversal ?: make().also { traversal = it }
                            current.next()
                        }.getOrThrow()
                        if (result == QueueResult.More) continue
                        val tail = result as? QueueResult.AtLiveTail ?: break
                        if (tailWait == Duration.ZERO && offered && !refreshed &&
                            tail.refresh != null) {
                            refreshed = true
                            refreshTail = tail.refresh
                            continue
                        }
                        if (tailWait > Duration.ZERO) {
                            val start = waitStarted ?: TimeSource.Monotonic.markNow().also {
                                waitStarted = it
                            }
                            applyProbe = awaitTail(tail, tailWait - start.elapsedNow())
                            if (applyProbe != null) {
                                continue
                            }
                        }
                        result = QueueResult.End
                        break
                    }
                    when (result) {
                        is QueueResult.Candidate -> {
                            offered = true
                            results.send(result.ref)
                        }

                        QueueResult.End -> {
                            if (selection && !offered) error(noTracks)
                            results.send(null)
                            return@launch
                        }

                        is QueueResult.Failed -> throw result.cause

                        is QueueResult.AtLiveTail, QueueResult.More -> error("Unresolved traversal")
                    }
                }
            } catch (e: CancellationException) {
                results.close(e)
                throw e
            } catch (e: Throwable) {
                results.close(e)
            } finally {
                results.close()
                retire()
            }
        }

        fun start() = producer.start()

        override suspend fun nextItem(): ChannelResult<ItemRef?> {
            currentCoroutineContext().ensureActive()
            demand.trySend(Unit)
            return try {
                results.receiveCatching()
            } catch (e: CancellationException) {
                release()
                throw e
            }
        }

        override fun release() {
            results.cancel()
            demand.cancel()
            producer.cancel()
            retire()
        }

        private fun retire() {
            val retired = synchronized(gate) {
                if (!channels.remove(this)) return@synchronized false
                // Run after the last queued read, even when its caller has detached.
                requests.addLast(workers.launch(start = CoroutineStart.LAZY) {
                    releaseSafely(traversal)
                })
                true
            }
            if (retired) ready.trySend(Unit)
        }
    }

    private suspend fun awaitTail(tail: QueueResult.AtLiveTail, budget: Duration): (() -> Unit)? {
        if (budget <= Duration.ZERO) return null
        // Resolver calls may ignore cancellation; a stream must not join its probe on timeout.
        val probe = workers.async {
            tailProbe.withLock { runCatching { tail.probe() } }
        }
        return try {
            withTimeoutOrNull(budget) {
                probe.await().getOrThrow()
            }
        } finally {
            probe.cancel()
        }
    }
}

private suspend fun closeSafely(source: QueueSource?) {
    try {
        source?.closeSource()
    } catch (e: Exception) {
        Logger("Queue").w(e) { "Queue source cleanup failed" }
    }
}

private fun releaseSafely(resource: Releaseable?) {
    try {
        resource?.release()
    } catch (e: Exception) {
        Logger("Queue").w(e) { "Queue cleanup failed" }
    }
}
