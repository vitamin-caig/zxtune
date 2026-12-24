package app.zxtune.device.media

import android.content.Context
import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener
import androidx.annotation.VisibleForTesting
import androidx.core.content.getSystemService
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val LOG = Logger(AudioFocusConnection::class.java.name)

class AudioFocusConnection @VisibleForTesting constructor(
    private val manager: AudioManager,
    svc: PlaybackService,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : Releaseable {

    private val ctrl = svc.playbackControl
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val stateJob = scope.launch {
        svc.snapshots.map { it.state }.distinctUntilChanged().collect { state ->
            when (state) {
                PlaybackControl.State.PLAYING -> onPlaying()
                PlaybackControl.State.STOPPED -> onStopped()
                else -> Unit
            }
        }
    }
    private val focusListener = OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                LOG.d { "Focus lost" }
                onFocusLost()
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                LOG.d { "Focus restored" }
                onFocusRestore()
            }
        }
    }

    private val focusRequest = AudioFocusRequestCompat.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_MEDIA).build()
        )
        .setOnAudioFocusChangeListener(focusListener)
        .build()
    private var focusConnection: Releaseable? = null
    private var lostFocus = false

    override fun release() {
        stateJob.cancel()
        releaseFocus()
    }

    private fun gainFocus() = if (AudioManager.AUDIOFOCUS_REQUEST_FAILED !=
        AudioManagerCompat.requestAudioFocus(manager, focusRequest)) {
        focusConnection =
            Releaseable { AudioManagerCompat.abandonAudioFocusRequest(manager, focusRequest) }
        lostFocus = false
        true
    } else {
        false
    }

    private fun releaseFocus() {
        focusConnection?.release()
        focusConnection = null
    }

    private fun onPlaying() {
        if (lostFocus) {
            releaseFocus()
        }
        if (focusConnection == null && !gainFocus()) {
            LOG.d { "Failed to gain focus" }
            ctrl.stop()
        }
    }

    private fun onStopped() {
        if (!lostFocus) {
            releaseFocus()
        }
    }

    private fun onFocusLost() {
        lostFocus = true
        ctrl.stop()
    }

    private fun onFocusRestore() {
        lostFocus = false
        ctrl.play()
    }

    companion object {
        fun create(ctx: Context, svc: PlaybackService): Releaseable =
            AudioFocusConnection(requireNotNull(ctx.getSystemService()), svc)
    }
}
