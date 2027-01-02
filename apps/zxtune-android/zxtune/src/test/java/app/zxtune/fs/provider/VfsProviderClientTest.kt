package app.zxtune.fs.provider

import android.content.ContentResolver
import android.content.ContextWrapper
import android.database.ContentObserver
import android.database.MatrixCursor
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import androidx.core.net.toUri
import app.zxtune.assertThrows
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VfsProviderClientTest {
    private val uri = "schema://host/path".toUri()
    private val listingUri = Query.listingUriFor(uri)
    private val resolver = mock<ContentResolver>()
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getContentResolver() = resolver
    }
    private val callback = mock<VfsProviderClient.ListingCallback>()

    @Test
    fun `null primary resolve and listing responses are IO failures`() = runTest {
        val client = VfsProviderClient(context)
        assertThrows<IOException> { client.resolve(uri, callback) }
        assertThrows<IOException> { client.list(uri, callback) }
        assertThrows<IOException> { client.resolveResult(uri) }
        assertThrows<IOException> { client.listResult(uri) }
        verifyNoMoreInteractions(callback)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `notification during a read wakes search and completion keeps the attachment`() = runTest {
        val hit = Schema.Content.File(
            uri,
            "hit",
            "",
            null,
            "",
            Schema.Content.File.Type.UNKNOWN
        )
        lateinit var token: Bundle
        val pageUri = Query.searchSessionUri(SESSION)
        val detached = AtomicReference<Bundle?>()
        val observer = AtomicReference<ContentObserver>()
        var reads = 0
        resolver.stub {
            on { registerContentObserver(eq(pageUri), eq(false), any()) }
                .doAnswer { observer.set(it.getArgument(2)) }
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                searchToken(it.getArgument(3)).also { reply -> token = reply }
            }
            on { call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any()) } doAnswer {
                detached.set(it.getArgument(3))
                Bundle()
            }
            on {
                query(
                    argThat<Uri> { path == pageUri.path },
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    any()
                )
            } doAnswer {
                val request = it.getArgument<Uri>(0)
                assertEquals(
                    token.getString(SearchSessionPort.ATTACHMENT),
                    request.getQueryParameter(SearchSessionPort.ATTACHMENT)
                )
                if (++reads == 1) {
                    requireNotNull(observer.get()).onChange(false, pageUri)
                    object : MatrixCursor(Schema.Content.COLUMNS) {
                        override fun getExtras() = Bundle().apply {
                            putBoolean(SearchSessionPort.RUNNING, true)
                        }
                    }
                } else {
                    MatrixCursor(Schema.Content.COLUMNS).apply { addRow(hit.serialize()) }
                }
            }
            on {
                query(
                    eq(Query.resultOnly(Query.resolveUriFor(uri))),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    any()
                )
            } doAnswer {
                assertEquals(token, detached.get())
                MatrixCursor(Schema.Content.COLUMNS).apply { addRow(hit.serialize()) }
            }
            on {
                query(
                    argThat<Uri> { path == listingUri.path },
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    any()
                )
            } doAnswer {
                assertEquals(token, detached.get())
                MatrixCursor(Schema.Content.COLUMNS).apply { addRow(hit.serialize()) }
            }
        }
        val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        val search = client.attachSearch(uri, "hit")
        val collection = async { search.pages().toList() }
        runCurrent()
        assertTrue(collection.isCompleted)
        assertEquals(
            listOf(SearchSessions.Page(0, listOf(hit), SearchSessions.Status.Complete)),
            collection.await()
        )
        assertNull(detached.get())
        client.list(uri, callback)
        verify(callback).onFile(hit)
        assertEquals(token, detached.getAndSet(null))
        client.attachSearch(uri, "hit")
        assertEquals(listOf(hit), client.resolveResult(uri))
        assertEquals(token, detached.get())
    }

    @Test
    fun `cancellation before dispatched search IPC preserves the lease`() = runTest {
        resolver.stub {
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                searchToken(it.getArgument(3))
            }
        }
        val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        client.attachSearch(uri, "original")
        launch(start = CoroutineStart.UNDISPATCHED) { client.attachSearch(uri, "new") }.apply {
            cancel()
            join()
        }
        launch(start = CoroutineStart.UNDISPATCHED) { client.list(uri, callback) }.apply {
            cancel()
            join()
        }
        verify(resolver).call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any())
        verify(resolver, never()).call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `lost or invalid attach reply cleans up the exact committed attempt`() = runTest {
        val sessions = SearchSessions(this) { _, _ -> }
        SearchSessionPort(sessions).use { port ->
            var token: Bundle? = null
            resolver.stub {
                on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                    token = port.call(SearchSessionPort.ATTACH, it.getArgument(3))
                    when (it.getArgument<Bundle>(3).getString(SearchSessionPort.QUERY)) {
                        "lost" -> null

                        "invalid" -> Bundle()

                        "mismatch" -> Bundle(requireNotNull(token)).apply {
                            putString(SearchSessionPort.ATTACHMENT, "wrong")
                        }

                        "malformed" -> Bundle(requireNotNull(token)).apply {
                            putString(SearchSessionPort.SESSION, "bad/session")
                        }

                        else -> throw BadParcelableException("invalid reply")
                    }
                }
                on { call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any()) } doAnswer {
                    port.call(SearchSessionPort.DETACH, it.getArgument(3))
                }
            }
            val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
            for (query in listOf("lost", "invalid", "mismatch", "malformed", "parcel")) {
                assertThrows<IOException> { client.attachSearch(uri, query) }
                runCurrent()
                val old = requireNotNull(token)
                val next = sessions.attach("another", SearchSessions.Key(uri, query))
                assertFalse(next.sessionId == old.getString(SearchSessionPort.SESSION))
            }
        }
    }

    @Test
    fun `committed replacement with no reply invalidates previous client handle`() = runTest {
        SearchSessionPort(SearchSessions(this) { _, _ -> }).use { port ->
            resolver.stub {
                on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                    val request = it.getArgument<Bundle>(3)
                    port.call(SearchSessionPort.ATTACH, request).takeIf {
                        request.getString(SearchSessionPort.QUERY) == "original"
                    }
                }
                on { call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any()) } doAnswer {
                    port.call(SearchSessionPort.DETACH, it.getArgument(3))
                }
            }
            val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
            val previous = client.attachSearch(uri, "original")
            assertThrows<IOException> { client.attachSearch(uri, "replacement") }
            assertNull(previous.read(0))
            verify(
                resolver,
                never()
            ).query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `terminal detach retries an unacknowledged exact token after replacement`() = runTest {
        lateinit var token: Bundle
        lateinit var replacement: Bundle
        resolver.stub {
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                val request = it.getArgument<Bundle>(3)
                if (request.getString(SearchSessionPort.QUERY) == "hit") {
                    searchToken(request).also { reply -> token = reply }
                } else {
                    searchToken(request, REPLACEMENT).also { reply -> replacement = reply }
                }
            }
            val attempts = AtomicInteger()
            on { call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any()) } doAnswer {
                assertEquals(token, it.getArgument<Bundle>(3))
                when (attempts.incrementAndGet()) {
                    1 -> null
                    2 -> throw IllegalArgumentException("Provider unavailable")
                    else -> Bundle()
                }
            }
        }
        val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        val attachment = client.attachSearch(uri, "hit")
        attachment.detach()
        client.attachSearch(uri, "new")
        advanceTimeBy(300)
        runCurrent()
        verify(resolver, times(3))
            .call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), eq(token))
        verify(resolver, never())
            .call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), eq(replacement))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `idle search detects a lost session without a notification`() = runTest {
        var available = true
        val observer = AtomicReference<ContentObserver>()
        resolver.stub {
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                searchToken(it.getArgument(3))
            }
            on { registerContentObserver(eq(Query.searchSessionUri(SESSION)), eq(false), any()) }
                .doAnswer { observer.set(it.getArgument(2)) }
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    if (available) {
                        object : MatrixCursor(Schema.Content.COLUMNS) {
                            override fun getExtras() = Bundle().apply {
                                putBoolean(SearchSessionPort.RUNNING, true)
                            }
                        }
                    } else {
                        null
                    }
                }
        }
        val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        val attachment = client.attachSearch(uri, "hit")
        val collector = async { assertThrows<IOException> { attachment.pages().toList() } }
        runCurrent()
        assertFalse(collector.isCompleted)
        available = false
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(collector.isCompleted)
        collector.await()
        verify(resolver).unregisterContentObserver(requireNotNull(observer.get()))
    }

    private fun searchToken(request: Bundle, id: String = SESSION) = Bundle().apply {
        putString(SearchSessionPort.CLIENT, request.getString(SearchSessionPort.CLIENT))
        putString(SearchSessionPort.SESSION, id)
        putString(SearchSessionPort.ATTACHMENT, request.getString(SearchSessionPort.ATTACHMENT))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `replacement wakes idle collector and stale detach keeps new search`() = runTest {
        val firstRead = CompletableDeferred<Unit>()
        val detached = AtomicReference<Bundle?>()
        lateinit var replacement: Bundle
        resolver.stub {
            on { call(any<Uri>(), eq(SearchSessionPort.ATTACH), anyOrNull(), any()) } doAnswer {
                val request = it.getArgument<Bundle>(3)
                if (request.getString(SearchSessionPort.QUERY) == "old") {
                    searchToken(request)
                } else {
                    searchToken(request, REPLACEMENT).also { reply -> replacement = reply }
                }
            }
            on { call(any<Uri>(), eq(SearchSessionPort.DETACH), anyOrNull(), any()) } doAnswer {
                detached.set(it.getArgument(3))
                Bundle()
            }
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    firstRead.complete(Unit)
                    object : MatrixCursor(Schema.Content.COLUMNS) {
                        override fun getExtras() = Bundle().apply {
                            putBoolean(SearchSessionPort.RUNNING, true)
                        }
                    }
                }
        }
        val client = VfsProviderClient(context, StandardTestDispatcher(testScheduler))
        val old = client.attachSearch(uri, "old")
        launch {
            currentCoroutineContext().cancel()
            assertThrows<CancellationException> { client.attachSearch(uri, "cancelled") }
            assertThrows<CancellationException> { client.list(uri, callback) }
        }.join()
        val collection = async { assertThrows<IOException> { old.pages().toList() } }
        firstRead.await()
        val current = client.attachSearch(uri, "new")
        assertEquals(REPLACEMENT, current.sessionId)
        collection.await()
        old.detach()
        assertNull(detached.get())
        current.detach()
        runCurrent()
        assertEquals(replacement, detached.get())
    }

    private companion object {
        const val SESSION = "00000000-0000-0000-0000-000000000001"
        const val REPLACEMENT = "00000000-0000-0000-0000-000000000002"
    }

    @Test
    fun `null primary search response does not fail the callback`() = runTest {
        VfsProviderClient(context).search(uri, "track", callback)
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun `list observer null refresh does not fail callback or primary result`() {
        val observerError = AtomicReference<Throwable?>()
        val mainResult = Schema.Content.Dir(uri, "dir", "description", null, false)
        val mainCursor = MatrixCursor(Schema.Content.COLUMNS, 1).apply {
            addRow(mainResult.serialize())
        }
        val queries = AtomicInteger()
        val observer = AtomicReference<ContentObserver?>()
        val observedUri = AtomicReference<Uri?>()
        resolver.stub {
            on { registerContentObserver(any(), eq(false), any()) } doAnswer {
                observedUri.set(it.getArgument(0))
                observer.set(it.getArgument(2))
                Unit
            }
            on {
                query(
                    any(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    any()
                )
            } doAnswer {
                val requestUri = requireNotNull(observedUri.get())
                assertEquals(requestUri, it.getArgument<Uri>(0))
                assertEquals(listingUri, requestUri.buildUpon().clearQuery().build())
                val projection = it.getArgument<Array<String>?>(1)
                when (queries.incrementAndGet()) {
                    1 -> {
                        assertNull("Primary query must request content", projection)
                        // Observer refresh runs on its own thread while primary query is active.
                        val observerThread = Thread {
                            observerError.set(
                                runCatching {
                                    val registered = requireNotNull(observer.get())
                                    registered.onChange(
                                        false,
                                        Query.withClientId(listingUri, "other")
                                    )
                                    registered.onChange(false, requestUri)
                                }.exceptionOrNull()
                            )
                        }
                        observerThread.start()
                        observerThread.join(5000)
                        assertFalse("Observer callback did not complete", observerThread.isAlive)
                        mainCursor
                    }

                    else -> {
                        assertArrayEquals(
                            "Observer refresh must request status only",
                            Schema.Status.COLUMNS,
                            projection
                        )
                        null
                    }
                }
            }
            on { unregisterContentObserver(any()) } doReturn Unit
        }

        runBlocking {
            VfsProviderClient(context).list(uri, callback)
        }

        assertEquals(2, queries.get())
        verify(resolver).unregisterContentObserver(eq(requireNotNull(observer.get())))
        verify(callback).onDir(mainResult)
        verifyNoMoreInteractions(callback)
        assertNull("Observer refresh failure escaped callback", observerError.get())
    }
}
