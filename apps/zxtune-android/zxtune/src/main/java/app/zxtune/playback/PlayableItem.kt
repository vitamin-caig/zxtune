/**
 *
 * @file
 *
 * @brief Playback item extension describing playable capabilities
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

import app.zxtune.Releaseable
import app.zxtune.core.Player
import app.zxtune.core.PropertiesAccessor

interface PlayableItem :
    Item,
    PropertiesAccessor,
    Releaseable {
    /**
     * Creates a renderer for this item.
     *
     * @throws RuntimeException in case of error
     */
    fun createPlayer(samplerate: Int): Player
}
