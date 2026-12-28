package app.zxtune.fs.modland

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.zxtune.BuildConfig
import app.zxtune.TimeStamp.Companion.fromDays
import app.zxtune.fs.http.HttpProviderFactory
import app.zxtune.fs.http.MultisourceHttpProvider
import app.zxtune.utils.ProgressCallback
import app.zxtune.utils.StubProgressCallback
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalMatchers.geq
import org.mockito.AdditionalMatchers.gt
import org.mockito.AdditionalMatchers.lt
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemoteCatalogTest {

    private lateinit var catalog: RemoteCatalog

    @Before
    fun setUp() = with(HttpProviderFactory.createTestProvider()) {
        catalog = RemoteCatalog(MultisourceHttpProvider(this))
    }

    @Test
    fun `test authors`() {
        val visitor = mock<Catalog.Visitor<Group>>()
        val progress = mock<ProgressCallback>()
        val pagesMin = 3
        val groupsApprox = 90
        catalog.getAuthors().queryGroups("#", visitor, progress)

        verify(visitor).accept(argThat { matches(24209, "$4753 Softcopy", 33) })
        verify(visitor).accept(argThat { matches(22396, "9Nobo8", 1) })
        verify(visitor, atLeast(groupsApprox)).accept(any())
        verify(progress, atLeast(pagesMin)).onProgressUpdate(gt(0), geq(groupsApprox))
        verifyNoMoreInteractions(visitor, progress)
    }

    @Test
    fun `test authors tracks`() {
        val visitor = mock<Catalog.Visitor<Track>>()
        val progress = mock<ProgressCallback>()
        val minTracks = 670
        catalog.getAuthors().queryTracks(172 /*4-Mat*/, visitor, progress)

        verify(visitor).accept(
            Track(
                "/pub/modules/Nintendo%20SPC/4-Mat/Micro%20Machines/01%20-%20main%20theme.spc",
                66108
            )
        )
        verify(visitor).accept(Track("/pub/modules/Fasttracker%202/4-Mat/blade1.xm", 24504))
        verify(visitor, atLeast(minTracks)).accept(any())
        verify(progress, atLeast(minTracks / 40)).onProgressUpdate(any(), gt(minTracks))
        verifyNoMoreInteractions(visitor, progress)
    }

    @Test
    fun `test collections`() {
        val visitor = mock<Catalog.Visitor<Group>>()
        val progress = mock<ProgressCallback>()
        val pagesMin = 5
        val groupsApprox = 150
        catalog.getCollections().queryGroups("O", visitor, progress)

        verify(visitor).accept(argThat { matches(5307, "O&F", 10) })
        verify(visitor).accept(argThat { matches(5607, "Ozzyoss", 5) })
        verify(visitor, atLeast(groupsApprox)).accept(any())
        verify(progress, atLeast(pagesMin)).onProgressUpdate(
            gt(groupsApprox / pagesMin),
            gt(groupsApprox)
        )
        verifyNoMoreInteractions(visitor, progress)
    }

    @Test
    fun `test formats`() {
        val visitor = mock<Catalog.Visitor<Group>>()
        val progress = mock<ProgressCallback>()
        val pagesMin = 1
        val groupsApprox = 25
        catalog.getFormats().queryGroups("M", visitor, progress)
        verify(visitor).accept(argThat { matches(278, "Mad Tracker 2", 93) })
        verify(visitor).accept(argThat { matches(264, "MVX Module", 12) })
        verify(visitor, atLeast(groupsApprox)).accept(any())
        verify(progress, atLeast(pagesMin)).onProgressUpdate(
            gt(groupsApprox / pagesMin),
            gt(groupsApprox)
        )
        verifyNoMoreInteractions(visitor, progress)
    }

    @Test
    fun `invalid or empty track pages preserve the cache contract`() {
        val firstPage = """
            <table><caption>Browsing Modules - 2 results - showing page 1 of 2.</caption>
            <tr><td><a href="?file=pub/modules/first.mod">first</a></td>
            <td></td><td></td><td></td><td>123</td></tr></table>
        """.trimIndent()
        val unavailable = "<html>Unavailable</html>"
        val captionOnly =
            "<table><caption>Browsing Modules - 2 results - showing page 2 of 2.</caption></table>"
        val empty =
            "<table><caption>Browsing Modules - 0 results - showing page 1 of 1.</caption></table>"
        val emptyContinuation = empty.replace("page 1 of 1", "page 2 of 2")
        val invalidBounds = firstPage.replace("page 1 of 2", "page 2 of 1")
        val continuation = firstPage.replace("page 1 of 2", "page 2 of 2")
        val overflow = listOf(
            continuation.replace("2 results", "2147483648 results"),
            continuation.replace("page 2 of", "page 2147483648 of"),
            continuation.replace("of 2.", "of 2147483648.")
        )
        val malformedTrack = firstPage.replace("page 1 of 2", "page 2 of 2").replace(
            "</table>",
            "<tr><td><a href=\"?file=pub/modules/second.mod\">second</a></td>" +
                "<td></td><td></td><td></td><td>invalid</td></tr></table>"
        )
        var pages = emptyList<String>()
        val http = mock<MultisourceHttpProvider> {
            on { getInputStream(any<Array<Uri>>()) } doAnswer {
                val page =
                    requireNotNull(it.getArgument<Array<Uri>>(0).last().getQueryParameter("pg"))
                pages[page.toInt() - 1].byteInputStream()
            }
        }
        val category = Database.Tables.Authors.NAME
        val db = Database(ApplicationProvider.getApplicationContext())
        try {
            val remote = RemoteCatalog(http)
            val lookup = CachingCatalog(remote, db).getAuthors()
            val lifetime = db.getGroupTracksLifetime(category, 42, fromDays(14))
            for (invalid in listOf(
                listOf(
                    firstPage.replace(
                        "2 results - showing page 1 of 2",
                        "0 results - showing page 1 of 1"
                    )
                ),
                listOf(unavailable),
                listOf(firstPage, unavailable),
                listOf(firstPage, captionOnly),
                listOf(firstPage, emptyContinuation),
                listOf(firstPage, invalidBounds),
                listOf(firstPage, malformedTrack),
                listOf(
                    firstPage,
                    malformedTrack.replace("pub/modules/second.mod", "unavailable")
                        .replace("invalid", "123")
                ),
                listOf(
                    firstPage,
                    malformedTrack.replace("second.mod", "").replace("invalid", "123")
                ),
                listOf(
                    firstPage.replace("page 1 of 2", "page 1 of 3"),
                    firstPage.replace("page 1 of 2", "page 2 of 2")
                )
            ) + overflow.map { listOf(firstPage, it) }) {
                pages = invalid
                assertThrows(IOException::class.java) { lookup.findTrack(42, "second.mod") }
                assertNull(db.findTrack(category, 42, "first.mod"))
                assertTrue(lifetime.isExpired)
            }
            pages = listOf(empty)
            assertNull(lookup.findTrack(42, "second.mod"))
            org.junit.Assert.assertFalse(lifetime.isExpired)

            val cached = Track("/pub/modules/cached.mod", 456)
            db.addTrack(cached)
            db.addGroupTrack(category, 43, cached)
            pages = listOf(firstPage, overflow.last())
            val listed = mutableListOf<Track>()
            lookup.queryTracks(43, { listed.add(it) }, StubProgressCallback.instance())
            assertEquals(listOf(cached), listed)
            assertTrue(db.getGroupTracksLifetime(category, 43, fromDays(14)).isExpired)

            val encoded = Track("/pub/modules/space%20%26%20plus%2B.mod", 123)
            pages = listOf(
                firstPage.replace(
                    "2 results - showing page 1 of 2",
                    "1 result - showing page 1 of 1"
                ).replace(
                    "?file=pub/modules/first.mod",
                    "?md=aut&amp;file=${encoded.path.removePrefix("/")}&amp;pg=1"
                )
            )
            assertEquals(encoded, remote.getAuthors().findTrack(44, "space & plus+.mod"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `test getTrackUris`() = with(RemoteCatalog.getTrackUris("/pub/modules/track.gz")) {
        assertEquals(2L, size.toLong())
        assertEquals(
            "${BuildConfig.CDN_ROOT}/download/modland/pub/modules/track.gz",
            get(0).toString()
        )
        assertEquals(
            "https://ftp.amigascne.org/mirrors/ftp.modland.com/pub/modules/track.gz",
            get(1).toString()
        )
    }
}

private fun Group.matches(id: Int, name: String, tracksMin: Int) =
    this.id == id && this.name == name && this.tracks >= tracksMin
