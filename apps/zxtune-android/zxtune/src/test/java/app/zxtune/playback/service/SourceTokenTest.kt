package app.zxtune.playback.service

import app.zxtune.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceTokenTest {
    @Test
    fun `packed token counters wrap independently`() = with(SourceToken) {
        var token = PcmSource.Token(0).withPlayback(SourceToken.SequenceId(1), Playback.Id(1))
        repeat(0xff) { token = token.nextTimeline() }
        assertEquals(0, token.timeline.value)
        assertEquals(1, token.playbackId.value)
        assertEquals(1, token.sequenceId.value)

        repeat(0xff) { token = token.afterSeek() }
        assertEquals(1, token.sequenceId.value)

        token = token.withPlayback(SourceToken.SequenceId(2), Playback.Id(1))
        assertEquals(2, token.sequenceId.value)
        assertEquals(1, token.timeline.value)
    }

    @Test
    fun `playback ids wrap without allocating zero`() {
        val ids = SourceToken.PlaybackIds(0xffffe)
        assertEquals(0xfffff, ids.next().value)
        assertEquals(1, ids.next().value)
        assertEquals(2, ids.next().value)
    }

    @Test
    fun `rejects playback ids outside the token field`() {
        with(SourceToken) {
            assertThrows<IllegalArgumentException> {
                PcmSource.Token(0).withPlayback(SourceToken.SequenceId(1), Playback.Id(0))
            }
            assertThrows<IllegalArgumentException> {
                PcmSource.Token(0).withPlayback(SourceToken.SequenceId(1), Playback.Id(1 shl 20))
            }
        }
    }
}
