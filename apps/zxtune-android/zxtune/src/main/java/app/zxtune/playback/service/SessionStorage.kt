package app.zxtune.playback.service

import android.net.Uri
import android.os.Bundle
import app.zxtune.Logger
import app.zxtune.TimeStamp
import app.zxtune.core.Properties
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.PlaybackService
import app.zxtune.preferences.DataStore
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class SessionStorage(
    private val prefs: DataStore,
    ioDispatcher: CoroutineDispatcher,
    private val debounce: Duration = 10.seconds,
) : QueueFactory.NavigationMode {
    data class State(val id: Uri, val position: TimeStamp)

    private data class Values(
        val loaded: Boolean = false,
        val trackMode: PlaybackControl.TrackMode = PlaybackControl.TrackMode.REGULAR,
        val navigation: QueueFactory.NavigationMode.Snapshot =
            QueueFactory.NavigationMode.Snapshot(SequenceMode.ORDERED),
        val sequenceModeWritten: Boolean = false,
        val trackModeWritten: Boolean = false,
        val session: State? = null,
    )

    private val dispatcher = ioDispatcher.limitedParallelism(1)
    private val writes = CoroutineScope(SupervisorJob() + dispatcher)
    private val loadLock = Mutex()
    private val modeWrites = Mutex()
    private val lock = Any()
    private val state = MutableStateFlow(Values())
    val modes = state.map { PlaybackService.Modes(it.trackMode, it.navigation.mode) }
        .distinctUntilChanged()
    private val previousSave = finalSaveRef.get()

    private var latest: State? = null
    private var pending: Job? = null
    private var finalSave: CompletableDeferred<Unit>? = null

    val trackMode: PlaybackControl.TrackMode
        get() = state.value.trackMode

    override fun get() = snapshot().mode

    override fun snapshot() = state.value.navigation

    override fun set(mode: SequenceMode) = setSequenceMode(mode)

    suspend fun awaitPreviousSave() {
        previousSave?.await()
    }

    suspend fun load(): State? {
        awaitPreviousSave()
        if (state.value.loaded) return state.value.session
        return loadLock.withLock {
            if (!state.value.loaded) {
                val saved = readValues()
                state.update { current ->
                    current.copy(
                        loaded = true,
                        session = current.session ?: saved.session,
                        navigation = if (current.sequenceModeWritten) {
                            current.navigation
                        } else {
                            current.navigation.withMode(saved.navigation.mode)
                        },
                        trackMode = if (current.trackModeWritten) {
                            current.trackMode
                        } else {
                            saved.trackMode
                        }
                    )
                }
            }
            state.value.session
        }
    }

    fun save(id: Uri?, position: TimeStamp) {
        val next = id?.takeUnless { it == Uri.EMPTY }?.let { State(it, position) } ?: return
        synchronized(lock) {
            if (latest == next) return
            latest = next
            pending?.cancel()
            pending = writes.launch {
                if (debounce > Duration.ZERO) delay(debounce)
                awaitPreviousSave()
                writeSession(next)
            }
        }
    }

    fun beginFinalSave() {
        synchronized(lock) {
            if (finalSave == null) {
                finalSave = CompletableDeferred<Unit>().also(finalSaveRef::set)
            }
        }
    }

    suspend fun flush() {
        awaitPreviousSave()
        val saved = synchronized(lock) {
            finalSave ?: CompletableDeferred<Unit>().also {
                finalSave = it
                finalSaveRef.set(it)
            }
        }
        try {
            val next = synchronized(lock) {
                pending?.cancel()
                pending = null
                latest
            }
            next?.let { writeSession(it) }
            writes.coroutineContext[Job]?.children?.toList()?.joinAll()
        } finally {
            saved.complete(Unit)
            synchronized(lock) {
                if (finalSave === saved) finalSave = null
            }
            finalSaveRef.compareAndSet(saved, null)
        }
    }

    fun setTrackMode(mode: PlaybackControl.TrackMode) {
        state.update { it.copy(trackMode = mode, trackModeWritten = true) }
        writeMode("track") {
            prefs.putLong(
                Properties.Sound.LOOPED,
                if (mode == PlaybackControl.TrackMode.LOOPED) 1 else 0
            )
        }
    }

    fun setSequenceMode(mode: SequenceMode) {
        state.update {
            it.copy(navigation = it.navigation.withMode(mode), sequenceModeWritten = true)
        }
        writeMode("sequence") { prefs.putString(KEY_SEQUENCE_MODE, mode.toString()) }
    }

    private fun writeMode(name: String, write: () -> Unit) {
        writes.launch {
            modeWrites.withLock {
                awaitPreviousSave()
                try {
                    write()
                } catch (e: Exception) {
                    LOG.w(e) { "Failed to store $name mode" }
                }
            }
        }
    }

    fun release() = writes.cancel()

    private suspend fun readValues() = withContext(dispatcher) {
        Values(
            trackMode = readTrackMode(),
            navigation = QueueFactory.NavigationMode.Snapshot(readSequenceMode()),
            session = readSession(),
        )
    }

    private suspend fun writeSession(value: State) {
        try {
            withContext(dispatcher) {
                prefs.putBatch(Bundle().apply {
                    putString(KEY_PATH, value.id.toString())
                    putLong(KEY_POSITION, value.position.toMilliseconds())
                })
            }
            state.update { it.copy(session = value) }
        } catch (e: Exception) {
            LOG.w(e) { "Failed to store session" }
        }
    }

    private fun readTrackMode() = if (prefs.getLong(Properties.Sound.LOOPED, 0) != 0L) {
        PlaybackControl.TrackMode.LOOPED
    } else {
        PlaybackControl.TrackMode.REGULAR
    }

    private fun readSequenceMode() =
        prefs.getString(KEY_SEQUENCE_MODE, null)?.let(SequenceMode::valueOf) ?: SequenceMode.ORDERED

    private fun readSession() = prefs.getString(KEY_PATH, null)?.let { path ->
        State(
            Uri.parse(path),
            TimeStamp.fromMilliseconds(prefs.getLong(KEY_POSITION, 0))
        )
    }

    private companion object {
        val LOG = Logger(SessionStorage::class.java.name)
        const val KEY_PATH = "last_played_path"
        const val KEY_POSITION = "last_played_position"
        const val KEY_SEQUENCE_MODE = "playlist.navigation_mode"

        // The service can be rebound while the previous instance still owns the final save.
        val finalSaveRef = AtomicReference<CompletableDeferred<Unit>?>(null)
    }
}
