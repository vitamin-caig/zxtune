package app.zxtune.playback

import android.content.ContentResolver
import android.content.ContextWrapper
import android.database.ContentObserver
import android.database.MatrixCursor
import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.Scanner
import app.zxtune.fs.provider.Query
import app.zxtune.fs.provider.Schema
import app.zxtune.fs.provider.Schema.Content.Dir
import app.zxtune.fs.provider.Schema.Content.File
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.service.FileRef
import app.zxtune.playback.service.ItemLoader
import app.zxtune.playback.service.ItemsChannel
import app.zxtune.playback.service.Queue
import app.zxtune.playback.service.QueueFactory
import app.zxtune.playback.service.QueueFactory.NavigationMode.Snapshot
import app.zxtune.playback.service.sameOccurrence
import app.zxtune.use
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [VfsQueueTest.ShadowScanner::class])
@OptIn(ExperimentalCoroutinesApi::class)
class FileQueueTest : VfsQueueTest() {
    private val last = parent.buildUpon().appendPath("5.pt3").build()

    @Test
    fun `an unresolved saved playlist is not offered as a track`() = runTest {
        val playlist = parent.buildUpon().appendPath("missing.xspf").build()
        queue().use {
            select(playlist).getOrThrow().use {
                assertTrue(nextItem().exceptionOrNull() is IllegalStateException)
            }
        }
        assertTrue(ShadowScanner.loads.isEmpty())
    }

