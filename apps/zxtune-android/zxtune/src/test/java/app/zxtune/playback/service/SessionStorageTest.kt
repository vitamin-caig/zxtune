package app.zxtune.playback.service

import android.net.Uri
import android.os.Bundle
import app.zxtune.TimeStamp
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.PlaybackControl.TrackMode
import app.zxtune.playback.PlaybackService.Modes
import app.zxtune.preferences.DataStore
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SessionStorageTest {
    @Test
    fun `session writes are debounced`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = mock<DataStore>()
        val storage = SessionStorage(prefs, dispatcher, 10.seconds)
        storage.save(Uri.parse("test://item"), TimeStamp.fromMilliseconds(100))
        runCurrent()
        verify(prefs, never()).putBatch(any())

        advanceTimeBy(10.seconds)
        runCurrent()
        verify(prefs).putBatch(any())
        storage.release()
    }

    @Test
    fun `flush writes the latest session immediately`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = mock<DataStore>()
        val storage = SessionStorage(prefs, dispatcher, 10.seconds)
        storage.save(Uri.parse("test://item"), TimeStamp.fromMilliseconds(100))
        storage.flush()

        val saves = argumentCaptor<Bundle>()
        verify(prefs).putBatch(saves.capture())
        assertEquals("test://item", saves.firstValue.getString("last_played_path"))
        assertEquals(100L, saves.firstValue.getLong("last_played_position"))
        storage.release()
    }

    @Test
    fun `replacement mode writes stay ordered across final save`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = mock<DataStore>()
        val old = SessionStorage(prefs, dispatcher)
        old.beginFinalSave()
        val replacement = SessionStorage(prefs, dispatcher)
        try {
            replacement.setTrackMode(TrackMode.LOOPED)
            runCurrent()
            verify(prefs, never()).putLong("zxtune.sound.looped", 1)
            launch { old.flush() }
            replacement.setTrackMode(TrackMode.REGULAR)
            runCurrent()
            inOrder(prefs) {
                verify(prefs).putLong("zxtune.sound.looped", 1)
                verify(prefs).putLong("zxtune.sound.looped", 0)
            }
        } finally {
            replacement.release()
            old.release()
        }
    }

    @Test
    fun `empty ids are not persisted`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = mock<DataStore>()
        val storage = SessionStorage(prefs, dispatcher, 10.seconds)
        storage.save(null, TimeStamp.EMPTY)
        storage.save(Uri.EMPTY, TimeStamp.EMPTY)
        storage.flush()
        verify(prefs, never()).putBatch(any())
        storage.release()
    }

    @Test
    fun `startup load does not overwrite explicit modes`() = runTest {
        val prefs = mock<DataStore> {
            on { getString("playlist.navigation_mode", null) } doReturn "ORDERED"
            on { getLong("zxtune.sound.looped", 0) } doReturn 0L
        }
        val storage = SessionStorage(prefs, StandardTestDispatcher(testScheduler))
        try {
            storage.setSequenceMode(SequenceMode.SHUFFLE)
            storage.setTrackMode(TrackMode.LOOPED)
            val chosen = storage.snapshot()
            storage.load()
            assertEquals(SequenceMode.SHUFFLE, chosen.mode)
            assertEquals(chosen, storage.snapshot())
            assertEquals(TrackMode.LOOPED, storage.trackMode)
        } finally {
            storage.release()
        }
    }

    @Test
    fun `mode observers see defaults then a merge of commands and saved modes`() = runTest {
        val prefs = mock<DataStore> {
            on { getString("playlist.navigation_mode", null) } doReturn "SHUFFLE"
            on { getLong("zxtune.sound.looped", 0) } doReturn 1L
        }
        val storage = SessionStorage(prefs, StandardTestDispatcher(testScheduler))
        try {
            val seen = mutableListOf<Modes>()
            backgroundScope.launch { storage.modes.collect { seen += it } }
            runCurrent()
            storage.setSequenceMode(SequenceMode.LOOPED)
            runCurrent()
            storage.load()
            runCurrent()
            assertEquals(
                listOf(
                    Modes(TrackMode.REGULAR, SequenceMode.ORDERED),
                    Modes(TrackMode.REGULAR, SequenceMode.LOOPED),
                    Modes(TrackMode.LOOPED, SequenceMode.LOOPED),
                ),
                seen,
            )
        } finally {
            storage.release()
        }
    }
}
