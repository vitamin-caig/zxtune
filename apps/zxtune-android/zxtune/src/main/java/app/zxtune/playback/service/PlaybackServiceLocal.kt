/**
 * @file
 * @brief Local implementation of PlaybackService
 * @author vitamin.caig@gmail.com
 */

package app.zxtune.playback.service

import android.content.Context
import android.net.Uri
import android.os.Bundle
import app.zxtune.Logger
import app.zxtune.R
import app.zxtune.Releaseable
import app.zxtune.TimeStamp
import app.zxtune.analytics.Analytics
import app.zxtune.core.Player as CorePlayer
import app.zxtune.core.Properties
import app.zxtune.core.PropertiesContainer
import app.zxtune.device.sound.SoundOutputSamplesTarget
import app.zxtune.playback.Callback
import app.zxtune.playback.CompositeCallback
import app.zxtune.playback.Item
import app.zxtune.playback.Iterator
import app.zxtune.playback.IteratorFactory
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.SeekControl
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.IteratorStub
import app.zxtune.preferences.DataStore
import app.zxtune.sound.AsyncPlayer
import app.zxtune.sound.SamplesSource
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal class PlaybackServiceLocal(private val context: Context, private val prefs: DataStore,) :
    PlaybackService {

    private val executor = Executors.newCachedThreadPool()
    private val callbacks = CompositeCallback()
    private val navigateCmd = NavigateCommand()
    private val activateCmd = ActivateCommand()
    private val navigation = IteratorFactory.NavigationMode(prefs)
    override val playbackControl: PlaybackControl = DispatchedPlaybackControl()
    override val seekControl: SeekControl = DispatchedSeekControl()
    private val playbackVisualizer = PlaybackVisualizer()
    override val visualizer: Visualizer get() = playbackVisualizer
    private var closed = false
    private val iterator = AtomicReference<Iterator>(IteratorStub)
    private val holder = AtomicReference<Holder?>(null)
    private val player = AsyncPlayer.create(
        SoundOutputSamplesTarget.create(context),
        PlaybackEvents(callbacks, playbackControl, seekControl),
    )

    init {
        callbacks.onInitialState(PlaybackControl.State.STOPPED)
    }

    override val nowPlaying: Item?
        get() = holder.get()?.item

    private val state: PlaybackControl.State
        get() = if (player.isStarted) {
            PlaybackControl.State.PLAYING
        } else {
            PlaybackControl.State.STOPPED
        }

    private fun storeSession() {
        try {
            val id = nowPlaying?.id ?: return
            if (id != Uri.EMPTY) {
                val path = id.toString()
                val position = seekControl.position.toMilliseconds()
                LOG.d { "Save last played item '$path' at ${position}ms" }
                val bundle = Bundle()
                bundle.putString(PREF_LAST_PLAYED_PATH, path)
                bundle.putLong(PREF_LAST_PLAYED_POSITION, position)
                prefs.putBatch(bundle)
            }
        } catch (e: Exception) {
            LOG.w(e) { "Failed to store session" }
        }
    }

    override fun restoreSession() {
        val path = prefs.getString(PREF_LAST_PLAYED_PATH, null) ?: return
        val position = prefs.getLong(PREF_LAST_PLAYED_POSITION, 0L)
        thread(name = "RestoreSessionThread") {
            try {
                LOG.d { "Restore last played item '$path' at ${position}ms" }
                restoreSession(Uri.parse(path), TimeStamp.fromMilliseconds(position))
            } catch (e: Exception) {
                LOG.w(e) { "Failed to restore session" }
            }
        }
    }

    private fun restoreSession(uri: Uri, position: TimeStamp) {
        val iter = IteratorFactory.createIterator(context, uri, navigation)
        val newItem = iter.item
        val newHolder = Holder(newItem, player.sampleRate)
        newHolder.source.position = position
        if (iterator.compareAndSet(IteratorStub, iter)) {
            setNewHolder(newHolder)
        } else {
            LOG.d { "Drop stale session restore" }
            newHolder.release()
        }
    }

    override fun setNowPlaying(uri: Uri) = activateCmd.schedulePlay(uri)

    private inner class ActivateCommand : Command {

        private val batch = AtomicReference<Uri?>(null)

        fun schedulePlay(uri: Uri) {
            if (batch.getAndSet(uri) == null) {
                executeCommand(this)
            }
        }

        override fun execute() {
            while (true) {
                val uri = batch.get()
                try {
                    val iter = IteratorFactory.createIterator(context, uri, navigation)
                    if (batch.compareAndSet(uri, null)) {
                        iterator.set(iter)
                        setNewItem(iter.item)
                        player.startPlayback()
                        break
                    }
                } catch (e: Exception) {
                    if (batch.compareAndSet(uri, null) || batch.compareAndSet(null, null)) {
                        throw e
                    }
                }
            }
        }
    }

    private fun setNewItem(newItem: PlayableItem) {
        val newHolder = Holder(newItem, player.sampleRate)
        setNewHolder(newHolder)
    }

    private fun setNewHolder(newHolder: Holder) {
        navigateCmd.cancel()
        val previous = synchronized(holder) {
            if (closed) {
                newHolder.release()
                return
            }
            player.setSource(newHolder.source)
            playbackVisualizer.clearSource()
            holder.getAndSet(newHolder).also {
                playbackVisualizer.setSource(newHolder.item, newHolder.player)
            }
        }
        previous?.release()
        if (holder.get() !== newHolder) return
        callbacks.onItemChanged(newHolder.item)
        callbacks.onStateChanged(state, TimeStamp.EMPTY)
    }

    // TODO: pass modifying lambda
    override val playbackProperties: PropertiesContainer?
        get() = holder.get()?.player

    override fun subscribe(cb: Callback): Releaseable = callbacks.add(cb)

    override fun release() {
        stopSync()
        shutdownExecutor()
        val previous = synchronized(holder) {
            closed = true
            playbackVisualizer.clearSource()
            holder.getAndSet(null)
        }
        player.release()
        previous?.release()
    }

    private fun stopSync() {
        player.stopPlayback()
        storeSession()
    }

    private fun shutdownExecutor() {
        try {
            repeat(2) {
                executor.shutdownNow()
                LOG.d { "Waiting for executor shutdown..." }
                if (executor.awaitTermination(1, TimeUnit.SECONDS)) {
                    LOG.d { "Executor shut down" }
                    return
                }
            }
            throw TimeoutException("No tries left")
        } catch (e: Exception) {
            LOG.w(e) { "Failed to shutdown executor" }
        }
    }

    private fun executeCommand(cmd: Command) {
        try {
            executor.execute {
                try {
                    cmd.execute()
                } catch (e: Exception) {
                    LOG.w(e) { cmd.javaClass.name }
                    val msg = e.cause?.message?.takeIf { it.isNotBlank() }
                        ?: e.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.playback_failed)
                    callbacks.onError(msg)
                }
            }
        } catch (e: Exception) {
            LOG.w(e) { cmd.javaClass.name }
        }
    }

    private class Holder(val item: PlayableItem, samplerate: Int,) {
        val player: CorePlayer = item.createPlayer(samplerate)
        val source: SamplesSource = SeekableSamplesSource(player)

        fun release() {
            Analytics.sendPlayEvent(item, player)
            player.release()
            item.release()
        }
    }

    private inner class NavigateCommand : Command {

        private val counter = AtomicInteger(0)
        private val canceled = AtomicBoolean(false)

        fun scheduleNext() {
            if (counter.getAndIncrement() == 0) {
                canceled.set(false)
                executeCommand(this)
            }
        }

        fun schedulePrev() {
            if (counter.getAndDecrement() == 0) {
                canceled.set(false)
                executeCommand(this)
            }
        }

        fun cancel() {
            counter.set(0)
            canceled.set(true)
        }

        override fun execute() {
            val iteratorCopy = iterator.get()
            if (performNavigation(iteratorCopy) &&
                iterator.compareAndSet(iteratorCopy, iteratorCopy)) {
                setNewItem(iteratorCopy.item)
                player.startPlayback()
            }
        }

        private fun performNavigation(iter: Iterator): Boolean {
            var realDelta = 0
            while (!canceled.get()) {
                if (counter.compareAndSet(realDelta, realDelta)) {
                    break
                }
                val value = counter.get()
                if (value < realDelta) {
                    if (iter.prev()) {
                        --realDelta
                    } else {
                        counter.compareAndSet(value, realDelta)
                    }
                } else if (value > realDelta) {
                    if (iter.next()) {
                        ++realDelta
                    } else {
                        counter.compareAndSet(value, realDelta)
                    }
                }
            }
            counter.set(0)
            return !canceled.get() && realDelta != 0
        }
    }

    private inner class DispatchedPlaybackControl : PlaybackControl {

        override fun play() = player.startPlayback()

        override fun stop() = executeCommand { stopSync() }

        override fun next() = navigateCmd.scheduleNext()

        override fun prev() = navigateCmd.schedulePrev()

        override var trackMode: PlaybackControl.TrackMode
            get() {
                val value = prefs.getLong(Properties.Sound.LOOPED, 0L)
                return if (value != 0L) {
                    PlaybackControl.TrackMode.LOOPED
                } else {
                    PlaybackControl.TrackMode.REGULAR
                }
            }
            set(mode) {
                val value = if (mode == PlaybackControl.TrackMode.LOOPED) 1L else 0L
                prefs.putLong(Properties.Sound.LOOPED, value)
            }

        override var sequenceMode: PlaybackControl.SequenceMode
            get() = navigation.get()
            set(mode) = navigation.set(mode)
    }

    private inner class DispatchedSeekControl : SeekControl {

        override val duration: TimeStamp
            get() = holder.get()?.item?.track?.duration ?: TimeStamp.EMPTY

        override var position: TimeStamp
            get() = player.position
            set(value) {
                player.position = value
            }
    }


    private fun interface Command {
        fun execute()
    }

    companion object {
        private val LOG = Logger(PlaybackServiceLocal::class.java.name)
        private const val PREF_LAST_PLAYED_PATH = "last_played_path"
        private const val PREF_LAST_PLAYED_POSITION = "last_played_position"
    }
}
