package app.zxtune.playback

import android.net.Uri

data class SearchSelection(
    val directory: Uri,
    val query: String,
    val session: String,
    val offset: Int
)
