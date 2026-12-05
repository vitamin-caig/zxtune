package app.zxtune.core

import app.zxtune.Releaseable
import app.zxtune.TimeStamp

/**
 * Player interface
 */
interface Player :
    PropertiesContainer,
    Releaseable {
    /**
     * Position of the first sample of the current chunk/frame. Setting it seeks; the value
     * read back after a seek is the actual landing. Intra-frame offsets are not included:
     * callers add returned sample counts to this value.
     */
    var position: TimeStamp

    /**
     * @param levels Array of levels to store
     * @return Count of actually stored entries
     */
    fun analyze(levels: ByteArray): Int

    /**
     * Render at most the current native chunk into result[offset, offset + size)
     *
     * A call never advances to the next native chunk. A positive short return means the
     * chunk boundary was reached; zero on a positive request means end of stream.
     *
     * @param result Buffer to put interleaved stereo samples to
     * @param offset First sample index to write
     * @param size Count of samples to write; must be stereo-aligned
     * @return Count of rendered interleaved stereo samples; zero on end for positive request
     */
    fun render(result: ShortArray, offset: Int, size: Int): Int

    /**
     * Native loop iteration marker of the current chunk/frame
     */
    val renderedLoop: Long

    /**
     * @return Rendering performance in percents
     */
    val performance: Int

    /**
     * @return Playback progress in percents (may be >100!!!)
     */
    val progress: Int
}

/**
 * Legacy full-buffer adapter over the frame-limited [Player.render].
 * Returns the count written; short only at end of stream.
 */
fun Player.render(result: ShortArray): Int {
    var done = 0
    while (done < result.size) {
        val got = render(result, done, result.size - done)
        if (got <= 0) break
        done += got
    }
    return done
}
