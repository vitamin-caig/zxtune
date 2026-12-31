package app.zxtune.fs.provider

import android.content.ContentResolver
import android.content.ContextWrapper
import android.database.ContentObserver
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.core.net.toUri
import app.zxtune.assertThrows
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VfsProviderClientTest {
    private val uri = "schema://host/path".toUri()
    private val listingUri = Query.forListing(uri).providerUri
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
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun `null primary search response does not fail the callback`() = runTest {
        VfsProviderClient(context).search(uri, "track", callback)
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun `search polls only its own notification URI and uses the content projection`() = runTest {
        val requests = mutableListOf<Uri>()
        lateinit var observer: ContentObserver
        var polls = 0
        resolver.stub {
            on { registerContentObserver(any(), eq(false), any()) } doAnswer {
                requests += it.getArgument<Uri>(0)
                observer = it.getArgument(2)
            }
            on {
                query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
            } doAnswer {
                val request = it.getArgument<Uri>(0)
                assertEquals(requests.last(), request)
                val projection = it.getArgument<Array<String>?>(1)
                if (projection == null) {
                    val other = Query.forSearch(uri, "track").withClientId("other").providerUri
                    observer.onChange(false, other)
                    observer.onChange(false, request)
                } else {
                    assertArrayEquals(Schema.Content.COLUMNS, projection)
                    ++polls
                }
                null
            }
        }
        val client = VfsProviderClient(context)
        repeat(2) { client.search(uri, "track", callback) }
        assertEquals(2, polls)
        assertEquals(2, requests.distinct().size)
        assertEquals(listOf("track", "track"), requests.map { Query.parse(it).searchQuery })
    }

    @Test
    fun `search delivers the in flight observer batch before the final batch`() = runTest {
        val first = Schema.Content.File(uri, "first", "", null, "", Schema.Content.File.Type.TRACK)
        val last = first.copy(name = "last")
        val deliveryStarted = CountDownLatch(1)
        val releaseDelivery = CountDownLatch(1)
        val primaryClosed = CompletableDeferred<Unit>()
        lateinit var observer: ContentObserver
        resolver.stub {
            on { registerContentObserver(any(), eq(false), any()) } doAnswer {
                observer = it.getArgument(2)
            }
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    val projection = it.getArgument<Array<String>?>(1)
                    if (projection == null) {
                        observer.onChange(false, it.getArgument<Uri>(0))
                        assertTrue(deliveryStarted.await(5, TimeUnit.SECONDS))
                        object : MatrixCursor(Schema.Content.COLUMNS, 1) {
                            override fun close() {
                                super.close()
                                primaryClosed.complete(Unit)
                            }
                        }.apply { addRow(last.serialize()) }
                    } else {
                        MatrixCursor(Schema.Content.COLUMNS, 1).apply { addRow(first.serialize()) }
                    }
                }
        }
        callback.stub {
            on { onFile(first) } doAnswer {
                deliveryStarted.countDown()
                assertTrue(releaseDelivery.await(5, TimeUnit.SECONDS))
            }
        }
        val search = launch { VfsProviderClient(context).search(uri, "track", callback) }
        try {
            primaryClosed.await()
            assertFalse(search.isCompleted)
            verify(callback, never()).onFile(last)
        } finally {
            releaseDelivery.countDown()
        }
        search.join()
        inOrder(callback) {
            verify(callback).onFile(first)
            verify(callback).onFile(last)
        }
        verifyNoMoreInteractions(callback)
    }

    @Test
    fun `cancelled search drain prevents final delivery`() = runTest {
        val row = Schema.Content.File(uri, "last", "", null, "", Schema.Content.File.Type.TRACK)
        val primaryCancelled = CountDownLatch(1)
        lateinit var observer: ContentObserver
        resolver.stub {
            on { registerContentObserver(any(), eq(false), any()) } doAnswer {
                observer = it.getArgument(2)
            }
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    if (it.getArgument<Array<String>?>(1) != null) {
                        throw OperationCanceledException()
                    }
                    it.getArgument<CancellationSignal>(5).setOnCancelListener {
                        primaryCancelled.countDown()
                    }
                    observer.onChange(false, it.getArgument<Uri>(0))
                    assertTrue(
                        "Drain cancellation must signal the held primary",
                        primaryCancelled.await(5, TimeUnit.SECONDS)
                    )
                    MatrixCursor(Schema.Content.COLUMNS, 1).apply { addRow(row.serialize()) }
                }
        }
        assertThrows<CancellationException> {
            VfsProviderClient(context).search(uri, "track", callback)
        }
        verifyNoMoreInteractions(callback)
        verify(resolver).unregisterContentObserver(observer)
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
                                        Query.forListing(uri).withClientId("other").providerUri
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
