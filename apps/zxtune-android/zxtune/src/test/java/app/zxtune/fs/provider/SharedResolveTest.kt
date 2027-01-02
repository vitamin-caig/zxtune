package app.zxtune.fs.provider

import android.net.Uri
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedResolveTest {
    @Test
    fun `reattach invalidates idle expiry and expired work keeps its slot until exit`() {
        val uri = Uri.parse("scheme:/file#member")
        val expiry = LinkedBlockingQueue<Runnable>()
        val timer = mock<ScheduledExecutorService> {
            on { schedule(any<Runnable>(), eq(5L), eq(SECONDS)) } doAnswer {
                expiry.add(it.getArgument(0))
                mock<ScheduledFuture<*>>()
            }
        }
        val calls = AtomicInteger()
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resolver = mock<Resolver> {
            on { resolve(eq(uri), any()) } doAnswer {
                if (calls.incrementAndGet() == 1) {
                    it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 2)
                    try {
                        check(release.await(10, SECONDS))
                    } catch (_: InterruptedException) {
                        interrupted.countDown()
                        check(release.await(10, SECONDS))
                    }
                }
                Result.success<VfsObject?>(null)
            }
        }
        val now = AtomicLong()
        val shared = SharedResolve(resolver, timer, now::get)
        val callers = Executors.newSingleThreadExecutor()
        try {
            fun detach(stale: Runnable? = null) {
                callers.submit {
                    try {
                        shared.resolve(uri) { done, total ->
                            assertEquals(1, done)
                            assertEquals(2, total)
                            stale?.run()
                            throw InterruptedException()
                        }
                    } catch (_: InterruptedException) {
                        // Simulate the interruption of a canceled query thread.
                    }
                }.get(5, SECONDS)
            }
            detach()
            now.set(SECONDS.toNanos(4))
            detach(checkNotNull(expiry.poll(5, SECONDS)))
            assertEquals(1, calls.get())
            val delayedExpiry = checkNotNull(expiry.poll(5, SECONDS))
            now.set(SECONDS.toNanos(9))
            val replacementStarted = CountDownLatch(1)
            val replacementThread = AtomicReference<Thread>()
            val replacement = callers.submit {
                replacementThread.set(Thread.currentThread())
                replacementStarted.countDown()
                shared.resolve(uri) { _, _ -> error("Joined expiring work") }.getOrThrow()
            }
            assertTrue(replacementStarted.await(5, SECONDS))
            assertTrue(interrupted.await(5, SECONDS))
            awaitWaiting(replacementThread.get())
            assertFalse(replacement.isDone)
            assertEquals(1, calls.get())
            release.countDown()
            replacement.get(5, SECONDS)
            delayedExpiry.run()
            assertEquals(2, calls.get())
        } finally {
            release.countDown()
            callers.shutdownNow()
            shared.shutdown()
        }
    }

    @Test
    fun `capacity waits and shutdown releases callers before backends exit`() {
        val running = CountDownLatch(4)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val resolver = mock<Resolver> {
            on { resolve(any(), any()) } doAnswer {
                calls.incrementAndGet()
                running.countDown()
                try {
                    check(release.await(15, SECONDS))
                } catch (_: InterruptedException) {
                    check(release.await(15, SECONDS))
                }
                Result.success<VfsObject?>(null)
            }
        }
        val shared = SharedResolve(resolver)
        val callers = Executors.newFixedThreadPool(5)
        fun awaitShutdown(index: Int) {
            try {
                shared.resolve(Uri.parse("scheme:/archive#member-$index")) { _, _ -> }
                error("Resolve should have been canceled")
            } catch (_: CancellationException) {
                // The backend stays blocked while callers leave.
            }
        }
        try {
            val active = (1..4).map { index -> callers.submit { awaitShutdown(index) } }
            assertTrue(running.await(5, SECONDS))
            val pendingThread = LinkedBlockingQueue<Thread>()
            val pending = callers.submit {
                pendingThread.add(Thread.currentThread())
                awaitShutdown(5)
            }
            awaitWaiting(checkNotNull(pendingThread.poll(5, SECONDS)))
            assertFalse(pending.isDone)
            shared.shutdown()
            (active + pending).forEach { it.get(5, SECONDS) }
            awaitShutdown(6)
            assertEquals(4, calls.get())
        } finally {
            release.countDown()
            callers.shutdownNow()
            shared.shutdown()
        }
    }

    @Test
    fun `completed misses and failures do not prevent a fresh lookup`() {
        val uri = Uri.parse("scheme:/file")
        val error = IOException("lookup failed")
        val calls = AtomicInteger()
        val resolver = mock<Resolver> {
            on { resolve(eq(uri), any()) } doAnswer {
                if (calls.incrementAndGet() == 2) {
                    Result.failure<VfsObject?>(error)
                } else {
                    Result.success<VfsObject?>(null)
                }
            }
        }
        val shared = SharedResolve(resolver)
        try {
            assertNull(shared.resolve(uri) { _, _ -> }.getOrThrow())
            assertEquals(error, shared.resolve(uri) { _, _ -> }.exceptionOrNull())
            assertNull(shared.resolve(uri) { _, _ -> }.getOrThrow())
            assertEquals(3, calls.get())
        } finally {
            shared.shutdown()
        }
    }

    private fun awaitWaiting(thread: Thread) {
        val deadline = System.nanoTime() + SECONDS.toNanos(3)
        while (thread.state != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertEquals(Thread.State.WAITING, thread.state)
    }
}
