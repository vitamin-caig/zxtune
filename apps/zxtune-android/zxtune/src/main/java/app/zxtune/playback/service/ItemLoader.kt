package app.zxtune.playback.service

import android.net.Uri
import androidx.core.os.OperationCanceledException as CompatCancellationException
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.Scanner
import app.zxtune.playback.FileItem
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.Track
import app.zxtune.playback.createPlayer
import app.zxtune.sound.Frequency
import app.zxtune.utils.isBlockingCancellation
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

internal open class FileRef(override val dataId: Identifier, val direct: Boolean = false) :
    ItemRef {
    override val id get() = dataId.fullLocation
}

internal class PlaylistRef(override val id: Uri, val track: Track) : ItemRef {
    override val dataId get() = track.dataId
}

// Opening runs on the session's serialized load worker.
internal object ItemLoader {
    suspend fun open(ref: ItemRef): Result<PlayableItem?> = when (ref) {
        is FileRef -> openFile(ref.dataId, ref.direct)
        is PlaylistRef -> openPlaylist(ref.id, ref.track)
        else -> error("Unknown item reference: ${ref.id}")
    }

    suspend fun openFile(id: Identifier, direct: Boolean): Result<PlayableItem?> {
        val context = currentCoroutineContext()
        var item: FileItem? = null
        try {
            return load(context, fromPlaylist = false) {
                if (id.subPath.isNotEmpty()) {
                    item = FileItem(id, Scanner.loadExact(id))
                } else {
                    var count = 0
                    Scanner.analyzePhysicalFile(id, object : Scanner.Callback {
                        override fun onModule(id: Identifier, module: Module) {
                            if (++count == 1 && context.isActive) {
                                item = FileItem(id, module)
                            } else {
                                module.release()
                            }
                        }

                        override fun onError(id: Identifier, e: Exception) = throw e
                    })
                    if (!direct && count > 1) return Result.success(null)
                }
                context.ensureActive()
                item.also { item = null }
            }
        } finally {
            item?.release()
        }
    }

    suspend fun openPlaylist(uri: Uri, track: Track): Result<PlayableItem> {
        val context = currentCoroutineContext()
        context.ensureActive()
        val loaded = load(context, fromPlaylist = true) { Scanner.loadExact(track.dataId) }
        return loaded.map { module ->
            try {
                context.ensureActive()
                PlaylistItem(uri, track, module)
            } catch (e: Throwable) {
                module.release()
                throw e
            }
        }
    }

    private inline fun <T> load(
        context: CoroutineContext,
        fromPlaylist: Boolean,
        read: () -> T,
    ): Result<T> = try {
        Result.success(read())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        context.ensureActive()
        if (e.isBlockingCancellation() || (fromPlaylist && e is CompatCancellationException)) {
            val source = if (fromPlaylist) "Playlist" else "File"
            throw CancellationException("$source load cancelled", e)
        }
        Result.failure(e)
    }

    private class PlaylistItem(
        override val id: Uri,
        override val track: Track,
        private val module: Module,
    ) : PlayableItem {
        override val properties get() = module
        override fun createPlayer(samplerate: Frequency) = module.createPlayer(samplerate)
        override fun getPatternPresentation(pattern: Int) = module.getPatternPresentation(pattern)
        override fun release() = module.release()
    }
}
