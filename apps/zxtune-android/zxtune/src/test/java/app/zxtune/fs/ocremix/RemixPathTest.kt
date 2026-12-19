package app.zxtune.fs.ocremix

import app.zxtune.fs.http.HttpProvider
import app.zxtune.fs.http.MultisourceHttpProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemixPathTest {
    @Test
    fun `uses the official download link when no mirror MP3 is listed`() {
        assertEquals(
            FilePath("music/remixes/Official.mp3"),
            findPath(
                "https://ocrmirror.org/files/images/cover.png",
                "https://ocremix.org/files/images/cover.png",
                "https://ocremix.org/files/music/remixes/Official.mp3",
            ),
        )
    }

    @Test
    fun `still prefers a mirror MP3`() {
        assertEquals(
            FilePath("music/remixes/Mirror.mp3"),
            findPath(
                "https://ocremix.org/files/music/remixes/Official.mp3",
                "https://ocrmirror.org/files/images/cover.png",
                "https://ocrmirror.org/files/music/remixes/Mirror.mp3",
            ),
        )
    }

    @Test
    fun `ignores nonmusic and unrelated hosts`() {
        assertNull(
            findPath(
                "https://ocremix.org/files/images/cover.png",
                "https://ocremix.org.example/files/music/remixes/Other.mp3",
            ),
        )
    }

    private fun findPath(vararg urls: String): FilePath? {
        val html = urls.joinToString("") { """<a href="$it">Download</a>""" }
        val provider = mock<HttpProvider> {
            on { getInputStream(any()) } doReturn html.byteInputStream()
        }
        return RemoteCatalog(MultisourceHttpProvider(provider)).findRemixPath(Remix.Id("OCR04768"))
    }
}
