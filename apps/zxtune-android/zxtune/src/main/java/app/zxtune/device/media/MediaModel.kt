package app.zxtune.device.media

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.zxtune.Logger
import app.zxtune.MainService
import app.zxtune.R
import app.zxtune.TimeStamp
import app.zxtune.analytics.Analytics
import app.zxtune.coverart.BitmapLoader
import app.zxtune.coverart.BitmapSource
import app.zxtune.coverart.ResourceSource
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.TimelineId
import app.zxtune.playback.Visualizer
import app.zxtune.playback.service.Playback
import app.zxtune.rpc.ParcelableBinder
import app.zxtune.rpc.VisualizerProxy
import app.zxtune.utils.getParcelableCompat
import app.zxtune.utils.ifNotNulls
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform

class MediaModel(app: Application) : AndroidViewModel(app) {

    private val imageLoader = BitmapLoader("coverart", app, maxSize = 2)
    private val stubCoverart = ResourceSource(R.drawable.background_faded)

    private val browser = callbackFlow {
        lateinit var browser: MediaBrowserCompat
        browser = MediaBrowserCompat(
            app,
            ComponentName(app, MainService::class.java),
            object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    LOG.d { "Connected!" }
                    trySendBlocking(browser)
                }

                override fun onConnectionSuspended() {
                    LOG.d { "Disconnected!" }
                    trySendBlocking(null)
                }

                override fun onConnectionFailed() {
                    LOG.d { "Connection failed" }
                    trySendBlocking(null)
                }
            },
            null
        )
        LOG.d { "Connecting to service" }
        browser.connect()
        awaitClose {
            browser.disconnect()
        }
        LOG.d { "Finished connection" }
    }

    private val controllerState = observeControllers(browser.map {
        it?.run {
            LOG.d { "Create controller" }
            MediaControllerCompat(app, sessionToken)
        }
    }).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), ControllerState())

    val controller = controllerState.map { it.controller }.distinctUntilChanged()
    internal val shuffleMode = controllerState.map { it.controller to it.shuffleMode }
        .distinctUntilChanged()
    internal val repeatMode = controllerState.map { it.controller to it.repeatMode }
        .distinctUntilChanged()
    val playbackState = controllerState.map { it.state }.distinctUntilChanged()
    val metadata = controllerState.map { it.metadata }.distinctUntilChanged()
    val visualizer = controller.map {
        it?.extras?.let { extras ->
            extractBinder(extras, Visualizer::class.java.name)?.let { binder ->
                VisualizerProxy.getClient(binder)
            }
        }
    }

    internal val seekPosition = seekPositions(controllerState)

    private data class ArtData(val uri: Uri, val type: String, val source: Uri)

    val coverArt = metadata.map { meta ->
        var type: String? = null
        val uriStr = meta?.getString(MediaMetadataCompat.METADATA_KEY_ART_URI)?.also {
            type = "coverart"
        } ?: meta?.getString(
            MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI
        )?.also {
            type = "albumart"
        }
        ifNotNulls(uriStr, type, meta?.description?.mediaUri) { uri, typ, src ->
            ArtData(Uri.parse(uri), typ, src)
        }
    }.distinctUntilChangedBy { it?.run { uri } }.transform {
        it?.run {
            val ref = imageLoader.getCached(uri) ?: run {
                emit(stubCoverart)
                imageLoader.load(uri)
            }
            var type = this.type
            val src = ref.bitmap?.let { bitmap ->
                BitmapSource(bitmap)
            } ?: stubCoverart.also {
                type += "_failed"
            }
            emit(src)
            Analytics.sendEvent("ui/image", "type" to type, "uri" to source)
        } ?: emit(stubCoverart)
    }.shareIn(viewModelScope, modelSharing, replay = 1)

    companion object {
        private val LOG = Logger(MediaModel::class.java.name)
        private val modelSharing = SharingStarted.WhileSubscribed(5000)

        @JvmStatic
        fun of(owner: FragmentActivity) = ViewModelProvider(owner)[MediaModel::class.java]

        private fun extractBinder(extras: Bundle, key: String) = if (Build.VERSION.SDK_INT >= 18) {
            extras.getBinder(key)
        } else {
            // required for proper deserialization
            extras.classLoader = ParcelableBinder::class.java.classLoader
            ParcelableBinder.deserialize(extras.getParcelableCompat<ParcelableBinder>(key))
        }
    }
}

