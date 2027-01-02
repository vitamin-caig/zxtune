package app.zxtune.fs.provider

import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.Settings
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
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
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.spy
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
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
    private val realSchema = SchemaSource()
    private val schema = mock<SchemaSource> {
        on { resolved(any(), any()) } doAnswer {
            realSchema.resolved(it.getArgument(0), it.getArgument(1))
        }
        on { resolved(any()) } doAnswer {
            when (val arg = it.getArgument<VfsObject>(0)) {
                is VfsDir -> convert(arg)
                is VfsFile -> convert(arg)
                else -> null
            }
        }
        on { resolved(track) } doReturn convert(track).copy(type = Schema.Content.File.Type.TRACK)
        on { resolved(feedParent) } doReturn convert(feedParent).copy(hasFeed = true)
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
    }

    @Test
    fun `idle resolve and listing status requests return an empty status cursor`() {
        for (request in listOf(Query.forResolve(fastUri), Query.forListing(fastUri))) {
            val uri = request.providerUri
            val projection = Schema.Status.COLUMNS.copyOf()
            checkNotNull(provider.query(uri, projection, null, null, null)).use {
                assertEquals(Schema.Status.COLUMNS.toList(), it.columnNames.toList())
                assertEquals(0, it.count)
            }
        }
    }

    @Test
    fun `concurrent resolve clients share lookup but keep separate cursors`() {
        val request = Query.forResolve(fastUri)
        val first = request.withClientId("first").providerUri
        val second = request.withClientId("second").providerUri
        val abandoned = request.withClientId("abandoned").providerUri
        val signal = CancellationSignal()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(3)
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 10)
                started.countDown()
                check(finish.await(5, SECONDS))
                Result.success(fastDir)
            }
        }
        try {
            val original = workers.submit {
                assertThrows<OperationCanceledException> {
                    provider.query(abandoned, null, null, null, null, signal)?.close()
                }
            }
            assertTrue(started.await(5, SECONDS))
            val full = workers.submit<Cursor?> {
                provider.query(first, null, null, null, null)
            }
            val projected = workers.submit<Cursor?> {
                provider.query(second, Schema.Resolve.BROWSE_COLUMNS, null, null, null)
            }
            val expected = Schema.Status.Progress(1, 10)
            val deadline = System.nanoTime() + SECONDS.toNanos(3)
            while ((readProgress(first) != expected || readProgress(second) != expected) &&
                System.nanoTime() < deadline
            ) {
                Thread.sleep(5)
            }
            assertEquals(expected, readProgress(first))
            assertEquals(expected, readProgress(second))
            signal.cancel()
            original.get(5, SECONDS)
            assertEquals(null, readProgress(abandoned))
            finish.countDown()
            checkNotNull(full.get(5, SECONDS)).use {
                assertTrue(it.moveToFirst())
                assertEquals(convert(fastDir), Schema.Object.parse(it))
            }
            checkNotNull(projected.get(5, SECONDS)).use {
                assertEquals(Schema.Resolve.BROWSE_COLUMNS.toList(), it.columnNames.toList())
                assertTrue(it.moveToFirst())
            }
            verify(resolver).resolve(eq(fastUri), any())
        } finally {
            finish.countDown()
            workers.shutdownNow()
        }
        assertEquals(null, readProgress(first))
        assertEquals(null, readProgress(second))
    }

    @Test
    fun `cancellation removes resolve progress before the worker exits`() {
        val uri = Query.forResolve(fastUri).withClientId("client").providerUri
        val signal = CancellationSignal()
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 10)
                signal.cancel()
                assertEquals(null, readProgress(uri))
                Result.success(null)
            }
        }
        assertThrows<OperationCanceledException> {
            provider.query(uri, null, null, null, null, signal)
        }
    }

    @Test
    fun `cancelled listing drops the result after row conversion`() {
        val signal = CancellationSignal()
        schema.stub {
            on { files(any()) } doAnswer {
                signal.cancel()
                it.getArgument<List<VfsFile>>(0).map(::convert)
            }
        }
        assertThrows<OperationCanceledException> {
            provider.query(Query.forListing(fastUri).providerUri, null, null, null, null, signal)
        }
    }

    @Test
    fun `resolve cancelled while detaching listener does not return a miss`() {
        val signal = spy(CancellationSignal())
        doAnswer {
            signal.cancel()
            it.callRealMethod()
        }.whenever(signal).setOnCancelListener(isNull())
        resolver.stub {
            on { resolve(eq(fastUri), any()) } doReturn Result.success(null)
        }
        assertThrows<OperationCanceledException> {
            provider.query(Query.forResolve(fastUri).providerUri, null, null, null, null, signal)
        }
    }

    @Test
    fun `idle search observer does not run a primary search`() {
        val uri = Query.forSearch(fastUri, "object").providerUri
        assertEquals(null, provider.query(uri, Schema.Content.COLUMNS, null, null, null))
        assertEquals(null, readProgress(uri))
        verify(resolver, times(0)).resolve(fastUri)
        provider.query(uri, null, null, null, null)?.close()
        verify(resolver).resolve(fastUri)
    }

    @Test
    fun `cancelled search can no longer be drained before the worker exits`() {
        val uri = Query.forSearch(fastUri, "object").providerUri
        val signal = CancellationSignal()
        var drained: Int? = null
        var status: Pair<List<String>, Int>? = null
        val engine = object : VfsExtensions.SearchEngine {
            override fun find(query: String, visitor: VfsExtensions.SearchEngine.Visitor) {
                visitor.onFile(TestFile(1, "object"))
                signal.cancel()
                drained = provider.query(uri, Schema.Content.COLUMNS, null, null, null)?.use {
                    it.count
                }
                status = provider.query(uri, Schema.Status.COLUMNS, null, null, null)?.use {
                    it.columnNames.toList() to it.count
                }
            }
        }
        val dir = object : TestDir(1) {
            override fun getExtension(id: String) =
                if (id == VfsExtensions.SEARCH_ENGINE) engine else super.getExtension(id)
        }
        resolver.stub { on { resolve(fastUri) } doReturn Result.success(dir) }
        assertThrows<OperationCanceledException> {
            provider.query(uri, null, null, null, null, signal)?.close()
        }
        assertEquals(null, drained)
        assertEquals(Schema.Status.COLUMNS.toList() to 0, status)
    }

    @Test
    fun `search cancelled during starting lookup does not return empty success`() {
        val signal = CancellationSignal()
        resolver.stub {
            on { resolve(fastUri) } doAnswer {
                signal.cancel()
                Result.success(null)
            }
        }
        val request = Query.forSearch(fastUri, "object").providerUri
        assertThrows<OperationCanceledException> {
            provider.query(request, null, null, null, null, signal)?.close()
        }
    }

    @Test
    fun `cancelled directory lookup does not start search or listing`() {
        val dir = mock<VfsDir>()
        for (request in listOf(Query.forSearch(fastUri, "object"), Query.forListing(fastUri))) {
            val signal = CancellationSignal()
            resolver.stub {
                on { resolve(fastUri) } doAnswer {
                    signal.cancel()
                    Result.success(dir)
                }
            }
            assertThrows<OperationCanceledException> {
                provider.query(request.providerUri, null, null, null, null, signal)?.close()
            }
        }
        verifyNoMoreInteractions(dir)
    }

    @Test
    fun `search drain conversion failure does not hide cancellation`() {
        val signal = CancellationSignal()
        val request = Query.forSearch(fastUri, "object").providerUri
        val file = object : TestFile(1, "object") {
            override val name: String
                get() {
                    signal.cancel()
                    throw IllegalStateException("Conversion failed")
                }
        }
        val engine = object : VfsExtensions.SearchEngine {
            override fun find(query: String, visitor: VfsExtensions.SearchEngine.Visitor) {
                visitor.onFile(file)
                assertThrows<OperationCanceledException> {
                    provider.query(
                        request,
                        Schema.Content.COLUMNS,
                        null,
                        null,
                        null,
                        signal
                    )?.close()
                }
            }
        }
        val dir = object : TestDir(1) {
            override fun getExtension(id: String) =
                if (id == VfsExtensions.SEARCH_ENGINE) engine else super.getExtension(id)
        }
        resolver.stub { on { resolve(fastUri) } doReturn Result.success(dir) }
        checkNotNull(provider.query(request, null, null, null, null)).use {
            assertEquals(0, it.count)
        }
    }

    @Test
    fun `overlapping search observers only drain their own results`() {
        val request = Query.forSearch(fastUri, "object")
        val first = request.withClientId("first").providerUri
        val second = request.withClientId("second").providerUri
        val firstFile = TestFile(1, "object")
        val secondFile = TestFile(2, "object")
        var searches = 0
        fun poll(request: Uri, file: VfsFile) {
            assertEquals(null, readProgress(request))
            checkNotNull(provider.query(request, Schema.Content.COLUMNS, null, null, null)).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(convert(file), Schema.Object.parse(it))
            }
        }
        val engine = object : VfsExtensions.SearchEngine {
            override fun find(query: String, visitor: VfsExtensions.SearchEngine.Visitor) {
                if (++searches == 1) {
                    visitor.onFile(firstFile)
                    checkNotNull(provider.query(second, null, null, null, null)).use {
                        assertEquals(0, it.count)
                    }
                } else {
                    visitor.onFile(secondFile)
                    val cancelled = CancellationSignal().apply { cancel() }
                    assertThrows<OperationCanceledException> {
                        provider.query(
                            first,
                            Schema.Content.COLUMNS,
                            null,
                            null,
                            null,
                            cancelled
                        )?.close()
                    }
                    poll(first, firstFile)
                    poll(second, secondFile)
                }
            }
        }
        val dir = object : TestDir(1) {
            override fun getExtension(id: String) =
                if (id == VfsExtensions.SEARCH_ENGINE) engine else super.getExtension(id)
        }
        resolver.stub { on { resolve(fastUri) } doReturn Result.success(dir) }
        checkNotNull(provider.query(first, null, null, null, null)).use {
            assertEquals(0, it.count)
        }
        assertEquals(2, searches)
    }

    private fun readProgress(uri: Uri) =
        checkNotNull(provider.query(uri, Schema.Status.COLUMNS, null, null, null)).use {
            if (it.moveToFirst()) Schema.Object.parse(it) else null
        }

    @Test
    fun `resolve cancellation during error conversion does not return an error row`() {
        val signal = CancellationSignal()
        val failure = object : IOException() {
            override val message: String
                get() {
                    signal.cancel()
                    return "Failed to resolve"
                }
        }
        resolver.stub { on { resolve(eq(fastUri), any()) } doReturn Result.failure(failure) }
        val uri = Query.forResolve(fastUri).providerUri
        assertThrows<OperationCanceledException> {
            provider.query(uri, null, null, null, null, signal)?.close()
        }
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
    fun `resolve keeps file type and feed ancestry`() = runTest {
        underTest.resolve(track.uri, listingCallback)
        inOrder(listingCallback) {
            verify(
                listingCallback
            ).onFile(convert(track).copy(type = Schema.Content.File.Type.TRACK))
            verify(listingCallback).onDir(convert(feedParent).copy(hasFeed = true))
        }
    }

    @Test
    fun `projected browse returns the playable target and parents without fetching thumbnails`() =
        runTest {
            val album = object : TestDir(200) {
                override val parent = fastDir
                override fun getExtension(id: String): Any? = when (id) {
                    VfsExtensions.ICON_URI -> throw IOException("Thumbnail lookup failed")
                    else -> super.getExtension(id)
                }
            }
            val feed = object : TestDir(202) {
                override val parent = album
                override fun getExtension(id: String): Any? = when (id) {
                    VfsExtensions.ICON -> 42
                    VfsExtensions.FEED -> emptyList<VfsFile>().iterator()
                    else -> super.getExtension(id)
                }
            }
            val song = object : TestFile(201, "") {
                override val parent = feed
                override val size: String
                    get() = error("Size was not requested")
            }
            doReturn(convert(track).copy(uri = song.uri)).whenever(schema).resolved(song)
            schema.stub {
                on { resolved(album) } doAnswer { realSchema.resolved(album) }
            }
            resolver.stub { on { resolve(eq(song.uri), any()) } doReturn Result.success(song) }

            val fullError = assertThrows<Exception> { underTest.resolve(song.uri, listingCallback) }
            assertEquals("Thumbnail lookup failed", fullError.message)
            verifyNoMoreInteractions(listingCallback)

            underTest.resolveForBrowse(song.uri, listingCallback)
            inOrder(listingCallback) {
                verify(listingCallback).onFile(
                    Schema.Content.File(
                        song.uri,
                        song.name,
                        "",
                        null,
                        "",
                        Schema.Content.File.Type.UNKNOWN
                    )
                )
                verify(listingCallback).onDir(
                    convert(feed).copy(
                        description = "",
                        icon = Uri.parse("android.resource:/42"),
                        hasFeed = true
                    )
                )
                verify(listingCallback).onDir(convert(album).copy(description = ""))
                verify(listingCallback).onDir(convert(fastDir).copy(description = ""))
            }
        }

    @Test
    fun `requested ancestor field failure rejects all projected rows`() = runTest {
        val album = object : TestDir(200) {
            override fun getExtension(id: String): Any? = when (id) {
                VfsExtensions.ICON -> throw IOException("Drawable lookup failed")
                else -> super.getExtension(id)
            }
        }
        val song = object : TestFile(201, "") {
            override val parent = album
        }
        resolver.stub { on { resolve(eq(song.uri), any()) } doReturn Result.success(song) }

        val failure =
            assertThrows<Exception> { underTest.resolveForBrowse(song.uri, listingCallback) }
        assertEquals("Drawable lookup failed", failure.message)
        verifyNoMoreInteractions(listingCallback)

        val columns = arrayOf(Schema.Resolve.NAME, Schema.Resolve.URI)
        val uri = Query.forResolve(song.uri).providerUri
        checkNotNull(provider.query(uri, columns, null, null, null)).use {
            assertTrue(columns.contentEquals(it.columnNames))
            assertTrue(it.moveToNext())
            assertEquals(song.name, it.getString(0))
            assertEquals(song.uri.toString(), it.getString(1))
            assertTrue(it.moveToNext())
            assertEquals(album.name, it.getString(0))
        }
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
        val ex = assertThrows<Exception> {
            underTest.list(unknownUri, listingCallback)
        }
        assertEquals("Directory unavailable: $unknownUri", ex.message)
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
