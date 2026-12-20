package app.zxtune.ui.views

import android.support.v4.media.session.PlaybackStateCompat
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.VisualizerStub
import app.zxtune.ui.visualizerSources
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumAnalyzerViewTest {
    @Test
    fun `only the stopped stub ends after fading to zero`() {
        val display = SpectrumVisualizer(0, 1, 3)
        val active = object : Visualizer {
            var level = 0

            override fun getSpectrum(levels: ByteArray): Int {
                if (level == 0) return 0
                levels[0] = level.toByte()
                return 1
            }
        }
        repeat(3) { assertTrue(display.update(active)) }
        active.level = 8
        assertTrue(display.update(active))
        active.level = 0
        repeat(5) { assertTrue(display.update(active)) }
        active.level = 4
        assertTrue(display.update(active))
        repeat(2) { assertTrue(display.update(VisualizerStub)) }
        assertFalse(display.update(VisualizerStub))
    }

    @Test
    fun `a source failure escapes the update loop`() {
        val failure = IllegalStateException("connection lost")
        val source = object : Visualizer {
            override fun getSpectrum(levels: ByteArray): Int = throw failure
        }
        val display = SpectrumVisualizer(0, 1, 3)
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            display.update(source)
        })
    }

    @Test
    fun `draw loop survives a hidden frame without a source change`() {
        val view = SpectrumAnalyzerView(RuntimeEnvironment.getApplication())
        val finished = IllegalStateException("first visible poll")
        val source = object : Visualizer {
            override fun getSpectrum(levels: ByteArray): Int = throw finished
        }
        var visibilityChecks = 0
        val result = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                withTimeout(2_000) { view.drawFrom(source) { ++visibilityChecks > 1 } }
            }
        }
        assertEquals(finished.message, result.message)
        assertEquals(2, visibilityChecks)
    }

    @Test
    fun `visibility resumes the same source and reconnect selects the new one once`() = runTest {
        val first = source()
        val second = source()
        val sources = MutableStateFlow<Visualizer?>(first)
        val state = MutableStateFlow<PlaybackStateCompat?>(playing())
        val visible = MutableStateFlow(false)
        val observed = mutableListOf<Visualizer?>()
        backgroundScope.launch {
            visualizerSources(sources, state, visible).collect { observed += it }
        }
        runCurrent()
        visible.value = true
        runCurrent()
        visible.value = false
        runCurrent()
        visible.value = true
        runCurrent()
        sources.value = null
        runCurrent()
        sources.value = second
        runCurrent()
        state.value = playing(42)
        runCurrent()
        state.value = PlaybackStateCompat.Builder()
            .setState(PlaybackStateCompat.STATE_STOPPED, 42, 0f).build()
        runCurrent()
        assertEquals(listOf(null, first, null, first, null, second, VisualizerStub), observed)
    }

    private fun playing(position: Long = 0) = PlaybackStateCompat.Builder()
        .setState(PlaybackStateCompat.STATE_PLAYING, position, 1f).build()

    private fun source() = object : Visualizer {
        override fun getSpectrum(levels: ByteArray) = 0
    }
}
