package app.zxtune.device.media

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.text.TextUtils
import android.widget.Toast
import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.Util
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.coverart.BitmapLoader
import app.zxtune.coverart.CoverartProviderClient
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsExtensions
import app.zxtune.fs.shareUrl
import app.zxtune.playback.Item
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.PlaybackSnapshot
import app.zxtune.playback.service.Playback
import app.zxtune.utils.getParcelableCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ! Events gate from local service to mediasession
internal class StatusPublisher private constructor(
    private val ctx: Context,
    private val session: MediaSessionCompat
) : Releaseable {
    private val builder = PlaybackStateCompat.Builder()
    private val scope = MainScope()
    private val coverartClient = CoverartProviderClient(ctx)
    private var enrichment: Job? = null
    private var latest: PlaybackSnapshot? = null
    private var lastItem: Item? = null
    private var lastPlaybackId = Playback.Id(-1)
    private val bitmapLoader by lazy {
        BitmapLoader("lockscreen", ctx, maxSize = 5, maxImageSize = 320)
    }

    init {
        builder.setActions(
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT
        )
    }

    private fun start(svc: PlaybackService) {
        scope.launch {
            svc.modes.collect { modes ->
                session.setShuffleMode(modes.sequence.toShuffleMode())
                session.setRepeatMode(modes.track.toRepeatMode())
            }
        }
        scope.launch {
            svc.snapshots.collect(::publish)
        }
        scope.launch {
            svc.errors.collect { error ->
                Toast.makeText(ctx, error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun publish(snapshot: PlaybackSnapshot) {
        val previous = latest
        if (previous == null || previous.playbackId != snapshot.playbackId ||
            previous.timeline != snapshot.timeline || previous.state != snapshot.state ||
            previous.advances != snapshot.advances || previous.position != snapshot.position
        ) {
            builder.setState(
                snapshot.state.toState(),
                snapshot.position.toMilliseconds(),
                if (snapshot.advances) 1f else 0f,
            )
            builder.setExtras(Bundle().apply {
                putLong(PlaybackParameters.KEY_PLAYBACK_ID, snapshot.playbackId.value.toLong())
                putInt(PlaybackParameters.KEY_TIMELINE, snapshot.timeline.value)
                putBoolean(PlaybackParameters.KEY_ADVANCES, snapshot.advances)
            })
            session.setPlaybackState(builder.build())
            session.isActive = snapshot.state !== PlaybackControl.State.STOPPED
        }
        val item = snapshot.item
        if (item !== lastItem || snapshot.playbackId != lastPlaybackId) {
            lastItem = item
            lastPlaybackId = snapshot.playbackId
            item?.let { publishMetadata(snapshot.playbackId, it) }
        }
        latest = snapshot
    }

    private fun publishMetadata(playbackId: Playback.Id, item: Item) = try {
        enrichment?.cancel()
        val track = item.track
        val properties = item.properties
        val dataId = track.dataId
        val builder = MediaMetadataCompat.Builder().apply {
            val title = Util.formatTrackTitle(track.title, dataId)
            putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
            putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            val author = track.author
            if (author.isNotEmpty()) {
                putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, author)
                putString(MediaMetadataCompat.METADATA_KEY_ARTIST, author)
            } else {
                // Do not localize
                putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Unknown artist")
            }
            putNonEmptyString(ModuleAttributes.TITLE, track.title)
            putNonEmptyString(ModuleAttributes.AUTHOR, author)
            for (name in STRING_PROPERTIES) {
                putNonEmptyString(name, properties.getProperty(name, ""))
            }
            putLong(MediaMetadataCompat.METADATA_KEY_DURATION, track.duration.toMilliseconds())
            putLong(ModuleAttributes.SIZE, properties.getProperty(ModuleAttributes.SIZE, 0L))
            putString(MediaMetadataCompat.METADATA_KEY_MEDIA_URI, dataId.toString())
            putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, item.id.toString())
            putLong(PlaybackParameters.KEY_PLAYBACK_ID, playbackId.value.toLong())
        }
        val base = builder.build()
        session.setMetadata(base)
        enrichment = scope.launch {
            val enriched = MediaMetadataCompat.Builder(base)
            val image = withContext(Dispatchers.IO) { fillObjectUrls(dataId, enriched) }
            if (!isCurrent(playbackId)) return@launch
            session.setMetadata(enriched.build())
            if (image != null && Build.VERSION.SDK_INT <= 29) {
                val bitmap = withContext(Dispatchers.IO) {
                    bitmapLoader.getCached(image)?.bitmap ?: bitmapLoader.load(image).bitmap
                } ?: return@launch
                if (!isCurrent(playbackId)) return@launch
                enriched.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bitmap)
                session.setMetadata(enriched.build())
            }
        }
    } catch (e: Exception) {
        LOG.w(e) { "publishMetadata()" }
    }

    private fun isCurrent(playbackId: Playback.Id) = latest?.playbackId == playbackId

    private fun fillObjectUrls(dataId: Identifier, builder: MediaMetadataCompat.Builder): Uri? =
        with(builder) {
            try {
                val obj = Vfs.resolve(dataId.dataLocation)
                putNonEmptyString(VfsExtensions.SHARE_URL, obj.shareUrl)
                coverartClient.getMediaUris(dataId)?.let { uris ->
                    var preferableResult: Uri? = null
                    for (key in arrayOf(
                        MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI,
                        MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI,
                        MediaMetadataCompat.METADATA_KEY_ART_URI
                    )) {
                        uris.getParcelableCompat<Uri>(key)?.let {
                            preferableResult = it
                            putString(key, it.toString())
                        }
                    }
                    return preferableResult
                }
            } catch (e: Exception) {
                LOG.w(e) { "Failed to get object urls" }
            }
            return null
        }

    override fun release() = scope.cancel()

    companion object {
        private val LOG = Logger(StatusPublisher::class.java.name)

        fun subscribe(
            ctx: Context,
            svc: PlaybackService,
            session: MediaSessionCompat
        ): Releaseable = StatusPublisher(ctx, session).also { it.start(svc) }
    }
}

private val STRING_PROPERTIES = arrayOf(
    ModuleAttributes.COMMENT,
    ModuleAttributes.PROGRAM,
    ModuleAttributes.STRINGS,
    ModuleAttributes.CHANNELS_NAMES,
)

private fun MediaMetadataCompat.Builder.putNonEmptyString(key: String, value: String?) = apply {
    if (!TextUtils.isEmpty(value)) {
        putString(key, value)
    }
}
