package app.zxtune.ui.visualizer

import app.zxtune.playback.PlaybackGeneration

internal sealed interface VisualFrame {
    data object Clear : VisualFrame

    // Owns a snapshot: a slow collector must not see the next Binder read overwrite it.
    class Spectrum(levels: ByteArray, val continuity: Long = 0) : VisualFrame {
        private val bands = levels.copyOf()

        fun copyLevelsTo(target: ByteArray) {
            target.fill(0)
            bands.copyInto(target, endIndex = minOf(bands.size, target.size))
        }
    }

    data class Tracker(val rows: List<String>, val line: Int, val key: PatternKey) : VisualFrame
}

internal data class PatternKey(val generation: PlaybackGeneration, val pattern: Int)
