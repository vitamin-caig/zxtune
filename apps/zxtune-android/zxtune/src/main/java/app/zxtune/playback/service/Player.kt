package app.zxtune.playback.service

import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.TimeStamp
import app.zxtune.playback.MAX_SPECTRUM_BANDS
import app.zxtune.playback.service.SourceToken.playbackId
import app.zxtune.playback.service.SourceToken.timeline
import app.zxtune.sound.CHANNELS_COUNT
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.PcmTarget
import app.zxtune.sound.SampleOffset
import app.zxtune.sound.SamplesCount
import app.zxtune.sound.plus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Transport for one fixed [PcmSource]. The output target's rate must match the PCM source.
 */
internal interface Player {
    /** Unique owner-assigned run identity, including across Player replacements. */
    @JvmInline
    value class RunId(val value: Int)

    /**
     * Starts without waiting for output. Rejects a start while another run is active or
     * settling, or once [close] begins.
     * After cleanup, makes the run slot reusable and delivers one settlement per accepted run.
     * [onSettled] must enqueue that result without blocking. A rejected start has no result.
     */
    fun start(id: Player.RunId, onSettled: (Settlement) -> Unit): Boolean

    /** Reads a position for the matching active run, playback ID and timeline. */
    fun readPosition(id: RunId, token: PcmSource.Token): Position?

    /** Reads the retained spectrum of the accepted real range at the head, if any. */
    fun readSpectrum(id: RunId, levels: ByteArray): Int

    /**
     * Replaces the run's watch and checks for a match at registration and on writer head reads,
     * including while the writer waits for PCM and retains a range for the watched timeline.
     * During final drain, accepted tail padding can prove the exact end of the real audio.
     * The callback must enqueue without blocking and revalidate on delivery: cancellation
     * cannot retract a match already claimed. With no head, accepted PCM is the fallback.
     */
    fun watchTransition(
        id: RunId,
        token: PcmSource.Token,
        onMatched: (Position) -> Unit,
    ): Releaseable

    /** Revokes permission for the matching run without waiting for in-flight calls. */
    fun stop(id: Player.RunId)

    /**
     * Revokes run permission before session teardown. Waits for cleanup and settlement delivery,
     * without waiting for the owner to consume the result.
     */
    suspend fun close()

    data class Position(val token: PcmSource.Token, val time: TimeStamp)

    /**
     * [audiblePosition] is frozen before output stops. [stopped] says whether Stop revoked the
     * run before the writer claimed terminal completion.
     */
    data class Settlement(
        val runId: Player.RunId,
        val audiblePosition: Position?,
        val failure: Exception?,
        val outputFailed: Boolean = false,
        val stopped: Boolean = false,
    )
}

/**
 * Pulls PCM on one worker and writes it on another. A bounded two-buffer exchange keeps render
 * and blocking output independent; the writer owns drain, target stop and settlement.
 * Both dispatchers must accept worker dispatches and continuations until [close] returns.
 */
