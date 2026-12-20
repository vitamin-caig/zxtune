package app.zxtune.ui.visualizer

import android.os.RemoteException
import app.zxtune.core.Player
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import app.zxtune.rpc.VisualizerProxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class VisualizerPollerTest {
    @Test
    fun `Off discards a Spectrum sample completing at the same time`() = runTest {
        val source = Source()
        val client = display()
        val request = tracker(source).copy(mode = VisualizerMode.SPECTRUM)
        client.select(request)
        runCurrent()
        assertEquals(1, client.received.filterIsInstance<VisualFrame.Spectrum>().size)

        source.beforeSpectrum = { client.select(request.copy(mode = VisualizerMode.OFF)) }
        advanceTimeBy(33)
        runCurrent()
        assertEquals(2, source.spectrumReads)
        assertEquals(1, client.received.filterIsInstance<VisualFrame.Spectrum>().size)
        assertEquals(VisualFrame.Clear, client.display.value)
    }

    @Test
    fun `silent fills poll normally and failed fills clear partial data`() = runTest {
        val source = Source()
        val client = display()
        client.select(tracker(source).copy(mode = VisualizerMode.SPECTRUM))
        runCurrent()
        assertEquals(1, source.spectrumReads)
        source.beforeSpectrum = { levels ->
            levels[0] = 99
            error("Partial fill")
        }
        advanceTimeBy(33)
        runCurrent()
        assertEquals(2, source.spectrumReads)
        val levels = byteArrayOf(1)
        (client.display.value as VisualFrame.Spectrum).copyLevelsTo(levels)
        assertArrayEquals(byteArrayOf(0), levels)

        source.beforeSpectrum = { it[0] = 42 }
        advanceTimeBy(499)
        runCurrent()
        assertEquals(2, source.spectrumReads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, source.spectrumReads)
        (client.display.value as VisualFrame.Spectrum).copyLevelsTo(levels)
        assertArrayEquals(byteArrayOf(42), levels)
        advanceTimeBy(33)
        runCurrent()
        assertEquals(4, source.spectrumReads)
    }

    @Test
    fun `equal Binder endpoints reuse the Tracker cache until the display stops`() = runTest {
        var patternReads = 0
        val provider = Source().apply {
            tracking = POSITION
            beforePattern = { ++patternReads }
        }
        val binder = VisualizerProxy.getServer(provider)
        val display = display()
        val request = tracker(VisualizerProxy.getClient(binder))
        display.select(request)
        runCurrent()
        assertEquals(1, patternReads)

        val alias = request.copy(endpoint = VisualizerProxy.getClient(binder))
        display.select(alias)
        runCurrent()
        assertTrue(display.display.value is VisualFrame.Tracker)
        assertEquals(1, patternReads)

        display.stop()
        display.select(alias)
        runCurrent()
        assertTrue(display.display.value is VisualFrame.Tracker)
        assertEquals(2, patternReads)
    }

    @Test
    fun `replacing the Spectrum endpoint clears the display`() = runTest {
        val client = display()
        val request = tracker(Source()).copy(mode = VisualizerMode.SPECTRUM)
        client.select(request)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Spectrum)
        client.select(request.copy(endpoint = Source()))
        runCurrent()
        assertEquals(VisualFrame.Clear, client.previousFrame)
        assertTrue(client.display.value is VisualFrame.Spectrum)
    }

    @Test
    fun `new Spectrum endpoint clears old display even when Off was superseded`() = runTest {
        val initial = tracker(Source()).copy(mode = VisualizerMode.SPECTRUM)
        val requests = MutableStateFlow(initial)
        val resume = CompletableDeferred<Unit>()
        var rendered: VisualFrame = VisualFrame.Clear
        val replacement = Source().apply {
            beforeSpectrum = { assertEquals(VisualFrame.Clear, rendered) }
        }
        val next = initial.copy(endpoint = replacement)
        val poller = VisualizerPoller(1, StandardTestDispatcher(testScheduler))
        backgroundScope.launch {
            poller.frames(requests).collect {
                rendered = it
                if (it is VisualFrame.Spectrum) resume.await()
            }
        }
        runCurrent()
        assertTrue(rendered is VisualFrame.Spectrum)
        requests.value = next.copy(mode = VisualizerMode.OFF)
        runCurrent()
        requests.value = next
        runCurrent()
        assertEquals(0, replacement.spectrumReads)
        resume.complete(Unit)
        runCurrent()
        assertEquals(1, replacement.spectrumReads)
        assertTrue(rendered is VisualFrame.Spectrum)
    }

    @Test
    fun `new playback on the same endpoint clears rows until its generation matches`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source)
        client.select(request)
        runCurrent()
        val first = client.display.value as VisualFrame.Tracker

        val next = TrackingState.Generation(2)
        source.tracking = POSITION.copy(
            generation = next,
            position = POSITION.position.copy(line = 1),
        )
        advanceTimeBy(50)
        runCurrent()
        assertSame(first, client.display.value)

        source.tracking = POSITION
        client.select(request.copy(trackerGeneration = next))
        runCurrent()
        assertEquals(VisualFrame.Clear, client.display.value)
        assertEquals(0, source.spectrumReads)

        source.tracking = POSITION.copy(generation = next)
        advanceTimeBy(50)
        runCurrent()
        assertEquals(listOf(VisualFrame.Clear, first, VisualFrame.Clear, first), client.received)
    }

    @Test
    fun `a stopped replacement on the same endpoint clears Tracker without polling`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source)
        client.select(request)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)
        val reads = source.trackerReads

        client.select(request.copy(trackerGeneration = TrackingState.Generation(2), stopped = true))
        runCurrent()
        assertEquals(VisualFrame.Clear, client.display.value)
        assertEquals(reads, source.trackerReads)
        assertEquals(0, source.spectrumReads)
    }

    @Test
    fun `missing confirmation does not start fallback while playback changes`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source)
        source.beforePattern = { source.tracking = null }
        client.select(request)
        runCurrent()
        assertEquals(2, source.trackerReads)
        assertEquals(0, source.spectrumReads)
        assertEquals(VisualFrame.Clear, client.display.value)

        val next = TrackingState.Generation(2)
        source.beforePattern = {}
        source.tracking = POSITION.copy(generation = next)
        client.select(request.copy(trackerGeneration = next))
        runCurrent()
        assertEquals(0, source.spectrumReads)
        assertTrue(client.display.value is VisualFrame.Tracker)
    }

    @Test
    fun `missing confirmation defers fallback until the next first read`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        source.beforePattern = { source.tracking = null }
        client.select(tracker(source))
        runCurrent()
        assertEquals(0, source.spectrumReads)

        advanceTimeBy(50)
        runCurrent()
        assertEquals(1, source.spectrumReads)
        assertTrue(client.display.value is VisualFrame.Spectrum)
    }

    @Test
    fun `superseded Tracker sample does not trigger fallback`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        source.beforePattern = {
            source.tracking = POSITION.copy(position = POSITION.position.copy(pattern = 1))
        }
        client.select(tracker(source))
        runCurrent()
        assertEquals(0, source.spectrumReads)
        assertEquals(VisualFrame.Clear, client.display.value)
        advanceTimeBy(50)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)
    }

    @Test
    fun `confirmed absence starts immediate fallback and tracking can recover`() = runTest {
        val source = Source()
        val client = display()
        client.select(tracker(source))
        runCurrent()
        assertEquals(1, source.trackerReads)
        assertEquals(1, source.spectrumReads)
        assertTrue(client.display.value is VisualFrame.Spectrum)

        advanceTimeBy(65)
        runCurrent()
        assertEquals(2, source.trackerReads)
        assertEquals(2, source.spectrumReads)

        source.tracking = POSITION
        advanceTimeBy(35)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)
        client.stop()
        assertEquals(VisualFrame.Clear, client.display.value)
        val reads = source.trackerReads to source.spectrumReads
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(reads, source.trackerReads to source.spectrumReads)
    }

    @Test
    fun `an active Tracker survives read failure and falls back only on confirmed loss`() =
        runTest {
            val source = Source().apply { tracking = POSITION }
            val client = display()
            client.select(tracker(source))
            runCurrent()
            val previous = client.display.value as VisualFrame.Tracker

            source.beforeState = { throw RemoteException("Temporary read failure") }
            advanceTimeBy(250)
            runCurrent()
            assertSame(previous, client.display.value)
            assertEquals(0, source.spectrumReads)

            source.beforeState = {}
            source.tracking = null
            advanceTimeBy(300)
            runCurrent()
            assertEquals(VisualFrame.Clear, client.previousFrame)
            assertTrue(client.display.value is VisualFrame.Spectrum)
            assertEquals(1, source.spectrumReads)
        }

    @Test
    fun `entering Tracker stops direct Spectrum until absence is confirmed`() = runTest {
        val source = Source().apply { beforeState = { throw RemoteException("Read failed") } }
        val client = display()
        val request = tracker(source)
        client.select(request.copy(mode = VisualizerMode.SPECTRUM))
        runCurrent()
        assertEquals(1, source.spectrumReads)
        client.select(request)
        advanceTimeBy(250)
        assertEquals(VisualFrame.Clear, client.display.value)
        assertEquals(1, source.spectrumReads)

        client.select(request.copy(mode = VisualizerMode.SPECTRUM))
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Spectrum)
        assertEquals(2, source.spectrumReads)
    }

    @Test
    fun `a different uncached pattern replaces Tracker without clearing first`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        client.select(tracker(source))
        runCurrent()
        val previous = client.display.value as VisualFrame.Tracker

        source.tracking = POSITION.copy(position = POSITION.position.copy(pattern = 1, line = 1))
        source.beforePattern = { assertSame(previous, client.display.value) }
        advanceTimeBy(50)
        runCurrent()
        val current = client.display.value as VisualFrame.Tracker
        assertEquals(1, current.line)
        assertEquals("1:01", current.rows[current.line])
        assertEquals(0, source.spectrumReads)
    }

    @Test
    fun `switching from fallback to Spectrum keeps same-source drawing continuity`() = runTest {
        val source = Source().apply { beforeSpectrum = { error("Read failed") } }
        val client = display()
        val request = tracker(source)
        client.select(request)
        runCurrent()
        val fallback = client.display.value as VisualFrame.Spectrum
        assertEquals(1, source.spectrumReads)

        advanceTimeBy(200)
        client.select(request.copy(mode = VisualizerMode.SPECTRUM))
        runCurrent()
        assertSame(fallback, client.previousFrame)
        assertTrue(client.display.value is VisualFrame.Spectrum)
        assertEquals(2, source.spectrumReads)

        advanceTimeBy(499)
        runCurrent()
        assertEquals(2, source.spectrumReads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, source.spectrumReads)
    }

    @Test
    fun `playback stop keeps the visible overlay without polling and Off still clears it`() =
        runTest {
            for ((mode, hasTracker) in listOf(
                VisualizerMode.SPECTRUM to false,
                VisualizerMode.TRACKER to true,
                VisualizerMode.TRACKER to false,
            )) {
                val source = Source().apply { tracking = POSITION.takeIf { hasTracker } }
                val client = display()
                val request = tracker(source).copy(mode = mode)
                client.select(request)
                runCurrent()
                val displayed = client.display.value
                assertTrue(
                    if (hasTracker) {
                        displayed is VisualFrame.Tracker
                    } else {
                        displayed is VisualFrame.Spectrum
                    },
                )

                client.select(request.copy(stopped = true))
                runCurrent()
                val reads = source.trackerReads to source.spectrumReads
                advanceTimeBy(1_000)
                runCurrent()
                assertEquals(reads, source.trackerReads to source.spectrumReads)
                assertSame(displayed, client.display.value)

                client.select(request)
                runCurrent()
                assertSame(displayed, client.previousFrame)
                client.select(request.copy(mode = VisualizerMode.OFF, stopped = true))
                runCurrent()
                assertEquals(VisualFrame.Clear, client.display.value)
                client.stop()
            }
        }

    @Test
    fun `quick stop and resume keeps Tracker visible while a read retires`() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = Source().apply {
            tracking = POSITION
            beforeState = {
                if (trackerReads == 3) {
                    entered.countDown()
                    check(release.await(10, SECONDS))
                }
            }
        }
        val client = display(Dispatchers.IO)
        val request = tracker(source)
        try {
            client.select(request)
            awaitIo { client.display.value is VisualFrame.Tracker }
            val first = client.display.value
            val framesBeforeStop = client.received.size
            advanceTimeBy(50)
            awaitIo { entered.count == 0L }
            client.select(request.copy(stopped = true))
            runCurrent()
            client.select(request)
            runCurrent()
            assertSame(first, client.display.value)
            release.countDown()
            awaitIo { client.received.size > framesBeforeStop }
            assertEquals(listOf(first), client.received.drop(framesBeforeStop))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `stop and resume preserves pending handoff from fallback to Spectrum`() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = Source().apply {
            beforeState = {
                if (trackerReads == 2) {
                    entered.countDown()
                    check(release.await(10, SECONDS))
                }
            }
        }
        val client = display(Dispatchers.IO)
        try {
            client.select(tracker(source))
            awaitIo { client.display.value is VisualFrame.Spectrum }
            advanceTimeBy(50)
            awaitIo { entered.count == 0L }
            val framesBeforeHandoff = client.received.size
            val direct = tracker(source).copy(mode = VisualizerMode.SPECTRUM)
            for (request in listOf(direct, direct.copy(stopped = true), direct)) {
                client.select(request)
                runCurrent()
            }
            release.countDown()
            awaitIo { client.received.size > framesBeforeHandoff }
            assertTrue(client.received.drop(framesBeforeHandoff).all { it is VisualFrame.Spectrum })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `Off clears both modes without polling and Tracker resumes on the new row`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source)
        for (mode in listOf(VisualizerMode.SPECTRUM, VisualizerMode.TRACKER)) {
            client.select(request.copy(mode = mode))
            runCurrent()
            assertNotSame(VisualFrame.Clear, client.display.value)
            val reads = source.trackerReads to source.spectrumReads
            client.select(request.copy(mode = VisualizerMode.OFF))
            runCurrent()
            assertEquals(VisualFrame.Clear, client.display.value)
            advanceTimeBy(1_000)
            assertEquals(reads, source.trackerReads to source.spectrumReads)
        }

        source.tracking = POSITION.copy(position = POSITION.position.copy(line = 1))
        client.select(request)
        runCurrent()
        assertEquals(1, (client.display.value as VisualFrame.Tracker).line)
    }

    @Test
    fun `changing the endpoint clears an active Tracker frame`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source)
        client.select(request)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)

        client.select(request.copy(endpoint = Source()))
        runCurrent()
        assertEquals(VisualFrame.Clear, client.previousFrame)
    }

    @Test
    fun `publishes the latest confirmed row after jumps in either direction`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        client.select(tracker(source))
        runCurrent()
        val first = client.display.value as VisualFrame.Tracker

        source.tracking = POSITION.copy(position = POSITION.position.copy(line = 3))
        advanceTimeBy(50)
        runCurrent()
        assertEquals(3, (client.display.value as VisualFrame.Tracker).line)
        source.tracking = POSITION.copy(position = POSITION.position.copy(line = 1))
        advanceTimeBy(50)
        runCurrent()

        val latest = client.display.value as VisualFrame.Tracker
        assertEquals(1, latest.line)
        assertEquals(first.rows, latest.rows)
    }

    @Test
    fun `new collection can read the same endpoint while a cancelled read retires`() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = Source().apply {
            tracking = POSITION
            beforeState = {
                if (entered.count != 0L) {
                    entered.countDown()
                    check(release.await(10, SECONDS))
                }
            }
        }
        val old = display(Dispatchers.IO)
        val replacement = display(Dispatchers.IO)
        try {
            old.select(tracker(source))
            awaitIo { entered.count == 0L }
            old.stop()
            replacement.select(tracker(source))
            awaitIo { replacement.display.value is VisualFrame.Tracker }
            assertEquals(VisualFrame.Clear, old.display.value)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a blocked Tracker read delays Off but cannot start superseded Spectrum`() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = Source().apply {
            tracking = POSITION
            beforeState = {
                if (trackerReads == 3) {
                    entered.countDown()
                    check(release.await(10, SECONDS))
                    tracking = POSITION.copy(position = POSITION.position.copy(line = 1))
                }
            }
        }
        val client = display(Dispatchers.IO)
        try {
            client.select(tracker(source))
            awaitIo { client.display.value is VisualFrame.Tracker }
            advanceTimeBy(50)
            awaitIo { entered.count == 0L }
            advanceTimeBy(500)
            assertTrue(client.display.value is VisualFrame.Tracker)
            assertEquals(0, source.spectrumReads)
            val replacement = Source()
            client.select(tracker(replacement).copy(mode = VisualizerMode.SPECTRUM))
            runCurrent()
            assertTrue(client.display.value is VisualFrame.Tracker)
            client.select(tracker(replacement).copy(mode = VisualizerMode.OFF))
            runCurrent()
            release.countDown()
            awaitIo { client.display.value == VisualFrame.Clear }
            assertEquals(0, replacement.spectrumReads)
            assertFalse(client.received.filterIsInstance<VisualFrame.Tracker>().any {
                it.line == 1
            })
            assertEquals(3, source.trackerReads)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `Tracker recovers from a tracking state failure without restarting`() =
        checkTrackerRecovery { beforeState = it }

    @Test
    fun `Tracker recovers from a pattern text failure without restarting`() =
        checkTrackerRecovery { beforePattern = it }

    private fun checkTrackerRecovery(failRead: Source.(() -> Unit) -> Unit) = runTest {
        val source = Source().apply { tracking = POSITION }
        var failed = false
        source.failRead {
            if (!failed) {
                failed = true
                throw RemoteException("Temporary read failure")
            }
        }
        val client = display()
        client.select(tracker(source))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(VisualFrame.Clear, client.display.value)
        assertEquals(0, source.spectrumReads)
        advanceTimeBy(300)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)
    }

    private fun TestScope.awaitIo(condition: () -> Boolean) {
        val deadline = System.nanoTime() + SECONDS.toNanos(4)
        while (!condition() && System.nanoTime() < deadline) {
            runCurrent()
            Thread.sleep(1)
        }
        assertTrue(condition())
    }

    private class Source : Visualizer {
        var trackerReads = 0
        var spectrumReads = 0
        var beforeSpectrum: (ByteArray) -> Unit = {}
        var tracking: TrackingState? = null
        var beforeState = {}
        var beforePattern = {}

        override fun getSpectrum(levels: ByteArray) {
            ++spectrumReads
            levels.fill(0)
            beforeSpectrum(levels)
        }
        override fun getTrackingState(): TrackingState? {
            ++trackerReads
            beforeState()
            return tracking
        }
        override fun getPatternPresentation(generation: TrackingState.Generation, pattern: Int) =
            "$pattern:00\n$pattern:01\n$pattern:02\n$pattern:03".also { beforePattern() }
    }

    private companion object {
        val POSITION =
            TrackingState(TrackingState.Generation(1), Player.TrackPosition(0, 0, 0, 6, 0, 3))

        fun TestScope.display(io: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
            Harness(backgroundScope, VisualizerPoller(1, io))

        fun tracker(source: Visualizer) = VisualizerPoller.Request(
            source,
            VisualizerMode.TRACKER,
            trackerGeneration = POSITION.generation,
        )
    }

    private class Harness(
        private val scope: CoroutineScope,
        private val visualizer: VisualizerPoller,
    ) {
        private val requests =
            MutableStateFlow(VisualizerPoller.Request(null, VisualizerMode.OFF, null))
        val display = MutableStateFlow<VisualFrame>(VisualFrame.Clear)
        val received = mutableListOf<VisualFrame>()
        var previousFrame: VisualFrame = VisualFrame.Clear
            private set
        private var collection: Job? = null

        fun select(request: VisualizerPoller.Request) {
            requests.value = request
            if (collection == null) {
                collection = scope.launch {
                    visualizer.frames(requests).collect {
                        received.add(it)
                        previousFrame = display.value
                        display.value = it
                    }
                }
            }
        }

        fun stop() {
            collection?.cancel()
            collection = null
            display.value = VisualFrame.Clear
        }
    }
}
