package app.zxtune.ui.visualizer

import android.os.RemoteException
import app.zxtune.core.Player
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
    fun `silent fills poll normally and failed fills clear partial data`() = runTest {
        val source = Source()
        val client = DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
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
    fun `replacing the Spectrum endpoint resets continuity`() = runTest {
        val client = DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        val request = tracker(Source()).copy(mode = VisualizerMode.SPECTRUM)
        client.select(request)
        runCurrent()
        val before = client.display.value as VisualFrame.Spectrum
        client.select(request.copy(endpoint = Source()))
        assertEquals(VisualFrame.Clear, client.display.value)
        runCurrent()
        val after = client.display.value as VisualFrame.Spectrum
        assertEquals(before.continuity + 1, after.continuity)
    }

    @Test
    fun `fallback starts at the deadline and tracking can recover`() = runTest {
        val source = Source()
        val client =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        client.select(tracker(source))
        runCurrent()
        assertEquals(1, source.trackerReads)
        advanceTimeBy(199)
        assertEquals(4, source.trackerReads)
        assertEquals(0, source.spectrumReads)
        assertEquals(VisualFrame.Clear, client.display.value)
        advanceTimeBy(1)
        runCurrent()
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
    fun `a different uncached pattern clears Tracker before reading text`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client = DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        client.select(tracker(source))
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Tracker)

        source.tracking = POSITION.copy(position = POSITION.position.copy(pattern = 1))
        source.beforePattern = { assertEquals(VisualFrame.Clear, client.display.value) }
        advanceTimeBy(50)
        runCurrent()
        assertEquals(
            PatternKey(POSITION.generation, 1),
            (client.display.value as VisualFrame.Tracker).key
        )
        assertEquals(0, source.spectrumReads)
    }

    @Test
    fun `switching between Spectrum and Tracker fallback keeps same-source Spectrum polling`() =
        runTest {
            val source = Source().apply { beforeSpectrum = { error("Read failed") } }
            val client =
                DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
            val request = tracker(source)
            client.select(request)
            advanceTimeBy(200)
            runCurrent()
            val fallback = client.display.value
            assertTrue(fallback is VisualFrame.Spectrum)
            assertEquals(1, source.spectrumReads)

            advanceTimeBy(200)
            client.select(request.copy(mode = VisualizerMode.SPECTRUM))
            runCurrent()
            assertSame(fallback, client.display.value)
            client.select(request)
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
        val client =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        val request = tracker(source).copy(mediaId = "item")
        for (mode in listOf(VisualizerMode.SPECTRUM, VisualizerMode.TRACKER)) {
            client.select(request.copy(mode = mode))
            runCurrent()
            assertNotSame(VisualFrame.Clear, client.display.value)
            val reads = source.trackerReads to source.spectrumReads
            client.select(request.copy(mode = VisualizerMode.OFF))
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
        val client =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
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
            assertEquals(VisualFrame.Clear, client.display.value)
        }
    }

    @Test
    fun `publishes the latest confirmed row after jumps in either direction`() = runTest {
        val source = Source().apply { tracking = POSITION }
        val client =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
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
        val source = Source().apply {
            tracking = POSITION
            beforeState = {
                entered.countDown()
                check(release.await(10, SECONDS))
            }
        }
        lateinit var original: VisualizerReads
        val job = launch {
            VisualizerReads.withSource(source) {
                original = it
                it.withTracker { withContext(Dispatchers.IO) { TrackerFrames(source).inspect() } }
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
        } finally {
            release.countDown()
        }
        job.join()
        VisualizerReads.withSource(source) { assertNotSame(original, it) }
    }

    @Test
    fun `a later blocked state read still permits deadline fallback`() = runTest {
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
        val client = DisplayVisualizer(backgroundScope, 1)
        try {
            client.select(tracker(source))
            awaitIo { client.display.value is VisualFrame.Tracker }
            advanceTimeBy(50)
            awaitIo { entered.count == 0L }
            advanceTimeBy(149)
            assertTrue(client.display.value is VisualFrame.Tracker)
            advanceTimeBy(1)
            awaitIo { client.display.value is VisualFrame.Spectrum }
            client.stop()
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
        val client =
            DisplayVisualizer(backgroundScope, 1, StandardTestDispatcher(testScheduler))
        client.select(tracker(source))
        advanceTimeBy(200)
        runCurrent()
        assertTrue(client.display.value is VisualFrame.Spectrum)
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
        override fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int) =
            "00\n01\n02\n03".also { beforePattern() }
    }

    private companion object {
        val POSITION = TrackingState(PlaybackGeneration(1), Player.TrackPosition(0, 0, 0, 6, 0, 3))

        fun tracker(source: Visualizer) = DisplayVisualizer.Request(
            source,
            VisualizerMode.TRACKER,
            mediaId = null,
        )
    }
}
