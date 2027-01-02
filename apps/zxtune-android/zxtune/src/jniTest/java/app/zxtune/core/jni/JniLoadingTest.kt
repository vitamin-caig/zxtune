package app.zxtune.core.jni

import android.net.Uri
import app.zxtune.MainApplication
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.ResolvingException
import app.zxtune.core.Scanner
import app.zxtune.openFixture
import app.zxtune.use
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class JniLoadingTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `scanner loads concrete identifiers without expanding containers`() {
        MainApplication.initialize(RuntimeEnvironment.getApplication())
        val track = fixtureUri("track")
        val multitrack = fixtureUri("multitrack")
        val archive = fixtureUri("archive")
        assertEquals("AsSuRed ... Hi! My Frends ...", scanTitle(Identifier(track)))
        assertEquals("Looney Tunes", scanTitle(Identifier(multitrack, "#2")))
        assertEquals("bass sorrow", scanTitle(Identifier(archive, "coop-Jeffie/bass sorrow.pt3")))
        for (id in listOf(Identifier(multitrack), Identifier(archive, "coop-Jeffie"))) {
            assertThrows(ResolvingException::class.java) {
                Scanner.loadExact(id).use { }
            }
        }
        assertThrows(IOException::class.java) {
            Scanner.loadExact(Identifier(Uri.fromFile(temp.root))).use { }
        }
    }

    private fun fixtureUri(name: String) = Uri.fromFile(temp.newFile(name).apply {
        openFixture(name).use { input -> outputStream().use { input.copyTo(it) } }
    })

    private fun scanTitle(id: Identifier) = Scanner.loadExact(id).use {
        getProperty(ModuleAttributes.TITLE, "")
    }
}
