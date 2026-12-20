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

internal const val MAX_SPECTRUM_BANDS = 96

data class TrackingState(val generation: Generation, val position: Player.TrackPosition) {
    /** Identifies an installed item within one visualizer connection. */
    @JvmInline
    value class Generation(val value: Int)
}

/** Synchronous provider behind the Visualizer Binder port. */
interface Visualizer {
    /**
     * Fills [levels] with logarithmic spectrum levels (0..100), lowest frequency first.
     * A gap fills the array with zeros. Entries beyond 1023 are always zero.
     */
    fun getSpectrum(levels: ByteArray)

    /** Latest render position, or null when no tracking state is available. */
    fun getTrackingState(): TrackingState?

    /**
     * Request text using the generation and pattern from [getTrackingState]. Returns empty text
     * for an unavailable pattern, or null if tracking or presentation is absent or stale.
     */
    fun getPatternPresentation(generation: TrackingState.Generation, pattern: Int): String?
}
