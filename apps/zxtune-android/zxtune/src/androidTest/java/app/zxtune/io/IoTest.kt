package app.zxtune.io

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IoTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun testNonexisting() = File(temporaryFolder.root, "nonexisting_name").let { file ->
        assertFalse(file.exists())
        expectThrowsIOException { Io.readFrom(file) }
        expectThrowsIOException {
            // really FileInputStream ctor throws
            FileInputStream(file).use { stream -> Io.readFrom(stream) }
        }
    }

    @Test
    fun testEmpty() = createFile(0, 0).let { file ->
        expectThrowsIOException { Io.readFrom(file) }
        FileInputStream(file).use { stream ->
            expectThrowsIOException { Io.readFrom(stream) }
        }
    }

    @Test
    fun test1k() {
        val size = 1024
        assertTrue(size < Io.INITIAL_BUFFER_SIZE)
        assertTrue(size < Io.MIN_MMAPED_FILE_SIZE)
        val file = createFile(1, size)
        Io.readFrom(file).let { buf ->
            assertTrue(buf.isDirect)
            // Seems like for some versions DirectBuffer is mapped really
            // assertFalse(buf is MappedByteBuffer)
            checkBuffer(buf, 1, size)
        }
        FileInputStream(file).use { stream ->
            Io.readFrom(stream as InputStream).let { buf ->
                assertFalse(buf.isDirect)
                checkBuffer(buf, 1, size)
            }
        }
        FileInputStream(file).use { stream ->
            Io.readFrom(stream, size.toLong()).let { buf ->
                assertTrue(buf.isDirect)
                checkBuffer(buf, 1, size)
            }
        }
    }

    @Test
    fun test300k() {
        val size = 300 * 1024
        assertTrue(size > Io.INITIAL_BUFFER_SIZE)
        assertTrue(size > Io.MIN_MMAPED_FILE_SIZE)
        val file = createFile(2, size)
        Io.readFrom(file).let { buf ->
            assertTrue(buf.isDirect)
            assertTrue(buf is MappedByteBuffer)
            checkBuffer(buf, 2, size)
        }
        FileInputStream(file).use { stream ->
            Io.readFrom(stream as InputStream).let { buf ->
                assertFalse(buf.isDirect)
                checkBuffer(buf, 2, size)
            }
        }
        FileInputStream(file).use { stream ->
            Io.readFrom(stream, size.toLong()).let { buf ->
                assertTrue(buf.isDirect)
                checkBuffer(buf, 2, size)
            }
        }
    }

    @Test
    fun testWrongSizeHint() = createFile(3, 2 * 1024).let { file ->
        FileInputStream(file).use { stream ->
            checkBuffer(Io.readFrom(stream), 3, 2 * 1024)
        }
        FileInputStream(file).use { stream ->
            expectThrowsIOException { Io.readFrom(stream, 1024) }
        }
        FileInputStream(file).use { stream ->
            expectThrowsIOException { Io.readFrom(stream, (3 * 1024).toLong()) }
        }
    }

    private fun createFile(fill: Int, size: Int) = temporaryFolder.newFile().apply {
        if (size != 0) {
            generate(fill, size, this)
        }
        assertTrue(canRead())
        assertEquals(size.toLong(), length())
    }
}

private fun expectThrowsIOException(cmd: () -> Unit) {
    try {
        cmd()
        fail("Unreachable")
    } catch (e: IOException) {
        assertNotNull("Thrown exception", e)
    }
}

private fun generate(fill: Int, size: Int, obj: File) = FileOutputStream(obj).use { out ->
    repeat(size) {
        out.write(fill)
    }
}

private fun checkBuffer(buf: ByteBuffer, fill: Int, size: Int) {
    assertEquals(size.toLong(), buf.limit().toLong())
    for (idx in 0 until size) {
        assertEquals(fill.toLong(), buf[idx].toLong())
    }
}
