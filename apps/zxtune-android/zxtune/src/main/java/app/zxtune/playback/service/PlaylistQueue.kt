/**
 * @file
 * @brief Playback queue backed by the Playlist provider
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.service

import android.content.Context
import android.net.Uri
import app.zxtune.R
import app.zxtune.Releaseable
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.playlist.PlaylistQuery
import app.zxtune.playlist.ProviderClient
import app.zxtune.ui.playlist.Entry
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

internal fun createPlaylistQueue(
    context: Context,
    navigation: QueueFactory.NavigationMode,
    loadSlot: Mutex = Mutex(),
    random: Random = Random.Default,
) = Queue(noTracks = context.getString(R.string.no_tracks_found), loadSlot = loadSlot) {
    PlaylistSource(context, it, navigation, random)
}

private class PlaylistSource(
    context: Context,
    start: Uri,
    private val navigation: QueueFactory.NavigationMode,
    private val random: Random,
) : QueueSource {
    private val playlist = ProviderClient.create(context)
    private val selected = start
    private val generation = AtomicLong()
    private var observer: Releaseable? = null
    private var shuffle: Shuffle? = null

    override fun initial(): Traversal {
        var offered = false
        return Traversal {
            if (offered) return@Traversal QueueResult.End
            offered = true
            val row = playlist.queryItem(selected) ?: return@Traversal QueueResult.End
            QueueResult.Candidate(PlaylistRef(row.uri, row.track))
        }
    }

    override suspend fun captureOrder(anchor: ItemRef): Order {
        val mode = navigation.snapshot()
        if (mode.mode == SequenceMode.SHUFFLE) {
            val view = shuffle(mode.revision, PlaylistQuery.idOf(anchor.id))
            return Order { boundary, forward ->
                move(view.move(forward, PlaylistQuery.idOf(boundary.id)), anchor, boundary)
            }
        }
        val ids = rows().map { it.id }
        return Order { boundary, forward ->
            move(
                inMoveOrder(ids, mode.mode, forward, PlaylistQuery.idOf(boundary.id)),
                anchor,
                boundary,
            )
        }
    }

    override suspend fun refresh(item: ItemRef) = playlist.queryItem(item.id)?.let { row ->
        PlaylistRef(row.uri, row.track)
    }

    override suspend fun closeSource() {
        observer?.release()
    }

    private fun move(ids: Sequence<Long>, anchor: ItemRef, boundary: ItemRef,): Traversal {
        val remaining = ids.iterator()
        return Traversal {
            val context = currentCoroutineContext()
            while (remaining.hasNext()) {
                context.ensureActive()
                val uri = PlaylistQuery.uriFor(remaining.next())
                // A reversal can return to the playing occurrence even after its row is gone.
                if (boundary.id != anchor.id && uri == anchor.id) {
                    return@Traversal QueueResult.Candidate(anchor)
                }
                val row = playlist.queryItem(uri) ?: continue
                return@Traversal QueueResult.Candidate(PlaylistRef(row.uri, row.track))
            }
            QueueResult.End
        }
    }

    private suspend fun rows(): List<Entry> = playlist.queryContent()
        ?: throw IOException("No playlist cursor")

    private suspend fun shuffle(revision: Long, anchor: Long?): FiniteShuffle<Long> {
        if (observer == null) {
            observer = playlist.registerChanges { generation.incrementAndGet() }
        }
        val seen = generation.get()
        val cached = shuffle?.takeIf { it.revision == revision }
        if (cached?.generation == seen) return cached.view
        val ids = rows().map { it.id }
        val view = cached?.view?.reconcile(ids, random) ?: FiniteShuffle(ids, anchor, random)
        shuffle = Shuffle(revision, seen, view)
        return view
    }

    private data class Shuffle(
        val revision: Long,
        val generation: Long,
        val view: FiniteShuffle<Long>,
    )

    private fun inMoveOrder(
        rows: List<Long>,
        mode: SequenceMode,
        forward: Boolean,
        boundary: Long?,
    ): Sequence<Long> {
        val ordered = if (forward) rows else rows.asReversed()
        val current = ordered.indexOf(boundary)
        if (current < 0 && mode == SequenceMode.ORDERED) return emptySequence()
        val split = current + 1
        val adjacent = ordered.subList(split, ordered.size).asSequence()
        return if (mode == SequenceMode.LOOPED) {
            adjacent + ordered.subList(0, split).asSequence()
        } else {
            adjacent
        }
    }
}
