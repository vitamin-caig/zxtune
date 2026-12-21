package app.zxtune.ui.visualizer

import app.zxtune.core.Player
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackerFramesTest {
    @Test
    fun `only pattern indices from zero through 255 are fetched`() = runTest {
        val source = Source()
        val frames = TrackerFrames(source)
        for (pattern in listOf(-1, 256)) {
            source.state = state(1, pattern, 0)
            assertNull(frames.read())
        }
        assertEquals(0, source.requests)

        for (pattern in listOf(0, 255, 0, 255)) {
            source.state = state(1, pattern, 0)
            assertEquals("1:$pattern:0", frames.read()?.rows?.first())
        }
        assertEquals(2, source.requests)
    }

    @Test
    fun `rows are cached until pattern or generation changes`() = runTest {
        val source = Source()
        val frames = TrackerFrames(source)
        source.state = state(1, 2, 0)
        assertEquals(frame(1, 0), frames.read())
        source.state = state(1, 2, 1)
        assertEquals(frame(1, 1), frames.read())
        assertEquals(1, source.requests)

        source.state = state(1, 3, 1)
        assertEquals("1:3:1", frames.read()?.rows?.get(1))
        source.state = state(2, 3, 1)
        assertEquals("2:3:1", frames.read()?.rows?.get(1))
        assertEquals(3, source.requests)
    }

    @Test
    fun `returning to an earlier pattern reuses text but a new generation reloads it`() = runTest {
        val source = Source()
        val frames = TrackerFrames(source)
        source.state = state(1, 2, 0)
        frames.read()
        source.state = state(1, 3, 0)
        frames.read()
        val reads = source.stateReads

        source.state = state(1, 2, 1)
        assertEquals(frame(1, 1), frames.read())
        assertEquals(reads + 1, source.stateReads)
        assertEquals(2, source.requests)

        source.state = state(2, 2, 1)
        assertEquals("2:2:1", frames.read()?.rows?.get(1))
        assertEquals(3, source.requests)
    }

    @Test
    fun `a switch during pattern loading drops old text`() = runTest {
        val source = Source()
        val frames = TrackerFrames(source)
        source.state = state(1, 2, 0)
        source.onRequest = { source.state = state(2, 2, 1) }
        assertNull(frames.read())
        assertEquals(frame(2, 1), frames.read())
    }

    @Test
    fun `a pattern switch within one generation drops old text`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        val frames = TrackerFrames(source)
        source.onRequest = { source.state = state(1, 3, 1) }
        assertNull(frames.read())
        assertEquals(PatternKey(PlaybackGeneration(1), 3), frames.read()?.key)
    }

    @Test
    fun `a fresh pattern uses the line from the second state read`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        source.onRequest = { source.state = state(1, 2, 1) }
        val frames = TrackerFrames(source)
        assertEquals(frame(1, 1), frames.read())
        assertEquals(2, source.stateReads)
    }

    @Test
    fun `no state avoids pattern lookup and missing text retries at a reduced rate`() = runTest {
        val source = Source()
        var now = 0L
        val frames = TrackerFrames(source) { now }
        assertNull(frames.read())
        assertEquals(0, source.requests)

        source.state = state(1, 2, 0)
        source.supported = false
        assertNull(frames.read())
        source.supported = true
        assertNull(frames.read())
        assertEquals(1, source.requests)
        now += 1_000_000_000L
        assertEquals(frame(1, 0), frames.read())
    }

    @Test
    fun `empty text is cached until the pattern changes`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            empty = true
        }
        var now = 0L
        val frames = TrackerFrames(source) { now }
        assertNull(frames.read())
        now += 2_000_000_000L
        assertNull(frames.read())
        assertEquals(1, source.requests)
        source.state = state(1, 3, 0)
        assertNull(frames.read())
        assertEquals(2, source.requests)
    }

    @Test
    fun `a transient pattern error does not poison the cache`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            onRequest = { throw IllegalStateException() }
        }
        val frames = TrackerFrames(source)
        assertEquals(IllegalStateException::class.java, runCatching {
            frames.read()
        }.exceptionOrNull()?.javaClass)
        source.onRequest = {}
        assertEquals(frame(1, 0), frames.read())
    }

    @Test
    fun `a cancelled read does not recheck state after fetching text`() = runTest {
        val source = Source()
        val frames = TrackerFrames(source)
        source.state = state(1, 2, 0)
        val read = launch {
            source.onRequest = { cancel() }
            frames.read()
            error("Cancelled read returned")
        }
        read.join()
        assertEquals(1, source.stateReads)
    }

    @Test
    fun `cancellation during the final state read leaves the cache unchanged`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            supported = false
        }
        val frames = TrackerFrames(source) { 0L }
        val read = launch {
            source.onState = { if (source.stateReads == 2) cancel() }
            frames.read()
            error("Cancelled read returned")
        }
        read.join()
        source.onState = {}
        source.supported = true
        assertEquals(frame(1, 0), frames.read())
    }

    @Test
    fun `inspection exposes the missing key without requesting text`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        val frames = TrackerFrames(source)
        frames.read()
        source.state = state(1, 3, 0)
        val key = PatternKey(PlaybackGeneration(1), 3)
        assertEquals(TrackerFrames.Inspection.Fetch(key), frames.inspect())
        assertEquals(1, source.requests)
        assertEquals(key, frames.fetch(key)?.key)
        assertEquals(2, source.requests)
    }

    @Test
    fun `tracker is appended to existing visualizer modes`() {
        val (off, spectrum, tracker) = VisualizerMode.entries
        assertEquals(VisualizerMode.OFF, off)
        assertEquals(VisualizerMode.SPECTRUM, spectrum)
        assertEquals(VisualizerMode.TRACKER, tracker)
        assertEquals(spectrum, off.nextOf())
        assertEquals(tracker, spectrum.nextOf())
        assertEquals(off, tracker.nextOf())
    }

    private fun state(generation: Int, pattern: Int, line: Int) = TrackingState(
        PlaybackGeneration(generation),
        Player.TrackPosition(0, pattern, line, 6, 0, 3)
    )

    private fun frame(generation: Int, line: Int) = VisualFrame.Tracker(
        listOf("$generation:2:0", "$generation:2:1"),
        line,
        PatternKey(PlaybackGeneration(generation), 2),
    )

    private suspend fun TrackerFrames.read() = when (val result = inspect()) {
        is TrackerFrames.Inspection.Ready -> result.frame
        is TrackerFrames.Inspection.Fetch -> fetch(result.key)
        null -> null
    }

    @Test
    fun `a full cache evicts the least recently used pattern`() = runTest {
        val source = Source().apply { text = "123456789\n".repeat(4800) }
        val frames = TrackerFrames(source)
        for (pattern in listOf(0, 1, 0, 2, 0, 2)) {
            source.state = state(1, pattern, 0)
            assertEquals(0, frames.read()?.line)
        }
        assertEquals(3, source.requests)
        source.state = state(1, 1, 0)
        assertEquals(0, frames.read()?.line)
        assertEquals(4, source.requests)
    }

    private class Source : Visualizer {
        var state: TrackingState? = null
        var onRequest = {}
        var onState = {}
        var requests = 0
        var stateReads = 0
        var supported = true
        var empty = false
        var text: String? = null

        override fun getSpectrum(levels: ByteArray) = levels.fill(0)

        override fun getTrackingState(): TrackingState? {
            ++stateReads
            onState()
            return state
        }

        override fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int): String? {
            ++requests
            onRequest()
            return when {
                !supported -> null
                empty -> ""
                else -> text ?: "${generation.value}:$pattern:0\n${generation.value}:$pattern:1"
            }
        }
    }
}
