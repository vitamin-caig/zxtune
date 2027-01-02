package app.zxtune.utils

import android.os.OperationCanceledException
import androidx.core.os.OperationCanceledException as CompatCancellationException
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
    fun `blocking cancellation excludes caller-specific exceptions and timeouts`() {
        assertTrue(OperationCanceledException().isBlockingCancellation())
        assertTrue(InterruptedException().isBlockingCancellation())
        assertTrue(ClosedByInterruptException().isBlockingCancellation())
        assertFalse(CompatCancellationException().isBlockingCancellation())
        assertFalse(CancellationException().isBlockingCancellation())
        assertFalse(SocketTimeoutException().isBlockingCancellation())
        assertFalse(OperationCanceledException().isThreadInterruption())
    }

    @Test
    fun `coroutine cancellation can be mapped while platform cancellation passes through`() {
        val coroutine = CancellationException("cancelled")
        val platform = OperationCanceledException()
        assertSame(coroutine, assertThrows(CancellationException::class.java) {
            coroutine.rethrowCancellation()
        })
        assertSame(platform, assertThrows(OperationCanceledException::class.java) {
            coroutine.rethrowCancellation {
                assertSame(coroutine, it)
                platform
            }
        })
        assertSame(platform, assertThrows(OperationCanceledException::class.java) {
            platform.rethrowCancellation { error("Platform cancellation must not be mapped") }
        })
    }

    @Test
    fun `thread interruption and other exceptions are left to the caller`() {
        InterruptedException().rethrowCancellation()
        ClosedByInterruptException().rethrowCancellation()
        SocketTimeoutException().rethrowCancellation()
    }
}
