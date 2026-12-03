/**
 * @file
 * @brief Playback item view
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.PropertiesAccessor

/**
 * Metadata snapshot that lets callers identify and display a track without holding an Engine Module.
 */
data class Track(
    val dataId: Identifier,
    val title: String,
    val author: String,
    val duration: TimeStamp,
)

interface Item {
    /**
     * @return Unique item identifier - may be equal to dataId in case of plain file playback
     */
    val id: Uri

    val track: Track

    /**
     * @return Effective properties borrowed from the backing item; empty for stubs
     */
    val properties: PropertiesAccessor
}
