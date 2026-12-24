package app.zxtune.fs.dbhelpers

import android.net.Uri
import app.zxtune.fs.http.HttpObject
import app.zxtune.io.Io
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CommandExecutorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val executor = CommandExecutor("test")

    @Test
    fun `cache cleanup failure does not mask a download interruption`() {
        val failure = ClosedByInterruptException()
        val dir = temp.newFolder()
        val cache = dir.resolve("content")
        val remote = mock<HttpObject> {
            on { uri } doReturn Uri.parse("https://example.invalid/content")
            on { input } doAnswer {
                // Make rollback fail after the transactional stream has opened its temp file.
                val pending = checkNotNull(dir.listFiles()).single()
                check(pending.delete())
                throw failure
            }
        }
        val command = mock<DownloadCommand> {
            on { this.cache } doReturn cache
            on { this.remote } doReturn remote
        }

        assertSame(failure, assertThrows(ClosedByInterruptException::class.java) {
            executor.executeDownloadCommand(command, null)
        })
        assertTrue(failure.suppressed.single() is IOException)
        verify(remote).input
    }

    @Test
    fun `interrupted cache read does not fetch from the network`() {
        val failure = ClosedByInterruptException()
        val cache = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val command = mock<DownloadCommand> { on { this.cache } doReturn cache }
        mockStatic(Io::class.java).use { io ->
            io.`when`<Any> { Io.readFrom(cache) }.thenThrow(failure)
            assertSame(failure, assertThrows(ClosedByInterruptException::class.java) {
                executor.executeDownloadCommand(command, null)
            })
        }
        verify(command, never()).remote
    }

    @Test
    fun `interrupted refresh does not serve stale content or retry remote`() {
        val failure = ClosedByInterruptException()
        val expired = System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L
        val cache = temp.newFile().apply {
            writeBytes(byteArrayOf(1))
            check(setLastModified(expired))
        }
        val command = mock<DownloadCommand> {
            on { this.cache } doReturn cache
            on { remote } doThrow failure
        }
        assertSame(failure, assertThrows(ClosedByInterruptException::class.java) {
            executor.executeDownloadCommand(command, null)
        })
        verify(command).remote
    }

    @Test
    fun `interrupted query refresh does not query stale cache`() {
        val failure = ClosedByInterruptException()
        val command = mock<QueryCommand> {
            on { isCacheExpired } doReturn true
            on { updateCache() } doThrow failure
        }
        assertSame(failure, assertThrows(ClosedByInterruptException::class.java) {
            executor.executeQuery("test", command)
        })
        verify(command, never()).queryFromCache()
    }

    @Test
    fun `timed out download refresh serves stale content`() {
        val dir = temp.newFolder()
        val cache = dir.resolve("content").apply {
            writeBytes(byteArrayOf(42))
            check(setLastModified(System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L))
        }
        val input = object : InputStream() {
            private var first = true

            override fun read(): Int {
                if (!first) throw SocketTimeoutException()
                first = false
                return 43
            }
        }
        val remote = mock<HttpObject> {
            on { uri } doReturn Uri.parse("https://example.invalid/content")
            on { contentLength } doReturn 2L
            on { this.input } doReturn input
        }
        val command = mock<DownloadCommand> {
            on { this.cache } doReturn cache
            on { this.remote } doReturn remote
        }

        assertEquals(42.toByte(), executor.executeDownloadCommand(command, null).get())
        assertEquals(42.toByte(), cache.readBytes().single())
        assertEquals(cache, checkNotNull(dir.listFiles()).single())
        verify(command).remote
    }

    @Test
    fun `timed out query refresh reads stale cache`() {
        val command = mock<QueryCommand> {
            on { isCacheExpired } doReturn true
            on { updateCache() } doThrow SocketTimeoutException()
            on { queryFromCache() } doReturn true
        }

        executor.executeQuery("test", command)
        verify(command).queryFromCache()
    }

    @Test
    fun `unchecked download failure rolls back temporary file`() {
        val failure = IllegalStateException()
        val dir = temp.newFolder()
        val cache = dir.resolve("content")
        val remote = mock<HttpObject> {
            on { uri } doReturn Uri.parse("https://example.invalid/content")
            on { input } doAnswer {
                check(checkNotNull(dir.listFiles()).single().isFile)
                throw failure
            }
        }
        val command = mock<DownloadCommand> {
            on { this.cache } doReturn cache
            on { this.remote } doReturn remote
        }

        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            executor.executeDownloadCommand(command, null)
        })
        assertTrue(checkNotNull(dir.listFiles()).isEmpty())
    }
}
