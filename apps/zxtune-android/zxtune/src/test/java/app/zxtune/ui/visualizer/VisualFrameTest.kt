package app.zxtune.ui.visualizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualFrameTest {
    @Test
    fun `a nonzero spectrum starts fading without a replacement sample`() {
        val spectrum = SpectrumAnalyzerView.SpectrumMotion(1)
        spectrum.accept(VisualFrame.Spectrum(byteArrayOf(60)))
        assertTrue(spectrum.advance(0))
        assertEquals(60f, spectrum.levels[0], 0f)
        assertTrue(spectrum.advance(100_000_000))
        assertEquals(54f, spectrum.levels[0], 0.01f)
        assertFalse(spectrum.advance(1_000_000_000))
        assertEquals(0f, spectrum.levels[0], 0f)
    }

    @Test
    fun `spectrum snapshots the entire polling buffer`() {
        val spectrum = SpectrumAnalyzerView.SpectrumMotion(2)
        val input = byteArrayOf(90, 100)
        val frame = VisualFrame.Spectrum(input)
        input[0] = 10
        spectrum.accept(frame)
        assertTrue(spectrum.advance(0))
        assertEquals(90f, spectrum.levels[0], 0.01f)
        assertEquals(100f, spectrum.levels[1], 0.01f)

        spectrum.accept(VisualFrame.Spectrum(ByteArray(2)))
        assertTrue(spectrum.advance(500_000_000))
        assertEquals(60f, spectrum.levels[0], 0.01f)
        assertFalse(spectrum.advance(2_000_000_000))
        assertEquals(0f, spectrum.levels[0], 0.01f)
    }
}
