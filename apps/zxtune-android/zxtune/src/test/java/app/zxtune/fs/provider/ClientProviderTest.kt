package app.zxtune.fs.provider

import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.Settings
import androidx.core.net.toUri
import app.zxtune.Features
import app.zxtune.TestUtils.flushEvents
import app.zxtune.TestUtils.mockCollectorOf
import app.zxtune.assertThrows
import app.zxtune.fs.TestDir
import app.zxtune.fs.TestFile
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsExtensions
import app.zxtune.fs.VfsFile
import app.zxtune.fs.VfsObject
import app.zxtune.net.NetworkManager
import app.zxtune.ui.MainDispatcherRule
import app.zxtune.utils.ProgressCallback
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ContentProviderController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// tests both Provider and VfsClient
@RunWith(RobolectricTestRunner::class)
@Config(
    shadows = [ShadowNetworkManager::class],
    sdk = [Features.StorageAccessFramework.REQUIRED_SDK]
)
class ClientProviderTest {

    private val dispatcher = StandardTestDispatcher()

    // to inject to NotificationSource
    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private val fastDirContent = Array(10) { TestDir(2 + it) }
    private val fastDir = object : TestDir(1) {
        override fun enumerate(visitor: VfsDir.Visitor) = fastDirContent.forEach(visitor::onDir)

        override val parent: VfsObject? = null
    }
    private val fastUri = fastDir.uri

    private val slowDirContent = Array(5) { TestFile(11 + it, "Unused") }
    private val slowDir = object : TestDir(10) {
        override fun enumerate(visitor: VfsDir.Visitor) {
            slowDirContent.forEachIndexed { index, obj ->
                Thread.sleep(1200)
                visitor.onProgressUpdate(index + 1, slowDirContent.size)
                visitor.onFile(obj)
            }
        }

        override val parent = fastDir
    }
    private val slowUri = slowDir.uri

    private val deepDir = object : TestDir(100) {
        override fun enumerate(visitor: VfsDir.Visitor) = Unit
        override val parent = slowDir
    }
    private val deepUri = deepDir.uri

    private val feedParent = object : TestDir(101) {
        override val parent: VfsObject? = null
    }
    private val track = object : TestFile(102, "Track") {
        override val parent = feedParent
    }

    private val failedDir = object : TestDir(1000) {
        override fun enumerate(visitor: VfsDir.Visitor): Unit =
            throw IOException("Failed to enumerate")
    }
    private val failedUri = failedDir.uri

    private val hangingDir = object : TestDir(10000) {
        override fun enumerate(visitor: VfsDir.Visitor) {
            Thread.sleep(10000000L)
        }
    }
    private val hangingUri = hangingDir.uri

    private val unknownUri = fastDirContent.first().uri

    private val resolver = mock<Resolver> {
        on { resolve(fastUri) } doReturn Result.success(fastDir)
        on { resolve(slowUri) } doReturn Result.success(slowDir)
        on { resolve(deepUri) } doReturn Result.success(deepDir)
        on { resolve(failedUri) } doReturn Result.success(failedDir)
        on { resolve(hangingUri) } doReturn Result.success(hangingDir)
        on { resolve(eq(fastUri), any()) } doReturn Result.success(fastDir)
        on { resolve(eq(slowUri), any()) } doAnswer {
            val progress = it.getArgument<ProgressCallback>(1)
            for (idx in 10..50 step 10) {
                Thread.sleep(1100)
                progress.onProgressUpdate(idx, 50)
            }
            Result.success(slowDir)
        }
        on { resolve(eq(deepUri), any()) } doReturn Result.success(deepDir)
        on { resolve(eq(track.uri), any()) } doReturn Result.success(track)
        on { resolve(eq(failedUri), any()) } doReturn
            Result.failure(IllegalStateException("Failed to resolve"))
    }
    private val schema = mock<SchemaSource> {
        on { resolved(any()) } doAnswer {
            when (val arg = it.getArgument<VfsObject>(0)) {
                is VfsDir -> convert(arg)
                is VfsFile -> convert(arg)
                else -> null
            }
        }
        on { resolved(track) } doReturn convert(track).copy(type = Schema.Content.File.Type.TRACK)
        on { resolved(feedParent) } doReturn convert(feedParent).copy(hasFeed = true)
        on { breadcrumb(eq(track), any()) } doReturn convert(track)
        on { directories(any()) } doAnswer {
            it.getArgument<List<VfsDir>>(0).map(::convert)
        }
        on { files(any()) } doAnswer {
            it.getArgument<List<VfsFile>>(0).map(::convert)
        }
    }

