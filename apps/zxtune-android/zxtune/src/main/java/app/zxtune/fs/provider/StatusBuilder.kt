package app.zxtune.fs.provider

import android.database.Cursor
import android.database.MatrixCursor

internal object StatusBuilder {
    fun empty(): Cursor = MatrixCursor(Schema.Status.COLUMNS, 0)

    fun makeError(e: Throwable): Cursor = makeError(Schema.Status.Error(e))

    fun makeError(error: Schema.Status.Error): Cursor =
        MatrixCursor(Schema.Status.COLUMNS, 1).apply {
            addRow(error.serialize())
        }

    fun makeProgress(progress: Schema.Status.Progress): Cursor =
        MatrixCursor(Schema.Status.COLUMNS, 1).apply {
            addRow(progress.serialize())
        }
}
