package app.zxtune.rpc

import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.VisualizerStub
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VisualizerProxyTest {
    @Test
    fun `Binder reply fills the caller buffer without a count`() {
        var source: Visualizer = object : Visualizer {
            override fun getSpectrum(levels: ByteArray) = levels.fill(30)
        }
        val client = remoteClient(object : Visualizer {
            override fun getSpectrum(levels: ByteArray) = source.getSpectrum(levels)
        })
        val levels = ByteArray(3) { 50 }
        client.getSpectrum(levels)
        assertArrayEquals(ByteArray(3) { 30 }, levels)
        source = VisualizerStub
        client.getSpectrum(levels)
        assertArrayEquals(ByteArray(3), levels)
    }

    @Test
    fun `wire reply has only the exception header and the array`() {
        val server = VisualizerProxy.getServer(VisualizerStub)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("app.zxtune.rpc.IVisualizer")
            data.writeInt(3)
            assertTrue(server.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
            reply.readException()
            assertArrayEquals(ByteArray(3), reply.createByteArray())
            assertEquals(0, reply.dataAvail())
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    @Test
    fun `provider failure clears the buffer even after a partial write`() {
        val provider = object : Visualizer {
            override fun getSpectrum(levels: ByteArray) {
                levels[0] = 30
                error("provider lost")
            }
        }
        val client = remoteClient(provider)
        val levels = ByteArray(3) { 50 }
        client.getSpectrum(levels)
        assertArrayEquals(ByteArray(3), levels)
    }

    @Test
    fun `remote exception clears the buffer`() {
        val levels = ByteArray(3) { 50 }
        failingClient(RemoteException("request failed")).getSpectrum(levels)
        assertArrayEquals(ByteArray(3), levels)
    }

    @Test
    fun `dead binder still throws`() {
        val client = failingClient(DeadObjectException())
        assertThrows(IllegalStateException::class.java) { client.getSpectrum(ByteArray(1)) }
    }

    private fun failingClient(error: RemoteException): Visualizer =
        VisualizerProxy.getClient(object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
                throw error
        })

    private fun remoteClient(provider: Visualizer): Visualizer {
        val server: IBinder = VisualizerProxy.getServer(provider)
        return VisualizerProxy.getClient(object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) =
                server.transact(code, data, reply, flags)
        })
    }
}