internal data class ControllerState(
    val controller: MediaControllerCompat? = null,
    val state: PlaybackStateCompat? = null,
    val metadata: MediaMetadataCompat? = null,
    val shuffleMode: Int = PlaybackStateCompat.SHUFFLE_MODE_INVALID,
    val repeatMode: Int = PlaybackStateCompat.REPEAT_MODE_INVALID,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeControllers(controllers: Flow<MediaControllerCompat?>) =
    controllers.flatMapLatest { controller ->
        if (controller == null) flowOf(ControllerState()) else controller.observe()
    }.buffer(Channel.RENDEZVOUS)

private fun MediaControllerCompat.observe() = callbackFlow {
    var current = ControllerState(this@observe)
    fun publish(next: ControllerState) {
        current = next
        trySend(next)
    }
    val callback = object : MediaControllerCompat.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) =
            publish(current.copy(state = state))

        override fun onMetadataChanged(metadata: MediaMetadataCompat?) =
            publish(current.copy(metadata = metadata))

        override fun onShuffleModeChanged(shuffleMode: Int) =
            publish(current.copy(shuffleMode = shuffleMode))

        override fun onRepeatModeChanged(repeatMode: Int) =
            publish(current.copy(repeatMode = repeatMode))

        override fun onSessionReady() =
            publish(ControllerState(this@observe, playbackState, metadata, shuffleMode, repeatMode))

        override fun onSessionDestroyed() {
            publish(ControllerState())
            close()
        }
    }
    registerCallback(callback)
    callback.onSessionReady()
    awaitClose { unregisterCallback(callback) }
}.buffer(Channel.CONFLATED)

internal data class SeekPosition(
    val controller: MediaControllerCompat,
    val playbackId: Playback.Id,
    val duration: TimeStamp,
    val position: TimeStamp,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun seekPositions(
    states: Flow<ControllerState>,
    now: () -> Long = SystemClock::elapsedRealtime,
): Flow<SeekPosition?> = states.map { it.positionSource() }.distinctUntilChanged().flatMapLatest {
    if (it == null) {
        flowOf(null)
    } else {
        flow<SeekPosition?> {
            emit(if (it.advances) it.at(now()) else it.anchor)
            if (it.advances) {
                while (true) {
                    delay(1000)
                    emit(it.at(now()))
                }
            }
        }
    }
}.buffer(Channel.RENDEZVOUS)

private fun ControllerState.positionSource(): PositionSource? {
    val ctrl = controller ?: return null
    val state = state ?: return null
    val metadata = metadata ?: return null
    val extras = state.extras ?: return null
    val id = Playback.Id.decode(extras.getLong(PlaybackParameters.KEY_PLAYBACK_ID)) ?: return null
    if (Playback.Id.decode(metadata.getLong(PlaybackParameters.KEY_PLAYBACK_ID)) != id) return null
    val timeline = extras.takeIf { it.containsKey(PlaybackParameters.KEY_TIMELINE) }
        ?.let { TimelineId(it.getInt(PlaybackParameters.KEY_TIMELINE)) }
    return PositionSource(
        SeekPosition(ctrl, id, metadata.getDuration(), fromMediaTime(state.position)),
        timeline,
        state.playbackSpeed,
        state.lastPositionUpdateTime,
        timeline != null && extras.getBoolean(PlaybackParameters.KEY_ADVANCES) &&
            state.state == PlaybackStateCompat.STATE_PLAYING,
    )
}

private data class PositionSource(
    val anchor: SeekPosition,
    val timeline: TimelineId?,
    val speed: Float,
    val updatedAt: Long,
    val advances: Boolean,
) {
    fun at(now: Long) = anchor.copy(
        position = fromMediaTime(
            anchor.position.toMediaTime() + ((now - updatedAt) * speed).toLong()
        )
    )
}

// TODO: extract to device.media.Utils
internal fun fromMediaTime(ts: Long) = TimeStamp.fromMilliseconds(ts)
internal fun TimeStamp.toMediaTime() = toMilliseconds()

internal fun MediaMetadataCompat.getDuration() =
    fromMediaTime(getLong(MediaMetadataCompat.METADATA_KEY_DURATION))
