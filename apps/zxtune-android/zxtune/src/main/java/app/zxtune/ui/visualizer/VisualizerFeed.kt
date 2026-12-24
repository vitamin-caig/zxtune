package app.zxtune.ui.visualizer

internal interface VisualizerFeed {
    /** Fills [levels] with logarithmic spectrum levels (0..100), lowest frequency first. Main-safe. */
    suspend fun getSpectrum(levels: ByteArray): Result<Unit>

    /**
     * Returns the current view, or waits for visible content to change if [after] matches.
     * A successful null means no view is currently available. Main-safe.
     */
    suspend fun getTrack(after: TrackView.Token? = null): Result<TrackView?>
}

/** Visible rows and the zero-based index of the highlighted row. */
internal data class TrackView(val token: Token, val presentation: List<String>, val position: Int) {
    @JvmInline
    value class Token internal constructor(private val value: Int)
}
