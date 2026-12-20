package app.zxtune.rpc

import android.os.DeadObjectException
import android.os.RemoteException
import app.zxtune.playback.Visualizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VisualizerProxyTest {
    @Test
    fun `a gap is zero and does not prevent later data`() {
        var ready = false
        val client = VisualizerProxy.getClient(VisualizerProxy.getServer(object : Visualizer {
            override fun getSpectrum(levels: ByteArray): Int {
                if (!ready || levels.isEmpty()) return 0
                levels[0] = 25
                return 1
            }
        }))
        val levels = ByteArray(1)
        assertEquals(0, client.getSpectrum(levels))
        ready = true
        assertEquals(0, client.getSpectrum(ByteArray(0)))
        assertEquals(1, client.getSpectrum(levels))
        assertArrayEquals(byteArrayOf(25), levels)
    }

    @Test
    fun `the server failure sentinel is not a gap`() {
        val server = VisualizerProxy.getServer(object : Visualizer {
            override fun getSpectrum(levels: ByteArray): Int = error("source failed")
        })
        assertEquals(-1, IVisualizer.Stub.asInterface(server).getSpectrum(ByteArray(1)))
        val client = VisualizerProxy.getClient(server)
        assertThrows(IllegalStateException::class.java) { client.getSpectrum(ByteArray(1)) }
    }

    @Test
    fun `binder exceptions are not gaps`() {
        for (failure in listOf(RemoteException(), DeadObjectException())) {
            val client = VisualizerProxy.getClient(object : IVisualizer.Stub() {
                override fun getSpectrum(levels: ByteArray): Int = throw failure
            })
            val error = assertThrows(IllegalStateException::class.java) {
                client.getSpectrum(ByteArray(1))
            }
            assertSame(failure, error.cause)
        }
    }
}
