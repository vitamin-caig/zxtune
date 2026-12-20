package app.zxtune.playback.service

import android.net.Uri
import app.zxtune.core.Identifier
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.sound.Frequency
import app.zxtune.use
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class QueueTest {
    @Test
    fun `selection resolves only on demand and ends after the requested reference`() = runTest {
        val source = TestSource(ref(1).id)
        Queue(StandardTestDispatcher(testScheduler), "No tracks found") { source }.use {
            select(ref(1).id).getOrThrow().release()
            runCurrent()
            assertEquals(0, source.reads)
            select(ref(1).id).getOrThrow().use {
                assertEquals(ref(1).id, nextItem().getOrThrow()?.id)
                assertNull(nextItem().getOrThrow())
                assertTrue(nextItem().isClosed)
            }
        }
    }

    @Test
    fun `fresh forward channels are independent and backward is nearest first`() = runTest {
        testQueue(StandardTestDispatcher(testScheduler)).use {
            select(ref(0).id).getOrThrow().release()
            forward(ref(0)).getOrThrow().use {
                assertEquals(ref(1).id, nextItem().getOrThrow()?.id)
                forward(ref(0)).getOrThrow().use {
                    assertEquals(ref(1).id, nextItem().getOrThrow()?.id)
                    assertEquals(ref(2).id, nextItem().getOrThrow()?.id)
                }
                assertEquals(ref(2).id, nextItem().getOrThrow()?.id)
                assertNull(nextItem().getOrThrow())
            }
            backward(ref(2)).getOrThrow().use {
                assertEquals(ref(1).id, nextItem().getOrThrow()?.id)
                assertEquals(ref(0).id, nextItem().getOrThrow()?.id)
                assertNull(nextItem().getOrThrow())
            }
        }
    }

    @Test
    fun `resolution failure closes the stream with its cause`() = runTest {
        testQueue(StandardTestDispatcher(testScheduler), failAt = 2).use {
            select(ref(0).id).getOrThrow().release()
            forward(ref(0)).getOrThrow().use {
                assertEquals(ref(1).id, nextItem().getOrThrow()?.id)
                assertTrue(nextItem().exceptionOrNull() is IOException)
            }
        }
    }

    @Test
    fun `release does not wait for inline source creation`() = runTest {
        val started = CompletableDeferred<Unit>()
        val unblock = CountDownLatch(1)
        val creationFinished = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val queue = Queue(Dispatchers.Unconfined, "No tracks found") {
            started.complete(Unit)
            try {
                check(unblock.await(10, TimeUnit.SECONDS))
            } finally {
                creationFinished.complete(Unit)
            }
            object : QueueSource {
                override fun initial(): Traversal = error("Unexpected resolution")
                override suspend fun captureOrder(anchor: ItemRef) = error("Unexpected order")
                override fun release() {
                    released.complete(Unit)
                }
            }
        }
        val selected = async(Dispatchers.IO) { queue.select(ref(0).id) }
        try {
            started.await()
            queue.release()
            assertFalse(creationFinished.isCompleted)
        } finally {
            unblock.countDown()
            queue.release()
        }
        assertTrue(selected.await().exceptionOrNull() is CancellationException)
        released.await()
    }

    @Test
    fun `cancelled module open keeps the shared slot until physical work returns`() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val slot = Mutex()
        val running = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val late = mock<PlayableItem>()
        val session = Session(
            Frequency(44100),
            this,
            { true },
            { _, _ -> },
            loadSlot = slot,
            loadDispatcher = io,
            openItem = {
                running.complete(Unit)
                withContext(NonCancellable) { unblock.await() }
                Result.success(late)
            }
        )
        val replacement = testQueue(io, slot = slot)
        try {
            val selected = async { session.open(testQueue(io, slot = slot), ref(0).id) }
            running.await()
            selected.cancelAndJoin()
            val next = async {
                replacement.select(ref(1).id).getOrThrow().use { nextItem().getOrThrow() }
            }
            runCurrent()
            assertFalse(next.isCompleted)

            unblock.complete(Unit)
            assertEquals(ref(1).id, next.await()?.id)
            verify(late).release()
        } finally {
            unblock.complete(Unit)
            replacement.release()
            session.close()
        }
    }

    private fun testQueue(io: CoroutineDispatcher, failAt: Int? = null, slot: Mutex = Mutex(),) =
        Queue(io, "No tracks found", slot) { TestSource(it, failAt) }

    private class TestSource(private val uri: Uri, private val failAt: Int? = null) : QueueSource {
        var reads = 0
            private set

        override fun initial() = traversal(index(uri)..index(uri))

        override suspend fun captureOrder(anchor: ItemRef) = Order { boundary, forward ->
            val index = index(boundary.id)
            traversal(if (forward) index + 1..2 else index - 1 downTo 0)
        }

        override fun release() = Unit

        private fun traversal(indices: IntProgression): Traversal {
            val cursor = indices.iterator()
            return Traversal {
                ++reads
                if (!cursor.hasNext()) return@Traversal QueueResult.End
                val index = cursor.next()
                if (index == failAt) {
                    QueueResult.Failed(IOException("resolve $index"))
                } else {
                    QueueResult.Candidate(ref(index))
                }
            }
        }
    }

    companion object {
        private fun index(uri: Uri) = checkNotNull(uri.lastPathSegment).toInt()
        private fun ref(index: Int) = FileRef(Identifier(Uri.parse("file:///$index")))
    }
}
