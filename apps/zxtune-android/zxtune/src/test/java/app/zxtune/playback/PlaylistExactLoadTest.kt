package app.zxtune.playback

import android.content.ContentResolver
import android.content.ContextWrapper
import android.database.ContentObserver
import android.database.MatrixCursor
import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.Player
import app.zxtune.core.Scanner
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.service.ItemLoader
import app.zxtune.playback.service.ItemsChannel
import app.zxtune.playback.service.Queue
import app.zxtune.playback.service.QueueFactory.NavigationMode
import app.zxtune.playback.service.Session
import app.zxtune.playback.service.createPlaylistQueue
import app.zxtune.playlist.Database
import app.zxtune.playlist.PlaylistQuery
import app.zxtune.sound.Frequency
import app.zxtune.use
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [PlaylistExactLoadTest.ShadowScanner::class])
class PlaylistExactLoadTest {
    @Test
    fun `playlist selection loads exactly the stored identifier and preserves row metadata`() =
        runTest {
            val row = PlaylistQuery.uriFor(1)
            val module = mock<Module>()
            ShadowScanner.load = { module }
            queue().use {
                select(row).getOrThrow().use {
                    val ref = checkNotNull(nextItem().getOrThrow())
                    assertEquals(row, ref.id)
                    assertEquals(location(1), ref.dataId)
                    assertTrue(ShadowScanner.loaded.isEmpty())
                    checkNotNull(ItemLoader.open(ref).getOrThrow()).use {
                        assertEquals(row, id)
                        assertEquals(location(1), track.dataId)
                        assertEquals("title 1", track.title)
                        assertEquals("author 1", track.author)
                        assertEquals(TimeStamp.fromMilliseconds(1000), track.duration)
                        assertSame(module, properties)
                    }
                    assertNull(nextItem().getOrThrow())
                }
            }
            assertEquals(listOf(location(1)), ShadowScanner.loaded.toList())
            verify(module).release()
        }

    @Test
    fun `failed exact selection reports its error while navigation skips failed rows`() = runTest {
        val bad = PlaylistQuery.uriFor(2)
        val failure = IOException("Track is unavailable")
        val player = mock<Player> {
            on { position } doReturn TimeStamp.EMPTY
            on { render(any(), eq(0), eq(0)) } doReturn 2
        }
        ShadowScanner.load = {
            if (it == location(2)) throw failure
            mock { on { createPlayer(any<Int>()) } doReturn player }
        }
        val first = PlaylistQuery.uriFor(1)
        val goodQueue = queue()
        val badQueue = queue()
        val session = Session(Frequency(44100), this, { true }, { _, _ -> })
        try {
            session.open(goodQueue, first).getOrThrow()
            assertSame(failure, session.open(badQueue, bad).exceptionOrNull())
            assertEquals(first, session.playbackSnapshot.item?.id)
            assertEquals(listOf(location(1), location(2)), ShadowScanner.loaded.toList())
            assertTrue(session.navigate(1).getOrThrow())
            assertEquals(location(3), session.playbackSnapshot.item?.track?.dataId)
        } finally {
            session.close()
        }
        assertEquals(
            listOf(location(1), location(2), location(2), location(3)),
            ShadowScanner.loaded.toList(),
        )
    }

    @Test
    fun `missing playlist cursor is an error and empty cursor is a clean boundary`() = runTest {
        val selected = PlaylistQuery.uriFor(1)
        queue { null }.use {
            select(selected).getOrThrow().use {
                assertTrue(nextItem().exceptionOrNull() is IOException)
            }
            forward(ref(1)).getOrThrow().use {
                assertTrue(nextItem().exceptionOrNull() is IOException)
            }
            assertEquals(emptyList<Identifier>(), ShadowScanner.loaded.toList())
        }
        queue { emptyList() }.use {
            select(selected).getOrThrow().use {
                assertTrue(nextItem().exceptionOrNull() is IllegalStateException)
            }
            forward(ref(1)).getOrThrow().use {
                assertNull(nextItem().getOrThrow())
            }
        }
        assertEquals(emptyList<Identifier>(), ShadowScanner.loaded.toList())
    }

