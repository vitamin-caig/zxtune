package app.zxtune.core.jni

import app.zxtune.TimeStamp
import app.zxtune.core.Module
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.ResolvingException
import app.zxtune.core.render
import app.zxtune.openFixture
import app.zxtune.use
import java.nio.ByteBuffer
import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniApiTest {

    private lateinit var api: JniApi

    private fun readFile(name: String): ByteBuffer {
        val data = openFixture(name).use { it.readBytes() }
        return ByteBuffer.allocateDirect(data.size).apply {
            put(data)
            position(0)
        }
    }

    @Before
    fun setUp() {
        api = JniApi()
    }

    @Test
    fun testPicturesInArchive() {
        val cb = mock<DetectCallback>()
        val data = readFile("archive_pics")
        api.detectModules(data, cb, null)
        verify(cb).onPicture(eq("in/folder.png"), argThat { size == 5873 })
        verify(cb).onPicture(eq("simple.jpg"), argThat { size == 46835 })
        verifyNoMoreInteractions(cb)
    }

    @Test
    fun testPictureInModules() {
        checkHasPicture(api.loadModule(readFile("coverart_ogg"), ""), 5873)
        checkHasPicture(api.loadModule(readFile("coverart_mp3"), ""), 5873)
        checkHasPicture(api.loadModule(readFile("coverart_flac"), ""), 46835)
    }

    @Test
    fun `exact module loading selects a track rather than expanding its container`() {
        assertTitle(readFile("track"), "", "AsSuRed ... Hi! My Frends ...")
        val multitrack = readFile("multitrack")
        assertUnresolvable(multitrack, "")
        assertTitle(multitrack, "#2", "Looney Tunes")
        val archive = readFile("archive")
        assertUnresolvable(archive, "coop-Jeffie")
        assertUnresolvable(archive, "nonexistent.pt3")
        assertTitle(archive, "coop-Jeffie/bass sorrow.pt3", "bass sorrow")
    }

    @Test
    fun `tracker position follows the renderer even with buffered PCM`() {
        api.loadModule(readFile("archive"), "auricom.pt3").use {
            val module = this
            assertEquals("", getPatternPresentation(Int.MAX_VALUE))
            Assert.assertThrows(IllegalArgumentException::class.java) {
                getPatternPresentation(-1)
            }
            createPlayer(44100).use {
                val initial = requireNotNull(trackPosition)
                val (order, pattern, line, tempo, quirk, channels) = initial
                assertEquals(0, order)
                assertEquals(0, pattern)
                assertEquals(0, line)
                assertTrue(tempo > 1)
                assertEquals(0, quirk)
                assertTrue(channels in 0..3)
                val text = requireNotNull(module.getPatternPresentation(pattern))
                assertTrue(text.isNotEmpty() && !text.endsWith('\n'))
                assertTrue(text.lineSequence().first().startsWith("00"))

                // PT3 at 50 Hz: a two-sample read renders a whole frame and buffers its tail.
                val frame = ShortArray(2 * 44100 / 50)
                assertEquals(2, render(ShortArray(2)))
                assertEquals(initial.copy(quirk = 1), trackPosition)
                assertEquals(frame.size - 2, render(ShortArray(frame.size - 2)))
                assertEquals(initial.copy(quirk = 1), trackPosition)
                repeat(tempo - 1) { assertEquals(frame.size, render(frame)) }
                val next = requireNotNull(trackPosition)
                assertEquals(1, next.line)
                assertEquals(0, next.quirk)
                assertTrue(text.lines()[next.line].startsWith("01"))

                position = TimeStamp.fromMilliseconds(0)
                assertEquals(initial, trackPosition)

                val maxBuffers = module.duration.toMilliseconds() / 100 + 2
                // The fixture's fourth order entry points to pattern 5.
                assertTrue((0 until maxBuffers * 5).any {
                    assertTrue(render(frame) > 0)
                    trackPosition?.position == 3
                })
                val later = requireNotNull(trackPosition)
                assertEquals(5, later.pattern)
                assertEquals(3, later.channels)
            }
        }
    }

    @Test
    fun `native tracking snapshot fills only the fields that fit`() {
        val readFields = JniPlayer::class.java.getDeclaredMethod(
            "readTrackPosition",
            IntArray::class.java,
        ).apply { isAccessible = true }
        api.loadModule(readFile("archive"), "auricom.pt3").use {
            createPlayer(44100).use {
                val (order, pattern, line, tempo, quirk, channels) = requireNotNull(trackPosition)
                val expected = intArrayOf(order, pattern, line, tempo, quirk, channels)
                for (size in listOf(0, 1, 5, 6, 8)) {
                    val output = IntArray(size) { -1 }
                    val written = minOf(size, expected.size)
                    assertEquals(written, readFields.invoke(this, output))
                    Assert.assertArrayEquals(
                        IntArray(size) { if (it < written) expected[it] else -1 },
                        output,
                    )
                }
            }
        }
    }

    @Test
    fun `released tracker module no longer exposes pattern text`() {
        val module = api.loadModule(readFile("archive"), "auricom.pt3")
        module.release()
        assertNull(module.getPatternPresentation(0))
    }

    @Test
    fun `non-tracker playback has no pattern text or tracking snapshot`() {
        api.loadModule(readFile("coverart_flac"), "").use {
            assertNull(getPatternPresentation(0))
            createPlayer(44100).use {
                assertEquals(2, render(ShortArray(2)))
                assertNull(trackPosition)
            }
        }
    }

    @Test
    fun `module detection reports concrete track paths`() {
        assertEquals(setOf("#1", "#2", "#3", "#4", "#5"), detectPaths(readFile("multitrack")))
        assertEquals(
            setOf("auricom.pt3", "coop-Jeffie/bass sorrow.pt3"),
            detectPaths(readFile("archive"))
        )
    }

    private fun assertTitle(data: ByteBuffer, path: String, title: String) {
        api.loadModule(data, path).use {
            assertEquals(title, getProperty(ModuleAttributes.TITLE, ""))
        }
    }

    private fun assertUnresolvable(data: ByteBuffer, path: String) {
        Assert.assertThrows(ResolvingException::class.java) { api.loadModule(data, path).use { } }
    }

    private fun detectPaths(data: ByteBuffer) = buildSet {
        api.detectModules(data, object : DetectCallback {
            override fun onModule(subPath: String, obj: Module) {
                obj.use { assertTrue(add(subPath)) }
            }

            override fun onPicture(subPath: String, obj: ByteArray) = Unit
        }, null)
    }

    private fun checkHasPicture(module: Module, expectedSize: Int) = module.use {
        requireNotNull(module.getProperty(ModuleAttributes.PICTURE, null)).run {
            Assert.assertEquals(expectedSize, size)
        }
    }

    @Test
    fun testModuleDataUnresolved() {
        val cb = mock<DataCallback>()
        val multitrack = readFile("multitrack")
        Assert.assertThrows(ResolvingException::class.java) {
            api.loadModuleData(multitrack, "+unGZIP", cb)
        }
        val packed = readFile("gzipped")
        // see commit related changes
        Assert.assertThrows(ResolvingException::class.java) {
            api.loadModuleData(packed, "#1", cb)
        }
        verifyNoInteractions(cb)
    }

    @Test
    fun testModuleDataInArchive() {
        val cb = mock<DataCallback>()
        val data = readFile("archive")
        api.loadModuleData(data, "auricom.pt3", cb)
        api.loadModuleData(data, "coop-Jeffie/bass sorrow.pt3", cb)
        verify(cb).onData(argThat { isDirect && !isReadOnly && remaining() == 2253 })
        verify(cb).onData(argThat { isDirect && !isReadOnly && remaining() == 6948 })
        verifyNoMoreInteractions(cb)
    }

    @Test
    fun testModuleDataInCompressed() {
        val cb = mock<DataCallback>()
        val data = readFile("gzipped")
        api.loadModuleData(data, "+unGZIP", cb)
        verify(cb).onData(argThat { isDirect && !isReadOnly && remaining() == 83216 })
        verifyNoMoreInteractions(cb)
    }

    @Test
    fun testModuleDataInMultitrack() {
        val cb = mock<DataCallback>()
        val data = readFile("multitrack")
        api.loadModuleData(data, "#1", cb)
        api.loadModuleData(data, "#2", cb)
        verify(cb, times(2)).onData(argThat {
            isDirect && !isReadOnly &&
                remaining() == data.remaining()
        })
        verifyNoMoreInteractions(cb)
    }
}
