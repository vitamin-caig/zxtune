/**
 * @file
 * @brief Playback queue and item stream contracts
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.service

import android.content.Context
import android.net.Uri
import app.zxtune.R
import app.zxtune.Releaseable
import app.zxtune.core.Identifier
import app.zxtune.fs.provider.Schema.Content.Dir
import app.zxtune.fs.provider.Schema.Content.File
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.SearchSelection
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.playlist.PlaylistQuery
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/**
 * On-demand stream with one outstanding read. `null` marks a clean end; failure closes with a
 * cause. Release promptly abandons this traversal without closing the queue or waiting for I/O.
 */
internal interface ItemsChannel : Releaseable {
    suspend fun nextItem(): ChannelResult<ItemRef?>
}

internal interface PositionedRef : ItemRef {
    fun samePosition(other: ItemRef): Boolean
}

internal fun ItemRef.sameOccurrence(other: ItemRef): Boolean = when {
    this is PositionedRef -> samePosition(other)
    other is PositionedRef -> other.samePosition(this)
    else -> id == other.id
}

internal object QueueFactory {
    fun create(
        context: Context,
        uri: Uri,
        navigation: NavigationMode,
        loadSlot: Mutex,
        search: SearchSelection? = null,
    ): Queue = if (search != null) {
        val vfs = VfsProviderClient(context)
        Queue(noTracks = context.getString(R.string.no_tracks_found), loadSlot = loadSlot) {
            SearchQueue(vfs, it, search)
        }
    } else if (PlaylistQuery.isPlaylistUri(uri)) {
        createPlaylistQueue(context, navigation, loadSlot)
    } else {
        fileOrFeed(context, loadSlot, navigation = navigation::snapshot)
    }

    fun fileOrFeed(
        context: Context,
        loadSlot: Mutex,
        io: CoroutineDispatcher = Dispatchers.IO,
        navigation: () -> NavigationMode.Snapshot = {
            NavigationMode.Snapshot(SequenceMode.ORDERED)
        },
        random: Random = Random.Default,
    ): Queue {
        val vfs = VfsProviderClient(context)
        val noTracks = context.getString(R.string.no_tracks_found)
        return Queue(io, noTracks, loadSlot) { Route(it, vfs, noTracks, navigation, random) }
    }

    private class Route(
        private val selected: Uri,
        private val vfs: VfsProviderClient,
        private val noTracks: String,
        private val navigation: () -> NavigationMode.Snapshot,
        private val random: Random,
    ) : QueueSource {
        private var route: QueueSource? = null
        private var resolveOnReselect = false

        override fun initial() = object : Traversal {
            private var traversal: Traversal? = null

            override suspend fun next(): QueueResult {
                val current = traversal ?: selectionRoute().initial().also { traversal = it }
                return current.next()
            }

            override fun release() {
                traversal?.release()
            }
        }

        override suspend fun captureOrder(anchor: ItemRef) = routeFor().captureOrder(anchor)

        override suspend fun closeSource() {
            route?.closeSource()
        }

        private suspend fun routeFor() = route ?: resolveRoute().also { route = it }

        private suspend fun selectionRoute(): QueueSource {
            if (!resolveOnReselect) return routeFor()
            val previous = route
            return resolveRoute().also {
                route = it
                previous?.closeSource()
            }
        }

        private suspend fun resolveRoute(): QueueSource {
            val anchor = FileRef(Identifier(selected), direct = true)
            val ancestry = vfs.resolveResult(selected)
            currentCoroutineContext().ensureActive()
            val first = ancestry.firstOrNull()
            if (anchor.dataId.isSavedPlaylist) {
                resolveOnReselect = true
                return if (first is Dir) {
                    FileQueue.savedPlaylist(vfs, first.uri)
                } else {
                    FileQueue.empty()
                }
            }
            if (first is Dir && first.hasFeed) {
                resolveOnReselect = true
                return FeedQueue(vfs, first.uri, noTracks)
            }
            val target = first as? File
            if (target == null) {
                resolveOnReselect = true
                return FileQueue.single(anchor)
            }
            val id = Identifier(target.uri)
            val parents = ancestry.drop(1)
            val immediate = parents.firstOrNull() as? Dir
            resolveOnReselect = false
            if (immediate != null && id.subPath.isNotEmpty() &&
                Identifier(immediate.uri).dataLocation == id.dataLocation
            ) {
                return siblings(immediate.uri, target.uri, anchor)
            }
            val directories = parents.filterIsInstance<Dir>()
            val feed = directories.firstOrNull { it.hasFeed }
            if (feed != null) return FeedQueue(vfs, feed.uri, noTracks, anchor)
            val parent = directories.firstOrNull()
            if (parent == null) {
                resolveOnReselect = true
                return FileQueue.single(anchor)
            }
            val packedFile = (parents.firstOrNull() as? File)?.uri
            return siblings(parent.uri, packedFile ?: target.uri, anchor)
        }

        private fun siblings(parent: Uri, anchor: Uri, selected: ItemRef) =
            FileQueue.siblings(vfs, parent, anchor, selected, navigation, random)
    }

    interface NavigationMode {
        fun get(): SequenceMode
        fun set(mode: SequenceMode)
        fun snapshot() = Snapshot(get())

        data class Snapshot(val mode: SequenceMode, val revision: Long = 0) {
            fun withMode(value: SequenceMode) =
                if (mode == value) this else Snapshot(value, revision + 1)
        }
    }
}
