package app.zxtune.playback.service

import app.zxtune.core.Module
import app.zxtune.core.Player
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

class PlaybackVisualizerTest {
    private val visualizer = PlaybackVisualizer()
    private val first = PlaybackGeneration(1)
    private val second = PlaybackGeneration(2)
    private val position = Player.TrackPosition(1, 0, 3, 4, 5, 6)
    private val trackingPlayer = mock<Player> {
        on { trackPosition } doReturn position
    }

    @Test
    fun `replacing the source discards in flight spectrum`() {
        val levels = ByteArray(1)
        visualizer.setSource(mock(), mock {
            on { analyze(levels) } doAnswer { levels.fill(30) }
        })
        visualizer.getSpectrum(levels)
        assertEquals(30.toByte(), levels.single())
        val retiring = mock<Player> {
            on { analyze(levels) } doAnswer {
                visualizer.setSource(mock(), mock())
                levels.fill(50)
            }
        }
        visualizer.setSource(mock(), retiring)
        visualizer.getSpectrum(levels)
        assertEquals(0.toByte(), levels.single())
    }

    @Test
    fun `pattern text requires live tracking state`() {
        val module = mock<Module>()
        visualizer.setSource(module, mock())
        assertNull(visualizer.getTrackingState())
        assertNull(visualizer.getPatternPresentation(first, 0))
        verifyNoInteractions(module)
    }

    @Test
    fun `tracking state does not require pattern text`() {
        visualizer.setSource(mock(), trackingPlayer)
        assertEquals(TrackingState(first, position), visualizer.getTrackingState())
        assertNull(visualizer.getPatternPresentation(first, position.pattern))
    }

    @Test
    fun `pattern text at the size limit is intact and oversized text is unavailable`() {
        val limit = "x".repeat(65536)
        val module = mock<Module> {
            on { getPatternPresentation(0) } doReturn limit
            on { getPatternPresentation(1) } doReturn "${limit}x"
        }
        visualizer.setSource(module, trackingPlayer)
        assertEquals(limit, visualizer.getPatternPresentation(first, 0))
        assertEquals("", visualizer.getPatternPresentation(first, 1))
    }

    @Test
    fun `replacing the source discards in flight text and rejects old generation`() {
        val replacement = mock<Module>()
        val module = mock<Module> {
            on { getPatternPresentation(0) } doAnswer {
                visualizer.setSource(replacement, trackingPlayer)
                "x".repeat(65537)
            }
        }
        visualizer.setSource(module, trackingPlayer)
        assertNull(visualizer.getPatternPresentation(first, 0))
        assertNull(visualizer.getPatternPresentation(first, 0))
        verifyNoInteractions(replacement)
        assertEquals(TrackingState(second, position), visualizer.getTrackingState())
    }

    @Test
    fun `detaching the source discards in flight state`() {
        val player = mock<Player> {
            on { trackPosition } doAnswer {
                visualizer.clearSource()
                Player.TrackPosition(1, 2, 3, 4, 5, 6)
            }
        }
        visualizer.setSource(mock(), player)
        assertNull(visualizer.getTrackingState())
        val levels = byteArrayOf(30)
        visualizer.getSpectrum(levels)
        assertEquals(0.toByte(), levels.single())
        assertNull(visualizer.getPatternPresentation(first, 0))
        visualizer.setSource(mock(), trackingPlayer)
        assertEquals(TrackingState(second, position), visualizer.getTrackingState())
    }
}
