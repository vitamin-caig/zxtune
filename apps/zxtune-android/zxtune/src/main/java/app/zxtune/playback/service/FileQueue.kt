package app.zxtune.playback.service

import android.net.Uri
import app.zxtune.Releaseable
import app.zxtune.core.Identifier
import app.zxtune.fs.provider.Schema.Content.File
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.service.QueueFactory.NavigationMode.Snapshot
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class FileQueue private constructor(
    private val entries: List<SavedRef?> = emptyList(),
    private val folder: Folder? = null,
    private val selected: ItemRef? = null,
) : QueueSource {
    override fun initial() = traversal(
        selected?.let { sequenceOf(it) }
            ?: entries.asSequence().filterNotNull()
    )

    override suspend fun captureOrder(anchor: ItemRef): Order {
        val folderOrder = folder?.captureOrder(anchor.dataId)
        return Order { boundary, forward ->
            val refs = folderOrder?.invoke(boundary.dataId, forward)
                ?: entries.adjacentTo(indexOf(boundary), forward).filterNotNull()
            traversal(refs)
        }
    }

    override suspend fun closeSource() {
        folder?.release()
    }

    private fun indexOf(ref: ItemRef) = (ref as? SavedRef)?.position
        ?: entries.indexOfFirst { it?.id == ref.id }

    private fun traversal(refs: Sequence<ItemRef>): Traversal {
        val cursor = refs.iterator()
        return Traversal {
            if (!cursor.hasNext()) return@Traversal QueueResult.End
            QueueResult.Candidate(cursor.next())
        }
    }

    private class Folder(
        private val vfs: VfsProviderClient,
        private val parent: Uri,
        private val anchor: Uri,
        private val selected: Identifier,
        private val navigation: () -> Snapshot,
        private val random: Random,
    ) : Releaseable {
        private val generation = AtomicLong()
        private val observer = vfs.observeListingChanges(parent) { generation.incrementAndGet() }
        private var readGeneration = -1L
        private var entries = emptyMap<Identifier, FileRef>()
        private var shuffle: Pair<Long, FiniteShuffle<Identifier>>? = null

        suspend fun captureOrder(origin: Identifier): (Identifier, Boolean) -> Sequence<ItemRef> {
            val mode = navigation()
            if (shuffle?.first != mode.revision || mode.mode != SequenceMode.SHUFFLE) shuffle = null
            val seen = generation.get()
            if (seen != readGeneration) {
                vfs.listResult(parent)?.let { listing ->
                    currentCoroutineContext().ensureActive()
                    entries = listing.filterIsInstance<File>().mapNotNull { file ->
                        val entry = file.toQueueEntry()
                        when {
                            file.uri == anchor -> FileRef(selected)
                            entry.skip -> null
                            else -> FileRef(entry.id)
                        }
                    }.associateBy { it.dataId }
                    readGeneration = seen
                    shuffle = shuffle?.let { (revision, view) ->
                        revision to view.reconcile(entries.keys.toList(), random)
                    }
                }
            }
            val captured = entries
            val ids = captured.keys.toList()
            if (mode.mode == SequenceMode.SHUFFLE) {
                val view = shuffle?.second ?: run {
                    if (origin !in captured) return { _, _ -> emptySequence() }
                    FiniteShuffle(ids, origin, random).also { shuffle = mode.revision to it }
                }
                return { boundary, forward -> view.move(forward, boundary).map(captured::getValue) }
            }
            return { boundary, forward ->
                ids.adjacentTo(ids.indexOf(boundary), forward).map(captured::getValue)
            }
        }

        override fun release() = observer.release()
    }

    private class SavedRef(id: Identifier, val position: Int) :
        FileRef(id),
        PositionedRef {
        override fun samePosition(other: ItemRef) = other is SavedRef && position == other.position
    }

    companion object {
        fun siblings(
            vfs: VfsProviderClient,
            parent: Uri,
            anchor: Uri,
            selected: ItemRef,
            navigation: () -> Snapshot,
            random: Random,
        ) = FileQueue(
            folder = Folder(vfs, parent, anchor, selected.dataId, navigation, random),
            selected = selected,
        )

        fun single(ref: ItemRef) = FileQueue(selected = ref)

        fun empty() = FileQueue()

        suspend fun savedPlaylist(vfs: VfsProviderClient, uri: Uri): FileQueue {
            val base = URI.create(uri.toString()).resolve(".")
            val files = vfs.listResult(uri).orEmpty().filterIsInstance<File>()
            val entries = buildList {
                for (file in files) {
                    val ref = file.uri.toString()
                    if (ref.length > 2 && ref[1] == ':') continue
                    val resolved = if (file.uri.isAbsolute) {
                        file.uri
                    } else {
                        try {
                            Uri.parse(base.resolve(ref).toString())
                        } catch (_: IllegalArgumentException) {
                            continue
                        }
                    }
                    val entry = file.copy(uri = resolved).toQueueEntry()
                    add(if (entry.skip) null else SavedRef(entry.id, size))
                }
            }
            return FileQueue(entries)
        }
    }
}

private fun <T> List<T>.adjacentTo(index: Int, forward: Boolean): Sequence<T> = when {
    index < 0 -> emptySequence()
    forward -> subList(index + 1, size).asSequence()
    else -> subList(0, index).asReversed().asSequence()
}

internal val Identifier.isSavedPlaylist
    get() = virtualFilename.endsWith(".ayl") || virtualFilename.endsWith(".xspf") ||
        dataLocation.scheme == "playlists"

internal data class VfsQueueEntry(val id: Identifier, val skip: Boolean = false)

internal fun File.toQueueEntry() = Identifier(uri).let { id ->
    val skip = type == File.Type.ARCHIVE || type == File.Type.UNSUPPORTED || id.isSavedPlaylist
    VfsQueueEntry(id, skip)
}
