/**
 *
 * @file
 *
 * @brief Playback service interface
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

import android.content.Context
import android.net.Uri
import app.zxtune.Releaseable
import app.zxtune.core.PropertiesContainer
import app.zxtune.playback.service.PlaybackServiceLocal
import app.zxtune.preferences.DataStore

interface PlaybackService : Releaseable {
    val playbackControl: PlaybackControl
    val seekControl: SeekControl
    val visualizer: Visualizer

    /**
     * Currently playing item, or `null` if no source has been activated yet.
     */
    val nowPlaying: Item?
    val playbackProperties: PropertiesContainer?

    fun subscribe(cb: Callback): Releaseable

    fun restoreSession()

    fun setNowPlaying(uri: Uri)

    companion object {
        fun create(context: Context, prefs: DataStore): PlaybackService =
            PlaybackServiceLocal(context, prefs)
    }
}
