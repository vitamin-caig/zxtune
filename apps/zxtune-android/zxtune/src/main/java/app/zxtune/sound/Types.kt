package app.zxtune.sound

import app.zxtune.TimeStamp

internal const val CHANNELS_COUNT = 2

/** Sample rate in Hz. */
@JvmInline
value class Frequency(internal val value: Int)

@JvmInline
internal value class FrameIndex(val value: Long)

@JvmInline
internal value class FramesCount(val value: Int) : Comparable<FramesCount> {
    val samples: SamplesCount get() = SamplesCount(value * CHANNELS_COUNT)

    override fun compareTo(other: FramesCount) = value.compareTo(other.value)

    override fun toString() = "$value frames"

    operator fun plus(other: FramesCount) = FramesCount(value + other.value)

    operator fun div(rate: Frequency) =
        TimeStamp.fromMilliseconds(value.toLong() * 1_000 / rate.value)

    companion object {
        operator fun invoke(samples: SamplesCount) = FramesCount(samples.value / CHANNELS_COUNT)
    }
}

internal operator fun TimeStamp.plus(other: TimeStamp) =
    TimeStamp.fromMilliseconds(toMilliseconds() + other.toMilliseconds())

@JvmInline
internal value class SampleOffset(val value: Int)

@JvmInline
internal value class SamplesCount(val value: Int) : Comparable<SamplesCount> {
    override fun compareTo(other: SamplesCount) = value.compareTo(other.value)

    operator fun plus(other: SamplesCount) = SamplesCount(value + other.value)

    operator fun minus(other: SamplesCount) = SamplesCount(value - other.value)

    fun toOffset() = SampleOffset(value)
}

@JvmInline
internal value class PcmBuffer(val value: ShortArray) {
    constructor(size: FramesCount) : this(ShortArray(size.samples.value))

    val size: SamplesCount get() = SamplesCount(value.size)

    /** A frame-aligned range of interleaved stereo samples. Does not copy or own the buffer. */
    data class Slice(val buffer: PcmBuffer, val offset: SampleOffset, val size: SamplesCount) {
        init {
            val start = offset.value
            val count = size.value
            val capacity = buffer.value.size
            require(
                start in 0..capacity && count in 0..(capacity - start) &&
                    start % CHANNELS_COUNT == 0 && count % CHANNELS_COUNT == 0,
            ) {
                "Invalid PCM offset $start and size $count for $capacity samples"
            }
        }

        fun copyBuffer() = PcmBuffer(buffer.value.copyOfRange(
            offset.value,
            offset.value + size.value
        ))

        fun copyTo(destination: Slice) {
            require(size <= destination.size)
            buffer.value.copyInto(
                destination.buffer.value,
                destination.offset.value,
                offset.value,
                offset.value + size.value,
            )
        }
    }
}