    @Test
    fun `physical siblings are reachable both ways without opening known archives`() = runTest {
        val archive = parent.buildUpon().appendPath("3.zip").build()
        val multitrack = parent.buildUpon().appendPath("4.ay").build()
        ShadowScanner.multitrack = multitrack
        queue(
            resolve(selected) to listOf(file(selected), dir(parent)),
            listing(parent) to listOf(
                file(first),
                file(selected),
                file(archive, File.Type.ARCHIVE),
                dir(parent.buildUpon().appendPath("folder").build()),
                file(multitrack),
                file(last)
            )
        ).use {
            select(selected).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(selected, id) }
            }
            assertEquals(listOf(resolve(selected)), requests.toList())
            assertEquals(listOf(first), backward(ref(selected)).getOrThrow().ids())
            assertEquals(listOf(last), forward(ref(selected)).getOrThrow().ids())
        }
        assertEquals(listOf(selected, first, multitrack, last), ShadowScanner.loads.toList())
    }

    @Test
    fun `direct multitrack selection transfers the first detected module without reopening`() =
        runTest {
            ShadowScanner.multitrack = selected
            val firstId = Identifier(selected, "#1")
            val modules = mutableListOf<Module>()
            ShadowScanner.onDetected = { _, module -> modules.add(module) }
            queue().use {
                select(selected).getOrThrow().use {
                    val candidate = takeRef()
                    assertEquals(selected, candidate.id)
                    assertTrue(ShadowScanner.loads.isEmpty())
                    checkNotNull(ItemLoader.open(candidate).getOrThrow()).use {
                        assertEquals(firstId.fullLocation, id)
                        assertEquals(firstId, track.dataId)
                        assertTrue(properties === modules.first())
                        verify(modules[0], never()).release()
                        verify(modules[1]).release()
                    }
                }
            }
            assertEquals(listOf(selected), ShadowScanner.loads.toList())
            assertEquals(2, modules.size)
            modules.forEach { verify(it).release() }
        }

    @Test
    fun `archive child uses same-level siblings instead of an ancestor feed`() = runTest {
        val archive = parent.buildUpon().appendPath("tracks.zip").build()
        fun child(index: Int) = Identifier(archive, "#$index").fullLocation
        queue(
            resolve(child(2)) to listOf(file(child(2)), dir(archive), dir(parent, feed = true)),
            listing(archive) to listOf(file(child(1)), file(child(2)), file(child(3)))
        ).use {
            select(child(2)).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(child(2), id) }
            }
            assertEquals(listOf(child(1)), backward(ref(child(2))).getOrThrow().ids())
            assertEquals(listOf(child(3)), forward(ref(child(2))).getOrThrow().ids())
        }
        assertEquals(listOf(resolve(child(2)), listing(archive)), requests.toList())
    }

    @Test
    fun `missing anchor does not guess sibling position`() = runTest {
        queue(
            resolve(selected) to listOf(file(selected), dir(parent)),
            listing(parent) to listOf(file(first), file(last))
        ).use {
            select(selected).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(selected, id) }
            }
            forward(ref(selected)).getOrThrow().use { assertNull(nextItem().getOrThrow()) }
            backward(ref(selected)).getOrThrow().use { assertNull(nextItem().getOrThrow()) }
        }
        assertEquals(listOf(selected), ShadowScanner.loads.toList())
    }

    @Test
    fun `an unresolved parent offers only its exact reference even if it cannot load`() = runTest {
        ShadowScanner.unavailable = setOf(parent)
        queue().use {
            select(parent).getOrThrow().use {
                val exact = takeRef()
                assertEquals(parent, exact.id)
                assertNull(ItemLoader.open(exact).getOrThrow())
                assertNull(nextItem().getOrThrow())
            }
        }
        assertEquals(listOf(parent), ShadowScanner.loads.toList())
    }

    @Test
    fun `saved playlist resolves relative tracks without failing on a malformed entry`() = runTest {
        val playlist = parent.buildUpon().appendPath("saved.xspf").build()
        val expected = Identifier(Uri.parse("file:/music/archive.zip"), "track")
        queue(
            resolve(playlist) to listOf(dir(playlist)),
            listing(playlist) to
                listOf(file(Uri.parse("archive.zip#track")), file(Uri.parse("bad path")))
        ).use {
            select(playlist).getOrThrow().use {
                checkNotNull(loadNext()).use {
                    assertEquals(expected.fullLocation, id)
                }
                assertNull(nextItem().getOrThrow())
            }
        }
        assertEquals(listOf(expected.fullLocation), ShadowScanner.loads.toList())
    }

    @Test
    fun `repeated saved playlist references retain their own position`() = runTest {
        val playlist = parent.buildUpon().appendPath("saved.xspf").build()
        queue(
            resolve(playlist) to listOf(dir(playlist)),
            listing(playlist) to listOf(file(first), file(selected), file(first), file(last))
        ).use {
            val opening = select(playlist).getOrThrow().use { takeRef() }
            val repeated = forward(opening).getOrThrow().use {
                assertEquals(selected, takeRef().id)
                takeRef()
            }
            assertEquals(opening.id, repeated.id)
            assertFalse(opening.sameOccurrence(repeated))
            forward(repeated).getOrThrow().use { assertEquals(last, takeRef().id) }
            backward(repeated).getOrThrow().use {
                assertEquals(selected, takeRef().id)
                assertTrue(opening.sameOccurrence(takeRef()))
            }
            assertTrue(ShadowScanner.loads.isEmpty())
        }
    }

    @Test
    fun `saved playlist selects the first playable entry without drawing from a feed`() = runTest {
        val playlist = parent.buildUpon().appendPath("saved.xspf").build()
        ShadowScanner.unavailable = setOf(first)
        queue(
            resolve(playlist) to listOf(dir(playlist, feed = true), dir(parent, feed = true)),
            listing(playlist) to listOf(file(first), file(selected), file(last))
        ).use {
            val anchor = select(playlist).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(selected, id) }
                ref(selected)
            }
            forward(anchor).getOrThrow().use {
                assertEquals(last, takeRef().id)
            }
        }
        assertEquals(listOf(resolve(playlist), listing(playlist)), requests.toList())
        assertEquals(listOf(first, selected), ShadowScanner.loads.toList())
    }

    @Test
    fun `navigation resolves references only on demand and does not load modules`() = runTest {
        queue(
            resolve(first) to listOf(file(first), dir(parent)),
            listing(parent) to listOf(file(first), file(selected), file(last))
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            forward(anchor).getOrThrow().use {
                runCurrent()
                assertEquals(listOf(resolve(first)), requests.toList())
                assertEquals(selected, takeRef().id)
                assertEquals(last, takeRef().id)
                assertTrue(ShadowScanner.loads.isEmpty())
            }
        }
    }

    @Test
    fun `fresh folder channels skip archives in either direction without loading`() = runTest {
        val archive = parent.buildUpon().appendPath("3.zip").build()
        queue(
            resolve(first) to listOf(file(first), dir(parent)),
            listing(parent) to listOf(
                file(first),
                file(selected),
                file(archive, File.Type.ARCHIVE),
                file(last)
            )
        ).use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            val next = forward(anchor).getOrThrow().use { takeRef() }
            assertEquals(selected, next.id)
            val target = forward(next).getOrThrow().use { takeRef() }
            assertEquals(last, target.id)
            forward(target).getOrThrow().use { assertNull(nextItem().getOrThrow()) }
            backward(target).getOrThrow().use {
                assertEquals(selected, takeRef().id)
                assertEquals(first, takeRef().id)
                assertNull(nextItem().getOrThrow())
            }
            assertTrue(ShadowScanner.loads.isEmpty())
        }
    }

    @Test
    fun `interrupted detection releases its module and selection can be retried`() = runTest {
        val discarded = mutableListOf<Module>()
        ShadowScanner.onDetected = { id, module ->
            assertEquals(first, id.fullLocation)
            discarded += module
            throw ClosedByInterruptException()
        }
        queue().use {
            select(first).getOrThrow().use {
                assertTrue(runCatching { loadNext() }.exceptionOrNull() is CancellationException)
            }
            verify(discarded.single()).release()
            ShadowScanner.onDetected = { _, _ -> }
            select(first).getOrThrow().use {
                checkNotNull(loadNext()).use { assertEquals(first, id) }
            }
        }
        assertEquals(listOf(first, first), ShadowScanner.loads.toList())
    }

    @Test
    fun `folder shuffle only refreshes membership on a provider change`() = runTest {
        val added = parent.buildUpon().appendPath("new.pt3").build()
        val replies = mutableMapOf<Uri, List<Schema.Object?>>(
            resolve(first) to listOf(file(first), dir(parent)),
            listing(parent) to listOf(file(first), file(selected), file(last))
        )
        val resolver = resolver(replies)
        var observer: ContentObserver? = null
        resolver.stub {
            on {
                registerContentObserver(eq(Query.listingChangesUriFor(parent)), eq(false), any())
            } doAnswer { observer = it.getArgument(2) }
        }
        var mode = Snapshot(SequenceMode.SHUFFLE)
        queue(resolver) { mode }.use {
            val anchor = select(first).getOrThrow().use { takeRef() }
            checkNotNull(observer)
            val order = forward(anchor).getOrThrow().ids()
            assertEquals(setOf(selected, last), order.toSet())

            replies[listing(parent)] = listOf(
                Schema.Status.Error("Unavailable", Schema.Status.Error.DIRECTORY_UNAVAILABLE)
            )
            checkNotNull(observer).onChange(false)
            assertEquals(order, forward(anchor).getOrThrow().ids())

            replies[listing(parent)] = listOf(file(first), file(order[1]))
            assertEquals(listOf(order[1]), forward(anchor).getOrThrow().ids())
            assertEquals(listOf(first), backward(ref(order[0])).getOrThrow().ids())

            replies[listing(parent)] = listOf(file(first), file(order[1]), file(added))
            assertEquals(listOf(order[1]), forward(anchor).getOrThrow().ids())
            checkNotNull(observer).onChange(false)
            val before = backward(anchor).getOrThrow().ids()
            val after = forward(anchor).getOrThrow().ids()
            assertEquals(setOf(order[1], added), (before + after).toSet())
            assertEquals(2, before.size + after.size)
            assertEquals(4, requests.count { it == listing(parent) })

            val end = (before.asReversed() + first + after).last()
            assertEquals(2, backward(ref(end)).getOrThrow().ids().size)
            mode = mode.withMode(SequenceMode.ORDERED).withMode(SequenceMode.SHUFFLE)
            assertEquals(emptyList<Uri>(), backward(ref(end)).getOrThrow().ids())
            assertEquals(4, requests.count { it == listing(parent) })
        }
        runCurrent()
        verify(resolver).unregisterContentObserver(checkNotNull(observer))
    }

    @Test
    fun `releasing during lazy route resolution cleans up any folder observer`() = runTest {
        lateinit var activeQueue: Queue
        val resolution = resolve(first)
        val resolver = resolver(mapOf(resolution to listOf(file(first), dir(parent)))) {
            if (it == resolution) activeQueue.release()
        }
        var observer: ContentObserver? = null
        resolver.stub {
            on {
                registerContentObserver(eq(Query.listingChangesUriFor(parent)), eq(false), any())
            } doAnswer { observer = it.getArgument(2) }
        }
        activeQueue = queue(resolver)
        activeQueue.select(first).getOrThrow().use {
            assertTrue(nextItem().exceptionOrNull() is CancellationException)
        }
        runCurrent()
        assertEquals(resolution, requests.first())
        val registered = observer
        if (registered != null) {
            verify(resolver).unregisterContentObserver(registered)
        } else {
            verify(resolver, never()).unregisterContentObserver(any())
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
abstract class VfsQueueTest {
    protected val parent = Uri.parse("file:///music")
    protected val first = parent.buildUpon().appendPath("1.pt3").build()
    protected val selected = parent.buildUpon().appendPath("2.pt3").build()
    protected val requests = ConcurrentLinkedQueue<Uri>()

    @Before
    fun resetScanner() {
        ShadowScanner.loads.clear()
        ShadowScanner.multitrack = null
        ShadowScanner.unavailable = emptySet()
        ShadowScanner.onDetected = { _, _ -> }
    }

    internal fun TestScope.queue(vararg rows: Pair<Uri, List<Schema.Object?>>) =
        queue(resolver(rows.toMap()))

    protected fun resolver(
        replies: Map<Uri, List<Schema.Object?>>,
        onQuery: (Uri) -> Unit = {},
    ): ContentResolver {
        var draw = 0
        return mock {
            on { query(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any()) } doAnswer
                {
                    val uri = it.getArgument<Uri>(0)
                    requests.add(uri)
                    onQuery(uri)
                    val rowsForQuery = if (Query.getUriType(uri) == Query.Type.FEED) {
                        replies[uri]?.getOrNull(draw++)?.let(::listOf)
                    } else {
                        replies[uri] ?: if (Query.getUriType(uri) == Query.Type.RESOLVE) {
                            emptyList()
                        } else {
                            null
                        }
                    }
                    rowsForQuery?.let { entries ->
                        val columns = if (entries.firstOrNull() is Schema.Status.Error) {
                            Schema.Status.COLUMNS
                        } else {
                            Schema.Content.COLUMNS
                        }
                        MatrixCursor(columns).apply {
                            entries.filterNotNull().forEach { addRow(it.serialize()) }
                        }
                    }
                }
        }
    }

    internal fun TestScope.queue(
        resolver: ContentResolver,
        loadSlot: Mutex = Mutex(),
        navigation: () -> Snapshot = { Snapshot(SequenceMode.ORDERED) },
    ): Queue {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getContentResolver() = resolver
        }
        return QueueFactory.fileOrFeed(
            context,
            loadSlot,
            StandardTestDispatcher(testScheduler),
            navigation,
            Random(31)
        )
    }

    @Implements(Scanner::class)
    class ShadowScanner {
        companion object {
            val loads = ConcurrentLinkedQueue<Uri>()
            var multitrack: Uri? = null
            var unavailable: Set<Uri> = emptySet()
            var onDetected: (Identifier, Module) -> Unit = { _, _ -> }

            @JvmStatic
            @Implementation
            fun loadExact(id: Identifier): Module {
                loads.add(id.fullLocation)
                return module()
            }

            @JvmStatic
            @Implementation
            fun analyzePhysicalFile(id: Identifier, cb: Scanner.Callback) {
                loads.add(id.fullLocation)
                if (id.fullLocation in unavailable) return
                fun deliver(id: Identifier) {
                    val module = module()
                    cb.onModule(id, module)
                    onDetected(id, module)
                }
                if (id.fullLocation == multitrack) {
                    deliver(Identifier(id.dataLocation, "#1"))
                    deliver(Identifier(id.dataLocation, "#2"))
                } else {
                    deliver(id)
                }
            }

            private fun module(): Module = mock {
                on { getProperty(ModuleAttributes.TITLE, "") } doReturn "title"
                on { getProperty(ModuleAttributes.AUTHOR, "") } doReturn "author"
                on { duration } doReturn TimeStamp.EMPTY
            }
        }
    }

    protected fun file(uri: Uri, type: File.Type = File.Type.UNKNOWN) =
        File(uri, "file", "", null, "", type)

    protected fun dir(uri: Uri, feed: Boolean = false) = Dir(uri, "dir", "", null, feed)

    protected fun resolve(uri: Uri) = Query.resultOnly(Query.resolveUriFor(uri))

    protected fun listing(uri: Uri) = Query.resultOnly(Query.listingUriFor(uri))

    protected fun ref(uri: Uri): ItemRef = FileRef(Identifier(uri))

    internal suspend fun ItemsChannel.takeRef() = checkNotNull(nextItem().getOrThrow())

    internal suspend fun ItemsChannel.loadNext(): PlayableItem? {
        while (true) {
            val ref = nextItem().getOrThrow() ?: return null
            ItemLoader.open(ref).getOrThrow()?.let { return it }
        }
    }

    internal suspend fun ItemsChannel.ids() = use {
        buildList {
            while (true) add(loadNext()?.use { id } ?: break)
        }
    }
}
