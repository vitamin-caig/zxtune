package app.zxtune.playback.service

import app.zxtune.TimeStamp
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer

internal data class Slice(
    val pcm: PcmBuffer.Slice,
    val token: PcmSource.Token,
    val start: TimeStamp,
    val end: TimeStamp,
    val spectrum: CapturedSpectrum? = null,
) : PullResult

internal class CaptureSegment(val run: Player.RunId)

internal data class SpectrumSnapshot(val endFrameOffset: Int, val levels: ByteArray)

internal data class CapturedSpectrum(
    val segment: CaptureSegment,
    val snapshots: List<SpectrumSnapshot>,
) {
    fun portion(start: Int, end: Int) = copy(
        snapshots = snapshots.mapNotNull {
            if (it.endFrameOffset > start && it.endFrameOffset <= end) {
                it.copy(endFrameOffset = it.endFrameOffset - start)
            } else {
                null
            }
        }
    )
}

internal sealed interface PullResult {
    sealed interface Terminal : PullResult

    data object End : Terminal

    data class Failed(val cause: Exception) : Terminal

    data object Superseded : PullResult
}

internal interface PcmSource {
    @JvmInline
    value class Token(internal val packed: Int)

    /**
     * Sample rate of the PCM produced by this source. Must match the output target.
     */
    val sampleRate: Frequency

    /**
     * Current token. Pass it back unchanged; the receiving operation validates it.
     */
    val token: Token

    /**
     * Pulls for the given output [run] and source [token]. Borrows the nonempty [destination]
     * until the call exits. It may write PCM even if the pull is superseded.
     *
     * [Slice] refers to the written prefix of [destination]. Keep that range intact until
     * output is done with it. The optional [Slice.spectrum] is detached and must not be
     * mutated. The call suspends while loading and signals end with [PullResult.End].
     */
    suspend fun pull(run: Player.RunId, token: Token, destination: PcmBuffer.Slice): PullResult
}
