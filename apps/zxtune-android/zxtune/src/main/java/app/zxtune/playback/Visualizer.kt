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
     * Fills [levels] with up to 96 spectrum bands for the audio being played, zeroing any
     * remaining entries. A gap fills the whole array with zeros; a failed request throws.
     */
    @Throws(Exception::class)
    fun getSpectrum(levels: ByteArray)
}
