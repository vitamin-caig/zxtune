package app.zxtune.fs.provider

import android.content.ContentResolver
import android.net.Uri
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsArchive
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsFile
import app.zxtune.fs.VfsObject
import app.zxtune.fs.feed
import app.zxtune.fs.icon
import app.zxtune.fs.iconUri

internal class SchemaSource {
    fun resolved(obj: VfsObject) = when (obj) {
        is VfsDir -> obj.toDirectoryRow()

        is VfsFile -> obj.toFileRow(
            type = getFileType(VfsArchive.getModulesCount(arrayOf(obj.uri)).first(), obj)
        )

        else -> throw IllegalStateException("Invalid type of object")
    }

    fun breadcrumb(obj: VfsObject, target: Boolean): Schema.Object = when (obj) {
        is VfsDir -> {
            val hasFeed = target && obj.feed != null
            val icon = if (hasFeed) null else obj.breadcrumbIcon
            obj.toDirectoryRow(description = "", icon = icon, hasFeed = hasFeed)
        }

        is VfsFile -> obj.toFileRow(
            description = "",
            icon = if (target) null else obj.breadcrumbIcon,
            details = ""
        )

        else -> throw IllegalStateException("Invalid type of object")
    }

    fun directories(data: List<VfsDir>) = data.map { it.toDirectoryRow() }

    fun files(data: List<VfsFile>): List<Schema.Content.File> {
        /*
         TODO:
         - faster getModulesCount (everything is track if archive listed)
         - batched query of coverart uris
         - parallel querying
         */
        val uris = Array(data.size) {
            data[it].uri
        }
        val tracks = VfsArchive.getModulesCount(uris)
        return data.mapIndexed { idx, file ->
            val uri = uris[idx]
            val type = getFileType(tracks[idx], file)
            val icon = file.iconUri ?: if (type == Schema.Content.File.Type.TRACK) {
                uri // fallback to coverart
            } else {
                null
            }
            file.toFileRow(icon = icon, type = type)
        }
    }

    companion object {
        private val VfsObject.breadcrumbIcon
            get() = icon?.let {
                Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                    .appendPath(it.toString()).build()
            }

        private fun getFileType(tracksCount: Int?, file: VfsFile) = when {
            tracksCount == null -> if (false == Vfs.getCache(file)?.isFile) {
                Schema.Content.File.Type.REMOTE
            } else {
                Schema.Content.File.Type.UNKNOWN
            }

            tracksCount > 1 -> Schema.Content.File.Type.ARCHIVE

            tracksCount == 1 -> Schema.Content.File.Type.TRACK

            else -> Schema.Content.File.Type.UNSUPPORTED
        }

        private fun VfsFile.toFileRow(
            description: String = this.description,
            icon: Uri? = null,
            details: String = size,
            type: Schema.Content.File.Type = Schema.Content.File.Type.UNKNOWN
        ) = Schema.Content.File(
            uri = uri,
            name = name,
            description = description,
            icon = icon,
            details = details,
            type = type,
        )

        private fun VfsDir.toDirectoryRow(
            description: String = this.description,
            icon: Uri? = iconUri,
            hasFeed: Boolean = feed != null
        ) = Schema.Content.Dir(
            uri = uri,
            name = name,
            description = description,
            icon = icon,
            hasFeed = hasFeed,
        )
    }
}
