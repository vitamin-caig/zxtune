/**
 *
 * @file
 *
 * @brief Visual data provider interface
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

internal const val MAX_SPECTRUM_BANDS = 96

interface Visualizer {
    /**
     * Writes up to 96 spectrum bands for the audio being played. Zero is a normal gap;
     * an unavailable connection throws.
     */
    @Throws(Exception::class)
    fun getSpectrum(levels: ByteArray): Int
}
