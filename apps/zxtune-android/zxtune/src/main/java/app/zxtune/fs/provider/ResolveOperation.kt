package app.zxtune.fs.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.zxtune.fs.VfsObject

internal class ResolveOperation(
    private val uri: Uri,
    private val resolver: Resolver,
    private val schema: SchemaSource,
    private val callback: AsyncQueryOperation.Callback,
    private val browse: Boolean = false,
    private val allowIndexing: Boolean = true,
) : AsyncQueryOperation {

    @Volatile
    private var progress = Schema.Status.Progress.createIntermediate()

    override fun call(): Cursor {
        val obj = maybeResolve() ?: return MatrixCursor(Schema.Content.COLUMNS, 0)
        callback.checkForCancel()
        val target = row(obj, target = true)
        val cursor = MatrixCursor(Schema.Content.COLUMNS, 10)
        cursor.addRow(target.serialize())
        val browsable =
            target is Schema.Content.Dir && !target.hasFeed && target.uri != Uri.EMPTY
        if (!browse || browsable) {
            var current: VfsObject = obj
            while (true) {
                val parent = current.parent
                callback.checkForCancel()
                current = parent ?: break
                cursor.addRow(row(current, target = false).serialize())
            }
        }
        return cursor
    }

    private fun row(obj: VfsObject, target: Boolean) =
        (if (browse) schema.breadcrumb(obj, target) else schema.resolved(obj)).also {
            // Row conversion can read the archive index.
            callback.checkForCancel()
        }

    private fun maybeResolve() = if (allowIndexing) {
        resolver.resolve(uri) { done: Int, total: Int ->
            callback.checkForCancel()
            progress = Schema.Status.Progress(done, total)
            callback.onStatusChanged()
        }.getOrThrow()
    } else {
        resolver.resolveWithoutIndexing(uri).getOrThrow()
    }

    override fun status() = StatusBuilder.makeProgress(progress)
}
