package app.zxtune.fs.provider

import android.net.Uri
import app.zxtune.fs.VfsDir
import app.zxtune.fs.VfsFile
import app.zxtune.fs.comparator

internal class ListingOperation(
    private val uri: Uri,
    private val resolver: Resolver,
    private val schema: SchemaSource,
    private val callback: AsyncQueryOperation.Callback,
) : AsyncQueryOperation {

    private val builder = ListingCursorBuilder()

    override fun call() = maybeResolve()?.let { dir ->
        dir.enumerate(object : VfsDir.Visitor() {
            override fun onProgressUpdate(done: Int, total: Int) {
                callback.checkForCancel()
                builder.setProgress(done, total)
                callback.onStatusChanged()
            }

            override fun onDir(dir: VfsDir) {
                callback.checkForCancel()
                builder.addDir(dir)
            }

            override fun onFile(file: VfsFile) {
                callback.checkForCancel()
                builder.addFile(file)
            }
        })
        callback.checkForCancel()
        builder.sort(dir.comparator).getResult(schema)
    } ?: StatusBuilder.makeError(
        Schema.Status.Error(
            "Directory unavailable: $uri",
            Schema.Status.Error.DIRECTORY_UNAVAILABLE
        )
    )

    private fun maybeResolve() = resolver.resolve(uri).getOrThrow() as? VfsDir

    override fun status() = builder.status
}
