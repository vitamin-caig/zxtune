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
     * Tracker position for the renderer's next block, or null if unavailable.
     * Ignores buffered PCM and is not aligned to audible output.
     * This read may overlap rendering or seeking; the owner must serialize render and seek.
     */
    val trackPosition: TrackPosition? get() = null

    /**
     * Render at most the current native chunk into result[offset, offset + size)
     *
     * A call never advances to the next native chunk. A positive short return means the
     * chunk boundary was reached; zero on a positive request means end of stream.
     *
     * A zero [size] stages the next native chunk without consuming it or changing [position]
     * or [renderedLoop], and returns the count of staged samples. Setting [position] drops the
     * staged chunk. A positive request delivers at most that staged chunk.
     *
     * @param result Buffer to put interleaved stereo samples to
     * @param offset First sample index to write
     * @param size Count of samples to write; must be stereo-aligned
     * @return Count of rendered interleaved stereo samples; zero on end for positive request
     */
    fun render(result: ShortArray, offset: Int, size: Int): Int

    /**
     * Analyze the PCM returned by the last positive-size [render] once, before another render
     * (including priming) or seek. Rendering alone never runs analysis.
     * Writes only the last spectrum snapshot from that batch, with one band per byte of
     * [levels] (1–96). Returns the number of levels written, 0 if no new snapshot, or -1 on
     * analysis failure.
     * Seek, loop and PCM rendered without analysis break continuity.
     */
    fun analyze(levels: ByteArray): Int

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

    /** [position] is the order index; [channels] is the active channel count. */
    data class TrackPosition(
        val position: Int,
        val pattern: Int,
        val line: Int,
        val tempo: Int,
        val quirk: Int,
        val channels: Int,
    )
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
