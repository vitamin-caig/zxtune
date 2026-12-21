package app.zxtune.ui.visualizer

import app.zxtune.Logger
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Selects and publishes overlay frames on Main. */
internal class DisplayVisualizer(
    private val scope: CoroutineScope,
    private val spectrumCapacity: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val frame = MutableStateFlow<VisualFrame>(VisualFrame.Clear)
    val display = frame.asStateFlow()

    private var request = Request(null, VisualizerMode.OFF, null)
    private var frames: TrackerFrames? = null
    private var trackerJob: Job? = null
    private var fallbackJob: Job? = null
    private var spectrumJob: Job? = null
    private var continuity = 0L

    fun select(next: Request) {
        val previous = request
        request = next
        val source = next.endpoint
        val sameEndpoint = previous.endpoint == source
        if (!sameEndpoint) frames = source?.let { TrackerFrames(it) }
        if (sameEndpoint && previous.mode == next.mode &&
            (next.mode != VisualizerMode.TRACKER || previous.mediaId == next.mediaId)
        ) {
            return
        }

        stopTracker()
        if (!sameEndpoint || next.mode == VisualizerMode.OFF || spectrumJob == null) {
            stopSpectrum()
            clear()
        }
        if (source == null) return
        when (next.mode) {
            VisualizerMode.OFF -> Unit
            VisualizerMode.SPECTRUM -> startSpectrum(source)
            VisualizerMode.TRACKER -> frames?.let { startTracker(source, it) }
        }
    }

    fun stop() = select(request.copy(mode = VisualizerMode.OFF))

    private fun startTracker(source: Visualizer, cache: TrackerFrames) {
        scheduleFallback(source)
        trackerJob = scope.launch {
            VisualizerReads.withSource(source) { reader ->
                while (isActive) {
                    var interval = TRACKER_POLL_MS
                    val tracker = try {
                        reader.withTracker {
                            when (val inspected = withContext(io) { cache.inspect() }) {
                                is TrackerFrames.Inspection.Ready -> inspected.frame

                                is TrackerFrames.Inspection.Fetch -> {
                                    ensureActive()
                                    val displayed = frame.value as? VisualFrame.Tracker
                                    if (displayed != null && displayed.key != inspected.key) clear()
                                    withContext(io) { cache.fetch(inspected.key) }
                                }

                                null -> null
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        LOG.w(error) { "Tracker connection failed" }
                        interval = RETRY_MS
                        null
                    }
                    ensureActive()
                    if (tracker == null) {
                        clearTracker()
                    } else {
                        stopSpectrum()
                        frame.value = tracker
                        scheduleFallback(source)
                    }
                    delay(interval)
                }
            }
        }
    }

    private fun scheduleFallback(source: Visualizer) {
        fallbackJob?.cancel()
        fallbackJob = null
        if (spectrumJob != null) return
        fallbackJob = scope.launch {
            delay(TRACKER_FALLBACK_MS)
            clearTracker()
            startSpectrum(source)
        }
    }

    private fun stopTracker() {
        trackerJob?.cancel()
        trackerJob = null
        fallbackJob?.cancel()
        fallbackJob = null
    }

    private fun startSpectrum(source: Visualizer) {
        if (spectrumJob != null) return
        spectrumJob = scope.launch {
            VisualizerReads.withSource(source) { reader ->
                val levels = ByteArray(spectrumCapacity)
                while (isActive) {
                    val interval = try {
                        reader.readSpectrum(io, source, levels)
                        SPECTRUM_POLL_MS
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        LOG.w(error) { "Spectrum connection failed" }
                        levels.fill(0)
                        RETRY_MS
                    }
                    ensureActive()
                    frame.value = VisualFrame.Spectrum(levels, continuity)
                    delay(interval)
                }
            }
        }
    }

    private fun stopSpectrum() {
        spectrumJob?.cancel()
        spectrumJob = null
    }

    private fun clearTracker() {
        if (frame.value is VisualFrame.Tracker) clear()
    }

    private fun clear() {
        ++continuity
        frame.value = VisualFrame.Clear
    }

    data class Request(val endpoint: Visualizer?, val mode: VisualizerMode, val mediaId: String?)

    private companion object {
        val LOG = Logger("DisplayVisualizer")
        const val TRACKER_POLL_MS = 50L
        const val TRACKER_FALLBACK_MS = 200L
        const val SPECTRUM_POLL_MS = 33L
        const val RETRY_MS = 500L
    }
}
