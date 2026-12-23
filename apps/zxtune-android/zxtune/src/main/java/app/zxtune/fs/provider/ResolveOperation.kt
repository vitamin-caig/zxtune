package app.zxtune.fs.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.zxtune.fs.VfsArchive

internal class ResolveOperation(
    private val uri: Uri,
    private val resolver: Resolver,
    private val schema: SchemaSource,
    private val callback: AsyncQueryOperation.Callback,
    private val projection: Array<String>? = null,
) : AsyncQueryOperation {

    @Volatile
    private var progress = Schema.Status.Progress.createIntermediate()

    override fun call(): Cursor {
        val columns = projection ?: Schema.Content.COLUMNS
        require(projection == null || projection.isNotEmpty() &&
            projection.all { it in Schema.Resolve.SUPPORTED_COLUMNS }) {
            "Unsupported Resolve projection: ${columns.contentToString()}"
        }
        var current = maybeResolve() ?: return MatrixCursor(columns, 0)
        callback.checkForCancel()
        val cursor = MatrixCursor(columns, 10)
        try {
            while (true) {
                val row = if (projection == null) {
                    schema.resolved(current).serialize()
                } else {
                    schema.resolved(current, columns)
                }
                callback.checkForCancel()
                cursor.addRow(row)
                val parent = VfsArchive.resolveParent(current)
                callback.checkForCancel()
                current = parent ?: break
            }
            return cursor
        } catch (error: Throwable) {
            cursor.close()
            throw error
        }
    }

    private fun maybeResolve() = resolver.resolve(uri) { done: Int, total: Int ->
        callback.checkForCancel()
        progress = Schema.Status.Progress(done, total)
        callback.onStatusChanged()
    }.getOrThrow()

    override fun status() = StatusBuilder.makeProgress(progress)
}
