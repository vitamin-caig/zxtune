package app.zxtune.core.jni

import app.zxtune.use
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerSpectrumTest {
    @Test
    fun fillsRequestedSpectrumBands() {
        JniApi().loadModule(tone(), "").use {
            createPlayer(SAMPLE_RATE).use {
                val pcm = ShortArray(2 * WINDOW)
                val narrow = ByteArray(7) { -1 }
                var remaining = pcm.size
                while (remaining > 0) {
                    val rendered = render(pcm, 0, remaining)
                    assertTrue(rendered > 0)
                    remaining -= rendered
                    assertEquals(if (remaining == 0) narrow.size else 0, analyze(narrow))
                }
                assertTrue(narrow.all { it in 0..100 })
                assertTrue("Expected a peak in the third logarithmic band", narrow[2] > 75)
                assertEquals("Expected no high-frequency peak", 0, narrow.last().toInt())
            }
        }
    }

    private fun tone(): ByteBuffer {
        val samples = 2 * WINDOW
        val dataSize = samples * Short.SIZE_BYTES
        return ByteBuffer.allocateDirect(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(dataSize)
            repeat(samples) {
                putShort((12000 * sin(2 * PI * TONE_BIN * it / WINDOW)).toInt().toShort())
            }
            rewind()
        }
    }

    private companion object {
        const val SAMPLE_RATE = 44100
        const val WINDOW = 2048
        const val TONE_BIN = 16
    }
}
