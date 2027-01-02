/**
 * @file
 * @brief Seek control view logic
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.ui

import android.os.Bundle
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.zxtune.MainService
import app.zxtune.R
import app.zxtune.TimeStamp
import app.zxtune.device.media.MediaModel
import app.zxtune.device.media.SeekPosition
import app.zxtune.device.media.toMediaTime
import app.zxtune.ui.utils.whenLifecycleStarted
import kotlinx.coroutines.launch

class SeekControlFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ) = container?.let { inflater.inflate(R.layout.position, it, false) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) =
        MediaModel.of(requireActivity()).run {
            val position = PositionControl(view)
            val looping = RepeatModeControl(view)

            viewLifecycleOwner.whenLifecycleStarted {
                launch {
                    repeatMode.collect { (controller, mode) ->
                        looping.bindController(controller, mode)
                    }
                }
                launch {
                    seekPosition.collect(position::update)
                }
            }
        }

    internal class PositionControl(view: View) {
        private enum class Drag { IDLE, TRACKING, STALE }

        private val currentTime = view.findViewById<TextView>(R.id.position_time)
        private val currentPosition = view.findViewById<SeekBar>(R.id.position_seek)
        private val totalTime = view.findViewById<TextView>(R.id.position_duration)
        private var displayed: SeekPosition? = null
        private var drag = Drag.IDLE

        init {
            update(null)
            currentPosition.setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    if (fromUser && drag != Drag.STALE) {
                        displayed?.controller?.transportControls?.seekTo(
                            fromSeekBarItem(progress).toMediaTime()
                        )
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    drag = if (displayed != null) Drag.TRACKING else Drag.STALE
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val stale = drag == Drag.STALE
                    drag = Drag.IDLE
                    if (stale) update(displayed) else updateEnabled()
                }
            })
        }

        fun update(seek: SeekPosition?) {
            val previous = displayed
            if (drag == Drag.TRACKING &&
                (previous?.controller !== seek?.controller ||
                    previous?.playbackId != seek?.playbackId)
            ) {
                drag = Drag.STALE
            }
            displayed = seek
            updateEnabled()
            if (seek != null) {
                currentPosition.max = seek.duration.toSeekBarItem()
                currentPosition.progress = seek.position.toSeekBarItem()
                totalTime.text = seek.duration.toString()
                currentTime.text = seek.position.toString()
            } else {
                currentPosition.max = 0
                currentPosition.progress = 0
                totalTime.setText(R.string.stub_time)
                currentTime.setText(R.string.stub_time)
            }
        }

        private fun updateEnabled() {
            // A disabled SeekBar drops touch-up instead of ending the drag.
            currentPosition.isEnabled = displayed != null || drag != Drag.IDLE
        }
    }

    private class RepeatModeControl(view: View) {
        private val button = view.findViewById<View>(R.id.controls_track_mode)

        init {
            bindController(null)
        }

        fun bindController(
            controller: MediaControllerCompat?,
            mode: Int = PlaybackStateCompat.REPEAT_MODE_INVALID,
        ) {
            button.isEnabled = mode != PlaybackStateCompat.REPEAT_MODE_INVALID
            button.isActivated = mode == PlaybackStateCompat.REPEAT_MODE_ONE
            button.setOnClickListener(controller?.transportControls?.let { transport ->
                { transport.sendCustomAction(MainService.CUSTOM_ACTION_TOGGLE_TRACK_LOOP, null) }
            })
        }
    }
}

private fun TimeStamp.toSeekBarItem() = toSeconds().toInt()
private fun fromSeekBarItem(pos: Int) = TimeStamp.fromSeconds(pos.toLong())