    @Test
    fun `manual handoff skips a playlist row deleted after loading`() = runTest {
        val first = PlaylistQuery.uriFor(1)
        val last = PlaylistQuery.uriFor(3)
        fun module(): Module {
            val player = mock<Player> {
                on { position } doReturn TimeStamp.EMPTY
                on { render(any(), eq(0), eq(0)) } doReturn 2
            }
            return mock { on { createPlayer(any<Int>()) } doReturn player }
        }
        val removed = module()
        ShadowScanner.load = { id -> if (id == location(2)) removed else module() }
        var rows = listOf(1L, 2L, 3L)
        val queue = queue { uri ->
            if (uri == PlaylistQuery.ALL) rows else rows.filter { it == PlaylistQuery.idOf(uri) }
        }
        val session = Session(Frequency(44100), this, { true }, { _, _ -> })
        try {
            session.open(queue, first).getOrThrow()
            var handoffs = 0
            assertTrue(session.navigate(1) {
                ++handoffs
                rows = rows - 2L
            }.getOrThrow())
            assertEquals(last, session.playbackSnapshot.item?.id)
            assertEquals(1, handoffs)
            assertEquals(
                listOf(location(1), location(2), location(3)),
                ShadowScanner.loaded.toList()
            )
            verify(removed).release()
        } finally {
            session.close()
        }
    }

    @Test
    fun `shuffle keeps surviving rows in order and rebuilds lazily after a mode round trip`() =
        runTest {
            val selected = PlaylistQuery.uriFor(1)
            val navigation = TestNavigation(SequenceMode.SHUFFLE)
            var rows = (1L..8L).toList()
            var reads = 0
            var observer: ContentObserver? = null
            ShadowScanner.load = { mock() }
            queue(navigation, { observer = it }) { uri ->
                if (uri == PlaylistQuery.ALL) {
                    ++reads
                    rows
                } else {
                    rows.filter { it == PlaylistQuery.idOf(uri) }
                }
            }.use {
                val anchor = select(selected).getOrThrow().use {
                    checkNotNull(nextItem().getOrThrow())
                }
                assertNull(observer)
                assertEquals(0, reads)
                val order = forward(anchor).getOrThrow().rowIds()
                assertEquals(rows.drop(1).toSet(), order.toSet())
                assertEquals(order, forward(anchor).getOrThrow().rowIds())
                assertEquals(1, reads)

                val removed = order[1]
                rows = rows - removed
                checkNotNull(observer).onChange(false)
                assertEquals(order - removed, forward(anchor).getOrThrow().rowIds())
                assertEquals(listOf(order[0], 1L), backward(ref(removed))
                    .getOrThrow().rowIds())
                assertEquals(2, reads)

                navigation.set(SequenceMode.ORDERED)
                navigation.set(SequenceMode.SHUFFLE)
                assertEquals(2, reads)
                assertEquals(rows.drop(1).toSet(), forward(anchor).getOrThrow().rowIds().toSet())
                assertEquals(3, reads)

                rows += 9L
                checkNotNull(observer).onChange(false)
                val before = backward(anchor).getOrThrow().rowIds().asReversed()
                val after = forward(anchor).getOrThrow().rowIds()
                assertEquals(rows.toSet(), (before + 1L + after).toSet())
                assertTrue("Adding a row can change the current row's rank", before.isNotEmpty())
                assertEquals(4, reads)
            }
        }

    @Test
    fun `rapid reversal uses the captured shuffle order across a mode change`() = runTest {
        val first = PlaylistQuery.uriFor(1)
        val mode = TestNavigation(SequenceMode.SHUFFLE)
        var rows = (1L..8L).toList()
        val queue = queue(mode) { uri ->
            if (uri == PlaylistQuery.ALL) rows else rows.filter { it == PlaylistQuery.idOf(uri) }
        }
        val player = mock<Player> {
            on { position } doReturn TimeStamp.EMPTY
            on { render(any(), eq(0), eq(0)) } doReturn 2
        }
        ShadowScanner.load = { mock { on { createPlayer(any<Int>()) } doReturn player } }
        val loads = Channel<Uri>(Channel.UNLIMITED)
        val session = Session(Frequency(44100), this, { true }, { _, _ -> }, openItem = {
            if (it.id == first) {
                ItemLoader.open(it)
            } else {
                loads.send(it.id)
                awaitCancellation()
            }
        })
        try {
            session.open(queue, first).getOrThrow()
            val before = session.playbackSnapshot
            val (second, third) = queue.forward(ref(1)).getOrThrow().rowIds()
            fun move(forward: Boolean) = checkNotNull(session.requestMove(forward) {
                error("A pending target must not halt playback")
            }).let { request -> async { request.execute() } }

            val next = move(true)
            assertEquals(PlaylistQuery.uriFor(second), loads.receive())
            mode.set(SequenceMode.ORDERED)
            rows = listOf(1L, second) + rows.filter { it !in listOf(1L, second, third) } + third

            val nextAgain = move(true)
            assertEquals(PlaylistQuery.uriFor(third), loads.receive())
            val previous = move(false)
            assertEquals(PlaylistQuery.uriFor(second), loads.receive())
            rows = rows - 1L
            assertFalse(move(false).await().getOrThrow())
            assertTrue(next.await().isFailure)
            assertTrue(nextAgain.await().isFailure)
            assertTrue(previous.await().isFailure)
            assertEquals(before, session.playbackSnapshot)
            assertEquals(listOf(location(1)), ShadowScanner.loaded.toList())
        } finally {
            session.close()
        }
    }

