/**
 *
 * @file
 *
 * @brief Frame-aware PCM playback through AudioTrack
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.device.sound

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.AudioEffect
import android.os.Build
import androidx.annotation.VisibleForTesting
import app.zxtune.Logger
import app.zxtune.sound.CHANNELS_COUNT
import app.zxtune.sound.FrameIndex
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.PcmTarget
import app.zxtune.sound.PlaybackHeadUnwrapper
import app.zxtune.sound.SamplesCount

/**
 * S16 stereo output used by the fixed-source transport. The writer owns start/write/stop and the
 * target is released once.
 */
internal class SoundOutputPcmTarget private constructor(
    private val requestedBuffer: FramesCount,
    private val target: AudioTrack,
    private val effectControl: AudioEffectControl,
) : PcmTarget {
    override val capacityFrames: FramesCount
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            maxOf(requestedBuffer, FramesCount(target.bufferSizeInFrames))
        } else {
            requestedBuffer
        }

    private val bufferSize = capacityFrames
    private val lifetime = Any()
    private val head = PlaybackHeadUnwrapper()
    private var started = false
    private var released = false

    init {
        LOG.d { "Realtime output requested=$requestedBuffer effective=$bufferSize" }
    }

    override val sampleRate: Frequency
        get() = Frequency(target.sampleRate)

    override fun allocateBuffer() = PcmBuffer(bufferSize)

    override fun start(): Unit = synchronized(lifetime) {
        head.reset()
        target.play()
        started = true
        // Anchor at the first post-start raw value so frames consumed before the first read
        // are not lost.
        head.update(target.playbackHeadPosition.toUInt())
    }

    override fun writeSamples(pcm: PcmBuffer.Slice): SamplesCount =
        target.write(pcm.buffer.value, pcm.offset.value, pcm.size.value).let { written ->
            check(written >= 0) { "Failed to write samples: $written" }
            check(written % CHANNELS_COUNT == 0) { "Unaligned write result $written" }
            SamplesCount(written)
        }

    override fun playbackHead(): FrameIndex? = synchronized(lifetime) {
        if (started) head.update(target.playbackHeadPosition.toUInt()) else null
    }

    override fun stop() = synchronized(lifetime) {
        started = false
        target.pause()
        target.flush()
        target.stop()
    }

    override fun release() {
        synchronized(lifetime) {
            if (released) return
            released = true
        }
        try {
            effectControl.release()
        } finally {
            target.release()
        }
    }

    companion object {
        private val LOG = Logger(SoundOutputPcmTarget::class.java.name)

        internal fun nativeSampleRate() = Frequency(nativeRate())

        internal fun create(ctx: Context, sampleRate: Frequency = nativeSampleRate()): PcmTarget {
            val rate = sampleRate.value
            val bufSize = computeBufferSize(rate)
            val target = createTrack(rate, bufSize)
            return SoundOutputPcmTarget(
                FramesCount(bufSize / (CHANNELS_COUNT * Short.SIZE_BYTES)),
                target,
                AudioEffectControl(ctx, target.audioSessionId),
            )
        }

        @VisibleForTesting
        internal fun create(
            ctx: Context,
            target: AudioTrack,
            requestedBuffer: FramesCount
        ): PcmTarget = SoundOutputPcmTarget(
            requestedBuffer,
            target,
            AudioEffectControl(ctx, target.audioSessionId),
        )
    }
}

private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_STEREO
private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
private const val DEFAULT_LATENCY = 160 // minimal is ~55

private fun nativeRate() =
    AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).coerceAtMost(48000)

private fun computeBufferSize(rate: Int): Int {
    val minBufSize = AudioTrack.getMinBufferSize(rate, CHANNEL_OUT, ENCODING)
    val prefBufSize = CHANNELS_COUNT * Short.SIZE_BYTES * (DEFAULT_LATENCY * rate / 1000)
    return maxOf(minBufSize, prefBufSize)
}

private fun createTrack(freqRate: Int, bufSize: Int): AudioTrack = if (Build.VERSION.SDK_INT >=
    Build.VERSION_CODES.M) {
    createAudioTrackBuilder(freqRate, bufSize)
} else {
    @Suppress("DEPRECATION")
    AudioTrack(
        AudioManager.STREAM_MUSIC,
        freqRate,
        CHANNEL_OUT,
        ENCODING,
        bufSize,
        AudioTrack.MODE_STREAM,
    )
}

@TargetApi(Build.VERSION_CODES.M)
private fun createAudioTrackBuilder(freqRate: Int, bufSize: Int): AudioTrack = AudioTrack.Builder()
    .setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    )
    .setAudioFormat(
        AudioFormat.Builder()
            .setSampleRate(freqRate)
            .setChannelMask(CHANNEL_OUT)
            .setEncoding(ENCODING)
            .build()
    )
    .setBufferSizeInBytes(bufSize)
    .setTransferMode(AudioTrack.MODE_STREAM)
    .build()

private class AudioEffectControl(private val ctx: Context, private val sessionId: Int) {

    init {
        send(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
    }

    fun release() = send(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)

    private fun send(action: String) {
        val intent = Intent(action).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
        }
        ctx.sendBroadcast(intent)
    }
}
