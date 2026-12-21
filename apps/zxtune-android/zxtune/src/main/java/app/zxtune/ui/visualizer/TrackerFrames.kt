package app.zxtune.ui.visualizer

import androidx.collection.lruCache
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One cache per active visualizer connection. Called serially off the UI thread. */
internal class TrackerFrames(
    private val source: Visualizer,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private var generation: PlaybackGeneration? = null
    private val patterns = lruCache<Int, Pattern>(CACHE_BUDGET, sizeOf = { _, pattern ->
        pattern.estimatedBytes
    })
    private var missing: Pair<Int, Long>? = null

    sealed interface Inspection {
        data class Ready(val frame: VisualFrame.Tracker) : Inspection
        data class Fetch(val key: PatternKey) : Inspection
    }

    suspend fun inspect(): Inspection? {
        currentCoroutineContext().ensureActive()
        val state = readState() ?: return null
        val requested = state.patternKey()
        if (generation != requested.generation) {
            generation = requested.generation
            patterns.evictAll()
            missing = null
        }
        if (requested.pattern !in 0 until MAX_PATTERNS) return null
        patterns.get(requested.pattern)?.let { cached ->
            return cached.frame(requested, state.position.line)?.let { Inspection.Ready(it) }
        }
        val failure = missing
        if (failure?.first == requested.pattern &&
            nowNanos() - failure.second < RETRY_INTERVAL_NS) {
            return null
        }
        return Inspection.Fetch(requested)
    }

    // The caller holds the same Tracker lock from inspection through confirmation.
    suspend fun fetch(requested: PatternKey): VisualFrame.Tracker? {
        currentCoroutineContext().ensureActive()
        val text = source.getPatternPresentation(requested.generation, requested.pattern)
        currentCoroutineContext().ensureActive()
        val latest = readState() ?: return null
        if (latest.patternKey() != requested) return null
        if (text == null) {
            missing = requested.pattern to nowNanos()
            return null
        }
        val entry = Pattern(text)
        if (entry.estimatedBytes <= CACHE_BUDGET) {
            patterns.put(requested.pattern, entry)
        }
        return entry.frame(requested, latest.position.line)
    }

    private suspend fun readState() = source.getTrackingState().also {
        currentCoroutineContext().ensureActive()
    }

    private class Pattern(text: String) {
        private val rows = if (text.isEmpty()) emptyList() else text.lines()
        val estimatedBytes = text.length * Char.SIZE_BYTES + (rows.size + 1) * 32

        fun frame(key: PatternKey, line: Int): VisualFrame.Tracker? = if (line in rows.indices) {
            VisualFrame.Tracker(rows, line, key)
        } else {
            null
        }
    }

    private fun TrackingState.patternKey() = PatternKey(generation, position.pattern)

    private companion object {
        const val RETRY_INTERVAL_NS = 1_000_000_000L
        const val MAX_PATTERNS = 256
        const val CACHE_BUDGET = 512 * 1024
    }
}
