/**
 * @file
 * @brief Playback head unwrapper
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.sound

// AudioTrack reports an unsigned 32-bit frame counter which wraps periodically.
// Keep the value monotonic and relative to the first read after start().
internal class PlaybackHeadUnwrapper {
    private var base: UInt? = null
    private var last: UInt = 0u
    private var wraps: Long = 0

    @Synchronized
    fun reset() {
        base = null
        last = 0u
        wraps = 0
    }

    @Synchronized
    fun update(raw: UInt): FrameIndex {
        val start = base ?: raw.also {
            base = it
            last = it
        }
        if (raw < last) {
            wraps += 1L shl Int.SIZE_BITS
        }
        last = raw
        return FrameIndex(raw.toLong() + wraps - start.toLong())
    }
}
