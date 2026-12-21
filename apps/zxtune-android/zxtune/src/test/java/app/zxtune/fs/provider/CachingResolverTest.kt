package app.zxtune.fs.provider

import android.net.Uri
import android.os.OperationCanceledException
import android.util.Log.WARN
import app.zxtune.fs.ShadowVfsArchive
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsFile
import app.zxtune.utils.ProgressCallback
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVfsArchive::class])
class CachingResolverTest {

    private val fileUri = mock<Uri>()
    private val dirUri = mock<Uri>()
    private val archivedFileUri = mock<Uri>()
    private val unknownUri = mock<Uri>()

    private val file = mock<VfsFile>()
    private val dir = mock<VfsDir>()
    private val archivedFile = mock<VfsFile>()

    private val progress = mock<ProgressCallback>()

    init {
        ShadowVfsArchive.doResolve.stub {
            on { invoke(eq(fileUri), anyOrNull()) } doReturn file
            on { invoke(eq(dirUri), anyOrNull()) } doReturn dir
            on { invoke(eq(archivedFileUri), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(3, 4)
                archivedFile
            }
        }
    }

    @Before
    fun setUp() = clearInvocations(ShadowVfsArchive.doResolve, progress)

    @After
    fun tearDown() = verifyNoMoreInteractions(ShadowVfsArchive.doResolve, progress)

    @Test
    fun `cache eviction`() {
        with(CachingResolver(1)) {
            assertEquals(0, cache.size())

            // miss, put
            assertEquals(file, resolve(fileUri, progress).getOrThrow())
            // hit
            assertEquals(file, resolve(fileUri).getOrThrow())
            // miss, put, evict
            assertEquals(dir, resolve(dirUri, progress).getOrThrow())
            // hit
            assertEquals(dir, resolve(dirUri).getOrThrow())
            // miss, put, evict
            assertEquals(file, resolve(fileUri, progress).getOrThrow())
            // miss
            assertEquals(null, resolve(unknownUri).getOrThrow())
            // miss
            assertEquals(null, resolve(unknownUri, progress).getOrThrow())
            assertEquals(3, cache.putCount())
            assertEquals(2, cache.hitCount())
            assertEquals(1, cache.size())
            assertEquals(5, cache.missCount())
            assertEquals(2, cache.evictionCount())
        }

        inOrder(ShadowVfsArchive.doResolve, progress) {
            verify(ShadowVfsArchive.doResolve).invoke(fileUri, progress)
            verify(ShadowVfsArchive.doResolve).invoke(dirUri, progress)
            verify(ShadowVfsArchive.doResolve).invoke(fileUri, progress)
            verify(ShadowVfsArchive.doResolve).invoke(unknownUri, null)
            verify(ShadowVfsArchive.doResolve).invoke(unknownUri, progress)
        }
    }

    @Test
    fun `unforced file lookup does not bypass forced archive analysis`() {
        ShadowVfsArchive.doResolve.stub {
            on { invoke(fileUri, progress) } doReturn dir
        }
        val resolver = CachingResolver()
        assertSame(file, resolver.resolve(fileUri).getOrThrow())
        assertSame(dir, resolver.resolve(fileUri, progress).getOrThrow())
        assertSame(dir, resolver.resolve(fileUri).getOrThrow())
        inOrder(ShadowVfsArchive.doResolve) {
            verify(ShadowVfsArchive.doResolve).invoke(fileUri, null)
            verify(ShadowVfsArchive.doResolve).invoke(fileUri, progress)
        }
    }

    @Test
    fun `forced resolving`() {
        with(CachingResolver(1)) {
            // miss
            assertEquals(null, resolve(archivedFileUri).getOrThrow())
            // miss, put
            assertEquals(archivedFile, resolve(archivedFileUri, progress).getOrThrow())
            // hit
            assertEquals(archivedFile, resolve(archivedFileUri).getOrThrow())

            assertEquals(1, cache.putCount())
            assertEquals(1, cache.hitCount())
            assertEquals(1, cache.size())
            assertEquals(2, cache.missCount())
            assertEquals(0, cache.evictionCount())
        }
        inOrder(ShadowVfsArchive.doResolve, progress) {
            verify(ShadowVfsArchive.doResolve).invoke(archivedFileUri, null)
            verify(ShadowVfsArchive.doResolve).invoke(archivedFileUri, progress)
            verify(progress).onProgressUpdate(3, 4)
        }
    }

    @Test
    fun `lookup failures and misses are distinct and not cached`() {
        val failure = IOException("Offline")
        ShadowVfsArchive.doResolve.stub {
            on { invoke(unknownUri, null) } doAnswer { throw ShadowVfsArchive.unresolved() }
            on { invoke(unknownUri, progress) } doAnswer { throw failure }
        }
        val resolver = CachingResolver(1)
        assertEquals(null, resolver.resolve(unknownUri).getOrThrow())
        assertSame(failure, resolver.resolve(unknownUri, progress).exceptionOrNull())
        val warnings = ShadowLog.getLogsForTag(CachingResolver::class.java.name)
            .filter { it.type == WARN }
        assertSame(failure, warnings.single().throwable)
        assertEquals(0, resolver.cache.size())
        verify(ShadowVfsArchive.doResolve).invoke(unknownUri, null)
        verify(ShadowVfsArchive.doResolve).invoke(unknownUri, progress)
    }

    @Test
    fun `progress cancellation escapes the result`() {
        val cancellation = OperationCanceledException()
        progress.stub { on { onProgressUpdate(3, 4) } doThrow cancellation }
        val resolver = CachingResolver(1)
        assertSame(cancellation, assertThrows(OperationCanceledException::class.java) {
            resolver.resolve(archivedFileUri, progress)
        })
        assertEquals(false, ShadowLog.getLogsForTag(CachingResolver::class.java.name).any {
            it.type == WARN
        })
        assertEquals(0, resolver.cache.size())
        verify(ShadowVfsArchive.doResolve).invoke(archivedFileUri, progress)
        verify(progress).onProgressUpdate(3, 4)
    }
}
