/**
 *
 * @file
 *
 * @brief Stub singleton implementation of Visualizer
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.stubs

import app.zxtune.playback.PlaybackGeneration
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer

object VisualizerStub : Visualizer {
    override fun getSpectrum(levels: ByteArray) = levels.fill(0)

    override fun getTrackingState(): TrackingState? = null

    override fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int): String? =
        null

    // TODO: remove
    @JvmStatic
    fun instance() = VisualizerStub
}
