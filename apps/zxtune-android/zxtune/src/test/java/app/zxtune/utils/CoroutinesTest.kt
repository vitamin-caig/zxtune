package app.zxtune.utils

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CoroutinesTest {
    @Test
    fun `returns the value or failure of a suspending block`() = runTest {
        val block: suspend () -> Int = {
            yield()
            42
        }
        assertEquals(42, runCatchingCancellable(block).getOrThrow())

        val error = IOException("failed")
        val result = runCatchingCancellable {
            yield()
            throw error
        }
        assertSame(error, result.exceptionOrNull())
    }

    @Test
    fun `cancellation escapes without invoking failure handling`() = runTest {
        val cancellation = CancellationException("cancelled")
        val thrown = try {
            runCatchingCancellable<Unit> {
                yield()
                throw cancellation
            }.onFailure { throw AssertionError("Cancellation was caught", it) }
            null
        } catch (e: CancellationException) {
            e
        }
        assertSame(cancellation, thrown)
    }
}
