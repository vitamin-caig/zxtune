package app.zxtune.core.jni

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.zxtune.core.*
import app.zxtune.use
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeLibrarySmokeTest {
    @Test
    fun rendersPcmWithPackagedLibrary() = runBlocking {
        val api = withTimeout(10_000) { Api.load().await() }
        val pcm = ShortArray(CHANNELS * SAMPLES)
        api.loadModule(wav(), "").use {
            assertNull(getPatternPresentation(0))
            createPlayer(SAMPLE_RATE).use {
                val levels = ByteArray(1)
                var offset = 0
                var snapshots = 0
                while (offset < pcm.size) {
                    val samples = render(pcm, offset, pcm.size - offset)
                    assertTrue("Expected PCM, got $samples", samples > 0)
                    val count = analyze(levels)
                    assertTrue("Analysis failed", count in 0..1)
                    if (count == 1) {
                        assertEquals(pcm.size, offset + samples)
                        assertTrue(levels[0] > 0)
                    }
                    offset += samples
                    snapshots += count
                }
                assertEquals(1, snapshots)
                assertNull(trackPosition)
            }
        }
        repeat(CHANNELS) { channel ->
            val early = pcm[32 * CHANNELS + channel]
            val late = pcm[128 * CHANNELS + channel]
            assertTrue(
                "Expected rising PCM in channel $channel: $early, $late",
                early > 0 && late > early
            )
        }
    }

    private fun wav(): ByteBuffer {
        val dataSize = SAMPLES * Short.SIZE_BYTES
        return ByteBuffer.allocateDirect(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(dataSize)
            repeat(SAMPLES) { putShort((it * 64).toShort()) }
            rewind()
        }
    }

    private companion object {
        const val CHANNELS = 2
        const val SAMPLES = 2048
        const val SAMPLE_RATE = 44100
    }
}
