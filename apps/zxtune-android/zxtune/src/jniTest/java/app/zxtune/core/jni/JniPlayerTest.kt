package app.zxtune.core.jni

import app.zxtune.TimeStamp
import app.zxtune.core.*
import app.zxtune.use
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val BEGINNING = TimeStamp.fromMilliseconds(0)

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerWrongHandleTest {

    private val underTest = JniPlayer(-1)

    init {
        JniApi.loadLibraryForTest()
    }

    @Test
    fun testSetStringProperty() {
        underTest.setProperty("property", "value")
        assertEquals("default", underTest.getProperty("property", "default"))
    }

    @Test
    fun testSetLongProperty() {
        underTest.setProperty("property", 1L)
        assertEquals(-1L, underTest.getProperty("property", -1L))
    }

    @Test
    fun testSetPosition() {
        underTest.position = BEGINNING
    }

    @Test
    fun testGetPosition() {
        assertEquals(BEGINNING, underTest.position)
    }

    @Test
    fun testGetPerformance() {
        assertEquals(0L, underTest.performance.toLong())
    }

    @Test
    fun testGetProgress() {
        assertEquals(0L, underTest.progress.toLong())
    }

    @Test
    fun testAnalyze() {
        underTest.analyze(ByteArray(0))
        val levels = ByteArray(7) { 100 }
        underTest.analyze(levels)
        assertArrayEquals(ByteArray(7) { 100 }, levels)
    }

    @Test
    fun testRender() {
        assertThrows(IllegalArgumentException::class.java) {
            underTest.render(ShortArray(1))
        }
    }

    @Test
    fun testRelease() = underTest.release()
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerSpectrumTest {
    @Test
    fun fillsRequestedSpectrumBands() {
        JniApi().loadModule(tone(), "").use {
            createPlayer(SAMPLE_RATE).use {
                val pcm = ShortArray(2 * WINDOW)
                repeat(2) { render(pcm) }
                val narrow = ByteArray(7) { -1 }
                analyze(narrow)
                assertTrue(narrow.all { it in 0..100 })
                assertTrue("Expected a peak in the third logarithmic band", narrow[2] > 75)
                assertEquals("Expected no high-frequency peak", 0, narrow.last().toInt())

                val bins = WINDOW / 2 - 1
                val wide = ByteArray(bins + 2) { -1 }
                analyze(wide)
                assertTrue(wide.take(bins).all { it in 0..100 })
                assertTrue("Expected a peak at FFT bin $TONE_BIN", wide[TONE_BIN - 1] > 75)
                assertEquals(
                    "Expected no peak at the highest usable bin",
                    0,
                    wide[bins - 1].toInt()
                )
                assertArrayEquals(ByteArray(2), wide.copyOfRange(bins, wide.size))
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
