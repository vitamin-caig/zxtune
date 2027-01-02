package app.zxtune.device.media

import android.os.Bundle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.service.Playback
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaModelTest {
    @Test
    fun `only advancing timelines tick after emitting their anchor`() = runTest {
        val controller = mock<MediaControllerCompat>()
        val metadata = metadata(1, 8000)
        val states = MutableStateFlow(ControllerState(controller, state(1, 500), metadata))
        val seen = collectPositions(states)
        runCurrent()
        assertEquals(listOf(500L), seen.offsets())
        advanceTimeBy(2000)
        runCurrent()
        assertEquals(listOf(500L), seen.offsets())

        states.value = states.value.copy(state = state(1, 600, advances = true, updatedAt = 2000))
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf(500L, 600L, 1600L), seen.offsets())

        states.value = states.value.copy(
            state = state(1, 600, advances = true, timeline = 2, updatedAt = 3000)
        )
        runCurrent()
        assertEquals(listOf(500L, 600L, 1600L, 600L), seen.offsets())
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1600L, seen.offsets().last())
    }

    @Test
    fun `a new collector starts at the current interpolated position`() = runTest {
        val ctrl = mock<MediaControllerCompat>()
        val states = MutableStateFlow(
            ControllerState(ctrl, state(1, 600, advances = true), metadata(1, 8000))
        )
        advanceTimeBy(4000)
        val seen = collectPositions(states)
        runCurrent()

        assertEquals(listOf(4600L), seen.offsets())
    }

    @Test
    fun `either callback order pairs duration and position by occurrence not URI`() = runTest {
        val ctrl = mock<MediaControllerCompat>()
        val states = MutableStateFlow(ControllerState(ctrl, state(1, 100), metadata(1, 1000)))
        val seen = collectPositions(states)
        runCurrent()

        states.value = states.value.copy(metadata = metadata(2, 2000))
        runCurrent()
        assertNull(seen.last())
        states.value = states.value.copy(state = state(2, 200))
        runCurrent()

        states.value = states.value.copy(state = state(3, 300))
        runCurrent()
        assertNull(seen.last())
        states.value = states.value.copy(metadata = metadata(3, 3000))
        runCurrent()
        assertEquals(listOf(100L, null, 200L, null, 300L), seen.offsets())
        assertEquals(
            listOf(1000L, null, 2000L, null, 3000L),
            seen.map { it?.duration?.toMilliseconds() }
        )
    }

    @Test
    fun `compat readiness refreshes extras and retired controller callbacks cannot update seek`() =
        runTest {
            var firstState = state(null, 100)
            val first = mock<MediaControllerCompat> {
                on { playbackState } doAnswer { firstState }
                on { metadata } doAnswer { metadata(1, 1000) }
            }
            val second = mock<MediaControllerCompat> {
                on { playbackState } doAnswer { state(1, 200, timeline = null, advances = true) }
                on { metadata } doAnswer { metadata(1, 2000) }
            }
            val controllers = MutableStateFlow<MediaControllerCompat?>(first)
            val seen = collectPositions(observeControllers(controllers))
            runCurrent()
            assertEquals(listOf(null), seen.offsets())
            val callback = argumentCaptor<MediaControllerCompat.Callback>()
            verify(first).registerCallback(callback.capture())

            firstState = state(1, 100)
            callback.lastValue.onSessionReady()
            runCurrent()
            assertEquals(100L, seen.offsets().last())

            controllers.value = null
            runCurrent()
            assertNull(seen.last())
            controllers.value = second
            runCurrent()
            callback.lastValue.onPlaybackStateChanged(state(1, 999))
            callback.lastValue.onMetadataChanged(metadata(1, 9999))
            advanceTimeBy(2000)
            runCurrent()

            assertEquals(listOf(null, 100L, null, 200L), seen.offsets())
            assertSame(second, seen.last()?.controller)
            assertEquals(2000L, seen.last()?.duration?.toMilliseconds())
            verify(first).unregisterCallback(callback.lastValue)
        }

    @Test
    fun `mode callbacks update the current controller without rebinding it`() = runTest {
        val controller = mock<MediaControllerCompat> {
            on { shuffleMode } doReturn PlaybackStateCompat.SHUFFLE_MODE_NONE
            on { repeatMode } doReturn PlaybackStateCompat.REPEAT_MODE_NONE
        }
        val controllers = MutableStateFlow<MediaControllerCompat?>(controller)
        val seen = mutableListOf<ControllerState>()
        backgroundScope.launch { observeControllers(controllers).collect { seen += it } }
        runCurrent()
        assertEquals(PlaybackStateCompat.SHUFFLE_MODE_NONE, seen.last().shuffleMode)
        assertEquals(PlaybackStateCompat.REPEAT_MODE_NONE, seen.last().repeatMode)

        val callback = argumentCaptor<MediaControllerCompat.Callback>()
        verify(controller).registerCallback(callback.capture())
        callback.lastValue.onShuffleModeChanged(PlaybackStateCompat.SHUFFLE_MODE_ALL)
        callback.lastValue.onRepeatModeChanged(PlaybackStateCompat.REPEAT_MODE_ONE)
        runCurrent()
        assertSame(controller, seen.last().controller)
        assertEquals(PlaybackStateCompat.SHUFFLE_MODE_ALL, seen.last().shuffleMode)
        assertEquals(PlaybackStateCompat.REPEAT_MODE_ONE, seen.last().repeatMode)

        controllers.value = null
        runCurrent()
        verify(controller).unregisterCallback(callback.lastValue)
        assertEquals(ControllerState(), seen.last())
    }

    @Test
    fun `equal invalid wire ids do not form a seek projection`() = runTest {
        val ctrl = mock<MediaControllerCompat>()
        val invalid = 0x1_0000_0001L
        val states = MutableStateFlow(
            ControllerState(ctrl, state(invalid, 100), metadata(invalid, 1000))
        )
        val seen = collectPositions(states)
        runCurrent()
        assertEquals(listOf(null), seen)

        states.value = ControllerState(ctrl, state(1, 100), metadata(invalid, 1000))
        runCurrent()
        assertEquals(listOf(null), seen)

        states.value = states.value.copy(metadata = metadata(1, 1000))
        runCurrent()
        assertEquals(Playback.Id(1), seen.last()?.playbackId)
    }

    private fun TestScope.collectPositions(states: Flow<ControllerState>) =
        mutableListOf<SeekPosition?>().also { seen ->
            backgroundScope.launch {
                seekPositions(states) { testScheduler.currentTime }.collect { seen += it }
            }
        }

    private fun List<SeekPosition?>.offsets() = map { it?.position?.toMilliseconds() }

    private fun state(
        id: Long?,
        position: Long,
        advances: Boolean = false,
        timeline: Int? = 1,
        updatedAt: Long = 0,
    ): PlaybackStateCompat = PlaybackStateCompat.Builder()
        .setState(PlaybackStateCompat.STATE_PLAYING, position, 1f, updatedAt)
        .apply {
            if (id != null) {
                setExtras(Bundle().apply {
                    putLong(PlaybackParameters.KEY_PLAYBACK_ID, id)
                    if (timeline != null) putInt(PlaybackParameters.KEY_TIMELINE, timeline)
                    putBoolean(PlaybackParameters.KEY_ADVANCES, advances)
                })
            }
        }.build()

    private fun metadata(id: Long, duration: Long): MediaMetadataCompat =
        MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, "test://same-uri")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
            .putLong(PlaybackParameters.KEY_PLAYBACK_ID, id)
            .build()
}
