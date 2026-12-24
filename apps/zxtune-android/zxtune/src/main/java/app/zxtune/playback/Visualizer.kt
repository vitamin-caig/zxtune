/**
 *
 * @file
 *
 * @brief Visual data provider interface
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

interface Visualizer {
    /**
     * Fills [levels] with logarithmic spectrum levels (0..100), lowest frequency first.
     * A gap fills the array with zeros. Entries beyond 1023 are always zero.
     */
    @Throws(Exception::class)
    fun getSpectrum(levels: ByteArray)
}
