package app.zxtune.playback.service

import android.net.Uri
import androidx.core.os.bundleOf
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.Player as EnginePlayer
import app.zxtune.core.Properties
import app.zxtune.core.PropertiesAccessor
import app.zxtune.playback.ItemRef
import app.zxtune.playback.NoPlayableFeedItems
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.Track
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.playback.service.SourceToken.playbackId
import app.zxtune.playback.service.SourceToken.sequenceId
import app.zxtune.playback.service.SourceToken.timeline
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.SampleOffset
import app.zxtune.sound.SamplesCount
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private val loader = TestItemLoader()

    @Test
    fun `first and later pulls return PCM`() = runTest {
        val player = FakePlayer(16, 16)
        val item = TestPlayableItem(1) { player }
        val traversal = traversalOf(listOf(loader.ref(item)))
        val feed = TestSource(initial = { traversal })
        val queue = queueWith(feed)
        val source = createSource()
        assertEquals(Frequency(SAMPLE_RATE), source.pcmSource.sampleRate)
        assertTrue(source.open(queue, item.id).isSuccess)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertEquals(TimeStamp.EMPTY, source.playbackSnapshot.position)

        val first = source.pullSlice(size = 8) as Slice
        assertEquals(SamplesCount(8), first.pcm.size)
        assertEquals(PlaybackControl.State.PLAYING, source.playbackSnapshot.state)
        assertTrue(source.playbackSnapshot.advances)
        assertEquals(first.token, source.playbackSnapshot.token)

        val second = source.pullSlice(size = 12) as Slice
        assertEquals(SamplesCount(8), second.pcm.size)

        source.closeAndWait()
        runCurrent()
        assertEquals(1, player.releases)
        assertEquals(1, item.releases)
        assertEquals(1, feed.releases)
        assertEquals(1, traversal.releases)
    }

    @Test
    fun `slice end preserves native position across submillisecond pulls`() = runTest {
        val player = FakePlayer(92)
        val item = TestPlayableItem(1) { player }
        val source = createSource()
        assertTrue(source.open(queueOf(item), item.id).isSuccess)

        val first = source.pullSlice(size = 46) as Slice
        val second = source.pullSlice(size = 46) as Slice
        assertEquals(first.end, second.start)
        assertEquals(TimeStamp.fromMilliseconds(1), second.end)

        source.closeAndWait()
    }

    @Test
    fun `empty first play after restore fails without advancing`() = runTest {
        val item = TestPlayableItem(1) { FakePlayer(0) }
        val queue = queueOf(item)
        val source = createSource()
        assertTrue(source.open(queue, item.id, TimeStamp.fromSeconds(5)).isSuccess)

        val result = source.pullSlice()
        assertTrue(result is PullResult.Failed)
        assertEquals(item.id, source.playbackSnapshot.item?.id)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)

        source.closeAndWait()
        assertEquals(1, item.releases)
    }

    @Test
    fun `stopped restore accepts a renderer without requiring PCM`() = runTest {
        val player = FakePlayer(0)
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        val source = createSource()
        val position = TimeStamp.fromSeconds(5)

        assertTrue(source.open(queue, item.id, position).isSuccess)
        assertEquals(item.id, source.playbackSnapshot.item?.id)
        assertEquals(position, source.playbackSnapshot.position)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertEquals(0, player.renders)
        assertEquals(0, player.primes)

        source.closeAndWait()
        assertEquals(1, item.releases)
    }

    @Test
    fun `rejected pulls keep the spectrum snapshot at the original batch end`() = runTest {
        val sampleCount = SAMPLE_RATE / 25 * 2
        val player = FakePlayer(sampleCount, 0)
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        var checks = 0
        val permissions = SourcePermissions { ++checks !in listOf(3, 6) }
        val source = createSource(permissions, spectrumBands = { _, _ -> 1 })
        assertTrue(source.open(queue, item.id).isSuccess)

        val token = source.token
        val rejected = ShortArray(sampleCount + 2)
        fun range(samples: ShortArray, offset: Int, size: Int) =
            PcmBuffer.Slice(PcmBuffer(samples), SampleOffset(offset), SamplesCount(size))
        val prefix = 46
        assertEquals(
            PullResult.Superseded,
            source.pcmSource.pull(RUN, token, range(rejected, 2, sampleCount))
        )
        assertEquals(TimeStamp.EMPTY, source.playbackSnapshot.position)
        rejected.fill(-1)

        val samples = ShortArray(sampleCount + 4) { -2 }
        val firstRange = range(samples, 2, prefix)
        val restRange = range(samples, 2 + prefix, sampleCount - prefix + 2)
        assertEquals(PullResult.Superseded, source.pcmSource.pull(RUN, token, firstRange))
        val first = source.pcmSource.pull(RUN, token, firstRange) as Slice
        val rest = source.pcmSource.pull(RUN, token, restRange) as Slice
        assertEquals(firstRange, first.pcm)
        assertEquals(range(samples, 2 + prefix, sampleCount - prefix), rest.pcm)
        val sentinel = listOf<Short>(-2, -2)
        assertEquals(sentinel + (1..sampleCount).map(Int::toShort) + sentinel, samples.toList())
        assertEquals(TimeStamp.EMPTY, first.start)
        assertEquals(first.end, rest.start)
        assertEquals(first.start, player.position)
        assertEquals(token, rest.token)
        assertEquals(1, player.renders)
        val before = checkNotNull(first.spectrum)
        val after = checkNotNull(rest.spectrum)
        assertSame(before.segment, after.segment)
        assertTrue(before.snapshots.isEmpty())
        assertEquals((sampleCount - prefix) / 2, after.snapshots.single().endFrameOffset)
        assertArrayEquals(byteArrayOf(1), after.snapshots.single().levels)

        source.closeAndWait()
    }

    @Test
    fun `empty initial probe leaves a fresh source stopped without a selection`() = runTest {
        val player = FakePlayer(0)
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        val source = createSource()

        val result = source.open(queue, item.id)
        assertEquals("Renderer produced no PCM", result.exceptionOrNull()?.message)
        assertNull(source.playbackSnapshot.item)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertFalse(source.playbackSnapshot.advances)
        assertFalse(source.replay())
        assertEquals(1, player.releases)
        assertEquals(1, item.releases)

        source.closeAndWait()
        assertEquals(1, item.releases)
    }

    @Test
    fun `opening a bare feed on a fresh source skips unplayable candidates`() = runTest {
        val bad = TestPlayableItem(1) { FakePlayer(0) }
        val good = TestPlayableItem(2) { FakePlayer(8, 0) }
        val candidates = listOf(loader.ref(bad), loader.ref(good))
        val queue = queueWith(TestSource(candidates) { traversalOf(candidates) })
        val source = createSource()

        assertTrue(source.open(queue, Uri.parse("test://feed")).isSuccess)
        assertEquals(good.id, source.playbackSnapshot.item?.id)
        assertEquals(1, bad.releases)
        assertTrue(source.pullSlice() is Slice)

        source.closeAndWait()
        assertEquals(1, good.releases)
    }

    @Test
    fun `a saved playlist with no playable references reports the supplied no-tracks message`() =
        runTest {
            val missing = loader.ref(Uri.parse("file:///missing.pt3")) { Result.success(null) }
            val noTracks = "Localized no-tracks message"
            val queue = queueWith(TestSource(initial = { traversalOf(listOf(missing)) }), noTracks)
            val source = createSource(noTracks = noTracks)
            try {
                val failure = source.open(queue, Uri.parse("file:///saved.xspf")).exceptionOrNull()
                assertEquals(noTracks, failure?.message)
                assertNull(source.playbackSnapshot.item)
            } finally {
                source.closeAndWait()
            }
        }

    @Test
    fun `exhausted feed reports the last renderer failure over missing tracks`() = runTest {
        val broken = TestPlayableItem(1) { throw IOException("cannot create renderer") }
        val feed = TestSource {
            traversalOf(
                listOf(loader.ref(broken)),
                QueueResult.Failed(NoPlayableFeedItems("No tracks found")),
            )
        }
        val queue = queueWith(feed)
        val source = createSource()

        val result = source.open(queue, Uri.parse("test://feed"))
        assertEquals("cannot create renderer", result.exceptionOrNull()?.message)

        source.closeAndWait()
        assertEquals(1, broken.releases)
    }

    @Test
    fun `exhausted feed keeps a scan failure`() = runTest {
        val broken = TestPlayableItem(1) { throw IOException("cannot create renderer") }
        val feed = TestSource {
            traversalOf(listOf(loader.ref(broken)), QueueResult.Failed(IOException("scan failed")))
        }
        val queue = queueWith(feed)
        val source = createSource()

        val result = source.open(queue, Uri.parse("test://feed"))
        assertEquals("scan failed", result.exceptionOrNull()?.message)

        source.closeAndWait()
        assertEquals(1, broken.releases)
    }

    @Test
    fun `renderer creation failure leaves a fresh source stopped without a selection`() = runTest {
        val item = TestPlayableItem(1) { throw IllegalStateException("create failed") }
        val queue = queueOf(item)
        val source = createSource()

        val result = source.open(queue, item.id)
        assertEquals("create failed", result.exceptionOrNull()?.message)
        assertNull(source.playbackSnapshot.item)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertEquals(1, item.releases)

        source.closeAndWait()
        assertEquals(1, item.releases)
    }

    @Test
    fun `failed direct load leaves the previous selection running`() = runTest {
        val player = FakePlayer(8, 8)
        val item = TestPlayableItem(1) { player }
        val original = itemSource(item)
        val queue = queueWith(original)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        val failedSource = TestSource {
            Traversal { QueueResult.Failed(IOException("load failed")) }
        }
        val failed = source.open(queueWith(failedSource), Uri.parse("test://failed"))
        assertEquals("load failed", failed.exceptionOrNull()?.message)
        runCurrent()
        assertEquals(1, failedSource.releases)
        assertEquals(item.id, source.playbackSnapshot.item?.id)
        assertEquals(PlaybackControl.State.PLAYING, source.playbackSnapshot.state)

        assertTrue(source.pullSlice() is Slice)

        source.closeAndWait()
        runCurrent()
        assertEquals(1, original.releases)
        assertEquals(1, item.releases)
    }

    @Test
    fun `failed cleanup of a pending open does not block replacement or advance`() = runTest {
        val started = CompletableDeferred<Unit>()
        val waiting = TestTraversal {
            started.complete(Unit)
            awaitCancellation()
        }
        val pendingSource = TestSource(initial = { waiting }).apply { failOnRelease = true }
        val pendingQueue = queueWith(pendingSource)
        val a = TestPlayableItem(1) { FakePlayer(8, 0) }
        val b = TestPlayableItem(2) { FakePlayer(8, 0) }
        val queue = queueOf(a, b)
        val source = createSource()
        val pending = async { source.open(pendingQueue, a.id) }
        runCurrent()
        assertTrue(started.isCompleted)
        assertFalse(pending.isCompleted)

        assertTrue(source.open(queue, a.id).isSuccess)
        assertTrue(pending.await().isFailure)
        runCurrent()
        assertEquals(1, pendingSource.releases)
        assertEquals(1, waiting.releases)
        assertTrue(source.pullSlice() is Slice)
        assertTrue(source.pullSlice() is Slice)
        assertEquals(b.id, source.playbackSnapshot.item?.id)

        source.closeAndWait()
    }

    @Test
    fun `failed renderer cleanup preserves the render error and releases once`() = runTest {
        val probe = FakePlayer(0).apply { failOnRelease = true }
        val renderer = FakePlayer(-1).apply { failOnRelease = true }
        val a = TestPlayableItem(1) { probe }
        val b = TestPlayableItem(2) { renderer }
        val source = createSource()

        val opened = source.open(queueOf(a), a.id)
        assertEquals("Renderer produced no PCM", opened.exceptionOrNull()?.message)
        val restoreQueue = queueOf(b)
        assertTrue(source.open(restoreQueue, b.id, TimeStamp.EMPTY).isSuccess)
        assertEquals("render failed", (source.pullSlice() as PullResult.Failed).cause.message)

        source.closeAndWait()
        assertEquals(1, probe.releases)
        assertEquals(1, renderer.releases)
    }

    @Test
    fun `failed renderer is retained for the playbackId`() = runTest {
        val player = FakePlayer(-1)
        val item = TestPlayableItem(1) { player }
        val source = createSource()
        val queue = queueOf(item)
        assertTrue(source.open(queue, item.id, TimeStamp.EMPTY).isSuccess)
        val before = source.token
        assertEquals("render failed", (source.pullSlice() as PullResult.Failed).cause.message)
        assertEquals(before, source.token)
        assertEquals(0, player.releases)

        source.closeAndWait()
        assertEquals(1, player.releases)
    }

    @Test
    fun `failed exact probe keeps the previous track without probing the sibling`() = runTest {
        val a = TestPlayableItem(1) { FakePlayer(8, 8) }
        val b = TestPlayableItem(2) { FakePlayer(0) }
        var cProbes = 0
        val c = TestPlayableItem(3) { FakePlayer(8).also { ++cProbes } }
        val source = createSource()
        assertTrue(source.open(queueOf(a), a.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        val opened = source.open(queueOf(b, c), b.id)
        assertEquals("Renderer produced no PCM", opened.exceptionOrNull()?.message)
        assertEquals(a.id, source.playbackSnapshot.item?.id)
        assertEquals(PlaybackControl.State.PLAYING, source.playbackSnapshot.state)
        assertEquals(1, b.releases)
        assertEquals(0, cProbes)
        assertTrue(source.pullSlice() is Slice)

        source.closeAndWait()
    }

    @Test
    fun `newer open rejects a candidate still probing for Next`() = runTest {
        val probeStarted = CountDownLatch(1)
        val allowProbe = CountDownLatch(1)
        val bPlayer = FakePlayer(8).apply {
            onRender = {
                probeStarted.countDown()
                check(allowProbe.await(5, TimeUnit.SECONDS))
            }
        }
        val a = TestPlayableItem(1) { FakePlayer(8) }
        val b = TestPlayableItem(2) { bPlayer }
        val c = TestPlayableItem(3) { FakePlayer(8) }
        val retired = mutableListOf<Uri>()
        val source = createSource(analytics = SourceAnalytics { item, _ -> retired += item.id })
        assertTrue(source.open(queueOf(a, b), a.id).isSuccess)

        val next = async(Dispatchers.IO) { source.navigate(1) }
        val opened = try {
            assertTrue(withContext(Dispatchers.IO) { probeStarted.await(5, TimeUnit.SECONDS) })
            async(start = CoroutineStart.UNDISPATCHED) {
                source.open(queueOf(c), c.id)
            }
        } finally {
            allowProbe.countDown()
        }
        assertTrue(next.await().isFailure)
        assertTrue(opened.await().isSuccess)
        assertEquals(c.id, source.playbackSnapshot.item?.id)
        assertEquals(listOf(a.id), retired)
        assertEquals(1, b.releases)
        assertEquals(1, bPlayer.releases)

        source.closeAndWait()
    }

    @Test
    fun `superseded clean boundary does not refresh its retained reference`() = runTest {
        val first = loader.ref(TestPlayableItem(1) { FakePlayer(8) })
        val second = loader.ref(TestPlayableItem(2) { FakePlayer(8) })
        var ended = false
        var refreshes = 0
        val queue = queueWith(object : QueueSource {
            override fun initial() = traversalOf(listOf(first))

            override suspend fun captureOrder(anchor: ItemRef) = Order { boundary, forward ->
                when {
                    !forward -> traversalOf(listOf(first))

                    boundary.id == first.id -> traversalOf(listOf(second))

                    else -> Traversal {
                        ended = true
                        QueueResult.End
                    }
                }
            }

            override suspend fun refresh(item: ItemRef) = item.also { ++refreshes }
            override fun cancel() = Unit
            override fun release() = Unit
        })

        val source = createSource()
        try {
            source.open(queue, first.id).getOrThrow()
            val next = checkNotNull(source.requestMove(true) {})
            val boundary = checkNotNull(source.requestMove(true) {})
            runCurrent()
            assertTrue(ended)

            assertFalse(source.navigate(-1).getOrThrow())
            assertTrue(next.execute().isSuccess)
            assertTrue(boundary.execute().isFailure)
            assertEquals(0, refreshes)
            assertEquals(first.id, source.playbackSnapshot.item?.id)
        } finally {
            source.closeAndWait()
        }
    }

    @Test
    fun `explicit navigation skips failed candidates and keeps the ready one`() = runTest {
        val a = TestPlayableItem(1) { FakePlayer(8, 0) }
        val b = TestPlayableItem(2) { throw IllegalStateException("bad B") }
        val c = TestPlayableItem(3) { FakePlayer(8, 0) }
        val feed = itemSource(a, b, c)
        val queue = queueWith(feed)
        val source = createSource()
        assertTrue(source.open(queue, a.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        assertTrue(source.navigate(1).getOrThrow())
        assertEquals(c.id, source.playbackSnapshot.item?.id)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertEquals(1, b.releases)

        assertTrue(source.pullSlice() is Slice)
        val end = source.pullSlice()
        assertTrue(end is PullResult.End)
        assertEquals(c.id, source.playbackSnapshot.item?.id)
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertFalse(source.playbackSnapshot.advances)

        source.closeAndWait()
        runCurrent()
        assertEquals(1, a.releases)
        assertEquals(1, c.releases)
        assertEquals(1, feed.releases)
    }

    @Test
    fun `exhausted explicit navigation keeps the current item replayable`() = runTest {
        val a = TestPlayableItem(1) { FakePlayer(8, 8, 0) }
        val b = TestPlayableItem(2) { throw IllegalStateException("bad B") }
        val queue = queueOf(a, b)
        val source = createSource()
        assertTrue(source.open(queue, a.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        val moved = source.navigate(1)
        assertTrue(moved.isFailure)
        assertEquals(a.id, source.playbackSnapshot.item?.id)
        assertEquals(1, b.releases)
        assertTrue(source.replay())
        assertEquals(a.id, source.playbackSnapshot.item?.id)
        assertTrue(source.pullSlice() is Slice)

        source.closeAndWait()
        assertEquals(1, a.releases)
    }

    @Test
    fun `automatic advance and replay keep one item for a new timeline`() = runTest {
        val a = TestPlayableItem(1) { FakePlayer(8, 0) }
        val b = TestPlayableItem(2) { FakePlayer(8, 0, 8, 0) }
        val queue = queueOf(a, b)
        val source = createSource()
        assertTrue(source.open(queue, a.id).isSuccess)
        val initialToken = source.token
        val initialSequence = initialToken.sequenceId
        val first = source.pullSlice(token = initialToken) as Slice
        val next = source.pullSlice(token = initialToken) as Slice
        assertNotEquals(first.token, next.token)
        assertEquals(initialSequence, next.token.sequenceId)
        assertNull(source.seek(first.token, TimeStamp.fromSeconds(1)))
        assertEquals(b.id, source.playbackSnapshot.item?.id)
        assertEquals(initialSequence, source.token.sequenceId)
        assertTrue(source.pullSlice() is PullResult.End)
        val beforeReplay = source.playbackSnapshot.token

        assertTrue(source.replay())
        assertEquals(b.id, source.playbackSnapshot.item?.id)
        assertNotEquals(beforeReplay, source.token)
        assertEquals(initialSequence, source.token.sequenceId)
        assertTrue(source.pullSlice(token = beforeReplay) is Slice)
        val end = source.pullSlice()
        assertTrue(end is PullResult.End)

        source.closeAndWait()
        assertEquals(1, a.releases)
        assertEquals(1, b.releases)
    }

    @Test
    fun `navigation uses the accepted reference while publication uses the detected item`() =
        runTest {
            val packed = TestPlayableItem(1) { FakePlayer(8, 0) }
            val following = TestPlayableItem(2) { FakePlayer(8, 0) }
            val physical = loader.ref(Uri.parse("file:///packed.gz")) { Result.success(packed) }
            val order = listOf(physical, loader.ref(following))
            val queue = queueWith(TestSource(order) { traversalOf(listOf(physical)) })
            val source = createSource()
            try {
                source.open(queue, physical.id).getOrThrow()
                assertEquals(packed.id, source.playbackSnapshot.item?.id)
                assertTrue(source.pullSlice() is Slice)
                assertTrue(source.pullSlice() is Slice)
                assertEquals(following.id, source.playbackSnapshot.item?.id)
            } finally {
                source.closeAndWait()
            }
        }

    @Test
    fun `replacement waits for a received EOF candidate to retire`() = runTest {
        val first = TestPlayableItem(1) { FakePlayer(8, 0) }
        val last = TestPlayableItem(3) { FakePlayer(8, 0) }
        val source = createSource()
        var replacement: Deferred<Result<Unit>>? = null
        lateinit var second: TestPlayableItem
        second = TestPlayableItem(2) {
            replacement = async(start = CoroutineStart.UNDISPATCHED) {
                val queue = Queue(StandardTestDispatcher(testScheduler), "No playable items") {
                    assertEquals(1, second.releases)
                    itemSource(last)
                }
                source.open(queue, last.id)
            }
            FakePlayer(8, 0)
        }
        try {
            val queue = queueOf(first, second)
            source.open(queue, first.id).getOrThrow()
            assertTrue(source.pullSlice() is Slice)
            assertEquals(PullResult.Superseded, source.pullSlice())
            checkNotNull(replacement).await().getOrThrow()
            assertEquals(last.id, source.playbackSnapshot.item?.id)
        } finally {
            source.closeAndWait()
        }
    }

    @Test
    fun `provider cancellation at EOF settles a failure without reopening the stream`() = runTest {
        val item = TestPlayableItem(1) { FakePlayer(8, 0) }
        val cancelled = kotlinx.coroutines.CancellationException("Provider cancelled the load")
        var opens = 0
        val ref = loader.ref(item)
        val order = Order { _, _ ->
            ++opens
            Traversal { QueueResult.Failed(cancelled) }
        }
        val queue = queueWith(TestSource(openOrder = order) { traversalOf(listOf(ref)) })
        val source = createSource()
        try {
            source.open(queue, item.id).getOrThrow()
            assertTrue(source.pullSlice() is Slice)
            assertEquals(PullResult.Failed(cancelled), source.pullSlice())
            assertEquals(PullResult.Failed(cancelled), source.pullSlice())
            assertEquals(1, opens)
        } finally {
            source.closeAndWait()
        }
    }

    @Test
    fun `seek supersedes EOF while automatic advance waits for the queue`() = runTest {
        val exhausted = FakePlayer(8, 0, 8, 0)
        var created = 0
        val item = TestPlayableItem(1) {
            ++created
            exhausted
        }
        val waiting = CompletableDeferred<Unit>()
        val ref = loader.ref(item)
        val order = Order { _, _ ->
            Traversal {
                waiting.complete(Unit)
                awaitCancellation()
            }
        }
        val queue = queueWith(TestSource(openOrder = order) { traversalOf(listOf(ref)) })
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        val eof = async(start = CoroutineStart.UNDISPATCHED) { source.pullSlice() }
        runCurrent()
        assertTrue(waiting.isCompleted)
        assertFalse(eof.isCompleted)
        assertEquals(2, exhausted.renders)
        val landing = TimeStamp.fromSeconds(1)
        assertEquals(landing, source.seek(source.token, landing))
        val afterSeek = source.playbackSnapshot

        assertEquals(PullResult.Superseded, eof.await())
        assertEquals(afterSeek, source.playbackSnapshot)
        assertEquals(landing, (source.pullSlice() as Slice).start)
        assertEquals(1, created)

        source.closeAndWait()
    }

    @Test
    fun `spectrum warmup keeps coverage while failures and uncaptured PCM break it`() = runTest {
        val player = FakePlayer(8, 8, 8, 8, 8, 8, 8)
        val item = TestPlayableItem(1) { player }
        var bands = 0
        val source = createSource(spectrumBands = { _, _ -> bands })
        assertTrue(source.open(queueOf(item), item.id).isSuccess)

        assertNull((source.pullSlice() as Slice).spectrum)
        bands = 1
        val pcm = PcmBuffer(ShortArray(20) { -1 })
        val captured = source.pcmSource.pull(
            RUN,
            source.token,
            PcmBuffer.Slice(pcm, SampleOffset(4), SamplesCount(16))
        ) as Slice
        assertEquals(Triple(4, 16, 1), player.captures.single())
        assertEquals(8, captured.pcm.size.value)
        assertEquals(
            List<Short>(4) { -1 } + (1..8).map(Int::toShort) + List<Short>(8) { -1 },
            pcm.value.toList()
        )
        val first = checkNotNull(captured.spectrum)
        assertEquals(4, first.snapshots.single().endFrameOffset)
        bands = 2
        player.spectrumLevel = null
        val warmup = checkNotNull((source.pullSlice() as Slice).spectrum)
        assertTrue(warmup.snapshots.isEmpty())
        assertSame(first.segment, warmup.segment)
        player.failSpectrum = true
        val failed = source.pullSlice() as Slice
        assertEquals(8, failed.pcm.size.value)
        assertNull(failed.spectrum)
        player.failSpectrum = false
        player.spectrumLevel = 2
        val afterFailure = checkNotNull((source.pullSlice() as Slice).spectrum)
        assertNotSame(first.segment, afterFailure.segment)
        assertEquals(4, afterFailure.snapshots.single().endFrameOffset)
        assertArrayEquals(byteArrayOf(2, 2), afterFailure.snapshots.single().levels)
        bands = 0
        assertNull((source.pullSlice() as Slice).spectrum)
        bands = 1
        val afterGap = checkNotNull((source.pullSlice() as Slice).spectrum)
        assertNotSame(afterFailure.segment, afterGap.segment)
        assertArrayEquals(byteArrayOf(1), first.snapshots.single().levels)
        source.closeAndWait()
    }

    @Test
    fun `cancelled render is replayed whole without another capture in the same run`() = runTest {
        val player = FakePlayer(8, 8)
        val item = TestPlayableItem(1) { player }
        val source = createSource(spectrumBands = { _, _ -> 1 })
        assertTrue(source.open(queueOf(item), item.id).isSuccess)

        val pull = async(start = CoroutineStart.LAZY) { source.pullSlice() }
        player.onSpectrum = { pull.cancel() }
        pull.start()
        pull.join()
        assertTrue(pull.isCancelled)
        player.onSpectrum = {}

        val cached = source.pullSlice() as Slice
        val spectrum = checkNotNull(cached.spectrum)
        assertEquals(4, spectrum.snapshots.single().endFrameOffset)
        assertArrayEquals(ShortArray(8) { (it + 1).toShort() }, cached.pcm.buffer.value)
        assertEquals(1, player.renders)
        assertSame(spectrum.segment, (source.pullSlice() as Slice).spectrum?.segment)
        assertEquals(2, player.captures.size)
        source.closeAndWait()
    }

    @Test
    fun `replacement run can replay cached PCM but starts new capture`() = runTest {
        val replacement = Player.RunId(2)
        var active = RUN
        val player = FakePlayer(8, 8).apply { onSpectrum = { active = replacement } }
        val item = TestPlayableItem(1) { player }
        val source = createSource(SourcePermissions { it == active }, spectrumBands = { _, _ -> 1 })
        assertTrue(source.open(queueOf(item), item.id).isSuccess)

        assertEquals(PullResult.Superseded, source.pullSlice())
        assertEquals(PullResult.Superseded, source.pullSlice())
        val cached = source.pullSlice(run = replacement) as Slice
        assertNull(cached.spectrum)
        assertArrayEquals(ShortArray(8) { (it + 1).toShort() }, cached.pcm.buffer.value)
        assertEquals(1, player.renders)
        val fresh = checkNotNull((source.pullSlice(run = replacement) as Slice).spectrum)
        assertEquals(replacement, fresh.segment.run)
        assertEquals(2, player.captures.size)
        source.closeAndWait()
    }

    @Test
    fun `equal-position loop resets PCM position and advances timeline once`() = runTest {
        val player = FakePlayer(listOf(180, 180), loops = mutableListOf(0, 1))
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        val source = createSource(spectrumBands = { _, _ -> 1 })
        assertTrue(source.open(queue, item.id).isSuccess)

        val first = source.pullSlice(size = 90) as Slice
        val same = source.pullSlice(size = 90, token = first.token) as Slice
        val changed = source.pullSlice(size = 90, token = first.token) as Slice
        val continued = source.pullSlice(size = 90, token = first.token) as Slice
        val before = checkNotNull(first.spectrum).segment
        val after = checkNotNull(changed.spectrum).segment
        assertSame(before, same.spectrum?.segment)
        assertNotSame(before, after)
        assertSame(after, continued.spectrum?.segment)
        assertEquals(first.token, same.token)
        assertEquals(TimeStamp.fromMilliseconds(2), same.end)
        assertEquals(first.start, changed.start)
        assertEquals(first.end, changed.end)
        assertEquals(first.token.timeline.value + 1, changed.token.timeline.value)
        assertEquals(changed.token, continued.token)

        source.closeAndWait()
    }

    @Test
    fun `rejected loop PCM advances the timeline only on cached retry`() = runTest {
        val replacement = Player.RunId(2)
        var active = RUN
        val player = FakePlayer(listOf(8, 8, 8), loops = mutableListOf(0, 1, 1))
        val item = TestPlayableItem(1) { player }
        val source = createSource(SourcePermissions { it == active }, spectrumBands = { _, _ -> 1 })
        assertTrue(source.open(queueOf(item), item.id).isSuccess)
        val first = source.pullSlice() as Slice

        player.onSpectrum = { active = replacement }
        assertEquals(PullResult.Superseded, source.pullSlice())
        assertEquals(first.token, source.token)
        assertEquals(first.token, source.playbackSnapshot.token)

        val firstHalf = source.pullSlice(run = replacement, size = 4) as Slice
        assertEquals(first.token.timeline.value + 1, firstHalf.token.timeline.value)
        assertEquals(firstHalf.token, source.playbackSnapshot.token)
        val secondHalf = source.pullSlice(run = replacement, size = 4) as Slice
        assertEquals(firstHalf.token, secondHalf.token)
        assertNull(firstHalf.spectrum)
        assertNull(secondHalf.spectrum)
        assertEquals(2, player.renders)
        assertEquals(firstHalf.token, (source.pullSlice(run = replacement) as Slice).token)
        source.closeAndWait()
    }

    @Test
    fun `repeat is applied to live and new renderers`() = runTest {
        val aPlayer = FakePlayer(8, 0)
        val bPlayer = FakePlayer(8, 0)
        val a = TestPlayableItem(1) { aPlayer }
        val b = TestPlayableItem(2) { bPlayer }
        val queue = queueOf(a, b)
        val source = createSource()
        assertTrue(source.open(queue, a.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        source.setLooped(true)
        assertEquals(1L, aPlayer.values[Properties.Sound.LOOPED])
        val override = bundleOf(Properties.Sound.LOOPED to false)
        assertTrue(source.writeProperties(source.token.playbackId, override))
        source.setLooped(true)
        assertEquals(1L, aPlayer.values[Properties.Sound.LOOPED])
        assertTrue(source.navigate(1).getOrThrow())
        assertEquals(1L, bPlayer.values[Properties.Sound.LOOPED])

        source.closeAndWait()
    }

    @Test
    fun `properties are scoped to the announced renderer lifetime`() = runTest {
        val player = FakePlayer(8, 8, 0)
        var made = 0
        val item = TestPlayableItem(1) {
            if (made++ == 0) player else FakePlayer(8, 0)
        }
        val queue = queueOf(item)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        val unopened = source.token
        assertNull(source.readProperties(unopened.playbackId, propertiesRequest(0)))
        assertFalse(source.writeProperties(unopened.playbackId, propertiesValues(2)))

        assertTrue(source.pullSlice() is Slice)
        val values = source.readProperties(source.token.playbackId, propertiesRequest(1))!!
        assertEquals(1L, values.getLong(Properties.Core.CHANNELS_MASK))
        assertTrue(source.writeProperties(source.token.playbackId, propertiesValues(2)))
        assertEquals(2L, player.values[Properties.Core.CHANNELS_MASK])
        assertTrue(source.writeProperties(source.token.playbackId, propertiesValues(3)))
        assertEquals(3L, player.values[Properties.Core.CHANNELS_MASK])
        assertEquals(TimeStamp.fromSeconds(1), source.seek(source.token, TimeStamp.fromSeconds(1)))
        assertNotEquals(unopened, source.token)
        assertTrue(source.writeProperties(source.token.playbackId, propertiesValues(4)))
        assertEquals(4L, player.values[Properties.Core.CHANNELS_MASK])

        assertTrue(source.replay())
        assertEquals(TimeStamp.fromSeconds(1), source.playbackSnapshot.position)
        assertTrue(source.pullSlice(token = source.token) is Slice)
        val replayed = source.readProperties(source.token.playbackId, propertiesRequest(0))!!
        assertEquals(4L, replayed.getLong(Properties.Core.CHANNELS_MASK))

        source.closeAndWait()
    }

    @Test
    fun `properties transport preserves 64-bit channels mask`() = runTest {
        val player = FakePlayer(8, 0)
        val item = TestPlayableItem(1) { player }
        val source = createSource()
        assertTrue(source.open(queueOf(item), item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)
        val mask = 1L shl 40
        assertTrue(source.writeProperties(source.token.playbackId, propertiesValues(mask)))
        assertEquals(mask, player.values[Properties.Core.CHANNELS_MASK])
        val read = source.readProperties(source.token.playbackId, propertiesRequest(0))!!
        assertEquals(mask, read.getLong(Properties.Core.CHANNELS_MASK))

        source.closeAndWait()
    }

    @Test
    fun `renderer Bundles use media command property conversions`() = runTest {
        val player = FakePlayer(8, 0)
        val item = TestPlayableItem(1) { player }
        val source = createSource()
        assertTrue(source.open(queueOf(item), item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        val maskKey = Properties.Core.CHANNELS_MASK
        val flagKey = Properties.PREFIX + "test.flag"
        val textKey = Properties.PREFIX + "test.text"
        val unsupportedKey = Properties.PREFIX + "test.bytes"
        val failingKey = Properties.PREFIX + "test.failing"
        player.failProperty = failingKey
        assertTrue(source.writeProperties(source.token.playbackId, bundleOf(
            maskKey to "+17",
            flagKey to true,
            textKey to "stereo",
            unsupportedKey to byteArrayOf(1),
            failingKey to 1L,
        )))
        assertEquals(17L, player.values[maskKey])
        assertEquals(1L, player.values[flagKey])
        assertEquals("stereo", player.values[textKey])
        assertFalse(player.values.containsKey(unsupportedKey))
        assertFalse(player.values.containsKey(failingKey))

        val unprefixedKey = "test.unprefixed"
        player.values[unprefixedKey] = "from renderer"
        val query = bundleOf(
            maskKey to 0,
            flagKey to 0L,
            textKey to "",
            unprefixedKey to "",
            unsupportedKey to true,
        )
        val reply = source.readProperties(source.token.playbackId, query)!!
        assertSame(query, reply)
        assertEquals(17, reply.getInt(maskKey))
        assertEquals(1L, reply.getLong(flagKey))
        assertEquals("stereo", reply.getString(textKey))
        assertEquals("from renderer", reply.getString(unprefixedKey))
        assertTrue(reply.getBoolean(unsupportedKey))

        source.closeAndWait()
    }

    @Test
    fun `reopening the same URI rejects the previous activation token`() = runTest {
        val a = TestPlayableItem(1) { FakePlayer(8, 0) }
        val b = TestPlayableItem(1) { FakePlayer(8, 0) }
        val source = createSource()
        assertTrue(source.open(queueOf(a), a.id).isSuccess)
        val previous = (source.pullSlice() as Slice).token

        assertTrue(source.open(queueOf(b), b.id).isSuccess)
        assertEquals(PullResult.Superseded, source.pullSlice(token = previous))
        val reopened = (source.pullSlice() as Slice).token
        assertNotEquals(previous, reopened)
        assertNotEquals(previous.sequenceId, reopened.sequenceId)
        assertFalse(source.writeProperties(previous.playbackId, propertiesValues(1)))
        assertTrue(source.writeProperties(reopened.playbackId, propertiesValues(1)))

        source.closeAndWait()
    }

    @Test
    fun `analytics failure does not block replacement or release`() = runTest {
        val aPlayer = FakePlayer(8, 0)
        val a = TestPlayableItem(1) { aPlayer }
        val b = TestPlayableItem(2) { FakePlayer(8, 0) }
        val queue = queueOf(a, b)
        var analyticsCalls = 0
        val source = createSource(
            analytics = SourceAnalytics { _, _ ->
                ++analyticsCalls
                throw IllegalStateException("analytics failed")
            },
        )
        assertTrue(source.open(queue, a.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)

        assertTrue(source.navigate(1).getOrThrow())
        assertEquals(b.id, source.playbackSnapshot.item?.id)
        assertEquals(1, analyticsCalls)
        assertEquals(1, aPlayer.releases)
        assertEquals(1, a.releases)

        source.closeAndWait()
        assertEquals(2, analyticsCalls)
        assertEquals(1, b.releases)
    }

    @Test
    fun `seek positions a newly created renderer once`() = runTest {
        val player = FakePlayer(8)
        var first = true
        val item = TestPlayableItem(1) {
            if (first.also { first = false }) FakePlayer(0) else player
        }
        val source = createSource()
        val queue = queueOf(item)
        source.open(queue, item.id, TimeStamp.EMPTY).getOrThrow()
        assertTrue(source.pullSlice() is PullResult.Failed)

        val position = TimeStamp.fromSeconds(1)
        assertEquals(position, source.seek(source.token, position))
        assertEquals(1, player.positionWrites)
        assertEquals(position, (source.pullSlice() as Slice).start)

        source.closeAndWait()
        assertEquals(1, player.releases)
    }

    @Test
    fun `retirement failure leaves replacement playable`() = runTest {
        val oldPlayer = FakePlayer(8).apply { failOnRelease = true }
        val old = TestPlayableItem(1) { oldPlayer }
        val oldSource = itemSource(old).apply { failOnRelease = true }
        val oldQueue = queueWith(oldSource)
        val newPlayer = FakePlayer(8)
        val replacement = TestPlayableItem(2) { newPlayer }
        val newQueue = queueOf(replacement)
        val source = createSource()
        assertTrue(source.open(oldQueue, old.id).isSuccess)

        assertTrue(source.open(newQueue, replacement.id).isSuccess)
        assertEquals(replacement.id, source.playbackSnapshot.item?.id)
        assertTrue(source.pullSlice() is Slice)
        assertEquals(1, oldPlayer.releases)
        assertEquals(1, old.releases)
        runCurrent()
        assertEquals(1, oldSource.releases)

        source.closeAndWait()
        assertEquals(1, replacement.releases)
        assertEquals(1, newPlayer.releases)
    }

    @Test
    fun `detached metadata survives release`() = runTest {
        val item = TestPlayableItem(1) { FakePlayer(8, 0) }
        val queue = queueOf(item)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)
        val snapshot = source.playbackSnapshot

        source.closeAndWait()
        assertEquals(item.id, snapshot.item?.id)
        assertEquals("title1", snapshot.item?.track?.title)
        assertEquals("author1", snapshot.item?.properties?.getProperty(ModuleAttributes.AUTHOR, ""))
        assertEquals(123L, snapshot.item?.properties?.getProperty(ModuleAttributes.SIZE, 0L))
        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertEquals(item.id, source.playbackSnapshot.item?.id)
    }

    @Test
    fun `release during blocked render supersedes the pull and retires once`() = runTest {
        val player = FakePlayer(8, 8)
        val item = TestPlayableItem(1) { player }
        val feed = itemSource(item)
        val queue = queueWith(feed)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)
        val renderStarted = CountDownLatch(1)
        val allowRender = CountDownLatch(1)
        player.onRender = {
            renderStarted.countDown()
            check(allowRender.await(5, TimeUnit.SECONDS))
        }
        val pending = async(Dispatchers.Default) { source.pullSlice() }
        try {
            assertTrue(withContext(Dispatchers.IO) { renderStarted.await(5, TimeUnit.SECONDS) })
            source.release()
        } finally {
            allowRender.countDown()
        }
        assertEquals(PullResult.Superseded, pending.await())
        source.awaitRelease()
        runCurrent()
        assertEquals(1, player.releases)
        assertEquals(1, item.releases)
        assertEquals(1, feed.releases)
    }

    @Test
    fun `seek does not publish after release`() = runTest {
        val player = FakePlayer(8, 8)
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)
        val landing = TimeStamp.fromSeconds(3)
        player.onPositionSet = { source.release() }

        assertNull(source.seek(source.token, landing))

        assertEquals(PlaybackControl.State.STOPPED, source.playbackSnapshot.state)
        assertNotEquals(landing, source.playbackSnapshot.position)
        source.awaitRelease()
        assertEquals(1, player.releases)
    }

    @Test
    fun `failed seek keeps timeline and the announced renderer`() = runTest {
        val player = FakePlayer(8, 0)
        val item = TestPlayableItem(1) { player }
        val queue = queueOf(item)
        val source = createSource()
        assertTrue(source.open(queue, item.id).isSuccess)
        assertTrue(source.pullSlice() is Slice)
        val before = source.token
        player.onPositionSet = { error("seek failed") }

        assertNull(source.seek(source.token, TimeStamp.fromSeconds(1)))
        assertEquals(before, source.token)
        assertEquals(0, player.releases)

        player.onPositionSet = null
        assertEquals(TimeStamp.fromSeconds(1), source.seek(source.token, TimeStamp.fromSeconds(1)))
        source.closeAndWait()
        assertEquals(1, player.releases)
    }

    private fun TestScope.createSource(
        permissions: SourcePermissions = SourcePermissions { true },
        analytics: SourceAnalytics = SourceAnalytics { _, _ -> },
        spectrumBands: (Player.RunId, PcmSource.Token) -> Int = { _, _ -> 0 },
        noTracks: String = "No playable items",
    ) = Session(
        Frequency(SAMPLE_RATE),
        this,
        permissions,
        analytics,
        spectrumBands,
        loadDispatcher = UnconfinedTestDispatcher(testScheduler),
        openItem = loader::open,
        noTracks = noTracks,
    )

    private suspend fun Session.closeAndWait() {
        close()
    }

    private suspend fun Session.pullSlice(
        size: Int = 8,
        token: PcmSource.Token = pcmSource.token,
        run: Player.RunId = RUN,
    ): PullResult = pcmSource.pull(
        run,
        token,
        PcmBuffer.Slice(PcmBuffer(ShortArray(size)), SampleOffset(0), SamplesCount(size))
    )

    private fun TestScope.queueOf(vararg items: PlayableItem) = queueWith(itemSource(*items))

    private fun TestScope.queueWith(source: QueueSource, noTracks: String = "No playable items") =
        Queue(StandardTestDispatcher(testScheduler), noTracks) { source }

    private fun itemSource(vararg items: PlayableItem): TestSource {
        val order = items.map(loader::ref)
        return TestSource(order) { traversalOf(order.take(1)) }
    }

    private class TestSource(
        order: List<ItemRef> = emptyList(),
        private val openOrder: Order = Order { boundary, forward ->
            val candidates = if (forward) {
                order.dropWhile { it !== boundary }.drop(1)
            } else {
                order.takeWhile { it !== boundary }.asReversed()
            }
            traversalOf(candidates)
        },
        private val initial: () -> Traversal,
    ) : QueueSource {
        var failOnRelease = false
        var releases = 0

        override fun initial() = initial.invoke()
        override suspend fun captureOrder(anchor: ItemRef) = openOrder
        override suspend fun refresh(item: ItemRef) = item
        override fun cancel() = Unit

        override fun release() {
            ++releases
            check(!failOnRelease) { "source release failed" }
        }
    }

    private class TestTraversal(private val read: suspend () -> QueueResult) : Traversal {
        var releases = 0

        override suspend fun next() = read()

        override fun release() {
            ++releases
        }
    }

    private class TestPlayableItem(number: Int, private val players: () -> EnginePlayer,) :
        PlayableItem {
        override val id = Uri.parse("test://item/$number")
        override val track = Track(
            Identifier(id),
            "title$number",
            "author$number",
            TimeStamp.fromSeconds(1),
        )
        override val properties = TestProperties(
            mapOf(
                ModuleAttributes.TITLE to "title$number",
                ModuleAttributes.AUTHOR to "author$number",
                ModuleAttributes.SIZE to 123L,
            ),
        )
        var releases = 0

        override fun createPlayer(samplerate: Frequency) = players()

        override fun release() {
            ++releases
        }
    }

    private class TestProperties(private val values: Map<String, Any>,) : PropertiesAccessor {
        override fun getProperty(name: String, defVal: Long) = values[name] as? Long ?: defVal

        override fun getProperty(name: String, defVal: String) = values[name] as? String ?: defVal

        override fun getProperty(name: String, defVal: ByteArray?) = defVal
    }

    private class FakePlayer(counts: List<Int>, loops: MutableList<Long>? = null,) : EnginePlayer {
        constructor(vararg counts: Int) : this(counts.toList())

        private val counts = ArrayDeque(counts)
        private val loops = loops
        val values = mutableMapOf<String, Any>()
        var failProperty: String? = null
        var onRender: () -> Unit = {}
        var onPositionSet: (() -> Unit)? = null
        var primes = 0
        var renders = 0
        var failOnRelease = false
        var releases = 0
        var positionWrites = 0
        val captures = mutableListOf<Triple<Int, Int, Int>>()
        var spectrumLevel: Byte? = 1
        var failSpectrum = false
        var onSpectrum: () -> Unit = {}

        private var cursor = TimeStamp.EMPTY
        private var chunkStart = TimeStamp.EMPTY
        private var staged: Chunk? = null

        override var position: TimeStamp
            get() = chunkStart
            set(value) {
                ++positionWrites
                staged = null
                cursor = value
                chunkStart = value
                onPositionSet?.invoke()
            }
        override var renderedLoop = 0L

        private fun stage(): Boolean {
            if (staged != null) return true
            onRender()
            val requested = counts.removeFirstOrNull() ?: 0
            if (requested < 0) {
                throw IllegalStateException("render failed")
            }
            if (requested == 0) return false
            val loop = loops?.removeFirstOrNull() ?: 0L
            if (loop != renderedLoop) cursor = TimeStamp.EMPTY
            staged = Chunk(requested, cursor, loop)
            return true
        }

        private var lastRender: Pair<Int, Int>? = null

        override fun render(result: ShortArray, offset: Int, size: Int): Int {
            lastRender = null
            if (size == 0) {
                ++primes
                return if (stage()) checkNotNull(staged).let { it.size - it.consumed } else 0
            }
            ++renders
            if (!stage()) return 0
            val chunk = checkNotNull(staged)
            chunkStart = chunk.start
            renderedLoop = chunk.loop
            val count = minOf(chunk.size - chunk.consumed, size)
            repeat(count) { result[offset + it] = (chunk.consumed + it + 1).toShort() }
            chunk.consumed += count
            cursor = TimeStamp.fromMicroseconds(
                chunk.start.toMicroseconds() +
                    (chunk.consumed / 2).toLong() * 1_000_000L / SAMPLE_RATE
            )
            if (chunk.consumed == chunk.size) staged = null
            lastRender = offset to size
            return count
        }

        private class Chunk(val size: Int, val start: TimeStamp, val loop: Long) {
            var consumed = 0
        }

        override fun analyze(levels: ByteArray): Int {
            val (offset, size) = lastRender ?: return 0
            lastRender = null
            captures += Triple(offset, size, levels.size)
            onSpectrum()
            if (failSpectrum) return -1
            levels.fill(spectrumLevel ?: return 0)
            return levels.size
        }

        override val performance = 0
        override val progress = 0

        override fun getProperty(name: String, defVal: Long) = values[name] as? Long ?: defVal

        override fun getProperty(name: String, defVal: String) = values[name] as? String ?: defVal

        override fun getProperty(name: String, defVal: ByteArray?) = defVal

        override fun setProperty(name: String, value: Long) {
            check(name != failProperty) { "property setter failed" }
            values[name] = value
        }

        override fun setProperty(name: String, value: String) {
            values[name] = value
        }

        override fun release() {
            ++releases
            check(!failOnRelease) { "renderer release failed" }
        }
    }

    companion object {
        private val RUN = Player.RunId(1)
        private const val SAMPLE_RATE = 44_100

        private fun propertiesRequest(defaultMask: Long) =
            bundleOf(Properties.Core.CHANNELS_MASK to defaultMask)

        private fun propertiesValues(channelsMask: Long) = bundleOf(
            Properties.Core.CHANNELS_MASK to channelsMask,
        )

        private fun traversalOf(
            refs: List<ItemRef>,
            end: QueueResult = QueueResult.End,
        ): TestTraversal {
            val candidates = refs.iterator()
            return TestTraversal {
                if (candidates.hasNext()) QueueResult.Candidate(candidates.next()) else end
            }
        }
    }
}

internal class TestItemLoader {
    private val loads = ConcurrentHashMap<ItemRef, suspend () -> Result<PlayableItem?>>()

    fun ref(item: PlayableItem) = ref(item.id, item.track.dataId) { Result.success(item) }

    fun ref(
        uri: Uri,
        location: Identifier = Identifier(uri),
        load: suspend () -> Result<PlayableItem?>,
    ): ItemRef = object : ItemRef {
        override val id = uri
        override val dataId = location
    }.also { loads[it] = load }

    suspend fun open(ref: ItemRef) = loads.getValue(ref).invoke()
}
