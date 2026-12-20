package app.zxtune.device.media

import android.net.Uri
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.PropertiesAccessor
import app.zxtune.playback.Item
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackControl.SequenceMode
import app.zxtune.playback.PlaybackControl.TrackMode
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.PlaybackService.Modes
import app.zxtune.playback.PlaybackSnapshot
import app.zxtune.playback.TimelineId
import app.zxtune.playback.Track
import app.zxtune.playback.service.Playback
import app.zxtune.ui.MainDispatcherRule
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StatusPublisherTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val dataId = Identifier(Uri.parse("file:///music/row.mod"))
    private val itemId = Uri.parse("content://app.zxtune.playlist/1")
    private val duration = TimeStamp.fromMilliseconds(123_000)

    @Test
    fun `playlist row title and author supply module attributes and display`() {
        val metadata = publish(
            TestItem(
                id = itemId,
                track = Track(dataId, "Playlist title", "Playlist author", duration),
                properties = TestProperties(
                    mapOf(
                        ModuleAttributes.TITLE to "Module title",
                        ModuleAttributes.AUTHOR to "Module author",
                        ModuleAttributes.COMMENT to "Module comment",
                        ModuleAttributes.PROGRAM to "Module program",
                        ModuleAttributes.STRINGS to "Module strings",
                        ModuleAttributes.CHANNELS_NAMES to "Channel 1\nChannel 2",
                        ModuleAttributes.SIZE to 4567L,
                    )
                )
            )
        )
        assertEquals(
            "Playlist title",
            metadata.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE)
        )
        assertEquals("Playlist title", metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
        assertEquals(
            "Playlist author",
            metadata.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE)
        )
        assertEquals("Playlist author", metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST))
        assertEquals("Playlist title", metadata.getString(ModuleAttributes.TITLE))
        assertEquals("Playlist author", metadata.getString(ModuleAttributes.AUTHOR))
        assertEquals("Module comment", metadata.getString(ModuleAttributes.COMMENT))
        assertEquals("Module program", metadata.getString(ModuleAttributes.PROGRAM))
        assertEquals("Module strings", metadata.getString(ModuleAttributes.STRINGS))
        assertEquals("Channel 1\nChannel 2", metadata.getString(ModuleAttributes.CHANNELS_NAMES))
        assertEquals(4567L, metadata.getLong(ModuleAttributes.SIZE))
        assertEquals(123_000L, metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION))
        assertEquals(
            dataId.toString(),
            metadata.getString(MediaMetadataCompat.METADATA_KEY_MEDIA_URI)
        )
        assertEquals(
            itemId.toString(),
            metadata.getString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID)
        )
    }

    @Test
    fun `empty playlist row omits module title and author attributes`() {
        val metadata = publish(
            TestItem(
                id = itemId,
                track = Track(dataId, "", "", duration),
                properties = TestProperties(
                    mapOf(
                        ModuleAttributes.TITLE to "Module title",
                        ModuleAttributes.AUTHOR to "Module author",
                        ModuleAttributes.COMMENT to "Module comment",
                        ModuleAttributes.SIZE to 4567L,
                    )
                )
            )
        )
        assertEquals("row.mod", metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
        assertNull(metadata.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE))
        assertEquals(
            "Unknown artist",
            metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST)
        )
        assertNull(metadata.getString(ModuleAttributes.TITLE))
        assertNull(metadata.getString(ModuleAttributes.AUTHOR))
        assertEquals("Module comment", metadata.getString(ModuleAttributes.COMMENT))
        assertEquals(4567L, metadata.getLong(ModuleAttributes.SIZE))
    }

    @Test
    fun `live module keeps module metadata and other attributes unchanged`() {
        val metadata = publish(
            TestItem(
                id = dataId.fullLocation,
                track = Track(dataId, "Module title", "Module author", duration),
                properties = TestProperties(
                    mapOf(
                        ModuleAttributes.TITLE to "Module title",
                        ModuleAttributes.AUTHOR to "Module author",
                        ModuleAttributes.COMMENT to "Module comment",
                        ModuleAttributes.PROGRAM to "Module program",
                        ModuleAttributes.STRINGS to "Module strings",
                        ModuleAttributes.CHANNELS_NAMES to "Channel 1\nChannel 2",
                        ModuleAttributes.SIZE to 4567L,
                    )
                )
            )
        )
        assertEquals("Module title", metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
        assertEquals("Module author", metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST))
        assertEquals("Module title", metadata.getString(ModuleAttributes.TITLE))
        assertEquals("Module author", metadata.getString(ModuleAttributes.AUTHOR))
        assertEquals("Module comment", metadata.getString(ModuleAttributes.COMMENT))
        assertEquals("Module program", metadata.getString(ModuleAttributes.PROGRAM))
        assertEquals("Module strings", metadata.getString(ModuleAttributes.STRINGS))
        assertEquals("Channel 1\nChannel 2", metadata.getString(ModuleAttributes.CHANNELS_NAMES))
        assertEquals(4567L, metadata.getLong(ModuleAttributes.SIZE))
        assertEquals(123_000L, metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION))
    }

    @Test
    fun `holds keep playing at zero speed and a new timeline refreshes the same anchor`() {
        val hold = PlaybackSnapshot(
            playbackId = Playback.Id(4),
            state = PlaybackControl.State.PLAYING,
            position = TimeStamp.fromMilliseconds(150),
            timeline = TimelineId(2),
            advances = false,
        )
        val snapshots = MutableStateFlow(hold)
        val session = mock<MediaSessionCompat>()
        val publisher = subscribe(snapshots, session)
        try {
            SystemClock.sleep(1)
            snapshots.value = hold.copy(timeline = TimelineId(3))
            snapshots.value = snapshots.value.copy(advances = true)
            val captor = argumentCaptor<PlaybackStateCompat>()
            verify(session, times(3)).setPlaybackState(captor.capture())
            val states = captor.allValues
            assertEquals(listOf(2, 3, 3), states.map {
                it.extras!!.getInt(PlaybackParameters.KEY_TIMELINE)
            })
            assertEquals(listOf(false, false, true), states.map {
                it.extras!!.getBoolean(PlaybackParameters.KEY_ADVANCES)
            })
            assertEquals(listOf(0f, 0f, 1f), states.map { it.playbackSpeed })
            assertTrue(states.all { it.state == PlaybackStateCompat.STATE_PLAYING })
            assertTrue(states.all { it.position == 150L })
            assertTrue(states.all { it.extras!!.getLong(PlaybackParameters.KEY_PLAYBACK_ID) == 4L })
            assertTrue(states[1].lastPositionUpdateTime > states[0].lastPositionUpdateTime)
        } finally {
            publisher.release()
        }
    }

    @Test
    fun `already subscribed session publishes modes loaded after startup`() {
        val modes = MutableStateFlow(Modes(TrackMode.REGULAR, SequenceMode.ORDERED))
        val session = mock<MediaSessionCompat>()
        val publisher = subscribe(MutableStateFlow(PlaybackSnapshot()), session, modes)
        try {
            verify(session).setShuffleMode(PlaybackStateCompat.SHUFFLE_MODE_NONE)
            verify(session).setRepeatMode(PlaybackStateCompat.REPEAT_MODE_NONE)

            modes.value = Modes(TrackMode.LOOPED, SequenceMode.SHUFFLE)

            verify(session).setShuffleMode(PlaybackStateCompat.SHUFFLE_MODE_ALL)
            verify(session).setRepeatMode(PlaybackStateCompat.REPEAT_MODE_ONE)
        } finally {
            publisher.release()
        }
    }

    private fun subscribe(
        state: MutableStateFlow<PlaybackSnapshot>,
        session: MediaSessionCompat,
        modeState: MutableStateFlow<Modes> =
            MutableStateFlow(Modes(TrackMode.REGULAR, SequenceMode.ORDERED)),
    ) = StatusPublisher.subscribe(
        RuntimeEnvironment.getApplication(),
        mock<PlaybackService> {
            on { snapshots } doReturn state
            on { errors } doReturn emptyFlow()
            on { modes } doReturn modeState
        },
        session,
    )

    private fun publish(item: Item): MediaMetadataCompat {
        val state =
            MutableStateFlow(PlaybackSnapshot(item = item, state = PlaybackControl.State.PLAYING))
        val metadata = AtomicReference<MediaMetadataCompat>()
        val session = mock<MediaSessionCompat> {
            on { setMetadata(any()) } doAnswer {
                metadata.set(it.getArgument(0))
                Unit
            }
        }
        val publisher = subscribe(state, session)
        try {
            return checkNotNull(metadata.get())
        } finally {
            publisher.release()
        }
    }

    private class TestItem(
        override val id: Uri,
        override val track: Track,
        override val properties: PropertiesAccessor,
    ) : Item

    private class TestProperties(private val values: Map<String, Any>) : PropertiesAccessor {
        override fun getProperty(name: String, defVal: Long) = values[name] as? Long ?: defVal

        override fun getProperty(name: String, defVal: String) = values[name] as? String ?: defVal

        override fun getProperty(name: String, defVal: ByteArray?) = defVal
    }
}
