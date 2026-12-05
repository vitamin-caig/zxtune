package app.zxtune.core.jni

import app.zxtune.core.Module
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.ResolvingException
import app.zxtune.openFixture
import app.zxtune.use
import java.nio.ByteBuffer
import org.junit.Assert
import org.junit.Assert.assertEquals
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
