package app.zxtune.playlist

import android.database.MatrixCursor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ItemTest {
    @Test
    fun nullMetadataIsNormalized() {
        val columns = Database.Tables.Playlist.Fields.values().map { it.name }.toTypedArray()
        val cursor = MatrixCursor(columns).apply {
            addRow(arrayOf<Any?>(1L, 0, "scheme://host/path", null, null, 0L, null))
        }
        cursor.moveToFirst()

        val track = Item(cursor).track

        assertEquals("", track.title)
        assertEquals("", track.author)
    }
}
