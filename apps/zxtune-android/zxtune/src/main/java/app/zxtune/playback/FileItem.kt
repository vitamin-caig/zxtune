package app.zxtune.playback

import android.net.Uri
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.ModuleAttributes
import app.zxtune.sound.Frequency

internal class FileItem(location: Identifier, private val module: Module) : PlayableItem {
    override fun getPatternPresentation(pattern: Int) = module.getPatternPresentation(pattern)

    override val id: Uri
    override val track: Track

    init {
        try {
            id = location.fullLocation
            track = Track(
                location,
                module.getProperty(ModuleAttributes.TITLE, ""),
                module.getProperty(ModuleAttributes.AUTHOR, ""),
                module.duration
            )
        } catch (e: Throwable) {
            module.release()
            throw e
        }
    }

    override val properties get() = module
    override fun createPlayer(samplerate: Frequency) = module.createPlayer(samplerate)
    override fun release() = module.release()
}
