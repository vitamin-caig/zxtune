package app.zxtune.ui.visualizer

import androidx.annotation.MainThread
import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class VisualizerReads private constructor() {
    private val tracker = Mutex()
    private val spectrum = Mutex()
    private var users = 0

    suspend fun <T> withTracker(block: suspend () -> T): T = tracker.withLock { block() }

    suspend fun readSpectrum(io: CoroutineDispatcher, source: Visualizer, levels: ByteArray) =
        withContext(io) {
            spectrum.withLock {
                ensureActive()
                source.getSpectrum(levels)
            }
        }

    companion object {
        private val endpoints = mutableMapOf<Visualizer, VisualizerReads>()

        @MainThread
        suspend fun withSource(source: Visualizer, block: suspend (VisualizerReads) -> Unit) {
            val reader = endpoints.getOrPut(source) { VisualizerReads() }
            ++reader.users
            try {
                block(reader)
            } finally {
                // Cancellation cannot release the endpoint until a blocking read returns.
                if (--reader.users == 0) endpoints.remove(source)
            }
        }
    }
}
