package app.zxtune.fs.provider

import android.content.ContentResolver
import android.content.ContextWrapper
import android.database.ContentObserver
import android.database.MatrixCursor
import android.net.Uri
import androidx.core.net.toUri
import app.zxtune.assertThrows
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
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
