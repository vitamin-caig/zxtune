/**
 * @file
 * @brief PCM output target interface for the fixed-source transport
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.sound

import app.zxtune.Releaseable

/** S16 stereo output. Only the writer starts, stops and releases the target, and writes PCM. */
internal interface PcmTarget : Releaseable {
    val sampleRate: Frequency

    /** Effective sink capacity in stereo frames; it may change with the output route. */
    val capacityFrames: FramesCount

    /**
     * Allocates a caller-owned, zero-filled buffer with [CHANNELS_COUNT] shorts per frame of
     * the effective sink buffer size. Falls back to the configured size if unavailable.
     */
    fun allocateBuffer(): PcmBuffer

    /** Starts a new run and establishes its playback head origin before any write. */
    fun start()

    /**
     * One write attempt. Reads only [pcm] and does not retain it after the call returns.
     * Returns the number of shorts accepted, or zero if no progress was made. A negative
     * platform result is an exception. The target does not retry.
     */
    fun writeSamples(pcm: PcmBuffer.Slice): SamplesCount

    /**
     * Playback position since [start], in stereo PCM frames (one left and one right sample per
     * frame). Hardware counter wrap behavior is unspecified. Returns null if the head is
     * unavailable; may be called during a write. A null head never stalls a drain: the writer
     * falls back to the accepted-sample count.
     */
    fun playbackHead(): FrameIndex?

    /** Ends the current run and invalidates its head. The target may be started again. */
    fun stop()

    fun interface Factory {
        /** Creates output at the hardware-derived rate on the output dispatcher. */
        fun create(): PcmTarget
    }
}
