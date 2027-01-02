package app.zxtune.fs.provider

import android.net.Uri
import android.os.Binder
import android.os.Bundle
import app.zxtune.fs.provider.SearchSessionPort.Companion.lease
import app.zxtune.rpc.ParcelableBinder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchSessionPortTest {
    @Test
    fun `completed search pages remain readable by each attachment`() = runTest {
        val hit = Schema.Content.File(
            Uri.parse("schema:/dir/hit"),
            "hit",
            "",
            null,
            "",
            Schema.Content.File.Type.UNKNOWN
        )
        val sessions = SearchSessions(this) { _, append -> append(hit) }
        SearchSessionPort(sessions).use { port ->
            fun attach(client: String) =
                checkNotNull(port.call(SearchSessionPort.ATTACH, Bundle().apply {
                    putString(SearchSessionPort.CLIENT, client)
                    putString(SearchSessionPort.ATTACHMENT, client)
                    putString(SearchSessionPort.DIRECTORY, "schema:/dir")
                    putString(SearchSessionPort.QUERY, "query")
                    putParcelable(SearchSessionPort.OWNER, ParcelableBinder.serialize(Binder()))
                }))

            val browser = attach("browser")
            runCurrent()
            val playback = attach("playback")
            assertEquals(browser.lease().sessionId, playback.lease().sessionId)

            fun page(args: Bundle) = args.lease().let {
                val uri = Query.searchSessionUri(it.sessionId).buildUpon()
                    .appendQueryParameter(SearchSessionPort.CLIENT, it.client)
                    .appendQueryParameter(SearchSessionPort.ATTACHMENT, it.attachmentId)
                    .appendQueryParameter(SearchSessionPort.OFFSET, "0")
                    .build()
                port.read(uri)
            }

            checkNotNull(page(browser)).use {
                assertTrue(it.moveToFirst())
                assertEquals(hit, Schema.Object.parse(it))
            }
            port.call(SearchSessionPort.DETACH, browser)
            assertNull(page(browser))
            checkNotNull(page(playback)).use {
                assertFalse(it.extras.getBoolean(SearchSessionPort.RUNNING))
                assertTrue(it.moveToFirst())
                assertEquals(hit, Schema.Object.parse(it))
            }
        }
    }
}
