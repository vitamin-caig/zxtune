/**
 *
 * @file
 *
 * @brief Stub singleton implementation of PlayableItem
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.stubs

import app.zxtune.core.Player
import app.zxtune.playback.PlayableItem
import app.zxtune.sound.Frequency

object PlayableItemStub : ItemStub(), PlayableItem {
    override fun createPlayer(samplerate: Frequency): Player =
        throw IllegalStateException("Should not be called")

    override fun release() {}

    // TODO: remove
    @JvmStatic
    fun instance() = PlayableItemStub
}
