package app.zxtune.ui.visualizer

import androidx.collection.lruCache
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal class VisualizerClient(
    private val source: Visualizer,
    private val io: CoroutineDispatcher,
    private val nowNanos: () -> Long = System::nanoTime,
) : VisualizerFeed {
    private var generation: TrackingState.Generation? = null
    private val patterns = lruCache<Int, Pattern>(CACHE_BUDGET, sizeOf = { _, pattern ->
        pattern.estimatedBytes
    })
    private var lastFailedPattern: Pair<Int, Long>? = null
    private var latest: TrackView? = null

    override suspend fun getSpectrum(levels: ByteArray) = readResult {
        VisualizerReads.withSource(source) { it.readSpectrum(io, levels) }
    }

    override suspend fun getTrack(after: TrackView.Token?) = readResult { awaitTrack(after) }

    private suspend fun awaitTrack(after: TrackView.Token?): TrackView? {
        while (true) {
            val result = VisualizerReads.withSource(source) { reader ->
                reader.withTrackerLock(io) { sampleTrack(after) }
            }
            if (result != null) return result.view
            delay(TRACK_POLL_MS)
        }
    }

    private suspend fun sampleTrack(after: TrackView.Token?): Change? {
        currentCoroutineContext().ensureActive()
        val state = readState() ?: return unavailable()
        val pattern = state.position.pattern
        if (generation != state.generation) {
            generation = state.generation
            patterns.evictAll()
            lastFailedPattern = null
        }
        if (pattern !in 0 until MAX_PATTERNS) return unavailable()
        patterns.get(pattern)?.let { return trackChange(it, state.position.line, after) }
        val failure = lastFailedPattern
        if (failure?.first == pattern && nowNanos() - failure.second < RETRY_INTERVAL_NS) {
            return unavailable()
        }
        val text = source.getPatternPresentation(state.generation, pattern)
        currentCoroutineContext().ensureActive()
        val confirmed = readState() ?: return unavailable()
        if (confirmed.generation != state.generation || confirmed.position.pattern != pattern) {
            return null
        }
        if (text == null) {
            lastFailedPattern = pattern to nowNanos()
            return unavailable()
        }
        val entry = Pattern(text)
        if (entry.estimatedBytes <= CACHE_BUDGET) patterns.put(pattern, entry)
        return trackChange(entry, confirmed.position.line, after)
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

    private fun unavailable(): Change {
        latest = null
        return Change(null)
    }

    private fun trackChange(pattern: Pattern, line: Int, after: TrackView.Token?): Change? {
        if (line !in pattern.rows.indices) return unavailable()
        val previous = latest
        val rows = previous?.presentation?.takeIf { it == pattern.rows } ?: pattern.rows
        val view = if (previous != null && previous.presentation === rows &&
            previous.position == line) {
            previous
        } else {
            TrackView(TrackView.Token(tokens.incrementAndGet()), rows, line).also { latest = it }
        }
        return if (view.token == after) null else Change(view)
    }

    // Null Change means keep waiting; Change(null) means Tracker is unavailable.
    private class Change(val view: TrackView?)

    private class Pattern(text: String) {
        val rows = if (text.isEmpty()) emptyList() else text.lines()
        val estimatedBytes = text.length * Char.SIZE_BYTES + (rows.size + 1) * 32
    }

    private companion object {
        val tokens = AtomicInteger()
        const val TRACK_POLL_MS = 50L
        const val RETRY_INTERVAL_NS = 1_000_000_000L
        const val MAX_PATTERNS = 256
        const val CACHE_BUDGET = 512 * 1024
    }
}
