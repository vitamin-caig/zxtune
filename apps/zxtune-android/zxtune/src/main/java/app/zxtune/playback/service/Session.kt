/**
 * @file
 * @brief Playback session coordinating the accepted queue and active sequence
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.service

import android.net.Uri
import android.os.Bundle
import app.zxtune.CompositeReleaseable
import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.TimeStamp
import app.zxtune.core.Player
import app.zxtune.playback.ItemRef
import app.zxtune.playback.NoPlayableFeedItems
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.TimelineId
import app.zxtune.playback.service.SourceToken.afterSeek
import app.zxtune.playback.service.SourceToken.nextTimeline
import app.zxtune.playback.service.SourceToken.playbackId
import app.zxtune.playback.service.SourceToken.sequenceId
import app.zxtune.playback.service.SourceToken.timeline
import app.zxtune.playback.service.SourceToken.withPlayback
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.SamplesCount
import app.zxtune.sound.plus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun interface SourcePermissions {
    fun allows(run: Player.RunId): Boolean
}

internal fun interface SourceAnalytics {
    fun sendPlayEvent(item: PlayableItem, player: Player)
}

internal class Session(
    private val sampleRate: Frequency,
    private val scope: CoroutineScope,
    private val permissions: SourcePermissions,
    private val analytics: SourceAnalytics,
    private val spectrumBands: (Player.RunId, PcmSource.Token) -> Int = { _, _ -> 0 },
    private val loadSlot: Mutex = Mutex(),
    private val loadDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val openItem: suspend (ItemRef) -> Result<PlayableItem?> = ItemLoader::open,
    private val noTracks: String = "No playable items",
    private val loadScope: CoroutineScope = scope,
) : CompositeReleaseable() {
    private val lane = Mutex()
    private val stateLock = Any()
    private val releaseCompleted = CompletableDeferred<Unit>()
    private var closed = false

    // Installed and cleared together: playback != null ⟺ acceptedQueue != null.
    private var playback: Playback? = null
    private var acceptedQueue: Queue? = null
    private var navigationStream: ItemsChannel? = null
    private var automaticAdvance: Selection.Automatic? = null
    private var retiredAutomatic: Selection.Automatic? = null
    private var pendingOperation: Selection.Manual? = null

    @Volatile
    private var currentToken = PcmSource.Token(0)
    private var looped = false

    // Valid only for the active playback; cleared on install, reset and release.
    private var preloaded: Preloaded? = null
    private val snapshotFlow = MutableStateFlow(SourceSnapshot(currentToken))
    private var snapshot: SourceSnapshot
        get() = snapshotFlow.value
        set(value) {
            snapshotFlow.value = value
        }

    val playbackSnapshot: SourceSnapshot
        get() = synchronized(stateLock) { snapshot }

    val snapshots: StateFlow<SourceSnapshot> = snapshotFlow.asStateFlow()

    val token: PcmSource.Token
        get() = synchronized(stateLock) { currentToken }

    val pcmSource: PcmSource = PcmAdapter()

    fun cancelAutomaticAdvance() {
        val stream = synchronized(stateLock) { cancelAutomaticAdvanceLocked() }
        releaseNow(stream)
    }

    /**
     * Opens an exact track or searches a feed or saved playlist for the first playable entry.
     */
    suspend fun open(
        queue: Queue,
        uri: Uri,
        position: TimeStamp? = null,
        beforeCommit: suspend () -> Unit = {},
    ): Result<Unit> {
        val operation = beginOperation(queue, beforeCommit)
        if (operation == null) {
            releaseNow(queue)
            return failure(CancellationException())
        }
        var stream: ItemsChannel? = null
        return try {
            awaitAutomaticRetirement()
            if (!isCurrent(operation)) {
                return failure(CancellationException())
            }
            val selected = queue.select(uri).getOrThrow()
            if (!registerStream(selected, operation)) {
                releaseStream(selected)
                return failure(CancellationException())
            }
            stream = selected
            if (!searchCandidates(queue, selected, operation, position)) {
                return failure(IllegalStateException(noTracks))
            }
            Result.success(Unit)
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            failure(e)
        } finally {
            try {
                releaseNow(removePending(operation))
                stream?.let(::releaseInFlight)
            } finally {
                finishOperation(operation)
            }
        }
    }

    /**
     * Moves inside the accepted queue without retiring the current item unless a candidate plays.
     */
    suspend fun navigate(direction: Int, beforeCommit: suspend () -> Unit = {}): Result<Boolean> {
        if (direction == 0) return Result.success(false)
        return requestMove(direction > 0, beforeCommit)?.execute?.invoke() ?: Result.success(false)
    }

    internal class MoveRequest(val execute: suspend () -> Result<Boolean>, val cancel: () -> Unit)

    fun requestMove(forward: Boolean, beforeCommit: suspend () -> Unit): MoveRequest? {
        val (operation, step, retired) = synchronized(stateLock) {
            val current = playback ?: return null
            if (closed) return null
            val queue = checkNotNull(acceptedQueue)
            val previous = pendingOperation
            val prior = previous?.navigation?.takeIf { previous.expected === current }
            val navigation = prior ?: Navigation(current.ref, scope)
            val command = Selection.Manual(current, null, beforeCommit, navigation)
            val replaced = previous?.let {
                it.superseded.complete(Unit)
                if (prior == null) it.navigation?.job?.cancel()
                it.queue.also { _ -> it.queue = null }
            }
            pendingOperation = command
            val stream = navigationStream.also { navigationStream = null }
            retireAutomaticLocked()
            val predecessor = navigation.tail
            // The next command needs this reference even if it supersedes this command's load.
            val step = navigation.scope.async(start = CoroutineStart.LAZY) {
                predecessor?.join()
                try {
                    Result.success(resolveMove(queue, command, navigation, forward))
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    failure(e)
                }
            }
            navigation.tail = step
            Triple(command, step, listOfNotNull(replaced, stream))
        }
        retired.forEach(::releaseNow)
        step.start()
        return MoveRequest(
            execute = {
                try {
                    val target = step.await().getOrThrow()
                    if (target == null) {
                        Result.success(false)
                    } else {
                        Result.success(
                            searchCandidates(
                                target.queue,
                                target.stream,
                                operation,
                                null,
                                target = target
                            )
                        )
                    }
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    failure(e)
                } finally {
                    finishOperation(operation)
                }
            },
            cancel = { finishOperation(operation) }
        )
    }

    private suspend fun resolveMove(
        queue: Queue,
        operation: Selection.Manual,
        navigation: Navigation,
        forward: Boolean,
    ): MoveTarget? {
        awaitAutomaticRetirement()
        val boundary = synchronized(stateLock) {
            if (pendingOperation?.navigation !== navigation) throw SelectionSuperseded()
            navigation.head
        }
        val stream = queue.openMove(boundary, forward, navigation.order).getOrThrow()
        var transferred = false
        try {
            val first = stream.nextItem().let {
                it.exceptionOrNull()?.let { error -> throw error }
                it.getOrNull()
            }
            return synchronized(stateLock) {
                if (pendingOperation?.navigation !== navigation) throw SelectionSuperseded()
                if (first != null) navigation.head = first
                if (!isCurrentLocked(operation)) return@synchronized null
                val fromPending = !boundary.sameOccurrence(navigation.accepted)
                val ref = first ?: boundary.takeIf { fromPending } ?: return@synchronized null
                if (fromPending && ref.sameOccurrence(navigation.accepted)) return@synchronized null
                navigationStream = stream
                transferred = true
                MoveTarget(queue, stream, ref, atEnd = first == null, fromPending = fromPending)
            }
        } finally {
            if (!transferred) releaseStream(stream)
        }
    }

    suspend fun replay(): Boolean = lane.withLock {
        currentCoroutineContext().ensureActive()
        val current = statePlayback()
        if (closed || current == null) {
            return@withLock false
        }
        val target = if (current.cursor.seek) current.cursor.position else TimeStamp.EMPTY
        val landing = current.renderer?.let { handle ->
            try {
                handle.session.position = target
                handle.session.position
            } catch (e: Exception) {
                LOG.w(e) { "Failed to restart ${current.snapshotItem.id}" }
                return@withLock false
            }
        } ?: target
        var canceled: ItemsChannel? = null
        val published = synchronized(stateLock) {
            if (closed) {
                false
            } else {
                resetPlayback(current, landing)
                currentToken = currentToken.nextTimeline()
                publishLocked(current, PlaybackControl.State.STOPPED)
                canceled = cancelAutomaticAdvanceLocked()
                true
            }
        }
        if (!published) {
            return@withLock false
        }
        canceled?.let(::releaseStream)
        true
    }

    /**
     * Applies a seek to the selected renderer and returns its actual landing.
     * A stale or failed seek leaves the current timeline untouched.
     */
    suspend fun seek(token: PcmSource.Token, position: TimeStamp): TimeStamp? = lane.withLock {
        currentCoroutineContext().ensureActive()
        val current = statePlayback()
        if (current == null || token.playbackId != this.token.playbackId) {
            return@withLock null
        }
        val existing = current.renderer
        var handle = existing
        val landing = try {
            val session = (existing ?: current.getOrCreateRenderer(
                sampleRate,
                TimeStamp.EMPTY,
                looped,
            ).also {
                handle = it
            }).session
            session.position = position
            session.position
        } catch (e: Exception) {
            if (handle !== existing) current.dropRenderer()
            LOG.w(e) { "Failed to seek ${current.snapshotItem.id}" }
            return@withLock null
        }
        val fresh = handle !== existing
        var canceled: ItemsChannel? = null
        val published = synchronized(stateLock) {
            if (closed) {
                false
            } else {
                resetPlayback(current, landing, seek = true)
                currentToken = currentToken.afterSeek()
                publishLocked(current, snapshot.state)
                canceled = cancelAutomaticAdvanceLocked()
                true
            }
        }
        if (!published) {
            if (fresh) current.dropRenderer()
            return@withLock null
        }
        canceled?.let(::releaseStream)
        landing
    }

    suspend fun setLooped(value: Boolean): Unit = lane.withLock {
        looped = value
        statePlayback()?.applyLooped(looped)
    }

    /**
     * Reads engine properties for [playbackId] from the active announced renderer using
     * [request] as the property/default map. On success, updates and returns [request] with the
     * playbackId.
     */
    fun trackingState(): app.zxtune.playback.TrackingState? {
        val current = statePlayback() ?: return null
        val position = current.renderer?.takeIf { it.announced }?.session?.trackingPosition()
            ?: return null
        if (statePlayback() !== current) return null
        return app.zxtune.playback.TrackingState(
            app.zxtune.playback.TrackingState.Generation(current.id.value),
            position
        )
    }

    fun patternPresentation(
        generation: app.zxtune.playback.TrackingState.Generation,
        pattern: Int
    ): String? {
        val current = statePlayback()?.takeIf { it.id.value == generation.value } ?: return null
        if (current.renderer?.session?.trackingPosition() == null) return null
        val text = current.item.getPatternPresentation(pattern) ?: return null
        if (statePlayback() !== current) return null
        return if (text.length <= 64 * 1024) text else ""
    }

    suspend fun readProperties(playbackId: Playback.Id, request: Bundle): Bundle? = lane.withLock {
        val current = statePlayback() ?: return@withLock null
        if (currentToken.playbackId != playbackId) {
            return@withLock null
        }
        val handle = current.renderer
        if (handle == null || !handle.announced) {
            return@withLock null
        }
        try {
            handle.session.readProperties(request)
            request.putLong(PlaybackParameters.KEY_PLAYBACK_ID, playbackId.value.toLong())
            request
        } catch (e: Exception) {
            LOG.w(e) { "Failed to read renderer properties" }
            null
        }
    }

    /**
     * Writes engine properties for [playbackId] to the active announced renderer.
     */
    suspend fun writeProperties(playbackId: Playback.Id, values: Bundle): Boolean = lane.withLock {
        val current = statePlayback() ?: return@withLock false
        if (currentToken.playbackId != playbackId) {
            return@withLock false
        }
        val handle = current.renderer
        if (handle == null || !handle.announced) {
            return@withLock false
        }
        try {
            handle.session.writeProperties(values)
        } catch (e: Exception) {
            LOG.w(e) { "Failed to write renderer properties" }
            false
        }
    }

    private suspend fun pullPcm(
        run: Player.RunId,
        token: PcmSource.Token,
        destination: PcmBuffer.Slice,
    ): PullResult {
        while (true) {
            if (!allowsPull(run, token)) {
                return PullResult.Superseded
            }
            val current = statePlayback() ?: return PullResult.Superseded
            val terminal = lane.withLock {
                if (statePlayback() !== current) return PullResult.Superseded
                current.outcome?.let {
                    return if (allowsPull(run, token)) it else PullResult.Superseded
                }
                val caller = currentCoroutineContext()[Job]
                when (val result = fill(current, run, token, destination)) {
                    is Slice -> return commitPcmLocked(current, run, token, result, caller)

                    PullResult.Superseded -> return result

                    is PullResult.Terminal -> TerminalFill(
                        result,
                        this.token.timeline,
                        emptyFirstRender = result == PullResult.End &&
                            current.renderer?.announced != true,
                    )
                }
            }
            settleTerminal(current, run, token, terminal)?.let { return it }
        }
    }

    override fun onRelease() {
        val resources = synchronized(stateLock) {
            closed = true
            snapshot = snapshot.copy(state = PlaybackControl.State.STOPPED, advances = false)
            val navigation = navigationStream.also { navigationStream = null }
            retireAutomaticLocked()
            val pending = pendingOperation?.let { operation ->
                operation.superseded.complete(Unit)
                operation.finished.complete(Unit)
                operation.navigation?.job?.cancel()
                operation.queue.also { operation.queue = null }
            }
            pendingOperation = null
            listOfNotNull<Releaseable>(
                navigation,
                pending,
                acceptedQueue?.takeIf { it !== pending },
            )
        }
        // Composite release is LIFO, so watch in reverse to keep the existing release order.
        resources.asReversed().forEach(::watch)
    }

    override fun afterRelease() {
        scope.launch {
            try {
                lane.withLock {
                    val current = synchronized(stateLock) {
                        playback.also {
                            playback = null
                            acceptedQueue = null
                        }
                    }
                    preloaded = null
                    current?.let(::retirePlayback)
                }
            } catch (e: Exception) {
                LOG.w(e) { "Failed to retire playback session" }
            } finally {
                releaseCompleted.complete(Unit)
            }
        }
    }

    suspend fun awaitRelease() = releaseCompleted.await()

    suspend fun close() {
        release()
        awaitRelease()
    }

    private suspend fun searchCandidates(
        queue: Queue,
        stream: ItemsChannel,
        selection: Selection,
        position: TimeStamp?,
        target: MoveTarget? = null,
    ): Boolean {
        var lastFailure: Throwable? = null
        var first = if (target?.atEnd == true) {
            refreshRetained(queue, target.ref, selection)
        } else {
            target?.ref
        }
        val navigation = (selection as? Selection.Manual)?.navigation
        val available: (suspend (ItemRef) -> Boolean)? = if (navigation != null) {
            { ref -> queue.refresh(ref) != null }
        } else {
            null
        }
        while (true) {
            val received = if (first == null && target?.atEnd != true) {
                stream.nextItem()
            } else {
                null
            }
            val ref = first ?: received?.getOrNull()
            first = null
            if (ref == null) {
                if (!isCurrent(selection)) throw SelectionSuperseded()
                val feedError = received?.exceptionOrNull()
                val error = if (feedError is NoPlayableFeedItems) {
                    lastFailure ?: feedError
                } else {
                    feedError ?: lastFailure
                }
                error?.let { throw it }
                return false
            }
            if (navigation != null) {
                synchronized(stateLock) {
                    if (!isCurrentLocked(selection)) throw SelectionSuperseded()
                    navigation.head = ref
                }
                if (target?.fromPending == true && ref.sameOccurrence(navigation.accepted)) {
                    return false
                }
            }
            val opened = loadItem(ref, selection)
            val error = opened.exceptionOrNull()
            if (error is CancellationException) throw error
            val item = opened.getOrNull()
            if (item != null) {
                try {
                    val rejected = acceptCandidate(
                        queue,
                        ref,
                        item,
                        position,
                        selection,
                        available
                    ) ?: return true
                    lastFailure = rejected
                } catch (_: CandidateRemoved) {
                    // Continue in this channel if the row disappeared during handoff.
                }
            } else {
                if (error != null) lastFailure = error
            }
        }
    }

    private suspend fun refreshRetained(queue: Queue, ref: ItemRef, selection: Selection) =
        coroutineScope {
            if (!isCurrent(selection)) throw SelectionSuperseded()
            val query = async(start = CoroutineStart.LAZY) { queue.refresh(ref) }
            val superseded = selection.superseded.invokeOnCompletion {
                query.cancel(SelectionSuperseded())
            }
            try {
                query.await()
            } finally {
                superseded.dispose()
            }
        }

    private suspend fun loadItem(ref: ItemRef, selection: Selection): Result<PlayableItem?> =
        suspendCancellableCoroutine { result ->
            // The selection may detach while the worker still owns the physical load slot.
            val work = loadScope.launch(loadDispatcher, start = CoroutineStart.LAZY) {
                val opened = try {
                    loadSlot.withLock { openItem(ref) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                result.resume(opened) { _, late, _ -> releaseNow(late.getOrNull()) }
            }
            val superseded = selection.superseded.invokeOnCompletion {
                result.cancel(SelectionSuperseded())
            }
            result.invokeOnCancellation { work.cancel() }
            work.invokeOnCompletion { failure ->
                superseded.dispose()
                if (failure != null) result.cancel(failure)
            }
            work.start()
        }

    private suspend fun acceptCandidate(
        queue: Queue,
        ref: ItemRef,
        item: PlayableItem,
        position: TimeStamp?,
        selection: Selection,
        available: (suspend (ItemRef) -> Boolean)? = null,
    ): Exception? {
        val candidate = try {
            if (!isCurrent(selection)) throw SelectionSuperseded()
            Playback.create(ref, item)
        } catch (e: Throwable) {
            releaseNow(item)
            throw e
        }
        var installed = false
        try {
            val rejected = lane.withLock {
                currentCoroutineContext().ensureActive()
                if (!isCurrent(selection)) throw SelectionSuperseded()
                probe(candidate, position)
            }
            if (rejected != null) return rejected
            // The writer must settle outside the renderer lane: its final pull may need it.
            if (available?.invoke(ref) == false) throw CandidateRemoved()
            if (selection is Selection.Manual && !selection.handoff) {
                selection.beforeCommit()
                selection.handoff = true
                if (available?.invoke(ref) == false) throw CandidateRemoved()
            }
            lane.withLock {
                val caller = currentCoroutineContext()[Job]
                val retired = install(candidate, queue, selection, caller)
                    ?: throw SelectionSuperseded()
                installed = true
                retireSelection(retired, queue)
                // beforeCommit() releases the lane, so loop mode may have changed since probe().
                candidate.applyLooped(looped)
            }
            return null
        } finally {
            if (!installed) candidate.release()
        }
    }

    private suspend fun move(direction: Int, selection: Selection): Result<Boolean> {
        val current = selection.expected
            ?: return failure(IllegalStateException("No selected item"))
        if (!isCurrent(selection)) {
            return failure(SelectionSuperseded())
        }
        val queue = synchronized(stateLock) {
            if (!isCurrentLocked(selection)) return failure(SelectionSuperseded())
            checkNotNull(acceptedQueue) {
                "Active playback has no accepted queue"
            }
        }
        val stream = try {
            if (direction > 0) {
                val tailWait = if (selection is Selection.Automatic) {
                    750.milliseconds
                } else {
                    Duration.ZERO
                }
                queue.forward(current.ref, tailWait).getOrThrow()
            } else {
                queue.backward(current.ref).getOrThrow()
            }
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            return failure(e)
        }
        if (!registerStream(stream, selection)) {
            releaseStream(stream)
            return failure(SelectionSuperseded())
        }
        return try {
            Result.success(searchCandidates(queue, stream, selection, null))
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            failure(e)
        } finally {
            releaseInFlight(stream)
        }
    }

    private fun fill(
        current: Playback,
        run: Player.RunId,
        token: PcmSource.Token,
        destination: PcmBuffer.Slice,
    ): PullResult {
        if (!allowsPull(run, token)) {
            return PullResult.Superseded
        }
        preloaded?.let {
            return copyPreloaded(it, destination, run)
        }
        val handle = current.renderer ?: try {
            current.getOrCreateRenderer(sampleRate, current.cursor.position, looped)
        } catch (e: Exception) {
            return PullResult.Failed(e)
        }
        return try {
            val pcm = handle.session.render(destination, run, spectrumBands(run, this.token))
                ?: return PullResult.End
            val batchToken = this.token.let { if (pcm.loopChanged) it.nextTimeline() else it }
            Slice(destination.copy(size = pcm.size), batchToken, pcm.start, pcm.end, pcm.spectrum)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PullResult.Failed(e)
        }
    }

    private fun commitPcmLocked(
        current: Playback,
        run: Player.RunId,
        token: PcmSource.Token,
        slice: Slice,
        caller: Job?,
    ): PullResult {
        val pcm = slice.pcm
        val cached = preloaded
        if (caller?.isActive == false || !allowsPull(run, token)) {
            if (cached == null && statePlayback() === current) {
                preloaded = Preloaded(
                    pcm.copyBuffer(),
                    slice.token,
                    slice.start,
                    slice.end,
                    sampleRate,
                    slice.spectrum,
                )
            }
            return PullResult.Superseded
        }
        val handle = current.renderer ?: return PullResult.Superseded
        synchronized(stateLock) {
            if (closed || playback !== current || current.renderer !== handle) {
                return PullResult.Superseded
            }
            currentToken = slice.token
            if (cached != null) {
                cached.consumed += pcm.size
                if (cached.remaining == SamplesCount(0)) {
                    preloaded = null
                }
            }
            current.moveTo(slice.end)
            current.markAnnounced()
            publishLocked(current, PlaybackControl.State.PLAYING, slice.start)
        }
        return slice
    }

    private suspend fun settleTerminal(
        current: Playback,
        run: Player.RunId,
        token: PcmSource.Token,
        fill: TerminalFill,
    ): PullResult? {
        var advance: Selection.Automatic? = null
        val terminal = when {
            fill.emptyFirstRender -> PullResult.Failed(NoPcmException())

            fill.result == PullResult.End -> {
                val (pending, selection) = synchronized(stateLock) {
                    val operation = pendingOperation
                    operation to if (operation == null) {
                        Selection.Automatic(current, run, token, fill.timeline)
                            .also { automaticAdvance = it }
                    } else {
                        null
                    }
                }
                if (pending != null) {
                    pending.finished.await()
                    return PullResult.Superseded
                }
                advance = checkNotNull(selection)
                val moved = try {
                    move(1, advance)
                } finally {
                    advance.finished.complete(Unit)
                }
                if (moved.getOrNull() == true) return null
                val failure = moved.exceptionOrNull()
                when {
                    failure is SelectionSuperseded || !isCurrent(advance) ->
                        return PullResult.Superseded

                    failure != null -> PullResult.Failed(failure.asException())

                    else -> PullResult.End
                }
            }

            else -> fill.result
        }
        return finishTerminal(
            current,
            run,
            token,
            fill.timeline,
            terminal,
            fill.emptyFirstRender,
            advance
        )
    }

    private suspend fun finishTerminal(
        current: Playback,
        run: Player.RunId,
        token: PcmSource.Token,
        expectedTimeline: TimelineId,
        terminal: PullResult.Terminal,
        discardRenderer: Boolean,
        advance: Selection.Automatic?,
    ): PullResult {
        if (statePlayback() !== current || !allowsPull(run, token) ||
            this.token.timeline != expectedTimeline) {
            return PullResult.Superseded
        }
        return lane.withLock {
            val caller = currentCoroutineContext()
            if (!allowsPull(run, token)) return@withLock PullResult.Superseded
            val shouldDrop = synchronized(stateLock) {
                caller.ensureActive()
                if (closed || playback !== current ||
                    currentToken.timeline != expectedTimeline ||
                    (advance != null && !isCurrentLocked(advance))) {
                    return@withLock PullResult.Superseded
                }
                current.settle(terminal)
                publishLocked(current, PlaybackControl.State.STOPPED)
                discardRenderer
            }
            if (shouldDrop) current.dropRenderer()
            terminal
        }
    }

    private fun probe(candidate: Playback, position: TimeStamp?): Exception? {
        if (closed) {
            return CancellationException()
        }
        return try {
            val handle = candidate.getOrCreateRenderer(
                sampleRate,
                position ?: TimeStamp.EMPTY,
                looped,
            )
            val session = handle.session
            candidate.moveTo(session.position, seek = position != null)
            if (position == null && !session.prime()) {
                candidate.dropRenderer()
                return NoPcmException()
            }
            null
        } catch (e: Exception) {
            candidate.dropRenderer()
            candidate.moveTo(position ?: TimeStamp.EMPTY, seek = position != null)
            e
        }
    }

    private fun install(
        candidate: Playback,
        queue: Queue,
        selection: Selection,
        caller: Job?,
    ): RetiredSelection? = synchronized(stateLock) {
        if (caller?.isActive == false || !isCurrentLocked(selection)) return null
        if (selection is Selection.Automatic && !permissions.allows(selection.run)) return null
        val previous = playback
        val sequenceId = when (selection) {
            is Selection.Manual -> SourceToken.newSequenceId()
            is Selection.Automatic -> currentToken.sequenceId
        }
        currentToken = currentToken.withPlayback(sequenceId, candidate.id)
        if (selection is Selection.Manual && selection.queue === queue) {
            selection.queue = null
        }
        val retired = RetiredSelection(previous, acceptedQueue)
        playback = candidate
        acceptedQueue = queue
        preloaded = null
        publishLocked(candidate, PlaybackControl.State.STOPPED)
        retired
    }

    private fun retireSelection(retired: RetiredSelection, keepQueue: Queue) {
        retired.playback?.let(::retirePlayback)
        releaseNow(retired.queue.takeIf { queue -> queue !== keepQueue })
    }

    private fun copyPreloaded(
        preloaded: Preloaded,
        destination: PcmBuffer.Slice,
        run: Player.RunId,
    ): Slice {
        val consumed = preloaded.consumed
        val count = minOf(destination.size, preloaded.remaining)
        val written = destination.copy(size = count)
        PcmBuffer.Slice(preloaded.buffer, consumed.toOffset(), count).copyTo(written)
        return Slice(
            written,
            preloaded.token,
            preloaded.positionAt(consumed),
            preloaded.positionAt(consumed + count),
            preloaded.spectrum?.takeIf { it.segment.run == run }
                ?.portion(FramesCount(consumed).value, FramesCount(consumed + count).value),
        )
    }

    private fun registerStream(stream: ItemsChannel, selection: Selection,) =
        synchronized(stateLock) {
            if (isCurrentLocked(selection)) {
                navigationStream = stream
                true
            } else {
                false
            }
        }

    private fun releaseInFlight(stream: ItemsChannel) {
        val owned = synchronized(stateLock) {
            if (navigationStream === stream) {
                navigationStream = null
                true
            } else {
                false
            }
        }
        if (owned) {
            releaseStream(stream)
        }
    }

    private fun cancelAutomaticAdvanceLocked(): ItemsChannel? {
        if (automaticAdvance == null) return null
        retireAutomaticLocked()
        return navigationStream.also { navigationStream = null }
    }

    private fun retireAutomaticLocked() {
        automaticAdvance?.let {
            it.superseded.complete(Unit)
            if (!it.finished.isCompleted) retiredAutomatic = it
        }
        automaticAdvance = null
    }

    private suspend fun awaitAutomaticRetirement() {
        val retired = synchronized(stateLock) { retiredAutomatic } ?: return
        retired.finished.await()
        synchronized(stateLock) {
            if (retiredAutomatic === retired) retiredAutomatic = null
        }
    }

    private fun releaseStream(stream: ItemsChannel) = releaseNow(stream)

    private fun removePending(operation: Selection.Manual) = synchronized(stateLock) {
        if (pendingOperation === operation) {
            operation.queue.also { operation.queue = null }?.takeIf { it !== acceptedQueue }
        } else {
            null
        }
    }

    private fun beginOperation(queue: Queue, beforeCommit: suspend () -> Unit): Selection.Manual? {
        val (operation, superseded, navigation) = synchronized(stateLock) {
            if (closed) {
                return null
            }
            val current = Selection.Manual(playback, queue, beforeCommit)
            val superseded = pendingOperation.also {
                it?.superseded?.complete(Unit)
                it?.navigation?.job?.cancel()
                pendingOperation = current
            }
            val navigation = navigationStream.also { navigationStream = null }
            retireAutomaticLocked()
            Triple(
                current,
                superseded?.queue.also { superseded?.queue = null },
                navigation,
            )
        }
        releaseNow(superseded)
        navigation?.let { releaseStream(it) }
        return operation
    }

    private fun finishOperation(operation: Selection.Manual) {
        val stream = synchronized(stateLock) {
            if (pendingOperation !== operation) return@synchronized null
            pendingOperation = null
            operation.superseded.complete(Unit)
            operation.navigation?.let {
                it.job.cancel()
                navigationStream.also { navigationStream = null }
            }
        }
        stream?.let(::releaseStream)
        operation.finished.complete(Unit)
    }

    private fun isCurrent(selection: Selection) =
        synchronized(stateLock) { isCurrentLocked(selection) } &&
            (selection !is Selection.Automatic || permissions.allows(selection.run))

    private fun isCurrentLocked(selection: Selection): Boolean {
        if (closed || playback !== selection.expected) return false
        return when (selection) {
            is Selection.Manual -> pendingOperation === selection

            is Selection.Automatic -> !selection.superseded.isCompleted &&
                pendingOperation == null &&
                currentToken.sequenceId == selection.token.sequenceId &&
                currentToken.timeline == selection.timeline
        }
    }

    private fun allowsPull(run: Player.RunId, token: PcmSource.Token) = synchronized(stateLock) {
        !closed && token.sequenceId == currentToken.sequenceId
    } && permissions.allows(run)

    private fun statePlayback(): Playback? = synchronized(stateLock) {
        if (closed) null else playback
    }

    private fun resetPlayback(playback: Playback, position: TimeStamp, seek: Boolean = false) {
        playback.reset(position, seek)
        preloaded = null
    }

    private fun retirePlayback(playback: Playback) {
        val handle = playback.renderer
        try {
            if (handle != null) {
                analytics.sendPlayEvent(playback.item, handle.session.player)
            }
        } catch (e: Exception) {
            LOG.w(e) { "Failed to send play event" }
        } finally {
            playback.release()
        }
    }

    private fun publishLocked(
        current: Playback,
        state: PlaybackControl.State,
        start: TimeStamp = current.cursor.position,
    ) {
        snapshot = SourceSnapshot(
            currentToken,
            current.snapshotItem,
            state,
            current.cursor.position,
            timelineStart = if (snapshot.token == currentToken) snapshot.timelineStart else start,
        )
    }

    private fun <T> failure(e: Throwable): Result<T> = Result.failure(e.asException())

    private fun Throwable.asException() = this as? Exception ?: RuntimeException(this)

    private inner class PcmAdapter : PcmSource {
        // EOF can suspend while finding the next item outside the renderer lane.
        private val pulls = Mutex()

        override val sampleRate get() = this@Session.sampleRate
        override val token get() = this@Session.token

        override suspend fun pull(
            run: Player.RunId,
            token: PcmSource.Token,
            destination: PcmBuffer.Slice
        ): PullResult {
            require(destination.size > SamplesCount(0)) { "PCM destination must not be empty" }
            return pulls.withLock { pullPcm(run, token, destination) }
        }
    }

    private sealed class Selection(val expected: Playback?) {
        val superseded = CompletableDeferred<Unit>()

        class Manual(
            expected: Playback?,
            var queue: Queue?,
            val beforeCommit: suspend () -> Unit,
            val navigation: Navigation? = null,
        ) : Selection(expected) {
            val finished = CompletableDeferred<Unit>()
            var handoff = false
        }

        class Automatic(
            expected: Playback,
            val run: Player.RunId,
            val token: PcmSource.Token,
            val timeline: TimelineId,
        ) : Selection(expected) {
            val finished = CompletableDeferred<Unit>()
        }
    }

    private class Navigation(val accepted: ItemRef, parent: CoroutineScope) {
        val job = Job(parent.coroutineContext[Job])
        val scope = CoroutineScope(parent.coroutineContext + job)
        val order = Queue.MoveOrder(accepted)
        var tail: Job? = null
        var head = accepted
    }

    private class MoveTarget(
        val queue: Queue,
        val stream: ItemsChannel,
        val ref: ItemRef,
        val atEnd: Boolean,
        val fromPending: Boolean,
    )

    private class RetiredSelection(val playback: Playback?, val queue: Queue?,)

    private class Preloaded(
        val buffer: PcmBuffer,
        val token: PcmSource.Token,
        private val start: TimeStamp,
        private val end: TimeStamp,
        private val sampleRate: Frequency,
        val spectrum: CapturedSpectrum?,
    ) {
        var consumed = SamplesCount(0)

        val remaining: SamplesCount
            get() = buffer.size - consumed

        fun positionAt(count: SamplesCount) = if (count == buffer.size) {
            end
        } else {
            start + FramesCount(count) / sampleRate
        }
    }

    private class TerminalFill(
        val result: PullResult.Terminal,
        val timeline: TimelineId,
        val emptyFirstRender: Boolean,
    )

    private class NoPcmException : Exception("Renderer produced no PCM")
    private class CandidateRemoved : Exception()
    private class SelectionSuperseded : CancellationException()

    companion object {
        private val LOG = Logger(Session::class.java.name)
    }
}
