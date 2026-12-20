package app.zxtune.fs.provider

import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.collection.lruCache
import app.zxtune.Logger
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsArchive
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback
import app.zxtune.utils.isThreadInterruption
import app.zxtune.utils.rethrowCancellation
import kotlin.coroutines.cancellation.CancellationException

internal class CachingResolver(cacheSize: Int = 10) : Resolver {

    companion object {
        private val LOG = Logger(CachingResolver::class.java.name)
    }

    @VisibleForTesting
    val cache = lruCache<Uri, VfsObject>(cacheSize, onEntryRemoved = { evicted, key, _, _ ->
        if (evicted) {
            LOG.d { "Remove cache for $key" }
        }
    })

    override fun resolve(uri: Uri) = resolveWithoutIndexing(uri)

    // A passive lookup can return a raw archive that a later browse needs to index.
    override fun resolveWithoutIndexing(uri: Uri) =
        resolveCached(uri, store = false) { VfsArchive.resolve(uri) }

    override fun resolve(uri: Uri, cb: ProgressCallback) =
        resolveCached(uri, store = true) { VfsArchive.resolveForced(uri, cb) }

    private inline fun resolveCached(
        uri: Uri,
        store: Boolean,
        lookup: () -> VfsObject?
    ): Result<VfsObject?> {
        cache.get(uri)?.let { return Result.success(it) }
        return try {
            Result.success(lookup()?.also { if (store) cache.put(uri, it) })
        } catch (_: Vfs.Unresolved) {
            Result.success(null)
        } catch (e: Exception) {
            e.rethrowCancellation()
            if (e.isThreadInterruption()) {
                Thread.currentThread().interrupt()
                throw CancellationException(e.message).apply { initCause(e) }
            }
            LOG.w(e) { "Failed to resolve $uri" }
            Result.failure(e)
        }
    }
}
