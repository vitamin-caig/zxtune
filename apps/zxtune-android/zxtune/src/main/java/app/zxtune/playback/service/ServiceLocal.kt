/**
 * @file
 * @brief Local implementation of PlaybackService
 * @author vitamin.caig@gmail.com
 */

package app.zxtune.playback.service

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import app.zxtune.Logger
import app.zxtune.R
import app.zxtune.Releaseable
import app.zxtune.TimeStamp
import app.zxtune.analytics.Analytics
import app.zxtune.device.sound.SoundOutputPcmTarget
import app.zxtune.playback.ItemRef
import app.zxtune.playback.MAX_SPECTRUM_BANDS
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackControl.State
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.PlaybackSnapshot
import app.zxtune.playback.SearchSelection
import app.zxtune.playback.SeekControl
import app.zxtune.playback.Visualizer
import app.zxtune.playback.service.SourceToken.playbackId
import app.zxtune.playback.service.SourceToken.sequenceId
import app.zxtune.playback.service.SourceToken.timeline
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmTarget
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal class ServiceLocal(
    private val context: Context,
    private val session: SessionStorage,
    ownerDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val renderDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val writeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createQueue: ((Uri, QueueFactory.NavigationMode) -> Queue)? = null,
    sampleRate: Frequency = SoundOutputPcmTarget.nativeSampleRate(),
    private val outputFactory: PcmTarget.Factory = PcmTarget.Factory {
        SoundOutputPcmTarget.create(context, sampleRate)
    },
    private val monotonicMillis: () -> Long = SystemClock::elapsedRealtime,
    openItem: suspend (ItemRef) -> Result<PlayableItem?> = ItemLoader::open,
    private val loadSlot: Mutex = playbackLoadSlot,
) : PlaybackService {
    private val closed = AtomicBoolean()
    private val intake = AtomicBoolean()
    private val mailbox = Channel<() -> Unit>(Channel.UNLIMITED)
    private val owner = CoroutineScope(SupervisorJob() + ownerDispatcher)
    private val worker = CoroutineScope(SupervisorJob() + ioDispatcher.limitedParallelism(1))
    private val physicalLoads = SupervisorJob(worker.coroutineContext[Job])
    private val playbackSession = Session(
        sampleRate,
        worker,
        SourcePermissions { id -> run?.let { it.id == id && isActive(it) } == true },
        SourceAnalytics(Analytics::sendPlayEvent),
        ::spectrumBands,
        loadSlot,
        ioDispatcher,
        openItem,
        noTracks = context.getString(R.string.no_tracks_found),
        loadScope = CoroutineScope(physicalLoads + ioDispatcher),
    )
    private val transport = PlayerTransport(
        playbackSession.pcmSource,
        outputFactory,
        renderDispatcher,
        writeDispatcher,
    )

    @Volatile
    private var published = playbackSession.playbackSnapshot
    private val snapshotFlow = MutableStateFlow(published.toPublic())
    private val errorChannel = Channel<String>(Channel.UNLIMITED)

    private var work: Work? = null

    @Volatile
    private var run: Run? = null
    private var nextRun = 0
    private var wanted = false
    private var handoff = false
    private var restart: PcmSource.Token? = null
    private var stoppedAt: Player.Position? = null
    private val manualMoves = mutableListOf<Job>()

    override val nowPlaying get() = published.item
    override val snapshots: StateFlow<PlaybackSnapshot> = snapshotFlow.asStateFlow()
    override val errors: Flow<String> = errorChannel.receiveAsFlow()
    override val modes = session.modes

    override suspend fun getCurrentParameters(playbackId: Playback.Id, query: Bundle): Bundle? =
        playbackSession.readProperties(playbackId, query)

    override suspend fun setCurrentParameters(playbackId: Playback.Id, values: Bundle): Boolean =
        playbackSession.writeProperties(playbackId, values)

    override val visualizer = object : Visualizer {
        override fun getTrackingState() = playbackSession.trackingState()

        override fun getPatternPresentation(
            generation: app.zxtune.playback.TrackingState.Generation,
            pattern: Int,
        ) = playbackSession.patternPresentation(generation, pattern)

        override fun getSpectrum(levels: ByteArray) {
            val count = readSpectrum(levels)
            levels.fill(0, fromIndex = count)
        }

        private fun readSpectrum(levels: ByteArray): Int {
            if (levels.isEmpty()) return 0
            val active = run ?: return 0
            synchronized(active) {
                if (!isActive(active)) return 0
                active.spectrum = SpectrumLease(
                    minOf(levels.size, MAX_SPECTRUM_BANDS),
                    monotonicMillis(),
                )
            }
            val count = transport.readSpectrum(active.id, levels)
            return if (isActive(active)) count else 0
        }
    }

    private fun isActive(active: Run) = intake.get() && !closed.get() && run === active

    private fun spectrumBands(id: Player.RunId, token: PcmSource.Token): Int {
        val active = run ?: return 0
        if (active.id != id || !isActive(active) || playbackSession.token != token) return 0
        return active.spectrum?.takeIf { monotonicMillis() - it.renewedAt < SPECTRUM_LEASE_MS }
            ?.bands ?: 0
    }

    override val seekControl = object : SeekControl {
        override val duration get() = published.item?.track?.duration ?: TimeStamp.EMPTY
        override var position: TimeStamp
            get() = published.position
            set(value) {
                val token = published.token
                post { seek(token, value) }
            }
    }

    override val playbackControl = object : PlaybackControl {
        override fun play() = post {
            work?.takeIf { it.kind == Kind.SELECT || it.kind == Kind.MOVE }?.playRequested = true
            if (run?.interrupted != false) {
                wanted = true
                run?.playAfterHalt = true
                startIfReady()
            }
        }

        override fun stop() = post {
            intake.set(false)
            wanted = false
            run?.playAfterHalt = false
            handoff = false
            playbackSession.cancelAutomaticAdvance()
            val preparing = work?.takeIf { it.kind == Kind.SEEK || it.kind == Kind.START }
            if (preparing != null) {
                stopPreparation(preparing)
                return@post
            }
            if (work?.kind != Kind.RESTORE) cancelWork()
            halt()?.let { return@post }
            publish()
        }

        override fun next() = post { move(forward = true) }
        override fun prev() = post { move(forward = false) }

        override var trackMode: PlaybackControl.TrackMode
            get() = session.trackMode
            set(value) = post { applyTrackMode(value) }

        override var sequenceMode: PlaybackControl.SequenceMode
            get() = session.get()
            set(value) = post {
                session.setSequenceMode(value)
            }
    }

    override fun toggleTrackLoop() = post {
        applyTrackMode(
            when (session.trackMode) {
                PlaybackControl.TrackMode.REGULAR -> PlaybackControl.TrackMode.LOOPED
                PlaybackControl.TrackMode.LOOPED -> PlaybackControl.TrackMode.REGULAR
            }
        )
    }

    override fun toggleShuffle() = post {
        when (session.get()) {
            PlaybackControl.SequenceMode.ORDERED ->
                session.setSequenceMode(PlaybackControl.SequenceMode.SHUFFLE)

            PlaybackControl.SequenceMode.SHUFFLE ->
                session.setSequenceMode(PlaybackControl.SequenceMode.ORDERED)

            PlaybackControl.SequenceMode.LOOPED -> Unit
        }
    }

    private fun applyTrackMode(value: PlaybackControl.TrackMode) {
        session.setTrackMode(value)
        worker.launch {
            playbackSession.setLooped(value == PlaybackControl.TrackMode.LOOPED)
        }
    }

    init {
        worker.launch {
            session.load()
            playbackSession.setLooped(session.trackMode == PlaybackControl.TrackMode.LOOPED)
        }
        owner.launch { for (action in mailbox) action() }
        owner.launch {
            playbackSession.snapshots.collect {
                post { if (work == null) publish() }
            }
        }
    }

    override fun restoreSession() = post {
        if (work != null || nowPlaying != null) return@post
        launchWork(Kind.RESTORE, { task ->
            val saved = session.load() ?: return@launchWork false
            open(task, saved.id, saved.position)
            true
        }) { _, failure ->
            failure?.let { LOG.w(it) { "Failed to restore session" } }
        }
    }

    override fun setNowPlaying(uri: Uri) = select(uri, null)

    override fun setNowPlaying(uri: Uri, search: SearchSelection) = select(uri, search)

    private fun select(uri: Uri, search: SearchSelection?) = post {
        val before = playbackSession.playbackSnapshot.token
        val selection = Work(Kind.SELECT, before.sequenceId)
        launchWork(Kind.SELECT, { task ->
            open(task, uri, search = search)
        }, prepared = selection) { _, failure ->
            if (failure == null || selection.playRequested) {
                wanted = true
            } else if (!samePlayback(before, playbackSession.token)) {
                wanted = false
            }
            failure?.let(::report)
        }
    }

    private suspend fun open(
        task: Work,
        uri: Uri,
        position: TimeStamp? = null,
        search: SearchSelection? = null
    ) {
        val queue = createQueue?.invoke(uri, session)
            ?: QueueFactory.create(context, uri, session, loadSlot, search)
        playbackSession.open(queue, uri, position) {
            awaitHalt(task)
        }.getOrThrow()
    }

    private fun move(forward: Boolean) {
        if (playbackSession.playbackSnapshot.item == null) return
        val previous = work
        if (previous?.kind == Kind.SELECT || previous?.kind == Kind.RESTORE) cancelWork()
        val prepared = Work(Kind.MOVE, playbackSession.token.sequenceId)
        val request = playbackSession.requestMove(forward) { awaitHalt(prepared) } ?: return
        if (previous?.playRequested == true ||
            (previous != null && previous.baseSequence != playbackSession.token.sequenceId &&
                (previous.kind == Kind.SELECT || previous.kind == Kind.MOVE))
        ) {
            wanted = true
        }
        prepared.onAbandon = request.cancel
        launchWork(Kind.MOVE, {
            request.execute().getOrThrow()
        }, prepared = prepared) { moved, failure ->
            if (moved == true || prepared.playRequested) wanted = true
            failure?.let(::report)
        }
    }

    private fun seek(token: PcmSource.Token, position: TimeStamp) {
        if (work?.kind == Kind.SELECT || work?.kind == Kind.RESTORE) return
        if (!samePlayback(token, playbackSession.token)) return
        val task = launchWork(Kind.SEEK, { task ->
            awaitHalt(task)
            if (samePlayback(token, playbackSession.token)) {
                playbackSession.seek(token, position)
            } else {
                null
            }
        }) { landing, failure ->
            if (landing != null) {
                restart = null
                stoppedAt = null
            }
            failure?.let(::report)
        }
        task.requested = Player.Position(token, position)
        publish()
    }

    private suspend fun awaitHalt(task: Work) {
        val reply = CompletableDeferred<Run?>()
        if (!postIfLive {
                if (work === task) {
                    if (run != null) {
                        task.awaitingCommit = true
                        handoff = true
                    }
                    reply.complete(halt())
                } else {
                    reply.cancel()
                }
            }) {
            throw CancellationException()
        }
        reply.await()?.handled?.await()
    }

    private fun halt(): Run? = run?.also { active ->
        intake.set(false)
        active.interrupted = true
        active.clock?.watch?.release()
        transport.stop(active.id)
    }

    private fun startIfReady() {
        if (!wanted || work != null || run != null || nowPlaying == null) return
        val token = playbackSession.token
        val resume = stoppedAt?.takeIf { sameTimeline(it.token, token) }
        val replay = restart?.let { sameTimeline(it, token) } == true
        launchWork(Kind.START, {
            session.awaitPreviousSave()
            transport.prepare()
            if (replay) {
                check(playbackSession.replay())
            } else if (resume != null) {
                checkNotNull(playbackSession.seek(resume.token, resume.time))
            }
        }) { _, failure ->
            if (failure == null) {
                start()
            } else {
                wanted = false
                failure?.let(::report)
            }
        }
    }

    private fun start() {
        val active = Run(Player.RunId(++nextRun))
        run = active
        intake.set(true)
        if (transport.start(active.id) { settlement ->
                post { settled(active, settlement) }
                active.settled.complete(settlement)
            }) {
            handoff = false
            restart = null
            stoppedAt = null
            publish()
        } else {
            intake.set(false)
            run = null
            wanted = false
            report(IllegalStateException(context.getString(R.string.playback_failed)))
        }
    }

    private fun settled(active: Run, result: Player.Settlement) {
        if (run !== active) return
        intake.set(false)
        run = null
        active.clock?.watch?.release()
        val snapshot = playbackSession.playbackSnapshot
        stoppedAt = Player.Position(snapshot.token, stoppedPosition(snapshot, active, result))
        restart = snapshot.token.takeIf { result.endedNaturally() }
        if (!result.stopped) {
            wanted =
                active.playAfterHalt || (active.interrupted && wanted && work?.kind == Kind.SEEK)
        }
        if (result.outputFailed) {
            worker.launch { transport.close() }
        }
        result.failure?.let(::report)
        publish()
        active.handled.complete(Unit)
        startIfReady()
    }

    private fun publish(source: SourceSnapshot = playbackSession.playbackSnapshot) {
        val active = run
        val state = if (active != null || (handoff && (wanted || work?.awaitingCommit == true))) {
            State.PLAYING
        } else {
            State.STOPPED
        }
        val requested = work?.takeUnless { it.saveOnStop }?.requested?.takeIf {
            samePlayback(it.token, source.token)
        }
        val clock = active?.let {
            if (requested == null) {
                clockFor(it, source)
            } else {
                it.clock?.watch?.release()
                it.clock = it.clock?.takeIf { clock -> clock.observed != null }
                it.clock?.takeIf { clock -> sameTimeline(clock.token, source.token) }
            }
        }
        val position = clock?.observed?.time ?: stoppedPosition(source)
        val next = source.copy(
            state = state,
            position = requested?.time ?: position,
            advances = requested == null && active?.interrupted == false && clock?.observed != null,
        )
        if (next.state == State.STOPPED) handoff = false
        published = next
        snapshotFlow.value = next.toPublic()
        session.save(source.item?.id, savedPosition(source, position, restart))
    }

    private fun clockFor(active: Run, source: SourceSnapshot): Clock {
        val clock = active.clock?.takeIf { sameTimeline(it.token, source.token) } ?: run {
            active.clock?.watch?.release()
            Clock(source.token).also { active.clock = it }
        }
        if (!active.interrupted && clock.watch == null && clock.observed == null) {
            clock.watch = transport.watchTransition(active.id, clock.token) { matched ->
                post {
                    val current = playbackSession.playbackSnapshot
                    if (run === active && !active.interrupted && active.clock === clock &&
                        work?.requested == null && sameTimeline(clock.token, current.token)
                    ) {
                        clock.observed = matched
                        clock.watch = null
                        publish(current)
                    }
                }
            }
        }
        return clock
    }

    private fun <T> launchWork(
        kind: Kind,
        block: suspend (Work) -> T,
        prepared: Work? = null,
        done: (T?, Exception?) -> Unit
    ): Work {
        cancelWork()
        val task = prepared ?: Work(kind, playbackSession.token.sequenceId)
        manualMoves.removeAll { it.isCompleted }
        val retiring = manualMoves.toList()
        work = task
        task.job = worker.launch {
            val result = try {
                if (prepared != null || kind == Kind.SELECT) retiring.joinAll()
                Result.success(block(task))
            } catch (e: CancellationException) {
                post { finish(task) { } }
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            post {
                finish(task) { done(result.getOrNull(), result.exceptionOrNull() as? Exception) }
            }
        }
        if (prepared?.kind == Kind.MOVE) manualMoves += task.job
        return task
    }

    private fun finish(task: Work, done: () -> Unit) {
        if (work !== task || task.saveOnStop) return
        work = null
        done()
        publish()
        startIfReady()
    }

    private fun stopPreparation(task: Work) {
        halt()
        if (task.saveOnStop) return
        task.saveOnStop = true
        task.job.invokeOnCompletion {
            post {
                val ownsSlot = work === task
                if (ownsSlot) work = null
                if (ownsSlot) {
                    publish()
                    startIfReady()
                }
            }
        }
        task.job.cancel()
    }

    private fun cancelWork() {
        work?.let {
            it.job.cancel()
            it.onAbandon?.invoke()
        }
        work = null
    }

    private fun report(e: Exception) {
        LOG.w(e) { "Playback command failed" }
        errorChannel.trySend(
            e.cause?.message?.takeIf(String::isNotBlank)
                ?: e.message?.takeIf(String::isNotBlank)
                ?: context.getString(R.string.playback_failed)
        )
    }

    private fun stoppedPosition(snapshot: SourceSnapshot) =
        stoppedAt?.takeIf { sameTimeline(it.token, snapshot.token) }?.time ?: snapshot.timelineStart

    override fun release() {
        if (!closed.compareAndSet(false, true)) return
        session.beginFinalSave()
        intake.set(false)
        errorChannel.close()
        mailbox.trySend {
            cancelWork()
            val active = halt()
            physicalLoads.cancel()
            val last = stoppedAt
            val replay = restart
            mailbox.cancel()
            owner.cancel()
            // This job outlives command acceptance and waits for the real renderer and writer users.
            worker.launch {
                val cleanup = coroutineContext[Job]
                worker.coroutineContext[Job]?.children?.filter {
                    it !== cleanup && it !== physicalLoads
                }?.toList()?.joinAll()
                try {
                    transport.close()
                    val snapshot = playbackSession.playbackSnapshot
                    val position = if (active != null) {
                        val result = active.settled.await()
                        if (result.endedNaturally()) {
                            TimeStamp.EMPTY
                        } else {
                            stoppedPosition(snapshot, active, result)
                        }
                    } else {
                        val stopped = last?.takeIf { sameTimeline(it.token, snapshot.token) }?.time
                            ?: snapshot.timelineStart
                        savedPosition(snapshot, stopped, replay)
                    }
                    session.save(snapshot.item?.id, position)
                } finally {
                    try {
                        playbackSession.close()
                    } finally {
                        try {
                            session.flush()
                        } finally {
                            session.release()
                            worker.cancel()
                        }
                    }
                }
            }
        }
    }

    private fun post(action: () -> Unit) {
        postIfLive(action)
    }

    private fun postIfLive(action: () -> Unit): Boolean = !closed.get() && mailbox.trySend {
        if (!closed.get()) action()
    }.isSuccess

    private class Work(val kind: Kind, val baseSequence: SourceToken.SequenceId) {
        var playRequested = false
        var onAbandon: (() -> Unit)? = null
        lateinit var job: Job
        var awaitingCommit = false
        var saveOnStop = false
        var requested: Player.Position? = null
    }

    private enum class Kind { RESTORE, SELECT, MOVE, SEEK, START }

    private class Run(val id: Player.RunId) {
        @Volatile
        var spectrum: SpectrumLease? = null
        val settled = CompletableDeferred<Player.Settlement>()
        val handled = CompletableDeferred<Unit>()
        var interrupted = false
        var playAfterHalt = false
        var clock: Clock? = null
    }

    private class SpectrumLease(val bands: Int, val renewedAt: Long)

    private class Clock(val token: PcmSource.Token) {
        var watch: Releaseable? = null
        var observed: Player.Position? = null
    }

    private fun SourceSnapshot.toPublic() =
        PlaybackSnapshot(token.playbackId, item, state, position, timeline, advances)

    private companion object {
        val LOG = Logger(ServiceLocal::class.java.name)
        const val SPECTRUM_LEASE_MS = 150L

        fun samePlayback(first: PcmSource.Token, second: PcmSource.Token) =
            first.playbackId == second.playbackId

        fun sameTimeline(first: PcmSource.Token, second: PcmSource.Token) =
            samePlayback(first, second) && first.timeline == second.timeline

        fun Player.Settlement.endedNaturally() = !stopped && !outputFailed && failure == null

        fun savedPosition(snapshot: SourceSnapshot, position: TimeStamp, replay: PcmSource.Token?) =
            if (replay != null &&
                sameTimeline(replay, snapshot.token)) {
                TimeStamp.EMPTY
            } else {
                position
            }

        fun stoppedPosition(snapshot: SourceSnapshot, run: Run, settlement: Player.Settlement) =
            settlement.audiblePosition?.takeIf { sameTimeline(it.token, snapshot.token) }?.time
                ?: run.clock?.observed?.takeIf { sameTimeline(it.token, snapshot.token) }?.time
                ?: snapshot.timelineStart
    }
}

private val playbackLoadSlot = Mutex()
