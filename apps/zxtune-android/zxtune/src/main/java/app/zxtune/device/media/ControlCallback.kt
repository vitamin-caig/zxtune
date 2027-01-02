package app.zxtune.device.media

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ResultReceiver
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat.RepeatMode
import android.support.v4.media.session.PlaybackStateCompat.ShuffleMode
import app.zxtune.Logger
import app.zxtune.MainService
import app.zxtune.Releaseable
import app.zxtune.ScanService
import app.zxtune.TimeStamp.Companion.fromMilliseconds
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.service.Playback
import app.zxtune.utils.getParcelableArrayCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class ControlCallback(private val ctx: Context, private val svc: PlaybackService,) :
    MediaSessionCompat.Callback(),
    Releaseable {
    private val scope = MainScope()
    private val ctrl
        get() = svc.playbackControl
    private val seek
        get() = svc.seekControl

    override fun onPlay() = ctrl.play()

    override fun onPause() = onStop()

    override fun onStop() = ctrl.stop()

    override fun onSkipToPrevious() = ctrl.prev()

    override fun onSkipToNext() = ctrl.next()

    override fun onSeekTo(ms: Long) {
        try {
            seek.position = fromMilliseconds(ms)
        } catch (e: Exception) {
            LOG.w(e) { "Failed to seek" }
        }
    }

    override fun onCustomAction(action: String, extra: Bundle?) = when (action) {
        MainService.CUSTOM_ACTION_ADD_CURRENT -> addCurrent()

        MainService.CUSTOM_ACTION_TOGGLE_SHUFFLE -> svc.toggleShuffle()

        MainService.CUSTOM_ACTION_TOGGLE_TRACK_LOOP -> svc.toggleTrackLoop()

        MainService.CUSTOM_ACTION_ADD -> extra?.getParcelableArrayCompat<Uri>("uris")?.let {
            ScanService.add(ctx, Array(it.size) { idx -> it[idx] as Uri })
        } ?: Unit

        else -> Unit
    }

    override fun onCommand(command: String?, extras: Bundle?, cb: ResultReceiver?) {
        when (command) {
            MainService.COMMAND_SET_CURRENT_PARAMETERS -> {
                val receiver = cb
                val data = extras
                val playbackId = data?.getLong(PlaybackParameters.KEY_PLAYBACK_ID)
                    ?.let(Playback.Id::decode)
                if (receiver == null || data == null || playbackId == null) {
                    receiver?.send(-1, null)
                } else {
                    scope.launch {
                        val applied = svc.setCurrentParameters(playbackId, data)
                        receiver.send(if (applied) 0 else -1, data.takeIf { applied })
                    }
                }
            }

            MainService.COMMAND_GET_CURRENT_PARAMETERS -> {
                val receiver = cb
                val query = extras
                val playbackId = query?.getLong(PlaybackParameters.KEY_PLAYBACK_ID)
                    ?.let(Playback.Id::decode)
                if (receiver == null || query == null || playbackId == null) {
                    receiver?.send(-1, null)
                } else {
                    scope.launch {
                        val result = svc.getCurrentParameters(playbackId, query)
                        receiver.send(if (result != null) 0 else -1, result)
                    }
                }
            }

            else -> Unit
        }
    }

    private fun addCurrent() = svc.nowPlaying?.let { ScanService.add(ctx, it) } ?: Unit

    override fun onSetShuffleMode(@ShuffleMode mode: Int) = fromShuffleMode(mode)?.let {
        ctrl.sequenceMode = it
    } ?: Unit

    override fun onSetRepeatMode(@RepeatMode mode: Int) = fromRepeatMode(mode)?.let {
        ctrl.trackMode = it
    } ?: Unit

    override fun onPlayFromUri(uri: Uri, extras: Bundle?) {
        val search = searchSelectionFrom(extras)
        if (search == null) svc.setNowPlaying(uri) else svc.setNowPlaying(uri, search)
    }

    override fun release() = scope.cancel()

    companion object {
        private val LOG = Logger(ControlCallback::class.java.name)
    }
}
