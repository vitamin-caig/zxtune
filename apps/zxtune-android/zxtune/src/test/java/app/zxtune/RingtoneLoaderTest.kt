package app.zxtune

import android.net.Uri
import android.os.OperationCanceledException
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RingtoneLoaderTest {
    private val id = Identifier(Uri.parse("test:/source"), "#2")

    @Test
    fun `loads the exact track and releases it after use`() = runTest {
        val module = module()
        withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = {
            assertEquals(id, it)
            module
        }) { item ->
            assertEquals(id, item.track.dataId)
            assertSame(module, item.properties)
            verify(module, never()).release()
        }
        verify(module).release()
    }

    @Test
    fun `load failure does not start conversion`() = runTest {
        val failure = IOException("Track unavailable")
        val thrown = runCatching {
            withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = { throw failure }) {
                error("Failed load started conversion")
            }
        }.exceptionOrNull()
        assertTrue(thrown is IOException)
        assertEquals(failure.message, thrown?.message)
    }

    @Test
    fun `platform cancellation during loading propagates as coroutine cancellation`() = runTest {
        val failure = OperationCanceledException()
        val thrown = runCatching {
            withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = { throw failure }) {
                error("Cancelled load started conversion")
            }
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertSame(failure, thrown?.cause)
    }

    @Test
    fun `cancellation during loading releases the returned module without conversion`() = runTest {
        val module = module()
        val loading = launch {
            withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = {
                cancel()
                module
            }) { error("Cancelled load started conversion") }
        }
        loading.join()
        assertTrue(loading.isCancelled)
        verify(module, never()).getProperty(any(), any<String>())
        verify(module).release()
    }

    @Test
    fun `load failure after cancellation does not escape as an IO error`() = runTest {
        var thrown: Throwable? = null
        launch {
            thrown = runCatching {
                withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = {
                    cancel()
                    throw IOException("Track unavailable")
                }) { error("Cancelled load started conversion") }
            }.exceptionOrNull()
        }.join()
        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `cancellation after loading releases the item before conversion`() = runTest {
        val module = module()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = { module }) {
                error("Cancelled handoff started conversion")
            }
        }
        // IO runs before this continuation; the handoff back to loading runs after it.
        yield()
        verify(module).duration
        verify(module, never()).release()
        loading.cancel()
        loading.join()
        verify(module).release()
    }

    @Test
    fun `cancellation takes precedence over an IO failure queued for delivery`() = runTest {
        var failed = false
        var thrown: Throwable? = null
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            thrown = runCatching {
                withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = {
                    failed = true
                    throw IOException("Track unavailable")
                }) { error("Failed load started conversion") }
            }.exceptionOrNull()
        }
        yield()
        assertTrue(failed)
        loading.cancel()
        loading.join()
        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `metadata failure after cancellation releases the module and propagates cancellation`() =
        runTest {
            var thrown: Throwable? = null
            val loading = launch {
                val module = mock<Module> {
                    on { duration } doAnswer {
                        cancel()
                        throw IllegalStateException("Track metadata unavailable")
                    }
                }
                thrown = runCatching {
                    withRingtoneItem(id, StandardTestDispatcher(testScheduler), load = { module }) {
                        error("Cancelled metadata read started conversion")
                    }
                }.exceptionOrNull()
                verify(module).release()
            }
            loading.join()
            assertTrue(thrown is CancellationException)
        }

    private fun module() = mock<Module> {
        on { duration } doReturn TimeStamp.EMPTY
        on { getProperty(any(), any<String>()) } doReturn ""
    }
}
