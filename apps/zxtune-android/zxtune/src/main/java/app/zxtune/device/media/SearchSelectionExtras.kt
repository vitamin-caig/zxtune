package app.zxtune.device.media

import android.net.Uri
import android.os.Bundle
import app.zxtune.playback.SearchSelection

private const val DIRECTORY = "app.zxtune.search.v1.directory"
private const val QUERY = "app.zxtune.search.v1.query"
private const val SESSION = "app.zxtune.search.v1.session"
private const val OFFSET = "app.zxtune.search.v1.offset"

internal fun SearchSelection.extras() = Bundle().apply {
    putString(DIRECTORY, directory.toString())
    putString(QUERY, query)
    putString(SESSION, session)
    putInt(OFFSET, offset)
}

internal fun searchSelectionFrom(extras: Bundle?): SearchSelection? {
    val directory = extras?.getString(DIRECTORY) ?: return null
    val query = extras.getString(QUERY) ?: return null
    val session = extras.getString(SESSION)?.takeIf(String::isNotEmpty) ?: return null
    val offset = extras.getInt(OFFSET, -1).takeIf { it >= 0 } ?: return null
    return SearchSelection(Uri.parse(directory), query, session, offset)
}
