package app.zxtune.ui.visualizer

import app.zxtune.core.Player
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VisualizerClientTest {
    @Test
    fun `a superseded lookup does not replace cached rows`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            text = "one\ntwo"
        }
        val client = client(source)
        val before = requireNotNull(client.read())
        source.state = state(1, 3, 0)
        source.onRequest = { source.state = state(1, 2, 0) }
        assertEquals(VisualizerClient.TrackSample.Superseded, client.getTrack(FIRST).getOrThrow())
        source.state = state(1, 2, 1)
        val after = requireNotNull(client.read())
        assertSame(before.rows, after.rows)
        assertEquals(1, after.line)
    }

    @Test
    fun `a null response for a superseded pattern is not confirmed absence`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            supported = false
        }
        source.onRequest = {
            source.state = state(2, 3, 1)
            source.onRequest = {}
        }
        val client = VisualizerClient(source, StandardTestDispatcher(testScheduler))
        assertEquals(VisualizerClient.TrackSample.Superseded, client.getTrack(FIRST).getOrThrow())
        source.supported = true
        val view = requireNotNull(client.read(2))
        assertEquals("2:3:1", view.rows[view.line])
    }

    @Test
    fun `client returns read failures but propagates cancellation`() = runTest {
        val failure = IllegalStateException("Read failed")
        var error: Exception = failure
        val source = object : Visualizer by Source() {
            override fun getSpectrum(levels: ByteArray): Unit = throw error

            override fun getTrackingState(): TrackingState? = throw error
        }
        val client = VisualizerClient(source, StandardTestDispatcher(testScheduler))
        for (result in listOf(client.getSpectrum(ByteArray(1)), client.getTrack(FIRST))) {
            val exception = result.exceptionOrNull()
            assertTrue(exception is IllegalStateException)
            assertEquals(failure.message, exception?.message)
        }

        error = CancellationException("Read cancelled")
        val spectrum = launch { client.getSpectrum(ByteArray(1)) }
        val tracker = launch { client.getTrack(FIRST) }
        spectrum.join()
        tracker.join()
        assertTrue(spectrum.isCancelled)
        assertTrue(tracker.isCancelled)
    }

    @Test
    fun `nonnegative pattern indices are fetched and cached`() = runTest {
        val source = Source()
        val frames = client(source)
        source.state = state(1, -1, 0)
        assertNull(frames.read())
        assertEquals(0, source.requests)

        for (pattern in listOf(0, 256, 0, 256)) {
            source.state = state(1, pattern, 0)
            assertEquals("1:$pattern:0", frames.read()?.rows?.first())
        }
        assertEquals(2, source.requests)
    }

    @Test
    fun `rows are cached until pattern or generation changes`() = runTest {
        val source = Source()
        val frames = client(source)
        source.state = state(1, 2, 0)
        assertFrame(1, 0, frames.read())
        source.state = state(1, 2, 1)
        assertFrame(1, 1, frames.read())
        assertEquals(1, source.requests)

        source.state = state(1, 3, 1)
        assertEquals("1:3:1", frames.read()?.rows?.get(1))
        source.state = state(2, 3, 1)
        assertEquals("2:3:1", frames.read(2)?.rows?.get(1))
        assertEquals(3, source.requests)
    }

    @Test
    fun `returning to an earlier pattern reuses text but a new generation reloads it`() = runTest {
        val source = Source()
        val frames = client(source)
        source.state = state(1, 2, 0)
        frames.read()
        source.state = state(1, 3, 0)
        frames.read()
        val reads = source.stateReads

        source.state = state(1, 2, 1)
        assertFrame(1, 1, frames.read())
        assertEquals(reads + 1, source.stateReads)
        assertEquals(2, source.requests)

        source.state = state(2, 2, 1)
        assertEquals("2:2:1", frames.read(2)?.rows?.get(1))
        assertEquals(3, source.requests)
    }

    @Test
    fun `a switch during pattern loading drops old text`() = runTest {
        val source = Source()
        val frames = client(source)
        source.state = state(1, 2, 0)
        source.onRequest = { source.state = state(2, 2, 1) }
        assertEquals(VisualizerClient.TrackSample.Superseded, frames.getTrack(FIRST).getOrThrow())
        assertFrame(2, 1, frames.read(2))
        assertEquals(2, source.requests)
    }

    @Test
    fun `a pattern switch within one generation drops old text`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        val frames = client(source)
        source.onRequest = { source.state = state(1, 3, 1) }
        assertEquals(VisualizerClient.TrackSample.Superseded, frames.getTrack(FIRST).getOrThrow())
        assertEquals("1:3:1", frames.read()?.rows?.get(1))
        assertEquals(2, source.requests)
    }

    @Test
    fun `a fresh pattern uses the line from the second state read`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        source.onRequest = { source.state = state(1, 2, 1) }
        val frames = client(source)
        assertFrame(1, 1, frames.read())
        assertEquals(2, source.stateReads)
    }

    @Test
    fun `no state avoids pattern lookup and missing text retries at a reduced rate`() = runTest {
        val source = Source()
        var now = 0L
        val frames = client(source) { now }
        assertNull(frames.read())
        assertEquals(0, source.requests)

        source.state = state(1, 2, 0)
        source.supported = false
        val beforeMiss = source.stateReads
        assertNull(frames.read())
        assertEquals(beforeMiss + 2, source.stateReads)
        source.supported = true
        assertNull(frames.read())
        assertEquals(1, source.requests)
        now += 1_000_000_000L
        assertFrame(1, 0, frames.read())
    }

    @Test
    fun `empty text is confirmed once and cached as unavailable`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            empty = true
        }
        var now = 0L
        val frames = client(source) { now }
        assertNull(frames.read())
        assertEquals(2, source.stateReads)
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
        val frames = client(source)
        assertTrue(frames.getTrack(FIRST).exceptionOrNull() is IllegalStateException)
        source.onRequest = {}
        assertFrame(1, 0, frames.read())
    }

    @Test
    fun `a cancelled read does not recheck state after fetching text`() = runTest {
        val source = Source()
        val frames = client(source)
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
        }
        val frames = client(source)
        val read = launch {
            source.onState = { if (source.stateReads == 2) cancel() }
            frames.read()
            error("Cancelled read returned")
        }
        read.join()
        source.onState = {}
        assertFrame(1, 0, frames.read())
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
        TrackingState.Generation(generation),
        Player.TrackPosition(0, pattern, line, 6, 0, 3)
    )

    private fun TestScope.client(source: Visualizer, nowNanos: () -> Long = { 0L }) =
        VisualizerClient(source, StandardTestDispatcher(testScheduler), nowNanos)

    private suspend fun VisualizerClient.read(generation: Int = 1): VisualFrame.Tracker? {
        val result = getTrack(TrackingState.Generation(generation)).getOrThrow()
        return (result as VisualizerClient.TrackSample.Confirmed).frame
    }

    private companion object {
        val FIRST = TrackingState.Generation(1)
    }

    private fun assertFrame(generation: Int, line: Int, frame: VisualFrame.Tracker?) {
        assertEquals(listOf("$generation:2:0", "$generation:2:1"), frame?.rows)
        assertEquals(line, frame?.line)
    }

    @Test
    fun `a full cache evicts the least recently used pattern`() = runTest {
        val source = Source().apply { text = "123456789\n".repeat(4800) }
        val frames = client(source)
        for (pattern in listOf(0, 1, 0, 2, 0, 2)) {
            source.state = state(1, pattern, 0)
            assertEquals(0, frames.read()?.line)
        }
        assertEquals(3, source.requests)
        source.state = state(1, 1, 0)
        assertEquals(0, frames.read()?.line)
        assertEquals(4, source.requests)
    }

    @Test
    fun `an oversized pattern is displayed without evicting cached rows`() = runTest {
        val source = Source().apply { state = state(1, 0, 0) }
        val client = client(source)
        val small = requireNotNull(client.read())
        source.text = "x\n".repeat(16_000)
        source.state = state(1, 1, 0)
        assertEquals("x", client.read()?.rows?.first())
        source.state = state(1, 0, 0)
        assertSame(small.rows, client.read()?.rows)
        assertEquals(2, source.requests)
        source.state = state(1, 1, 0)
        assertEquals("x", client.read()?.rows?.first())
        assertEquals(3, source.requests)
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

        override fun getPatternPresentation(
            generation: TrackingState.Generation,
            pattern: Int
        ): String? {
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
