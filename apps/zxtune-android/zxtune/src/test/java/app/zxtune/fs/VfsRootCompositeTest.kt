package app.zxtune.fs

import android.net.Uri
import android.os.OperationCanceledException
import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VfsRootCompositeTest {
    private val target = Uri.parse("test:/entry")
    private val first = mock<VfsRoot>()
    private val second = mock<VfsRoot>()
    private val root = VfsRootComposite(null).apply {
        addSubroot(first)
        addSubroot(second)
    }

    @Test
    fun `clean miss stays absent`() {
        assertNull(root.resolve(target))
    }

    @Test
    fun `fallback match wins but failure survives a miss`() {
        val failure = IOException("Offline")
        first.stub { on { resolve(target) } doThrow failure }
        assertSame(failure, assertThrows(IOException::class.java) { root.resolve(target) })

        val entry = mock<VfsObject>()
        second.stub { on { resolve(target) } doReturn entry }
        assertSame(entry, root.resolve(target))
    }

    @Test
    fun `undeclared checked exception does not stop fallback`() {
        val failure = Exception("Offline")
        first.stub { on { resolve(target) } doAnswer { throw failure } }
        assertSame(failure, assertThrows(IOException::class.java) { root.resolve(target) }.cause)

        val entry = mock<VfsObject>()
        second.stub { on { resolve(target) } doReturn entry }
        assertSame(entry, root.resolve(target))
    }

    @Test
    fun `ordinary runtime failure stays within the checked lookup contract`() {
        val failure = IllegalStateException("Offline")
        first.stub { on { resolve(target) } doThrow failure }
        assertSame(failure, assertThrows(IOException::class.java) { root.resolve(target) }.cause)
    }

    @Test
    fun `interruption stops fallback and restores interrupt status`() {
        assertInterrupted(InterruptedException())
    }

    @Test
    fun `channel interruption stops fallback`() {
        assertInterrupted(ClosedByInterruptException())
    }

    private fun assertInterrupted(interruption: Exception) {
        first.stub { on { resolve(target) } doAnswer { throw interruption } }
        try {
            val cancellation =
                assertThrows(CancellationException::class.java) { root.resolve(target) }
            assertSame(interruption, cancellation.cause)
            assertTrue(Thread.currentThread().isInterrupted)
            verifyNoInteractions(second)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `cancellation skips fallback`() {
        val cancellation = OperationCanceledException()
        first.stub { on { resolve(target) } doThrow cancellation }
        assertSame(cancellation, assertThrows(OperationCanceledException::class.java) {
            root.resolve(target)
        })
        verifyNoInteractions(second)
    }
}
