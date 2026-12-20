package app.zxtune.playback.service

import app.zxtune.playback.TimelineId
import app.zxtune.playback.service.PcmSource.Token
import java.util.concurrent.atomic.AtomicInteger

internal object SourceToken {
    @JvmInline
    value class SequenceId(val value: Int)

    private val nextSequenceId = AtomicInteger()

    fun newSequenceId() = SequenceId(nextSequenceId.incrementAndGet())

    class PlaybackIds(private var last: Int = 0) {
        @Synchronized
        fun next(): Playback.Id {
            last = if (last == PLAYBACK_MASK) 1 else last + 1
            return Playback.Id(last)
        }
    }

    val Token.sequenceId: SequenceId get() = SequenceId(field(SEQUENCE))
    val Token.playbackId: Playback.Id get() = Playback.Id(field(PLAYBACK))
    val Token.timeline: TimelineId get() = TimelineId(field(TIMELINE))

    fun Token.nextTimeline() = withField(TIMELINE, timeline.value + 1)

    fun Token.afterSeek() = nextTimeline()

    fun Token.withPlayback(sequenceId: SequenceId, playbackId: Playback.Id): Token {
        require(playbackId.value in 1..PLAYBACK_MASK) {
            "Playback id does not fit the token field"
        }
        return withField(SEQUENCE, sequenceId.value)
            .withField(PLAYBACK, playbackId.value)
            .withField(TIMELINE, 1)
    }

    private fun Token.field(shift: Int): Int = (packed ushr shift) and mask(shift)

    private fun Token.withField(shift: Int, value: Int): Token {
        val mask = mask(shift)
        return Token((packed and (mask shl shift).inv()) or ((value and mask) shl shift))
    }

    private fun mask(shift: Int): Int = when (shift) {
        SEQUENCE -> SEQUENCE_MASK
        PLAYBACK -> PLAYBACK_MASK
        TIMELINE -> TIMELINE_MASK
        else -> error("Unknown token field at $shift")
    }

    private const val SEQUENCE = 0
    private const val PLAYBACK = 4
    private const val TIMELINE = 24
    private const val SEQUENCE_MASK = 0xf
    private const val PLAYBACK_MASK = Playback.Id.MAX_VALUE
    private const val TIMELINE_MASK = 0xff
}
