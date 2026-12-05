package app.zxtune.core.jni

import app.zxtune.TimeStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private val BEGINNING = TimeStamp.fromMilliseconds(0)

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerWrongHandleTest {

    private val underTest = JniPlayer(-1)

    init {
        JniApi.loadLibraryForTest()
    }

    @Test
    fun testSetStringProperty() {
        underTest.setProperty("property", "value")
        assertEquals("default", underTest.getProperty("property", "default"))
    }

    @Test
    fun testSetLongProperty() {
        underTest.setProperty("property", 1L)
        assertEquals(-1L, underTest.getProperty("property", -1L))
    }

    @Test
    fun testSetPosition() {
        underTest.position = BEGINNING
    }

    @Test
    fun testGetPosition() {
        assertEquals(BEGINNING, underTest.position)
    }

    @Test
    fun testGetPerformance() {
        assertEquals(0L, underTest.performance.toLong())
    }

    @Test
    fun testGetProgress() {
        assertEquals(0L, underTest.progress.toLong())
    }

    @Test
    fun testAnalyze() {
        assertEquals(0L, underTest.analyze(ByteArray(1)).toLong())
    }

    @Test
    fun testRender() {
        assertThrows(IllegalArgumentException::class.java) {
            underTest.render(ShortArray(1))
        }
    }

    @Test
    fun testRelease() = underTest.release()
}
