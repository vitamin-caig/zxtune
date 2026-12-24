package app.zxtune

import app.zxtune.core.Player
import app.zxtune.sound.WaveWriteSamplesTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

class RingtonePcmTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun shortRenderPadsRingtoneWithSilence() {
        val file = files.newFile("ringtone.wav")
        val target = WaveWriteSamplesTarget(file.absolutePath)
        val rate = target.sampleRate
        val renderedFrames = rate / 4
        var pull = 0
        val player = mock<Player> {
            on { render(any(), any(), any()) } doAnswer {
                val buffer = it.getArgument<ShortArray>(0)
                val offset = it.getArgument<Int>(1)
                val size = it.getArgument<Int>(2)
                when (pull++) {
                    0 -> size.also { buffer.fill(1000, offset, offset + it) }
                    1 -> (renderedFrames * 2).also { buffer.fill(-2000, offset, offset + it) }
                    else -> 0
                }
            }
        }
        target.use {
            start()
            renderFullDuration(player, this, seconds = 2)
            stop()
        }

        val pcm = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + 2 * rate * Short.SIZE_BYTES, pcm.capacity())
        pcm.position(44)
        val samples = pcm.asShortBuffer()
        assertTrue((0 until rate).all { samples[it] == 1000.toShort() })
        assertTrue((rate until rate + renderedFrames).all { samples[it] == (-2000).toShort() })
        assertTrue((rate + renderedFrames until 2 * rate).all { samples[it] == 0.toShort() })
    }
}
