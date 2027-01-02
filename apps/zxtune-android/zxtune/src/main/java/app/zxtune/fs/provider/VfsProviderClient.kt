package app.zxtune.fs.provider

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.BadParcelableException
import android.os.Binder
import android.os.Bundle
import app.zxtune.Logger
import app.zxtune.fs.provider.SearchSessionPort.Companion.lease
import app.zxtune.rpc.ParcelableBinder
import app.zxtune.ui.utils.observeChanges
import app.zxtune.ui.utils.query
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
class VfsProviderClient internal constructor(
    ctx: Context,
    private val searchIo: CoroutineDispatcher
) {
    constructor(ctx: Context) : this(ctx, Dispatchers.IO)

    interface ListingCallback {
        fun onProgress(status: Schema.Status.Progress)
        fun onDir(dir: Schema.Content.Dir)
        fun onFile(file: Schema.Content.File)
    }

    private val resolver = ctx.contentResolver
    private val clientId = UUID.randomUUID().toString()
    private val searchLock = Mutex()
    private val searchOwner by lazy { Binder() }
    private var activeSearch: SearchAttachment? = null

    internal inner class SearchAttachment internal constructor(internal val token: Bundle) {
        val sessionId = token.lease().sessionId
        private val uri = Query.searchSessionUri(sessionId)
        private val attached = MutableStateFlow(true)

        internal fun invalidate() {
            attached.value = false
        }

        suspend fun read(offset: Int): SearchSessions.Page? {
            if (!attached.value) return null
            val lease = token.lease()
            val page = uri.buildUpon()
                .appendQueryParameter(SearchSessionPort.CLIENT, lease.client)
                .appendQueryParameter(SearchSessionPort.ATTACHMENT, lease.attachmentId)
                .appendQueryParameter(SearchSessionPort.OFFSET, offset.toString())
                .build()
            val result = withContext(searchIo) {
                resolver.query(page) { cursor ->
                    val status = cursor.extras.getString(SearchSessionPort.ERROR)?.let {
                        SearchSessions.Status.Failed(it)
                    } ?: if (cursor.extras.getBoolean(SearchSessionPort.RUNNING)) {
                        SearchSessions.Status.Running
                    } else {
                        SearchSessions.Status.Complete
                    }
                    val hits = buildList {
                        while (cursor.moveToNext()) {
                            add(Schema.Object.parse(cursor) as Schema.Content.File)
                        }
                    }
                    SearchSessions.Page(offset, hits, status)
                }
            }
            return result.takeIf { attached.value }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        fun pages(startOffset: Int = 0) = flow {
            var offset = startOffset
            resolver.observeChanges(uri, notifyForDescendants = false).transformLatest {
                do {
                    emit(Unit)
                    // Content observers do not report Provider process death.
                    delay(5_000)
                } while (true)
            }.conflate().flowOn(searchIo)
                .combine(attached) { _, valid -> valid }.first { valid ->
                    if (!valid) throw IOException("Search session ended: $uri")
                    var page: SearchSessions.Page
                    do {
                        page = read(offset) ?: throw IOException("Search session ended: $uri")
                        if (page.hits.isNotEmpty() ||
                            page.status != SearchSessions.Status.Running) {
                            emit(page)
                        }
                        offset = page.nextOffset
                    } while (page.hits.size == SearchSessions.MAX_PAGE_SIZE)
                    page.status != SearchSessions.Status.Running
                }
        }

        suspend fun detach() = withContext(NonCancellable) {
            searchLock.withLock {
                if (activeSearch === this@SearchAttachment) {
                    activeSearch = null
                    invalidate()
                    retireToken(resolver, token, searchIo, defer = true)
                }
            }
        }
    }

    internal suspend fun attachSearch(directory: Uri, query: String): SearchAttachment =
        searchLock.withLock {
            currentCoroutineContext().ensureActive()
            val previous = activeSearch
            try {
                withContext(searchIo) {
                    val args = Bundle().apply {
                        putString(SearchSessionPort.CLIENT, clientId)
                        putString(SearchSessionPort.ATTACHMENT, UUID.randomUUID().toString())
                        putString(SearchSessionPort.DIRECTORY, directory.toString())
                        putString(SearchSessionPort.QUERY, query)
                        putParcelable(
                            SearchSessionPort.OWNER,
                            ParcelableBinder.serialize(searchOwner)
                        )
                    }
                    val attempt = Bundle().apply {
                        putString(SearchSessionPort.CLIENT, clientId)
                        putString(
                            SearchSessionPort.ATTACHMENT,
                            args.getString(SearchSessionPort.ATTACHMENT)
                        )
                    }
                    try {
                        val reply = try {
                            resolver.call(
                                Query.searchSessionUri(""),
                                SearchSessionPort.ATTACH,
                                null,
                                args
                            )
                        } catch (e: IllegalArgumentException) {
                            throw ProviderUnavailable(e)
                        } ?: throw IOException("No VFS search attachment response")
                        val sameClient = reply.getString(SearchSessionPort.CLIENT) == clientId
                        val sameAttempt = reply.getString(SearchSessionPort.ATTACHMENT) ==
                            attempt.getString(SearchSessionPort.ATTACHMENT)
                        val session = reply.getString(SearchSessionPort.SESSION).orEmpty()
                        if (!sameClient || !sameAttempt || !SESSION_ID.matches(session)) {
                            throw IOException("Invalid VFS search attachment response")
                        }
                        SearchAttachment(reply).also {
                            previous?.invalidate()
                            activeSearch = it
                        }
                    } catch (e: ProviderUnavailable) {
                        throw e
                    } catch (e: Exception) {
                        // The Provider may have accepted the replacement before the reply failed.
                        activeSearch = null
                        previous?.invalidate()
                        retireToken(resolver, attempt, searchIo, defer = true)
                        previous?.let { retireToken(resolver, it.token, searchIo, defer = true) }
                        if (e is BadParcelableException) {
                            throw IOException("Invalid VFS search attachment response", e)
                        }
                        throw e
                    }
                }.also { currentCoroutineContext().ensureActive() }
            } catch (e: CancellationException) {
                if (activeSearch !== previous) {
                    activeSearch?.let {
                        activeSearch = null
                        it.invalidate()
                        retireToken(resolver, it.token, searchIo, defer = true)
                    }
                }
                throw e
            }
        }

    private class ProviderUnavailable(cause: IllegalArgumentException) :
        IOException("Could not acquire VFS search provider", cause)

    private suspend fun detachSearchForQuery() = searchLock.withLock {
        currentCoroutineContext().ensureActive()
        detachSearchLocked()
    }

    private suspend fun detachSearchLocked() {
        val attachment = activeSearch ?: return
        withContext(searchIo) {
            retireToken(resolver, attachment.token, searchIo)
            attachment.invalidate()
            activeSearch = null
        }
    }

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

    private suspend fun fetchResult(uri: Uri): List<Schema.Object> {
        detachSearchForQuery()
        return queryRequired(Query.resultOnly(uri)) { cursor ->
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
        detachSearchForQuery()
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
        private val LOG = Logger(VfsProviderClient::class.java.name)
        private val SESSION_ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val searchCleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun retireToken(
            resolver: ContentResolver,
            token: Bundle,
            io: CoroutineDispatcher,
            defer: Boolean = false,
        ) {
            fun detach() = try {
                resolver.call(Query.searchSessionUri(""), SearchSessionPort.DETACH, null, token) !=
                    null
            } catch (_: IllegalArgumentException) {
                // ContentResolver.call can throw when it cannot acquire the authority.
                false
            } catch (e: SecurityException) {
                LOG.w(e) { "Cannot retire search attachment" }
                true
            } catch (e: Exception) {
                LOG.w(e) { "Unacknowledged search detach" }
                false
            }
            if (!defer && detach()) return
            // A lost reply must not tie the token's lifetime to a retired Browser or Queue.
            searchCleanup.launch(io) {
                if (defer && detach()) return@launch
                var backoff = 100L
                do {
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000)
                } while (!detach())
            }
        }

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
