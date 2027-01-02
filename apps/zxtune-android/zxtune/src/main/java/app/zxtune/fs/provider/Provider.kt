package app.zxtune.fs.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import androidx.annotation.VisibleForTesting
import app.zxtune.Logger
import app.zxtune.MainApplication
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException

class Provider @VisibleForTesting internal constructor(
    private val resolver: Resolver,
    private val schema: SchemaSource
) : ContentProvider() {
    private val operations = mutableMapOf<Uri, Operation>()
    private val sharedResolve = SharedResolve(resolver)

    // should be initialized in main thread
    private lateinit var notifications: NotificationsSource

    constructor() : this(CachingResolver(cacheSize = 10), SchemaSource())

    override fun onCreate() = context?.run {
        MainApplication.initialize(applicationContext)
        notifications = NotificationsSource(this)
        true
    } ?: false

    override fun shutdown() {
        sharedResolve.shutdown()
        notifications.shutdown()
        super.shutdown()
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
        val request = Query.parse(uri)
        val browse = request.type == Query.Type.RESOLVE || request.type == Query.Type.LISTING
        val search = request.type == Query.Type.SEARCH
        if (browse || search) signal?.throwIfCanceled()
        val cursor = when {
            (browse || search) && projection.contentEquals(Schema.Status.COLUMNS) ->
                progressStatus(uri)

            search && projection.contentEquals(Schema.Content.COLUMNS) ->
                queryResult(signal) { searchResults(uri) }

            else -> query(request, projection, signal)
        }
        if ((browse || search) && signal?.isCanceled == true) {
            cursor?.close()
            signal.throwIfCanceled()
        }
        return cursor
    }

    private fun searchResults(uri: Uri) =
        (synchronized(operations) { operations[uri]?.op } as? SearchOperation)?.takeResults()

    // Keep the selected operation visible until its progress has been read.
    private fun progressStatus(uri: Uri) = synchronized(operations) {
        operations[uri]?.status()
    } ?: StatusBuilder.empty()

    private fun query(
        request: Query,
        projection: Array<String>?,
        signal: CancellationSignal?
    ): Cursor? {
        val type = request.type
        val browse = type == Query.Type.RESOLVE || type == Query.Type.LISTING
        return queryResult(signal) {
            when (type) {
                Query.Type.NOTIFICATION -> queryNotification(request.path)

                else -> {
                    val callback = makeCallback(request.providerUri, signal)
                    val op = createOperation(request, projection, callback)
                    Operation(request.providerUri, op).run(signal, dropOnCancel = browse)
                }
            }
        }
    }

    private inline fun queryResult(signal: CancellationSignal?, query: () -> Cursor?) =
        runCatching(query).recover { error ->
            when (error) {
                is OperationCanceledException -> throw error

                is CancellationException -> throw OperationCanceledException(error.message).apply {
                    initCause(error)
                }
            }
            signal?.throwIfCanceled()
            StatusBuilder.makeError(error)
        }.getOrThrow()

    private fun queryNotification(path: Uri) = resolver.resolve(path)
        .getOrNull()?.let(notifications::getFor)

    private fun makeCallback(uri: Uri, signal: CancellationSignal?) =
        object : AsyncQueryOperation.Callback {
            override fun checkForCancel() {
                signal?.throwIfCanceled()
            }

            override fun onStatusChanged() {
                context?.contentResolver?.notifyChange(uri, null)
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
        request: Query,
        projection: Array<String>?,
        callback: AsyncQueryOperation.Callback
    ): AsyncQueryOperation {
        val path = request.path
        return when (request.type) {
            Query.Type.RESOLVE -> ResolveOperation(
                path,
                sharedResolve::resolve,
                schema,
                callback,
                projection,
            )

            Query.Type.LISTING -> ListingOperation(path, resolver, schema, callback)

            Query.Type.SEARCH -> SearchOperation(
                path,
                resolver,
                schema,
                callback,
                request.searchQuery
            )

            Query.Type.FILE -> FileOperation(path, request.fileSize, resolver, projection)

            else -> throw UnsupportedOperationException("Unsupported uri ${request.providerUri}")
        }
    }

    override fun getType(uri: Uri) = Query.parse(uri).type?.mime

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val request = Query.parse(uri)
        require(request.type == Query.Type.FILE)
        require("r" == mode) { "Invalid mode: $mode" }
        val path = request.path
        val size = request.fileSize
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
