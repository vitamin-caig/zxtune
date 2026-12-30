package app.zxtune.fs.provider

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val AUTHORITY = "content://app.zxtune.vfs"
private const val ENCODED_PATH = "scheme%3A%2Fpath%3Fwith%2Fquery%23track"

@RunWith(RobolectricTestRunner::class)
class QueryTest {
    private val target = Uri.parse("scheme:/path?with/query#track")

    @Test
    fun `resolve and listing keep the nested URI`() {
        val mime = "vnd.android.cursor.dir/vnd.app.zxtune.vfs.item"
        checkRequest("resolve/$ENCODED_PATH", Query.Type.RESOLVE, mime).also {
            assertEquals(it.providerUri, Query.forResolve(target).providerUri)
            assertThrows(IllegalArgumentException::class.java) { it.searchQuery }
            assertThrows(IllegalArgumentException::class.java) { it.fileSize }
        }
        checkRequest("listing/$ENCODED_PATH", Query.Type.LISTING, mime).also {
            assertEquals(it.providerUri, Query.forListing(target).providerUri)
        }
    }

    @Test
    fun `search reads its term without changing the request URI`() {
        val suffix = "search/$ENCODED_PATH?query=to%20search"
        val mime = "vnd.android.cursor.dir/vnd.app.zxtune.vfs.item"
        checkRequest(suffix, Query.Type.SEARCH, mime).also {
            assertEquals("to search", it.searchQuery)
            assertEquals(it.providerUri, Query.forSearch(target, "to search").providerUri)
        }
        val request = Query.parse(Uri.parse("$AUTHORITY/$suffix&opaque=%2f"))
        assertEquals("$AUTHORITY/$suffix&opaque=%2f", request.providerUri.toString())
        assertEquals("to search", request.searchQuery)
    }

    @Test
    fun `file size and notification MIME remain available from the URI`() {
        checkRequest(
            "file/$ENCODED_PATH?size=12345",
            Query.Type.FILE,
            "vnd.android.cursor.item/vnd.app.zxtune.vfs.item"
        ).also {
            assertEquals(12345L, it.fileSize)
            assertEquals(it.providerUri, Query.fileUriFor(target, 12345))
        }
        checkRequest(
            "notification/$ENCODED_PATH",
            Query.Type.NOTIFICATION,
            "vnd.android.cursor.item/vnd.app.zxtune.vfs.notification"
        ).also {
            assertEquals(it.providerUri, Query.notificationUriFor(target))
        }
    }

    @Test
    fun `root paths and MIME work without resource parameters`() {
        for (type in Query.Type.entries) {
            val request = Query.parse(Uri.parse("$AUTHORITY/${type.path}"))
            assertEquals(type, request.type)
            assertEquals(Uri.EMPTY, request.path)
        }
        val search = Query.parse(Uri.parse("$AUTHORITY/search/$ENCODED_PATH"))
        assertThrows(IllegalArgumentException::class.java) { search.searchQuery }
        val file = Query.parse(Uri.parse("$AUTHORITY/file/$ENCODED_PATH?size=bad"))
        assertThrows(IllegalArgumentException::class.java) { file.fileSize }
        val unknown = Query.parse(Uri.parse("$AUTHORITY/unknown"))
        assertNull(unknown.type)
        assertThrows(IllegalArgumentException::class.java) { unknown.path }
    }

    private fun checkRequest(suffix: String, type: Query.Type, mime: String): Query {
        val uri = Uri.parse("$AUTHORITY/$suffix")
        return Query.parse(uri).also {
            assertSame(uri, it.providerUri)
            assertEquals(type, it.type)
            assertEquals(mime, it.type?.mime)
            assertEquals(target, it.path)
        }
    }
}
