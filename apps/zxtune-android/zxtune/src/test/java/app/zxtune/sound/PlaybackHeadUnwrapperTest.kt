package app.zxtune.sound

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackHeadUnwrapperTest {
    private val underTest = PlaybackHeadUnwrapper()

    @Test
    fun `counts frames since first read`() {
        assertEquals(0, underTest.update(100u).value)
        assertEquals(10, underTest.update(110u).value)
    }

    @Test
    fun `unwraps 32-bit rollover`() {
        underTest.update(0xFFFFFFF0u)
        assertEquals(32, underTest.update(0x10u).value)
    }

    @Test
    fun `stays monotonic across multiple rollovers`() {
        underTest.update(0xFFFFFFF0u)
        underTest.update(0x10u)
        underTest.update(0xFFFFFFF0u)
        assertEquals(0x1_0000_0030L, underTest.update(0x20u).value)
    }

    @Test
    fun `reset restarts the timeline`() {
        underTest.update(100u)
        underTest.update(200u)
        underTest.reset()
        assertEquals(0, underTest.update(300u).value)
    }
}
