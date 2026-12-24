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
import kotlinx.coroutines.CoroutineStart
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
class DisplayVisualizerTest {
    @Test
    fun `a suspended clear does not deliver superseded Spectrum fallback`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val visualizer =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        val requests = MutableStateFlow(tracker(source))
        val resumeTracker = CompletableDeferred<Unit>()
        val resumeClear = CompletableDeferred<Unit>()
        val frames = mutableListOf<VisualFrame>()
        backgroundScope.launch {
            visualizer.frames(requests).collect { frame ->
                frames.add(frame)
                when {
                    frame is VisualFrame.Tracker -> resumeTracker.await()

                    frame == VisualFrame.Clear && frames.any { it is VisualFrame.Tracker } ->
                        resumeClear.await()
                }
            }
        }
        runCurrent()
        assertTrue(frames.last() is VisualFrame.Tracker)

        source.tracking = null
        advanceTimeBy(50)
        runCurrent()
        assertEquals(1, source.spectrumReads)
        resumeTracker.complete(Unit)
        runCurrent()
        assertEquals(VisualFrame.Clear, frames.last())

        source.tracking = POSITION
        advanceTimeBy(50)
        runCurrent()
        resumeClear.complete(Unit)
        runCurrent()
        assertTrue(frames.last() is VisualFrame.Tracker)
        assertFalse(frames.any { it is VisualFrame.Spectrum })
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

        val alias = request.copy(endpoint = VisualizerProxy.getClient(binder), mediaId = "next")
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
    fun `replacing the Spectrum endpoint resets continuity`() = runTest {
        val client = display()
        val request = tracker(Source()).copy(mode = VisualizerMode.SPECTRUM)
        client.select(request)
        runCurrent()
        val before = client.display.value as VisualFrame.Spectrum
        client.select(request.copy(endpoint = Source()))
        runCurrent()
        assertEquals(VisualFrame.Clear, client.previousFrame)
        val after = client.display.value as VisualFrame.Spectrum
        assertEquals(before.continuity + 1, after.continuity)
    }

    @Test
    fun `pending Tracker startup or item change does not trigger fallback`() = runTest {
        val source = Source()
        val io = StandardTestDispatcher(testScheduler)
        val client = display()
        repeat(2) { reads ->
            val release = CompletableDeferred<Unit>()
            val blocker = launch {
                VisualizerReads.withSource(source) { it.withTrackerLock(io) { release.await() } }
            }
            runCurrent()
            client.select(tracker(source).copy(mediaId = "item-$reads"))
            advanceTimeBy(250)
            runCurrent()
            assertEquals(reads, source.trackerReads)
            assertEquals(reads, source.spectrumReads)
            assertEquals(VisualFrame.Clear, client.display.value)

            release.complete(Unit)
            blocker.join()
            runCurrent()
            assertEquals(reads + 1, source.trackerReads)
            assertEquals(reads + 1, source.spectrumReads)
            assertTrue(client.display.value is VisualFrame.Spectrum)
        }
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

        source.tracking = POSITION
        advanceTimeBy(50)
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
    fun `switching from fallback to Spectrum keeps same-source Spectrum polling`() = runTest {
        val source = Source().apply { beforeSpectrum = { error("Read failed") } }
        val client = display()
        val request = tracker(source)
        client.select(request)
        runCurrent()
        val fallback = client.display.value
        assertTrue(fallback is VisualFrame.Spectrum)
        assertEquals(1, source.spectrumReads)

        advanceTimeBy(200)
        client.select(request.copy(mode = VisualizerMode.SPECTRUM))
        runCurrent()
        assertSame(fallback, client.display.value)
        assertEquals(1, source.spectrumReads)

        advanceTimeBy(299)
        runCurrent()
        assertEquals(1, source.spectrumReads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, source.spectrumReads)
    }

    @Test
    fun `Off clears both modes without polling and Tracker resumes on the new row`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source).copy(mediaId = "item")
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
    fun `changing the item or endpoint clears an active Tracker frame`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = display()
        val request = tracker(source).copy(mediaId = "old")
        repeat(2) { change ->
            client.select(request)
            runCurrent()
            assertTrue(client.display.value is VisualFrame.Tracker)

            if (change == 0) {
                client.select(request.copy(mediaId = "new"))
            } else {
                client.select(request.copy(endpoint = Source()))
            }
            runCurrent()
            assertEquals(VisualFrame.Clear, client.previousFrame)
        }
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
    fun `cancelled blocking read retains its endpoint until it returns`() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val provider = Source().apply {
            tracking = POSITION
            beforeState = {
                entered.countDown()
                check(release.await(10, SECONDS))
            }
        }
        val binder = VisualizerProxy.getServer(provider)
        val source = VisualizerProxy.getClient(binder)
        val sameEndpoint = VisualizerProxy.getClient(binder)
        lateinit var original: VisualizerReads
        val job = launch {
            VisualizerReads.withSource(source) {
                original = it
                it.withTrackerLock(Dispatchers.IO) { source.getTrackingState() }
            }
        }
        var replacementEntered = false
        val replacement = launch(start = CoroutineStart.LAZY) {
            VisualizerReads.withSource(sameEndpoint) { reader ->
                reader.withTrackerLock(StandardTestDispatcher(testScheduler)) {
                    replacementEntered = true
                }
            }
        }
        try {
            awaitIo { entered.count == 0L }
            job.cancel()
            runCurrent()
            assertFalse(job.isCompleted)
            repeat(2) {
                VisualizerReads.withSource(source) { assertSame(original, it) }
            }
            VisualizerReads.withSource(Source()) { assertNotSame(original, it) }
            replacement.start()
            runCurrent()
            assertFalse(replacementEntered)
        } finally {
            release.countDown()
        }
        job.join()
        replacement.join()
        assertTrue(replacementEntered)
        VisualizerReads.withSource(source) { assertNotSame(original, it) }
    }

    @Test
    fun `waiting for a change keeps the last valid Tracker view`() = runTest {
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
            awaitIo { client.display.value is VisualFrame.Spectrum }
            val retired = requireNotNull(backgroundScope.coroutineContext[Job]).children.single {
                it.isCancelled && !it.isCompleted
            }
            release.countDown()
            retired.join()
            runCurrent()
            assertTrue(client.display.value is VisualFrame.Spectrum)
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
            Harness(backgroundScope, DisplayVisualizer(backgroundScope, 1, io))

        fun tracker(source: Visualizer) = DisplayVisualizer.Request(
            source,
            VisualizerMode.TRACKER,
            mediaId = null,
        )
    }

    private class Harness(
        private val scope: CoroutineScope,
        private val visualizer: DisplayVisualizer,
    ) {
        private val requests =
            MutableStateFlow(DisplayVisualizer.Request(null, VisualizerMode.OFF, null))
        val display = MutableStateFlow<VisualFrame>(VisualFrame.Clear)
        val received = mutableListOf<VisualFrame>()
        var previousFrame: VisualFrame = VisualFrame.Clear
            private set
        private var collection: Job? = null

        fun select(request: DisplayVisualizer.Request) {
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
