/**
 *
 * @file
 *
 * @brief Stub singleton implementation of Item
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback.stubs

import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.PropertiesAccessor
import app.zxtune.playback.Item
import app.zxtune.playback.Track

open class ItemStub : Item {
    override val id: Uri
        get() = Uri.EMPTY

    override val track: Track
        get() = Track(Identifier.EMPTY, "", "", TimeStamp.EMPTY)

    override val properties: PropertiesAccessor
        get() = EmptyPropertiesAccessor
}

internal object EmptyPropertiesAccessor : PropertiesAccessor {
    override fun getProperty(name: String, defVal: Long) = defVal

    override fun getProperty(name: String, defVal: String) = defVal

    override fun getProperty(name: String, defVal: ByteArray?) = defVal
}
