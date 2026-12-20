package app.zxtune.playback.service

import android.os.Bundle
import app.zxtune.Logger
import app.zxtune.Releaseable
import app.zxtune.TimeStamp
import app.zxtune.core.Player
import app.zxtune.core.Properties
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.render
import app.zxtune.preferences.RawPropertiesAdapter
import app.zxtune.preferences.readPropertiesFrom
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.SamplesCount
import app.zxtune.sound.plus
import app.zxtune.utils.getUntyped

internal class RendererSession(internal val player: Player, private val sampleRate: Frequency,) :
    Releaseable {
    private val properties = RawPropertiesAdapter(player)
    private val lifetime = Any()
    private var released = false
    private var capture: CaptureSegment? = null
    private var levels = ByteArray(0)

    fun trackingPosition() = synchronized(lifetime) {
        if (released) null else player.trackPosition
    }

    var position: TimeStamp
        get() = synchronized(lifetime) { player.position }
        set(value) = synchronized(lifetime) {
            player.position = value
            resetAnchor()
            capture = null
        }

    fun setLooped(value: Boolean) = synchronized(lifetime) {
        player.setProperty(Properties.Sound.LOOPED, if (value) 1L else 0L)
    }

    /**
     * Updates [data] using its typed defaults.
     */
    fun readProperties(data: Bundle): Bundle = synchronized(lifetime) {
        data.apply {
            readPropertiesFrom(
                player,
                LOG,
                excludedKeys = setOf(PlaybackParameters.KEY_PLAYBACK_ID)
            )
        }
    }

    /**
     * Writes using the MediaSession per-key conversion and error handling. A true result
     * acknowledges the request.
     */
    fun writeProperties(data: Bundle): Boolean = synchronized(lifetime) {
        for (key in data.keySet()) {
            if (key == PlaybackParameters.KEY_PLAYBACK_ID ||
                key == Properties.Sound.LOOPED) {
                continue
            }
            data.getUntyped(key)?.let { properties.setProperty(key, it) }
        }
        return true
    }

    private var anchor: TimeStamp? = null
    private var loopAnchor = 0L
    private var frames = FramesCount(0)

    fun prime() = synchronized(lifetime) { player.render(EMPTY, 0, 0) > 0 }

    fun render(destination: PcmBuffer.Slice, run: Player.RunId, bands: Int): RenderedPcm? =
        synchronized(lifetime) {
            val previous = capture?.takeIf { it.run == run }
            capture = null
            val samples = player.render(destination)
            if (samples <= SamplesCount(0)) return@synchronized null
            val chunkStart = player.position
            val loop = player.renderedLoop
            val loopChanged = anchor != null && loop != loopAnchor
            if (chunkStart != anchor || loopChanged) {
                anchor = chunkStart
                loopAnchor = loop
                frames = FramesCount(0)
            }
            val start = chunkStart + frames / sampleRate
            val renderedFrames = FramesCount(samples)
            frames += renderedFrames
            val end = chunkStart + frames / sampleRate
            val written = if (bands > 0) analyze(bands) else -1
            val spectrum = if (written >= 0) {
                val segment = previous?.takeUnless { loopChanged } ?: CaptureSegment(run)
                val snapshots = if (written != 0) {
                    listOf(SpectrumSnapshot(renderedFrames.value, levels.copyOf()))
                } else {
                    emptyList()
                }
                CapturedSpectrum(segment, snapshots)
            } else {
                null
            }
            capture = spectrum?.segment
            RenderedPcm(samples, start, end, loopChanged, spectrum)
        }

    private fun analyze(bands: Int): Int {
        if (levels.size != bands) levels = ByteArray(bands)
        return player.analyze(levels).also { check(it == bands || it in -1..0) }
    }

    override fun release() {
        synchronized(lifetime) {
            if (released) return
            released = true
        }
        player.release()
    }

    private fun resetAnchor() {
        anchor = null
        frames = FramesCount(0)
    }

    internal companion object {
        private val LOG = Logger(RendererSession::class.java.name)

        private val EMPTY = ShortArray(0)
    }
}

internal data class RenderedPcm(
    val size: SamplesCount,
    val start: TimeStamp,
    val end: TimeStamp,
    val loopChanged: Boolean,
    val spectrum: CapturedSpectrum?,
)
