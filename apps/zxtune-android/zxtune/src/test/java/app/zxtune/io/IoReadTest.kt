package app.zxtune.io

import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class IoReadTest {
    @Test
    fun `interrupted mmap is not retried or read into a buffer`() {
        val failure = ClosedByInterruptException()
        val size = Io.MIN_MMAPED_FILE_SIZE.toLong()
        val channel = mock<FileChannel> {
            on { size() } doReturn size
            on { map(FileChannel.MapMode.READ_ONLY, 0L, size) } doThrow failure
        }
        val stream = mock<FileInputStream> { on { this.channel } doReturn channel }

        assertSame(failure, assertThrows(ClosedByInterruptException::class.java) {
            Io.readFrom(stream)
        })
        verify(channel).map(FileChannel.MapMode.READ_ONLY, 0L, size)
        verify(channel, never()).read(any<ByteBuffer>())
    }
}
