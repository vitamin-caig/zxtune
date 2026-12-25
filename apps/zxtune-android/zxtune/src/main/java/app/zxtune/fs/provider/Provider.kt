package app.zxtune.fs.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.VisibleForTesting
import app.zxtune.Logger
import app.zxtune.MainApplication
import app.zxtune.fs.feed
import app.zxtune.utils.rethrowCancellation
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

class Provider @VisibleForTesting internal constructor(
    private val resolver: Resolver,
    private val schema: SchemaSource
) : ContentProvider() {
    private val operations = mutableMapOf<Uri, Operation>()
    private val searchScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val searchSessions = SearchSessions(searchScope, { id ->
        context?.contentResolver?.notifyChange(Query.searchSessionUri(id), null)
    }) { key, append ->
        val jobContext = currentCoroutineContext()
        val callback = object : AsyncQueryOperation.Callback {
            override fun checkForCancel() = jobContext.ensureActive()
            override fun onStatusChanged() = Unit
        }
        runInterruptible {
            SearchOperation(key.directory, resolver, schema, callback, key.query).find { file ->
                callback.checkForCancel()
                schema.files(listOf(file)).forEach(append)
            }
        }
    }
    private val searchPort = SearchSessionPort(searchSessions)

    // should be initialized in main thread
    private lateinit var notifications: NotificationsSource

    constructor() : this(CachingResolver(cacheSize = 10), SchemaSource())

    override fun onCreate() = context?.run {
        MainApplication.initialize(applicationContext)
        notifications = NotificationsSource(this)
        true
    } ?: false

    override fun shutdown() {
        searchPort.close()
        searchScope.cancel()
        notifications.shutdown()
        super.shutdown()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        SearchSessionPort.ATTACH, SearchSessionPort.DETACH -> {
            enforceSearchCaller()
            searchPort.call(method, extras)
        }

        else -> super.call(method, arg, extras)
    }

    private fun enforceSearchCaller() {
        if (Binder.getCallingUid() != Process.myUid()) {
            throw SecurityException("Search Sessions are app-only")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?
    ) = query(uri, projection, selection, selectionArgs, sortOrder, null)

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
        signal: CancellationSignal?
    ): Cursor? {
        if (Query.isSearchSession(uri)) {
            enforceSearchCaller()
            signal?.throwIfCanceled()
            return searchPort.read(uri)
        }
        val type = Query.getUriType(uri)
        if (type == Query.Type.RESOLVE || type == Query.Type.LISTING) {
            return if (projection.contentEquals(Schema.Status.COLUMNS)) {
                progressStatus(uri)
            } else {
                query(uri, projection, signal)
            }
        }
        return status(uri) ?: query(uri, projection, signal)
    }

    private fun status(uri: Uri) = synchronized(operations) { operations[uri] }?.status()

    // Keep the selected operation visible until its progress has been read.
    private fun progressStatus(uri: Uri) = synchronized(operations) {
        operations[uri]?.status()
    } ?: StatusBuilder.empty()

    private fun query(uri: Uri, projection: Array<String>?, signal: CancellationSignal?) =
        runCatching {
            when (val type = Query.getUriType(uri)) {
                Query.Type.NOTIFICATION -> queryNotification(uri)

                Query.Type.FEED -> queryFeed(uri, signal)

                else -> {
                    val resultOnly = Query.isResultOnly(uri)
                    require(!resultOnly || type == Query.Type.RESOLVE || type == Query.Type.LISTING)
                    val callback = makeCallback(uri, signal, reportProgress = !resultOnly)
                    val op = createOperation(uri, projection, callback)
                    if (resultOnly) {
                        callback.checkForCancel()
                        op.call().also { cursor ->
                            if (signal?.isCanceled == true) {
                                cursor?.close()
                                signal.throwIfCanceled()
                            }
                        }
                    } else {
                        Operation(uri, op).run(
                            signal,
                            dropOnCancel = type == Query.Type.RESOLVE || type == Query.Type.LISTING
                        )
                    }
                }
            }
        }.recover { error ->
            error.rethrowCancellation { cancellation ->
                OperationCanceledException(cancellation.message).apply { initCause(cancellation) }
            }
            signal?.throwIfCanceled()
            StatusBuilder.makeError(error)
        }.getOrThrow()

    private fun queryNotification(uri: Uri) = resolver.resolve(Query.getPathFrom(uri))
        .getOrNull()?.let(notifications::getFor)

    private fun queryFeed(uri: Uri, signal: CancellationSignal?): Cursor? {
        signal?.throwIfCanceled()
        val source = resolver.resolve(Query.getPathFrom(uri)).getOrThrow()
        signal?.throwIfCanceled()
        val feed = source?.feed
        signal?.throwIfCanceled()
        feed ?: return null
        val available = feed.hasNext()
        signal?.throwIfCanceled()
        if (!available) return null
        val file = feed.next()
        signal?.throwIfCanceled()
        return ListingCursorBuilder().apply { addFile(file) }.getResult(schema).also { cursor ->
            if (signal?.isCanceled == true) {
                cursor.close()
                signal.throwIfCanceled()
            }
        }
    }

    private fun makeCallback(uri: Uri, signal: CancellationSignal?, reportProgress: Boolean) =
        object : AsyncQueryOperation.Callback {
            override fun checkForCancel() {
                signal?.throwIfCanceled()
            }

            override fun onStatusChanged() {
                if (reportProgress) context?.contentResolver?.notifyChange(uri, null)
            }
        }

    private inner class Operation(val uri: Uri, val op: AsyncQueryOperation) {
        private val thread = Thread.currentThread()

        fun run(signal: CancellationSignal?, dropOnCancel: Boolean) = try {
            if (!dropOnCancel) register(null)
            signal?.setOnCancelListener {
                LOG.d { "Canceled query for $uri" }
                if (dropOnCancel) remove()
                thread.interrupt()
            }
            if (dropOnCancel) register(signal)
            op.call()
        } finally {
            remove()
            signal?.setOnCancelListener(null)
            // A cooperative check may exit before blocking I/O consumes the interrupt.
            if (signal?.isCanceled == true) Thread.interrupted()
        }

        private fun register(signal: CancellationSignal?) = synchronized(operations) {
            signal?.throwIfCanceled()
            operations[uri] = this
        }

        private fun remove() = synchronized(operations) {
            if (operations[uri] === this) operations.remove(uri)
        }

        fun status() = op.status()
    }

    private fun createOperation(
        uri: Uri,
        projection: Array<String>?,
        callback: AsyncQueryOperation.Callback
    ): AsyncQueryOperation {
        val path = Query.getPathFrom(uri)
        return when (Query.getUriType(uri)) {
            Query.Type.RESOLVE -> ResolveOperation(
                path,
                resolver,
                schema,
                callback,
                browse = Query.isBrowse(uri),
                allowIndexing = Query.allowsIndexing(uri)
            )

            Query.Type.LISTING -> ListingOperation(path, resolver, schema, callback)

            Query.Type.SEARCH -> SearchOperation(
                path,
                resolver,
                schema,
                callback,
                Query.getQueryFrom(uri)
            )

            Query.Type.FILE -> FileOperation(path, Query.getSizeFrom(uri), resolver, projection)

            else -> throw UnsupportedOperationException("Unsupported uri $uri")
        }
    }

    override fun getType(uri: Uri) = Query.getUriType(uri)?.mime

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(Query.getUriType(uri) == Query.Type.FILE)
        require("r" == mode) { "Invalid mode: $mode" }
        val path = Query.getPathFrom(uri)
        val size = Query.getSizeFrom(uri)
        return openPipeHelper(
            path,
            "application/octet",
            null,
            null
        ) { out, _, _, _, _ ->
            runCatching {
                FileOutputStream(out.fileDescriptor).use {
                    FileOperation(path, size, resolver, null).consumeContent(it.channel)
                }
            }.onFailure {
                LOG.w(it) { "Failed to open file for $uri" }
            }
        }
    }

    companion object {
        private val LOG = Logger(Provider::class.java.name)
    }
}
