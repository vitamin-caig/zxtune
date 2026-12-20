package app.zxtune.playback

import app.zxtune.TimeStamp
import app.zxtune.playback.service.Playback

/**
 * Published playback state. [playbackId] changes on every item activation, including reselect.
 */
data class PlaybackSnapshot(
    val playbackId: Playback.Id = Playback.Id(0),
    val item: Item? = null,
    val state: PlaybackControl.State = PlaybackControl.State.STOPPED,
    val position: TimeStamp = TimeStamp.EMPTY,
    val timeline: TimelineId = TimelineId(0),
    val advances: Boolean = state == PlaybackControl.State.PLAYING,
)
