package app.zxtune.playback

import android.content.Context
import android.net.Uri
import app.zxtune.MainApplication
import app.zxtune.fs.Vfs
import app.zxtune.io.Io.copy
import app.zxtune.io.TransactionalOutputStream
import app.zxtune.openFixture
import app.zxtune.use
import java.io.BufferedInputStream
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class FileIteratorTest {
    private lateinit var tmpDir: File
    private lateinit var context: Context

    private fun getFile(fixture: String, filename: String) = with(File(tmpDir, filename)) {
        BufferedInputStream(openFixture(fixture)).use { input ->
            TransactionalOutputStream(this).use { out ->
                val size = copy(input, out)
                Assert.assertTrue(size > 0)
                out.flush()
            }
        }
        Vfs.resolve(Uri.fromFile(this)).uri
    }

    @Before
    fun setUp() {
        MainApplication.initialize(RuntimeEnvironment.getApplication())
        context = RuntimeEnvironment.getApplication()
        tmpDir = Files.createTempDirectory("FileIteratorTest").toFile()
    }

    @After
    fun tearDown() {
        tmpDir.deleteRecursively()
    }

    private fun titlesFrom(uri: Uri): List<String> = buildList {
        val iterator = FileIterator.create(context, uri)
        do {
            val item = iterator.item
            add(item.module.use { item.title })
        } while (iterator.next())
    }

    @Test
    fun testTrack() {
        getFile("multitrack", "0")
        val track = getFile("track", "1")
        getFile("gzipped", "2")
        assertEquals(listOf("AsSuRed ... Hi! My Frends ...", "sll3"), titlesFrom(track))
    }

    @Test
    fun testSingleArchived() {
        getFile("multitrack", "0")
        val gzipped = getFile("gzipped", "1")
        getFile("track", "2")
        assertEquals(
            listOf("sll3", "AsSuRed ... Hi! My Frends ..."),
            titlesFrom(gzipped.withFragment("+unGZIP"))
        )
    }

    @Test
    fun testArchivedElement() {
        getFile("multitrack", "0")
        val archived = getFile("archive", "1")
        getFile("track", "2")
        assertEquals(
            listOf("bass sorrow"),
            titlesFrom(archived.withFragment("coop-Jeffie/bass sorrow.pt3"))
        )
    }

    @Test
    fun testMultitrackElement() {
        getFile("gzipped", "0")
        val multitrack = getFile("multitrack", "1")
        getFile("track", "2")
        assertEquals(
            listOf("Looney Tunes", "Like Cats And Mice", "Victory is Mine!", "Game Over"),
            titlesFrom(multitrack.withFragment("#2"))
        )
    }
}

private fun Uri.withFragment(fragment: String) = buildUpon().fragment(fragment).build()
