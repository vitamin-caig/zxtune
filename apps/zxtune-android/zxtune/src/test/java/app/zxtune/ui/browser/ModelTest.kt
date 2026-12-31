package app.zxtune.ui.browser

import android.net.Uri
import androidx.core.net.toUri
import app.zxtune.R
import app.zxtune.TestUtils.mockCollectorOf
import app.zxtune.fail
import app.zxtune.fs.provider.Schema
import app.zxtune.fs.provider.VfsProviderClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.KInOrder
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val testScope = TestScope()

    private val testUri = "scheme://host/path?query#fragment".toUri()
    private val testUriParentDir = "scheme://host/path".toUri()
    private val testUriRootDir = "scheme://host".toUri()
    private val testQuery = "file"

    private val testHierarchy = arrayOf(
        Schema.Content.Dir(testUri, "TestDir", "unused", "android.resource:/456".toUri(), false),
        Schema.Content.Dir(
            testUriParentDir,
            "ParentDir",
            "unused",
            "android.resource:/123".toUri(),
            false
        ),
        Schema.Content.Dir(testUriRootDir, "RootDir", "unused", null, false),
    )
    private val testRootDir = Schema.Content.Dir(Uri.EMPTY, "unused", "unused", null, false)

    private val testParents = listOf(
        BreadcrumbsEntry(testUriRootDir, "RootDir", null),
        BreadcrumbsEntry(testUriParentDir, "ParentDir", 123),
        BreadcrumbsEntry(testUri, "TestDir", 456)
    )
    private val testContent = listOf(
        ListingEntry.makeFolder(Uri.EMPTY, "Dir", "Nested dir", ListingEntry.DrawableIcon(234)),
        ListingEntry.makeFile(
            Uri.EMPTY,
            "File3",
            "Remote",
            "Unused",
            R.drawable.ic_browser_file_remote,
        ),
        ListingEntry.makeFile(
            Uri.EMPTY,
            "File4",
            "Track",
            "Unused",
            R.drawable.ic_browser_file_track,
        ),
        ListingEntry.makeFile(
            Uri.EMPTY,
            "File5",
            "Archive",
            "Unused",
            R.drawable.ic_browser_file_archive,
        ),
        ListingEntry.makeFile(Uri.EMPTY, "File", "Unsupported", "Unused", null),
        ListingEntry.makeFile(
            Uri.EMPTY,
            "File2",
            "Unknown",
            "Unused",
            R.drawable.ic_browser_file_unknown,
        ),
    )

    private val vfsClient = mock<VfsProviderClient> {
        on { observeNotifications(any()) } doReturn emptyFlow()
    }
    private val underTest = Model(mock(), vfsClient, dispatcher, dispatcher)
    private val stateObserver = testScope.mockCollectorOf(underTest.state)
    private val progressObserver = testScope.mockCollectorOf(underTest.progress)
    private val notificationsObserver = testScope.mockCollectorOf(underTest.notification)
    private val errorsObserver = testScope.mockCollectorOf(underTest.errors)
    private val playbacksObserver = testScope.mockCollectorOf(underTest.playbackEvents)
    private val allMocks = arrayOf(
        vfsClient,
        stateObserver,
        progressObserver,
        notificationsObserver,
        errorsObserver,
        playbacksObserver
    )

    @Before
    fun setUp() {
        // check state flows
        verify(stateObserver).invoke(argThat {
            assertTrue(breadcrumbs.isEmpty())
            assertTrue(entries.isEmpty())
            assertTrue(filter.isEmpty())
            assertEquals(Uri.EMPTY, this.uri)
            true
        })
        verify(progressObserver).invoke(null)
        verify(notificationsObserver).invoke(null)
        verifyNoMoreInteractions(*allMocks)
        clearInvocations(*allMocks)
    }

    @After
    fun tearDown() = verifyNoMoreInteractions(*allMocks)

    private fun execute(cmd: Model.() -> Unit) {
        underTest.cmd()
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `initial state`() {
        // Just check Before/After consistence
        execute {}
    }

    @Test
    fun `browse not resolved`() {
        execute {
            browse(testUri)
        }
        inOrder(vfsClient, progressObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) {
                resolveForBrowse(eq(testUri), any())
            }
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `browseParent initial`() {
        execute {
            browseParent()
        }
        inOrder(vfsClient, progressObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) {
                resolveForBrowse(eq(Uri.EMPTY), any())
            }
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `search initial`() {
        execute {
            search(testQuery)
        }
        inOrder(vfsClient, progressObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) {
                search(eq(Uri.EMPTY), eq(testQuery), any())
            }
            verify(progressObserver).invoke(null)
        }
        verify(stateObserver).invoke(matchState(Uri.EMPTY, emptyList()))
    }

    @Test
    fun `browse file`() {
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onProgress(Schema.Status.Progress(1, 2))
                    onProgress(Schema.Status.Progress(2, 2))
                    onFile(
                        Schema.Content.File(
                            it.getArgument(0),
                            "unused",
                            "unused",
                            null,
                            "unused",
                            Schema.Content.File.Type.UNKNOWN
                        )
                    )
                }
            }
        }
        execute {
            browse(testUri)
        }
        inOrder(vfsClient, progressObserver, playbacksObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) {
                resolveForBrowse(eq(testUri), any())
            }
            verify(progressObserver).invoke(50)
            verify(progressObserver).invoke(100)
            verify(playbacksObserver).invoke(testUri)
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `browse dir with feed`() {
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onProgress(Schema.Status.Progress(1, 200))
                    onProgress(Schema.Status.Progress(100, 200))
                    onDir(Schema.Content.Dir(it.getArgument(0), "unused", "unused", null, true))
                }
            }
        }
        execute {
            browse(testUri)
        }
        inOrder(vfsClient, progressObserver, playbacksObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(progressObserver).invoke(0)
            verify(progressObserver).invoke(50)
            verify(playbacksObserver).invoke(testUri)
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `browse dir with a file ancestor`() {
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onProgress(Schema.Status.Progress(5, 10))
                    onDir(testHierarchy[0])
                    onDir(testHierarchy[1])
                    onFile(Schema.Content.File(
                        testUriRootDir,
                        "RootDir",
                        "",
                        null,
                        "",
                        Schema.Content.File.Type.UNKNOWN
                    ))
                    onDir(testRootDir)
                }
            }
            on { list(any(), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onProgress(Schema.Status.Progress(2, 10))
                    testContent.forEach(this::feed)
                }
            }
        }
        execute {
            browse(testUri)
        }
        inOrder(vfsClient, progressObserver, stateObserver, notificationsObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(progressObserver).invoke(50)
            verifyBlocking(vfsClient) { list(eq(testUri), any()) }
            verify(progressObserver).invoke(20)
            verify(vfsClient).observeNotifications(testUri)
            verify(progressObserver).invoke(null)
            verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        }
    }

    @Test
    fun `provider cancellation clears browse progress without reporting an error`() {
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doThrow CancellationException("Canceled")
        }
        execute { browse(testUri) }

        inOrder(vfsClient, progressObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(progressObserver).invoke(null)
        }
        verifyNoMoreInteractions(errorsObserver, playbacksObserver)
    }

    @Test
    fun `browse failed`() {
        val err = IllegalArgumentException("Fail")
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doThrow err
        }
        execute {
            browse(testUri)
        }
        inOrder(vfsClient, progressObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(progressObserver).invoke(null)
        }
        verify(errorsObserver).invoke(requireNotNull(err.message))
    }

    @Test
    fun `browseParent with unlistable state`() {
        setContent(testParents, listOf())
        val err = IllegalArgumentException("unused")
        vfsClient.stub {
            onBlocking { list(eq(testParents[1].uri), any()) } doThrow err
        }
        execute {
            browseParent()
        }
        inOrder(vfsClient, stateObserver, progressObserver) {
            // setContent
            verifyState(testParents)
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { list(eq(testParents[1].uri), any()) }
            verifyBrowsed(testParents.subList(0, 1))
        }
    }

    private fun KInOrder.verifyBrowsed(
        parents: List<BreadcrumbsEntry>,
        contents: List<ListingEntry> = emptyList(),
    ) {
        (parents.lastOrNull()?.uri ?: Uri.EMPTY).let { stateUri ->
            verifyBlocking(vfsClient) { list(eq(stateUri), any()) }
            verify(vfsClient).observeNotifications(stateUri)
            verify(progressObserver).invoke(null)
            verify(stateObserver).invoke(matchState(stateUri, parents, contents))
        }
    }

    private fun KInOrder.verifyState(
        parents: List<BreadcrumbsEntry>,
        contents: List<ListingEntry> = emptyList()
    ) {
        (parents.lastOrNull()?.uri ?: Uri.EMPTY).let { stateUri ->
            verify(vfsClient).observeNotifications(stateUri)
            verify(stateObserver).invoke(matchState(stateUri, parents, contents))
        }
    }

    @Test
    fun `browseParent with good state`() {
        setContent(testParents, listOf())
        vfsClient.stub {
            on { resolveForBrowse(any(), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    val uri = it.getArgument<Uri>(0)
                    onDir(Schema.Content.Dir(uri, "unused", "unused", null, false))
                    if (uri != testHierarchy.last().uri) {
                        onDir(testHierarchy.last())
                    }
                }
            }
            on { observeNotifications(any()) } doAnswer {
                flowOf(
                    Schema.Notifications.Object("Notification for ${it.getArgument<Uri>(0)}", null)
                )
            }
        }
        execute {
            browseParent()
        }
        execute {
            browseParent()
        }
        inOrder(
            vfsClient,
            stateObserver,
            progressObserver,
            notificationsObserver
        ) {
            // setContent
            verifyState(testParents)
            testParents[1].uri.let { parentUri ->
                verify(progressObserver).invoke(-1)
                verifyBlocking(vfsClient) { list(eq(parentUri), any()) }
                verify(vfsClient).observeNotifications(parentUri)
                verify(notificationsObserver).invoke(argThat {
                    message == "Notification for $parentUri" && action == null
                })
                verify(progressObserver).invoke(null)
                verify(stateObserver).invoke(matchState(parentUri, testParents.subList(0, 2)))
            }
            testParents[0].uri.let { parentUri ->
                verify(progressObserver).invoke(-1)
                verifyBlocking(vfsClient) { list(eq(parentUri), any()) }
                verify(vfsClient).observeNotifications(parentUri)
                verify(notificationsObserver).invoke(argThat {
                    message == "Notification for $parentUri" && action == null
                })
                verify(progressObserver).invoke(null)
                verify(stateObserver).invoke(matchState(parentUri, testParents.subList(0, 1)))
            }
        }
    }

    @Test
    fun `browseParent with single dir`() {
        // Root uri should be resolved and listed
        val parents = testParents.subList(0, 1)
        setContent(parents, emptyList())
        vfsClient.stub {
            onBlocking { resolveForBrowse(eq(Uri.EMPTY), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onDir(testRootDir)
                }
            }
        }
        execute {
            browseParent()
        }
        inOrder(vfsClient, progressObserver, stateObserver) {
            // setContent
            verifyState(parents)
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(Uri.EMPTY), any()) }
            verifyBrowsed(emptyList())
        }
    }

    @Test
    fun `browseParent accepts existing empty parent`() {
        setContent(testParents, emptyList())
        vfsClient.stub {
            onBlocking { list(eq(testParents[1].uri), any()) } doAnswer { Unit }
        }
        execute {
            browseParent()
        }
        inOrder(vfsClient, stateObserver, progressObserver) {
            // setContent
            verifyState(testParents)
            verify(progressObserver).invoke(-1)
            verifyBrowsed(testParents.subList(0, 2))
        }
        verifyBlocking(vfsClient, never()) { list(eq(testParents[0].uri), any()) }
    }

    @Test
    fun `browseParent propagates listing cancellation`() {
        setContent(testParents, emptyList())
        val cancellation = CancellationException("canceled")
        vfsClient.stub {
            onBlocking { list(eq(testParents[1].uri), any()) } doThrow cancellation
        }
        execute {
            browseParent()
        }
        inOrder(vfsClient, stateObserver, progressObserver) {
            // setContent
            verifyState(testParents)
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { list(eq(testParents[1].uri), any()) }
            verify(progressObserver).invoke(null)
        }
        verifyBlocking(vfsClient, never()) { list(eq(testParents[0].uri), any()) }
        verify(stateObserver, times(1)).invoke(any())
    }

    // Published state has no query field since it's for filtering
    @Test
    fun `search with state`() {
        val noResultQuery = "Unused"
        val matchedContent = listOf(testContent[1], testContent[2])
        vfsClient.stub {
            on { search(any(), eq(testQuery), any()) } doAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(2)) {
                    CoroutineScope(dispatcher).launch {
                        matchedContent.forEach { entry ->
                            delay(1000)
                            feed(entry)
                        }
                    }
                    dispatcher.scheduler.advanceUntilIdle()
                }
            }
        }
        setContent(testParents, testContent)
        execute {
            search(noResultQuery)
        }
        execute {
            search(testQuery)
        }
        inOrder(vfsClient, stateObserver, progressObserver) {
            // setContent
            verifyState(testParents, testContent)
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { search(eq(testUri), eq(noResultQuery), any()) }
            verify(progressObserver).invoke(null)
            verify(stateObserver).invoke(matchState(testUri, testParents))

            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { search(eq(testUri), eq(testQuery), any()) }
            verify(stateObserver).invoke(matchState(testUri, testParents))
            verify(stateObserver).invoke(
                matchState(
                    testUri,
                    testParents,
                    matchedContent.subList(0, 1)
                )
            )
            verify(stateObserver).invoke(matchState(testUri, testParents, matchedContent))
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `search uses the published directory before the state reducer catches up`() {
        execute {
            updateContent(testParents, testContent)
            search(testQuery)
        }
        verifyBlocking(vfsClient) { search(eq(testUri), eq(testQuery), any()) }
        clearInvocations(*allMocks)
    }

    @Test
    fun `search failed`() {
        val err = IllegalArgumentException("Fail")
        vfsClient.stub {
            on { search(any(), any(), any()) } doThrow err
        }
        setContent(testParents, testContent)
        execute {
            search(testQuery)
        }
        inOrder(vfsClient, stateObserver, progressObserver, errorsObserver) {
            // setContent
            verifyState(testParents, testContent)
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { search(eq(testUri), eq(testQuery), any()) }
            verify(errorsObserver).invoke(checkNotNull(err.message))
            verify(progressObserver).invoke(null)
            verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        }
    }

    @Test
    fun `cancelled search cannot cancel the replacing browse`() {
        val finishBrowse = CompletableDeferred<Unit>()
        vfsClient.stub {
            onBlocking { search(eq(Uri.EMPTY), eq(testQuery), any()) } doSuspendableAnswer {
                awaitCancellation()
            }
            onBlocking { resolveForBrowse(eq(testUri), any()) } doSuspendableAnswer {
                finishBrowse.await()
                it.getArgument<VfsProviderClient.ListingCallback>(1).onFile(
                    Schema.Content.File(
                        testUri,
                        "file",
                        "",
                        null,
                        "",
                        Schema.Content.File.Type.UNKNOWN
                    )
                )
            }
        }

        execute { search(testQuery) }
        verify(stateObserver).invoke(matchState(Uri.EMPTY, emptyList()))
        execute { browse(testUri) }
        verifyNoMoreInteractions(playbacksObserver)
        execute { cancelSearch() }
        execute { finishBrowse.complete(Unit) }

        inOrder(vfsClient, progressObserver, playbacksObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { search(eq(Uri.EMPTY), eq(testQuery), any()) }
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(playbacksObserver).invoke(testUri)
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `close during playable browse restores directory without cancelling browse`() {
        val finishBrowse = CompletableDeferred<Unit>()
        val found = Schema.Content.File(
            testUri,
            "found",
            "",
            null,
            "",
            Schema.Content.File.Type.TRACK
        )
        vfsClient.stub {
            onBlocking { search(eq(testUri), eq(testQuery), any()) } doSuspendableAnswer {
                it.getArgument<VfsProviderClient.ListingCallback>(2).onFile(found)
            }
            onBlocking { resolveForBrowse(eq(testUri), any()) } doSuspendableAnswer {
                finishBrowse.await()
                it.getArgument<VfsProviderClient.ListingCallback>(1).onFile(found)
            }
        }
        setContent(testParents, testContent)
        execute { search(testQuery) }
        verify(stateObserver).invoke(argThat { entries.singleOrNull()?.title == "found" })
        clearInvocations(*allMocks)
        execute { browse(testUri) }
        execute { cancelSearch() }
        verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        verify(progressObserver).invoke(-1)
        verifyNoMoreInteractions(progressObserver, playbacksObserver)
        execute { finishBrowse.complete(Unit) }
        verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
        verify(playbacksObserver).invoke(testUri)
        verify(progressObserver).invoke(null)
    }

    @Test
    fun `superseded search does not report a late failure`() {
        vfsClient.stub {
            onBlocking { search(eq(Uri.EMPTY), eq(testQuery), any()) } doSuspendableAnswer {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    throw IllegalStateException("late failure")
                }
            }
        }
        execute { search(testQuery) }
        execute { browse(testUri) }
        verifyNoMoreInteractions(errorsObserver)
        clearInvocations(*allMocks)
    }

    @Test
    fun `retired search results cannot replace the new listing`() {
        lateinit var searchCallback: VfsProviderClient.ListingCallback
        vfsClient.stub {
            onBlocking { search(eq(Uri.EMPTY), eq(testQuery), any()) } doSuspendableAnswer {
                searchCallback = it.getArgument(2)
                awaitCancellation()
            }
            onBlocking { resolveForBrowse(eq(testUri), any()) } doSuspendableAnswer {
                testHierarchy.forEach(it.getArgument<VfsProviderClient.ListingCallback>(1)::onDir)
            }
            on { list(eq(testUri), any()) } doAnswer {
                testContent.forEach(it.getArgument<VfsProviderClient.ListingCallback>(1)::feed)
            }
        }
        execute { search(testQuery) }
        execute { browse(testUri) }
        verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        clearInvocations(*allMocks)

        execute {
            searchCallback.onFile(
                Schema.Content.File(testUri, "late", "", null, "", Schema.Content.File.Type.TRACK)
            )
        }
        verifyNoMoreInteractions(stateObserver)
    }

    @Test
    fun `closing search cancels it before the worker starts`() {
        setContent(testParents, testContent)
        clearInvocations(*allMocks)
        execute {
            search(testQuery)
            cancelSearch()
        }
        verifyBlocking(vfsClient, never()) { search(any(), any(), any()) }
        verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        inOrder(progressObserver) {
            verify(progressObserver).invoke(-1)
            verify(progressObserver).invoke(null)
        }
    }

    @Test
    fun `already published search results cannot overtake a listing reset`() {
        lateinit var searchCallback: VfsProviderClient.ListingCallback
        vfsClient.stub {
            onBlocking { search(eq(testUri), eq(testQuery), any()) } doSuspendableAnswer {
                searchCallback = it.getArgument(2)
                awaitCancellation()
            }
        }
        setContent(testParents, testContent)
        execute { search(testQuery) }
        clearInvocations(*allMocks)

        execute {
            searchCallback.onFile(
                Schema.Content.File(testUri, "queued", "", null, "", Schema.Content.File.Type.TRACK)
            )
            cancelSearch()
        }

        verify(stateObserver).invoke(matchState(testUri, testParents, testContent))
        verify(progressObserver).invoke(null)
    }

    @Test
    fun `queued requests with cancellation`() {
        val slowUri = Uri.parse("slow://")
        val slowStarted = CompletableDeferred<Unit>()
        val slowCancelled = CompletableDeferred<Unit>()
        lateinit var slowCallback: VfsProviderClient.ListingCallback
        vfsClient.stub {
            onBlocking { resolveForBrowse(eq(slowUri), any()) } doSuspendableAnswer {
                slowCallback = it.getArgument(1)
                slowStarted.complete(Unit)
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    slowCancelled.complete(Unit)
                    throw e
                }
            }
            onBlocking { resolveForBrowse(eq(testUri), any()) } doSuspendableAnswer {
                with(it.getArgument<VfsProviderClient.ListingCallback>(1)) {
                    onFile(
                        Schema.Content.File(
                            it.getArgument(0),
                            "unused",
                            "unused",
                            null,
                            "unused",
                            Schema.Content.File.Type.UNKNOWN
                        )
                    )
                }
            }
        }
        execute {
            browse(slowUri)
        }
        assertTrue(slowStarted.isCompleted)
        assertFalse(slowCancelled.isCompleted)
        execute {
            browse(testUri)
        }
        assertTrue(slowCancelled.isCompleted)
        execute {
            slowCallback.onProgress(Schema.Status.Progress(1, 2))
        }
        inOrder(vfsClient, progressObserver, playbacksObserver) {
            verify(progressObserver).invoke(-1)
            verifyBlocking(vfsClient) { resolveForBrowse(eq(slowUri), any()) }
            verifyBlocking(vfsClient) { resolveForBrowse(eq(testUri), any()) }
            verify(playbacksObserver).invoke(testUri)
            verify(progressObserver).invoke(null)
        }
        verifyNoMoreInteractions(progressObserver)
    }

    @Test
    fun filtering() {
        setContent(testParents, testContent)
        execute {
            filter = "uN"
        }
        execute {
            filter = "uNk"
        }
        execute {
            filter = "e23"
        }
        inOrder(vfsClient, stateObserver) {
            // setContent
            verifyState(testParents, testContent)

            verify(stateObserver).invoke(
                matchState(testUri, testParents, testContent.takeLast(2), "uN")
            )
            verify(stateObserver).invoke(
                matchState(testUri, testParents, testContent.takeLast(1), "uNk")
            )
            verify(stateObserver).invoke(
                matchState(testUri, testParents, filter = "e23")
            )
        }
    }

    private fun setContent(breadCrumbs: List<BreadcrumbsEntry>, entries: List<ListingEntry>) {
        CoroutineScope(dispatcher).launch {
            underTest.updateContent(breadCrumbs, entries)
        }
        dispatcher.scheduler.advanceUntilIdle()
    }
}

