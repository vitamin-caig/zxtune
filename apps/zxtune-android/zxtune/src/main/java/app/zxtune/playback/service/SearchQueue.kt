package app.zxtune.playback.service

import android.net.Uri
import app.zxtune.Logger
import app.zxtune.core.Identifier
import app.zxtune.fs.provider.SearchSessions
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.ItemRef
import app.zxtune.playback.SearchSelection
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import java.io.IOException
import kotlinx.coroutines.flow.first

internal class SearchQueue(
    private val vfs: VfsProviderClient,
    private val selected: Uri,
    private val selection: SearchSelection,
) : QueueSource {
    private var attachment: VfsProviderClient.SearchAttachment? = null

    override fun initial() = object : Traversal {
        private var offered = false

        override suspend fun next(): QueueResult {
            if (offered) return QueueResult.End
            offered = true
            val lease = attachment ?: try {
                vfs.attachSearch(selection.directory, selection.query).also { attachment = it }
            } catch (e: IOException) {
                LOG.w(e) { "Could not attach playback to search" }
                null
            }
            val offset = selection.offset.takeIf { lease?.sessionId == selection.session }
            return QueueResult.Candidate(Ref(Identifier(selected), offset, direct = true))
        }
    }

    override suspend fun captureOrder(anchor: ItemRef) = Order { boundary, forward ->
        val lease = attachment
        if (lease == null || boundary !is Ref) {
            Traversal { QueueResult.End }
        } else {
            SearchTraversal(lease, boundary, forward)
        }
    }

    override suspend fun closeSource() {
        attachment?.detach()
    }

    private inner class SearchTraversal(
        private val lease: VfsProviderClient.SearchAttachment,
        private val boundary: Ref,
        private val forward: Boolean,
    ) : Traversal {
        private val step = if (forward) 1 else -1
        private var cursor: Int? = null
        private var matchOffset = 0
        private var page: SearchSessions.Page? = null
        private var probedPage: SearchSessions.Page? = null
        private var pageFromProbe = false

        override suspend fun next(): QueueResult {
            if (cursor == null) {
                val offset = boundary.offset ?: if (boundary.originalOffset != null) {
                    val original = boundary.originalOffset
                    if (read(original).hits.firstOrNull()?.uri != selected) return QueueResult.End
                    original.also { boundary.establish(it) }
                } else {
                    val current = read(matchOffset)
                    val match = current.hits.indexOfFirst { it.uri == selected }
                    if (match < 0) {
                        matchOffset = current.nextOffset
                        if (current.hits.size ==
                            SearchSessions.MAX_PAGE_SIZE) {
                            return if (pageFromProbe) tail(matchOffset) else QueueResult.More
                        }
                        return endOf(current, matchOffset)
                    }
                    // The old ordinal is meaningless after the original session is lost.
                    (current.offset + match).also { boundary.establish(it) }
                }
                cursor = offset + step
            }
            var index = checkNotNull(cursor)
            while (index >= 0) {
                val cached = page
                if (forward && probedPage == null && cached != null && index == cached.nextOffset) {
                    if (cached.hits.size < SearchSessions.MAX_PAGE_SIZE) {
                        return endOf(cached, index, refresh = cached.hits.isNotEmpty())
                    }
                    if (pageFromProbe) return tail(index)
                }
                val start = if (forward) {
                    index
                } else {
                    (index + 1 - SearchSessions.MAX_PAGE_SIZE)
                        .coerceAtLeast(0)
                }
                val current = page?.takeIf { index in it.offset until it.nextOffset }
                    ?: read(start)
                val file = current.hits.getOrNull(index - current.offset)
                    ?: return endOf(current, index)
                cursor = index + step
                val entry = file.toQueueEntry()
                if (!entry.skip) return QueueResult.Candidate(Ref(entry.id, index))
                index += step
                if (index >= 0 && index !in current.offset until current.nextOffset) {
                    if (!forward ||
                        current.hits.size == SearchSessions.MAX_PAGE_SIZE && !pageFromProbe) {
                        return QueueResult.More
                    }
                }
            }
            return QueueResult.End
        }

        private suspend fun read(offset: Int): SearchSessions.Page {
            val probed = probedPage?.takeIf { it.offset == offset }
            probedPage = null
            pageFromProbe = probed != null
            return (probed ?: lease.read(offset)
                ?: throw IOException("Search session ended")).also { page = it }
        }

        private fun endOf(page: SearchSessions.Page, offset: Int, refresh: Boolean = false) =
            when (val status = page.status) {
                SearchSessions.Status.Running -> tail(offset, refresh)
                SearchSessions.Status.Complete -> QueueResult.End
                is SearchSessions.Status.Failed -> QueueResult.Failed(IOException(status.message))
            }

        private fun tail(offset: Int, refresh: Boolean = false): QueueResult.AtLiveTail {
            val attachment = lease
            val refreshPage: (suspend () -> Unit)? = if (refresh) {
                ({
                    read(offset)
                    Unit
                })
            } else {
                null
            }
            return QueueResult.AtLiveTail(refresh = refreshPage) {
                val result = attachment.pages(offset).first()
                val apply = { probedPage = result }
                apply
            }
        }
    }

    private class Ref(id: Identifier, position: Int?, direct: Boolean = false) :
        FileRef(id, direct),
        PositionedRef {
        val originalOffset = position.takeIf { direct }

        @Volatile var offset = position.takeUnless { direct }
            private set

        fun establish(position: Int) {
            check(offset == null)
            offset = position
        }

        override fun samePosition(other: ItemRef) =
            other is Ref && offset == other.offset && id == other.id
    }

    private companion object {
        val LOG = Logger(SearchQueue::class.java.name)
    }
}