    private lateinit var provider: ContentProvider
    private lateinit var underTest: VfsProviderClient
    private val listingCallback = mock<VfsProviderClient.ListingCallback>()

    private fun convert(arg: VfsDir) =
        Schema.Content.Dir(arg.uri, arg.name, arg.description, null, false)

    private fun convert(arg: VfsFile) = Schema.Content.File(
        arg.uri,
        arg.name,
        arg.description,
        null,
        arg.size,
        Schema.Content.File.Type.UNKNOWN
    )

    @Before
    fun setUp() {
        provider = ContentProviderController.of(Provider(resolver, schema)).create().get()
        underTest = VfsProviderClient(provider.context!!)
        reset(listingCallback)
    }

    @After
    fun tearDown() {
        provider.shutdown()
        verifyNoMoreInteractions(listingCallback)
    }

    @Test
    fun `resolve unknown`() = runTest {
        underTest.resolve(unknownUri, listingCallback)
        underTest.resolveForBrowse(unknownUri, listingCallback)
        assertTrue(underTest.resolveResult(unknownUri).isEmpty())
    }

    @Test
    fun `result-only resolve returns the full chain and no progress notifications`() = runTest {
        val uri = Query.resultOnly(Query.resolveUriFor(track.uri))
        val observer = mock<ContentObserver>()
        val client = requireNotNull(provider.context).contentResolver
        resolver.stub {
            on { resolve(eq(track.uri), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 2)
                assertEmptyStatus(uri)
                Result.success(track)
            }
        }
        client.registerContentObserver(uri, false, observer)
        try {
            assertEquals(
                listOf(
                    convert(track).copy(type = Schema.Content.File.Type.TRACK),
                    convert(feedParent).copy(hasFeed = true)
                ),
                underTest.resolveResult(track.uri)
            )
            verifyNoInteractions(observer)
        } finally {
            client.unregisterContentObserver(observer)
        }
    }

    @Test
    fun `result-only listing distinguishes missing directories from failures`() = runTest {
        assertEquals(fastDirContent.map(::convert), underTest.listResult(fastUri))
        assertEquals(emptyList<Schema.Object>(), underTest.listResult(deepUri))
        assertEquals(null, underTest.listResult(unknownUri))
        val ex = assertThrows<IOException> { underTest.listResult(failedUri) }
        assertEquals("Failed to enumerate", ex.message)
        resolver.stub { on { resolve(unknownUri) } doReturn Result.failure(IOException("Offline")) }
        assertEquals("Offline", assertThrows<IOException> {
            underTest.listResult(unknownUri)
        }.message)
    }

    @Test
    fun `listing cancellation interrupts only progress queries and leaves no stale interrupt`() {
        for (resultOnly in listOf(true, false)) {
            val signal = CancellationSignal()
            var interrupted: Boolean? = null
            var continued = false
            val dir = object : TestDir(103) {
                override fun enumerate(visitor: VfsDir.Visitor) {
                    visitor.onDir(fastDir)
                    signal.cancel()
                    interrupted = Thread.currentThread().isInterrupted
                    visitor.onFile(track)
                    continued = true
                }
            }
            resolver.stub { on { resolve(dir.uri) } doReturn Result.success(dir) }
            val listing = Query.listingUriFor(dir.uri)
            val uri = if (resultOnly) Query.resultOnly(listing) else listing
            assertThrows<OperationCanceledException> {
                provider.query(uri, null, null, null, null, signal)
            }
            assertEquals(!resultOnly, interrupted)
            assertEquals(false, continued)
            assertEquals(false, Thread.currentThread().isInterrupted)
        }
    }

