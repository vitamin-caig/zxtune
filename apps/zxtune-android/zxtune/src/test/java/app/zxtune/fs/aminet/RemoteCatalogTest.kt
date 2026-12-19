package app.zxtune.fs.aminet

import android.net.Uri
import app.zxtune.fs.http.HttpInputStream
import app.zxtune.fs.http.HttpProvider
import app.zxtune.fs.http.HttpProviderFactory
import app.zxtune.fs.http.MultisourceHttpProvider
import app.zxtune.fs.httpdir.RemoteCatalogTestBase
import app.zxtune.net.Http
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

@RunWith(ParameterizedRobolectricTestRunner::class)
class RemoteCatalogTest(remoteUrlIdx: Int) : RemoteCatalogTestBase(remoteUrlIdx) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters
        fun data() = Array(Path.REMOTE_URLS_COUNT) { i -> i }
    }

    @Before
    fun setUp() {
        val provider = object : HttpProvider by HttpProviderFactory.createTestProvider() {
            override fun getInputStream(uri: Uri) = HttpInputStream(
                Http.createConnection(uri.toString()).apply {
                    // Match Android's gzip request behavior on the host JVM.
                    setRequestProperty("Accept-Encoding", "gzip")
                }
            )
        }
        catalog = RemoteCatalog(MultisourceHttpProvider(provider))
    }

    @Test
    fun `test root`() = with(Path.create()) {
        val entries = arrayOf(
            "32bit",
            "@MP3s by 32bit choonz (12 packages)",
            "xm",
            "@Multichannel xm mods (415 packages)"
        )
        test(this, entries, Mode.CHECK_MISSED)
    }

    @Test
    fun `test listing`() = with(Path.parse(Uri.parse("aminet:/piano"))!!) {
        val entries = arrayOf(
            "/piano/BananaRag.lha",
            "33K@Banana Rag. Cool rag tune by HeLMeR",
            "/piano/wzl_laudamus.lzh",
            "99K@Protracker module by The Weasel ****+"
        )
        test(this, entries, Mode.CHECK_MISSED)
    }

    @Test
    fun `test search`() {
        val entries = arrayOf(
            "/misc/BeginLife.lha",
            "116K@Rymix/[Death] mod: \\'Beginning of Life\\'",
            "/wmr/newbegin.lha",
            "155K@IMM-Mon: \\\"A New Beginning\\\" by Deeno"
        )
        with(CheckingVisitor(entries, Mode.CHECK_MISSED)) {
            (catalog as RemoteCatalog).find("begin", this)
            check()
        }
    }
}
