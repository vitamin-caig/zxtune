package app.zxtune.core

import android.net.Uri
import android.os.OperationCanceledException
import android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ART_URI
import app.zxtune.MainApplication
import app.zxtune.R
import app.zxtune.core.jni.Api
import app.zxtune.coverart.CoverartService
import app.zxtune.coverart.Provider
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsExtensions
import app.zxtune.fs.VfsFile
import app.zxtune.use
import app.zxtune.utils.getParcelableCompat
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CoreLoadTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun resetApi() {
        Api.loaderCache.set(null)
    }

    @Test
    fun `exact load makes embedded art available for a cold URI alias`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        MainApplication.initialize(app)
        val picture = app.resources.openRawResource(R.drawable.ic_launcher).use { it.readBytes() }
        val module = mock<Module> {
            on { getProperty(ModuleAttributes.PICTURE, null as ByteArray?) } doReturn picture
        }
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val alias = Identifier(Uri.fromFile(file), "#2")
        setModule(alias.subPath, module)

        withContext(Dispatchers.IO) {
            val canonical = Identifier(Vfs.resolve(alias.dataLocation).uri, alias.subPath)
            assertNotEquals(alias, canonical)
            val covers = CoverartService.get()
            assertNull(covers.coverArtUriOf(alias))
            assertNull(covers.coverArtUriOf(canonical))

            Scanner.loadExact(alias).use { assertSame(module, this) }

            val canonicalArt = covers.coverArtUriOf(canonical)
            assertNotNull("Exact load must register embedded art", canonicalArt)
            val mediaUris = Provider().call(Provider.METHOD_GET_MEDIA_URIS, alias.toString(), null)
            assertEquals(canonicalArt, mediaUris?.getParcelableCompat<Uri>(METADATA_KEY_ART_URI))
        }
    }

    @Test
    fun `media art prefers the exact request key over the resolved URI`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        MainApplication.initialize(app)
        val alias = Identifier(Uri.fromFile(temp.newFile()), "#2")
        fun picture(size: Int) = ByteArrayOutputStream().apply {
            check(ImageIO.write(BufferedImage(size, size, BufferedImage.TYPE_INT_RGB), "png", this))
        }.toByteArray()

        withContext(Dispatchers.IO) {
            val resolved = Identifier(Vfs.resolve(alias.dataLocation).uri, alias.subPath)
            assertNotEquals(alias, resolved)
            val covers = CoverartService.get()
            covers.addPicture(alias, picture(2))
            covers.addPicture(resolved, picture(3))
            val requestedArt = covers.coverArtUriOf(alias)
            val resolvedArt = covers.coverArtUriOf(resolved)
            assertNotNull(requestedArt)
            assertNotNull(resolvedArt)
            assertNotEquals(requestedArt, resolvedArt)

            val mediaUris = Provider().call(Provider.METHOD_GET_MEDIA_URIS, alias.toString(), null)
            assertEquals(requestedArt, mediaUris?.getParcelableCompat<Uri>(METADATA_KEY_ART_URI))
        }
    }

    @Test
    fun `root companion resolves before module ownership transfers`() = runTest {
        MainApplication.initialize(RuntimeEnvironment.getApplication())
        val source = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val companion = byteArrayOf(2, 3)
        temp.newFile("companion").writeBytes(companion)
        val module = mock<Module>()
        whenever(module.additionalFiles).thenReturn(arrayOf("companion"), null)
        setModule("", module)

        withContext(Dispatchers.IO) {
            Scanner.loadExact(Identifier(Uri.fromFile(source))).use {
                assertSame(module, this)
                verify(
                    module
                ).resolveAdditionalFile(eq("companion"), eq(ByteBuffer.wrap(companion)))
                verify(module, never()).release()
            }
        }
        verify(module).release()
    }

    @Test
    fun `missing root companion preserves resolution failure and releases module`() {
        MainApplication.initialize(RuntimeEnvironment.getApplication())
        val source = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val module = mock<Module> {
            on { additionalFiles } doReturn arrayOf("missing")
        }
        setModule("", module)

        val failure = assertThrows(ResolvingException::class.java) {
            Scanner.loadExact(Identifier(Uri.fromFile(source)))
        }
        assertEquals("Failed to resolve additional files", failure.message)
        assertTrue(failure.cause is IOException)
        verify(module, never()).resolveAdditionalFile(any(), any())
        verify(module).release()
    }

    @Test
    fun `platform cancellation reading a root companion releases the module and propagates`() {
        val failure = OperationCanceledException("Companion read cancelled")
        assertSame(failure, companionReadFailure(failure))
    }

    @Test
    fun `coroutine cancellation reading a root companion releases the module and propagates`() {
        val failure = CancellationException("Companion read cancelled")
        assertSame(failure, companionReadFailure(failure))
    }

    @Test
    fun `interrupted companion read releases the module and becomes coroutine cancellation`() {
        val interruption = InterruptedException("Companion read interrupted")
        val failure = companionReadFailure(interruption, CancellationException::class.java)
        assertSame(interruption, failure.cause)
    }

    @Test
    fun `closed by interrupt cancels a companion read but other channel closures do not`() {
        val interruption = ClosedByInterruptException()
        assertSame(
            interruption,
            companionReadFailure(interruption, CancellationException::class.java).cause
        )
        val closure = AsynchronousCloseException()
        assertSame(closure, companionReadFailure(closure, ResolvingException::class.java).cause)
    }

    private fun companionReadFailure(
        failure: Exception,
        expected: Class<out Exception> = failure.javaClass,
    ): Exception {
        val parentUri = Uri.parse("file:/root")
        val companionUri = parentUri.buildUpon().appendPath("companion").build()
        val parent = mock<VfsDir> { on { uri } doReturn parentUri }
        val source = source()
        whenever(source.parent).thenReturn(parent)
        whenever(source.uri).thenReturn(parentUri.buildUpon().appendPath("module").build())
        val companion = mock<VfsFile> {
            on { getExtension(VfsExtensions.FILE_DESCRIPTOR) } doAnswer { throw failure }
        }
        val module = mock<Module> { on { additionalFiles } doReturn arrayOf("companion") }
        setModule("", module)

        val thrown = mockStatic(Vfs::class.java) { call ->
            if (call.method.name == "resolve" && call.getArgument<Uri>(0) == companionUri) {
                companion
            } else {
                call.callRealMethod()
            }
        }.use {
            assertThrows(expected) {
                Core.loadModule(source, "")
            }
        }
        verify(companion).getExtension(VfsExtensions.FILE_DESCRIPTOR)
        verify(module).release()
        return thrown
    }

    @Test
    fun `unresolved archive companion releases the module`() {
        val module = mock<Module> {
            on { additionalFiles } doReturn arrayOf("companion")
        }
        setModule("entry", module)
        assertThrows(ResolvingException::class.java) {
            Core.loadModule(source(), "entry")
        }
        verify(module).release()
    }

    @Test
    fun `cancellation after acquisition releases the module and propagates`() {
        val failure = CancellationException()
        val module = mock<Module> {
            on { additionalFiles } doThrow failure
        }
        setModule("", module)
        assertSame(failure, assertThrows(CancellationException::class.java) {
            Core.loadModule(source(), "")
        })
        verify(module).release()
    }

    @Test
    fun `failure preparing embedded art registration releases the module`() {
        MainApplication.initialize(RuntimeEnvironment.getApplication())
        val module = mock<Module>()
        val source = source()
        val failure = IllegalStateException("No URI for embedded art")
        whenever(source.uri).thenThrow(failure)
        setModule("", module)
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            Core.loadModule(source, "")
        })
        verify(module).release()
    }

    private fun source(): VfsFile {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        return mock {
            on { getExtension(VfsExtensions.FILE) } doReturn file
        }
    }

    private fun setModule(subpath: String, module: Module) {
        val api = mock<Api> {
            on { loadModule(any(), eq(subpath)) } doReturn module
        }
        Api.loaderCache.set(CompletableDeferred(api))
    }
}
