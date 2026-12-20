package app.zxtune.rpc

import android.os.IBinder
import app.zxtune.core.Player
import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer

object VisualizerProxy {
    @JvmStatic
    fun getClient(binder: IBinder): Visualizer = ClientStub(binder)

    @JvmStatic
    fun getServer(visualizer: Visualizer): IBinder = ServerStub(visualizer)

    private class ClientStub(binder: IBinder) : Visualizer {
        private val delegate = IVisualizer.Stub.asInterface(binder)

        override fun equals(other: Any?) =
            other is ClientStub && delegate.asBinder() == other.delegate.asBinder()

        override fun hashCode() = delegate.asBinder().hashCode()

        override fun getSpectrum(levels: ByteArray) = delegate.getSpectrum(levels)

        override fun getTrackingState() = delegate.trackingState?.let { state ->
            TrackingState(
                PlaybackGeneration(state.generation),
                Player.TrackPosition(
                    state.position,
                    state.pattern,
                    state.line,
                    state.tempo,
                    state.quirk,
                    state.channels,
                ),
            )
        }

        override fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int) =
            delegate.getPatternPresentation(generation.value, pattern)
    }

    private class ServerStub(private val delegate: Visualizer) : IVisualizer.Stub() {
        override fun getSpectrum(levels: ByteArray) = delegate.getSpectrum(levels)

        override fun getTrackingState() = delegate.getTrackingState()?.let { state ->
            val tracking = state.position
            TrackingStateParcel().apply {
                generation = state.generation.value
                position = tracking.position
                pattern = tracking.pattern
                line = tracking.line
                tempo = tracking.tempo
                quirk = tracking.quirk
                channels = tracking.channels
            }
        }

        override fun getPatternPresentation(generation: Int, pattern: Int) =
            delegate.getPatternPresentation(PlaybackGeneration(generation), pattern)
    }
}
