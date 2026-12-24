package app.zxtune.device.sound

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.zxtune.TimeStamp
import app.zxtune.playback.service.PcmSource
import app.zxtune.playback.service.Player
import app.zxtune.playback.service.PlayerImpl
import app.zxtune.playback.service.PullResult
import app.zxtune.playback.service.Slice
import app.zxtune.sound.CHANNELS_COUNT
import app.zxtune.sound.FrameIndex
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.PcmTarget
import app.zxtune.sound.SamplesCount
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SoundOutputDrainTest {
    @Test
    fun tailBelowSinkBufferDrainsOnColdStart() = runBlocking {
        val target = CapturingTarget(createTarget())
        val frames = framesFor(target.sampleRate, millis = 10)
        val player = createPlayer(OneShotSource(target.sampleRate, frames), target)
        try {
            val settlement = settle(player)
            assertNull(settlement.failure)
            assertTrue("head ${target.headAtStop}", (target.headAtStop ?: 0) >= frames.toLong())
        } finally {
            player.close()
        }
        assertEquals(1, target.released)
    }

    @Test
    fun tailAfterDrainedBufferCompletesWithoutStalling() = runBlocking {
        val target = CapturingTarget(createTarget())
        // Fill one whole sink buffer so playback starts, then let the sink run dry.
        val frames = target.allocateBuffer().size.value / CHANNELS_COUNT
        val source = UnderrunSource(target.sampleRate, frames)
        val player = createPlayer(source, target)
        try {
            val settled = start(player)
            waitForHead(target, frames.toLong())
            // Nothing else is queued, so the sink has run dry with the head at the real end.
            source.end.complete(Unit)
            val settlement = withTimeout(SETTLEMENT_TIMEOUT_MS) { settled.await() }
            assertNull(settlement.failure)
            assertTrue("head ${target.headAtStop}", (target.headAtStop ?: 0) >= frames.toLong())
        } finally {
            player.close()
        }
        assertEquals(1, target.released)
    }

    private fun createTarget(): PcmTarget =
        SoundOutputPcmTarget.create(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun createPlayer(source: PcmSource, target: PcmTarget) =
        PlayerImpl(source, target, Dispatchers.Default, Dispatchers.IO)

    private fun start(player: Player): CompletableDeferred<Player.Settlement> {
        val settled = CompletableDeferred<Player.Settlement>()
        assertTrue(player.start(Player.RunId(1)) { settled.complete(it) })
        return settled
    }

    private suspend fun settle(player: Player): Player.Settlement =
        withTimeout(SETTLEMENT_TIMEOUT_MS) { start(player).await() }

    private suspend fun waitForHead(target: CapturingTarget, frames: Long) =
        withTimeout(HEAD_TIMEOUT_MS) {
            while ((target.pollHead() ?: 0) < frames) delay(POLL_DELAY_MS)
        }

    private fun framesFor(rate: Frequency, millis: Int) =
        (rate.value.toLong() * millis / 1_000).toInt()

    private class CapturingTarget(private val delegate: PcmTarget) : PcmTarget {
        override val sampleRate get() = delegate.sampleRate
        override val capacityFrames get() = delegate.capacityFrames

        @Volatile
        var headAtStop: Long? = null
        var released = 0

        override fun allocateBuffer() = delegate.allocateBuffer()

        override fun start() = delegate.start()

        override fun writeSamples(pcm: PcmBuffer.Slice) = delegate.writeSamples(pcm)

        override fun playbackHead() = delegate.playbackHead().also { record(it) }

        override fun stop() {
            record(delegate.playbackHead())
            delegate.stop()
        }

        override fun release() {
            ++released
            delegate.release()
        }

        fun pollHead() = playbackHead()?.value

        private fun record(head: FrameIndex?) {
            if (head != null && head.value >= (headAtStop ?: 0)) headAtStop = head.value
        }
    }

    private class OneShotSource(override val sampleRate: Frequency, private val frames: Int,) :
        PcmSource {
        override val token = PcmSource.Token(0)
        private var ended = false

        override suspend fun pull(
            run: Player.RunId,
            token: PcmSource.Token,
            destination: PcmBuffer.Slice,
        ): PullResult {
            if (ended) return PullResult.End
            ended = true
            return fill(sampleRate, destination, frames)
        }
    }

    private class UnderrunSource(override val sampleRate: Frequency, private val frames: Int,) :
        PcmSource {
        override val token = PcmSource.Token(0)
        val end = CompletableDeferred<Unit>()
        private var started = false

        override suspend fun pull(
            run: Player.RunId,
            token: PcmSource.Token,
            destination: PcmBuffer.Slice,
        ): PullResult {
            if (started) {
                end.await()
                return PullResult.End
            }
            started = true
            return fill(sampleRate, destination, frames)
        }
    }

    private companion object {
        private const val SETTLEMENT_TIMEOUT_MS = 20_000L
        private const val HEAD_TIMEOUT_MS = 5_000L
        private const val POLL_DELAY_MS = 10L

        fun fill(rate: Frequency, destination: PcmBuffer.Slice, frames: Int): Slice {
            val count = minOf(frames, destination.size.value / CHANNELS_COUNT)
            val samples = SamplesCount(count * CHANNELS_COUNT)
            return Slice(
                PcmBuffer.Slice(destination.buffer, destination.offset, samples),
                PcmSource.Token(0),
                TimeStamp.fromMilliseconds(0),
                TimeStamp.fromMilliseconds(count * 1_000L / rate.value),
            )
        }
    }
}
