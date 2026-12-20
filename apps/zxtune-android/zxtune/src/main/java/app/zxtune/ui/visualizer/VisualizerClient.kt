package app.zxtune.ui.visualizer

import androidx.collection.lruCache
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class VisualizerClient(
    private val source: Visualizer,
    private val io: CoroutineDispatcher,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private var generation: TrackingState.Generation? = null
    private val patterns = lruCache<Int, Pattern>(CACHE_BUDGET, sizeOf = { _, pattern ->
        pattern.estimatedBytes
    })
    private var lastFailedPattern: Pair<Int, Long>? = null
    suspend fun getSpectrum(levels: ByteArray) = readResult {
        withContext(io) { source.getSpectrum(levels) }
    }

    suspend fun getTrack(expected: TrackingState.Generation) = readResult {
        withContext(io) { sampleTrack(expected) }
    }

    private suspend fun sampleTrack(expected: TrackingState.Generation): TrackSample {
        val state = readState() ?: return TrackSample.Confirmed(null)
        if (state.generation != expected) return TrackSample.Superseded
        val pattern = state.position.pattern
        if (generation != state.generation) {
            generation = state.generation
            patterns.evictAll()
            lastFailedPattern = null
        }
        if (pattern < 0) return TrackSample.Confirmed(null)
        patterns.get(pattern)?.let { return it.frame(state.position.line) }
        val failure = lastFailedPattern
        if (failure?.first == pattern && nowNanos() - failure.second < RETRY_INTERVAL_NS) {
            return TrackSample.Confirmed(null)
        }
        val text = source.getPatternPresentation(state.generation, pattern)
        currentCoroutineContext().ensureActive()
        val confirmed = readState() ?: return TrackSample.Superseded
        if (confirmed.generation != state.generation || confirmed.position.pattern != pattern) {
            return TrackSample.Superseded
        }
        if (text == null) {
            lastFailedPattern = pattern to nowNanos()
            return TrackSample.Confirmed(null)
        }
        val entry = Pattern(text)
        if (entry.estimatedBytes <= CACHE_BUDGET) patterns.put(pattern, entry)
        return entry.frame(confirmed.position.line)
    }

    private suspend fun readState() = source.getTrackingState().also {
        currentCoroutineContext().ensureActive()
    }

    private suspend inline fun <T> readResult(read: () -> T): Result<T> = try {
        Result.success(read())
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        currentCoroutineContext().ensureActive()
        Result.failure(error)
    }

    sealed interface TrackSample {
        data object Superseded : TrackSample
        data class Confirmed(val frame: VisualFrame.Tracker?) : TrackSample
    }

    private class Pattern(text: String) {
        val rows = if (text.isEmpty()) emptyList() else text.lines()
        val estimatedBytes = text.length * Char.SIZE_BYTES + (rows.size + 1) * 32

        fun frame(line: Int) = TrackSample.Confirmed(
            if (line in rows.indices) VisualFrame.Tracker(rows, line) else null,
        )
    }

    private companion object {
        const val RETRY_INTERVAL_NS = 1_000_000_000L
        const val CACHE_BUDGET = 512 * 1024
    }
}
