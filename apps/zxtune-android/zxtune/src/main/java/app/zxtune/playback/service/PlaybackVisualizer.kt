package app.zxtune.playback.service

import app.zxtune.core.Player
import app.zxtune.playback.PlayableItem
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer

internal class PlaybackVisualizer : Visualizer {
    private class Source(
        val generation: TrackingState.Generation,
        val item: PlayableItem,
        val player: Player
    )

    @Volatile
    private var current: Source? = null
    private var generation = 0

    // PlaybackServiceLocal serializes source changes with holder installation and release.
    fun setSource(item: PlayableItem, player: Player) {
        current = Source(TrackingState.Generation(++generation), item, player)
    }

    fun clearSource() {
        current = null
    }

    override fun getSpectrum(levels: ByteArray) {
        val source = current ?: return levels.fill(0)
        source.player.analyze(levels)
        if (current !== source) levels.fill(0)
    }

    override fun getTrackingState(): TrackingState? {
        val source = current ?: return null
        val position = source.player.trackPosition ?: return null
        return if (current === source) TrackingState(source.generation, position) else null
    }

    override fun getPatternPresentation(
        generation: TrackingState.Generation,
        pattern: Int
    ): String? {
        val source = current?.takeIf { it.generation == generation } ?: return null
        if (source.player.trackPosition == null) return null
        val text = source.item.getPatternPresentation(pattern) ?: return null
        if (current !== source) return null
        // Leave room in Binder's shared transaction buffer for concurrent requests.
        return if (text.length <= MAX_PATTERN_LENGTH) text else ""
    }

    private companion object {
        const val MAX_PATTERN_LENGTH = 64 * 1024
    }
}
