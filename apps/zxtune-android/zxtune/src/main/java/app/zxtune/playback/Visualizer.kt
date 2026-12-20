/**
 *
 * @file
 *
 * @brief Visual data provider interface
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

import app.zxtune.core.Player

/** Identifies an installed item within one visualizer connection. */
@JvmInline
value class PlaybackGeneration(val value: Int)

data class TrackingState(val generation: PlaybackGeneration, val position: Player.TrackPosition)

interface Visualizer {
    /**
     * Fills [levels] with logarithmic spectrum levels (0..100), lowest frequency first.
     * A gap fills the array with zeros. Entries beyond 1023 are always zero.
     */
    @Throws(Exception::class)
    fun getSpectrum(levels: ByteArray)

    /** Latest render position, or null when no tracking state is available. */
    fun getTrackingState(): TrackingState?

    /**
     * Request text using the generation and pattern from [getTrackingState]. Returns empty text
     * for an unavailable pattern, or null if tracking or presentation is absent or stale.
     */
    fun getPatternPresentation(generation: PlaybackGeneration, pattern: Int): String?
}
