package app.zxtune.playback

import android.net.Uri
import app.zxtune.MainApplication
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.ResolvingException
import app.zxtune.core.Scanner
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsFile
import app.zxtune.fs.provider.CachingResolver
import app.zxtune.fs.provider.Provider
import app.zxtune.io.Io.copy
import app.zxtune.io.TransactionalOutputStream
import app.zxtune.openFixture
import app.zxtune.playback.service.ItemLoader
import app.zxtune.playback.service.QueueFactory
import app.zxtune.use
import app.zxtune.utils.StubProgressCallback
import app.zxtune.withRingtoneItem
import java.io.BufferedInputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ContentProviderController

@RunWith(RobolectricTestRunner::class)
class FileLoadingTest {
    private lateinit var tmpDir: File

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
        tmpDir = Files.createTempDirectory("FileLoadingTest").toFile()
    }

    @After
    fun tearDown() {
        tmpDir.deleteRecursively()
    }

    private suspend fun ringtoneTitle(uri: Uri) = withRingtoneItem(Identifier(uri)) {
        it.track.title
    }

    @Test
    fun `ringtone selects the requested file rather than its neighbors`() = runBlocking {
        getFile("multitrack", "0")
        val track = getFile("track", "1")
        getFile("gzipped", "2")
        assertEquals("AsSuRed ... Hi! My Frends ...", ringtoneTitle(track))
    }

    @Test
    fun `ringtone opens a packed single track`() = runBlocking {
        getFile("multitrack", "0")
        val gzipped = getFile("gzipped", "1")
        getFile("track", "2")
        assertEquals("sll3", ringtoneTitle(gzipped.withFragment("+unGZIP")))
    }

    @Test
    fun `provider continuation uses the physical position of a packed single track`() =
        runBlocking {
            val track = getFile("track", "1.pt3")
            val packed = getFile("gzipped", "2.pt3.gz")
            getFile("multitrack", "3.ay")
            val after = getFile("track", "4.pt3")
            val provider = ContentProviderController.of(Provider()).create().get()
            try {
                QueueFactory.fileOrFeed(checkNotNull(provider.context), Mutex()).use {
                    val uri = packed.withFragment("+unGZIP")
                    val anchor = select(uri).getOrThrow().use {
                        val ref = checkNotNull(nextItem().getOrThrow())
                        checkNotNull(ItemLoader.open(ref).getOrThrow()).use {
                            assertEquals("sll3", this.track.title)
                        }
                        ref
                    }
                    backward(anchor).getOrThrow().use {
                        assertEquals(track, nextItem().getOrThrow()?.id)
                        assertEquals(null, nextItem().getOrThrow())
                    }
                    forward(anchor).getOrThrow().use {
                        while (true) {
                            val ref = checkNotNull(nextItem().getOrThrow())
                            val item = ItemLoader.open(ref).getOrThrow()
                            if (item != null) {
                                item.use { assertEquals(after, id) }
                                break
                            }
                        }
                        assertEquals(null, nextItem().getOrThrow())
                    }
                }
            } finally {
                provider.shutdown()
            }
        }

    @Test
    fun `non-indexing resolve does not prevent a later forced archive resolve`() = runBlocking {
        val file = getFile("multitrack", "cold.ay")
        val resolver = CachingResolver()
        val passive = resolver.resolveWithoutIndexing(file).getOrThrow()
        Assert.assertTrue(passive is VfsFile && passive !is VfsDir)
        val forced = resolver.resolve(file, StubProgressCallback.instance()).getOrThrow()
        Assert.assertTrue(forced is VfsDir)
    }

    @Test
    fun `ringtone opens the requested archive child`() = runBlocking {
        getFile("multitrack", "0")
        val archived = getFile("archive", "1")
        getFile("track", "2")
        assertEquals(
            "bass sorrow",
            ringtoneTitle(archived.withFragment("coop-Jeffie/bass sorrow.pt3"))
        )
    }

    @Test
    fun `ringtone opens the requested multitrack child`() = runBlocking {
        getFile("gzipped", "0")
        val multitrack = getFile("multitrack", "1")
        getFile("track", "2")
        assertEquals("Looney Tunes", ringtoneTitle(multitrack.withFragment("#2")))
    }

    @Test
    fun `ringtone does not expand a multitrack file without a track id`() {
        val multitrack = getFile("multitrack", "tracks.ay")
        assertThrows(ResolvingException::class.java) {
            runBlocking { ringtoneTitle(multitrack) }
        }
    }

    @Test
    fun `scanner can stop expanding a playlist after the first track`() {
        getFile("track", "first.pt3")
        getFile("gzipped", "second.pt3.gz")
        val playlist = File(tmpDir, "tracks.xspf").apply {
            writeText(
                """
                <playlist version="1" xmlns="http://xspf.org/ns/0/">
                  <trackList>
                    <track><location>first.pt3</location></track>
                    <track><location>second.pt3.gz</location></track>
                  </trackList>
                </playlist>
                """.trimIndent()
            )
        }
        val loaded = mutableListOf<String?>()
        Scanner.analyzeFile(
            Vfs.resolve(Uri.fromFile(playlist)) as VfsFile,
            object : Scanner.Callback {
                override fun isDone() = loaded.isNotEmpty()

                override fun onModule(id: Identifier, module: Module) = module.use {
                    loaded.add(id.dataLocation.lastPathSegment)
                    Unit
                }

                override fun onError(id: Identifier, e: Exception) = throw e
            }
        )
        assertEquals(listOf("first.pt3"), loaded)
    }
}

private fun Uri.withFragment(fragment: String) = buildUpon().fragment(fragment).build()
