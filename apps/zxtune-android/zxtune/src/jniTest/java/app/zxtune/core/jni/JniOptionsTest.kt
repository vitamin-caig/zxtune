package app.zxtune.core.jni

import app.zxtune.core.Player
import app.zxtune.core.render
import app.zxtune.openFixture
import app.zxtune.use
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniOptionsTest {

    init {
        JniApi.loadLibraryForTest()
    }

    @Test
    fun testStringProperties() = with(JniOptions) {
        val name = "string_property"
        val value = "string value"
        assertEquals("", getProperty(name, ""))
        assertEquals("defval", getProperty(name, "defval"))
        setProperty(name, value)
        assertEquals(value, getProperty(name, ""))
        assertEquals(value, getProperty(name, "defval"))
    }

    @Test
    fun testIntegerProperties() = with(JniOptions) {
        val name = "integer_property"
        val value: Long = 123456
        assertEquals(-1, getProperty(name, -1))
        assertEquals(1000, getProperty(name, 1000))
        setProperty(name, value)
        assertEquals(value, getProperty(name, -1))
        assertEquals(value, getProperty(name, 1000))
    }

    @Test
    fun testConcurrentAccessAndRendering() {
        val key = CONCURRENT_OPTION
        JniOptions.removeProperty(key)
        val module = JniApi().loadModule(directFixture("track"), "")
        var player: Player? = null
        val start = CountDownLatch(1)
        val stop = AtomicBoolean()
        val workers = mutableListOf<Thread>()
        var workersStopped = false
        var interrupted = false
        fun stopWorkers(): Boolean {
            val deadline =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WORKER_JOIN_TIMEOUT_MS)
            workers.forEach { worker ->
                while (worker.isAlive) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) {
                        break
                    }
                    try {
                        worker.join(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1))
                    } catch (e: InterruptedException) {
                        interrupted = true
                    }
                }
            }
            return workers.none { it.isAlive }
        }
        try {
            val activePlayer = module.createPlayer(SAMPLE_RATE)
            player = activePlayer
            val failure = AtomicReference<Throwable?>()
            val ready = CountDownLatch(WORKERS)
            val done = CountDownLatch(WORKERS)
            val consumersDone = CountDownLatch(2)
            val writerActive = CountDownLatch(1)
            val writes = AtomicLong()
            val renderedBlocks = AtomicInteger()
            val writerProgressedDuringRender = AtomicBoolean()
            fun startWorker(task: () -> Unit) {
                val worker = Thread {
                    try {
                        ready.countDown()
                        start.await()
                        task()
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        writerActive.countDown()
                        done.countDown()
                    }
                }
                worker.isDaemon = true
                workers += worker
                worker.start()
            }

            startWorker {
                try {
                    JniOptions.setProperty(key, 0L)
                    writes.incrementAndGet()
                } finally {
                    writerActive.countDown()
                }
                while (!stop.get() && consumersDone.count > 0) {
                    JniOptions.setProperty(key, writes.get() % 2)
                    writes.incrementAndGet()
                    Thread.yield()
                }
            }
            startWorker {
                try {
                    writerActive.await()
                    repeat(ITERATIONS) { JniOptions.getProperty(key, 0L) }
                } finally {
                    consumersDone.countDown()
                }
            }
            startWorker {
                try {
                    writerActive.await()
                    val buffer = ShortArray(512)
                    repeat(ITERATIONS) {
                        val writesBefore = writes.get()
                        if (activePlayer.render(buffer) > 0) {
                            renderedBlocks.incrementAndGet()
                        }
                        if (writes.get() != writesBefore) {
                            writerProgressedDuringRender.set(true)
                        }
                        Thread.yield()
                    }
                } finally {
                    consumersDone.countDown()
                }
            }

            val readyBeforeStart = ready.await(5, TimeUnit.SECONDS)
            start.countDown()
            val finished = done.await(30, TimeUnit.SECONDS)
            if (!finished) {
                stop.set(true)
                workers.forEach { it.interrupt() }
            }
            workersStopped = stopWorkers()
            if (!workersStopped) {
                Runtime.getRuntime().halt(1)
            }
            assertTrue("workers did not become ready", readyBeforeStart)
            assertTrue("workers did not finish", finished)
            failure.get()?.let { throw it }
            assertTrue("renderer produced no samples", renderedBlocks.get() > 0)
            assertTrue(
                "writer made no observed progress during rendering",
                writerProgressedDuringRender.get(),
            )
        } finally {
            start.countDown()
            stop.set(true)
            if (!workersStopped) {
                workers.forEach { it.interrupt() }
                workersStopped = stopWorkers()
            }
            try {
                if (workersStopped) {
                    player?.release()
                    module.release()
                    JniOptions.removeProperty(key)
                } else {
                    Runtime.getRuntime().halt(1)
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    private fun directFixture(name: String) = openFixture(name).use { it.readBytes() }.let { data ->
        ByteBuffer.allocateDirect(data.size).apply {
            put(data)
            position(0)
        }
    }

    private companion object {
        private const val SAMPLE_RATE = 44_100
        private const val ITERATIONS = 1_000
        private const val WORKERS = 3
        private const val WORKER_JOIN_TIMEOUT_MS = 1_000L
        private const val CONCURRENT_OPTION = "zxtune.test.concurrent_options"
    }
}
