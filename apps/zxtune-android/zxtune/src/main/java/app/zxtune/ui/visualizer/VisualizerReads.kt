package app.zxtune.ui.visualizer

import app.zxtune.playback.Visualizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class VisualizerReads private constructor(private val source: Visualizer) {
    private val tracker = Mutex()
    private val spectrum = Mutex()
    private var users = 0

    suspend fun <T> withTrackerLock(io: CoroutineDispatcher, read: suspend () -> T): T =
        withContext(io) {
            tracker.withLock { read() }
        }

    suspend fun readSpectrum(io: CoroutineDispatcher, levels: ByteArray) = withContext(io) {
        spectrum.withLock {
            ensureActive()
            source.getSpectrum(levels)
        }
    }

    companion object {
        private val endpoints = mutableMapOf<Visualizer, VisualizerReads>()

        suspend fun <T> withSource(source: Visualizer, block: suspend (VisualizerReads) -> T): T {
            val reader = synchronized(endpoints) {
                endpoints.getOrPut(source) { VisualizerReads(source) }.also { ++it.users }
            }
            return try {
                block(reader)
            } finally {
                // Cancellation cannot release the endpoint until a blocking read returns.
                synchronized(endpoints) {
                    if (--reader.users == 0) endpoints.remove(source)
                }
            }
        }
    }
}
