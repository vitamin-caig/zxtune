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
     * @return Position
     */
    /**
     * @param pos Position
     */
    var position: TimeStamp

    /**
     * Fills [levels] with logarithmic spectrum levels (0..100) for a live player.
     * An invalid or released handle leaves the buffer unchanged.
     */
    fun analyze(levels: ByteArray)

    /**
     * Tracker position for the renderer's next block, or null if unavailable.
     * Ignores buffered PCM and is not aligned to audible output.
     * This read may overlap rendering or seeking; the owner must serialize render and seek.
     */
    val trackPosition: TrackPosition?

    /**
     * Render next result.length bytes of sound data
     *
     * @param result Buffer to put data
     * @return Is there more data to render
     */
    fun render(result: ShortArray): Boolean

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
