package app.zxtune.playback.service

import app.zxtune.TimeStamp
import app.zxtune.playback.Item
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.service.SourceToken.timeline

internal data class SourceSnapshot(
    val token: PcmSource.Token,
    val item: Item? = null,
    val state: PlaybackControl.State = PlaybackControl.State.STOPPED,
    val position: TimeStamp = TimeStamp.EMPTY,
    val timelineStart: TimeStamp = position,
    val advances: Boolean = state == PlaybackControl.State.PLAYING,
) {
    val timeline get() = token.timeline
}
