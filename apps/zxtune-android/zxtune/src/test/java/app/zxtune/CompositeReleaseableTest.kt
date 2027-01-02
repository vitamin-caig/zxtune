package app.zxtune

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompositeReleaseableTest {
    @Test
    fun `releases dependents in reverse order once even if one throws`() {
        val released = mutableListOf<String>()
        val resources = object : CompositeReleaseable() {
            init {
                watch { released += "playback" }
                watch {
                    released += "session"
                    error("session release failed")
                }
                watch { released += "notification" }
            }
        }

        resources.release()
        resources.release()

        assertEquals(listOf("notification", "session", "playback"), released)
    }
}
