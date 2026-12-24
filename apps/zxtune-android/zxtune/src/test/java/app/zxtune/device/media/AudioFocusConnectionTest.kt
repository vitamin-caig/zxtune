package app.zxtune.device.media

import android.content.Context
import android.media.AudioManager
import android.os.Build
import app.zxtune.playback.PlaybackControl
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.PlaybackSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val FOCUS_REQUEST_SDK = Build.VERSION_CODES.O

@RunWith(RobolectricTestRunner::class)
class AudioFocusConnectionTest {

    private val snapshots = MutableStateFlow(PlaybackSnapshot())
    private val ctrl = mock<PlaybackControl> {
        on { play() } doAnswer {
            snapshots.value = snapshots.value.copy(state = PlaybackControl.State.PLAYING)
        }
        on { stop() } doAnswer {
            snapshots.value = snapshots.value.copy(state = PlaybackControl.State.STOPPED)
        }
    }
    private val service = mock<PlaybackService> {
        on { snapshots } doReturn this@AudioFocusConnectionTest.snapshots
        on { playbackControl } doReturn ctrl
    }

    @Before
    fun setUp() {
        snapshots.value = PlaybackSnapshot()
    }

    @After
    fun tearDown() {
        verifyNoMoreInteractions(ctrl, service)
    }

    private fun createManager(response: Int): AudioManager =
        (RuntimeEnvironment.getApplication().getSystemService(
            Context.AUDIO_SERVICE
        ) as AudioManager)
            .also { shadowOf(it).setNextFocusRequestResponse(response) }

    @Test
    @Config(sdk = [FOCUS_REQUEST_SDK - 1, FOCUS_REQUEST_SDK])
    fun `regular workflow`() {
        val manager = createManager(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        with(AudioFocusConnection(manager, service, Dispatchers.Unconfined)) {
            // part1
            ctrl.play()
            val focusListener = shadowOf(manager).lastAudioFocusRequest.listener
            focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            ctrl.stop()
            // part2
            ctrl.play()
            focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            ctrl.play()
            ctrl.stop()
            // final
            release()
        }

        inOrder(ctrl, service) {
            // init
            verify(service).playbackControl
            verify(service).snapshots
            // part1
            verify(ctrl).play()
            verify(ctrl).stop() // loss
            verify(ctrl).play() // gain
            verify(ctrl).stop()
            // part2
            verify(ctrl).play()
            verify(ctrl).stop() // loss
            verify(ctrl).play()
            verify(ctrl).stop()
        }
        val lastRequest = shadowOf(manager).lastAudioFocusRequest
        assertNotNull(lastRequest.listener)
        if (Build.VERSION.SDK_INT >= FOCUS_REQUEST_SDK) {
            val frameworkRequest = lastRequest.audioFocusRequest
            assertNotNull(frameworkRequest)
            assertSame(frameworkRequest, shadowOf(manager).lastAbandonedAudioFocusRequest)
        } else {
            assertNull(lastRequest.audioFocusRequest)
            assertSame(lastRequest.listener, shadowOf(manager).lastAbandonedAudioFocusListener)
        }
    }

    @Test
    @Config(sdk = [FOCUS_REQUEST_SDK - 1, FOCUS_REQUEST_SDK])
    fun `no focus gain`() {
        val manager = createManager(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        with(AudioFocusConnection(manager, service, Dispatchers.Unconfined)) {
            // part1
            ctrl.play()
            // final
            release()
        }
        inOrder(ctrl, service) {
            // init
            verify(service).playbackControl
            verify(service).snapshots
            // part1
            verify(ctrl).play()
            verify(ctrl).stop() // failed to gain
        }
        // focus request was still attempted regardless of the result
        assertNotNull(shadowOf(manager).lastAudioFocusRequest)
    }
}
