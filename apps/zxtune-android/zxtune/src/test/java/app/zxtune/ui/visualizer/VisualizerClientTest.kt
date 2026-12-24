package app.zxtune.ui.visualizer

import app.zxtune.core.Player
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VisualizerClientTest {
    @Test
    fun `a superseded lookup preserves the token when visible content stays the same`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            text = "one\ntwo"
        }
        val client = client(source)
        val before = requireNotNull(client.read())
        source.state = state(1, 3, 0)
        source.onRequest = { source.state = state(1, 2, 0) }
        val pending = async { client.getTrack(before.token) }
        advanceTimeBy(100)
        assertFalse(pending.isCompleted)
        source.state = state(1, 2, 1)
        assertEquals(1, pending.await().getOrThrow()?.position)
    }

    @Test
    fun `token follows visible rows and position rather than transport generation`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            text = "one\ntwo"
        }
        val io = StandardTestDispatcher(testScheduler)
        val client = VisualizerClient(source, io)
        val before = requireNotNull(client.getTrack().getOrThrow())
        val pending = async { client.getTrack(before.token) }
        source.state = state(2, 2, 0)
        runCurrent()
        assertFalse(pending.isCompleted)

        source.state = state(2, 2, 1)
        advanceTimeBy(50)
        val after = requireNotNull(pending.await().getOrThrow())
        assertNotEquals(before.token, after.token)
        assertSame(before.presentation, after.presentation)
        assertEquals(1, after.position)

        val replacement = VisualizerClient(source, io)
        assertNotEquals(after.token, replacement.getTrack(after.token).getOrThrow()?.token)
        source.state = null
        assertNull(client.getTrack(after.token).getOrThrow())
        source.state = state(2, 2, 1)
        assertNotEquals(after.token, client.getTrack().getOrThrow()?.token)
    }

    @Test
    fun `a null response for a superseded pattern waits for a fresh view`() = runTest {
        val source = Source().apply {
            state = state(1, 2, 0)
            supported = false
        }
        source.onRequest = {
            source.state = state(2, 3, 1)
            source.onRequest = {}
        }
        val client = VisualizerClient(source, StandardTestDispatcher(testScheduler))
        val pending = async { client.getTrack() }
        runCurrent()
        assertFalse(pending.isCompleted)
        source.supported = true
        advanceTimeBy(50)
        val view = requireNotNull(pending.await().getOrThrow())
        assertEquals("2:3:1", view.presentation[view.position])
    }

    @Test
    fun `feed returns read failures but propagates cancellation`() = runTest {
        val failure = IllegalStateException("Read failed")
        var error: Exception = failure
        val source = object : Visualizer by Source() {
            override fun getSpectrum(levels: ByteArray): Unit = throw error

            override fun getTrackingState(): TrackingState? = throw error
        }
        val client = VisualizerClient(source, StandardTestDispatcher(testScheduler))
        for (result in listOf(client.getSpectrum(ByteArray(1)), client.getTrack())) {
            val exception = result.exceptionOrNull()
            assertTrue(exception is IllegalStateException)
            assertEquals(failure.message, exception?.message)
        }

        error = CancellationException("Read cancelled")
        val spectrum = launch { client.getSpectrum(ByteArray(1)) }
        val tracker = launch { client.getTrack() }
        spectrum.join()
        tracker.join()
        assertTrue(spectrum.isCancelled)
        assertTrue(tracker.isCancelled)
    }

    @Test
    fun `only pattern indices from zero through 255 are fetched`() = runTest {
        val source = Source()
        val frames = client(source)
        for (pattern in listOf(-1, 256)) {
            source.state = state(1, pattern, 0)
            assertNull(frames.read())
        }
        assertEquals(0, source.requests)

        for (pattern in listOf(0, 255, 0, 255)) {
            source.state = state(1, pattern, 0)
            assertEquals("1:$pattern:0", frames.read()?.presentation?.first())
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
        assertEquals("1:3:1", frames.read()?.presentation?.get(1))
        source.state = state(2, 3, 1)
        assertEquals("2:3:1", frames.read()?.presentation?.get(1))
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
        assertEquals("2:2:1", frames.read()?.presentation?.get(1))
        assertEquals(3, source.requests)
    }

    @Test
    fun `a switch during pattern loading drops old text`() = runTest {
        val source = Source()
        val frames = client(source)
        source.state = state(1, 2, 0)
        source.onRequest = { source.state = state(2, 2, 1) }
        assertFrame(2, 1, frames.read())
        assertEquals(2, source.requests)
    }

    @Test
    fun `a pattern switch within one generation drops old text`() = runTest {
        val source = Source().apply { state = state(1, 2, 0) }
        val frames = client(source)
        source.onRequest = { source.state = state(1, 3, 1) }
        assertEquals("1:3:1", frames.read()?.presentation?.get(1))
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
        assertTrue(frames.getTrack().exceptionOrNull() is IllegalStateException)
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

    private suspend fun VisualizerFeed.read() = getTrack().getOrThrow()

    private fun assertFrame(generation: Int, line: Int, frame: TrackView?) {
        assertEquals(listOf("$generation:2:0", "$generation:2:1"), frame?.presentation)
        assertEquals(line, frame?.position)
    }

    @Test
    fun `a full cache evicts the least recently used pattern`() = runTest {
        val source = Source().apply { text = "123456789\n".repeat(4800) }
        val frames = client(source)
        for (pattern in listOf(0, 1, 0, 2, 0, 2)) {
            source.state = state(1, pattern, 0)
            assertEquals(0, frames.read()?.position)
        }
        assertEquals(3, source.requests)
        source.state = state(1, 1, 0)
        assertEquals(0, frames.read()?.position)
        assertEquals(4, source.requests)
    }

    @Test
    fun `an oversized pattern is displayed without evicting cached rows`() = runTest {
        val source = Source().apply { state = state(1, 0, 0) }
        val client = client(source)
        val small = requireNotNull(client.read())
        source.text = "x\n".repeat(16_000)
        source.state = state(1, 1, 0)
        assertEquals("x", client.read()?.presentation?.first())
        source.state = state(1, 0, 0)
        assertSame(small.presentation, client.read()?.presentation)
        assertEquals(2, source.requests)
        source.state = state(1, 1, 0)
        assertEquals("x", client.read()?.presentation?.first())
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
