package app.zxtune.ui.visualizer

import app.zxtune.Logger
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Collect on Main. Pollers use the view scope so a blocked read cannot delay a STARTED restart. */
internal class VisualizerPoller(
    private val scope: CoroutineScope,
    private val spectrumCapacity: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    fun frames(requests: Flow<Request>): Flow<VisualFrame> = flow {
        var latest: Publication? = null
        var rendered = 0L
        channelFlow {
            val session = Session { sequence, frame ->
                val publication = Publication(sequence, frame)
                latest = publication
                trySend(publication)
            }
            try {
                requests.collect(session::select)
                awaitCancellation()
            } finally {
                // Cancellation must not wait for a synchronous Binder read to return.
                session.cancel()
            }
        }.conflate().collect { publication ->
            if (publication !== latest) return@collect
            if (publication.continuity != rendered && publication.frame != VisualFrame.Clear) {
                emit(VisualFrame.Clear)
            }
            rendered = publication.continuity
            if (publication === latest) emit(publication.frame)
        }
    }

    private class Publication(val continuity: Long, val frame: VisualFrame)

    private inner class Session(private val emit: (Long, VisualFrame) -> Unit) {
        private var request: Request? = null
        private var feed: VisualizerFeed? = null
        private var trackerJob: Job? = null
        private var spectrumJob: Job? = null
        private var continuity = 0L
        private var showingTracker = false

        fun select(next: Request) {
            val previous = request
            request = next
            val source = next.endpoint
            val sameEndpoint = previous != null && previous.endpoint == source
            if (!sameEndpoint) feed = null
            if (sameEndpoint && previous?.mode == next.mode &&
                (next.mode != VisualizerMode.TRACKER || previous.mediaId == next.mediaId)
            ) {
                return
            }

            stopTracker()
            if (!sameEndpoint || next.mode != VisualizerMode.SPECTRUM || spectrumJob == null) {
                stopSpectrum()
                clear()
            }
            if (source == null || next.mode == VisualizerMode.OFF) return
            val activeFeed = feed ?: VisualizerClient(source, io).also { feed = it }
            when (next.mode) {
                VisualizerMode.OFF -> Unit
                VisualizerMode.SPECTRUM -> startSpectrum(activeFeed)
                VisualizerMode.TRACKER -> startTracker(activeFeed)
            }
        }

        fun cancel() {
            stopTracker()
            stopSpectrum()
        }

        private fun startTracker(source: VisualizerFeed) {
            trackerJob = scope.launch {
                trackerFrames(source).collect { frame ->
                    if (frame == null) {
                        clearTracker()
                        startSpectrum(source)
                    } else {
                        stopSpectrum()
                        showingTracker = true
                        emit(continuity, frame)
                    }
                }
            }
        }

        private fun stopTracker() {
            trackerJob?.cancel()
            trackerJob = null
        }

        private fun startSpectrum(source: VisualizerFeed) {
            if (spectrumJob != null) return
            val sequence = continuity
            spectrumJob = scope.launch {
                spectrumFrames(source, sequence).collect { emit(sequence, it) }
            }
        }

        private fun stopSpectrum() {
            spectrumJob?.cancel()
            spectrumJob = null
        }

        private fun clearTracker() {
            if (showingTracker) clear()
        }

        private fun clear() {
            showingTracker = false
            emit(++continuity, VisualFrame.Clear)
        }
    }

    private fun trackerFrames(source: VisualizerFeed): Flow<VisualFrame.Tracker?> = flow {
        var token: TrackView.Token? = null
        while (true) {
            val result = source.getTrack(token)
            currentCoroutineContext().ensureActive()
            val error = result.exceptionOrNull()
            if (error != null) {
                LOG.w(error) { "Tracker connection failed" }
                delay(RETRY_MS)
                continue
            }
            val track = result.getOrThrow()
            token = track?.token
            emit(track?.let { VisualFrame.Tracker(it.presentation, it.position) })
            if (track == null) delay(TRACKER_POLL_MS)
        }
    }

    private fun spectrumFrames(source: VisualizerFeed, continuity: Long): Flow<VisualFrame> = flow {
        val levels = ByteArray(spectrumCapacity)
        while (true) {
            val result = source.getSpectrum(levels)
            currentCoroutineContext().ensureActive()
            result.onFailure {
                LOG.w(it) { "Spectrum connection failed" }
                levels.fill(0)
            }
            emit(VisualFrame.Spectrum(levels, continuity))
            delay(if (result.isFailure) RETRY_MS else SPECTRUM_POLL_MS)
        }
    }

    data class Request(val endpoint: Visualizer?, val mode: VisualizerMode, val mediaId: String?)

    private companion object {
        val LOG = Logger("VisualizerPoller")
        const val TRACKER_POLL_MS = 50L
        const val SPECTRUM_POLL_MS = 33L
        const val RETRY_MS = 500L
    }
}
