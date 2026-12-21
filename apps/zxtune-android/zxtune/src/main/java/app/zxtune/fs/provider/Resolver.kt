package app.zxtune.fs.provider

import android.net.Uri
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback

internal interface Resolver {
    // A successful null is a miss; cancellation is thrown, not returned as a failure.
    fun resolve(uri: Uri): Result<VfsObject?>
    fun resolve(uri: Uri, cb: ProgressCallback): Result<VfsObject?>
}
