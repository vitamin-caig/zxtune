package app.zxtune.ui

import android.os.Bundle
import android.support.v4.media.session.PlaybackStateCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import app.zxtune.R
import app.zxtune.coverart.withFadeout
import app.zxtune.device.media.MediaModel
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.TrackingState
import app.zxtune.playback.service.Playback
import app.zxtune.ui.utils.whenLifecycleStarted
import app.zxtune.ui.visualizer.SpectrumAnalyzerView
import app.zxtune.ui.visualizer.TrackerPatternView
import app.zxtune.ui.visualizer.VisualFrame
import app.zxtune.ui.visualizer.VisualizerMode
import app.zxtune.ui.visualizer.VisualizerModeModel
import app.zxtune.ui.visualizer.VisualizerPoller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

class VisualizerFragment : Fragment() {
    private val tabVisible = MutableStateFlow(true)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ) = container?.let {
        inflater.inflate(R.layout.visualizer, it, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) =
        MediaModel.of(requireActivity()).run {
            val spectrum = view.findViewById<SpectrumAnalyzerView>(R.id.spectrum)
            val pattern = view.findViewById<TrackerPatternView>(R.id.tracker_pattern)
            spectrum.bindLifecycle(viewLifecycleOwner)
            pattern.bindLifecycle(viewLifecycleOwner)
            val modes = ViewModelProvider(requireActivity())[VisualizerModeModel::class.java]
            view.setOnClickListener { modes.selectNext() }
            val poller = VisualizerPoller(spectrum.spectrumCapacity)
            fun render(frame: VisualFrame) {
                (frame as? VisualFrame.Spectrum)?.let(spectrum::render) ?: spectrum.hide()
                (frame as? VisualFrame.Tracker)?.let(pattern::render) ?: pattern.hide()
            }
            viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    // The frame collector is being cancelled and cannot render the Clear frame.
                    render(VisualFrame.Clear)
                }
            })
            // A blocking Binder read can delay restarting this collector, not the rest of the UI.
            viewLifecycleOwner.whenLifecycleStarted {
                val requests = combine(
                    visualizer,
                    playbackState,
                    modes.mode.filterNotNull(),
                    tabVisible,
                ) { source, playback, mode, visible ->
                    val state = playback?.state
                    val stopped = state == PlaybackStateCompat.STATE_STOPPED
                    val displayMode = if (visible &&
                        (stopped || state == PlaybackStateCompat.STATE_PLAYING)
                    ) {
                        mode
                    } else {
                        VisualizerMode.OFF
                    }
                    VisualizerPoller.Request(
                        source,
                        displayMode,
                        playback?.extras?.getLong(PlaybackParameters.KEY_PLAYBACK_ID)
                            ?.let(Playback.Id::decode)
                            ?.let { TrackingState.Generation(it.value) },
                        stopped = stopped,
                    )
                }
                poller.frames(requests).collect(::render)
            }
            viewLifecycleOwner.whenLifecycleStarted {
                launch {
                    modes.mode.filterNotNull().collect {
                        view.contentDescription = it.label
                    }
                }
                launch {
                    val imageView = view.findViewById<ImageView>(R.id.coverart)
                    coverArt.collectIndexed { idx, src ->
                        if (0 == idx) {
                            src.applyTo(imageView)
                        } else {
                            imageView.withFadeout {
                                src.applyTo(it)
                            }
                        }
                    }
                }
            }
        }

    fun setIsVisible(isVisible: Boolean) {
        tabVisible.value = isVisible
    }
}
