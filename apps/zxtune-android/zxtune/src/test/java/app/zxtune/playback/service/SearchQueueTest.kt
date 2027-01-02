package app.zxtune.playback.service

import android.content.ContentResolver
import android.content.ContextWrapper
import android.net.Uri
import app.zxtune.fs.provider.Schema.Content.File
import app.zxtune.fs.provider.SearchSessionPort
import app.zxtune.fs.provider.SearchSessions
import app.zxtune.fs.provider.SearchSessions.Page
import app.zxtune.fs.provider.SearchSessions.Status
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.SearchSelection
import app.zxtune.playback.service.QueueSource.QueueResult
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchQueueTest {
    private val directory = Uri.parse("test:/dir")
    private val selection = SearchSelection(directory, "query", "original", 2)
    private val selected = file("duplicate")

    @Test
    fun `provider acquisition failure still offers the selected URI alone`() = runTest {
        val resolver = mock<ContentResolver> {
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) }
                .doThrow(IllegalArgumentException("Provider unavailable"))
        }
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getContentResolver() = resolver
        }
        val vfs = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        val source = SearchQueue(vfs, selected.uri, selection)
        val initial = source.initial()
        val item = (initial.next() as QueueResult.Candidate).ref
        assertEquals(selected.uri, item.id)
        assertEquals(QueueResult.End, initial.next())
        assertEquals(QueueResult.End, source.captureOrder(item).open(item, true).next())
        verify(resolver, never()).call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any())
    }

    @Test
    fun `same session navigates by occurrence and skips a known archive`() = runTest {
        val before = file("before")
        val after = file("after")
        val archive = file("archive", File.Type.ARCHIVE)
        val lease = lease("original", listOf(selected, before, selected, archive, after))
        val source = source(lease)
        val first = (source.initial().next() as QueueResult.Candidate).ref
        val order = source.captureOrder(first)
        assertEquals(before.uri, (order.open(first, false).next() as QueueResult.Candidate).ref.id)
        val next = (order.open(first, true).next() as QueueResult.Candidate).ref
        assertEquals(after.uri, next.id)
        assertFalse((next as FileRef).direct)
        source.closeSource()
        verifyBlocking(lease) { detach() }
    }

    @Test
    fun `stale session plays selection and anchors by URI rather than old offset`() = runTest {
        val next = file("next")
        val source = source(lease("new", listOf(selected, next, selected)))
        val first = (source.initial().next() as QueueResult.Candidate).ref
        assertEquals(selected.uri, first.id)
        val candidate = source.captureOrder(first).open(first, true).next() as QueueResult.Candidate
        assertEquals(next.uri, candidate.ref.id)
        val order = source.captureOrder(first)
        val previous = (order.open(candidate.ref, false).next() as QueueResult.Candidate).ref
        val duplicate = (order.open(candidate.ref, true).next() as QueueResult.Candidate).ref
        assertTrue(first.sameOccurrence(previous))
        assertFalse(first.sameOccurrence(duplicate))
        source.closeSource()
    }

    @Test
    fun `stale anchor scan releases the load slot between full pages`() = runTest {
        val size = SearchSessions.MAX_PAGE_SIZE
        val slot = Mutex()
        val otherLoad = CompletableDeferred<Unit>()
        val next = file("next")
        val other = file("other")
        val lease = mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn "replacement"
            on { read(0) } doAnswer {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    slot.withLock { otherLoad.complete(Unit) }
                }
                Page(0, List(size) { other }, Status.Running)
            }
            on { read(size) } doAnswer {
                assertTrue(otherLoad.isCompleted)
                Page(size, listOf(selected, next), Status.Complete)
            }
        }
        val queue =
            Queue(StandardTestDispatcher(testScheduler), "No tracks", slot) { source(lease) }
        try {
            val first =
                checkNotNull(queue.select(selected.uri).getOrThrow().nextItem().getOrThrow())
            val result = queue.forward(first).getOrThrow().nextItem().getOrThrow()
            assertEquals(next.uri, result?.id)
        } finally {
            queue.release()
        }
    }

    @Test
    fun `manual next refreshes once after a rejected hit without waiting`() = runTest {
        val rejected = file("rejected")
        val appended = file("appended")
        val lease = mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn "original"
            on { read(2) } doReturn Page(2, listOf(selected, rejected), Status.Running)
            on { read(4) } doReturn Page(4, listOf(appended), Status.Running)
        }
        val queue = Queue(StandardTestDispatcher(testScheduler), "No tracks") { source(lease) }
        try {
            val first =
                checkNotNull(queue.select(selected.uri).getOrThrow().nextItem().getOrThrow())
            val next = queue.forward(first).getOrThrow()
            assertEquals(rejected.uri, next.nextItem().getOrThrow()?.id)
            assertEquals(appended.uri, next.nextItem().getOrThrow()?.id)
            verifyBlocking(lease, never()) { pages(4) }
        } finally {
            queue.release()
        }
    }

    @Test
    fun `asking again after the last offered hit uses the probe page status`() = runTest {
        val after = file("after")
        val lease = mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn "original"
            on { read(2) } doReturn Page(2, listOf(selected), Status.Running)
            on { pages(3) } doReturn flow { emit(Page(3, listOf(after), Status.Complete)) }
        }
        val queue = Queue(StandardTestDispatcher(testScheduler), "No tracks") { source(lease) }
        try {
            val first =
                checkNotNull(queue.select(selected.uri).getOrThrow().nextItem().getOrThrow())
            val next = queue.forward(first, tailWait = 750.milliseconds).getOrThrow()
            assertEquals(after.uri, next.nextItem().getOrThrow()?.id)
            assertNull(next.nextItem().getOrThrow())
            verifyBlocking(lease, never()) { read(4) }
        } finally {
            queue.release()
        }
    }

    @Test
    fun `terminal tail probe containing only an archive does not read again`() = runTest {
        val archive = file("archive", File.Type.ARCHIVE)
        val lease = mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn "original"
            on { read(2) } doReturn Page(2, listOf(selected), Status.Running)
            on { read(3) } doReturn Page(3, emptyList(), Status.Running)
            on { pages(3) } doReturn flow { emit(Page(3, listOf(archive), Status.Complete)) }
        }
        val queue = Queue(StandardTestDispatcher(testScheduler), "No tracks") { source(lease) }
        try {
            val first =
                checkNotNull(queue.select(selected.uri).getOrThrow().nextItem().getOrThrow())
            val next = queue.forward(first, tailWait = 750.milliseconds).getOrThrow()
            assertNull(next.nextItem().getOrThrow())
            verifyBlocking(lease, never()) { read(4) }
        } finally {
            queue.release()
        }
    }

    @Test
    fun `automatic tail settles even if the outstanding probe cannot be cancelled`() = runTest {
        val finishProbe = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val hits = listOf(file("before"), file("other"), selected)
        val archives = List(SearchSessions.MAX_PAGE_SIZE) { file("archive", File.Type.ARCHIVE) }
        val tail = 3 + archives.size
        val lease = mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn "original"
            on { read(any()) } doAnswer {
                val offset = it.getArgument<Int>(0)
                Page(offset, hits.drop(offset), Status.Running)
            }
            on { pages(3) } doReturn flow { emit(Page(3, archives, Status.Running)) }
            on { pages(tail) } doReturn flow {
                withContext(NonCancellable) {
                    entered.complete(Unit)
                    finishProbe.await()
                }
                emit(Page(tail, emptyList(), Status.Complete))
            }
        }
        val queue = Queue(StandardTestDispatcher(testScheduler), "No tracks") { source(lease) }
        try {
            val first =
                checkNotNull(queue.select(selected.uri).getOrThrow().nextItem().getOrThrow())
            val stream = queue.forward(first, tailWait = 750.milliseconds).getOrThrow()
            val next = async { stream.nextItem().getOrThrow() }
            entered.await()
            advanceTimeBy(750)
            runCurrent()
            assertTrue(next.isCompleted)
            assertNull(next.await())
            verifyBlocking(lease, never()) { read(tail) }
            queue.release()
            runCurrent()
            verifyBlocking(lease, times(1)) { detach() }
        } finally {
            queue.release()
            finishProbe.complete(Unit)
        }
    }

    @Test
    fun `automatic live tail wait does not block previous and manual next does not wait`() =
        runTest {
            val before = file("before")
            val after = file("late")
            val hits = mutableListOf(before, before, selected)
            val waiting = CompletableDeferred<Unit>()
            val updated = CompletableDeferred<Unit>()
            val lease = mock<VfsProviderClient.SearchAttachment> {
                on { sessionId } doReturn "original"
                on { read(any()) } doAnswer {
                    val offset = it.getArgument<Int>(0)
                    Page(offset, hits.drop(offset), Status.Running)
                }
                on { pages(3) } doReturn flow {
                    waiting.complete(Unit)
                    updated.await()
                    emit(Page(3, listOf(after), Status.Running))
                }
            }
            val queue = Queue(StandardTestDispatcher(testScheduler), "No tracks") { source(lease) }
            try {
                val initial = queue.select(selected.uri).getOrThrow()
                val first = checkNotNull(initial.nextItem().getOrThrow())
                initial.release()
                assertNull(queue.forward(first).getOrThrow().nextItem().getOrThrow())
                assertFalse(waiting.isCompleted)
                val automatic = queue.forward(first, tailWait = 750.milliseconds).getOrThrow()
                val result = async { automatic.nextItem().getOrThrow() }
                waiting.await()
                val previous = queue.backward(first).getOrThrow().nextItem().getOrThrow()
                assertEquals(before.uri, previous?.id)
                assertFalse(result.isCompleted)
                hits.add(after)
                updated.complete(Unit)
                assertEquals(after.uri, result.await()?.id)
                verifyBlocking(lease, times(1)) { read(3) }
            } finally {
                queue.release()
            }
            runCurrent()
            verifyBlocking(lease) { detach() }
        }

    private fun source(lease: VfsProviderClient.SearchAttachment): SearchQueue {
        val client = mock<VfsProviderClient> {
            on { attachSearch(directory, selection.query) } doReturn lease
        }
        return SearchQueue(client, selected.uri, selection)
    }

    private fun lease(session: String, hits: List<File>) =
        mock<VfsProviderClient.SearchAttachment> {
            on { sessionId } doReturn session
            on { read(any()) } doAnswer {
                val offset = it.getArgument<Int>(0)
                Page(offset, hits.drop(offset), Status.Complete)
            }
        }

    private fun file(name: String, type: File.Type = File.Type.TRACK) =
        File(Uri.parse("$directory/$name"), name, "", null, "", type)
}
