package app.zxtune.playback

import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Player
import app.zxtune.fs.provider.Query
import app.zxtune.fs.provider.Schema
import app.zxtune.fs.provider.Schema.Content.File
import app.zxtune.playback.service.ItemLoader
import app.zxtune.playback.service.Session
import app.zxtune.sound.Frequency
import app.zxtune.use
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [VfsQueueTest.ShadowScanner::class])
@OptIn(ExperimentalCoroutinesApi::class)
class FeedQueueTest : VfsQueueTest() {
    private val feed = Query.feedUriFor(parent)
    private val seedResolution = resolve(first)

    @Test
    fun `bare feed selection starts with a draw and only draws on demand`() = runTest {
        queue(
            resolve(parent) to listOf(dir(parent, feed = true)),
            feed to listOf(file(first), file(selected)),
        ).use {
            val anchor = select(parent).getOrThrow().use {
                runCurrent()
                assertTrue(requests.isEmpty())
                assertEquals(first, takeRef().id)
                runCurrent()
                assertEquals(1, requests.count { it == feed })
                takeRef()
            }
            assertEquals(selected, anchor.id)
        }
        assertEquals(2, requests.count { it == feed })
        assertTrue(ShadowScanner.loads.isEmpty())
    }

    @Test
    fun `reselection retries a missing feed lookup`() = runTest {
        val replies = mutableMapOf<Uri, List<Schema.Object?>>(feed to listOf(file(first)))
        queue(resolver(replies)).use {
            select(parent).getOrThrow().use { assertEquals(parent, takeRef().id) }
            replies[resolve(parent)] = listOf(dir(parent, feed = true))
            select(parent).getOrThrow().use { assertEquals(first, takeRef().id) }
        }
    }

    @Test
    fun `reselecting a bare feed starts with empty history`() = runTest {
        queue(
            resolve(parent) to listOf(dir(parent, feed = true)),
            feed to listOf(file(first), file(selected)),
        ).use {
            select(parent).getOrThrow().use { assertEquals(first, takeRef().id) }
            select(parent).getOrThrow().use { assertEquals(selected, takeRef().id) }
        }
    }

    @Test
    fun `exact restore keeps its position and draws only on forward navigation`() = runTest {
        val position = TimeStamp.fromSeconds(5)
        val seeks = mutableListOf<TimeStamp>()
        ShadowScanner.onDetected = { _, module ->
            var landed = TimeStamp.EMPTY
            val player = mock<Player> {
                on { this.position } doAnswer { landed }
                on { this.position = any() } doAnswer {
                    landed = it.getArgument(0)
                    seeks.add(landed)
                    Unit
                }
                on { render(any(), eq(0), eq(0)) } doReturn 2
            }
            module.stub { on { createPlayer(any<Int>()) } doReturn player }
        }
        val resolver = resolver(
            mapOf(
                seedResolution to listOf(file(first), dir(parent, feed = true)),
                feed to listOf(file(first), file(selected))
            )
        )
        val slot = Mutex()
        val session = Session(
            Frequency(44100),
            this,
            { true },
            { _, _ -> },
            loadSlot = slot,
            loadDispatcher = StandardTestDispatcher(testScheduler)
        )
        try {
            session.open(queue(resolver, slot), first, position) {
                assertTrue(feed !in requests)
                assertEquals(listOf(first), ShadowScanner.loads.toList())
                assertEquals(listOf(position), seeks)
            }.getOrThrow()
            assertEquals(first, session.playbackSnapshot.item?.id)
            assertEquals(position, session.playbackSnapshot.position)
            assertEquals(PlaybackControl.State.STOPPED, session.playbackSnapshot.state)

            runCurrent()
            assertEquals(listOf(seedResolution), requests.toList())
            assertEquals(listOf(first), ShadowScanner.loads.toList())
            assertTrue(session.navigate(1).getOrThrow())
            assertEquals(selected, session.playbackSnapshot.item?.id)
            runCurrent()
            assertEquals(listOf(seedResolution, feed, feed), requests.toList())
            assertTrue(session.navigate(-1).getOrThrow())
            assertEquals(first, session.playbackSnapshot.item?.id)
            runCurrent()
            assertEquals(listOf(seedResolution, feed, feed), requests.toList())
            assertEquals(listOf(first, selected, first), ShadowScanner.loads.toList())
        } finally {
            session.close()
        }
    }

