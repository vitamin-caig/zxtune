package app.zxtune.rpc

import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import app.zxtune.core.Player
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.VisualizerStub
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VisualizerProxyTest {
    @Test
    fun `independent clients compare by Binder endpoint`() {
        val first = VisualizerProxy.getServer(VisualizerStub)
        val second = VisualizerProxy.getServer(VisualizerStub)
        val client = VisualizerProxy.getClient(first)
        val sameEndpoint = VisualizerProxy.getClient(first)
        assertNotSame(client, sameEndpoint)
        assertEquals(client, sameEndpoint)
        assertEquals(client.hashCode(), sameEndpoint.hashCode())
        assertNotEquals(client, VisualizerProxy.getClient(second))
        val descriptor = requireNotNull(first.interfaceDescriptor)
        val alias = Binder().apply {
            attachInterface(first.queryLocalInterface(descriptor), descriptor)
        }
        assertEquals(client, VisualizerProxy.getClient(alias))
    }

    @Test
    fun `tracking data uses the remote parcel path`() {
        val position = Player.TrackPosition(1, 2, 3, 4, 5, 6)
        val state = TrackingState(PlaybackGeneration(Int.MIN_VALUE), position)
        var current: TrackingState? = state
        val server = VisualizerProxy.getServer(object : Visualizer {
            override fun getSpectrum(levels: ByteArray) = levels.fill(42)

            override fun getTrackingState() = current

            override fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int) =
                when {
                    generation != current?.generation -> null
                    pattern == position.pattern -> "00 row\n01 row"
                    else -> ""
                }
        })
        val client = remoteClient(server)

        val levels = ByteArray(1)
        client.getSpectrum(levels)
        assertArrayEquals(byteArrayOf(42), levels)
        val tracking = requireNotNull(client.getTrackingState())
        assertEquals(state, tracking)
        val text = client.getPatternPresentation(tracking.generation, tracking.position.pattern)
        assertEquals("00 row\n01 row", text)
        assertEquals("", client.getPatternPresentation(state.generation, 3))
        assertNull(client.getPatternPresentation(PlaybackGeneration(Int.MAX_VALUE), 2))
        current = null
        assertNull(client.getTrackingState())
        assertNull(client.getPatternPresentation(state.generation, 2))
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
    fun `server spectrum failure propagates instead of returning silence`() {
        val provider = object : Visualizer by VisualizerStub {
            override fun getSpectrum(levels: ByteArray) {
                levels[0] = 30
                throw IllegalArgumentException("provider lost")
            }
        }
        val client = remoteClient(VisualizerProxy.getServer(provider))
        val levels = ByteArray(3) { 50 }
        assertThrows(IllegalArgumentException::class.java) { client.getSpectrum(levels) }
        assertArrayEquals(ByteArray(3) { 50 }, levels)
    }

    private fun remoteClient(server: IBinder) = VisualizerProxy.getClient(object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) =
            server.transact(code, data, reply, flags)
    })

    @Test
    fun `tracking argument errors propagate`() {
        val remoteError = VisualizerProxy.getClient(object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                requireNotNull(reply).writeException(IllegalArgumentException("invalid argument"))
                return true
            }
        })
        assertThrows(IllegalArgumentException::class.java) {
            remoteError.getPatternPresentation(PlaybackGeneration(1), -1)
        }
    }

    @Test
    fun `all client reads propagate Binder failures unchanged`() {
        for (failure in listOf(RemoteException("read failed"), DeadObjectException())) {
            val client = VisualizerProxy.getClient(object : Binder() {
                override fun onTransact(
                    code: Int,
                    data: Parcel,
                    reply: Parcel?,
                    flags: Int,
                ): Boolean = throw failure
            })
            assertSame(failure, assertThrows(RemoteException::class.java) {
                client.getSpectrum(ByteArray(1))
            })
            assertSame(failure, assertThrows(RemoteException::class.java) {
                client.getTrackingState()
            })
            assertSame(failure, assertThrows(RemoteException::class.java) {
                client.getPatternPresentation(PlaybackGeneration(1), 0)
            })
        }
    }
}
