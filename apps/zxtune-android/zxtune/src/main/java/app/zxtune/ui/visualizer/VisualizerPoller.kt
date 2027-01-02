package app.zxtune.ui.visualizer

import app.zxtune.Logger
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

@OptIn(ExperimentalCoroutinesApi::class)
internal class VisualizerPoller(
    private val spectrumCapacity: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Collected on Main so request switching and rendered-frame tracking are serialized. */
    fun frames(requests: Flow<Request>): Flow<VisualFrame> = flow {
        var endpoint: Visualizer? = null
        var feed: VisualizerClient? = null
        var latest: Selection? = null
        var rendered: VisualFrame = VisualFrame.Clear
        var renderedSelection: Selection? = null
        val selections = requests.distinctUntilChanged { previous, next ->
            previous.sameDisplay(next) &&
                (next.mode == VisualizerMode.OFF || previous.stopped == next.stopped)
        }.map { request ->
            // Stop/resume keeps the display even if the stopped selection never reaches delivery.
            val previous = latest
            val display = previous?.takeIf { it.request.sameDisplay(request) }?.display ?: Any()
            val spectrumHandoff = when {
                previous?.display === display -> previous.spectrumHandoff

                request.mode == VisualizerMode.SPECTRUM &&
                    previous?.request?.mode == VisualizerMode.TRACKER &&
                    previous.request.endpoint == request.endpoint -> previous.display

                else -> null
            }
            Selection(request, display, spectrumHandoff).also { latest = it }
        }
            .buffer(Channel.CONFLATED)
        selections.transformLatest { selection ->
            // Another request may arrive while cancellation waits for a Binder read.
            if (selection !== latest) return@transformLatest
            val request = selection.request
            emit(selection to null) // Request started; delivery decides whether to clear.
            if (selection !== latest) return@transformLatest
            if (endpoint != request.endpoint) {
                endpoint = request.endpoint
                feed = null
            }
            if (request.mode == VisualizerMode.OFF || request.stopped) return@transformLatest
            val source = request.endpoint ?: return@transformLatest
            val client = feed ?: VisualizerClient(source, io).also { feed = it }
            when (request.mode) {
                VisualizerMode.OFF -> Unit

                VisualizerMode.SPECTRUM -> spectrumFrames(client).collect {
                    emit(selection to it)
                }

                VisualizerMode.TRACKER -> {
                    val generation = request.trackerGeneration ?: return@transformLatest
                    val frames = trackerFrames(client, generation).distinctUntilChanged()
                    frames.collectLatest { frame ->
                        if (frame != null) {
                            emit(selection to frame)
                        } else {
                            emit(selection to VisualFrame.Clear)
                            spectrumFrames(client).collect { emit(selection to it) }
                        }
                    }
                }
            }
        }.buffer(0).collect { (selection, frame) ->
            if (selection !== latest) return@collect
            val next = when (frame) {
                null -> {
                    val previous = renderedSelection
                    val spectrumHandoff = previous != null &&
                        previous.display === selection.spectrumHandoff &&
                        rendered is VisualFrame.Spectrum
                    if (previous?.display === selection.display || spectrumHandoff) {
                        renderedSelection = selection
                        return@collect
                    }
                    VisualFrame.Clear
                }

                VisualFrame.Clear -> {
                    // Confirmed Tracker absence only needs a clear if rows are on screen.
                    if (rendered !is VisualFrame.Tracker) return@collect
                    frame
                }

                else -> frame
            }
            rendered = next
            renderedSelection = selection.takeUnless { next == VisualFrame.Clear }
            emit(next)
        }
    }

    private fun trackerFrames(
        source: VisualizerClient,
        generation: TrackingState.Generation,
    ): Flow<VisualFrame.Tracker?> = flow {
        while (true) {
            val result = source.getTrack(generation)
            currentCoroutineContext().ensureActive()
            val error = result.exceptionOrNull()
            if (error != null) {
                LOG.w(error) { "Tracker connection failed" }
                delay(RETRY_MS)
                continue
            }
            when (val sample = result.getOrThrow()) {
                is VisualizerClient.TrackSample.Confirmed -> emit(sample.frame)
                VisualizerClient.TrackSample.Superseded -> Unit
            }
            delay(TRACKER_POLL_MS)
        }
    }

    private fun spectrumFrames(source: VisualizerClient): Flow<VisualFrame.Spectrum> = flow {
        val levels = ByteArray(spectrumCapacity)
        while (true) {
            val result = source.getSpectrum(levels)
            currentCoroutineContext().ensureActive()
            result.onFailure {
                LOG.w(it) { "Spectrum connection failed" }
                levels.fill(0)
            }
            emit(VisualFrame.Spectrum(levels))
            delay(if (result.isFailure) RETRY_MS else SPECTRUM_POLL_MS)
        }
    }

    data class Request(
        val endpoint: Visualizer?,
        val mode: VisualizerMode,
        val trackerGeneration: TrackingState.Generation?,
        val stopped: Boolean = false,
    ) {
        fun sameDisplay(other: Request) = endpoint == other.endpoint && mode == other.mode &&
            (mode != VisualizerMode.TRACKER || trackerGeneration == other.trackerGeneration)
    }

    private class Selection(val request: Request, val display: Any, val spectrumHandoff: Any?)

    private companion object {
        val LOG = Logger("VisualizerPoller")
        const val TRACKER_POLL_MS = 50L
        const val SPECTRUM_POLL_MS = 33L
        const val RETRY_MS = 500L
    }
}
