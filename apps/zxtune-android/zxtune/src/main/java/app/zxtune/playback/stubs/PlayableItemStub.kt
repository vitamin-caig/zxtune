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

object PlayableItemStub : ItemStub(), PlayableItem {
    override fun createPlayer(samplerate: Int): Player =
        throw IllegalStateException("Should not be called")

    override fun release() {}

    override fun getProperty(name: String, defVal: Long) = defVal

    override fun getProperty(name: String, defVal: String) = defVal

    override fun getProperty(name: String, defVal: ByteArray?) = defVal

    // TODO: remove
    @JvmStatic
    fun instance() = PlayableItemStub
}
