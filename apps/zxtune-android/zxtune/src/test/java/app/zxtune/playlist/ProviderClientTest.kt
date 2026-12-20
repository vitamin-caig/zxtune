package app.zxtune.playlist

import android.content.ContentResolver
import android.content.ContentValues
import android.database.ContentObserver
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.OperationCanceledException
import app.zxtune.TimeStamp
import app.zxtune.assertThrows
import app.zxtune.core.Identifier
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ProviderClientTest {

    private val dispatcher = StandardTestDispatcher()
    private val resolver = mock<ContentResolver>()

    @Before
    fun setUp() = reset(resolver)

    @After
    fun tearDown() = verifyNoMoreInteractions(resolver)

    @Test
    fun observeContent() = runTest {
        lateinit var observer: ContentObserver
        resolver.stub {
            on { registerContentObserver(any(), any(), any()) } doAnswer {
                observer = it.getArgument(2)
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
            } doReturn mock()
        }
        launch {
            ProviderClient(resolver, dispatcher).observeContent().collectIndexed { index, _ ->
                if (index == 9) {
                    cancel()
                } else {
                    observer.onChange(false)
                }
            }
        }.join()

        inOrder(resolver) {
            verify(resolver).registerContentObserver(PlaylistQuery.ALL, true, observer)
            verify(resolver, times(10)).query(
                eq(PlaylistQuery.ALL),
                eq(null),
                eq(null),
                eq(null),
                eq(null),
                any()
            )
            verify(resolver).unregisterContentObserver(observer)
        }
    }

    @Test
    fun query() = runTest {
        // _id, pos, location, author, title, duration, properties
        val columns = Database.Tables.Playlist.Fields.values().map { it.toString() }.toTypedArray()
        val content = MatrixCursor(columns, 1).apply {
            addRow(
                arrayOf(
                    123,
                    0,
                    "scheme://host/path#fragment",
                    "author",
                    "title",
                    123456L,
                    byteArrayOf()
                )
            )
            addRow(arrayOf(124, 1, "file:///untitled", null, null, 1000L, null))
        }
        lateinit var signal: CancellationSignal
        resolver.stub {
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
                signal = it.getArgument(5)
                content
            }
        }
        requireNotNull(ProviderClient(resolver, dispatcher).queryContent()).run {
            assertEquals(2, size)
            get(0).run {
                assertEquals(123, id)
                assertEquals(
                    Identifier.parse("scheme://host/path#fragment"),
                    location
                )
                assertEquals("author", author)
                assertEquals("title", title)
                assertEquals(TimeStamp.fromMilliseconds(123456), duration)
            }
            assertEquals("", get(1).title)
            assertEquals("", get(1).author)
        }
        verify(resolver).query(PlaylistQuery.ALL, null, null, null, null, signal)
    }

    @Test
    fun `cancelling a snapshot stops conversion before the next row`() = runTest {
        val columns = Database.Tables.Playlist.Fields.values().map { it.name }.toTypedArray()
        lateinit var cancelRead: () -> Unit
        var visited = 0
        val content = object : MatrixCursor(columns) {
            override fun onMove(oldPosition: Int, newPosition: Int): Boolean {
                ++visited
                return super.onMove(oldPosition, newPosition)
            }

            override fun getLong(column: Int): Long {
                if (column == Database.Tables.Playlist.Fields.duration.ordinal) cancelRead()
                return super.getLong(column)
            }
        }.apply {
            repeat(2) { addRow(arrayOf(it, it, "file:///$it", null, null, 1000L, null)) }
        }
        resolver.stub {
            on { query(eq(PlaylistQuery.ALL), eq(null), eq(null), eq(null), eq(null), any()) }
                .thenReturn(content)
        }
        launch {
            val context = currentCoroutineContext()
            cancelRead = { context.cancel() }
            ProviderClient(resolver, dispatcher).queryContent()
        }.join()
        assertEquals(1, visited)
        verify(resolver).query(eq(PlaylistQuery.ALL), eq(null), eq(null), eq(null), eq(null), any())
    }

    @Test
    fun `playback snapshot rejects a cancelled read`() {
        val db = Database(RuntimeEnvironment.getApplication())
        val signal = CancellationSignal().apply { cancel() }
        assertThrows<OperationCanceledException> { db.queryPlaylistSnapshot(signal) }
    }

    @Test
    fun `playback snapshot keeps its order after the playlist changes`() {
        val db = Database(RuntimeEnvironment.getApplication())
        val longTitle = "x".repeat(4096)
        repeat(1024) { index ->
            db.insertPlaylistItem(ContentValues().apply {
                put("location", "file:///$index")
                put("title", "%04d".format(java.util.Locale.ROOT, index) + longTitle)
                put("duration", 1000L)
                put("properties", byteArrayOf(1, 2, 3))
            })
        }
        db.queryPlaylistSnapshot(null).use { snapshot ->
            db.sortPlaylistItems(Database.Tables.Playlist.Fields.title, "DESC")
            val previous = buildList {
                while (snapshot.moveToNext()) add(Item(snapshot).track.dataId.toString())
            }
            assertEquals((0..1023).map { "file:///$it" }, previous)
        }
        db.queryPlaylistSnapshot(null).use { snapshot ->
            snapshot.moveToFirst()
            assertEquals("file:///1023", Item(snapshot).track.dataId.toString())
        }
    }
}
