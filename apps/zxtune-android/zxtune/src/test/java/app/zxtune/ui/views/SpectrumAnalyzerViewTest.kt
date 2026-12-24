package app.zxtune.ui.views

import android.graphics.Rect
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.VisualizerStub
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpectrumAnalyzerViewTest {
    @Test
    fun `live silence keeps polling but stopped display fades`() {
        val display = SpectrumVisualizer(0, 1, 3)
        val playing = object : Visualizer {
            var level: Byte = 0
            override fun getSpectrum(levels: ByteArray) = levels.fill(level)
        }
        display.sizeChanged(Rect(0, 0, 3, 20))
        assertTrue(display.update(playing))
        playing.level = 2
        assertTrue(display.update(playing))
        assertTrue(display.update(VisualizerStub))
        assertFalse(display.update(VisualizerStub))
    }
}
