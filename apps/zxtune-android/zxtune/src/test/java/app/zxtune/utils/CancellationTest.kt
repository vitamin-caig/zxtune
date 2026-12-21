package app.zxtune.utils

import android.os.OperationCanceledException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CancellationTest {
    @Test
    fun `only thread interruptions require restoring the interrupt flag`() {
        assertTrue(InterruptedException().isThreadInterruption())
        assertTrue(ClosedByInterruptException().isThreadInterruption())
        assertFalse(OperationCanceledException().isThreadInterruption())
        assertFalse(SocketTimeoutException().isThreadInterruption())
    }

    @Test
    fun `both kinds of cancellation pass through`() {
        val coroutine = CancellationException("cancelled")
        val platform = OperationCanceledException()
        assertSame(coroutine, assertThrows(CancellationException::class.java) {
            coroutine.rethrowCancellation()
        })
        assertSame(platform, assertThrows(OperationCanceledException::class.java) {
            platform.rethrowCancellation()
        })
    }

    @Test
    fun `thread interruption and other exceptions are left to the caller`() {
        InterruptedException().rethrowCancellation()
        ClosedByInterruptException().rethrowCancellation()
        SocketTimeoutException().rethrowCancellation()
    }
}
