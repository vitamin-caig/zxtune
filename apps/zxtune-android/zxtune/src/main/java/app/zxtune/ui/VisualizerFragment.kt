package app.zxtune.ui

import android.os.Bundle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import app.zxtune.R
import app.zxtune.coverart.withFadeout
import app.zxtune.device.media.MediaModel
import app.zxtune.ui.utils.whenLifecycleStarted
import app.zxtune.ui.visualizer.DisplayVisualizer
import app.zxtune.ui.visualizer.SpectrumAnalyzerView
import app.zxtune.ui.visualizer.TrackerPatternView
import app.zxtune.ui.visualizer.VisualFrame
import app.zxtune.ui.visualizer.VisualizerMode
import app.zxtune.ui.visualizer.VisualizerModeModel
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
            val display = DisplayVisualizer(
                viewLifecycleOwner.lifecycleScope,
                spectrum.spectrumCapacity,
            )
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
            viewLifecycleOwner.whenLifecycleStarted {
                launch {
                    display.display.collect(::render)
                }
                launch {
                    modes.mode.filterNotNull().collect {
                        view.contentDescription = it.label
                    }
                }
                launch {
                    try {
                        combine(
                            visualizer,
                            playbackState,
                            metadata,
                            modes.mode.filterNotNull(),
                            tabVisible,
                        ) {
                                source,
                                playback,
                                item,
                                mode,
                                visible
                            ->
                            val effectiveMode = if (visible &&
                                playback?.state == PlaybackStateCompat.STATE_PLAYING
                            ) {
                                mode
                            } else {
                                VisualizerMode.OFF
                            }
                            DisplayVisualizer.Request(
                                source,
                                effectiveMode,
                                item?.getString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID),
                            )
                        }.collect(display::select)
                    } finally {
                        // Stop on Main before repeatOnLifecycle can start a new collection.
                        display.stop()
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
