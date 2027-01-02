package app.zxtune.fs.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.zxtune.fs.VfsArchive
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback

internal class ResolveOperation(
    private val uri: Uri,
    private val resolve: (Uri, ProgressCallback) -> Result<VfsObject?>,
    private val schema: SchemaSource,
    private val callback: AsyncQueryOperation.Callback,
    private val projection: Array<String>? = null,
) : AsyncQueryOperation {
    constructor(
        uri: Uri,
        resolver: Resolver,
        schema: SchemaSource,
        callback: AsyncQueryOperation.Callback,
        projection: Array<String>? = null,
    ) : this(uri, resolver::resolve, schema, callback, projection)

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

    private fun maybeResolve() = resolve(uri) { done: Int, total: Int ->
        callback.checkForCancel()
        progress = Schema.Status.Progress(done, total)
        callback.onStatusChanged()
    }.getOrThrow()

    override fun status() = StatusBuilder.makeProgress(progress)
}
