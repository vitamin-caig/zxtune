package app.zxtune.playback.service

import android.net.Uri
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.ItemRef
import app.zxtune.playback.NoPlayableFeedItems
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull

internal class FeedQueue(
    private val vfs: VfsProviderClient,
    private val feed: Uri,
    private val noTracks: String,
    private val seed: ItemRef? = null,
) : QueueSource {
    private val history = mutableListOf<VfsQueueEntry>()
    private val seen = mutableSetOf<Uri>()
    private var duplicates = 0

    init {
        if (seed != null) {
            history.add(VfsQueueEntry(seed.dataId))
            seen.add(seed.id)
        }
    }

    override fun initial(): Traversal = seed?.let { ref ->
        sequenceOf(QueueResult.Candidate(ref)).iterator().let { cursor ->
            Traversal { if (cursor.hasNext()) cursor.next() else QueueResult.End }
        }
    } ?: Move(0, 1)

    override suspend fun captureOrder(anchor: ItemRef) = Order { boundary, forward ->
        move(boundary, if (forward) 1 else -1)
    }

    override fun release() = Unit

    private fun indexOf(id: Uri) = history.indexOfFirst { it.id.fullLocation == id }

    private fun move(ref: ItemRef, step: Int): Traversal {
        val index = indexOf(ref.id)
        return if (index < 0) Traversal { QueueResult.End } else Move(index + step, step)
    }

    private suspend fun candidateAt(index: Int): VfsQueueEntry? {
        if (index < 0) return null
        history.getOrNull(index)?.let { return it }
        while (duplicates < MAX_DUPLICATES) {
            val file = vfs.feed(feed).firstOrNull() ?: return null
            currentCoroutineContext().ensureActive()
            val entry = file.toQueueEntry()
            if (seen.add(entry.id.fullLocation)) {
                duplicates = 0
                history.add(entry)
                return entry
            }
            ++duplicates
        }
        return null
    }

    private inner class Move(private var index: Int, private val step: Int) : Traversal {
        private var inspected = 0

        override suspend fun next(): QueueResult {
            while (index >= 0 && (step < 0 || inspected < MAX_INSPECTED)) {
                currentCoroutineContext().ensureActive()
                val entry = candidateAt(index) ?: return QueueResult.End
                index += step
                if (step > 0) ++inspected
                if (entry.skip) continue
                return QueueResult.Candidate(FileRef(entry.id))
            }
            return if (step > 0 && inspected >= MAX_INSPECTED) {
                QueueResult.Failed(NoPlayableFeedItems(noTracks))
            } else {
                QueueResult.End
            }
        }
    }

    private companion object {
        const val MAX_INSPECTED = 5
        const val MAX_DUPLICATES = 5
    }
}
