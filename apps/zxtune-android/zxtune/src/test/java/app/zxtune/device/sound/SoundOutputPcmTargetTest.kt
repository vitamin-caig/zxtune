package app.zxtune.device.sound

import android.content.Context
import android.media.AudioTrack
import android.media.audiofx.AudioEffect
import app.zxtune.assertThrows
import app.zxtune.sound.FramesCount
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SoundOutputPcmTargetTest {
    @Test
    fun `release closes the track once even if the effect broadcast fails`() {
        val context = mock<Context> {
            on {
                sendBroadcast(argThat {
                    action == AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION
                })
            } doThrow SecurityException("Broadcast denied")
        }
        val track = mock<AudioTrack>()
        val output = SoundOutputPcmTarget.create(context, track, FramesCount(4))

        assertThrows<SecurityException> { output.release() }
        verify(track).release()
        output.release()

        verify(track).release()
    }
}