    @Test
    fun `duplicates are not loaded and five consecutive repeats end only new draws`() = runTest {
        val resolver = resolver(
            mapOf(
                resolve(parent) to listOf(dir(parent, feed = true)),
                feed to (listOf(first, first, selected) + List(5) { selected } + first).map(::file)
            )
        )
        queue(resolver).use {
            val a = select(parent).getOrThrow().use {
                takeRef().also {
                    checkNotNull(ItemLoader.open(it).getOrThrow()).release()
                }
            }
            val b = forward(a).getOrThrow().use {
                val next = takeRef()
                assertEquals(selected, next.id)
                checkNotNull(ItemLoader.open(next).getOrThrow()).release()
                assertEquals(3, requests.count { it == feed })
                assertNull(nextItem().getOrThrow())
                assertEquals(8, requests.count { it == feed })
                next
            }
            assertEquals(listOf(first, selected), ShadowScanner.loads.toList())
            backward(b).getOrThrow().use { assertEquals(first, takeRef().id) }
            forward(a).getOrThrow().use {
                assertEquals(selected, takeRef().id)
                assertNull(nextItem().getOrThrow())
            }
            forward(b).getOrThrow().use { assertNull(nextItem().getOrThrow()) }
            assertEquals(8, requests.count { it == feed })
            select(parent).getOrThrow().use {
                assertEquals(first, takeRef().id)
            }
        }
        assertEquals(9, requests.count { it == feed })
    }

    @Test
    fun `forward feed counts filtered entries but not duplicates toward the limit`() = runTest {
        val draws = List(6) { parent.buildUpon().appendPath("feed-$it.pt3").build() }
        val entries = draws.mapIndexed { index, uri ->
            if (index == 1) file(uri, File.Type.UNSUPPORTED) else file(uri)
        }
        queue(
            seedResolution to listOf(file(first), dir(parent, feed = true)),
            feed to (listOf(file(first)) + entries),
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            val fifth = forward(anchor).getOrThrow().use {
                assertEquals(draws[0], takeRef().id)
                assertEquals(draws[2], takeRef().id)
                assertEquals(draws[3], takeRef().id)
                val last = takeRef()
                assertEquals(draws[4], last.id)
                assertTrue(nextItem().exceptionOrNull() is NoPlayableFeedItems)
                assertEquals(6, requests.count { it == feed })
                last
            }
            forward(fifth).getOrThrow().use { assertEquals(draws[5], takeRef().id) }
            assertEquals(7, requests.count { it == feed })
        }
    }

    @Test
    fun `a seeded feed selects only the seed and draws on forward demand`() = runTest {
        queue(
            seedResolution to listOf(file(first), dir(parent, feed = true)),
            feed to listOf(file(selected))
        ).use {
            val anchor = select(first).getOrThrow().use {
                val seed = takeRef()
                assertEquals(first, seed.id)
                assertNull(nextItem().getOrThrow())
                seed
            }
            forward(anchor).getOrThrow().use {
                runCurrent()
                assertEquals(listOf(seedResolution), requests.toList())
                assertEquals(selected, takeRef().id)
            }
            assertEquals(listOf(seedResolution, feed), requests.toList())
            assertTrue(ShadowScanner.loads.isEmpty())
        }
    }

    @Test
    fun `drawing a new feed ID resets the consecutive duplicate count`() = runTest {
        val duplicates = List(4) { file(first) }
        queue(
            seedResolution to listOf(file(first), dir(parent, feed = true)),
            feed to (duplicates + file(selected) + duplicates + file(parent))
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            val next = forward(anchor).getOrThrow().use { takeRef() }
            assertEquals(selected, next.id)
            assertEquals(5, requests.count { it == feed })
            forward(next).getOrThrow().use { assertEquals(parent, takeRef().id) }
            assertEquals(10, requests.count { it == feed })
            assertTrue(ShadowScanner.loads.isEmpty())
        }
    }

    @Test
    fun `a later forward traversal retries a clean empty feed draw`() = runTest {
        queue(
            seedResolution to listOf(file(first), dir(parent, feed = true)),
            feed to listOf(null, file(selected))
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            forward(anchor).getOrThrow().use { assertNull(nextItem().getOrThrow()) }
            assertEquals(listOf(seedResolution, feed), requests.toList())
            forward(anchor).getOrThrow().use { assertEquals(selected, takeRef().id) }
            assertEquals(listOf(seedResolution, feed, feed), requests.toList())
            assertTrue(ShadowScanner.loads.isEmpty())
        }
    }

    @Test
    fun `previous can cross five unavailable feed occurrences`() = runTest {
        val draws = List(6) { parent.buildUpon().appendPath("feed-$it.pt3").build() }
        queue(
            resolve(first) to listOf(file(first), dir(parent, feed = true)),
            feed to draws.map(::file)
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            val fifth = forward(anchor).getOrThrow().use {
                repeat(4) { takeRef() }
                takeRef()
            }
            val latest = forward(fifth).getOrThrow().use { takeRef() }
            ShadowScanner.unavailable = draws.take(5).toSet()
            backward(latest).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(first, id) }
            }
            assertEquals(draws.take(5).reversed() + first, ShadowScanner.loads.toList())
        }
    }
}
