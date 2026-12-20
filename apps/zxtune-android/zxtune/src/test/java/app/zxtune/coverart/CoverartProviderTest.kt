package app.zxtune.coverart

import android.net.Uri
import android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI
import app.zxtune.MainApplication
import app.zxtune.R
import app.zxtune.core.Identifier
import app.zxtune.fs.VfsObject
import app.zxtune.utils.getParcelableCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CoverartProviderTest {
    @Test
    fun `archive album art lookup uses the resolved URI without losing the subpath`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        MainApplication.initialize(app)
        val picture = app.resources.openRawResource(R.drawable.ic_launcher).use { it.readBytes() }
        val alias = Uri.parse("file:///alias.zip")
        val canonical = Uri.parse("file:///canonical.zip")
        val file = mock<VfsObject> { on { uri } doReturn canonical }
        val covers = CoverartService.get()
        withContext(Dispatchers.IO) {
            val image = Identifier(canonical, "album/front.png")
            covers.addPicture(image, picture)
            val expected = Query.uriFor(Query.Case.IMAGE, image.toString())

            val provider = Provider { if (it == alias) file else null }
            val media = provider.call(
                Provider.METHOD_GET_MEDIA_URIS,
                Identifier(alias, "album/track.pt3").toString(),
                null
            )
            assertEquals(expected, media?.getParcelableCompat<Uri>(METADATA_KEY_ALBUM_ART_URI))
        }
    }
}
