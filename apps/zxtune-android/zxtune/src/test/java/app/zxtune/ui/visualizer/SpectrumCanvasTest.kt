package app.zxtune.ui.visualizer

import android.graphics.Canvas
import android.view.SurfaceHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpectrumCanvasTest {
    @Test
    fun `statistics accumulate successful posts and keep the latest applied geometry`() {
        val statistics = SpectrumAnalyzerView.FrameStatistics()
        statistics.record(47, 100, 50, posted = false, intervalUs = null)
        statistics.send(false) { _, _ -> error("No successful frames") }

        statistics.record(47, 100, 50, posted = true, intervalUs = null)
        statistics.record(47, 100, 50, posted = true, intervalUs = 20_001)
        statistics.record(47, 100, 50, posted = true, intervalUs = 33_333)
        statistics.record(47, 100, 50, posted = true, intervalUs = 33_334)
        statistics.record(48, 120, 60, posted = false, intervalUs = null)

        var sent = 0
        statistics.send(true) { id, args ->
            assertEquals("ui/visualizer", id)
            assertEquals(
                listOf<Pair<String, Any?>>(
                    "bars" to 48,
                    "w" to 120,
                    "h" to 60,
                    "frames" to 4,
                    "resync" to 1,
                    "avg" to 26_667L,
                    "hw" to true,
                ),
                args.toList(),
            )
            ++sent
        }
        assertEquals(1, sent)
    }

    @Test
    fun `unavailable canvas reports an unposted frame and can retry`() {
        val canvas = mock<Canvas>()
        val holder = mock<SurfaceHolder> {
            on { lockHardwareCanvas() }.thenReturn(null, canvas)
        }
        assertFalse(holder.onCanvas { error("No canvas") })
        assertTrue(holder.onCanvas { })
        verify(holder).unlockCanvasAndPost(canvas)
    }

    @Test
    fun `a failed draw still releases its canvas`() {
        val canvas = mock<Canvas>()
        val holder = mock<SurfaceHolder> { on { lockHardwareCanvas() } doReturn canvas }
        assertFalse(holder.onCanvas { error("Draw failed") })
        verify(holder).unlockCanvasAndPost(canvas)
    }
}
