package app.zxtune.playback.service

import android.net.Uri
import android.os.Bundle
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.Player
import app.zxtune.core.PropertiesAccessor
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.PlaybackSnapshot
import app.zxtune.playback.Track
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.preferences.DataStore
import app.zxtune.sound.CHANNELS_COUNT
import app.zxtune.sound.FrameIndex
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.PcmTarget
import app.zxtune.sound.SamplesCount
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ServiceLocalTest {
    private val loader = TestItemLoader()

    @Test
    fun `publishes the selected item and stops after the natural end`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target)
        val states = listenStates(service)

        service.setNowPlaying(item.id)
        advanceUntilIdle()

        assertEquals(item.id, service.nowPlaying?.id)
        assertEquals(
            listOf(
                PlaybackControl.State.STOPPED,
                PlaybackControl.State.PLAYING,
                PlaybackControl.State.STOPPED
            ),
            states.filterIndexed { i, state -> i == 0 || state.first != states[i - 1].first }
                .map { it.first }
        )
        assertEquals(1, target.started)

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `stop during drain holds focus until output settles and play resumes at the head`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val item = TestItem(1, chunks = 2)
            val target = FakeTarget().apply { heard = 1 }
            val service = createService(dispatcher, sourcesFor(item), target)
            val states = listenStates(service)
            service.setNowPlaying(item.id)
            runCurrent()
            assertEquals(PlaybackControl.State.PLAYING, states.last().first)
            service.playbackControl.play()
            runCurrent()
            assertEquals(1, target.started)

            service.playbackControl.stop()
            service.playbackControl.play()
            advanceTimeBy(10)
            runCurrent()

            target.heard = null
            assertEquals(2, target.started)
            assertEquals(listOf(TimeStamp.fromMilliseconds(1)), item.seeks)

            service.release()
            advanceUntilIdle()
        }

    @Test
    fun `current parameters are playbackId bound`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val service = createService(dispatcher, sourcesFor(item), FakeTarget())
        service.setNowPlaying(item.id)
        advanceUntilIdle()
        val current = service.snapshots.value
        val query = Bundle().apply {
            putLong(ModuleAttributes.SIZE, 0)
        }

        val read = service.getCurrentParameters(current.playbackId, query)!!
        assertSame(query, read)
        assertEquals(
            current.playbackId.value.toLong(),
            read.getLong(PlaybackParameters.KEY_PLAYBACK_ID)
        )
        assertTrue(service.setCurrentParameters(current.playbackId, Bundle()))
        assertTrue(
            service.getCurrentParameters(
                Playback.Id(current.playbackId.value + 1),
                Bundle()
            ) == null
        )
        assertFalse(service.setCurrentParameters(Playback.Id(current.playbackId.value + 1), read))

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `renderer probe failure reports one error without selecting the item`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1, failure = IOException("renderer rejected"))
        val service = createService(dispatcher, sourcesFor(item), FakeTarget())
        val errors = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            service.errors.collect { errors += it }
        }

        service.setNowPlaying(item.id)
        advanceUntilIdle()

        assertEquals(listOf("renderer rejected"), errors)
        assertNull(service.nowPlaying)

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `restore selects the last item without starting output`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(7, chunks = 1)
        val target = FakeTarget()
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doReturn item.id.toString()
            on { getLong("last_played_position", 0L) } doReturn 1_500L
        }
        val service = createService(dispatcher, sourcesFor(item), target, prefs)

        service.restoreSession()
        advanceUntilIdle()

        assertEquals(item.id, service.nowPlaying?.id)
        assertEquals(TimeStamp.fromMilliseconds(1_500), service.seekControl.position)
        assertTrue(service.snapshots.value.item != null)
        assertEquals(0, target.started)

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `play after a stopped end starts a fresh run`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target)
        service.setNowPlaying(item.id)
        advanceUntilIdle()
        assertEquals(1, target.started)

        service.playbackControl.play()
        advanceUntilIdle()

        assertEquals(2, target.started)
        assertEquals(listOf(TimeStamp.EMPTY), item.seeks)

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `mode toggles are applied in order without waiting for publication`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val service = createService(dispatcher, sourcesFor(TestItem(1, chunks = 1)), FakeTarget())
        try {
            runCurrent()
            service.toggleTrackLoop()
            service.toggleShuffle()
            service.toggleTrackLoop()
            service.toggleShuffle()
            runCurrent()
            assertEquals(PlaybackControl.TrackMode.REGULAR, service.playbackControl.trackMode)
            assertEquals(PlaybackControl.SequenceMode.ORDERED, service.playbackControl.sequenceMode)

            service.toggleTrackLoop()
            service.toggleShuffle()
            runCurrent()
            assertEquals(PlaybackControl.TrackMode.LOOPED, service.playbackControl.trackMode)
            assertEquals(PlaybackControl.SequenceMode.SHUFFLE, service.playbackControl.sequenceMode)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `sequence mode change after natural end still replays from zero`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target)
        service.setNowPlaying(item.id)
        advanceUntilIdle()

        service.playbackControl.sequenceMode = PlaybackControl.SequenceMode.SHUFFLE
        service.playbackControl.play()
        advanceUntilIdle()

        assertEquals(listOf(TimeStamp.EMPTY), item.seeks)
        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `internal seek resumes without a stopped callback`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 2)
        val target = FakeTarget().apply { heard = 0 }
        val service = createService(dispatcher, sourcesFor(item), target)
        val states = listenStates(service)
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            assertEquals(PlaybackControl.State.PLAYING, states.last().first)
            states.clear()

            val landing = TimeStamp.fromMilliseconds(42)
            service.seekControl.position = landing
            advanceTimeBy(10)
            runCurrent()

            assertEquals(2, target.started)
            assertTrue(states.contains(PlaybackControl.State.PLAYING to landing))
            assertTrue(states.none { it.first == PlaybackControl.State.STOPPED })
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `spectrum retries first and post seek gaps and follows the active output head`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 6)
        val target = FakeTarget().apply {
            heard = 0
            holdWrites = true
        }
        val service = createService(dispatcher, sourcesFor(item), target)
        val levels = byteArrayOf(99)
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            assertTrue(item.spectrumRequests.isEmpty())
            service.visualizer.getSpectrum(ByteArray(0))
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(0), levels)
            assertTrue(item.spectrumRequests.isEmpty()) // A Binder read cannot run the FFT.
            target.holdWrites = false
            advanceTimeBy(10)
            runCurrent()
            assertEquals(List(4) { 1 }, item.spectrumRequests)
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(0), levels)
            target.heard = 3
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(10), levels)

            target.holdWrites = true
            service.seekControl.position = ms(42)
            advanceTimeBy(10)
            runCurrent()
            assertEquals(2, target.started)
            val wide = ByteArray(97) { 99 }
            service.visualizer.getSpectrum(wide)
            assertArrayEquals(ByteArray(97), wide)
            assertEquals(4, item.spectrumRequests.size)
            target.holdWrites = false
            advanceTimeBy(10)
            runCurrent()
            assertEquals(List(4) { 96 }, item.spectrumRequests.drop(4))
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(52), levels)
            wide.fill(99)
            service.visualizer.getSpectrum(wide)
            assertArrayEquals(ByteArray(97) { if (it < 96) 52 else 0 }, wide)

            service.playbackControl.stop()
            runCurrent()
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(0), levels)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `lease expires at 150ms and a nonempty request renews it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 10)
        val target = FakeTarget().apply {
            holdWrites = true
            onWrite = { holdWrites = true }
        }
        var now = 0L
        val service = createService(dispatcher, sourcesFor(item), target, monotonicMillis = { now })
        fun writeOne() {
            target.holdWrites = false
            advanceTimeBy(10)
            runCurrent()
        }
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            service.visualizer.getSpectrum(ByteArray(1))
            now = 149
            writeOne()
            assertEquals(listOf(1), item.spectrumRequests)
            now = 150
            service.visualizer.getSpectrum(ByteArray(0))
            writeOne()
            assertEquals(listOf(1), item.spectrumRequests)

            service.visualizer.getSpectrum(ByteArray(2))
            writeOne()
            assertEquals(listOf(1, 2), item.spectrumRequests)
            now = 301
            service.visualizer.getSpectrum(ByteArray(3))
            writeOne()
            assertEquals(listOf(1, 2, 3), item.spectrumRequests)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `spectrum demand follows automatic advance but outgoing data follows the head`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 3)
        val next = TestItem(2, chunks = 3)
        val sources = sourcesFor(first) { boundary, forward ->
            traversalOf(loader.ref(next).takeIf { forward && boundary.id == first.id })
        }
        val target = FakeTarget().apply {
            holdWrites = true
            heard = 0
        }
        val service = createService(dispatcher, sources, target)
        val levels = ByteArray(1)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(0), levels)
            target.holdWrites = false
            advanceTimeBy(10)
            runCurrent()
            assertEquals(next.id, service.nowPlaying?.id)
            assertEquals(1, target.started)
            assertEquals(listOf(1), first.spectrumRequests)
            assertEquals(listOf(1, 1, 1), next.spectrumRequests)
            target.heard = 3
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(10), levels)
            target.heard = 4
            service.visualizer.getSpectrum(levels)
            assertArrayEquals(byteArrayOf(20), levels)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `rapid seek holds the latest request then rebases from the actual landing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 4).apply { landAt = { ms(it.toMilliseconds() - 5) } }
        val target = FakeTarget().apply { heard = 1 }
        val prefs = mock<DataStore>()
        val service = createService(dispatcher, sourcesFor(item), target, prefs)
        val snapshots = mutableListOf<PlaybackSnapshot>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            service.snapshots.collect { snapshots += it }
        }
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            val before = snapshots.last()
            assertTrue(before.advances)
            service.seekControl.position = ms(20)
            service.seekControl.position = ms(40)
            runCurrent()
            assertEquals(before.copy(position = ms(40), advances = false), snapshots.last())
            assertTrue(item.seeks.isEmpty())

            target.holdWrites = true
            advanceTimeBy(10)
            runCurrent()
            val landed = snapshots.last()
            assertTrue(landed.timeline != before.timeline)
            assertEquals(ms(35), landed.position)
            assertFalse(landed.advances)
            assertEquals(listOf(ms(40)), item.seeks)

            target.holdWrites = false
            advanceTimeBy(10)
            runCurrent()
            val rebased = snapshots.last()
            assertEquals(landed.copy(position = ms(36), advances = true), rebased)
            target.heard = 2
            val emissionCount = snapshots.size
            advanceTimeBy(30)
            runCurrent()
            assertEquals(emissionCount, snapshots.size)

            val saves = argumentCaptor<Bundle>()
            verify(prefs, atLeastOnce()).putBatch(saves.capture())
            assertTrue(saves.allValues.none {
                it.getLong("last_played_position") in listOf(20L, 40L)
            })
            assertEquals(item.id.toString(), saves.lastValue.getString("last_played_path"))
            assertEquals(36L, saves.lastValue.getLong("last_played_position"))
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `same URI automatic advance holds the new occurrence until its PCM reaches the head`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val first = TestItem(1, chunks = 4)
            val second = TestItem(1, chunks = 4, duration = ms(100))
            val firstRef = loader.ref(first)
            val secondRef = loader.ref(second)
            val sources: (Uri) -> QueueSource = {
                TestSource(initial = { traversalOf(firstRef) }) { boundary, forward ->
                    traversalOf(secondRef.takeIf { forward && boundary === firstRef })
                }
            }
            val target = FakeTarget().apply { heard = 1 }
            val service = createService(dispatcher, sources, target)
            val snapshots = mutableListOf<PlaybackSnapshot>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                service.snapshots.collect { snapshots += it }
            }
            try {
                service.setNowPlaying(first.id)
                runCurrent()
                val held = service.snapshots.value
                assertEquals(first.id, held.item?.id)
                assertEquals(second.track.duration, held.item?.track?.duration)
                assertTrue(snapshots.any {
                    it.item?.id == first.id &&
                        it.playbackId != held.playbackId
                })
                assertEquals(TimeStamp.EMPTY, held.position)
                assertEquals(PlaybackControl.State.PLAYING, held.state)
                assertFalse(held.advances)

                target.heard = 5
                advanceTimeBy(10)
                runCurrent()
                assertEquals(held.copy(position = ms(1), advances = true), service.snapshots.value)
                assertEquals(1, target.started)
            } finally {
                service.release()
                advanceUntilIdle()
            }
        }

    @Test
    fun `automatic advance rebases while waiting for another track`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 4)
        val second = TestItem(2, chunks = 4)
        val waiting = CompletableDeferred<Unit>()
        val sources = sourcesFor(first) { boundary, _ ->
            if (boundary.id == first.id) {
                traversalOf(loader.ref(second))
            } else {
                Traversal {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        val target = FakeTarget().apply { heard = 1 }
        val service = createService(dispatcher, sources, target)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            assertTrue(waiting.isCompleted)
            val held = service.snapshots.value
            assertEquals(second.id, held.item?.id)
            assertEquals(TimeStamp.EMPTY, held.position)
            assertFalse(held.advances)

            target.heard = 5
            advanceTimeBy(30)
            runCurrent()
            assertEquals(held.copy(position = ms(1), advances = true), service.snapshots.value)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `stop drops a requested seek before the renderer applies it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 4)
        val target = FakeTarget().apply { heard = 1 }
        val service = createService(dispatcher, sourcesFor(item), target)
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            service.seekControl.position = ms(40)
            runCurrent()
            assertEquals(ms(40), service.seekControl.position)

            service.playbackControl.stop()
            advanceTimeBy(10)
            runCurrent()
            assertEquals(ms(1), service.seekControl.position)
            assertFalse(service.snapshots.value.advances)
            assertTrue(item.seeks.isEmpty())
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `stop rejects a matching observation already queued for the owner`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 4)
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sourcesFor(item), target)
        val advancing = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            service.snapshots.collect { advancing += it.advances }
        }
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            target.holdWrites = false
            target.heard = 1
            target.onHead = {
                target.onHead = {}
                service.playbackControl.stop()
            }
            advanceTimeBy(10)
            advanceUntilIdle()
            assertEquals(PlaybackControl.State.STOPPED, service.snapshots.value.state)
            assertEquals(ms(1), service.seekControl.position)
            assertTrue(advancing.none { it })
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `stopped seek publishes a new timeline at the same position without starting output`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val item = TestItem(1, chunks = 4).apply { landAt = { TimeStamp.EMPTY } }
            val prefs = mock<DataStore> {
                on { getString("last_played_path", null) } doReturn item.id.toString()
            }
            val target = FakeTarget()
            val service = createService(dispatcher, sourcesFor(item), target, prefs)
            try {
                service.restoreSession()
                runCurrent()
                val before = service.snapshots.value
                service.seekControl.position = ms(60)
                runCurrent()

                val after = service.snapshots.value
                assertTrue(before != after)
                assertEquals(before.copy(timeline = after.timeline), after)
                assertEquals(listOf(ms(60)), item.seeks)
                assertEquals(0, target.started)
            } finally {
                service.release()
                advanceUntilIdle()
            }
        }

    @Test
    fun `a failed selection after natural drain does not replay the old item`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 2)
        val target = FakeTarget().apply { heard = 0 }
        val waiting = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<Unit>()
        val sources: (Uri) -> QueueSource = { uri ->
            TestSource(initial = {
                if (uri == item.id) {
                    traversalOf(loader.ref(item))
                } else {
                    Traversal {
                        waiting.complete(Unit)
                        pending.await()
                        QueueResult.Failed(IOException("load failed"))
                    }
                }
            })
        }
        val service = createService(dispatcher, sources, target)
        try {
            service.setNowPlaying(item.id)
            runCurrent()
            service.setNowPlaying(Uri.parse("test://missing"))
            runCurrent()
            assertTrue(waiting.isCompleted)
            target.heard = null
            advanceTimeBy(10)
            runCurrent()
            pending.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, target.started)
            assertEquals(item.id, service.nowPlaying?.id)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `selection during drain keeps playing until the replacement starts`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 8)
        val second = TestItem(2, chunks = 1)
        val target = FakeTarget().apply { heard = 0 }
        val service = createService(dispatcher, sourcesFor(first, second), target)
        val states = listenStates(service)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            assertEquals(first.id, service.nowPlaying?.id)
            states.clear()

            service.setNowPlaying(second.id)
            advanceTimeBy(10)
            runCurrent()

            assertEquals(second.id, service.nowPlaying?.id)
            assertTrue(states.none { it.first == PlaybackControl.State.STOPPED })
            assertEquals(2, target.started)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `shuffle leaves a pending playlist move alone and applies to the next move`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 1)
        val second = TestItem(2, chunks = 8)
        var mode: String? = null
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doReturn first.id.toString()
            on { getString("playlist.navigation_mode", null) } doAnswer { mode }
            on { putString(any(), any()) } doAnswer { mode = it.getArgument(1) }
        }
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val sources = sourcesFor(first) { _, forward ->
            if (forward) {
                assertEquals(null, mode)
                val candidates = traversalOf(loader.ref(second))
                Traversal {
                    waiting.complete(Unit)
                    resume.await()
                    candidates.next()
                }
            } else {
                assertEquals("SHUFFLE", mode)
                traversalOf(loader.ref(first))
            }
        }
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sources, target, prefs)
        try {
            service.restoreSession()
            runCurrent()
            service.playbackControl.next()
            runCurrent()
            assertTrue(waiting.isCompleted)

            service.playbackControl.sequenceMode = PlaybackControl.SequenceMode.SHUFFLE
            runCurrent()
            assertEquals(first.id, service.nowPlaying?.id)

            resume.complete(Unit)
            advanceTimeBy(10)
            runCurrent()
            assertEquals(second.id, service.nowPlaying?.id)
            service.playbackControl.prev()
            advanceTimeBy(10)
            runCurrent()
            assertEquals(first.id, service.nowPlaying?.id)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `shuffle leaves automatic advance alone without restarting output`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 1)
        val second = TestItem(2, chunks = 1)
        var mode: String? = null
        val prefs = mock<DataStore> {
            on { putString(any(), any()) } doAnswer { mode = it.getArgument(1) }
        }
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val sources = sourcesFor(first) { _, forward ->
            if (forward && mode == null) {
                val candidates = traversalOf(loader.ref(second))
                Traversal {
                    waiting.complete(Unit)
                    resume.await()
                    candidates.next()
                }
            } else {
                traversalOf()
            }
        }
        val target = FakeTarget()
        val service = createService(dispatcher, sources, target, prefs)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            assertTrue(waiting.isCompleted)
            assertEquals(first.id, service.nowPlaying?.id)

            service.playbackControl.sequenceMode = PlaybackControl.SequenceMode.SHUFFLE
            runCurrent()
            assertEquals(first.id, service.nowPlaying?.id)
            resume.complete(Unit)
            advanceUntilIdle()

            assertEquals(second.id, service.nowPlaying?.id)
            assertEquals(1, target.started)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `a superseded late handoff does not replay a naturally ended item`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 1)
        val second = TestItem(2, chunks = 1)
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(first, second), target)
        target.onStop = {
            target.onStop = {}
            service.setNowPlaying(second.id)
            runCurrent()
            service.setNowPlaying(Uri.parse("test://missing"))
            runCurrent()
        }
        try {
            service.setNowPlaying(first.id)
            advanceUntilIdle()

            assertEquals(first.id, service.nowPlaying?.id)
            assertEquals(1, target.started)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `shutdown saves a stopped seek instead of the earlier run position`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val prefs = mock<DataStore>()
        val service = createService(dispatcher, sourcesFor(item), FakeTarget(), prefs)
        service.setNowPlaying(item.id)
        advanceUntilIdle()
        service.seekControl.position = TimeStamp.fromMilliseconds(80)
        runCurrent()
        service.release()
        advanceUntilIdle()

        val saves = argumentCaptor<android.os.Bundle>()
        verify(prefs, atLeastOnce()).putBatch(saves.capture())
        assertEquals(item.id.toString(), saves.lastValue.getString("last_played_path"))
        assertEquals(80L, saves.lastValue.getLong("last_played_position"))
    }

    @Test
    fun `stop cancels a pending failed selection without restarting the old one`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 2)
        val target = FakeTarget().apply { heard = 0 }
        val failure = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val sources: (Uri) -> QueueSource = { uri ->
            TestSource(initial = {
                if (uri == item.id) {
                    traversalOf(loader.ref(item))
                } else {
                    Traversal {
                        waiting.complete(Unit)
                        try {
                            failure.await()
                            QueueResult.Failed(IOException("load failed"))
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }
                }
            })
        }
        val service = createService(dispatcher, sources, target)
        service.setNowPlaying(item.id)
        runCurrent()
        service.setNowPlaying(Uri.parse("test://pending"))
        runCurrent()
        assertTrue(waiting.isCompleted)
        service.playbackControl.stop()
        runCurrent()
        assertTrue(cancelled.isCompleted)
        failure.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, target.started)
        assertEquals(item.id, service.nowPlaying?.id)
        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `previous waits for a pending next reference before navigating back past it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val previous = TestItem(0, chunks = 1)
        val next = TestItem(2, chunks = 1)
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val anchors = mutableListOf<Uri>()
        val captures = mutableListOf<Uri>()
        val advances = mutableListOf<Pair<Uri, Boolean>>()
        val order = Order { boundary, forward ->
            when {
                !forward -> {
                    anchors += boundary.id
                    traversalOf(loader.ref(if (boundary.id == next.id) item else previous))
                }

                boundary.id == item.id -> {
                    val candidates = traversalOf(loader.ref(next))
                    Traversal {
                        waiting.complete(Unit)
                        resume.await()
                        candidates.next()
                    }
                }

                else -> traversalOf()
            }
        }
        val sources = { _: Uri ->
            object : QueueSource by TestSource(initial = { traversalOf(loader.ref(item)) }) {
                override suspend fun captureOrder(anchor: ItemRef): Order {
                    captures += anchor.id
                    return if (captures.size == 1) {
                        order
                    } else {
                        Order { boundary, forward ->
                            advances += boundary.id to forward
                            traversalOf()
                        }
                    }
                }
            }
        }
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doReturn
                item.id.toString()
        }
        val target = FakeTarget()
        val service = createService(dispatcher, sources, target, prefs)
        try {
            service.restoreSession()
            runCurrent()
            service.playbackControl.next()
            runCurrent()
            assertTrue(waiting.isCompleted)
            service.playbackControl.prev()
            service.playbackControl.prev()
            runCurrent()
            assertTrue(anchors.isEmpty())
            assertEquals(item.id, service.nowPlaying?.id)
            resume.complete(Unit)
            runCurrent()

            assertEquals(listOf(next.id, item.id), anchors)
            assertEquals(previous.id, service.nowPlaying?.id)
            // Only EOF on the newly accepted track may capture a fresh order.
            assertEquals(listOf(item.id, previous.id), captures)
            assertEquals(listOf(previous.id to true), advances)
            assertEquals(1, target.started)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `an old track seek does not supersede a pending selection`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 1)
        val second = TestItem(2, chunks = 1)
        val waiting = CompletableDeferred<Unit>()
        val loading = CompletableDeferred<Unit>()
        val sources: (Uri) -> QueueSource = { uri ->
            TestSource(initial = {
                val candidates = traversalOf(loader.ref(if (uri == first.id) first else second))
                Traversal {
                    if (uri == second.id) {
                        waiting.complete(Unit)
                        loading.await()
                    }
                    candidates.next()
                }
            })
        }
        val service = createService(dispatcher, sources, FakeTarget())
        service.setNowPlaying(first.id)
        advanceUntilIdle()
        service.setNowPlaying(second.id)
        runCurrent()
        assertTrue(waiting.isCompleted)
        service.seekControl.position = TimeStamp.fromMilliseconds(9)
        runCurrent()
        loading.complete(Unit)
        advanceUntilIdle()

        assertEquals(second.id, service.nowPlaying?.id)
        assertTrue(first.seeks.isEmpty())
        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `tracker pattern is scoped to the installed playback generation`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 8).apply { patternText = "first" }
        val second = TestItem(2, chunks = 8).apply { patternText = "second" }
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sourcesFor(first, second), target)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            val state = checkNotNull(service.visualizer.getTrackingState())
            assertEquals("first", service.visualizer.getPatternPresentation(state.generation, 0))
            first.patternText = "x".repeat(64 * 1024 + 1)
            assertEquals("", service.visualizer.getPatternPresentation(state.generation, 0))

            service.setNowPlaying(second.id)
            advanceTimeBy(10)
            runCurrent()
            val next = checkNotNull(service.visualizer.getTrackingState())
            assertEquals(null, service.visualizer.getPatternPresentation(state.generation, 0))
            assertEquals("second", service.visualizer.getPatternPresentation(next.generation, 0))
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `a recreated service restores after the old writer saves`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 1)
        val second = TestItem(2, chunks = 2)
        var path = first.id.toString()
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doAnswer { path }
            on { putBatch(any()) } doAnswer {
                path = it.getArgument<android.os.Bundle>(0).getString("last_played_path")!!
            }
        }
        val target = FakeTarget().apply { heard = 1 }
        val oldService = createService(dispatcher, sourcesFor(second), target, prefs)
        oldService.setNowPlaying(second.id)
        runCurrent()
        oldService.release()
        val service =
            createService(dispatcher, sourcesFor(first, second), FakeTarget(), prefs)
        service.restoreSession()
        runCurrent()

        assertEquals(null, service.nowPlaying)
        advanceUntilIdle()
        assertEquals(second.id, service.nowPlaying?.id)
        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `shutdown releases output and saves while an abandoned open still owns the load slot`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val first = TestItem(1, chunks = 8)
            val late = mock<PlayableItem>()
            val entered = CompletableDeferred<Unit>()
            val unblock = CompletableDeferred<Unit>()
            val blocked = loader.ref(Uri.parse("test://blocked")) {
                entered.complete(Unit)
                withContext(NonCancellable) { unblock.await() }
                Result.success(late)
            }
            val target = FakeTarget().apply { holdWrites = true }
            var path: String? = null
            var saves = 0
            val reads = mutableListOf<Int>()
            val prefs = mock<DataStore> {
                on { getString("last_played_path", null) } doAnswer {
                    reads += saves
                    path
                }
                on { putBatch(any()) } doAnswer {
                    ++saves
                    path = it.getArgument<android.os.Bundle>(0).getString("last_played_path")
                }
            }
            val old =
                createService(dispatcher, sourcesFor(first) { _, _ ->
                    traversalOf(blocked)
                }, target, prefs)
            try {
                old.setNowPlaying(first.id)
                runCurrent()
                old.playbackControl.next()
                runCurrent()
                assertTrue(entered.isCompleted)
                reads.clear()
                val savesBeforeShutdown = saves

                old.release()
                val replacement = createService(dispatcher, sourcesFor(first), FakeTarget(), prefs)
                try {
                    replacement.restoreSession()
                    advanceUntilIdle()
                    assertEquals(1, target.released)
                    assertEquals(listOf(savesBeforeShutdown + 1), reads)
                    assertEquals(null, replacement.nowPlaying)

                    unblock.complete(Unit)
                    advanceUntilIdle()
                    verify(late).release()
                    assertEquals(first.id, replacement.nowPlaying?.id)
                } finally {
                    replacement.release()
                }
            } finally {
                unblock.complete(Unit)
                old.release()
                advanceUntilIdle()
            }
        }

    @Test
    fun `new item playback start saves the session`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 8)
        val prefs = mock<DataStore>()
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sourcesFor(item), target, prefs)
        service.setNowPlaying(item.id)
        runCurrent()

        val saves = argumentCaptor<android.os.Bundle>()
        verify(prefs, atLeastOnce()).putBatch(saves.capture())
        assertEquals(item.id.toString(), saves.lastValue.getString("last_played_path"))

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `stop persists an applied seek even when another selection supersedes its work`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val item = TestItem(1, chunks = 1).apply { landAt = { ms(75) } }
            val prefs = mock<DataStore>()
            val target = FakeTarget()
            val service = createService(dispatcher, sourcesFor(item), target, prefs)
            service.setNowPlaying(item.id)
            advanceUntilIdle()
            item.onSeek = {
                item.onSeek = {}
                service.playbackControl.stop()
                service.setNowPlaying(Uri.parse("test://missing"))
                runCurrent()
            }
            service.seekControl.position = TimeStamp.fromMilliseconds(80)
            advanceUntilIdle()

            val saves = argumentCaptor<android.os.Bundle>()
            verify(prefs, atLeastOnce()).putBatch(saves.capture())
            assertEquals(75L, saves.lastValue.getLong("last_played_position"))
            assertEquals(item.id, service.nowPlaying?.id)
            assertEquals(ms(75), service.seekControl.position)

            service.playbackControl.play()
            advanceUntilIdle()
            assertEquals(2, target.started)
            assertEquals(listOf(ms(80)), item.seeks)
            assertEquals(ms(76), service.seekControl.position)
            service.release()
            advanceUntilIdle()
        }

    @Test
    fun `stop during a rewind saves zero without starting output again`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val prefs = mock<DataStore>()
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target, prefs)
        service.setNowPlaying(item.id)
        advanceUntilIdle()
        item.onSeek = {
            service.playbackControl.stop()
            runCurrent()
        }
        service.playbackControl.play()
        advanceUntilIdle()

        val saves = argumentCaptor<android.os.Bundle>()
        verify(prefs, atLeastOnce()).putBatch(saves.capture())
        assertEquals(0L, saves.lastValue.getLong("last_played_position"))
        assertEquals(1, target.started)
        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `next opens fresh traversal after selection previous and stop`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 8)
        val second = TestItem(2, chunks = 8)
        var opens = 0
        val sources = sourcesFor(first, second) { boundary, forward ->
            if (forward) {
                ++opens
                traversalOf(loader.ref(second).takeIf { boundary.id == first.id })
            } else {
                traversalOf(loader.ref(first))
            }
        }
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doReturn first.id.toString()
        }
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sources, target, prefs)
        try {
            service.restoreSession()
            runCurrent()
            service.playbackControl.next()
            runCurrent()
            assertEquals(second.id, service.nowPlaying?.id)
            assertEquals(1, opens)

            service.playbackControl.prev()
            advanceTimeBy(10)
            runCurrent()
            assertEquals(first.id, service.nowPlaying?.id)
            service.playbackControl.next()
            advanceTimeBy(10)
            runCurrent()
            assertEquals(second.id, service.nowPlaying?.id)
            assertEquals(2, opens)

            service.playbackControl.stop()
            advanceTimeBy(10)
            runCurrent()
            service.playbackControl.next()
            runCurrent()
            assertEquals(3, opens)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `stop then play after the writer claims natural end restarts from zero`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target)
        target.onStop = {
            target.onStop = {}
            service.playbackControl.stop()
            service.playbackControl.play()
        }
        service.setNowPlaying(item.id)
        advanceUntilIdle()

        assertEquals(2, target.started)
        assertEquals(listOf(TimeStamp.EMPTY), item.seeks)

        service.release()
        advanceUntilIdle()
    }

    @Test
    fun `a recreated service starts a completed track from zero`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        var saved = android.os.Bundle()
        val prefs = mock<DataStore> {
            on { getString("last_played_path", null) } doAnswer {
                saved.getString("last_played_path")
            }
            on { getLong("last_played_position", 0) } doAnswer {
                saved.getLong("last_played_position")
            }
            on { putBatch(any()) } doAnswer { saved = it.getArgument(0) }
        }
        val first = createService(dispatcher, sourcesFor(item), FakeTarget(), prefs)
        first.setNowPlaying(item.id)
        advanceUntilIdle()
        assertEquals(ms(1), first.seekControl.position)
        assertEquals(item.id.toString(), saved.getString("last_played_path"))
        assertEquals(0L, saved.getLong("last_played_position", -1))
        first.release()
        advanceUntilIdle()

        val target = FakeTarget()
        val restored = createService(dispatcher, sourcesFor(item), target, prefs)
        restored.restoreSession()
        advanceUntilIdle()
        assertEquals(item.id, restored.nowPlaying?.id)
        assertEquals(TimeStamp.EMPTY, restored.seekControl.position)
        restored.playbackControl.play()
        advanceUntilIdle()
        assertEquals(1, target.started)
        assertEquals(ms(1), restored.seekControl.position)
        restored.release()
        advanceUntilIdle()
    }

    @Test
    fun `clean end saves the replay position even when release wins the mailbox race`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 1)
        val prefs = mock<DataStore>()
        val target = FakeTarget()
        val service = createService(dispatcher, sourcesFor(item), target, prefs)
        target.onStop = { service.release() }

        service.setNowPlaying(item.id)
        advanceUntilIdle()

        val saves = argumentCaptor<android.os.Bundle>()
        verify(prefs, atLeastOnce()).putBatch(saves.capture())
        assertEquals(item.id.toString(), saves.lastValue.getString("last_played_path"))
        assertEquals(0L, saves.lastValue.getLong("last_played_position"))
        assertEquals(1, target.released)
    }

    @Test
    fun `play after an output failure replaces the failed target`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val item = TestItem(1, chunks = 2)
        val failed = FakeTarget().apply { fail = true }
        val replacement = FakeTarget()
        val targets = listOf(failed, replacement).iterator()
        val service =
            createService(dispatcher, sourcesFor(item), failed, factory = { targets.next() })
        service.setNowPlaying(item.id)
        advanceUntilIdle()
        assertEquals(1, failed.released)
        assertEquals(0, replacement.started)

        service.playbackControl.play()
        advanceUntilIdle()

        assertEquals(1, replacement.started)
        service.release()
        advanceUntilIdle()
    }

    private fun TestScope.listenStates(service: ServiceLocal) =
        mutableListOf<Pair<PlaybackControl.State, TimeStamp>>().also { states ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                service.snapshots.collect {
                    states += it.state to it.position
                }
            }
        }

    @Test
    fun `rapid next revokes a blocked target before publishing it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 8)
        val third = TestItem(3, chunks = 8)
        val loads = mutableListOf<Int>()
        val anchors = mutableListOf<Uri>()
        val blocked = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val late = mock<PlayableItem>()
        val second = loader.ref(Uri.parse("test://item/2")) {
            loads += 1
            blocked.complete(Unit)
            withContext(NonCancellable) { unblock.await() }
            Result.success(late)
        }
        val last = loader.ref(third.id) {
            loads += 2
            Result.success(third)
        }
        val sources = sourcesFor(first) { boundary, _ ->
            anchors += boundary.id
            traversalOf(if (boundary.id == first.id) second else last)
        }
        val target = FakeTarget().apply { holdWrites = true }
        val service = createService(dispatcher, sources, target)
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            service.playbackControl.next()
            runCurrent()
            assertTrue(blocked.isCompleted)
            assertEquals(first.id, service.nowPlaying?.id)

            service.playbackControl.next()
            runCurrent()
            assertEquals(listOf(first.id, second.id), anchors)
            assertEquals(listOf(1), loads)
            unblock.complete(Unit)
            advanceTimeBy(10)
            runCurrent()
            assertEquals(third.id, service.nowPlaying?.id)
            assertEquals(listOf(1, 2), loads)
            verify(late).release()
        } finally {
            unblock.complete(Unit)
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `ordered rapid next keeps the last candidate`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = TestItem(1, chunks = 8)
        val last = TestItem(2, chunks = 8)
        var loads = 0
        val anchors = mutableListOf<Uri>()
        val sources = sourcesFor(first) { boundary, _ ->
            anchors += boundary.id
            val ref = if (boundary.id == first.id) {
                loader.ref(last.id) {
                    ++loads
                    Result.success(last)
                }
            } else {
                null
            }
            traversalOf(ref)
        }
        val service = createService(dispatcher, sources, FakeTarget().apply { holdWrites = true })
        try {
            service.setNowPlaying(first.id)
            runCurrent()
            repeat(2) { service.playbackControl.next() }
            advanceTimeBy(10)
            runCurrent()
            assertEquals(last.id, service.nowPlaying?.id)
            assertEquals(listOf(first.id, last.id), anchors)
            assertEquals(1, loads)
        } finally {
            service.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun `previous cancels a pending next back to the current item without restarting output`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val first = TestItem(1, chunks = 8)
            val opened = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val next = loader.ref(Uri.parse("test://item/2")) {
                opened.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val sources = sourcesFor(first) { boundary, forward ->
                if (forward) {
                    traversalOf(next)
                } else {
                    assertEquals(next.id, boundary.id)
                    traversalOf(loader.ref(first))
                }
            }
            val target = FakeTarget().apply { holdWrites = true }
            val service = createService(dispatcher, sources, target)
            try {
                service.setNowPlaying(first.id)
                runCurrent()
                val before = service.snapshots.value
                assertEquals(first.id, before.item?.id)
                assertEquals(1, target.started)

                service.playbackControl.next()
                runCurrent()
                assertTrue(opened.isCompleted)
                service.playbackControl.prev()
                runCurrent()

                assertTrue(cancelled.isCompleted)
                assertEquals(before, service.snapshots.value)
                assertEquals(1, target.started)
            } finally {
                service.release()
                advanceUntilIdle()
            }
        }

    private fun createService(
        dispatcher: CoroutineDispatcher,
        sources: (Uri) -> QueueSource,
        target: PcmTarget,
        prefs: DataStore = mock(),
        factory: PcmTarget.Factory = PcmTarget.Factory { target },
        monotonicMillis: () -> Long = { 0L },
    ) = ServiceLocal(
        RuntimeEnvironment.getApplication(),
        SessionStorage(prefs, dispatcher, kotlin.time.Duration.ZERO),
        ownerDispatcher = dispatcher,
        ioDispatcher = dispatcher,
        renderDispatcher = dispatcher,
        writeDispatcher = dispatcher,
        createQueue = { _, _ -> Queue(dispatcher, "No tracks", createSource = sources) },
        sampleRate = target.sampleRate,
        outputFactory = factory,
        monotonicMillis = monotonicMillis,
        openItem = loader::open,
    )

    private class TestSource(
        private val initial: () -> Traversal,
        private val order: Order = Order { _, _ -> traversalOf() },
    ) : QueueSource {
        override fun initial() = initial.invoke()
        override suspend fun captureOrder(anchor: ItemRef) = order
        override suspend fun refresh(item: ItemRef) = item
        override fun cancel() = Unit

        override fun release() = Unit
    }

    private fun sourcesFor(
        vararg items: PlayableItem,
        order: Order = Order { _, _ -> traversalOf() },
    ): (Uri) -> QueueSource = { uri ->
        TestSource(
            initial = { traversalOf(items.find { it.id == uri }?.let(loader::ref)) },
            order = order,
        )
    }

    private class TestItem(
        number: Int,
        private val chunks: Int,
        private val failure: Exception? = null,
        duration: TimeStamp = TimeStamp.EMPTY,
    ) : PlayableItem {
        override val id = Uri.parse("test://item/$number")
        val seeks = mutableListOf<TimeStamp>()
        val spectrumRequests = mutableListOf<Int>()
        var patternText: String? = null
        override fun getPatternPresentation(pattern: Int) = patternText
        var onSeek = {}
        var landAt: (TimeStamp) -> TimeStamp = { it }
        override val track = Track(Identifier(id), "title$number", "author$number", duration)
        override val properties = object : PropertiesAccessor {
            override fun getProperty(name: String, defVal: Long) =
                if (name == ModuleAttributes.SIZE) 123L else defVal

            override fun getProperty(name: String, defVal: String) = defVal
            override fun getProperty(name: String, defVal: ByteArray?) = defVal
        }

        override fun createPlayer(samplerate: Frequency): Player =
            failure?.let { throw it } ?: TestCorePlayer(
                chunks,
                spectrumRequests,
                spectrumBase,
                tracking = patternText != null
            ) {
                seeks += it
                onSeek()
                landAt(it)
            }

        private val spectrumBase = 10 * number

        override fun release() = Unit
    }

    private class TestCorePlayer(
        private val chunks: Int,
        private val spectrumRequests: MutableList<Int>,
        private val spectrumBase: Int,
        tracking: Boolean,
        private val seek: (TimeStamp) -> TimeStamp,
    ) : Player {
        private var remaining = chunks
        override val trackPosition = if (tracking) Player.TrackPosition(0, 0, 0, 6, 0, 3) else null
        override var position = TimeStamp.EMPTY
            set(value) {
                field = seek(value)
                remaining = chunks
            }
        override val renderedLoop = 0L
        override val performance = 0
        override val progress = 0

        private var renderedSamples = 0

        override fun render(result: ShortArray, offset: Int, size: Int): Int {
            renderedSamples = 0
            if (size == 0) return if (remaining > 0) CHANNELS else 0
            if (remaining-- <= 0) return 0
            val count = minOf(size, CHANNELS)
            result.fill(0, offset, offset + count)
            renderedSamples = count
            return count
        }

        override fun analyze(levels: ByteArray): Int {
            if (renderedSamples == 0) return 0
            spectrumRequests += levels.size
            renderedSamples = 0
            val level = (spectrumBase + position.toMilliseconds() % 80).toByte()
            levels.fill(level)
            return levels.size
        }

        override fun getProperty(name: String, defVal: Long) = defVal
        override fun getProperty(name: String, defVal: String) = defVal
        override fun getProperty(name: String, defVal: ByteArray?) = defVal
        override fun setProperty(name: String, value: Long) = Unit
        override fun setProperty(name: String, value: String) = Unit

        override fun release() = Unit
    }

    private class FakeTarget : PcmTarget {
        override val sampleRate = Frequency(SAMPLE_RATE)
        override val capacityFrames = FramesCount(BUFFER_SAMPLES / CHANNELS_COUNT)
        var started = 0
        var heard: Long? = null
        var fail = false
        var holdWrites = false
        var onStop: () -> Unit = {}
        var onHead: () -> Unit = {}
        var onWrite: () -> Unit = {}
        var released = 0
        private var writtenSamples = 0L

        override fun allocateBuffer() = PcmBuffer(ShortArray(BUFFER_SAMPLES))

        override fun start() {
            ++started
            writtenSamples = 0L
        }

        override fun writeSamples(pcm: PcmBuffer.Slice): SamplesCount {
            if (fail) throw IOException("output failed")
            if (holdWrites) return SamplesCount(0)
            writtenSamples += pcm.size.value
            onWrite()
            return pcm.size
        }

        override fun playbackHead(): FrameIndex {
            onHead()
            return FrameIndex(minOf(heard ?: Long.MAX_VALUE, writtenSamples / CHANNELS_COUNT))
        }

        override fun stop() = onStop()

        override fun release() {
            ++released
        }
    }

    private companion object {
        const val SAMPLE_RATE = 1_000
        const val BUFFER_SAMPLES = 16
        const val CHANNELS = 2

        fun ms(value: Long) = TimeStamp.fromMilliseconds(value)

        fun traversalOf(ref: ItemRef? = null): Traversal {
            var next = ref
            return Traversal {
                val result = next?.let { QueueResult.Candidate(it) } ?: QueueResult.End
                next = null
                result
            }
        }
    }
}