private fun matchState(
    uri: Uri,
    breadCrumbs: List<BreadcrumbsEntry>,
    entries: List<ListingEntry> = listOf(),
    filter: String = ""
) = argThat<Model.State> {
    uri == this.uri && breadCrumbs == this.breadcrumbs && entries == this.entries &&
        filter == this.filter
}

private fun VfsProviderClient.ListingCallback.feed(entry: ListingEntry) = with(entry) {
    details?.let {
        onFile(
            Schema.Content.File(
                uri,
                title,
                description,
                icon?.toUri(),
                it,
                fileTypeByIcon(additionalIcon)
            )
        )
    } ?: onDir(Schema.Content.Dir(uri, title, description, icon?.toUri(), false))
}

private fun ListingEntry.Icon.toUri() = when (this) {
    is ListingEntry.DrawableIcon -> "android.resource:/$id".toUri()
    is ListingEntry.LoadableIcon -> uri
}

private fun fileTypeByIcon(icon: Int?) = when (icon) {
    null -> Schema.Content.File.Type.UNSUPPORTED
    R.drawable.ic_browser_file_unknown -> Schema.Content.File.Type.UNKNOWN
    R.drawable.ic_browser_file_remote -> Schema.Content.File.Type.REMOTE
    R.drawable.ic_browser_file_track -> Schema.Content.File.Type.TRACK
    R.drawable.ic_browser_file_archive -> Schema.Content.File.Type.ARCHIVE
    else -> fail("Unexpected icon")
}
