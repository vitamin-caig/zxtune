package app.zxtune.fs.provider

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import app.zxtune.ui.utils.observeChanges
import app.zxtune.ui.utils.query
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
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

    suspend fun resolve(uri: Uri, cb: ListingCallback) = fetchListing(Query.resolveUriFor(uri), cb)

    internal suspend fun resolveForBrowse(uri: Uri, cb: ListingCallback) =
        fetchListing(Query.browseUriFor(uri), cb)

    suspend fun list(uri: Uri, cb: ListingCallback) = fetchListing(Query.listingUriFor(uri), cb)

    internal suspend fun resolveResult(uri: Uri, allowIndexing: Boolean = true) =
        fetchResult(Query.resolveUriFor(uri).let {
            if (allowIndexing) it else Query.withoutIndexing(it)
        })

    internal suspend fun listResult(uri: Uri): List<Schema.Object>? = try {
        fetchResult(Query.listingUriFor(uri))
    } catch (_: DirectoryUnavailableException) {
        null
    }

    internal fun observeListingChanges(uri: Uri, onChange: () -> Unit) =
        resolver.observeChanges(Query.listingChangesUriFor(uri), false, onChange)

    private suspend fun fetchResult(uri: Uri): List<Schema.Object> =
        queryRequired(Query.resultOnly(uri)) { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    when (val row = Schema.Object.parse(cursor)) {
                        is Schema.Content.Dir, is Schema.Content.File -> add(row)

                        is Schema.Status.Error ->
                            throw row.directoryUnavailable() ?: IOException(row.error)

                        else -> error("Unexpected result row: $row")
                    }
                }
            }
        }

    suspend fun search(uri: Uri, query: String, cb: ListingCallback) = fetchListing(
        Query.searchUriFor(uri, query),
        cb,
        observerProjection = null
    )

    fun feed(uri: Uri) = flow {
        val feedUri = Query.feedUriFor(uri)
        while (true) {
            val file = resolver.query(feedUri) { cursor ->
                if (!cursor.moveToNext()) return@query null
                when (val row = Schema.Object.parse(cursor)) {
                    is Schema.Content.File -> row
                    is Schema.Status.Error -> throw IOException(row.error)
                    else -> error("Unexpected feed row: $row")
                }
            } ?: break
            emit(file)
        }
    }

    private suspend fun fetchListing(
        uri: Uri,
        cb: ListingCallback,
        observerProjection: Array<String>? = Schema.Status.COLUMNS,
    ) {
        val isSearch = Query.getUriType(uri) == Query.Type.SEARCH
        val resolverUri = if (isSearch) uri else Query.withClientId(uri, clientId)
        // onChange called in separate thread while main is blocked in primary call
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = onChange(selfChange, null)

            override fun onChange(selfChange: Boolean, changedUri: Uri?) {
                // Android matches observers by path, ignoring clientId and other query parameters.
                if (!isSearch && changedUri != resolverUri) return
                runBlocking {
                    resolver.query(resolverUri, projection = observerProjection) {
                        getListing(it, cb)
                    }
                }
            }
        }
        resolver.registerContentObserver(resolverUri, false, observer)
        try {
            if (isSearch) {
                resolver.query(resolverUri) { getListing(it, cb) }
            } else {
                queryRequired(resolverUri) { getListing(it, cb) }
            }
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    private suspend fun <T : Any> queryRequired(uri: Uri, convert: (Cursor) -> T): T =
        resolver.query(uri, convert = convert) ?: run {
            currentCoroutineContext().ensureActive()
            throw IOException("No VFS response for $uri")
        }

    private class DirectoryUnavailableException(message: String) : IOException(message)

    fun observeNotifications(uri: Uri) =
        // For some reason, notifyChange for root uri is not propagated to descendant subscribers
        resolver.observeChanges(Query.notificationUriFor(Uri.EMPTY)).map {
            getNotification(uri)
        }

    suspend fun getNotification(uri: Uri) = resolver.query(Query.notificationUriFor(uri)) {
        getNotification(it)
    }

    companion object {
        private fun Schema.Status.Error.directoryUnavailable() =
            if (code == Schema.Status.Error.DIRECTORY_UNAVAILABLE) {
                DirectoryUnavailableException(error)
            } else {
                null
            }

        @JvmStatic
        fun getFileUriFor(uri: Uri, size: Long) = Query.fileUriFor(uri, size)

        private fun getListing(cursor: Cursor, cb: ListingCallback) {
            while (cursor.moveToNext()) {
                when (val obj = Schema.Object.parse(cursor)) {
                    is Schema.Content.Dir -> cb.onDir(obj)

                    is Schema.Content.File -> cb.onFile(obj)

                    is Schema.Status.Error -> throw obj.directoryUnavailable()
                        ?: Exception(obj.error)

                    is Schema.Status.Progress -> cb.onProgress(obj)

                    else -> Unit
                }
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
