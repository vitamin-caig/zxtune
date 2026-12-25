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
import android.os.Bundle
import app.zxtune.Releaseable
import app.zxtune.playback.service.Playback
import app.zxtune.playback.service.ServiceLocal
import app.zxtune.playback.service.SessionStorage
import app.zxtune.preferences.DataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface PlaybackService : Releaseable {
    data class Modes(
        val track: PlaybackControl.TrackMode,
        val sequence: PlaybackControl.SequenceMode
    )

    val playbackControl: PlaybackControl
    val seekControl: SeekControl
    val visualizer: Visualizer

    /**
     * Ordered committed playback state. A later emission always supersedes an earlier one.
     */
    val snapshots: StateFlow<PlaybackSnapshot>

    /** Current modes, starting with defaults until saved values or commands are applied. */
    val modes: Flow<Modes>

    /**
     * Errors reported by the current owner. Each error is delivered to at most one collector.
     */
    val errors: Flow<String>

    /**
     * Currently playing item, or `null` if no source has been activated yet.
     */
    val nowPlaying: Item?

    /**
     * Reads renderer parameters for [playbackId]. Returns `null` for a stale playbackId or
     * unavailable renderer; a successful result carries the playbackId for
     * [setCurrentParameters].
     */
    suspend fun getCurrentParameters(playbackId: Playback.Id, query: Bundle): Bundle?

    /**
     * Writes parameters previously read by [getCurrentParameters]. The playbackId must still
     * match the current renderer. Track Loop is set through [playbackControl], not this call.
     */
    suspend fun setCurrentParameters(playbackId: Playback.Id, values: Bundle): Boolean

    fun restoreSession()

    fun setNowPlaying(uri: Uri)
    fun setNowPlaying(uri: Uri, search: SearchSelection)

    fun toggleTrackLoop()

    fun toggleShuffle()

    companion object {
        fun create(context: Context, prefs: DataStore): PlaybackService = ServiceLocal(
            context,
            SessionStorage(prefs, Dispatchers.IO)
        )
    }
}
