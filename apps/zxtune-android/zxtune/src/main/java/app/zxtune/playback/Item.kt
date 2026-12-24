/**
 * @file
 * @brief Playback item view
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback

import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.PropertiesAccessor

/**
 * Metadata snapshot that lets callers identify and display a track without holding an Engine Module.
 */
data class Track(
    val dataId: Identifier,
    val title: String,
    val author: String,
    val duration: TimeStamp,
)

interface ItemRef {
    val id: Uri
    val dataId: Identifier
}

interface Item {
    /**
     * @return Unique item identifier - may be equal to dataId in case of plain file playback
     */
    val id: Uri

    val track: Track

    /**
     * @return Effective properties borrowed from the backing item; empty for stubs
     */
    val properties: PropertiesAccessor
}

internal fun Item.detached(): Item = DetachedItem(
    id,
    track,
    SnapshotProperties(properties),
)

private class DetachedItem(
    override val id: Uri,
    override val track: Track,
    override val properties: PropertiesAccessor,
) : Item

private class SnapshotProperties(source: PropertiesAccessor,) : PropertiesAccessor {
    private val values = buildMap<String, Any> {
        for (name in STRING_ATTRIBUTES) {
            put(name, source.getProperty(name, ""))
        }
        put(ModuleAttributes.SIZE, source.getProperty(ModuleAttributes.SIZE, 0L))
    }

    override fun getProperty(name: String, defVal: Long) = values[name] as? Long ?: defVal

    override fun getProperty(name: String, defVal: String) = values[name] as? String ?: defVal

    override fun getProperty(name: String, defVal: ByteArray?) = defVal

    companion object {
        private val STRING_ATTRIBUTES = arrayOf(
            ModuleAttributes.TITLE,
            ModuleAttributes.AUTHOR,
            ModuleAttributes.COMMENT,
            ModuleAttributes.PROGRAM,
            ModuleAttributes.STRINGS,
            ModuleAttributes.CHANNELS_NAMES,
        )
    }
}
