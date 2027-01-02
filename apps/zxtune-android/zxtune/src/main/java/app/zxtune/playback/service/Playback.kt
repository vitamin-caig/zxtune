package app.zxtune.playback.service

import androidx.annotation.VisibleForTesting
import app.zxtune.CompositeReleaseable
import app.zxtune.Logger
import app.zxtune.TimeStamp
import app.zxtune.playback.Item
import app.zxtune.playback.ItemRef
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.detached
import app.zxtune.sound.Frequency

/**
 * One activated item lifetime. Not thread-safe: [Session] confines mutations through its
 * lane/stateLock call graph. [release] is release-once.
 */
class Playback @VisibleForTesting constructor(
    internal val id: Id,
    internal val ref: ItemRef,
    internal val item: PlayableItem,
) : CompositeReleaseable() {
    @JvmInline
    value class Id(val value: Int) {
        companion object {
            internal const val MAX_VALUE = 0xfffff

            internal fun decode(value: Long): Id? =
                if (value in 1L..MAX_VALUE.toLong()) Id(value.toInt()) else null
        }
    }

    init {
        watch(item)
    }

    internal val snapshotItem: Item = item.detached()

    @Volatile
    internal var renderer: RendererHandle? = null
        private set
    internal var outcome: PullResult.Terminal? = null
        private set
    internal var cursor: Cursor = Cursor(TimeStamp.EMPTY)
        private set

    internal fun reset(position: TimeStamp, seek: Boolean = false) {
        outcome = null
        moveTo(position, seek)
    }

    internal fun moveTo(position: TimeStamp, seek: Boolean = false) {
        cursor = Cursor(position, seek)
    }

    internal fun settle(outcome: PullResult.Terminal) {
        this.outcome = outcome
    }

    internal fun applyLooped(value: Boolean) {
        val handle = renderer ?: return
        if (handle.looped == value) return
        try {
            handle.session.setLooped(value)
            handle.looped = value
        } catch (e: Exception) {
            LOG.w(e) { "Failed to apply loop mode" }
        }
    }

    internal fun getOrCreateRenderer(
        sampleRate: Frequency,
        position: TimeStamp,
        looped: Boolean,
    ): RendererHandle {
        renderer?.let { return it }
        val player = item.createPlayer(sampleRate)
        val session = RendererSession(player, sampleRate)
        try {
            session.setLooped(looped)
            if (position != TimeStamp.EMPTY) {
                session.position = position
            }
            return RendererHandle(session, looped).also {
                watch(session)
                renderer = it
            }
        } catch (e: Throwable) {
            releaseNow(session)
            throw e
        }
    }

    internal fun dropRenderer() {
        val handle = renderer ?: return
        renderer = null
        releaseQuietly(handle.session)
    }

    internal fun markAnnounced() {
        renderer?.announced = true
    }

    internal companion object {
        private val ids = SourceToken.PlaybackIds()
        private val LOG = Logger(Playback::class.java.name)

        fun create(ref: ItemRef, item: PlayableItem) = Playback(ids.next(), ref, item)
    }
}

internal class RendererHandle(val session: RendererSession, var looped: Boolean,) {
    var announced = false
}

internal data class Cursor(val position: TimeStamp, val seek: Boolean = false)