    @Test
    fun `clean boundary does not reopen a deleted pending playlist row`() = runTest {
        val first = PlaylistQuery.uriFor(1)
        var rows = listOf(1L, 2L)
        val queue = queue { uri ->
            if (uri == PlaylistQuery.ALL) rows else rows.filter { it == PlaylistQuery.idOf(uri) }
        }
        val player = mock<Player> {
            on { position } doReturn TimeStamp.EMPTY
            on { render(any(), eq(0), eq(0)) } doReturn 2
        }
        ShadowScanner.load = { mock { on { createPlayer(any<Int>()) } doReturn player } }
        val started = Channel<Uri>(Channel.UNLIMITED)
        val session = Session(Frequency(44100), this, { true }, { _, _ -> }, openItem = {
            if (it.id == first) {
                ItemLoader.open(it)
            } else {
                check(started.trySend(it.id).isSuccess) { "Deleted row was reopened" }
                awaitCancellation()
            }
        })
        try {
            session.open(queue, first).getOrThrow()
            val move = async { session.navigate(1) }
            assertEquals(PlaylistQuery.uriFor(2), started.receive())
            started.close()
            rows = listOf(1L)
            assertFalse(session.navigate(1).getOrThrow())
            assertTrue(move.await().isFailure)
            assertEquals(first, session.playbackSnapshot.item?.id)
        } finally {
            session.close()
        }
    }

    private suspend fun ItemsChannel.rowIds() = use {
        buildList {
            while (true) {
                val ref = nextItem().getOrThrow() ?: break
                add(checkNotNull(PlaylistQuery.idOf(ref.id)))
            }
        }
    }

    private fun queue(
        navigation: NavigationMode = TestNavigation(SequenceMode.ORDERED),
        onObserver: (ContentObserver) -> Unit = {},
        rows: (Uri) -> List<Long>? = { PlaylistQuery.idOf(it)?.let(::listOf) ?: listOf(1, 2, 3) },
    ): Queue {
        ShadowScanner.loaded.clear()
        val resolver = mock<ContentResolver> {
            on { registerContentObserver(eq(PlaylistQuery.ALL), eq(true), any()) } doAnswer {
                onObserver(it.getArgument(2))
            }
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    val uri = it.getArgument<Uri>(0)
                    val ids = rows(uri) ?: return@doAnswer null
                    val columns = Database.Tables.Playlist.Fields.values().map {
                        it.name
                    }.toTypedArray()
                    MatrixCursor(columns).apply {
                        ids.forEach { id ->
                            addRow(
                                arrayOf(
                                    id,
                                    id,
                                    location(id).toString(),
                                    "author $id",
                                    "title $id",
                                    1000L,
                                    null
                                )
                            )
                        }
                    }
                }
        }
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getContentResolver() = resolver
        }
        return createPlaylistQueue(context, navigation, random = Random(31))
    }

    private class TestNavigation(initial: SequenceMode) : NavigationMode {
        private var state = NavigationMode.Snapshot(initial)
        override fun get() = state.mode
        override fun snapshot() = state
        override fun set(mode: SequenceMode) {
            state = state.withMode(mode)
        }
    }

    @Implements(Scanner::class)
    class ShadowScanner {
        companion object {
            val loaded = ConcurrentLinkedQueue<Identifier>()
            var load: (Identifier) -> Module = { error("Unexpected module load") }

            @JvmStatic
            @Implementation
            fun loadExact(id: Identifier): Module {
                loaded.add(id)
                return load(id)
            }
        }
    }

    companion object {
        private fun location(id: Long) = Identifier(Uri.parse("file:///archive-$id"), "#2")

        private fun ref(id: Long) = object : ItemRef {
            override val id = PlaylistQuery.uriFor(id)
            override val dataId = location(id)
        }
    }
}
