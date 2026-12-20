package app.zxtune.playback

import app.zxtune.core.Module
import app.zxtune.core.Player
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.SamplesCount

internal fun Module.createPlayer(rate: Frequency) = createPlayer(rate.value)

internal fun Player.render(destination: PcmBuffer.Slice) = SamplesCount(
    render(destination.buffer.value, destination.offset.value, destination.size.value),
)
