package app.zxtune.ui

import android.support.v4.media.session.MediaControllerCompat
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.zxtune.R
import app.zxtune.TimeStamp
import app.zxtune.device.media.SeekPosition
import app.zxtune.playback.service.Playback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SeekControlFragmentTest {
    @Test
    fun `a drag stays valid across position updates but not across occurrences`() {
        val (view, touch) = control()
        val transport = mock<MediaControllerCompat.TransportControls>()
        val first = projection(transport)
        view.update(first)
        touch.onStartTrackingTouch(null)

        view.update(first.copy(position = TimeStamp.fromSeconds(2)))
        touch.onProgressChanged(null, 3, true)
        verify(transport).seekTo(3000)

        view.update(first.copy(playbackId = Playback.Id(2)))
        touch.onProgressChanged(null, 4, true)
        verifyNoMoreInteractions(transport)

        touch.onStopTrackingTouch(null)
        touch.onProgressChanged(null, 5, true)
        verify(transport).seekTo(5000)
    }

    @Test
    fun `a replacement controller with the same ID needs a new drag`() {
        val (view, touch) = control()
        val oldTransport = mock<MediaControllerCompat.TransportControls>()
        val newTransport = mock<MediaControllerCompat.TransportControls>()
        view.update(projection(oldTransport))
        touch.onStartTrackingTouch(null)

        view.update(projection(newTransport))
        touch.onProgressChanged(null, 3, true)
        verifyNoInteractions(oldTransport, newTransport)

        touch.onStopTrackingTouch(null)
        touch.onStartTrackingTouch(null)
        touch.onProgressChanged(null, 4, true)
        verify(newTransport).seekTo(4000)
    }

    @Test
    fun `releasing a stale drag restores the replacement position without seeking`() {
        val context = RuntimeEnvironment.getApplication()
        val seek = SeekBar(context).apply { id = R.id.position_seek }
        val root = LinearLayout(context).apply {
            addView(seek)
            addView(TextView(context).apply { id = R.id.position_time })
            addView(TextView(context).apply { id = R.id.position_duration })
        }
        seek.layout(0, 0, 100, 40)
        val view = SeekControlFragment.PositionControl(root)
        val oldTransport = mock<MediaControllerCompat.TransportControls>()
        val newTransport = mock<MediaControllerCompat.TransportControls>()
        view.update(projection(oldTransport))
        seek.touch(MotionEvent.ACTION_DOWN)
        view.update(projection(newTransport).copy(position = TimeStamp.fromSeconds(2)))

        seek.touch(MotionEvent.ACTION_UP)

        assertEquals(2, seek.progress)
        verifyNoInteractions(newTransport)
    }

    @Test
    fun `losing the projection mid-drag does not block later keyboard seeks`() {
        val context = RuntimeEnvironment.getApplication()
        val seek = SeekBar(context).apply { id = R.id.position_seek }
        val root = LinearLayout(context).apply {
            addView(seek)
            addView(TextView(context).apply { id = R.id.position_time })
            addView(TextView(context).apply { id = R.id.position_duration })
        }
        seek.layout(0, 0, 100, 40)
        val view = SeekControlFragment.PositionControl(root)
        val transport = mock<MediaControllerCompat.TransportControls>()
        val item = projection(transport)
        view.update(item)

        seek.touch(MotionEvent.ACTION_DOWN)
        verify(transport).seekTo(5000)
        view.update(null)
        seek.touch(MotionEvent.ACTION_UP)
        assertFalse(seek.isEnabled)
        verifyNoMoreInteractions(transport)

        view.update(item.copy(playbackId = Playback.Id(2)))
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(seek.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
        verify(transport).seekTo(1000)
    }

    private fun SeekBar.touch(action: Int) {
        val event = MotionEvent.obtain(0, 0, action, 50f, 20f, 0)
        try {
            onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun control() = run {
        val seek = mock<SeekBar>()
        val text = mock<TextView>()
        val root = mock<View> {
            on { findViewById<SeekBar>(R.id.position_seek) } doReturn seek
            on { findViewById<TextView>(R.id.position_time) } doReturn text
            on { findViewById<TextView>(R.id.position_duration) } doReturn text
        }
        val control = SeekControlFragment.PositionControl(root)
        val listener = argumentCaptor<SeekBar.OnSeekBarChangeListener>()
        verify(seek).setOnSeekBarChangeListener(listener.capture())
        control to listener.firstValue
    }

    private fun projection(transport: MediaControllerCompat.TransportControls) = SeekPosition(
        mock<MediaControllerCompat> { on { transportControls } doReturn transport },
        Playback.Id(1),
        TimeStamp.fromSeconds(10),
        TimeStamp.EMPTY,
    )
}