    @Test
    fun `resolve and listing status after completion do not start new work`() {
        for (uri in listOf(Query.browseUriFor(fastUri), Query.listingUriFor(fastUri))) {
            assertEmptyStatus(uri)
        }
        verifyNoInteractions(resolver)
    }

    private fun assertEmptyStatus(uri: Uri) {
        val projection = Schema.Status.COLUMNS.copyOf()
        checkNotNull(provider.query(uri, projection, null, null, null)).use {
            assertEquals(Schema.Status.COLUMNS.toList(), it.columnNames.toList())
            assertEquals(0, it.count)
        }
    }

    @Test
    fun `overlapping resolves return content without restoring displaced progress`() {
        val uri = Query.resolveUriFor(fastUri)
        val updates = mutableListOf<Schema.Object>()
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                checkNotNull(provider.query(uri, Schema.Status.COLUMNS, null, null, null)).use {
                    assertTrue(it.moveToFirst())
                    updates.add(Schema.Object.parse(it))
                }
            }
        }
        val outer = Schema.Status.Progress(1, 10)
        val inner = Schema.Status.Progress(2, 10)
        var outerProgress: ProgressCallback? = null
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doAnswer {
                val progress = it.getArgument<ProgressCallback>(1)
                val previous = outerProgress
                if (previous != null) {
                    progress.onProgressUpdate(2, 10)
                    previous.onProgressUpdate(3, 10)
                    assertEquals(listOf(outer, inner, inner), updates)
                } else {
                    progress.onProgressUpdate(1, 10)
                    outerProgress = progress
                    checkNotNull(provider.query(uri, null, null, null, null)).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals(convert(fastDir), Schema.Object.parse(cursor))
                    }
                    assertEquals(listOf(outer, inner, inner), updates)
                    assertEmptyStatus(uri)
                }
                Result.success(fastDir)
            }
        }
        val client = requireNotNull(provider.context).contentResolver
        client.registerContentObserver(uri, false, observer)
        try {
            checkNotNull(provider.query(uri, null, null, null, null)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(convert(fastDir), Schema.Object.parse(cursor))
            }
        } finally {
            client.unregisterContentObserver(observer)
        }
        assertEmptyStatus(uri)
    }

    @Test
    fun `resolve progress belongs to the latest operation for each client`() {
        val uri = Query.resolveUriFor(fastUri)
        val first = Query.withClientId(uri, "first")
        val second = Query.withClientId(uri, "second")
        var calls = 0
        fun resolve(request: Uri) {
            checkNotNull(provider.query(request, null, null, null, null)).use {
                assertTrue(it.moveToFirst())
                assertEquals(convert(fastDir), Schema.Object.parse(it))
            }
        }
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doAnswer {
                val call = ++calls
                it.getArgument<ProgressCallback>(1).onProgressUpdate(call, 10)
                when (call) {
                    1 -> {
                        assertEquals(Schema.Status.Progress(1, 10), readProgress(first))
                        assertEquals(null, readProgress(second))
                        val cancelled = CancellationSignal().apply { cancel() }
                        assertThrows<OperationCanceledException> {
                            provider.query(first, null, null, null, null, cancelled)
                        }
                        assertEquals(Schema.Status.Progress(1, 10), readProgress(first))
                        resolve(second)
                        assertEquals(Schema.Status.Progress(1, 10), readProgress(first))
                        resolve(first)
                        assertEquals(null, readProgress(first))
                    }

                    2 -> {
                        assertEquals(Schema.Status.Progress(1, 10), readProgress(first))
                        assertEquals(Schema.Status.Progress(2, 10), readProgress(second))
                    }

                    3 -> assertEquals(Schema.Status.Progress(3, 10), readProgress(first))
                }
                Result.success(fastDir)
            }
        }
        resolve(first)
        assertEquals(3, calls)
        assertEquals(null, readProgress(first))
        assertEquals(null, readProgress(second))
    }

    @Test
    fun `cancellation removes resolve progress before the worker exits`() {
        val uri = Query.withClientId(Query.resolveUriFor(fastUri), "client")
        val signal = CancellationSignal()
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 10)
                assertEquals(Schema.Status.Progress(1, 10), readProgress(uri))
                signal.cancel()
                assertEquals(null, readProgress(uri))
                signal.throwIfCanceled()
                Result.success(fastDir)
            }
        }
        assertThrows<OperationCanceledException> {
            provider.query(uri, null, null, null, null, signal)
        }
    }

    private fun readProgress(uri: Uri) =
        checkNotNull(provider.query(uri, Schema.Status.COLUMNS, null, null, null)).use {
            if (it.moveToFirst()) Schema.Object.parse(it) else null
        }

    @Test
    fun `resolve failed`() = runTest {
        val ex = assertThrows<Exception> {
            underTest.resolve(failedUri, listingCallback)
        }
        assertEquals("Failed to resolve", ex.message)
    }

    @Test
    fun `resolve cancellation is not a result or provider error`() = runTest {
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doThrow OperationCanceledException("Canceled")
        }
        val ex = assertThrows<CancellationException> {
            underTest.resolve(fastUri, listingCallback)
        }
        assertTrue(generateSequence<Throwable>(ex) { it.cause }.any {
            it is OperationCanceledException && it.message == "Canceled"
        })
    }

    @Test
    fun `resolve fast`() = runTest {
        underTest.resolve(fastUri, listingCallback)
        verify(listingCallback).onDir(convert(fastDir))
    }

    @Test
    fun `resolve keeps file type and feed ancestry outside the browser`() = runTest {
        val resolved = convert(track).copy(type = Schema.Content.File.Type.TRACK)
        underTest.resolve(track.uri, listingCallback)
        inOrder(listingCallback) {
            verify(listingCallback).onFile(resolved)
            verify(listingCallback).onDir(convert(feedParent).copy(hasFeed = true))
        }
        underTest.resolveForBrowse(track.uri, listingCallback)
        verify(listingCallback).onFile(convert(track))
    }

    @Test
    fun `resolve slow`() = runTest {
        underTest.resolve(slowUri, listingCallback)
        inOrder(listingCallback) {
            // dump progress first
            verify(listingCallback, times(5)).onProgress(argThat { total == 50 })
            verify(listingCallback).onDir(convert(slowDir))
            verify(listingCallback).onDir(convert(fastDir))
        }
    }

    @Test
    fun `list unknown`() = runTest {
        assertThrows<IOException> {
            underTest.list(unknownUri, listingCallback)
        }
    }

    @Test
    fun `list failed`() = runTest {
        val ex = assertThrows<Exception> {
            underTest.list(failedUri, listingCallback)
        }
        assertEquals("Failed to enumerate", ex.message)
    }

    @Test
    fun `list fast`() = runTest {
        underTest.list(fastUri, listingCallback)
        fastDirContent.forEach {
            verify(listingCallback).onDir(convert(it))
        }
    }

    @Test
    fun `list slow`() = runTest {
        underTest.list(slowUri, listingCallback)
        val elements = slowDirContent.size
        inOrder(listingCallback) {
            // dump progress first
            for (done in 1..elements) {
                verify(listingCallback).onProgress(Schema.Status.Progress(done, elements))
            }
            slowDirContent.forEach {
                verify(listingCallback).onFile(convert(it))
            }
        }
    }

    @Test
    fun `list empty`() = runTest {
        underTest.list(deepUri, listingCallback)
    }

    @Test
    fun `parents chain`() = runTest {
        underTest.resolve(deepUri, listingCallback)
        inOrder(listingCallback) {
            verify(listingCallback).onDir(convert(deepDir))
            verify(listingCallback).onDir(convert(slowDir))
            verify(listingCallback).onDir(convert(fastDir))
        }
    }

    @Test
    fun `search slow`() = runTest {
        underTest.search(slowUri, "object", listingCallback)
        slowDirContent.forEach {
            verify(listingCallback).onFile(convert(it))
        }
    }

    @Test
    fun `search empty`() = runTest {
        underTest.search(deepUri, "object", listingCallback)
    }

    @Test
    fun `failed search scope lookup remains a miss`() = runTest {
        resolver.stub { on { resolve(unknownUri) } doReturn Result.failure(IOException("Offline")) }
        underTest.search(unknownUri, "object", listingCallback)
    }

    @Test
    fun `network state notification`() {
        val networkUri = Uri.parse("radio:/")
        resolver.stub {
            on { resolve(networkUri) } doAnswer {
                Result.success(mock<VfsDir> {
                    on { uri } doReturn networkUri
                })
            }
        }
        runTest(dispatcher) {
            val mockNotifications = mockCollectorOf(underTest.observeNotifications(networkUri))
            inOrder(mockNotifications) {
                verify(mockNotifications).invoke(null)
                ShadowNetworkManager.state.value = false
                flushEvents()
                verify(mockNotifications).invoke(argThat {
                    assertEquals("Network is not accessible", message)
                    assertEquals(Settings.ACTION_WIRELESS_SETTINGS, action!!.action)
                    true
                })
                ShadowNetworkManager.state.value = true
                flushEvents()
                verify(mockNotifications).invoke(null)
            }
            verifyNoMoreInteractions(mockNotifications)
        }
    }

    @Test
    fun `storage notification`() {
        val noPermissionsUri = Uri.parse("file://root/path/to/dir")
        val noPermissionsIntent = Intent("action", noPermissionsUri)
        var permissionQueryIntent: Intent? = null
        val noPermissionsDir = object : TestDir(20000) {
            override val uri: Uri
                get() = noPermissionsUri

            override fun getExtension(id: String) = when (id) {
                VfsExtensions.PERMISSION_QUERY_INTENT -> permissionQueryIntent
                else -> super.getExtension(id)
            }
        }
        resolver.stub {
            on { resolve(noPermissionsUri) } doReturn Result.success(noPermissionsDir)
        }

        permissionQueryIntent = noPermissionsIntent
        runTest {
            val mockNotifications =
                mockCollectorOf(underTest.observeNotifications(noPermissionsUri))
            verify(mockNotifications).invoke(argThat {
                assertEquals("Tap to give access permission", message)
                requireNotNull(action).run {
                    assertEquals(noPermissionsIntent.action, action)
                    assertEquals(noPermissionsIntent.data, data)
                }
                true
            })
            verifyNoMoreInteractions(mockNotifications)
        }

        permissionQueryIntent = null
        runTest {
            val mockNotifications =
                mockCollectorOf(underTest.observeNotifications(noPermissionsUri))
            verify(mockNotifications).invoke(null)
            verifyNoMoreInteractions(mockNotifications)
        }
    }

    @Test
    fun `client progress exception`() = runTest {
        val error = Error("Client cancellation")
        listingCallback.stub {
            on { onProgress(any()) } doThrow error
        }
        // Error is transformed to Exception
        val ex = assertThrows<Exception> {
            underTest.list(slowUri, listingCallback)
        }
        assertEquals(error.message, ex.message)
        verify(listingCallback).onProgress(any())
    }

    @Test
    fun `client data exception`() = runTest {
        val error = Error("Client cancellation")
        listingCallback.stub {
            on { onFile(any()) } doThrow error
        }
        val ex = assertThrows<Error> {
            underTest.list(slowUri, listingCallback)
        }
        assertEquals(error.message, ex.message)
        verify(listingCallback, times(5)).onProgress(any())
        verify(listingCallback).onFile(any())
    }

    @Test
    fun `client cancellation from callback`() = runTest {
        lateinit var job: Job
        listingCallback.stub {
            // Due to testing environment, onFile is called after all onProgress calls
            on { onProgress(any()) } doAnswer {
                job.cancel()
            }
        }
        job = launch {
            underTest.list(slowUri, listingCallback)
        }
        job.join()
        verify(listingCallback).onProgress(any())
    }

    @Test
    fun `client cancellation`() = runTest {
        lateinit var job: Job
        launch(Dispatchers.IO) {
            delay(1000)
            job.cancel()
        }
        job = launch {
            underTest.list(hangingUri, listingCallback)
        }
        job.join()
    }

    @Test
    fun `feed for unresolved`() = runTest {
        val feed = mockCollectorOf(underTest.feed(unknownUri))
        verifyNoInteractions(feed)
    }

    @Test
    fun `feed for no feed`() = runTest {
        val feed = mockCollectorOf(underTest.feed(fastUri))
        verifyNoInteractions(feed)
    }

    @Test
    fun `feed values`() = runTest {
        val draws = slowDirContent.map { file ->
            mock<Iterator<VfsFile>> {
                on { hasNext() } doReturn true
                on { next() } doReturn file
            }
        }
        val empty = mock<Iterator<VfsFile>>()
        val iterators = (draws + empty).iterator()
        val source = feedSource { iterators.next() }
        val actual = mutableListOf<Schema.Content.File>()
        underTest.feed(source.uri).collect { actual.add(it) }
        assertEquals(slowDirContent.map(::convert), actual)
        verify(resolver, times(draws.size + 1)).resolve(source.uri)
        verify(source, times(draws.size + 1)).getExtension(VfsExtensions.FEED)
        draws.forEach { verify(it).next() }
        verify(empty, never()).next()
    }

    @Test
    fun `feed hasNext failure is not exhaustion`() = runTest {
        val iterator = mock<Iterator<VfsFile>> {
            on { hasNext() } doThrow IllegalStateException("Failed to check feed")
        }
        val uri = feedSource { iterator }.uri
        val failure = assertThrows<IOException> { underTest.feed(uri).collect {} }
        assertEquals("Failed to check feed", failure.message)
        verify(iterator, never()).next()
    }

    @Test
    fun `feed next failure after a file is not exhaustion`() = runTest {
        val first = slowDirContent.first()
        val broken = mock<Iterator<VfsFile>> {
            on { hasNext() } doReturn true
            on { next() } doThrow IllegalArgumentException("Failed to read feed")
        }
        val iterators = listOf(listOf(first).iterator(), broken).iterator()
        val uri = feedSource { iterators.next() }.uri
        val actual = mutableListOf<Schema.Content.File>()
        val failure = assertThrows<IOException> { underTest.feed(uri).collect { actual.add(it) } }
        assertEquals("Failed to read feed", failure.message)
        assertEquals(listOf(convert(first)), actual)
    }

    @Test
    fun `feed cancellation during hasNext stops before next or exhaustion`() {
        for (available in listOf(false, true)) {
            val signal = CancellationSignal()
            val iterator = mock<Iterator<VfsFile>> {
                on { hasNext() } doAnswer {
                    signal.cancel()
                    available
                }
            }
            assertFeedCanceled(signal, iterator)
            verify(iterator, never()).next()
        }
    }

    @Test
    fun `feed cancellation during next does not build a row`() {
        val signal = CancellationSignal()
        val iterator = mock<Iterator<VfsFile>> {
            on { hasNext() } doReturn true
            on { next() } doAnswer {
                signal.cancel()
                slowDirContent.first()
            }
        }
        assertFeedCanceled(signal, iterator)
        verify(schema, never()).files(any())
    }

    private fun assertFeedCanceled(signal: CancellationSignal, iterator: Iterator<VfsFile>) {
        val uri = Query.feedUriFor(feedSource { iterator }.uri)
        assertThrows<OperationCanceledException> {
            provider.query(uri, null, null, null, null, signal)?.close()
        }
    }

    private fun feedSource(create: () -> Iterator<VfsFile>): VfsDir {
        val uri = "schema://dir/with/feed".toUri()
        val dir = mock<VfsDir> {
            on { this.uri } doReturn uri
            on { getExtension(VfsExtensions.FEED) } doAnswer { create() }
        }
        resolver.stub { on { resolve(uri) } doReturn Result.success(dir) }
        return dir
    }
}

@Implements(NetworkManager::class)
class ShadowNetworkManager {

    companion object {
        val state = MutableStateFlow(true)

        @JvmStatic
        @Implementation
        fun initialize(ctx: Context) = Unit

        @JvmStatic
        @get:Implementation
        val networkAvailable: StateFlow<Boolean>
            get() = state
    }
}
