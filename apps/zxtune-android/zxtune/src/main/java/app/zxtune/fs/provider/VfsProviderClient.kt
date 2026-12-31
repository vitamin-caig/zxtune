package app.zxtune.fs.provider

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import app.zxtune.ui.utils.observeChanges
import app.zxtune.ui.utils.query
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking

/**
 * Threads scheme
 *
 *  User            Binder1           VfsProviderClient    Binder2
 *
 *  queryListing -> Provider.query -> Observer.onChange -> Provider.query
 *                    |                                     |
 *  Callback.result <-+               Callback.onProgress <-+
 *                                    (may cancel query)
 *
 */
class VfsProviderClient(ctx: Context) {
    interface ListingCallback {
        fun onProgress(status: Schema.Status.Progress)
        fun onDir(dir: Schema.Content.Dir)
        fun onFile(file: Schema.Content.File)
    }

    private val resolver = ctx.contentResolver
    private val clientId = UUID.randomUUID().toString()

    suspend fun resolve(uri: Uri, cb: ListingCallback) = fetchListing(Query.forResolve(uri), cb)

    internal suspend fun resolveForBrowse(uri: Uri, cb: ListingCallback) = fetchListing(
        Query.forResolve(uri),
        cb,
        primaryProjection = Schema.Resolve.BROWSE_COLUMNS
    )

    suspend fun list(uri: Uri, cb: ListingCallback) = fetchListing(Query.forListing(uri), cb)

    suspend fun search(uri: Uri, query: String, cb: ListingCallback): Unit = coroutineScope {
        val request = Query.forSearch(uri, query).withClientId(UUID.randomUUID().toString())
        val resolverUri = request.providerUri
        val changes = Channel<Unit>(Channel.CONFLATED)
        val observer = observeListing(resolverUri) { changes.trySend(Unit) }
        val poller = async(Dispatchers.IO) {
            try {
                for (change in changes) {
                    resolver.query(resolverUri, projection = Schema.Content.COLUMNS) {
                        readListing(it).forEach { row ->
                            ensureActive()
                            deliver(row, cb)
                        }
                    }
                }
            } catch (e: CancellationException) {
                if (isActive) this@coroutineScope.cancel(e)
                throw e
            }
        }
        try {
            val lastRows = resolver.query(resolverUri) { readListing(it).toList() }
            // The final cursor excludes rows already drained by the observer.
            changes.close()
            poller.await()
            lastRows?.forEach {
                ensureActive()
                deliver(it, cb)
            }
        } finally {
            poller.cancel()
            changes.cancel()
            resolver.unregisterContentObserver(observer)
        }
    }

    private suspend fun fetchListing(
        request: Query,
        cb: ListingCallback,
        primaryProjection: Array<String>? = null,
    ) {
        val resolverUri = request.withClientId(clientId).providerUri
        val observer = observeListing(resolverUri) {
            runBlocking {
                resolver.query(resolverUri, projection = Schema.Status.COLUMNS) {
                    getListing(it, cb)
                }
            }
        }
        try {
            queryRequired(resolverUri, primaryProjection) { getListing(it, cb) }
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    private fun observeListing(resolverUri: Uri, refresh: () -> Unit): ContentObserver {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = onChange(selfChange, null)

            override fun onChange(selfChange: Boolean, changedUri: Uri?) {
                // Android matches observers by path, ignoring query parameters.
                if (changedUri == resolverUri) refresh()
            }
        }
        resolver.registerContentObserver(resolverUri, false, observer)
        return observer
    }

    private suspend fun <T : Any> queryRequired(
        uri: Uri,
        projection: Array<String>?,
        convert: (Cursor) -> T,
    ): T = resolver.query(uri, projection = projection, convert = convert) ?: run {
        currentCoroutineContext().ensureActive()
        throw IOException("No VFS response for $uri")
    }

    fun observeNotifications(uri: Uri) =
        // For some reason, notifyChange for root uri is not propagated to descendant subscribers
        resolver.observeChanges(Query.notificationUriFor(Uri.EMPTY)).map {
            getNotification(uri)
        }

    suspend fun getNotification(uri: Uri) = resolver.query(Query.notificationUriFor(uri)) {
        getNotification(it)
    }

    companion object {
        @JvmStatic
        fun getFileUriFor(uri: Uri, size: Long) = Query.fileUriFor(uri, size)

        private fun getListing(cursor: Cursor, cb: ListingCallback) =
            readListing(cursor).forEach { deliver(it, cb) }

        private fun readListing(cursor: Cursor) = sequence {
            val browse = cursor.columnNames.contentEquals(Schema.Resolve.BROWSE_COLUMNS)
            while (cursor.moveToNext()) {
                val obj = if (browse) {
                    Schema.Resolve.parseBrowse(cursor)
                } else {
                    Schema.Object.parse(cursor)
                }
                if (obj is Schema.Status.Error) throw Exception(obj.error)
                yield(obj)
            }
        }

        private fun deliver(row: Schema.Object, cb: ListingCallback) {
            when (row) {
                is Schema.Content.Dir -> cb.onDir(row)
                is Schema.Content.File -> cb.onFile(row)
                is Schema.Status.Progress -> cb.onProgress(row)
                else -> Unit
            }
        }

        private fun getNotification(cursor: Cursor) = if (cursor.moveToNext()) {
            when (val obj = Schema.Notifications.Object.parse(cursor)) {
                is Schema.Status.Error -> throw Exception(obj.error)
                is Schema.Notifications.Object -> obj
                else -> null
            }
        } else {
            null
        }
    }
}