internal class PlayerImpl(
    private val source: PcmSource,
    private val target: PcmTarget,
    private val renderDispatcher: CoroutineDispatcher,
    private val writeDispatcher: CoroutineDispatcher,
) : Player {
    private val workers = SupervisorJob()
    private val scope = CoroutineScope(workers)
    private val gate = Any()
    private val closeLock = Mutex()
    private var current: Run? = null
    private var closed = false
    private var targetFailed = false
    private val buffers = Buffers(target)

    override fun start(id: Player.RunId, onSettled: (Player.Settlement) -> Unit): Boolean {
        val run = admit(id, onSettled) ?: return false
        run.renderJob.start()
        run.writeJob.start()
        return true
    }

    private fun admit(id: Player.RunId, onSettled: (Player.Settlement) -> Unit): Run? =
        synchronized(gate) {
            if (closed || current != null || targetFailed) return@synchronized null
            val run = Run(id, onSettled, buffers)
            current = run
            run
        }

    override fun readPosition(id: Player.RunId, token: PcmSource.Token) = synchronized(gate) {
        activeRun(id)?.readPosition()?.takeIf { it.token.matches(token) }
    }

    override fun readSpectrum(id: Player.RunId, levels: ByteArray): Int {
        val count = minOf(levels.size, MAX_SPECTRUM_BANDS)
        if (count == 0) return 0
        val spectrum = synchronized(gate) { activeRun(id)?.readSpectrum() } ?: return 0
        val last = (count - 1).coerceAtLeast(1)
        for (index in 0 until count) {
            levels[index] = spectrum[(index * spectrum.lastIndex + last / 2) / last]
        }
        return count
    }

    override fun watchTransition(
        id: Player.RunId,
        token: PcmSource.Token,
        onMatched: (Player.Position) -> Unit,
    ): Releaseable {
        val watch = Watch(token, onMatched)
        val run: Run
        val match = synchronized(gate) {
            run = activeRun(id) ?: return Releaseable {}
            run.watch = watch
            run.takeMatch(run.readPosition())
        }
        if (match != null) match.deliver() else run.watchArmed.trySend(Unit)
        return Releaseable {
            synchronized(gate) {
                val run = current
                if (run?.id == id && run.watch === watch) run.watch = null
            }
        }
    }

    private fun activeRun(id: Player.RunId) =
        current?.takeIf { it.id == id && it.state == RunState.ACTIVE }

    override fun stop(id: Player.RunId) {
        val run = synchronized(gate) { current?.takeIf { it.id == id && it.revoke() } }
        run?.stopRendering()
    }

    override suspend fun close() = withContext(NonCancellable) {
        closeLock.withLock {
            val active = synchronized(gate) {
                if (closed) return@withLock
                closed = true
                current?.takeIf { it.revoke() }
            }
            active?.stopRendering()
            workers.complete()
            workers.join()
            try {
                target.release()
            } catch (e: Exception) {
                LOG.w(e) { "Failed to release output target" }
            }
        }
    }

    private suspend fun renderLoop(run: Run) {
        try {
            var chunk = run.takeFree()
            while (true) {
                if (run.state != RunState.ACTIVE) return
                val token = source.token
                when (val result = source.pull(run.id, token, chunk.buffer.asSlice())) {
                    is Slice -> {
                        if (run.state != RunState.ACTIVE) return
                        chunk.slice = result
                        run.ready.send(chunk)
                        chunk = run.takeFree()
                    }

                    is PullResult.Terminal -> {
                        run.terminal = result
                        return
                    }

                    PullResult.Superseded -> yield()
                }
            }
        } catch (e: CancellationException) {
            if (run.state == RunState.ACTIVE) {
                run.terminal = PullResult.Failed(IllegalStateException("PCM pull was cancelled", e))
            }
            throw e
        } catch (e: Exception) {
            run.terminal = PullResult.Failed(e)
        }
    }

    private suspend fun writeLoop(run: Run) {
        var sinkFailure: Exception? = null
        var targetStarted = false
        try {
            if (run.state == RunState.ACTIVE) {
                target.start()
                targetStarted = true
            }
            while (true) {
                val chunk = awaitChunk(run) ?: break
                if (run.state != RunState.ACTIVE) break
                try {
                    writeChunk(run, chunk)
                } finally {
                    chunk.slice = null
                    run.recycle(chunk)
                }
            }
            run.renderJob.join()
            if (run.terminal != null && run.totalRealFrames > 0) drain(run)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sinkFailure = e
        } finally {
            withContext(NonCancellable) {
                run.renderJob.cancel()
                run.renderJob.join()
                finish(run, targetStarted, sinkFailure)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitChunk(run: Run): Chunk? {
        while (true) {
            val watch = synchronized(gate) { run.watchWithAcceptedPcm() }
            val next = select<ChannelResult<Chunk>?> {
                run.ready.onReceiveCatching { it }
                run.watchArmed.onReceive { null }
                if (watch != null) {
                    onTimeout(POLL_DELAY_MS) {
                        val match = synchronized(gate) {
                            if (run.state == RunState.ACTIVE && run.watch === watch) {
                                run.takeMatch(run.readPosition())
                            } else {
                                null
                            }
                        }
                        match?.deliver()
                        null
                    }
                }
            }
            if (next != null) {
                next.exceptionOrNull()?.let { throw it }
                return next.getOrNull()
            }
        }
    }

    private suspend fun writeChunk(run: Run, chunk: Chunk) {
        val slice = chunk.slice ?: return
        val start = run.totalRealFrames
        val frames = FramesCount(slice.pcm.size).value
        check(start <= Long.MAX_VALUE - frames)
        val end = start + frames
        writeFully(
            run,
            slice.pcm,
            Real(
                slice.token,
                slice.start,
                slice.end,
                start,
                end,
                slice.spectrum?.takeIf { it.segment.run == run.id },
            )
        )
    }

    private suspend fun writeFully(run: Run, slice: PcmBuffer.Slice, entry: Real? = null) {
        var offset = slice.offset.value
        var remaining = slice.size.value
        var zeroStreak = 0
        var lastHead = observeHead(run)
        while (remaining > 0) {
            val part = PcmBuffer.Slice(slice.buffer, SampleOffset(offset), SamplesCount(remaining))
            synchronized(gate) {
                if (run.state != RunState.ACTIVE) return
                run.pending = entry
            }
            val written = try {
                target.writeSamples(part)
            } catch (e: Throwable) {
                synchronized(gate) { run.pending = null }
                throw e
            }
            val head = observeHead(run) {
                run.pending = null
                run.accept(entry, written.value / CHANNELS_COUNT)
            }
            if (written > SamplesCount(0)) {
                offset += written.value
                remaining -= written.value
                zeroStreak = 0
                if (head != null) lastHead = head
            } else {
                if (head != null && head != lastHead) {
                    zeroStreak = 0
                    lastHead = head
                } else if (++zeroStreak >= ZERO_STREAK_LIMIT) {
                    throw Exception("Output write stalled")
                }
                delay(RETRY_DELAY_MS)
            }
        }
    }

    private inline fun observeHead(
        run: Run,
        includeTailPadding: Boolean = false,
        update: () -> Unit = {},
    ): Long? {
        val match: Match?
        val head = synchronized(gate) {
            update()
            val value = target.playbackHead()?.value
            if (value != null) run.lastHead = value
            match = run.takeMatch(value, includeTailPadding)
            value
        }
        match?.deliver()
        return head
    }

    private fun finish(run: Run, targetStarted: Boolean, sinkFailure: Exception?) {
        var sinkError = sinkFailure
        val stopped = synchronized(gate) {
            val stopped = run.state == RunState.STOPPED
            run.state = RunState.FINISHING
            stopped
        }
        if (stopped && sinkError is DrainStalledException) sinkError = null
        val head = try {
            if (targetStarted) observeHead(run) ?: run.totalRealFrames else null
        } catch (e: Exception) {
            LOG.w(e) { "Failed to read playback head" }
            if (sinkError == null) sinkError = e
            run.lastHead
        }
        val position = head?.let(run::settlementPosition)
        if (targetStarted) {
            try {
                target.stop()
            } catch (e: Exception) {
                LOG.w(e) { "Failed to stop output target" }
                if (sinkError == null) sinkError = e
            }
        }
        val failure =
            sinkError ?: if (stopped) null else (run.terminal as? PullResult.Failed)?.cause
        complete(
            run,
            Player.Settlement(
                run.id,
                position,
                failure,
                outputFailed = sinkError != null,
                stopped = stopped
            )
        )
    }

    private suspend fun drain(run: Run) {
        val realEnd = run.totalRealFrames
        var padded = false
        var furthestHead = Long.MIN_VALUE
        var stalledPolls = 0
        while (true) {
            if (run.state != RunState.ACTIVE) return
            val head = observeHead(run, includeTailPadding = true) ?: return
            if (head >= realEnd) return
            if (!padded && realEnd - head <= buffers.frames) {
                padded = true
                val pad = buffers.frames - (realEnd - head)
                if (pad > 0) writeSilence(run, pad.toInt())
                continue
            }
            if (head > furthestHead) {
                furthestHead = head
                stalledPolls = 0
            } else if (++stalledPolls >= DRAIN_STALL_POLLS) {
                throw DrainStalledException()
            }
            delay(POLL_DELAY_MS)
        }
    }

    private class DrainStalledException : Exception("Output drain stalled")

    private suspend fun writeSilence(run: Run, frames: Int) {
        val slice = PcmBuffer.Slice(
            buffers.silence,
            SampleOffset(0),
            SamplesCount(frames * CHANNELS_COUNT),
        )
        writeFully(run, slice)
    }

    private fun complete(run: Run, settlement: Player.Settlement) {
        synchronized(gate) {
            run.watch = null
            run.watchArmed.close()
            if (settlement.outputFailed) targetFailed = true
            if (current === run) current = null
        }
        try {
            run.onSettled(settlement)
        } catch (e: Exception) {
            LOG.w(e) { "Settlement callback failed" }
        }
    }

    private fun PcmBuffer.asSlice() = PcmBuffer.Slice(this, SampleOffset(0), size)

    private class Buffers(target: PcmTarget) {
        val first = target.allocateBuffer()
        val second = target.allocateBuffer()
        val silence = target.allocateBuffer()
        val frames = (silence.size.value / CHANNELS_COUNT).toLong()
        val maxWriteFrames = maxOf(first.size, second.size).value / CHANNELS_COUNT
    }

    private class Chunk(val buffer: PcmBuffer) {
        var slice: Slice? = null
    }

    private class Real(
        val token: PcmSource.Token,
        val start: TimeStamp,
        val end: TimeStamp,
        val frameStart: Long,
        val frameEnd: Long,
        val spectrum: CapturedSpectrum?,
    ) {
        var acceptedEnd = frameStart
        private var predecessor: ByteArray? = null

        fun inheritSpectrum(previous: Real?) {
            if (spectrum != null && previous?.token == token &&
                previous.spectrum?.segment === spectrum.segment
            ) {
                // The previous range can be evicted while this one still needs its last snapshot.
                predecessor = previous.spectrumAt(previous.acceptedEnd)
            }
        }

        fun spectrumAt(head: Long): ByteArray? = spectrum?.snapshots
            ?.lastOrNull {
                it.endFrameOffset > 0 && it.endFrameOffset <= frameEnd - frameStart &&
                    frameStart + it.endFrameOffset <= minOf(head, acceptedEnd)
            }?.levels ?: predecessor

        fun positionAt(head: Long, rate: Frequency) = Player.Position(
            token,
            if (head == frameEnd) end else start + FramesCount((head - frameStart).toInt()) / rate,
        )
    }

    private class Watch(val token: PcmSource.Token, val onMatched: (Player.Position) -> Unit)

    private class Match(val watch: Watch, val position: Player.Position) {
        fun deliver() {
            try {
                watch.onMatched(position)
            } catch (e: Exception) {
                LOG.w(e) { "Transition callback failed" }
            }
        }
    }

    private fun PcmSource.Token.matches(other: PcmSource.Token) =
        playbackId == other.playbackId && timeline == other.timeline

    private enum class RunState { ACTIVE, STOPPED, FINISHING }

    private inner class Run(
        val id: Player.RunId,
        val onSettled: (Player.Settlement) -> Unit,
        buffers: Buffers,
    ) {
        val ready = Channel<Chunk>(capacity = 1)
        val watchArmed = Channel<Unit>(Channel.CONFLATED)
        private val free = Channel<Chunk>(capacity = 2)
        private val real = ArrayDeque<Real>()
        private val maxWriteFrames = buffers.maxWriteFrames
        private var paddingFrames = 0L
        var pending: Real? = null
        var watch: Watch? = null

        @Volatile
        var state = RunState.ACTIVE

        var terminal: PullResult.Terminal? = null
        var totalRealFrames = 0L
        var lastHead: Long? = null

        val renderJob = scope.launch(renderDispatcher, start = CoroutineStart.LAZY) {
            renderLoop(this@Run)
        }.apply { invokeOnCompletion { ready.close() } }
        val writeJob = scope.launch(writeDispatcher, start = CoroutineStart.LAZY) {
            writeLoop(this@Run)
        }

        init {
            free.trySend(Chunk(buffers.first))
            free.trySend(Chunk(buffers.second))
        }

        suspend fun takeFree() = free.receive()

        fun recycle(chunk: Chunk) {
            free.trySend(chunk)
        }

        fun revoke(): Boolean {
            watch = null
            if (state == RunState.FINISHING) return false
            state = RunState.STOPPED
            return true
        }

        fun stopRendering() = renderJob.cancel()

        fun accept(entry: Real?, frames: Int) {
            if (frames == 0) return
            if (entry == null) {
                paddingFrames += frames
                return
            }
            if (entry.acceptedEnd == entry.frameStart) {
                entry.inheritSpectrum(real.lastOrNull())
                real.addLast(entry)
            }
            totalRealFrames += frames
            entry.acceptedEnd = totalRealFrames
            val capacity = target.capacityFrames.samples.value / CHANNELS_COUNT
            val cutoff = totalRealFrames - capacity - maxWriteFrames
            while (real.size > 1 && real.first().acceptedEnd <= cutoff) {
                real.removeFirst()
            }
        }

        fun readPosition(): Player.Position? {
            if (real.isEmpty() && pending == null) return null
            return try {
                audiblePosition(target.playbackHead()?.value ?: totalRealFrames)
            } catch (e: Exception) {
                LOG.w(e) { "Failed to read playback head" }
                null
            }
        }

        fun readSpectrum(): ByteArray? {
            if (real.isEmpty()) return null
            val head = try {
                target.playbackHead()?.value ?: return null
            } catch (e: Exception) {
                LOG.w(e) { "Failed to read playback head for spectrum" }
                return null
            }
            return if (head > 0) acceptedRangeAt(head - 1)?.spectrumAt(head) else null
        }

        fun watchWithAcceptedPcm() = watch?.takeIf { candidate ->
            real.any { it.token.matches(candidate.token) }
        }

        fun takeMatch(head: Long?, includeTailPadding: Boolean): Match? {
            if (watch == null) return null
            val frame = head ?: totalRealFrames
            return takeMatch(
                if (includeTailPadding) settlementPosition(frame) else audiblePosition(frame)
            )
        }

        fun takeMatch(position: Player.Position?): Match? {
            val candidate = watch ?: return null
            if (position == null || !position.token.matches(candidate.token)) return null
            watch = null
            return Match(candidate, position)
        }

        fun settlementPosition(head: Long): Player.Position? {
            val paddingEnd = totalRealFrames + paddingFrames
            return audiblePosition(if (head <= paddingEnd) minOf(head, totalRealFrames) else head)
        }

        private fun audiblePosition(head: Long): Player.Position? {
            // A head past the accepted end proves only the consumed prefix of a pending write.
            val entry = when {
                head > totalRealFrames -> pending?.takeIf { head <= it.frameEnd }
                head == totalRealFrames -> real.lastOrNull()
                else -> acceptedRangeAt(head)
            }
            return entry?.positionAt(head, source.sampleRate)
        }

        private fun acceptedRangeAt(frame: Long) =
            real.firstOrNull { frame >= it.frameStart && frame < it.acceptedEnd }
    }

    private companion object {
        val LOG = Logger(PlayerImpl::class.java.name)
        const val ZERO_STREAK_LIMIT = 3
        const val RETRY_DELAY_MS = 10L
        const val POLL_DELAY_MS = 10L
        const val DRAIN_STALL_POLLS = 200
    }
}
